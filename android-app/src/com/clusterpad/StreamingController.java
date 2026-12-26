package com.clusterpad;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/**
 * ClusterPad v3.2 Crash-Proof Map Stream Engine (head unit -> cluster custom_stream).
 *
 * v3.2 First-Principles Fixes:
 *  1. Priority native Amap Auto offscreen map Surface (AmapMapSurfaceClient -> AutoSimilarWidgetService):
 *     renders a clean, button-free 480x320 navigation map directly into our Surface even in background,
 *     with automatic seamless fallback to su/LocalAdb screencap if unavailable.
 *  2. Unified ENCODE_LOCK + zero-GC reusable 480x320 buffers (workBmp / workBuf / currRgb565 / prevRgb565):
 *     matches firmware v3.2's single shared 480x320 GPU stream bitmap for BOTH PiP and Fullscreen,
 *     completely eliminating bitmap-recycled crashes, per-frame 307 KB ByteBuffer churn, and heap OOMs.
 *  3. Strict buffer bounds checking in resampleToRgb565 and 16 MB capped screencap buffer with OOM guard.
 */
public final class StreamingController {
    public interface Stats { void onStats(double fps, long sent, long dropped, String note); }

    public static final String KEY_FLATTEN = "mirror_flatten";
    public static final String KEY_SWAP_RB = "mirror_swap_rb";
    public static final String KEY_FPS = "mirror_fps";
    public static final String KEY_REGION = "mirror_region";
    public static final String KEY_AUTO_NAV = "mirror_auto_nav";
    public static final String KEY_PIP_MODE = "mirror_pip_mode"; // true=中路画中画, false=全景缩放

    private static final int OUT_W = VideoEncoderV3.PIP_W; // 480 (shared GPU bitmap for PiP + Fullscreen!)
    private static final int OUT_H = VideoEncoderV3.PIP_H; // 320
    private static final int OUT_PX = OUT_W * OUT_H;

    private static final int LEGACY_FRAME_BYTES = 5 + ScreenFrameConverter.OUT_RGB565_BYTES;
    private static final int LEGACY_FRAME_LEN = 16 + LEGACY_FRAME_BYTES + 4;

    private static final Object ENCODE_LOCK = new Object();

    private static volatile boolean running = false;
    private static volatile String mode = ""; // "amap" | "projection" | "adb"
    private static volatile boolean autoStarted = false;
    private static volatile boolean autoSuppressed = false;
    private static volatile long lastNavSeenAt = 0;
    private static volatile long nextProjFrameAt = 0;
    private static volatile int session = 0;
    private static volatile boolean suAvailable = true;

    private static AmapMapSurfaceClient amapClient;
    private static MediaProjection projection;
    private static VirtualDisplay display;
    private static ImageReader reader;
    private static HandlerThread captureThread;
    private static Handler captureHandler;
    private static Thread adbThread;
    private static volatile long sent, dropped, bytesTotal;
    private static volatile long windowStart, windowFrames;
    private static volatile Stats stats;

    // Bounded reusable encoding buffers — strictly guarded by ENCODE_LOCK, NEVER recycled mid-flight!
    private static byte[] legacyFrame;
    private static short[] prevRgb565;       // Confirmed reference frame (or latest on legacy v3.2)
    private static short[] currRgb565;
    private static final int REF_RING_SIZE = 4;
    private static final int[] REF_FIDS = new int[REF_RING_SIZE];
    private static short[][] refRingBufs;
    private static int refRingNext = 0;
    private static volatile boolean forceKeyframeNext = true;
    private static volatile long lastAckAt = 0;
    private static volatile long lastKeyAt = 0;
    private static final VideoEncoderV3.Scratch ENC_SCRATCH = new VideoEncoderV3.Scratch();
    private static final int[] SX_OFF_SCRATCH = new int[OUT_W];
    private static Bitmap workBmp;
    private static ByteBuffer workBuf;
    private static ShortBuffer workShortBuf;
    private static final ByteArrayOutputStream JPEG_BOS = new ByteArrayOutputStream(32768);
    private static int keyframeCounter = 0;
    private static boolean hasPrevFrame = false;

    /** Called by ReverseChannel when v3.3+ firmware sends subtype 24 Video ACK/NACK. */
    public static void onVideoAck(int fid, int status) {
        if (fid <= 0) return;
        synchronized (ENCODE_LOCK) {
            if (status == 0) {
                lastAckAt = SystemClock.elapsedRealtime();
                if (refRingBufs != null && prevRgb565 != null) {
                    for (int i = 0; i < REF_RING_SIZE; i++) {
                        if (REF_FIDS[i] == fid && refRingBufs[i] != null) {
                            System.arraycopy(refRingBufs[i], 0, prevRgb565, 0, OUT_PX);
                            hasPrevFrame = true;
                            break;
                        }
                    }
                }
            } else {
                // UDP drop, CRC mismatch, or decode error -> immediately heal with a clean JPEG keyframe!
                forceKeyframeNext = true;
                hasPrevFrame = false;
            }
        }
    }

