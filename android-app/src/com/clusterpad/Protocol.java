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
            ID_LYRIC2B = 23, ID_STREAM = 24,
            ID_NAV_BG = 25, ID_MAP_MASK = 26, ID_PILL_BG = 27,
            ID_ALBUM_ART = 28, ID_ALBUM_FRAME = 29, ID_SONG_TITLE = 30, ID_SONG_ARTIST = 31;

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

    /** subtype 15 (v3.0+): [id][u8 opacity 0..255] -> smooth widget opacity. */
    public static byte[] setOpacity(int id, int opacity) {
        int v = Math.max(0, Math.min(255, opacity));
        return frame(15, new byte[]{(byte) id, (byte) v});
    }

    /** subtype 21: stream control (0=off, 1=Borderless PiP, 2=Fullscreen). */
    public static byte[] streamControl(int mode) {
        return frame(21, new byte[]{(byte) mode});
    }

    /** subtype 21 with explicit rect: [u8 mode][i16 x][i16 y][i16 w][i16 h]. */
    public static byte[] streamControl(int mode, int x, int y, int w, int h) {
        ByteBuffer p = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN);
        p.put((byte) mode);
        p.putShort((short) x);
        p.putShort((short) y);
        p.putShort((short) w);
        p.putShort((short) h);
        return frame(21, p.array());
    }

    /** subtype 23 (v3.1+): live 96x96 album cover art [u16 w][u16 h][Baseline JPEG bytes]. */
    public static byte[] albumArt(byte[] wrappedJpeg) {
        return frame(23, wrappedJpeg);
    }

    /** subtype 26 (v3.9+): live uploaded wallpaper begin [op=0][u16 seq][u16 w][u16 h][u32 len][u32 crc32]. */
    public static byte[] liveWpBegin(int seq, int w, int h, int totalLen, int crc32) {
        ByteBuffer p = ByteBuffer.allocate(15).order(ByteOrder.LITTLE_ENDIAN);
        p.put((byte) 0);
        p.putShort((short) (seq & 0xFFFF));
        p.putShort((short) (w & 0xFFFF));
        p.putShort((short) (h & 0xFFFF));
        p.putInt(totalLen);
        p.putInt(crc32);
        return frame(26, p.array());
    }

    /** subtype 26 (v3.9+): live uploaded wallpaper chunk [op=1][u32 offset][data...]. */
    public static byte[] liveWpChunk(int offset, byte[] data, int srcOff, int len) {
        ByteBuffer p = ByteBuffer.allocate(5 + len).order(ByteOrder.LITTLE_ENDIAN);
        p.put((byte) 1);
        p.putInt(offset);
        p.put(data, srcOff, len);
        return frame(26, p.array());
    }

    /** subtype 26 (v3.9+): live uploaded wallpaper commit [op=2]. */
    public static byte[] liveWpCommit() {
        return frame(26, new byte[]{2});
    }

    /** subtype 26 (v3.9+): restore OEM wallpaper [op=3][u16 seq][u8 theme: 1=Bg_1 night, 2=Bg_2 day]. */
    public static byte[] liveWpClear(int seq, int theme) {
        ByteBuffer p = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        p.put((byte) 3);
        p.putShort((short) (seq & 0xFFFF));
        p.put((byte) (theme == 1 ? 1 : 2));
        return frame(26, p.array());
    }

    /** subtype 27 (v4.0+): configure native subpage ring [op=0][u8 flags (bit0=lyric, bit1=trip)][u8 hideGlobal]. */
    public static byte[] subpageConfig(int flags, boolean hideGlobalLyric) {
        return frame(27, new byte[]{0, (byte) (flags & 0x03), (byte) (hideGlobalLyric ? 1 : 0)});
    }

    /** subtype 27 (v4.0+): jump directly to virtual subpage [op=1][u8 targetPos]. */
    public static byte[] subpageJump(int targetPos) {
        return frame(27, new byte[]{1, (byte) Math.max(0, targetPos)});
    }

    /** subtype 27 (v4.0+): update native lyric progress bar & timers [op=2][u16 permille][u16 posSec][u16 durSec]. */
    public static byte[] lyricProgress(int permille, int posSec, int durSec) {
        int pm = Math.max(0, Math.min(1000, permille));
        int ps = Math.max(0, Math.min(65535, posSec));
        int ds = Math.max(0, Math.min(65535, durSec));
        ByteBuffer p = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN);
        p.put((byte) 2);
        p.putShort((short) pm);
        p.putShort((short) ps);
        p.putShort((short) ds);
        return frame(27, p.array());
    }

    /** subtype 27 (v4.0+): reset cluster trip/energy accumulator [op=3]. */
    public static byte[] tripReset() {
        return frame(27, new byte[]{3});
    }

    /**
     * subtype 22 (v3.0+): Atomic Batch Commit! Packs multiple framed control messages
     * into one atomic AWTK main-thread transaction (coalesced single invalidate, zero flicker).
     */
    public static byte[] packAtomicBatch(java.util.Collection<byte[]> frames) {
        if (frames == null || frames.isEmpty()) return null;
        int total = 0;
        int count = 0;
        for (byte[] f : frames) {
            if (f == null || f.length < 20) continue;
            if (!isBatchableControlFrame(f)) return null;
            int plen = (f[12] & 0xFF) | ((f[13] & 0xFF) << 8)
                    | ((f[14] & 0xFF) << 16) | ((f[15] & 0xFF) << 24);
            if (total + 3 + plen > 1900) return null; // Keep well under 2048B firmware message buffer
            total += 3 + plen;
            count++;
        }
        if (count < 2) return null;
        return buildBatchFrame(frames, total);
    }

    /**
     * Splits an arbitrary collection of frames into atomic batches for batchable control frames
     * while preserving non-batchable frames (e.g. albumArt sub 23) as standalone frames in order.
     */
    public static List<byte[]> packAtomicBatches(java.util.Collection<byte[]> frames) {
        List<byte[]> out = new ArrayList<>();
        if (frames == null || frames.isEmpty()) return out;
        List<byte[]> acc = new ArrayList<>();
        int accBytes = 0;
        for (byte[] f : frames) {
            if (f == null || f.length < 20) continue;
            if (!isBatchableControlFrame(f)) {
                flushBatchAcc(acc, accBytes, out);
                acc.clear();
                accBytes = 0;
                out.add(f);
                continue;
            }
            int plen = (f[12] & 0xFF) | ((f[13] & 0xFF) << 8);
            int entryLen = 3 + plen;
            if (!acc.isEmpty() && accBytes + entryLen > 1900) {
                flushBatchAcc(acc, accBytes, out);
                acc.clear();
                accBytes = 0;
            }
            acc.add(f);
            accBytes += entryLen;
        }
        flushBatchAcc(acc, accBytes, out);
        return out;
    }

    private static boolean isBatchableControlFrame(byte[] f) {
        if (f == null || f.length < 20) return false;
        int sub = (f[8] & 0xFF) | ((f[9] & 0xFF) << 8);
        int plen = (f[12] & 0xFF) | ((f[13] & 0xFF) << 8)
                | ((f[14] & 0xFF) << 16) | ((f[15] & 0xFF) << 24);
        if (sub <= 0 || sub == 10 || sub == 11 || sub == 20 || sub == 22 || sub == 23 || sub == 26 || sub == 27) return false;
        return plen >= 0 && plen <= 1850 && plen + 20 == f.length;
    }

    private static void flushBatchAcc(List<byte[]> acc, int accBytes, List<byte[]> out) {
        if (acc.isEmpty()) return;
        if (acc.size() == 1) {
            out.add(acc.get(0));
        } else {
            out.add(buildBatchFrame(acc, accBytes));
        }
    }

    private static byte[] buildBatchFrame(java.util.Collection<byte[]> frames, int total) {
        byte[] payload = new byte[total];
        int p = 0;
        for (byte[] f : frames) {
            if (f == null || f.length < 20) continue;
            int sub = f[8] & 0xFF;
            int plen = (f[12] & 0xFF) | ((f[13] & 0xFF) << 8);
            payload[p++] = (byte) sub;
            payload[p++] = (byte) (plen & 0xFF);
            payload[p++] = (byte) ((plen >> 8) & 0xFF);
            System.arraycopy(f, 16, payload, p, plen);
            p += plen;
        }
        return frame(22, payload);
    }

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

        /** Non-destructive exclusive pause: closes legacy sockets while preserving lastState & listeners! */
        public static synchronized void beginExclusive() {
            PAUSED = true;
            for (Sender s : POOL.values()) {
                s.pauseInternal();
            }
        }

        /** Resume all pooled Senders and replay their preserved state on reconnect. */
        public static synchronized void endExclusive() {
            PAUSED = false;
            for (Sender s : POOL.values()) {
                s.resumeInternal();
            }
        }

        private final String host, srcIp;
        private final int port;
        private final Object lock = new Object();
        private final java.util.concurrent.atomic.AtomicLong framesSent = new java.util.concurrent.atomic.AtomicLong();
        private final java.util.concurrent.atomic.AtomicLong framesDeduped = new java.util.concurrent.atomic.AtomicLong();
        private final java.util.concurrent.atomic.AtomicLong framesDropped = new java.util.concurrent.atomic.AtomicLong();
        private final java.util.concurrent.atomic.AtomicLong connects = new java.util.concurrent.atomic.AtomicLong();
        private final java.util.concurrent.atomic.AtomicLong writeErrors = new java.util.concurrent.atomic.AtomicLong();
        // Pending frames coalesced by (subtype, widgetId, styleKeyHash) preserving insertion order
        private final LinkedHashMap<Long, byte[]> pending = new LinkedHashMap<>();
        // Last desired state (for reconnect replay)
        private final LinkedHashMap<Long, byte[]> lastState = new LinkedHashMap<>();
        // Last confirmed state actually written to a live socket (used for dedupe ONLY)
        private final LinkedHashMap<Long, byte[]> confirmedState = new LinkedHashMap<>();
        private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
        private final Thread worker;
        private volatile boolean closed = false;
        private volatile boolean connected = false;
        private volatile Listener primaryListener;
        private volatile String lastError = "";
        private volatile long nextLegacyAttemptAt = 0;
        private volatile long legacyBackoffMs = 1000;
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
        public long getFramesSent() { return framesSent.get(); }
        public long getFramesDeduped() { return framesDeduped.get(); }
        public long getFramesDropped() { return framesDropped.get(); }
        public long getConnects() { return connects.get(); }
        public long getWriteErrors() { return writeErrors.get(); }

        /**
         * Semantic coalescing key (public for unit testing):
         *  - Global singleton commands (10 setReverseTarget, 11 reverseEnable, 21 streamControl, 23 albumArt):
         *    keyed ONLY by subtype so latest state ALWAYS overwrites older state cleanly!
         *  - subtype 9 (createWidget): keyed by full 16-bit reqId so distinct requests never collide.
         *  - subtype 7 (setStyle): (subtype << 40) | (widgetId << 32) | styleKeyHash
         *  - Widget-addressed commands (1..6, 8, 14, 15): (subtype << 40) | (widgetId << 32)
         */
        public static long frameKey(byte[] data) {
            if (data == null || data.length < 21) return System.identityHashCode(data) & 0xFFFFFFFFL;
            long subtype = (data[8] & 0xFFL) | ((data[9] & 0xFFL) << 8);
            if (subtype == 10 || subtype == 11 || subtype == 21 || subtype == 23) {
                return (subtype << 40);
            }
            if (subtype == 9 && data.length >= 22) {
                long reqId = (data[16] & 0xFFL) | ((data[17] & 0xFFL) << 8);
                return (subtype << 40) | reqId;
            }
            long widgetId = data[16] & 0xFFL;
            long subKey = 0;
            if (subtype == 7 && data.length > 22) {
                long h = 0x811c9dc5L;
                int end = data.length - 4;
                for (int i = 17; i < end && data[i] != 0; i++) {
                    h ^= (data[i] & 0xFFL);
                    h = (h * 0x01000193L) & 0xFFFFFFFFL;
                }
                subKey = h;
            }
            return (subtype << 40) | (widgetId << 32) | subKey;
        }

        private boolean linkUp() { return connected || ReverseChannel.get().isActive(); }

        public void send(byte[] data) {
            send(data, false);
        }

        /** Send bypassing dedup cache (e.g. periodic date visibility assertion after boot). */
        public void sendForce(byte[] data) {
            send(data, true);
        }

        private void send(byte[] data, boolean force) {
            if (data == null || closed || PAUSED) return;
            long key = frameKey(data);
            synchronized (lock) {
                if (force) {
                    nextLegacyAttemptAt = 0;
                    legacyBackoffMs = 1000;
                } else if (linkUp()) {
                    byte[] prev = confirmedState.get(key);
                    if (prev != null && Arrays.equals(prev, data) && !pending.containsKey(key)) {
                        framesDeduped.incrementAndGet();
                        return;
                    }
                }
                pending.put(key, data);
                lock.notifyAll();
            }
        }

        public void sendAll(List<byte[]> frames) {
            sendAll(frames, false);
        }

        public void sendAllForce(List<byte[]> frames) {
            sendAll(frames, true);
        }

        private void sendAll(List<byte[]> frames, boolean force) {
            if (frames == null || frames.isEmpty() || closed || PAUSED) return;
            synchronized (lock) {
                if (force) {
                    nextLegacyAttemptAt = 0;
                    legacyBackoffMs = 1000;
                }
                boolean added = false;
                for (byte[] data : frames) {
                    if (data == null) continue;
                    long key = frameKey(data);
                    if (!force && linkUp()) {
                        byte[] prev = confirmedState.get(key);
                        if (prev != null && Arrays.equals(prev, data) && !pending.containsKey(key)) {
                            framesDeduped.incrementAndGet();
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
            sendAll(Arrays.asList(frames), false);
        }

        /** Force full state re-push (e.g. after manual reconnect or reverse link up). */
        public void invalidateCache() {
            synchronized (lock) {
                confirmedState.clear();
                for (Map.Entry<Long, byte[]> e : lastState.entrySet()) {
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
                LinkedHashMap<Long, byte[]> batch;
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

                // Route through ReverseChannel (TCP 10004) whenever v3.0+ is detected (100% AWTK
                // main-thread-safe, zero risk to OEM port 10003) OR when explicitly enabled.
                ReverseChannel rev = ReverseChannel.get();
                java.util.Collection<byte[]> toSend = batch.values();
                if (rev.supportsV3() && batch.size() >= 2) {
                    toSend = packAtomicBatches(toSend);
                }
                if (rev.isPrimaryReady() && rev.sendBatchIfActive(toSend)) {
                    framesSent.addAndGet(batch.size());
                    synchronized (lock) {
                        lastState.putAll(batch);
                        confirmedState.putAll(batch);
                    }
                    legacyBackoffMs = 1000;
                    nextLegacyAttemptAt = 0;
                    closeSocket();
                    continue;
                }

                // Rate-limit legacy port 10003 reconnect attempts so a stalled OEM server is never hammered.
                // While 10003 is in backoff, fall back to the live reverse channel (10004) if it has a
                // real heartbeat, so a stuck OEM server can never silently swallow nav/font/layout frames.
                long nowMs = android.os.SystemClock.elapsedRealtime();
                if (sock == null && nowMs < nextLegacyAttemptAt) {
                    boolean revOk = rev.isActive() && rev.getConnBeats() > 0
                            && rev.sendBatchIfActive(batch.values());
                    if (revOk) {
                        framesSent.addAndGet(batch.size());
                        synchronized (lock) {
                            lastState.putAll(batch);
                            confirmedState.putAll(batch);
                        }
                    } else {
                        framesDropped.addAndGet(batch.size());
                        synchronized (lock) {
                            lastState.putAll(batch);
                            confirmedState.clear();
                        }
                    }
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
                            connects.incrementAndGet();
                            LinkedHashMap<Long, byte[]> replay = new LinkedHashMap<>();
                            synchronized (lock) {
                                replay.putAll(lastState);
                            }
                            replay.putAll(batch);
                            out.write(buildChunk(replay.values()));
                            out.flush();
                            framesSent.addAndGet(replay.size());
                            synchronized (lock) {
                                lastState.putAll(replay);
                                confirmedState.putAll(replay);
                            }
                        } else {
                            out.write(buildChunk(batch.values()));
                            out.flush();
                            framesSent.addAndGet(batch.size());
                            synchronized (lock) {
                                lastState.putAll(batch);
                                confirmedState.putAll(batch);
                            }
                        }
                        legacyBackoffMs = 1000;
                        nextLegacyAttemptAt = 0;
                        sentOk = true;
                        break;
                    } catch (Exception e) {
                        lastError = e.toString();
                        writeErrors.incrementAndGet();
                        closeSocket();
                        attempt++;
                        if (attempt >= MAX_RETRIES) break;
                        try {
                            Thread.sleep(250L << (attempt - 1));
                        } catch (InterruptedException ignored) {
                            if (closed) break;
                        }
                    }
                }
                if (!sentOk && !closed) {
                    boolean revOk = rev.isActive() && rev.getConnBeats() > 0
                            && rev.sendBatchIfActive(batch.values());
                    if (revOk) {
                        framesSent.addAndGet(batch.size());
                        synchronized (lock) {
                            lastState.putAll(batch);
                            confirmedState.putAll(batch);
                        }
                    } else {
                        framesDropped.addAndGet(batch.size());
                        synchronized (lock) {
                            lastState.putAll(batch);
                            confirmedState.clear(); // NEVER suppress retries after failure!
                        }
                    }
                    nextLegacyAttemptAt = android.os.SystemClock.elapsedRealtime() + legacyBackoffMs;
                    legacyBackoffMs = Math.min(10000L, legacyBackoffMs * 2L);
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
            s.connect(new InetSocketAddress(host, port), 1500);
            sock = s;
            out = s.getOutputStream();
            lastError = "";
            setConnected(true);
        }

        private void closeSocket() {
            boolean wasConnected = connected;
            setConnected(false);
            if (wasConnected) {
                synchronized (lock) {
                    confirmedState.clear();
                }
            }
            if (sock != null) {
                try { sock.close(); } catch (Exception ignored) {}
            }
            sock = null;
            out = null;
        }

        private void pauseInternal() {
            closeSocket();
            synchronized (lock) {
                confirmedState.clear();
                lock.notifyAll();
            }
        }

        private void resumeInternal() {
            synchronized (lock) {
                nextLegacyAttemptAt = 0;
                legacyBackoffMs = 1000;
                confirmedState.clear();
                for (Map.Entry<Long, byte[]> e : lastState.entrySet()) {
                    pending.putIfAbsent(e.getKey(), e.getValue());
                }
                lock.notifyAll();
            }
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
