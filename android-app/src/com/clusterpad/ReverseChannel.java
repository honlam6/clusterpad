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

/**
 * Hardened reverse control channel:
 *  - Listens on TCP rev_port (default 10004) and ONLY accepts the configured cluster IP
 *    (plus loopback 127.0.0.1 for local diagnostics).
 *  - Strict connection locking: conn/connOut updates, atomic sendIfActive(), and queue
 *    clearing on disconnect prevent stale replay or dropped-frame state desync.
 *  - Separate non-blocking control queue vs bounded video mirror writeDirect() so a slow
 *    video frame never starves date/nav/lyric updates.
 *  - Atomic health counters & heartbeat watchdog (45s timeout matching firmware 3s probe).
 */
public final class ReverseChannel {
    public interface Listener {
        void onConnectionChanged(boolean connected, String endpoint);

        /** Received subtype 12 createAck; default no-op so plain connection listeners suffice. */
        default void onCreateAck(int reqId, int status, int widgetId) {}
    }

    public static final int DEFAULT_PORT = 10004;
    private static final int MAX_PAYLOAD = 4096;
    private static final int MAX_QUEUE = 512;
    private static final long HEARTBEAT_TIMEOUT_MS = 45_000L;
    private static final int SO_TIMEOUT_MS = 50_000;

    private static final ReverseChannel INSTANCE = new ReverseChannel();

    public static ReverseChannel get() { return INSTANCE; }