    // cached options
    private static volatile boolean optFlatten = true;
    private static volatile boolean optSwapRb = false;
    private static volatile boolean optPip = true;
    private static volatile int optFps = 15;
    private static volatile float optRx = 0f, optRy = 0f, optRw = 1f, optRh = 1f;

    private StreamingController() {}

    public static boolean isRunning() { return running; }

    public static String modeLabel() {
        if (!running) return "未运行";
        String ch;
        if ("amap".equals(mode)) ch = "高德原生地图";
        else if ("projection".equals(mode)) ch = "录屏投屏";
        else ch = "免授权截图";
        String shape = optPip ? "画中画" : "全景";
        String proto = ReverseChannel.get().supportsV3() ? "UDP极速" : "兼容TCP";
        return ch + "·" + shape + "(" + proto + ")";
    }

    public static boolean isAutoStarted() { return autoStarted; }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------ options
    public static void reloadOptions(Context ctx) {
        if (ctx == null) return;
        SharedPreferences p = sp(ctx);
        optFlatten = p.getBoolean(KEY_FLATTEN, true);
        optSwapRb = p.getBoolean(KEY_SWAP_RB, false);
        optPip = p.getBoolean(KEY_PIP_MODE, true);
        optFps = PixelOps.clamp(p.getInt(KEY_FPS, 15), 1, 30);
        float[] region = parseRegion(p.getString(KEY_REGION, null));
        optRx = region[0]; optRy = region[1]; optRw = region[2]; optRh = region[3];
    }

    public static boolean flattenEnabled(Context ctx) { reloadOptions(ctx); return optFlatten; }
    public static boolean swapRbEnabled(Context ctx) { reloadOptions(ctx); return optSwapRb; }
    public static boolean pipModeEnabled(Context ctx) { reloadOptions(ctx); return optPip; }
    public static int fps(Context ctx) { reloadOptions(ctx); return optFps; }
    public static boolean autoNavEnabled(Context ctx) { return sp(ctx).getBoolean(KEY_AUTO_NAV, false); }

