package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ClusterPad custom protocol (cmd 114 / frame type 0x72) and high-throughput
 * state-coalescing TCP sender with automatic reconnect and state replay.
 *
 * Frame: FF 5A FF A5 | u32 0x72 | u32 subtype | u32 len | payload | FF A5 FF 5A
 *   subtype 1: [id][utf8 text]   -> widget_set_text_utf8
 *   subtype 2: [id]['0'|'1']     -> widget_set_visible_self
 *   subtype 3: [id][#RRGGBB]     -> widget_set_style_str(widget,"text_color",v)
 *   subtype 4: [id][image name]  -> image_base_set_image
 *   subtype 5: [id][#RRGGBB]     -> widget_set_style_str(widget,"bg_color",v)
 *   subtype 6: [id][#RRGGBB]     -> widget_set_style_str(widget,"border_color",v)
 */
public class Protocol {
    public static final int TYPE_CUSTOM = 0x72;
    public static final int ID_DATE = 1, ID_NAV_TURN = 2, ID_NAV_ROAD = 3,
            ID_NAV_REMAIN = 4, ID_NAV_ETA = 5, ID_LYRIC1 = 6, ID_LYRIC2 = 7,
            ID_LYRIC3 = 8, ID_NAV_CARD = 9, ID_DRIVING_BG = 10,
            ID_NAV_ICON = 11, ID_LYRIC_BOX = 12, ID_LYRIC4 = 13, ID_LYRIC5 = 14,
            ID_DYN1 = 15, ID_DYN2 = 16, ID_DYN3 = 17, ID_DYN4 = 18,
            ID_DYN5 = 19, ID_DYN6 = 20, ID_DYN7 = 21, ID_DYN8 = 22,
            ID_LYRIC2B = 23;

    public static final String DEFAULT_HOST = "192.168.2.100";
    public static final int DEFAULT_PORT = 10003;
    public static final String DEFAULT_SRC_IP = "192.168.2.99";

    public static byte[] frame(int subtype, byte[] payload) {
        ByteBuffer b = ByteBuffer.allocate(4 + 12 + payload.length + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 0xFF); b.put((byte) 0x5A); b.put((byte) 0xFF); b.put((byte) 0xA5);
        b.putInt(TYPE_CUSTOM); b.putInt(subtype); b.putInt(payload.length);
        b.put(payload);
        b.put((byte) 0xFF); b.put((byte) 0xA5); b.put((byte) 0xFF); b.put((byte) 0x5A);
        return b.array();
    }

    private static byte[] withId(int id, String s) {
        byte[] t = s.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[1 + t.length];
        p[0] = (byte) id;
        System.arraycopy(t, 0, p, 1, t.length);
        return p;
    }

    public static byte[] setText(int id, String text) { return frame(1, withId(id, text == null ? "" : text)); }
    public static byte[] setVisible(int id, boolean v) { return frame(2, new byte[]{(byte) id, (byte) (v ? '1' : '0')}); }
    public static byte[] setColor(int id, String color) { return frame(3, withId(id, color)); }
    public static byte[] setImage(int id, String name) { return frame(4, withId(id, name)); }
    public static byte[] setBgColor(int id, String color) { return frame(5, withId(id, color)); }
    public static byte[] setBorderColor(int id, String color) { return frame(6, withId(id, color)); }
    /** subtype 7: [id][style key]\0[style value]\0 -> widget_set_style_str(widget,key,value) */
    public static byte[] setStyle(int id, String key, String value) {
        byte[] k = (key == null ? "" : key).getBytes(StandardCharsets.UTF_8);
        byte[] v = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[1 + k.length + 1 + v.length + 1];
        p[0] = (byte) id;
        System.arraycopy(k, 0, p, 1, k.length);
        p[1 + k.length] = 0;
        System.arraycopy(v, 0, p, 2 + k.length, v.length);
        p[2 + k.length + v.length] = 0;
        return frame(7, p);
    }

    /** subtype 8: [id][i16 x][i16 y][i16 w][i16 h]; x/y == -1 skips the move, w/h <= 0 skips the resize */
    public static byte[] setGeometry(int id, int x, int y, int w, int h) {
        ByteBuffer p = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN);
        p.put((byte) id);
        p.putShort((short) x);
        p.putShort((short) y);
        p.putShort((short) w);
        p.putShort((short) h);
        return frame(8, p.array());
    }

    /**
     * subtype 9: [u16 reqId][parentId][type 1=label 2=view 3=image][i16 x][i16 y][i16 w][i16 h][name cstring]
     * The cluster replies with subtype 12 createAck carrying the assigned widget id (ids start at 15).
     */
    public static byte[] createWidget(int reqId, int parentId, int typeCode, int x, int y, int w, int h, String name) {
        String safe = name == null ? "" : name;
        while (safe.getBytes(StandardCharsets.UTF_8).length > 30) safe = safe.substring(0, safe.length() - 1);
        byte[] n = safe.getBytes(StandardCharsets.UTF_8);
        ByteBuffer p = ByteBuffer.allocate(12 + n.length + 1).order(ByteOrder.LITTLE_ENDIAN);
        p.putShort((short) reqId);
        p.put((byte) parentId);
        p.put((byte) typeCode);
        p.putShort((short) x);
        p.putShort((short) y);
        p.putShort((short) w);
        p.putShort((short) h);
        p.put(n);
        p.put((byte) 0);
        return frame(9, p.array());
    }

    /** subtype 10: ASCII "ip:port" target the cluster stores in RAM for its reverse client */
    public static byte[] setReverseTarget(String ip, int port) {
        return frame(10, ((ip == null ? "" : ip.trim()) + ":" + port + "\0").getBytes(StandardCharsets.US_ASCII));
    }

    /** subtype 11: '1'/'0' enables or disables the cluster's reverse client */
    public static byte[] reverseEnable(boolean on) {
        return frame(11, new byte[]{(byte) (on ? '1' : '0')});
    }

    /** subtype 14: [id] -> release a dynamic widget slot (hide + free for reuse). */
    public static byte[] releaseWidget(int id) { return frame(14, new byte[]{(byte) id}); }

    public static Sender fromPrefs(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("cluster_prefs", Context.MODE_PRIVATE);
        String host = sp.getString("host", DEFAULT_HOST);
        int port = sp.getInt("port", DEFAULT_PORT);
        String src = sp.getString("src_ip", DEFAULT_SRC_IP);
        return Sender.getInstance(host, port, src);
    }

    /**
     * Singleton-per-endpoint asynchronous TCP sender with:
     *  - O(1) per-(subtype, widgetId) state deduplication (eliminates redundant traffic)
     *  - Queue coalescing (latest state wins under congestion, zero backlog lag)
     *  - Automatic full state replay on reconnect (never loses lyrics/nav/theme after glitch)
     *  - Routing: while the cluster is connected in through ReverseChannel, batches are
     *    forwarded there as the primary daily path and the legacy client socket is released
     */
    public static class Sender {
        public interface Listener { void onConnectionChanged(boolean connected, String endpoint); }

        private static final Map<String, Sender> POOL = new HashMap<>();
        private static final int MAX_RETRIES = 3;
        private static volatile boolean PAUSED = false;

        public static synchronized void beginExclusive() {
            PAUSED = true;
            List<Sender> list = new ArrayList<>(POOL.values());
            POOL.clear();
            for (Sender s : list) s.shutdownInternal();
        }

        public static synchronized void endExclusive() {
            PAUSED = false;
        }

        private final String host, srcIp;
        private final int port;
        private final Object lock = new Object();
        // Health counters for the connection dashboard (volatile: read from the UI thread)
        private volatile long framesSent = 0, framesDeduped = 0, framesDropped = 0,
                connects = 0, writeErrors = 0;
        // Pending frames coalesced by (subtype << 8 | widgetId) preserving insertion order
        private final LinkedHashMap<Integer, byte[]> pending = new LinkedHashMap<>();
        // Last confirmed state sent on the live socket (for dedupe + reconnect replay)
        private final LinkedHashMap<Integer, byte[]> lastState = new LinkedHashMap<>();
        private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
        private final Thread worker;
        private volatile boolean closed = false;
        private volatile boolean connected = false;
        private volatile Listener primaryListener;
        private volatile String lastError = "";
        private Socket sock;
        private OutputStream out;

        private Sender(String host, int port, String srcIp) {
            this.host = host;
            this.port = port;
            this.srcIp = srcIp == null ? "" : srcIp.trim();
            worker = new Thread(this::run, "clusterpad-sender");
            worker.setDaemon(true);
            worker.start();
        }

        public static synchronized Sender getInstance(String host, int port, String srcIp) {
            String key = host + ":" + port + "@" + (srcIp == null ? "" : srcIp);
            Sender s = POOL.get(key);
            if (s == null || s.closed) {
                s = new Sender(host, port, srcIp);
                POOL.put(key, s);
            }
            return s;
        }

        public void setListener(Listener l) { primaryListener = l; }
        public void addListener(Listener l) { if (l != null) listeners.addIfAbsent(l); }
        public void removeListener(Listener l) { if (l != null) listeners.remove(l); }
        public boolean isConnected() { return connected; }
        public String getLastError() { return lastError; }
        public String endpoint() { return host + ":" + port; }

        // ------------------------------------------------------------ health counters
        public long getFramesSent() { return framesSent; }
        public long getFramesDeduped() { return framesDeduped; }
        public long getFramesDropped() { return framesDropped; }
        public long getConnects() { return connects; }
        public long getWriteErrors() { return writeErrors; }

        /** Extract stable coalescing key (subtype << 8 | widgetId) from a cmd-114 frame. */
        private static int frameKey(byte[] data) {
            if (data == null || data.length < 21) return System.identityHashCode(data);
            int subtype = (data[8] & 0xFF) | ((data[9] & 0xFF) << 8);
            int widgetId = data[16] & 0xFF;
            return (subtype << 8) | widgetId;
        }

        /** A link is usable when either the reverse channel or the legacy client socket is up. */
        private boolean linkUp() { return connected || ReverseChannel.get().isActive(); }

        public void send(byte[] data) {
            if (data == null || closed || PAUSED) return;
            int key = frameKey(data);
            synchronized (lock) {
                if (linkUp()) {
                    byte[] prev = lastState.get(key);
                    if (prev != null && Arrays.equals(prev, data) && !pending.containsKey(key)) {
                        framesDeduped++;
                        return; // already active on cluster
                    }
                }
                pending.put(key, data);
                lock.notifyAll();
            }
        }

        public void sendAll(List<byte[]> frames) {
            if (frames == null || frames.isEmpty() || closed || PAUSED) return;
            synchronized (lock) {
                boolean added = false;
                for (byte[] data : frames) {
                    if (data == null) continue;
                    int key = frameKey(data);
                    if (linkUp()) {
                        byte[] prev = lastState.get(key);
                        if (prev != null && Arrays.equals(prev, data) && !pending.containsKey(key)) {
                            framesDeduped++;
                            continue;
                        }
                    }
                    pending.put(key, data);
                    added = true;
                }
                if (added) lock.notifyAll();
            }
        }

        public void sendAll(byte[][] frames) {
            if (frames == null) return;
            sendAll(Arrays.asList(frames));
        }

        /** Force full state re-push (e.g. after manual reconnect). */
        public void invalidateCache() {
            synchronized (lock) {
                for (Map.Entry<Integer, byte[]> e : lastState.entrySet()) {
                    pending.putIfAbsent(e.getKey(), e.getValue());
                }
                if (!pending.isEmpty()) lock.notifyAll();
            }
        }

        private void setConnected(boolean c) {
            if (connected != c) {
                connected = c;
                Listener pl = primaryListener;
                if (pl != null) pl.onConnectionChanged(c, endpoint());
                for (Listener l : listeners) l.onConnectionChanged(c, endpoint());
            }
        }

        private void run() {
            while (!closed) {
                if (PAUSED) {
                    closeSocket();
                    try { Thread.sleep(150); } catch (InterruptedException ignored) {}
                    continue;
                }
                LinkedHashMap<Integer, byte[]> batch;
                synchronized (lock) {
                    while (pending.isEmpty() && !closed && !PAUSED) {
                        try {
                            lock.wait(1000);
                        } catch (InterruptedException e) {
                            if (closed) break;
                        }
                    }
                    if (closed || PAUSED || pending.isEmpty()) continue;
                    batch = new LinkedHashMap<>(pending);
                    pending.clear();
                }

                // Reverse channel is the primary daily path: forward the batch there,
                // record it into lastState exactly like the legacy path, and release the
                // legacy client so the cluster keeps its FOTA server socket free.
                if (ReverseChannel.get().isActive()) {
                    ReverseChannel rev = ReverseChannel.get();
                    for (byte[] f : batch.values()) rev.send(f);
                    framesSent += batch.size();
                    synchronized (lock) {
                        lastState.putAll(batch);
                    }
                    closeSocket();
                    continue;
                }

                int attempt = 0;
                boolean sentOk = false;
                while (!closed && !PAUSED && attempt < MAX_RETRIES) {
                    try {
                        boolean reconnected = false;
                        if (sock == null) {
                            open();
                            reconnected = true;
                        }
                        if (reconnected) {
                            connects++;
                            // Replay cached state before applying new batch so cluster restores full UI
                            LinkedHashMap<Integer, byte[]> replay = new LinkedHashMap<>();
                            synchronized (lock) {
                                replay.putAll(lastState);
                            }
                            replay.putAll(batch);
                            out.write(buildChunk(replay.values()));
                            out.flush();
                            framesSent += replay.size();
                            synchronized (lock) {
                                lastState.putAll(replay);
                            }
                        } else {
                            out.write(buildChunk(batch.values()));
                            out.flush();
                            framesSent += batch.size();
                            synchronized (lock) {
                                lastState.putAll(batch);
                            }
                        }
                        sentOk = true;
                        break;
                    } catch (Exception e) {
                        lastError = e.toString();
                        writeErrors++;
                        closeSocket();
                        attempt++;
                        if (attempt >= MAX_RETRIES) break;
                        try {
                            Thread.sleep(250L << (attempt - 1)); // 250, 500, 1000 ms
                        } catch (InterruptedException ignored) {
                            if (closed) break;
                        }
                    }
                }
                if (!sentOk && !closed) {
                    framesDropped += batch.size();
                    // Remember latest desired state so it replays cleanly when connection recovers
                    synchronized (lock) {
                        lastState.putAll(batch);
                    }
                }
            }
            closeSocket();
        }

        private static byte[] buildChunk(java.util.Collection<byte[]> batch) {
            int n = 0;
            for (byte[] f : batch) n += f.length;
            byte[] all = new byte[n];
            int p = 0;
            for (byte[] f : batch) {
                System.arraycopy(f, 0, all, p, f.length);
                p += f.length;
            }
            return all;
        }

        private void open() throws IOException {
            Socket s = new Socket();
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setSoLinger(true, 0);
            if (!srcIp.isEmpty()) {
                try {
                    s.bind(new InetSocketAddress(srcIp, 0));
                } catch (Exception ignored) {
                }
            }
            s.connect(new InetSocketAddress(host, port), 2000);
            sock = s;
            out = s.getOutputStream();
            lastError = "";
            setConnected(true);
        }

        private void closeSocket() {
            setConnected(false);
            if (sock != null) {
                try { sock.close(); } catch (Exception ignored) {}
            }
            sock = null;
            out = null;
        }

        public void shutdown() {
            synchronized (Sender.class) {
                for (Map.Entry<String, Sender> e : new ArrayList<>(POOL.entrySet())) {
                    if (e.getValue() == this) POOL.remove(e.getKey());
                }
            }
            shutdownInternal();
        }

        private void shutdownInternal() {
            closed = true;
            synchronized (lock) {
                lock.notifyAll();
            }
            worker.interrupt();
            closeSocket();
        }
    }
}
