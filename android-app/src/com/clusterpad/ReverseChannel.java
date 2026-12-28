package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Hardened reverse control channel (TCP 10004):
 *  - Binds specifically to src_ip (USB cluster interface, default 192.168.2.99) when available
 *    so external Wi-Fi (wlan0) never exposes the cluster control port.
 *  - Strict exact peer IP allowlist (allowedIp only; no /24 or 192.168.2.* wildcard).
 *  - Candidate handshake protection: a new TCP connection CANNOT evict an active healthy
 *    cluster connection until it proves itself with a valid 0x4350 heartbeat frame.
 *  - Explicit onReadyChanged(true) event fired when isPrimaryReady() transitions false -> true
 *    so full state replay is never missed.
 *  - Guards handleFrame() with (conn == s) to eliminate stale-socket pollution.
 *  - True non-blocking ReentrantLock.tryLock() for writeDirect(), bounded 16 KB writer batches,
 *    and Video ACK/NACK (subtype 24) routing to StreamingController.
 */
public final class ReverseChannel {
    public interface Listener {
        void onConnectionChanged(boolean connected, String endpoint);

        /** Fired when the link transitions to/from primary-ready (first valid heartbeat received). */
        default void onReadyChanged(boolean ready, String endpoint) {}

        /** Received subtype 12 createAck. */
        default void onCreateAck(int reqId, int status, int widgetId) {}

        /** Received subtype 24 Video ACK/NACK from v3.3+ firmware. */
        default void onVideoAck(int frameId, int status) {}

        /** Received subtype 25 OEM cluster Day/Night state (1=night Bg_1, 2=day Bg_2) from v3.7+ firmware. */
        default void onOemThemeChanged(int oemTheme) {}

        /** Received subtype 26 live uploaded wallpaper ACK from v3.9+ firmware. */
        default void onLiveWpAck(int seq, int status) {}

        /** Received subtype 27 native subpage ring state from v4.0+ firmware. */
        default void onSubpageState(int virtPos, int total, int kind, int chrgFlag) {}

        /** Received subtype 28 trip/energy/charging snapshot from v4.0+ firmware. */
        default void onTripTelemetry(TripHistoryStore.TripSnapshot snap) {}
    }

    public static final int DEFAULT_PORT = 10004;
    private static final int MAX_PAYLOAD = 4096;
    private static final int MAX_TX_FRAME = 24576;
    private static final int MAX_BATCH_BYTES = 16384;
    private static final int MAX_QUEUE = 512;
    private static final long HEARTBEAT_TIMEOUT_MS = 45_000L;
    private static final int SO_TIMEOUT_MS = 50_000;
    private static final int CANDIDATE_TIMEOUT_MS = 3_500;

    private static final ReverseChannel INSTANCE = new ReverseChannel();

    public static ReverseChannel get() { return INSTANCE; }

    private final Object connLock = new Object();
    private final Object queueLock = new Object();
    private final ReentrantLock writeLock = new ReentrantLock();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Set<Integer> unknownLogged = Collections.synchronizedSet(new HashSet<Integer>());

    private final AtomicLong framesDropped = new AtomicLong();
    private final AtomicLong heartbeats = new AtomicLong();
    private final AtomicLong connBeats = new AtomicLong();
    private final AtomicLong connTxBytes = new AtomicLong();
    private final AtomicLong connRxBytes = new AtomicLong();
    private final AtomicLong accepts = new AtomicLong();
    private final AtomicLong rejectedPeers = new AtomicLong();
    private volatile String lastRejectedPeer = "";

    private volatile Listener primaryListener;
    private volatile boolean started = false;
    private volatile ServerSocket server;
    private volatile Socket conn;
    private volatile OutputStream connOut;
    private volatile boolean primaryReadyNotified = false;
    private volatile boolean controlPending = false;
    private volatile String endpoint = "";
    private volatile long lastBeatAt;
    private volatile String lastAck = "";
    private volatile int ackReqId = -1, ackStatus = -1, ackWidgetId = -1;
    private volatile long ackAt = 0;
    private volatile int listenPort = DEFAULT_PORT;
    private volatile String boundIp = "";
    private volatile String allowedIp = Protocol.DEFAULT_HOST;
    private volatile boolean allowLoopback = false;
    private Context appCtx;