    public static void setAutoNav(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_AUTO_NAV, on).apply();
        if (!on) autoSuppressed = false;
    }

    public static void setFlatten(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_FLATTEN, on).apply();
        reloadOptions(ctx);
    }

    public static void setSwapRb(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_SWAP_RB, on).apply();
        reloadOptions(ctx);
    }

    public static void setPipMode(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_PIP_MODE, on).apply();
        reloadOptions(ctx);
        synchronized (ENCODE_LOCK) {
            hasPrevFrame = false;
            forceKeyframeNext = true;
            keyframeCounter = 0;
            lastKeyAt = 0;
            java.util.Arrays.fill(REF_FIDS, 0);
        }
        if (running && ctx != null) {
            Protocol.fromPrefs(ctx).send(Protocol.streamControl(on ? 1 : 2));
        }
    }

    public static void setFps(Context ctx, int fps) {
        sp(ctx).edit().putInt(KEY_FPS, PixelOps.clamp(fps, 1, 30)).apply();
        reloadOptions(ctx);
    }

    public static float[] currentRegion(Context ctx) {
        reloadOptions(ctx);
        return new float[]{optRx, optRy, optRw, optRh};
    }

    public static String regionLabel(Context ctx) {
        reloadOptions(ctx);
        return String.format(java.util.Locale.US, "%.0f%%,%.0f%% %.0f%%×%.0f%%",
                optRx * 100, optRy * 100, optRw * 100, optRh * 100);
    }

    public static void setRegion(Context ctx, float rx, float ry, float rw, float rh) {
        rx = PixelOps.clampf(rx, 0f, 1f);
        ry = PixelOps.clampf(ry, 0f, 1f);
        rw = PixelOps.clampf(rw, 0.01f, 1f - Math.min(0.99f, rx));
        rh = PixelOps.clampf(rh, 0.01f, 1f - Math.min(0.99f, ry));
        if (rx + rw > 1f) rw = 1f - rx;
        if (ry + rh > 1f) rh = 1f - ry;
        sp(ctx).edit().putString(KEY_REGION, String.format(java.util.Locale.US, "%.5f,%.5f,%.5f,%.5f",
                rx, ry, rw, rh)).apply();
        reloadOptions(ctx);
    }

    public static void resetRegion(Context ctx) {
        sp(ctx).edit().putString(KEY_REGION, "0,0,1,1").apply();
        reloadOptions(ctx);
    }

    private static float[] parseRegion(String raw) {
        float[] r = {0f, 0f, 1f, 1f};
        if (raw == null) return r;
        String[] p = raw.split(",");
        if (p.length != 4) return r;
        try {
            r[0] = PixelOps.clampf(Float.parseFloat(p[0].trim()), 0f, 1f);
            r[1] = PixelOps.clampf(Float.parseFloat(p[1].trim()), 0f, 1f);
            r[2] = PixelOps.clampf(Float.parseFloat(p[2].trim()), 0.01f, 1f);
            r[3] = PixelOps.clampf(Float.parseFloat(p[3].trim()), 0.01f, 1f);
            if (r[0] + r[2] > 1f) r[2] = 1f - r[0];
            if (r[1] + r[3] > 1f) r[3] = 1f - r[1];
        } catch (Exception ignored) {}
        return r;
    }

    // ------------------------------------------------------------ start / stop
    public static Intent consentIntent(Context ctx) {
        MediaProjectionManager mpm =
                (MediaProjectionManager) ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        return mpm.createScreenCaptureIntent();
    }

    public static void start(Activity act, int resultCode, Intent data, Stats cb) {
        startProjection(act, resultCode, data, cb);
    }

    /**
     * One-tap smart map streaming: tries Amap Auto's native offscreen 480x320 mini-map Surface
     * first (clean, button-free, works even when Amap is in background), and falls back seamlessly
     * to su/LocalAdb screencap if Amap native Surface is unavailable.
     */
    public static void startAutoMap(Context ctx, Stats cb) {
        startAutoMap(ctx, cb, false);
    }

    private static synchronized void startAutoMap(Context ctx, Stats cb, boolean auto) {
        if (ctx == null) return;
        if (running) stopInternal(ctx, false);
        final Context app = ctx.getApplicationContext();
        stats = cb;
        reloadOptions(app);
        resetCounters();
        autoStarted = auto;
        if (!auto) autoSuppressed = false;
        running = true;
        mode = "amap";
        final int mySession = ++session;
        try {
            Protocol.fromPrefs(app).send(Protocol.streamControl(optPip ? 1 : 2));
        } catch (Throwable ignored) {}
        report(0, 0, 0, "正在连接高德原生地图…");

        amapClient = new AmapMapSurfaceClient(app, new AmapMapSurfaceClient.FrameCallback() {
            @Override public void onFrame(Image img) {
                if (mySession != session || !running || !"amap".equals(mode)) return;
                try {
                    Image.Plane p = img.getPlanes()[0];
                    if (p == null || p.getPixelStride() != 4) { dropped++; return; }
                    // Amap native Surface is already a clean 480x320 map: use full area without crop!
                    encodeAndTransmit(app, p.getBuffer(), 0, img.getWidth(), img.getHeight(),
                            p.getRowStride(), 4, 0f, 0f, 1f, 1f, true, optSwapRb);
                } catch (Throwable t) {
                    dropped++;
                }
            }

            @Override public void onStatus(String msg) {
                if (mySession == session && running && "amap".equals(mode)) {
                    report(0, sent, dropped, msg);
                }
            }

            @Override public void onUnavailable(String reason) {
                synchronized (StreamingController.class) {
                    if (mySession != session || !running || !"amap".equals(mode)) return;
                    AppLog.log(app, "MIRROR", reason + " -> 自动切换免授权截图");
                    AmapMapSurfaceClient c = amapClient;
                    amapClient = null;
                    if (c != null) try { c.stop(); } catch (Throwable ignored) {}
                    mode = "adb";
                    synchronized (ENCODE_LOCK) { hasPrevFrame = false; keyframeCounter = 0; }
                    report(0, sent, dropped, "已自动切换通用地图通道…");
                    launchAdbThread(app, mySession);
                }
            }
        });
        amapClient.start(optFps);
    }

    public static synchronized void startProjection(Activity act, int resultCode, Intent data, Stats cb) {
        if (act == null) return;
        if (running) stopInternal(act, false);
        stats = cb;
        reloadOptions(act);
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) act.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            MediaProjection mp = mpm.getMediaProjection(resultCode, data);
            if (mp == null) {
                report(0, 0, 0, "未获得投屏授权");
                return;
            }
            int[] real = realSize(act);
            int capW = 640;
            int capH = PixelOps.clamp(Math.round(capW * (float) real[1] / Math.max(1, real[0])), 320, 640);
            projection = mp;
            resetCounters();
            autoStarted = false;
            autoSuppressed = false;
            captureThread = new HandlerThread("clusterpad-mirror");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());
            reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
            display = mp.createVirtualDisplay("clusterpad-mirror", capW, capH,
                    act.getResources().getDisplayMetrics().densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, captureHandler);
            running = true;
            mode = "projection";
            final int mySession = ++session;
            nextProjFrameAt = 0;
            final Context app = act.getApplicationContext();
            Protocol.fromPrefs(app).send(Protocol.streamControl(optPip ? 1 : 2));
            reader.setOnImageAvailableListener(r -> {
                if (mySession != session || !running || !"projection".equals(mode)) return;
                long now = SystemClock.elapsedRealtime();
                if (now < nextProjFrameAt) {
                    Image stale = null;
                    try { stale = r.acquireLatestImage(); } catch (Throwable ignored) {}
                    if (stale != null) try { stale.close(); } catch (Throwable ignored) {}
                    return;
                }
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null) return;
                    if (pushProjectionFrame(app, img)) {
                        nextProjFrameAt = now + Math.max(33, 1000 / Math.max(1, optFps));
                    }
                } catch (Throwable t) {
                    dropped++;
                    report(0, sent, dropped, t.getClass().getSimpleName());
                } finally {
                    if (img != null) try { img.close(); } catch (Throwable ignored) {}
                }
            }, captureHandler);
            report(0, 0, 0, "极速录屏中… (" + (optPip ? "画中画" : "全景") + ")");
        } catch (Throwable t) {
            cleanupResources();
            running = false;
            mode = "";
            report(0, 0, 0, "启动失败: " + t.getMessage());
        }
    }

    public static void startAdb(Context ctx, Stats cb) {
        startAdb(ctx, cb, false);
    }

    private static synchronized void startAdb(Context ctx, Stats cb, boolean auto) {
        if (ctx == null) return;
        if (running) stopInternal(ctx, false);
        Context app = ctx.getApplicationContext();
        stats = cb;
        reloadOptions(app);
        resetCounters();
        autoStarted = auto;
        if (!auto) autoSuppressed = false;
        running = true;
        mode = "adb";
        final int mySession = ++session;
        try {
            Protocol.fromPrefs(app).send(Protocol.streamControl(optPip ? 1 : 2));
        } catch (Throwable ignored) {}
        report(0, 0, 0, "免授权地图流启动… (" + (optPip ? "画中画" : "全景") + ")");
        launchAdbThread(app, mySession);
    }

    private static void launchAdbThread(Context app, int mySession) {
        Thread t = new Thread(() -> adbLoop(app, mySession), "clusterpad-adb-mirror");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        adbThread = t;
        t.start();
    }

    private static void resetCounters() {
        sent = 0; dropped = 0; bytesTotal = 0; windowFrames = 0;
        windowStart = SystemClock.elapsedRealtime();
        synchronized (ENCODE_LOCK) {
            hasPrevFrame = false;
            forceKeyframeNext = true;
            keyframeCounter = 0;
            lastKeyAt = 0;
            java.util.Arrays.fill(REF_FIDS, 0);
        }
    }

    /** Fast direct `su -c screencap` avoiding 2048-bit RSA ADB handshake per frame. */
    private static int captureViaSu(byte[] dst) {
        if (!suAvailable) return -1;
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "screencap"});
            InputStream in = p.getInputStream();
            int pos = 0, n;
            while (pos < dst.length && (n = in.read(dst, pos, dst.length - pos)) > 0) {
                pos += n;
            }
            p.waitFor();
            if (pos > 64) return pos;
            suAvailable = false;
            return -1;
        } catch (Throwable ignored) {
            suAvailable = false;
            return -1;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    private static void adbLoop(Context app, int mySession) {
        int fail = 0;
        int[] real = realSize(app);
        long strideMax = ((long) real[0] * 4L + 255L) & ~255L;
        long need = strideMax * real[1] + 65536L;
        if (need < 4L * 1024 * 1024) need = 4L * 1024 * 1024;
        if (need > 16L * 1024 * 1024) need = 16L * 1024 * 1024;
        byte[] rawBuf;
        try {
            rawBuf = new byte[(int) need];
        } catch (OutOfMemoryError oom) {
            AppLog.log(app, "MIRROR", "截图缓冲区内存不足: " + need);
            report(0, sent, dropped, "内存不足，请切换录屏或稍后再试");
            return;
        }
        while (running && "adb".equals(mode) && mySession == session) {
            long t0 = SystemClock.elapsedRealtime();
            int len = captureViaSu(rawBuf);
            if (len <= 0) len = LocalAdb.shellBinaryInto(app, "screencap", rawBuf);
            if (mySession != session || !running || !"adb".equals(mode)) break;
            if (len <= 0) {
                fail++;
                dropped++;
                report(0, sent, dropped, "截图重试中(" + LocalAdb.getLastDetail() + ")");
                sleepQuiet(PixelOps.clamp(500 * fail, 500, 4000));
                continue;
            }
            ScreencapRaw.Info info = ScreencapRaw.parse(rawBuf, len);
            if (!info.ok()) {
                fail++;
                dropped++;
                report(0, sent, dropped, "帧解析跳过: " + info.error);
                sleepQuiet(500);
                continue;
            }
            try {
                boolean swap = optSwapRb || info.bgra;
                encodeAndTransmit(app, ByteBuffer.wrap(rawBuf, 0, len), info.headerBytes,
                        info.width, info.height, info.rowStride, 4,
                        optRx, optRy, optRw, optRh, optFlatten, swap);
                fail = 0;
            } catch (Throwable t) {
                fail++;
                dropped++;
                report(0, sent, dropped, "编码跳过: " + t.getClass().getSimpleName());
                sleepQuiet(400);
                continue;
            }
            long frameMs = Math.max(33, 1000 / Math.max(1, optFps));
            long used = SystemClock.elapsedRealtime() - t0;
            if (used < frameMs) sleepQuiet(frameMs - used);
        }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(Math.max(10, ms)); } catch (InterruptedException ignored) {}
    }

    public static void stop(Context ctx) {
        stopInternal(ctx, true);
    }

    private static synchronized void stopInternal(Context ctx, boolean user) {
        if (user) autoSuppressed = true;
        autoStarted = false;
        boolean wasRunning = running;
        running = false;
        session++;
        mode = "";
        synchronized (ENCODE_LOCK) {
            hasPrevFrame = false;
            forceKeyframeNext = true;
            keyframeCounter = 0;
            lastKeyAt = 0;
            java.util.Arrays.fill(REF_FIDS, 0);
        }
        if (wasRunning || amapClient != null || projection != null || display != null || reader != null) {
            try {
                if (ctx != null) {
                    Protocol.Sender s = Protocol.fromPrefs(ctx);
                    s.send(Protocol.streamControl(0));
                    UiStyle.sendAll(ctx);
                    s.invalidateCache();
                }
            } catch (Throwable ignored) {}
        }
        UdpVideoSender.close();
        cleanupResources();
        if (wasRunning) report(0, sent, dropped, "已停止");
    }

    private static void cleanupResources() {
        AmapMapSurfaceClient ac = amapClient;
        amapClient = null;
        if (ac != null) try { ac.stop(); } catch (Throwable ignored) {}

        try { if (display != null) display.release(); } catch (Throwable ignored) {}
        try { if (reader != null) { reader.setOnImageAvailableListener(null, null); reader.close(); } } catch (Throwable ignored) {}
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) {}
        display = null; reader = null; projection = null;
        try { if (captureThread != null) captureThread.quitSafely(); } catch (Throwable ignored) {}
        captureThread = null; captureHandler = null;
        Thread t = adbThread; adbThread = null;
        if (t != null) try { t.interrupt(); } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------ v3.2 zero-GC encode & UDP transmit
    private static boolean pushProjectionFrame(Context app, Image img) {
        Image.Plane p = img.getPlanes()[0];
        if (p == null) { dropped++; return false; }
        int pixelStride = p.getPixelStride();
        if (pixelStride != 4) { dropped++; return false; }
        encodeAndTransmit(app, p.getBuffer(), 0, img.getWidth(), img.getHeight(),
                p.getRowStride(), pixelStride, optRx, optRy, optRw, optRh, optFlatten, optSwapRb);
        return true;
    }

    private static void ensureEncodeBuffersLocked() {
        if (currRgb565 == null) currRgb565 = new short[OUT_PX];
        if (prevRgb565 == null) prevRgb565 = new short[OUT_PX];
        if (refRingBufs == null) {
            refRingBufs = new short[REF_RING_SIZE][];
            for (int i = 0; i < REF_RING_SIZE; i++) refRingBufs[i] = new short[OUT_PX];
        }
        if (workBuf == null) {
            workBuf = ByteBuffer.allocate(OUT_PX * 2);
            workBuf.order(ByteOrder.LITTLE_ENDIAN);
            workShortBuf = workBuf.asShortBuffer();
        }
        if (workBmp == null || workBmp.isRecycled()) {
            workBmp = Bitmap.createBitmap(OUT_W, OUT_H, Bitmap.Config.RGB_565);
        }
    }

    private static void encodeAndTransmit(Context app, ByteBuffer src, int base,
                                          int srcW, int srcH, int rowStride, int pixelStride,
                                          float rx, float ry, float rw, float rh,
                                          boolean flatten, boolean swapRB) {
        if (src == null || srcW <= 0 || srcH <= 0 || pixelStride < 3 || rowStride < srcW * pixelStride) {
            dropped++;
            return;
        }
        ReverseChannel rev = ReverseChannel.get();
        if (!rev.supportsV3()) {
            sendLegacyRawFrame(src, base, srcW, srcH, rowStride, pixelStride, swapRB);
            return;
        }

        final boolean ackEnabled = rev.supportsVideoAck();
        int payloadLen = -1;
        int fmt = VideoEncoderV3.FMT_TILE;
        int flags = ackEnabled ? VideoEncoderV3.FLAG_CRC32 : 0;
        long nowMs = SystemClock.elapsedRealtime();

        synchronized (ENCODE_LOCK) {
            ensureEncodeBuffersLocked();
            resampleToRgb565(src, base, srcW, srcH, rowStride, pixelStride,
                    rx, ry, rw, rh, flatten, swapRB, currRgb565, OUT_W, OUT_H);

            boolean timeKeyDue = (lastKeyAt == 0) || (nowMs - lastKeyAt >= 3000L);
            boolean ackStale = ackEnabled && lastKeyAt > 0 && lastAckAt < lastKeyAt && (nowMs - lastKeyAt >= 1200L);
            boolean forceKey = forceKeyframeNext || !hasPrevFrame || (++keyframeCounter >= 45) || timeKeyDue || ackStale;

            if (!forceKey) {
                int tileLen = VideoEncoderV3.encodeTileDeltaInto(
                        currRgb565, prevRgb565, OUT_W, OUT_H, false, ENC_SCRATCH, 36000);
                if (tileLen == 0) {
                    return; // static screen: zero network traffic
                }
                if (tileLen > 0) {
                    payloadLen = tileLen;
                    fmt = VideoEncoderV3.FMT_TILE;
                }
            }
            if (payloadLen <= 0) {
                workShortBuf.clear();
                workShortBuf.put(currRgb565);
                workBuf.clear();
                workBmp.copyPixelsFromBuffer(workBuf);
                JPEG_BOS.reset();
                int q = optPip ? 76 : 72;
                workBmp.compress(Bitmap.CompressFormat.JPEG, q, JPEG_BOS);
                int jlen = JPEG_BOS.size();
                if (jlen + 8 > VideoEncoderV3.MAX_SLOT_BYTES) {
                    JPEG_BOS.reset();
                    workBmp.compress(Bitmap.CompressFormat.JPEG, 52, JPEG_BOS);
                    jlen = JPEG_BOS.size();
                }
                if (jlen > 0 && jlen + 8 <= VideoEncoderV3.MAX_SLOT_BYTES) {
                    byte[] out = ENC_SCRATCH.outBuf;
                    out[0] = (byte) (OUT_W & 0xFF);
                    out[1] = (byte) ((OUT_W >> 8) & 0xFF);
                    out[2] = (byte) (OUT_H & 0xFF);
                    out[3] = (byte) ((OUT_H >> 8) & 0xFF);
                    byte[] jbytes = JPEG_BOS.toByteArray();
                    System.arraycopy(jbytes, 0, out, 4, jbytes.length);
                    payloadLen = 4 + jbytes.length;
                    fmt = VideoEncoderV3.FMT_JPEG;
                    flags |= VideoEncoderV3.FLAG_KEYFRAME;
                    keyframeCounter = 0;
                    forceKeyframeNext = false;
                    lastKeyAt = nowMs;
                }
            }
            if (payloadLen <= 0) {
                dropped++;
                return;
            }
            if (ackEnabled) {
                payloadLen = VideoEncoderV3.appendCrc32InPlace(ENC_SCRATCH.outBuf, payloadLen, ENC_SCRATCH.crc32);
                if (payloadLen <= 0) {
                    dropped++;
                    return;
                }
            }

            int fid = UdpVideoSender.sendFrameWithFlags(app, fmt, flags, ENC_SCRATCH.outBuf, payloadLen);
            if (fid > 0) {
                if (ackEnabled) {
                    // Store snapshot in ring; prevRgb565 ONLY advances when cluster ACKs fid!
                    int slot = refRingNext;
                    refRingNext = (refRingNext + 1) % REF_RING_SIZE;
                    System.arraycopy(currRgb565, 0, refRingBufs[slot], 0, OUT_PX);
                    REF_FIDS[slot] = fid;
                } else {
                    System.arraycopy(currRgb565, 0, prevRgb565, 0, OUT_PX);
                    hasPrevFrame = true;
                }
                sent++;
                windowFrames++;
                bytesTotal += payloadLen;
            } else {
                dropped++;
            }
        }

        long now = SystemClock.elapsedRealtime();
        if (now - windowStart >= 1000) {
            double fps = windowFrames * 1000.0 / Math.max(1, now - windowStart);
            long avgKb = sent > 0 ? (bytesTotal / sent / 1024) : 0;
            windowStart = now;
            windowFrames = 0;
            String tag = (fmt == VideoEncoderV3.FMT_JPEG ? "JPEG" : "无损Tile")
                    + (ackEnabled ? "·ACK" : "") + " ~" + avgKb + "KB/帧";
            report(fps, sent, dropped, tag);
        }
    }

    private static void resampleToRgb565(ByteBuffer src, int base, int srcW, int srcH, int rowStride,
                                         int pixelStride, float rx, float ry, float rw, float rh,
                                         boolean flatten, boolean swapRB,
                                         short[] dst, int outW, int outH) {
        int limit = src.limit();
        if (base < 0 || base >= limit) return;

        int x0 = PixelOps.clamp(Math.round(PixelOps.clampf(rx, 0f, 1f) * srcW), 0, srcW - 1);
        int y0 = PixelOps.clamp(Math.round(PixelOps.clampf(ry, 0f, 1f) * srcH), 0, srcH - 1);
        int rwPx = PixelOps.clamp(Math.round(PixelOps.clampf(rw, 0.0001f, 1f) * srcW), 1, srcW - x0);
        int rhPx = PixelOps.clamp(Math.round(PixelOps.clampf(rh, 0.0001f, 1f) * srcH), 1, srcH - y0);

        int dstLeft = 0, dstTop = 0, dstW = outW, dstH = outH;
        if (!flatten) {
            float sc = Math.min(outW / (float) rwPx, outH / (float) rhPx);
            dstW = Math.max(1, Math.min(outW, Math.round(rwPx * sc)));
            dstH = Math.max(1, Math.min(outH, Math.round(rhPx * sc)));
            dstLeft = (outW - dstW) / 2;
            dstTop = (outH - dstH) / 2;
        }
        int dstRight = dstLeft + dstW, dstBottom = dstTop + dstH;
        int[] sxOff = (dstW <= SX_OFF_SCRATCH.length) ? SX_OFF_SCRATCH : new int[dstW];
        for (int x = 0; x < dstW; x++) {
            sxOff[x] = (x0 + (int) ((long) x * rwPx / dstW)) * pixelStride;
        }

        for (int y = 0; y < outH; y++) {
            int rowOff = y * outW;
            if (y < dstTop || y >= dstBottom) {
                for (int x = 0; x < outW; x++) dst[rowOff + x] = 0;
                continue;
            }
            int sy = y0 + (int) ((long) (y - dstTop) * rhPx / dstH);
            int srcRow = base + sy * rowStride;
            for (int x = 0; x < dstLeft; x++) dst[rowOff + x] = 0;
            if (srcRow >= 0 && srcRow + sxOff[dstW - 1] + 2 < limit) {
                // Fast path: whole row verified in-bounds
                for (int x = 0; x < dstW; x++) {
                    int idx = srcRow + sxOff[x];
                    int r = src.get(idx) & 0xFF;
                    int g = src.get(idx + 1) & 0xFF;
                    int b = src.get(idx + 2) & 0xFF;
                    if (swapRB) { int t = r; r = b; b = t; }
                    dst[rowOff + dstLeft + x] = (short) (((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
                }
            } else {
                // Safe clamped path for truncated rows
                for (int x = 0; x < dstW; x++) {
                    int idx = srcRow + sxOff[x];
                    if (idx < 0 || idx + 2 >= limit) {
                        dst[rowOff + dstLeft + x] = 0;
                        continue;
                    }
                    int r = src.get(idx) & 0xFF;
                    int g = src.get(idx + 1) & 0xFF;
                    int b = src.get(idx + 2) & 0xFF;
                    if (swapRB) { int t = r; r = b; b = t; }
                    dst[rowOff + dstLeft + x] = (short) (((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
                }
            }
            for (int x = dstRight; x < outW; x++) dst[rowOff + x] = 0;
        }
    }

    private static void sendLegacyRawFrame(ByteBuffer src, int base, int srcW, int srcH,
                                           int rowStride, int pixelStride, boolean swapRB) {
        byte[] frame;
        synchronized (ENCODE_LOCK) {
            if (legacyFrame == null) {
                legacyFrame = new byte[LEGACY_FRAME_LEN];
                legacyFrame[0] = (byte) 0xFF; legacyFrame[1] = (byte) 0x5A;
                legacyFrame[2] = (byte) 0xFF; legacyFrame[3] = (byte) 0xA5;
                legacyFrame[4] = 0x72; legacyFrame[8] = 20;
                int plen = LEGACY_FRAME_BYTES;
                legacyFrame[12] = (byte) plen; legacyFrame[13] = (byte) (plen >> 8);
                legacyFrame[14] = (byte) (plen >> 16); legacyFrame[15] = (byte) (plen >> 24);
                legacyFrame[16] = 5;
                legacyFrame[17] = (byte) (ScreenFrameConverter.OUT_W & 0xFF);
                legacyFrame[18] = (byte) (ScreenFrameConverter.OUT_W >> 8);
                legacyFrame[19] = (byte) (ScreenFrameConverter.OUT_H & 0xFF);
                legacyFrame[20] = (byte) (ScreenFrameConverter.OUT_H >> 8);
                legacyFrame[16 + plen] = (byte) 0xFF; legacyFrame[17 + plen] = (byte) 0xA5;
                legacyFrame[18 + plen] = (byte) 0xFF; legacyFrame[19 + plen] = (byte) 0x5A;
            }
            ScreenFrameConverter.convert(src, base, srcW, srcH, rowStride, pixelStride,
                    optRx, optRy, optRw, optRh, optFlatten, swapRB, legacyFrame, 16 + 5);
            frame = legacyFrame;
        }
        if (ReverseChannel.get().writeDirect(frame)) { sent++; windowFrames++; }
        else dropped++;
        long now = SystemClock.elapsedRealtime();
        if (now - windowStart >= 1000) {
            double fps = windowFrames * 1000.0 / Math.max(1, now - windowStart);
            windowStart = now; windowFrames = 0;
            report(fps, sent, dropped, "兼容RAW");
        }
    }

    private static int[] realSize(Context ctx) {
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            Display d = wm.getDefaultDisplay();
            DisplayMetrics dm = new DisplayMetrics();
            d.getRealMetrics(dm);
            if (dm.widthPixels > 0 && dm.heightPixels > 0) return new int[]{dm.widthPixels, dm.heightPixels};
        } catch (Throwable ignored) {}
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        return new int[]{Math.max(1, dm.widthPixels), Math.max(1, dm.heightPixels)};
    }

    private static void report(double fps, long s, long d, String note) {
        Stats c = stats;
        if (c != null) {
            try { c.onStats(fps, s, d, note == null ? "" : note); } catch (Throwable ignored) {}
        }
    }

    public static Bitmap grabScreenshot(Context ctx) {
        try {
            byte[] raw = LocalAdb.shellBinary(ctx, "screencap", 16 * 1024 * 1024);
            if (raw == null) return null;
            ScreencapRaw.Info info = ScreencapRaw.parse(raw);
            if (!info.ok()) return null;
            int w = info.width, h = info.height;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            int rowBytes = w * 4;
            if (info.rowStride == rowBytes) {
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(raw, info.headerBytes, rowBytes * h).slice());
            } else {
                ByteBuffer dst = ByteBuffer.allocateDirect(rowBytes * h);
                for (int y = 0; y < h; y++) dst.put(raw, info.headerBytes + y * info.rowStride, rowBytes);
                dst.position(0);
                bmp.copyPixelsFromBuffer(dst);
            }
            if (w > 1280) {
                int nw = 1280, nh = Math.max(1, Math.round(h * (1280f / w)));
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true);
                bmp.recycle();
                return scaled;
            }
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    public static void autoTick(Context ctx) {
        if (ctx == null) return;
        boolean auto = autoNavEnabled(ctx);
        long now = SystemClock.elapsedRealtime();
        if (!auto) {
            autoSuppressed = false;
            if (autoStarted && running) stopInternal(ctx, false);
            return;
        }
        boolean navActive = NavController.isCardVisible()
                && now - NavController.lastNavShownAt() < 30_000L;
        if (navActive) {
            lastNavSeenAt = now;
            if (!running && !autoSuppressed) {
                AppLog.log(ctx, "MIRROR", "导航开始，自动开启实时地图");
                startAutoMap(ctx, null, true);
            }
        } else {
            if (running && autoStarted && now - lastNavSeenAt > 6000L) {
                AppLog.log(ctx, "MIRROR", "导航结束，自动停止地图并恢复浮层");
                stopInternal(ctx, false);
            }
            if (now - lastNavSeenAt > 6000L) autoSuppressed = false;
        }
    }
}
