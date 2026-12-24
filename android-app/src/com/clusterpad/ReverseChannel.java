package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Reverse control channel: the app LISTENS on TCP port rev_port (default 10004,
 * bound to 0.0.0.0) and the cluster firmware actively connects in. Both directions
 * use the same cmd-114 framing as Protocol:
 *   FF 5A FF A5 | u32 0x72 | u32 subtype | u32 len | payload | FF A5 FF 5A
 *
 * While active, this channel is the primary daily data path (Protocol.Sender
 * forwards its batches here and releases its legacy client socket); the legacy
 * outbound link stays as fallback and for firmware flashing.
 *
 * Cluster->app frames handled here:
 *   subtype 12 createAck: [u16 reqId][u8 status 0=ok 1=fail 2=no free slot][u8 assignedId]
 *   subtype 13 heartbeat: [u32 uptimeSec] every ~3s; 15s without one closes the link
 *                          (the cluster reconnects within seconds).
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
    private static final long HEARTBEAT_TIMEOUT_MS = 15000;

    private static final ReverseChannel INSTANCE = new ReverseChannel();

    public static ReverseChannel get() { return INSTANCE; }

    private final Object connLock = new Object();
    private final Object queueLock = new Object();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    // unknown cluster->app subtypes are logged once each per connection
    private final Set<Integer> unknownLogged = Collections.synchronizedSet(new HashSet<Integer>());

    private volatile Listener primaryListener;
    private volatile boolean started = false;
    private volatile ServerSocket server;
    private volatile Socket conn;         // active cluster connection, null when none
    private volatile OutputStream connOut;
    private final Object writeLock = new Object();
    private volatile String endpoint = "";
    private volatile long lastBeatAt;
    private volatile String lastAck = "";
    // Health counters + structured last createAck (read from the UI thread)
    private volatile long framesDropped = 0, heartbeats = 0, accepts = 0;
    private volatile int ackReqId = -1, ackStatus = -1, ackWidgetId = -1;
    private volatile long ackAt = 0;
    private volatile int listenPort = DEFAULT_PORT;
    private Context appCtx;

    private ReverseChannel() {}

    /** Idempotently start the listener; safe to call from any thread. */
    public synchronized void ensureStarted(Context ctx) {
        if (ctx == null || started) return;
        appCtx = ctx.getApplicationContext();
        SharedPreferences sp = appCtx.getSharedPreferences("cluster_prefs", Context.MODE_PRIVATE);
        int port = sp.getInt("rev_port", DEFAULT_PORT);
        listenPort = port;
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(port));
            server = ss;
        } catch (IOException e) {
            AppLog.log(appCtx, "REV", "反向通道监听失败 port=" + port + ": " + e.getMessage());
            return; // stay stopped so the next ensureStarted() can retry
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
        AppLog.log(appCtx, "REV", "反向通道已监听 0.0.0.0:" + port);
    }

    public boolean isActive() { return conn != null; }
    /** Port the listener is bound to (may differ from the default via the rev_port pref). */
    public int getPort() { return listenPort; }
    public String endpoint() { return endpoint; }

    /** Last received subtype 12 createAck, formatted for debugging. */
    public String lastCreateAck() { return lastAck; }

    // ------------------------------------------------------------ health / ack accessors
    public long getFramesDropped() { return framesDropped; }
    public long getHeartbeatCount() { return heartbeats; }
    public long getAcceptCount() { return accepts; }
    /** Milliseconds since the last subtype 13 heartbeat, or -1 when none was ever received. */
    public long heartbeatAgeMs() {
        long t = lastBeatAt;
        return t <= 0 ? -1 : SystemClock.elapsedRealtime() - t;
    }
    /** Structured last createAck; returns false when none was received yet. */
    public boolean lastAckFields(int[] out3) {
        if (ackStatus < 0 || out3 == null || out3.length < 3) return false;
        out3[0] = ackReqId; out3[1] = ackStatus; out3[2] = ackWidgetId;
        return true;
    }
    /** Widget id assigned for the given create request, or -1 when unknown/not yet acked. */
    public int ackWidgetIdFor(int reqId) {
        return (ackReqId == reqId && ackStatus == 0) ? ackWidgetId : -1;
    }

    public void setListener(Listener l) { primaryListener = l; }
    public void addListener(Listener l) { if (l != null) listeners.addIfAbsent(l); }
    public void removeListener(Listener l) { if (l != null) listeners.remove(l); }

    /**
     * Queue a frame for the active cluster connection (non-blocking; dropped when no
     * link is up). Actual writes happen on the dedicated writer thread only.
     */
    public void send(byte[] frame) {
        if (frame == null || !started) return;
        synchronized (queueLock) {
            queue.addLast(frame);
            while (queue.size() > MAX_QUEUE) {
                queue.pollFirst();
                framesDropped++;
            }
            queueLock.notifyAll();
        }
    }

    // ------------------------------------------------------------ threads

    private void acceptLoop() {
        while (started) {
            Socket s;
            try {
                s = server.accept();
            } catch (IOException e) {
                if (started) {
                    AppLog.log(appCtx, "REV", "accept 失败: " + e.getMessage());
                    try { Thread.sleep(500); } catch (InterruptedException ie) { return; }
                }
                continue;
            }
            try { s.setTcpNoDelay(true); } catch (Exception ignored) {}
            String peer = String.valueOf(s.getRemoteSocketAddress());
            if (peer.startsWith("/")) peer = peer.substring(1);
            replaceConnection(s, peer);
        }
    }

    /** Newest cluster connection wins: drop the previous one and switch over. */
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
            unknownLogged.clear();
        }
        if (old != null) closeQuietly(old);
        Thread reader = new Thread(() -> readLoop(s), "clusterpad-rev-read");
        reader.setDaemon(true);
        reader.start();
        AppLog.log(appCtx, "REV", "反向通道连接: " + peer + (old != null ? " (替换旧连接)" : ""));
        fireListeners(true, peer);
    }

    private void readLoop(Socket s) {
        // buffer big enough for one max frame (16 + 4096 + 4) plus a split head
        byte[] buf = new byte[MAX_PAYLOAD + 512];
        int len = 0;
        try {
            InputStream in = s.getInputStream();
            while (started && conn == s) {
                if (buf.length - len <= 0) len = 0; // defensive: never call read() with len 0
                int n = in.read(buf, len, buf.length - len);
                if (n < 0) break;
                len = consume(s, buf, len + n);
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
                    try { queueLock.wait(1000); } catch (InterruptedException e) { return; }
                }
                if (!queue.isEmpty()) {
                    // coalesce whatever is queued into a single write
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
                }
            }
            if (chunk == null) continue;
            OutputStream out = connOut;
            if (out == null) { // no active link: drop (callers normally check isActive() first)
                framesDropped += framesInChunk;
                continue;
            }
            try {
                synchronized (writeLock) {
                    out.write(chunk);
                    out.flush();
                }
            } catch (IOException e) {
                framesDropped += framesInChunk;
                Socket c = conn;
                if (c != null) closeConnection(c);
            }
        }
    }

    /**
     * Low-latency direct write for oversized payloads (video mirror frames).
     * Blocks until the bytes are handed to the socket; safe to call from any thread.
     */
    public boolean writeDirect(byte[] data) {
        if (!started || data == null) return false;
        synchronized (writeLock) {
            OutputStream o = connOut;
            if (o == null) return false;
            try {
                o.write(data);
                o.flush();
                return true;
            } catch (IOException e) {
                Socket c = conn;
                if (c != null) closeConnection(c);
                return false;
            }
        }
    }

    private void watchdogLoop() {
        while (started) {
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
            Socket c = conn;
            if (c != null && SystemClock.elapsedRealtime() - lastBeatAt > HEARTBEAT_TIMEOUT_MS) {
                AppLog.log(appCtx, "REV", "心跳超时 (>15s)，断开等待仪表重连: " + endpoint);
                closeConnection(c);
            }
        }
    }

    // ------------------------------------------------------------ framing

    /**
     * Parses complete frames out of data[0..len) in place, resyncing on garbage by
     * rescanning for the frame head and dropping anything beyond the payload cap.
     * Returns the number of bytes to retain (partial frame tail, or up to 3 bytes
     * of a possibly split head).
     */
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
            if (end - pos < 16) break; // partial header, wait for more bytes
            int subtype = (data[pos + 8] & 0xFF) | ((data[pos + 9] & 0xFF) << 8);
            int plen = (data[pos + 12] & 0xFF) | ((data[pos + 13] & 0xFF) << 8)
                    | ((data[pos + 14] & 0xFF) << 16) | ((data[pos + 15] & 0xFF) << 24);
            if (plen < 0 || plen > MAX_PAYLOAD) { pos++; continue; } // garbage: resync
            int total = 16 + plen + 4;
            if (end - pos < total) break; // partial frame, wait for the rest
            boolean tailOk = data[pos + 16 + plen] == (byte) 0xFF && data[pos + 17 + plen] == (byte) 0xA5
                    && data[pos + 18 + plen] == (byte) 0xFF && data[pos + 19 + plen] == (byte) 0x5A;
            if (tailOk) {
                handleFrame(s, subtype, data, pos + 16, plen);
            }
            pos += total; // bad tail: skip the whole block either way and resync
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
            case 12: { // createAck: [u16 reqId][u8 status][u8 assignedId]
                if (plen >= 4) {
                    int reqId = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
                    int status = data[off + 2] & 0xFF;
                    int widgetId = data[off + 3] & 0xFF;
                    ackReqId = reqId; ackStatus = status; ackWidgetId = widgetId;
                    ackAt = SystemClock.elapsedRealtime();
                    lastAck = "reqId=" + reqId + " status=" + status + " widgetId=" + widgetId;
                    if (status == 0) accepts++;
                    AppLog.log(appCtx, "REV", "createAck: " + lastAck);
                    Listener pl = primaryListener;
                    if (pl != null) pl.onCreateAck(reqId, status, widgetId);
                    for (Listener l : listeners) l.onCreateAck(reqId, status, widgetId);
                }
                break;
            }
            case 13: { // heartbeat: [u32 uptimeSec]
                lastBeatAt = SystemClock.elapsedRealtime();
                heartbeats++;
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
        synchronized (connLock) {
            if (conn != expected) return; // already replaced or closed
            conn = null;
            connOut = null;
            endpoint = "";
        }
        closeQuietly(expected);
        AppLog.log(appCtx, "REV", "反向通道连接断开，等待仪表重连");
        fireListeners(false, "");
    }

    private void fireListeners(boolean connected, String ep) {
        Listener pl = primaryListener;
        if (pl != null) pl.onConnectionChanged(connected, ep);
        for (Listener l : listeners) l.onConnectionChanged(connected, ep);
        if (connected) {
            // the cluster may have missed frames while the link was down: force full state replay
            try {
                Context c = appCtx;
                if (c != null) Protocol.fromPrefs(c).invalidateCache();
            } catch (Throwable ignored) {}
        }
    }

    private static void closeQuietly(Socket s) {
        try { s.close(); } catch (Exception ignored) {}
    }
}