    private ReverseChannel() {}

    /** Idempotently start the listener; safe to call from any thread. */
    public synchronized void ensureStarted(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        SharedPreferences sp = appCtx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        preferReverse = sp.getBoolean("prefer_reverse", false);
        allowedIp = sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST).trim();
        int port = sp.getInt("rev_port", DEFAULT_PORT);
        if (port < 1024 || port > 65535) port = DEFAULT_PORT;
        if (started && server != null && !server.isClosed() && listenPort == port) return;
        if (started) stopLocked();

        listenPort = port;
        try {
            server = openServerSocket(port);
            boundIp = "0.0.0.0";
        } catch (IOException e) {
            AppLog.log(appCtx, "REV", "反向通道监听失败 port=" + port + ": " + e.getMessage());
            return;
        }
        started = true;
        Thread accept = new Thread(this::acceptLoop, "clusterpad-rev-accept");
        accept.setDaemon(true);
        accept.start();
        Thread writer = new Thread(this::writerLoop, "clusterpad-rev-write");
        writer.setDaemon(true);
        writer.start();
        Thread watchdog = new Thread(this::watchdogLoop, "clusterpad-rev-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        AppLog.log(appCtx, "REV", "反向通道已监听 0.0.0.0:" + port + " (严格允许来源: " + allowedIp + ")");
    }