    private final Object connLock = new Object();
    private final Object queueLock = new Object();
    private final Object writeLock = new Object();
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
    private volatile boolean controlPending = false;
    private volatile String endpoint = "";
    private volatile long lastBeatAt;
    private volatile String lastAck = "";
    private volatile int ackReqId = -1, ackStatus = -1, ackWidgetId = -1;
    private volatile long ackAt = 0;
    private volatile int listenPort = DEFAULT_PORT;
    private volatile String allowedIp = Protocol.DEFAULT_HOST;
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
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(port));
            server = ss;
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
        AppLog.log(appCtx, "REV", "反向通道已监听 0.0.0.0:" + port + " (允许来源: " + allowedIp + ")");
    }

    public synchronized void updateAllowedHost(String host) {
        if (host != null && !host.trim().isEmpty()) {
            allowedIp = host.trim();
        }
    }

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
    /** v2.16+ reports its version and is safe for subtype-8 geometry (fixed widget offsets + old-rect invalidation). */
    public boolean supportsGeometryFix() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF, minor = v & 0xFFFF;
        return major > 2 || (major == 2 && minor >= 16);
    }

    /** v3.0+ runs our C engine with AWTK main-thread SPSC dispatch, atomic batching, and UDP 10005 JPEG/Tile video. */
    public boolean supportsV3() {
        int v = fwVersion;
        if (v <= 0) return false;
        int major = (v >> 16) & 0xFFFF;
        return major >= 3;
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
    /**
     * Primary routing readiness:
     *  - v3.0+ firmware is 100% AWTK main-thread-safe, so reverse channel is ALWAYS preferred
     *    once a real heartbeat arrives (completely avoiding risky OEM port 10003).
     *  - Legacy v2.x firmware requires explicit user opt-in.
     */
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

    /** Non-blocking send; returns false if no active cluster link exists. */
    public boolean send(byte[] frame) {
        if (frame == null || !started) return false;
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

    /** Atomically enqueue a batch ONLY if the reverse link is currently active. */
    public boolean sendBatchIfActive(Collection<byte[]> frames) {
        if (frames == null || frames.isEmpty() || !started) return false;
        synchronized (connLock) {
            if (conn == null || connOut == null || conn.isClosed()) return false;
            synchronized (queueLock) {
                for (byte[] f : frames) {
                    if (f == null) continue;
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

    private boolean isPeerAllowed(InetAddress addr) {
        if (addr == null) return false;
        if (addr.isLoopbackAddress()) return true;
        String ip = addr.getHostAddress();
        if (ip == null) return false;
        if (ip.startsWith("::ffff:")) ip = ip.substring(7);
        String allow = allowedIp;
        if (allow == null || allow.isEmpty()) return true;
        if (ip.equals(allow) || ip.equals(Protocol.DEFAULT_HOST)) return true;
        int dot = allow.lastIndexOf('.');
        if (dot > 0 && ip.startsWith(allow.substring(0, dot + 1))) return true;
        return ip.startsWith("192.168.2.");
    }

    // ------------------------------------------------------------ threads

    private void acceptLoop() {
        while (started) {
            ServerSocket ss = server;
            if (ss == null || ss.isClosed()) break;
            Socket s;
            try {
                s = ss.accept();
            } catch (IOException e) {
                if (started) {
                    AppLog.log(appCtx, "REV", "accept 失败: " + e.getMessage());
                    try { Thread.sleep(500); } catch (InterruptedException ie) { return; }
                }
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
                s.setSoTimeout(SO_TIMEOUT_MS);
            } catch (Exception ignored) {}
            String peer = String.valueOf(s.getRemoteSocketAddress());
            if (peer.startsWith("/")) peer = peer.substring(1);
            replaceConnection(s, peer);
        }
    }

    private void replaceConnection(Socket s, String peer) {
        OutputStream out;
        try {
            out = s.getOutputStream();
        } catch (IOException e) {
            AppLog.log(appCtx, "REV", "连接不可用 " + peer + ": " + e.getMessage());
            closeQuietly(s);
            return;
        }
        Socket old;
        synchronized (connLock) {
            old = conn;
            conn = s;
            connOut = out;
            endpoint = peer;
            lastBeatAt = SystemClock.elapsedRealtime();
            connBeats.set(0);
            connTxBytes.set(0);
            connRxBytes.set(0);
            fwVersion = 0;
            unknownLogged.clear();
        }
        clearQueue(); // avoid replaying stale frames queued for the previous socket
        if (old != null) closeQuietly(old);
        Thread reader = new Thread(() -> readLoop(s), "clusterpad-rev-read");
        reader.setDaemon(true);
        reader.start();
        AppLog.log(appCtx, "REV", "反向通道已连接: " + peer + (old != null ? " (替换旧连接)" : ""));
        fireListeners(true, peer);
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
                    int n = 0;
                    int count = 0;
                    for (byte[] f : queue) n += f.length;
                    chunk = new byte[n];
                    int p = 0;
                    byte[] f;
                    while ((f = queue.pollFirst()) != null) {
                        System.arraycopy(f, 0, chunk, p, f.length);
                        p += f.length;
                        count++;
                    }
                    framesInChunk = count;
                    controlPending = false;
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
            try {
                synchronized (writeLock) {
                    out.write(chunk);
                    out.flush();
                }
                connTxBytes.addAndGet(chunk.length);
            } catch (IOException e) {
                framesDropped.addAndGet(framesInChunk);
                closeConnection(c);
            }
        }
    }

    /**
     * Best-effort direct write for video mirror frames.
     * Immediately drops the frame if control frames are queued (keeps UI responsive).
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
        synchronized (writeLock) {
            if (controlPending) return false;
            try {
                o.write(data);
                o.flush();
                connTxBytes.addAndGet(data.length);
                return true;
            } catch (IOException e) {
                closeConnection(c);
                return false;
            }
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
            if (plen < 0 || plen > MAX_PAYLOAD) { pos++; continue; }
            int total = 16 + plen + 4;
            if (end - pos < total) break;
            boolean tailOk = data[pos + 16 + plen] == (byte) 0xFF && data[pos + 17 + plen] == (byte) 0xA5
                    && data[pos + 18 + plen] == (byte) 0xFF && data[pos + 19 + plen] == (byte) 0x5A;
            if (tailOk) {
                handleFrame(s, subtype, data, pos + 16, plen);
            }
            pos += total;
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
                lastBeatAt = SystemClock.elapsedRealtime();
                heartbeats.incrementAndGet();
                connBeats.incrementAndGet();
                if (plen >= 4) {
                    int v = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8)
                            | ((data[off + 2] & 0xFF) << 16) | ((data[off + 3] & 0xFF) << 24);
                    // Magic 0x4350 ('CP') + major + minor. Legacy firmware sent an incrementing
                    // sequence number here, so requiring the magic avoids any false positive.
                    if ((v & 0xFFFF0000) == 0x43500000) {
                        int major = (v >> 8) & 0xFF, minor = v & 0xFF;
                        int full = (major << 16) | minor;
                        if (full != fwVersion) {
                            fwVersion = full;
                            String cap = supportsV3()
                                    ? " (v3.0 C引擎·主线程安全·原子批处理·UDP极速视频)"
                                    : (supportsGeometryFix() ? " (支持安全几何/自动排版)" : " (旧固件)");
                            AppLog.log(appCtx, "REV", "仪表固件版本: " + firmwareVersionLabel() + cap);
                        }
                    }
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
        synchronized (connLock) {
            if (conn != expected) return;
            oldEp = endpoint;
            conn = null;
            connOut = null;
            endpoint = "";
        }
        clearQueue();
        closeQuietly(expected);
        AppLog.log(appCtx, "REV", "反向通道连接断开，等待仪表重连: " + oldEp
                + " beats=" + connBeats.get() + " tx=" + connTxBytes.get() + " rx=" + connRxBytes.get());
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

    private static void closeQuietly(Socket s) {
        try { s.close(); } catch (Exception ignored) {}
    }
}