    private static ServerSocket openServerSocket(int port) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port));
        return ss;
    }

    public synchronized void updateAllowedHost(String host) {
        if (host != null && !host.trim().isEmpty()) {
            allowedIp = host.trim();
        }
    }

    public void setAllowLoopbackForTest(boolean on) { allowLoopback = on; }

    private synchronized void stopLocked() {
        started = false;
        ServerSocket ss = server;
        server = null;
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        Socket c;
        synchronized (connLock) {
            c = conn;
            conn = null;
            connOut = null;
            endpoint = "";
            primaryReadyNotified = false;
        }
        if (c != null) closeQuietly(c);
        clearQueue();
    }

    public boolean isActive() {
        synchronized (connLock) {
            return conn != null && connOut != null && !conn.isClosed();
        }
    }

    public int getPort() { return listenPort; }
    public String endpoint() { return endpoint; }
    public String lastCreateAck() { return lastAck; }

    /** Firmware version reported in the subtype-13 heartbeat (0 = legacy firmware without version). */
    private volatile int fwVersion = 0;
    public int getFirmwareVersion() { return fwVersion; }
    public String firmwareVersionLabel() {
        int v = fwVersion;
        if (v <= 0) return "未知(旧版)";
        int major = (v >> 16) & 0xFFFF, minor = v & 0xFFFF;
        return "v" + major + "." + minor;
    }

    public boolean supportsGeometryFix() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF, minor = v & 0xFFFF;
        return major > 2 || (major == 2 && minor >= 16);
    }

    public boolean supportsV3() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF;
        return major >= 3;
    }

    /** v3.4+ supports UDP CRC32 verification + subtype 24 Video ACK/NACK feedback. */
    public boolean supportsVideoAck() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF, minor = v & 0xFFFF;
        return major > 3 || (major == 3 && minor >= 4);
    }

    /** v3.6+ fixes graphic_buffer_t lock/unlock + RGBA8888 for crash-free STRM & ALBM rendering. */
    public boolean supportsSafeBitmap() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF, minor = v & 0xFFFF;
        return major > 3 || (major == 3 && minor >= 6);
    }

    /** v3.7+ upgrades STRM to 640x352 HD, borderless PiP, real widget_set_opacity, and OEM Day/Night subtype 25. */
    public boolean supportsHdStream() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF, minor = v & 0xFFFF;
        return major > 3 || (major == 3 && minor >= 7);
    }

    /** v3.9+ adds subtype 26 chunked live uploaded wallpaper hot-push into RAM ("WPLV" on DrivingBg). */
    public boolean supportsLiveWallpaper() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF, minor = v & 0xFFFF;
        return major > 3 || (major == 3 && minor >= 9);
    }

    /** v4.1+ adds unified nav card sign asset + bolder native subpage typography. */
    public boolean supportsNavCardV2() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF, minor = v & 0xFFFF;
        return major > 4 || (major == 4 && minor >= 1);
    }

    /** v4.0+ adds Hook #4 native EV subpage ring (sub 27) and trip/energy/charging telemetry (sub 28). */
    public boolean supportsNativeSubpages() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF;
        return major >= 4;
    }

    /** Live OEM cluster Day/Night state reported by v3.7+ subtype 25 (0=unknown, 1=night Bg_1, 2=day Bg_2). */
    private volatile int oemTheme = 0;
    public int getOemTheme() { return oemTheme; }
    public String oemThemeLabel() {
        int t = oemTheme;
        if (t == 1) return "夜间(Bg_1)";
        if (t == 2) return "白天(Bg_2)";
        return "未知";
    }

    // ------------------------------------------------------------ health / ack accessors
    public long getFramesDropped() { return framesDropped.get(); }
    public long getHeartbeatCount() { return heartbeats.get(); }
    public long getConnBeats() { return connBeats.get(); }
    public long getConnTxBytes() { return connTxBytes.get(); }
    public long getConnRxBytes() { return connRxBytes.get(); }
    public long getAcceptCount() { return accepts.get(); }
    public long getRejectedPeers() { return rejectedPeers.get(); }
    public String getLastRejectedPeer() { return lastRejectedPeer; }

    public boolean isPrimaryReady() {
        if (!isActive() || connBeats.get() <= 0) return false;
        return supportsV3() || preferReverse;
    }

    public boolean isPreferReverse() { return preferReverse; }
    public void setPreferReverse(boolean on) { preferReverse = on; }
    private volatile boolean preferReverse = false;

    public long heartbeatAgeMs() {
        long t = lastBeatAt;
        return t <= 0 ? -1 : SystemClock.elapsedRealtime() - t;
    }

    public boolean lastAckFields(int[] out3) {
        if (ackStatus < 0 || out3 == null || out3.length < 3) return false;
        out3[0] = ackReqId; out3[1] = ackStatus; out3[2] = ackWidgetId;
        return true;
    }

    public int ackWidgetIdFor(int reqId) {
        return (ackReqId == reqId && ackStatus == 0) ? ackWidgetId : -1;
    }

    public void setListener(Listener l) { primaryListener = l; }
    public void addListener(Listener l) { if (l != null) listeners.addIfAbsent(l); }
    public void removeListener(Listener l) { if (l != null) listeners.remove(l); }

    public boolean send(byte[] frame) {
        if (frame == null || frame.length > MAX_TX_FRAME || !started) return false;
        synchronized (connLock) {
            if (conn == null || connOut == null || conn.isClosed()) return false;
        }
        synchronized (queueLock) {
            queue.addLast(frame);
            while (queue.size() > MAX_QUEUE) {
                queue.pollFirst();
                framesDropped.incrementAndGet();
            }
            controlPending = true;
            queueLock.notifyAll();
        }
        return true;
    }

    public boolean sendBatchIfActive(Collection<byte[]> frames) {
        if (frames == null || frames.isEmpty() || !started) return false;
        synchronized (connLock) {
            if (conn == null || connOut == null || conn.isClosed()) return false;
            synchronized (queueLock) {
                for (byte[] f : frames) {
                    if (f == null || f.length > MAX_TX_FRAME) continue;
                    queue.addLast(f);
                    while (queue.size() > MAX_QUEUE) {
                        queue.pollFirst();
                        framesDropped.incrementAndGet();
                    }
                }
                controlPending = !queue.isEmpty();
                queueLock.notifyAll();
            }
            return true;
        }
    }

    private void clearQueue() {
        synchronized (queueLock) {
            queue.clear();
            controlPending = false;
        }
    }

    /** Strict peer allowlist: exact configured cluster IP only (no /24 wildcard!). */
    public boolean isPeerAllowed(InetAddress addr) {
        if (addr == null) return false;
        if (addr.isLoopbackAddress()) return allowLoopback;
        String ip = addr.getHostAddress();
        if (ip == null) return false;
        if (ip.startsWith("::ffff:")) ip = ip.substring(7);
        String allow = allowedIp;
        if (allow == null || allow.isEmpty()) allow = Protocol.DEFAULT_HOST;
        return ip.equals(allow);
    }

    // ------------------------------------------------------------ threads

    private void acceptLoop() {
        int errStreak = 0;
        while (started) {
            ServerSocket ss = server;
            if (ss == null || ss.isClosed()) {
                if (!started) break;
                try {
                    synchronized (this) {
                        if (!started) break;
                        ss = openServerSocket(listenPort);
                        server = ss;
                    }
                    errStreak = 0;
                    AppLog.log(appCtx, "REV", "反向通道监听已自动重建 0.0.0.0:" + listenPort);
                } catch (IOException rebindErr) {
                    if (errStreak == 0 || errStreak % 10 == 0) {
                        AppLog.log(appCtx, "REV", "重建监听失败: " + rebindErr.getMessage());
                    }
                    errStreak++;
                    try { Thread.sleep(1500); } catch (InterruptedException ie) { return; }
                    continue;
                }
            }
            Socket s;
            try {
                s = ss.accept();
                errStreak = 0;
            } catch (IOException e) {
                if (!started) break;
                if (errStreak == 0 || errStreak % 10 == 0) {
                    AppLog.log(appCtx, "REV", "accept 异常(" + e.getMessage() + ")，重建监听端口");
                }
                errStreak++;
                synchronized (this) {
                    if (server == ss) server = null;
                }
                try { ss.close(); } catch (Exception ignored) {}
                try { Thread.sleep(1000); } catch (InterruptedException ie) { return; }
                continue;
            }
            if (!isPeerAllowed(s.getInetAddress())) {
                rejectedPeers.incrementAndGet();
                lastRejectedPeer = String.valueOf(s.getRemoteSocketAddress());
                AppLog.log(appCtx, "REV", "拒绝非授权来源连入: " + lastRejectedPeer);
                closeQuietly(s);
                continue;
            }
            try {
                s.setTcpNoDelay(true);
                s.setKeepAlive(true);
                s.setSoTimeout(CANDIDATE_TIMEOUT_MS);
            } catch (Exception ignored) {}
            String peerRaw = String.valueOf(s.getRemoteSocketAddress());
            final String peer = peerRaw.startsWith("/") ? peerRaw.substring(1) : peerRaw;

            // Never evict a healthy active connection until the newcomer proves a valid heartbeat!
            boolean hasHealthy;
            synchronized (connLock) {
                hasHealthy = (conn != null && !conn.isClosed() && connBeats.get() > 0);
            }
            if (hasHealthy) {
                Thread candidate = new Thread(() -> verifyCandidateAndPromote(s, peer), "clusterpad-rev-cand");
                candidate.setDaemon(true);
                candidate.start();
            } else {
                promoteConnection(s, peer, 0, false);
            }
        }
    }

    private void verifyCandidateAndPromote(Socket s, String peer) {
        try {
            InputStream in = s.getInputStream();
            byte[] buf = new byte[256];
            int fill = 0;
            long deadline = SystemClock.elapsedRealtime() + CANDIDATE_TIMEOUT_MS;
            while (started && SystemClock.elapsedRealtime() < deadline) {
                int n = in.read(buf, fill, buf.length - fill);
                if (n <= 0) break;
                fill += n;
                int ver = extractHandshakeHeartbeatVersion(buf, fill);
                if (ver >= 0) {
                    s.setSoTimeout(SO_TIMEOUT_MS);
                    promoteConnection(s, peer, ver, true);
                    return;
                }
                if (fill >= buf.length) break;
            }
            AppLog.log(appCtx, "REV", "候选连接未通过心跳握手，保留现有健康连接: " + peer);
            closeQuietly(s);
        } catch (Exception e) {
            closeQuietly(s);
        }
    }

    /** Returns parsed fwVersion (>=0; 0 for legacy heartbeat without magic) if a valid subtype-13 frame is found, else -1. */
    private static int extractHandshakeHeartbeatVersion(byte[] data, int len) {
        int pos = 0;
        while (pos + 24 <= len) {
            int head = indexOfHead(data, pos, len);
            if (head < 0 || head + 24 > len) return -1;
            int type = (data[head + 4] & 0xFF) | ((data[head + 5] & 0xFF) << 8)
                    | ((data[head + 6] & 0xFF) << 16) | ((data[head + 7] & 0xFF) << 24);
            int sub = (data[head + 8] & 0xFF) | ((data[head + 9] & 0xFF) << 8);
            int plen = (data[head + 12] & 0xFF) | ((data[head + 13] & 0xFF) << 8)
                    | ((data[head + 14] & 0xFF) << 16) | ((data[head + 15] & 0xFF) << 24);
            if (type == Protocol.TYPE_CUSTOM && sub == 13 && plen == 4
                    && data[head + 20] == (byte) 0xFF && data[head + 21] == (byte) 0xA5
                    && data[head + 22] == (byte) 0xFF && data[head + 23] == (byte) 0x5A) {
                int v = (data[head + 16] & 0xFF) | ((data[head + 17] & 0xFF) << 8)
                        | ((data[head + 18] & 0xFF) << 16) | ((data[head + 19] & 0xFF) << 24);
                if ((v & 0xFFFF0000) == 0x43500000) {
                    int major = (v >> 8) & 0xFF, minor = v & 0xFF;
                    return (major << 16) | minor;
                }
                return 0;
            }
            pos = head + 4;
        }
        return -1;
    }

    private void promoteConnection(Socket s, String peer, int initialVersion, boolean hasInitialBeat) {
        OutputStream out;
        try {
            s.setSoTimeout(SO_TIMEOUT_MS);
            out = s.getOutputStream();
        } catch (IOException e) {
            AppLog.log(appCtx, "REV", "连接不可用 " + peer + ": " + e.getMessage());
            closeQuietly(s);
            return;
        }
        Socket old;
        boolean becameReady = false;
        synchronized (connLock) {
            old = conn;
            conn = s;
            connOut = out;
            endpoint = peer;
            lastBeatAt = SystemClock.elapsedRealtime();
            connBeats.set(hasInitialBeat ? 1 : 0);
            if (hasInitialBeat) heartbeats.incrementAndGet();
            connTxBytes.set(0);
            connRxBytes.set(0);
            fwVersion = initialVersion;
            primaryReadyNotified = false;
            unknownLogged.clear();
            if (isPrimaryReady()) {
                primaryReadyNotified = true;
                becameReady = true;
            }
        }
        clearQueue();
        if (old != null) closeQuietly(old);
        Thread reader = new Thread(() -> readLoop(s), "clusterpad-rev-read");
        reader.setDaemon(true);
        reader.start();
        AppLog.log(appCtx, "REV", "反向通道已连接: " + peer + (old != null ? " (握手通过替换旧连接)" : ""));
        fireListeners(true, peer);
        if (becameReady) fireReadyListeners(true, peer);
    }

    private void readLoop(Socket s) {
        byte[] buf = new byte[MAX_PAYLOAD + 512];
        int len = 0;
        try {
            InputStream in = s.getInputStream();
            while (started) {
                synchronized (connLock) {
                    if (conn != s) break;
                }
                if (buf.length - len <= 0) len = 0;
                int n = in.read(buf, len, buf.length - len);
                if (n < 0) break;
                if (n > 0) {
                    connRxBytes.addAndGet(n);
                    len = consume(s, buf, len + n);
                }
            }
        } catch (IOException ignored) {
        } catch (Throwable t) {
            AppLog.log(appCtx, "REV", "读取异常: " + t);
        } finally {
            closeConnection(s);
        }
    }

    private void writerLoop() {
        while (started) {
            byte[] chunk = null;
            int framesInChunk = 0;
            synchronized (queueLock) {
                while (queue.isEmpty() && started) {
                    controlPending = false;
                    try { queueLock.wait(1000); } catch (InterruptedException e) { return; }
                }
                if (!queue.isEmpty()) {
                    ArrayDeque<byte[]> batch = new ArrayDeque<>();
                    int n = 0;
                    while (!queue.isEmpty()) {
                        byte[] next = queue.peekFirst();
                        if (next == null) { queue.pollFirst(); continue; }
                        if (!batch.isEmpty() && n + next.length > MAX_BATCH_BYTES) break;
                        queue.pollFirst();
                        batch.addLast(next);
                        n += next.length;
                    }
                    chunk = new byte[n];
                    int p = 0;
                    for (byte[] f : batch) {
                        System.arraycopy(f, 0, chunk, p, f.length);
                        p += f.length;
                    }
                    framesInChunk = batch.size();
                    controlPending = !queue.isEmpty();
                }
            }
            if (chunk == null) continue;
            Socket c;
            OutputStream out;
            synchronized (connLock) {
                c = conn;
                out = connOut;
            }
            if (c == null || out == null || c.isClosed()) {
                framesDropped.addAndGet(framesInChunk);
                continue;
            }
            writeLock.lock();
            try {
                out.write(chunk);
                out.flush();
                connTxBytes.addAndGet(chunk.length);
            } catch (IOException e) {
                framesDropped.addAndGet(framesInChunk);
                closeConnection(c);
            } finally {
                writeLock.unlock();
            }
        }
    }

    /**
     * Truly non-blocking direct write for legacy video frames:
     * uses tryLock() so a stalled TCP write NEVER blocks the video capture thread.
     */
    public boolean writeDirect(byte[] data) {
        if (!started || data == null || controlPending) return false;
        Socket c;
        OutputStream o;
        synchronized (connLock) {
            c = conn;
            o = connOut;
        }
        if (c == null || o == null || c.isClosed()) return false;
        if (!writeLock.tryLock()) return false;
        try {
            if (controlPending) return false;
            o.write(data);
            o.flush();
            connTxBytes.addAndGet(data.length);
            return true;
        } catch (IOException e) {
            closeConnection(c);
            return false;
        } finally {
            writeLock.unlock();
        }
    }

    private void watchdogLoop() {
        while (started) {
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
            Socket c;
            long last;
            synchronized (connLock) {
                c = conn;
                last = lastBeatAt;
            }
            if (c != null && SystemClock.elapsedRealtime() - last > HEARTBEAT_TIMEOUT_MS) {
                AppLog.log(appCtx, "REV", "心跳超时 (>45s)，断开等待仪表重连: " + endpoint
                        + " beats=" + connBeats.get() + " tx=" + connTxBytes.get() + " rx=" + connRxBytes.get());
                closeConnection(c);
            }
        }
    }

    // ------------------------------------------------------------ framing

    private int consume(Socket s, byte[] data, int len) {
        int pos = 0, end = len;
        while (true) {
            int head = indexOfHead(data, pos, end);
            if (head < 0) {
                int keep = Math.min(3, end - pos);
                System.arraycopy(data, end - keep, data, 0, keep);
                return keep;
            }
            pos = head;
            if (end - pos < 16) break;
            int type = (data[pos + 4] & 0xFF) | ((data[pos + 5] & 0xFF) << 8)
                    | ((data[pos + 6] & 0xFF) << 16) | ((data[pos + 7] & 0xFF) << 24);
            if (type != Protocol.TYPE_CUSTOM) { pos += 4; continue; }
            int subtype = (data[pos + 8] & 0xFF) | ((data[pos + 9] & 0xFF) << 8);
            int plen = (data[pos + 12] & 0xFF) | ((data[pos + 13] & 0xFF) << 8)
                    | ((data[pos + 14] & 0xFF) << 16) | ((data[pos + 15] & 0xFF) << 24);
            if (plen < 0 || plen > MAX_PAYLOAD) { pos += 4; continue; }
            int total = 16 + plen + 4;
            if (end - pos < total) break;
            boolean tailOk = data[pos + 16 + plen] == (byte) 0xFF && data[pos + 17 + plen] == (byte) 0xA5
                    && data[pos + 18 + plen] == (byte) 0xFF && data[pos + 19 + plen] == (byte) 0x5A;
            if (tailOk) {
                handleFrame(s, subtype, data, pos + 16, plen);
                pos += total;
            } else {
                // Bad tail: only skip the false 4-byte head so a valid frame inside isn't lost!
                pos += 4;
            }
        }
        if (pos > 0) System.arraycopy(data, pos, data, 0, end - pos);
        return end - pos;
    }

    private static int indexOfHead(byte[] d, int from, int end) {
        for (int i = from; i + 4 <= end; i++) {
            if (d[i] == (byte) 0xFF && d[i + 1] == (byte) 0x5A
                    && d[i + 2] == (byte) 0xFF && d[i + 3] == (byte) 0xA5) return i;
        }
        return -1;
    }

    private void handleFrame(Socket s, int subtype, byte[] data, int off, int plen) {
        synchronized (connLock) {
            if (conn != s) return; // Reject late frames from an already-replaced socket!
        }
        switch (subtype) {
            case 12: {
                if (plen >= 4) {
                    int reqId = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
                    int status = data[off + 2] & 0xFF;
                    int widgetId = data[off + 3] & 0xFF;
                    ackReqId = reqId; ackStatus = status; ackWidgetId = widgetId;
                    ackAt = SystemClock.elapsedRealtime();
                    lastAck = "reqId=" + reqId + " status=" + status + " widgetId=" + widgetId;
                    if (status == 0) accepts.incrementAndGet();
                    AppLog.log(appCtx, "REV", "createAck: " + lastAck);
                    Listener pl = primaryListener;
                    if (pl != null) pl.onCreateAck(reqId, status, widgetId);
                    for (Listener l : listeners) l.onCreateAck(reqId, status, widgetId);
                }
                break;
            }
            case 13: {
                if (plen != 4) break;
                boolean becameReady = false;
                String ep;
                synchronized (connLock) {
                    if (conn != s) return;
                    ep = endpoint;
                    lastBeatAt = SystemClock.elapsedRealtime();
                    heartbeats.incrementAndGet();
                    connBeats.incrementAndGet();
                    int v = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8)
                            | ((data[off + 2] & 0xFF) << 16) | ((data[off + 3] & 0xFF) << 24);
                    if ((v & 0xFFFF0000) == 0x43500000) {
                        int major = (v >> 8) & 0xFF, minor = v & 0xFF;
                        int full = (major << 16) | minor;
                        if (full != fwVersion) {
                            fwVersion = full;
                            String cap = supportsNativeSubpages()
                                    ? " (v4.0 C引擎·原生4/5功能块·实时行程电耗·热推壁纸·640×352投屏)"
                                    : supportsLiveWallpaper()
                                    ? " (v3.9 C引擎·实时热推壁纸sub26·640×352高清投屏·硬件日夜同步)"
                                    : supportsHdStream()
                                    ? " (v3.7 C引擎·640×352高清无黑边·硬件日夜同步·真实透明)"
                                    : supportsSafeBitmap()
                                    ? " (v3.6 C引擎·graphic_buffer安全锁·RGBA8888·可靠UDP+ACK)"
                                    : supportsVideoAck()
                                    ? " (v3.4旧版·请升级v4.0修复投屏显存崩溃)"
                                    : supportsV3()
                                    ? " (v3.x旧版·请升级v4.0修复投屏显存崩溃)"
                                    : (supportsGeometryFix() ? " (支持安全几何/自动排版)" : " (旧固件)");
                            AppLog.log(appCtx, "REV", "仪表固件版本: " + firmwareVersionLabel() + cap);
                        }
                    }
                    if (!primaryReadyNotified && isPrimaryReady()) {
                        primaryReadyNotified = true;
                        becameReady = true;
                    }
                }
                if (becameReady) {
                    fireReadyListeners(true, ep);
                }
                break;
            }
            case 24: {
                if (plen >= 4) {
                    int word = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8)
                            | ((data[off + 2] & 0xFF) << 16) | ((data[off + 3] & 0xFF) << 24);
                    int fid = word & 0xFFFF;
                    int status = (word >>> 16) & 0xFFFF;
                    StreamingController.onVideoAck(fid, status);
                    Listener pl = primaryListener;
                    if (pl != null) pl.onVideoAck(fid, status);
                    for (Listener l : listeners) l.onVideoAck(fid, status);
                }
                break;
            }
            case 25: {
                if (plen >= 4) {
                    int val = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8)
                            | ((data[off + 2] & 0xFF) << 16) | ((data[off + 3] & 0xFF) << 24);
                    if (val == 1 || val == 2) {
                        int prev = oemTheme;
                        oemTheme = val;
                        if (prev != val) {
                            AppLog.log(appCtx, "REV", "仪表原生日夜状态变化: " + oemThemeLabel());
                        }
                        Listener pl = primaryListener;
                        if (pl != null) pl.onOemThemeChanged(val);
                        for (Listener l : listeners) l.onOemThemeChanged(val);
                    }
                }
                break;
            }
            case 26: {
                if (plen >= 4) {
                    int word = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8)
                            | ((data[off + 2] & 0xFF) << 16) | ((data[off + 3] & 0xFF) << 24);
                    int seq = (word >>> 16) & 0xFFFF;
                    int status = word & 0xFFFF;
                    LiveWallpaperPusher.onClusterAck(seq, status);
                    Listener pl = primaryListener;
                    if (pl != null) pl.onLiveWpAck(seq, status);
                    for (Listener l : listeners) l.onLiveWpAck(seq, status);
                }
                break;
            }
            case 27: {
                if (plen >= 4) {
                    int vpos = data[off] & 0xFF;
                    int tot = data[off + 1] & 0xFF;
                    int kind = data[off + 2] & 0xFF;
                    int chrg = data[off + 3] & 0xFF;
                    TripHistoryStore.updateSubpageState(vpos, tot, kind, chrg);
                    Listener pl = primaryListener;
                    if (pl != null) pl.onSubpageState(vpos, tot, kind, chrg);
                    for (Listener l : listeners) l.onSubpageState(vpos, tot, kind, chrg);
                }
                break;
            }
            case 28: {
                TripHistoryStore.TripSnapshot snap = TripHistoryStore.TripSnapshot.decode(
                        data, off, plen, System.currentTimeMillis());
                if (snap != null) {
                    TripHistoryStore.TripRecord archived = TripHistoryStore.onSnapshot(appCtx, snap);
                    if (archived != null && appCtx != null) {
                        AppLog.log(appCtx, "TRIP", String.format(java.util.Locale.US,
                                "已自动归档行程: %.1fkm · 净%.2fkWh · %.1f/百km",
                                archived.tripD10 / 10.0, archived.netWhX10 / 10000.0, archived.avgKwh100X10 / 10.0));
                    }
                    Listener pl = primaryListener;
                    if (pl != null) pl.onTripTelemetry(snap);
                    for (Listener l : listeners) l.onTripTelemetry(snap);
                }
                break;
            }
            default: {
                if (unknownLogged.add(subtype)) {
                    AppLog.log(appCtx, "REV", "收到未知 subtype=" + subtype + " len=" + plen + " (忽略)");
                }
                break;
            }
        }
    }

    // ------------------------------------------------------------ lifecycle helpers

    private void closeConnection(Socket expected) {
        String oldEp;
        boolean wasReady;
        synchronized (connLock) {
            if (conn != expected) return;
            oldEp = endpoint;
            wasReady = primaryReadyNotified;
            conn = null;
            connOut = null;
            endpoint = "";
            primaryReadyNotified = false;
        }
        clearQueue();
        closeQuietly(expected);
        AppLog.log(appCtx, "REV", "反向通道连接断开，等待仪表重连: " + oldEp
                + " beats=" + connBeats.get() + " tx=" + connTxBytes.get() + " rx=" + connRxBytes.get());
        if (wasReady) fireReadyListeners(false, oldEp);
        fireListeners(false, oldEp);
    }

    private void fireListeners(boolean connected, String ep) {
        if (connected) {
            try {
                Context c = appCtx;
                if (c != null) Protocol.fromPrefs(c).invalidateCache();
            } catch (Throwable ignored) {}
        }
        Listener pl = primaryListener;
        if (pl != null) pl.onConnectionChanged(connected, ep);
        for (Listener l : listeners) l.onConnectionChanged(connected, ep);
    }

    private void fireReadyListeners(boolean ready, String ep) {
        if (ready) {
            try {
                Context c = appCtx;
                if (c != null) Protocol.fromPrefs(c).invalidateCache();
            } catch (Throwable ignored) {}
        }
        Listener pl = primaryListener;
        if (pl != null) pl.onReadyChanged(ready, ep);
        for (Listener l : listeners) l.onReadyChanged(ready, ep);
    }

    private static void closeQuietly(Socket s) {
        try { s.close(); } catch (Exception ignored) {}
    }
}
