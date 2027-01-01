package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dual-port CPV5 transport & event-driven render loop for ClusterPad v6.0.
 *  - TCP 10004: TELEMETRY_RAW (112B pkt10 + 56B pkt11), legacy v4 detection, DISPLAY_CTRL & KEEPALIVE.
 *  - TCP 10006: 1280x480 Canvas -> Baseline 4:2:0 JPEG (Bitmap.compress Q92, matches AMT630HV100 YUV420 NV12;
 *               optional experimental libcp_jpeg.so 4:2:2/4:4:4 disabled by default) -> cluster HW decoder.
 *  - Triple-buffered display snapshot (render / display / spare) with a short display lock so UI
 *    preview and phone HTTP never tear.
 *  - Event-driven renderSignal wait/notify (no 6ms busy loop) + 64-bit SceneFingerprint skipping
 *    re-render & re-encode on unchanged frames, with a 1s cached-JPEG keepalive for the 3s watchdog.
 */
public final class Cpv5Transport {
    public static final String KEY_V5_LAYOUT_JSON = "v5_layout_json";
    public static final String KEY_LAYOUT_BOTTOM_FILL_MIGRATED = "v6_layout_bottom_fill_v66";
    public static final String KEY_V5_DISPLAY_ON  = "v5_display_enabled";
    public static final String KEY_JPEG_CHROMA    = "v6_jpeg_chroma";
    public static final String KEY_JPEG_NATIVE    = "v6_jpeg_native_exp";

    public enum ConnState { WAITING, PARTIAL_CTRL, STREAMING, OEM_PAUSED, LEGACY_V4, FLASHING }

    private static final Cpv5Transport INSTANCE = new Cpv5Transport();
    public static Cpv5Transport get() { return INSTANCE; }

    public interface FrameListener {
        void onFrameRendered();
    }

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger seqGen = new AtomicInteger(1);
    private final ClusterRenderEngine engine = new ClusterRenderEngine(AndroidClusterBackend.INSTANCE);
    private final TripComputer tripComputer = new TripComputer();
    private final CarModelAssetLoader assetLoader = new CarModelAssetLoader();
    private final ClusterSceneState scene = new ClusterSceneState();
    private final Object displayLock = new Object();
    private final Object renderSignal = new Object();

    private volatile Context appCtx;
    private volatile ClusterLayoutConfig layout = ClusterLayoutConfig.forPreset(ClusterLayoutConfig.PRESET_HORIZON_PRO);
    private volatile boolean displayEnabled = true;
    private volatile boolean ctrlConnected = false;
    private volatile boolean vidConnected = false;
    private volatile boolean legacyV4Detected = false;
    private volatile int fwVersion = 0;
    private volatile int clusterDecodedFrames = 0;
    private volatile int clusterErrFrames = 0;
    private volatile boolean clusterVideoActive = false;
    private volatile int lastSubpageSeq = -1;
    private volatile boolean dirty = true;
    private volatile boolean forceRender = true;
    private volatile long lastRenderMs = 0L;
    private volatile long lastSentMs = 0L;
    private volatile long lastJpegAtMs = 0L;
    private volatile long lastPreviewReqMs = 0L;
    private volatile long lastFingerprint = 0L;
    private volatile boolean hasRendered = false;
    private volatile int pipVersion = 0;
    private volatile ConnState lastNotifiedState = null;
    private volatile long idleStartMs = 0L;
    private volatile boolean nativeJpegDisabled = false;
    private volatile boolean lastSentNative = false;
    private volatile int errFramesAtNativeSend = 0;
    private final JpegBudget jpegBudget = new JpegBudget(92);
    private volatile long lastEncodeMs = 0L;
    private volatile long lastSendMs = 0L;
    private volatile float avgEncodeMs = 0f;
    private volatile int lastJpegQuality = 92;
    private volatile long adaptiveExtraMs = 0L;

    private volatile ServerSocket ctrlServer, vidServer;
    private volatile Socket ctrlSock, vidSock;
    private volatile OutputStream ctrlOut, vidOut;
    private volatile Bitmap displayBitmap;
    private Bitmap renderBitmap, spareBitmap;
    private volatile byte[] lastJpegBuf = new byte[0];
    private volatile int lastJpegLen = 0;
    private volatile FrameListener listener;
    private final ExecutorService ctrlTx = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CPV5-CtrlTx");
        t.setDaemon(true);
        return t;
    });

    private Thread ctrlThread, vidThread, renderThread;

    private Cpv5Transport() {}

    public void setFrameListener(FrameListener l) { this.listener = l; }
    public boolean isCtrlConnected() { return ctrlConnected; }
    public boolean isVidConnected() { return vidConnected; }
    public boolean isLegacyV4Detected() { return legacyV4Detected; }
    public boolean isDisplayEnabled() { return displayEnabled; }
    public int getFwVersion() { return fwVersion; }
    public int getClusterDecodedFrames() { return clusterDecodedFrames; }
    public int getClusterErrFrames() { return clusterErrFrames; }
    public boolean isClusterVideoActive() { return clusterVideoActive; }
    public ClusterLayoutConfig getLayout() { return layout; }
    public ClusterSceneState getScene() { return scene; }
    public boolean isNativeJpegActive() { return NativeJpeg.available() && !nativeJpegDisabled && isJpegNativeEnabled(); }
    public long getLastEncodeMs() { return lastEncodeMs; }
    public long getLastSendMs() { return lastSendMs; }
    public float getAvgEncodeMs() { return avgEncodeMs; }
    public int getLastJpegQuality() { return lastJpegQuality; }
    public int getJpegOverflows() { return jpegBudget.totalOverflows(); }
    public int getTargetFps() {
        Context ctx = appCtx;
        return ctx == null ? 30 : ClusterStateStore.get().targetFps(ctx);
    }

    private boolean isJpegNativeEnabled() {
        Context ctx = appCtx;
        if (ctx == null) return false;
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE).getBoolean(KEY_JPEG_NATIVE, false);
    }

    public int getJpegChromaMode() {
        Context ctx = appCtx;
        if (ctx == null) return NativeJpeg.CHROMA_422;
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE).getInt(KEY_JPEG_CHROMA, NativeJpeg.CHROMA_422);
    }

    public void setJpegNativeEnabled(boolean on) {
        Context ctx = appCtx;
        if (ctx == null) return;
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_JPEG_NATIVE, on).apply();
        nativeJpegDisabled = false;
        markDirty();
    }

    public void setJpegChromaMode(int mode) {
        Context ctx = appCtx;
        if (ctx == null) return;
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_JPEG_CHROMA, mode == NativeJpeg.CHROMA_444 ? NativeJpeg.CHROMA_444 : NativeJpeg.CHROMA_422).apply();
        nativeJpegDisabled = false;
        markDirty();
    }

    public ConnState getConnState() {
        try {
            if (UpgradeService.isRunning()) return ConnState.FLASHING;
        } catch (Throwable ignored) {}
        if (legacyV4Detected) return ConnState.LEGACY_V4;
        if (!ctrlConnected && !vidConnected) return ConnState.WAITING;
        if (ctrlConnected && vidConnected) {
            if (!displayEnabled) return ConnState.OEM_PAUSED;
            if (clusterVideoActive) return ConnState.STREAMING;
        }
        return ConnState.PARTIAL_CTRL;
    }

    public String connStateLabel() {
        switch (getConnState()) {
            case STREAMING: return "v5.0 在线";
            case OEM_PAUSED: return "已切回原厂";
            case LEGACY_V4: return "旧版 v4 固件";
            case FLASHING: return "刷写中";
            case PARTIAL_CTRL: return "通道连接中";
            default: return "等待仪表连接";
        }
    }

    public byte[] getLastJpeg() {
        long now = SystemClock.elapsedRealtime();
        lastPreviewReqMs = now;
        int len = lastJpegLen;
        byte[] buf = lastJpegBuf;
        if (len > 0 && buf.length >= len && vidConnected && (now - lastJpegAtMs) < 1500L) {
            return Arrays.copyOf(buf, len);
        }
        Bitmap bm;
        synchronized (displayLock) { bm = displayBitmap; }
        if (bm != null && !bm.isRecycled()) {
            try {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(96 * 1024);
                bm.compress(Bitmap.CompressFormat.JPEG, 82, baos);
                byte[] jpg = baos.toByteArray();
                lastJpegBuf = jpg;
                lastJpegLen = jpg.length;
                lastJpegAtMs = now;
                return jpg;
            } catch (Throwable ignored) {}
        }
        return len > 0 && buf.length >= len ? Arrays.copyOf(buf, len) : new byte[0];
    }

    public Bitmap getFrameBitmap() {
        synchronized (displayLock) { return displayBitmap; }
    }

    /** Thread-safe UI preview draw (holds the display lock only for the duration of the blit). */
    public void drawDisplay(Canvas c) {
        if (c == null) return;
        synchronized (displayLock) {
            Bitmap bm = displayBitmap;
            if (bm != null && !bm.isRecycled()) c.drawBitmap(bm, 0f, 0f, null);
        }
    }

    public String statusSummary() {
        switch (getConnState()) {
            case LEGACY_V4:
                return "检测到旧版 v4.x 固件 · 请在「刷写仪表」刷入 v5.0";
            case FLASHING:
                return "正在刷写固件 · 仪表推流已暂停";
            case OEM_PAUSED:
                return "v5.0 已连接 · 当前显示原厂界面（点击可切回）";
            case STREAMING: {
                String base = "v5.0 仪表已接管 · " + scene.liveFps + "fps · 已解码 " + clusterDecodedFrames + " 帧";
                if (clusterErrFrames > 0) base += " · 异常 " + clusterErrFrames;
                return base;
            }
            case PARTIAL_CTRL:
                if (ctrlConnected && vidConnected) return "v5.0 已连双通道 · 正在推送首帧 (" + clusterDecodedFrames + ")";
                if (ctrlConnected) return "v5.0 控制通道已连(10004) · 等待画面通道(10006)…";
                return "v5.0 画面通道已连(10006) · 等待遥测通道(10004)…";
            default:
                return "v5.0 等待仪表连入 (刷完重启后保持本 App 运行)";
        }
    }

    public synchronized void start(Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        if (appCtx != null) {
            AndroidFonts.init(appCtx);
            ClusterStateStore.get().init(appCtx);
            SharedPreferences sp = appCtx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            String saved = sp.getString(KEY_V5_LAYOUT_JSON, "");
            if (!saved.isEmpty()) {
                layout = ClusterLayoutConfig.fromJson(saved);
                if (!sp.getBoolean(KEY_LAYOUT_BOTTOM_FILL_MIGRATED, false)) {
                    layout = layout.extendBottomToCanvas();
                    sp.edit().putString(KEY_V5_LAYOUT_JSON, layout.toJson())
                            .putBoolean(KEY_LAYOUT_BOTTOM_FILL_MIGRATED, true).apply();
                }
            } else {
                layout = ClusterLayoutConfig.forPreset(ClusterStateStore.get().activeStyleId());
                sp.edit().putBoolean(KEY_LAYOUT_BOTTOM_FILL_MIGRATED, true).apply();
            }
            displayEnabled = sp.getBoolean(KEY_V5_DISPLAY_ON, true);
            applyThemeModeLocked(sp.getString(ThemeState.KEY_THEME_MODE, ThemeState.THEME_MODE_AUTO));
        }
        if (!running.compareAndSet(false, true)) return;
        if (renderBitmap == null || renderBitmap.isRecycled()) {
            renderBitmap = Bitmap.createBitmap(ClusterRenderEngine.W, ClusterRenderEngine.H, Bitmap.Config.ARGB_8888);
        }
        if (displayBitmap == null || displayBitmap.isRecycled()) {
            displayBitmap = Bitmap.createBitmap(ClusterRenderEngine.W, ClusterRenderEngine.H, Bitmap.Config.ARGB_8888);
        }
        if (spareBitmap == null || spareBitmap.isRecycled()) {
            spareBitmap = Bitmap.createBitmap(ClusterRenderEngine.W, ClusterRenderEngine.H, Bitmap.Config.ARGB_8888);
        }
        forceRender = true;
        dirty = true;
        ctrlThread = new Thread(this::ctrlAcceptLoop, "CPV5-Ctrl");
        vidThread = new Thread(this::vidAcceptLoop, "CPV5-Vid");
        renderThread = new Thread(this::renderLoop, "CPV5-Render");
        ctrlThread.setDaemon(true);
        vidThread.setDaemon(true);
        renderThread.setDaemon(true);
        ctrlThread.start();
        vidThread.start();
        renderThread.start();
        AppLog.log(appCtx, "CPV5", "Transport v6 started (TCP 10004 ctrl/telemetry + TCP 10006 HW-JPEG, nativeJpeg="
                + NativeJpeg.available() + ")");
    }

    public synchronized void stop() {
        running.set(false);
        signalRender();
        closeQuiet(ctrlSock); closeQuiet(vidSock);
        closeQuiet(ctrlServer); closeQuiet(vidServer);
        ctrlSock = null; vidSock = null;
        ctrlOut = null; vidOut = null;
        ctrlConnected = false; vidConnected = false;
        clearPip();
        updateConnState();
    }

    public void markDirty() {
        dirty = true;
        signalRender();
    }

    /**
     * v6.1 wake/boot recovery: forces a brand-new first frame (clears cached JPEG + fingerprint),
     * re-asserts the display control state and wakes the render loop immediately.
     */
    public void forceRefresh() {
        hasRendered = false;
        forceRender = true;
        dirty = true;
        lastJpegLen = 0;
        lastFingerprint = 0L;
        sendDisplayCtrlAsync(displayEnabled);
        signalRender();
    }

    private void signalRender() {
        synchronized (renderSignal) {
            renderSignal.notifyAll();
        }
    }

    public void setThemeMode(String mode) {
        synchronized (scene) {
            applyThemeModeLocked(mode);
        }
        assetLoader.invalidate();
        markDirty();
    }

    private void applyThemeModeLocked(String mode) {
        if (ThemeState.THEME_MODE_DAY.equals(mode)) {
            scene.forceTheme = true;
            scene.forcedNight = false;
        } else if (ThemeState.THEME_MODE_NIGHT.equals(mode)) {
            scene.forceTheme = true;
            scene.forcedNight = true;
        } else {
            scene.forceTheme = false; // Follow car E260S day/night register 0x2207DFE0
        }
    }

    public void invalidateAssets() {
        assetLoader.invalidate();
        engine.invalidateBackdrop();
        markDirty();
    }

    // ------------------------------------------------------------ PiP double buffer
    private final Object pipWriteLock = new Object();
    private Bitmap pipFrontBitmap, pipBackBitmap;
    private Canvas pipFrontCanvas, pipBackCanvas;

    public void setPipMapBitmap(Bitmap src) {
        setPipMapBitmap(src, false, true);
    }

    public void setPipMapBitmap(Bitmap src, boolean fullScreen, boolean coverScale) {
        if (src == null || src.isRecycled()) {
            clearPip();
            return;
        }
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) return;
        synchronized (pipWriteLock) {
            Bitmap back = pipBackBitmap;
            Canvas backC = pipBackCanvas;
            if (back == null || back.isRecycled() || back.getWidth() != w || back.getHeight() != h) {
                back = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                backC = new Canvas(back);
                pipBackBitmap = back;
                pipBackCanvas = backC;
            }
            backC.drawBitmap(src, 0f, 0f, null);
            synchronized (scene) {
                Bitmap oldFront = pipFrontBitmap;
                Canvas oldFrontC = pipFrontCanvas;
                pipFrontBitmap = back;
                pipFrontCanvas = backC;
                pipBackBitmap = oldFront;
                pipBackCanvas = oldFrontC;
                scene.pipMapBitmap = AndroidClusterBackend.wrap(pipFrontBitmap);
                scene.pipCoverScale = coverScale;
                pipVersion++;
            }
        }
        signalRender();
    }

    public void clearPip() {
        synchronized (pipWriteLock) {
            synchronized (scene) {
                scene.pipMapBitmap = null;
                pipVersion++;
            }
            if (pipFrontBitmap != null && !pipFrontBitmap.isRecycled()) pipFrontBitmap.recycle();
            if (pipBackBitmap != null && !pipBackBitmap.isRecycled()) pipBackBitmap.recycle();
            pipFrontBitmap = null;
            pipBackBitmap = null;
            pipFrontCanvas = null;
            pipBackCanvas = null;
        }
        signalRender();
    }

    public void setLayout(ClusterLayoutConfig cfg) {
        if (cfg == null) return;
        this.layout = cfg;
        if (appCtx != null) {
            appCtx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_V5_LAYOUT_JSON, cfg.toJson()).apply();
        }
        markDirty();
    }

    public void setPreset(String presetId) {
        String canon = ClusterStyleRegistry.canonicalId(presetId);
        setLayout(ClusterLayoutConfig.forPreset(canon));
    }

    public void setDisplayEnabled(boolean enable) {
        displayEnabled = enable;
        if (appCtx != null) {
            appCtx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_V5_DISPLAY_ON, enable).apply();
        }
        sendDisplayCtrlAsync(enable);
        markDirty();
        updateConnState();
    }

    public void setEditMode(boolean edit, ClusterWidgetId selected) {
        synchronized (scene) {
            scene.editMode = edit;
            scene.selectedWidget = selected;
        }
        markDirty();
    }

    public void cycleInfoCardPage() {
        synchronized (scene) {
            scene.infoCardPage = (scene.infoCardPage + 1) % 4;
            scene.subpageFlashPage = scene.infoCardPage;
            scene.subpageFlashUntilMs = SystemClock.elapsedRealtime() + 1500L;
        }
        markDirty();
    }

    private void sendDisplayCtrlAsync(final boolean enable) {
        ctrlTx.execute(() -> {
            OutputStream os = ctrlOut;
            if (os == null) return;
            try {
                byte[] pl = new byte[] { (byte) (enable ? 1 : 0), 0, 0, 0 };
                byte[] f = Cpv5Protocol.encodeFrame(Cpv5Protocol.MSG_DISP_CTRL, 0, seqGen.getAndIncrement(), pl, pl.length);
                synchronized (os) { os.write(f); os.flush(); }
            } catch (Throwable ignored) {}
        });
    }

    private void updateConnState() {
        ConnState cur = getConnState();
        if (cur != lastNotifiedState) {
            lastNotifiedState = cur;
            try { ClusterStateStore.get().notifyChanged("conn"); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------ TCP 10004 control + telemetry
    private void ctrlAcceptLoop() {
        while (running.get()) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(Cpv5Protocol.CTRL_PORT));
                ctrlServer = ss;
                while (running.get()) {
                    Socket s = ss.accept();
                    s.setTcpNoDelay(true);
                    s.setSoTimeout(8000);
                    ctrlSock = s;
                    ctrlOut = s.getOutputStream();
                    ctrlConnected = true;
                    legacyV4Detected = false;
                    updateConnState();
                    AppLog.log(appCtx, "CPV5", "Cluster connected on TCP 10004 from " + s.getRemoteSocketAddress());
                    sendDisplayCtrlAsync(displayEnabled);
                    handleCtrlClient(s);
                    ctrlConnected = false;
                    ctrlOut = null;
                    updateConnState();
                    closeQuiet(s);
                }
            } catch (Throwable t) {
                if (running.get()) {
                    AppLog.log(appCtx, "CPV5", "Ctrl server retry in 1.5s: " + t.getMessage());
                    try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                }
            } finally {
                closeQuiet(ss);
                if (ctrlServer == ss) ctrlServer = null;
            }
        }
    }

    private void handleCtrlClient(Socket s) {
        byte[] hdr = new byte[Cpv5Protocol.HDR_BYTES];
        byte[] buf = new byte[512];
        try {
            InputStream in = s.getInputStream();
            while (running.get() && !s.isClosed()) {
                if (!readExact(in, hdr, Cpv5Protocol.HDR_BYTES)) break;
                if (Cpv5Protocol.isLegacyV4Header(hdr)) {
                    legacyV4Detected = true;
                    updateConnState();
                    AppLog.log(appCtx, "CPV5", "Detected legacy v4.x firmware on TCP 10004 — prompt user to flash v5.0");
                    break;
                }
                Cpv5Protocol.Header h = Cpv5Protocol.decodeHeader(hdr);
                if (h == null || h.payloadLen > buf.length) break;
                if (h.payloadLen > 0 && !readExact(in, buf, h.payloadLen)) break;
                if (h.payloadLen > 0 && !Cpv5Protocol.verifyCrc32(buf, 0, h.payloadLen, h.crc32)) continue;
                if (h.type == Cpv5Protocol.MSG_TELEMETRY_RAW && h.payloadLen >= 204) {
                    onTelemetry(buf);
                }
            }
        } catch (Throwable ignored) {}
    }

    private final byte[] telP10 = new byte[112];
    private final byte[] telP11 = new byte[56];

    private void onTelemetry(byte[] pl) {
        fwVersion = Cpv5Protocol.rdLe32(pl, 0);
        clusterDecodedFrames = Cpv5Protocol.rdLe32(pl, 16);
        int prevErr = clusterErrFrames;
        clusterErrFrames = Cpv5Protocol.rdLe32(pl, 20);
        boolean prevActive = clusterVideoActive;
        clusterVideoActive = (pl[24] & 0xFF) != 0;
        int subSeq = Cpv5Protocol.rdLe32(pl, 28);
        int dayNight = pl[32] & 0xFF;
        System.arraycopy(pl, 36, telP10, 0, 112);
        System.arraycopy(pl, 36 + 112, telP11, 0, 56);

        // Auto-disable native JPEG if the hardware decoder rejects a native-encoded frame
        if (lastSentNative && clusterErrFrames > errFramesAtNativeSend && !nativeJpegDisabled) {
            nativeJpegDisabled = true;
            AppLog.log(appCtx, "CPV5", "Native JPEG frame rejected by cluster decoder (err " + prevErr + "->"
                    + clusterErrFrames + "), falling back to Bitmap.compress");
            lastSentNative = false;
        }

        VehicleSignals sig = VehicleSignals.parse(telP10, telP11, dayNight, subSeq);
        long now = System.currentTimeMillis();
        tripComputer.update(sig, now);
        TripHistoryStore.onV5Snapshot(sig, tripComputer.snapshot(), now);

        if (sig.speedKmh == 0) {
            if (idleStartMs == 0L) idleStartMs = now;
        } else {
            idleStartMs = 0L;
        }

        boolean newPage = false;
        if (lastSubpageSeq >= 0 && subSeq != lastSubpageSeq) {
            newPage = true;
        }
        lastSubpageSeq = subSeq;

        synchronized (scene) {
            if (newPage) {
                scene.infoCardPage = (scene.infoCardPage + 1) % 4;
                scene.subpageFlashPage = scene.infoCardPage;
                scene.subpageFlashUntilMs = SystemClock.elapsedRealtime() + 1500L;
            }
            scene.signals = sig;
            scene.trip = tripComputer.snapshot();
            scene.clusterConnected = ctrlConnected && vidConnected;
        }
        if (prevActive != clusterVideoActive) updateConnState();
        dirty = true; // telemetry changed: let the render loop apply minInterval pacing
        signalRender(); // wake render loop; fingerprint decides whether to redraw
    }

    /** Archives the current v5 trip and resets the integrator (head-unit button / phone action). */
    public void resetAndArchiveTrip(Context ctx) {
        TripComputer.Snapshot snap = tripComputer.snapshot();
        if (ctx != null && snap != null && snap.tripKm >= 0.1f) {
            TripHistoryStore.archiveV5Snapshot(ctx, snap);
        }
        tripComputer.reset();
        idleStartMs = 0L;
        synchronized (scene) {
            scene.trip = tripComputer.snapshot();
        }
        markDirty();
    }

    /** Called by the bridge watchdog: auto-archive when parked/idle for >5 minutes. */
    public void maybeArchiveTripOnIdle(Context ctx) {
        long idle = idleStartMs;
        if (ctx == null || idle <= 0L) return;
        if (System.currentTimeMillis() - idle < 300_000L) return;
        TripComputer.Snapshot snap = tripComputer.snapshot();
        if (snap == null || snap.tripKm < 0.1f) return;
        TripHistoryStore.archiveV5Snapshot(ctx, snap);
        tripComputer.reset();
        idleStartMs = System.currentTimeMillis();
        synchronized (scene) {
            scene.trip = tripComputer.snapshot();
        }
        markDirty();
        AppLog.log(ctx, "TRIP", "驻车超 5 分钟，已自动归档行程并清零");
    }

    // ------------------------------------------------------------ TCP 10006 video stream
    private void vidAcceptLoop() {
        while (running.get()) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(Cpv5Protocol.VID_PORT));
                vidServer = ss;
                while (running.get()) {
                    Socket s = ss.accept();
                    s.setTcpNoDelay(true);
                    s.setSendBufferSize(256 * 1024);
                    vidSock = s;
                    vidOut = s.getOutputStream();
                    vidConnected = true;
                    updateConnState();
                    markDirty();
                    AppLog.log(appCtx, "CPV5", "Cluster connected on TCP 10006 HW-JPEG stream");
                    try {
                        InputStream in = s.getInputStream();
                        byte[] tmp = new byte[64];
                        while (running.get() && in.read(tmp) >= 0) { /* drain */ }
                    } catch (Throwable ignored) {}
                    vidConnected = false;
                    vidOut = null;
                    updateConnState();
                    closeQuiet(s);
                }
            } catch (Throwable t) {
                if (running.get()) {
                    AppLog.log(appCtx, "CPV5", "Vid server retry in 1.5s: " + t.getMessage());
                    try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                }
            } finally {
                closeQuiet(ss);
                if (vidServer == ss) vidServer = null;
            }
        }
    }

    private static final Pattern P_TL_SEC = Pattern.compile("(\\d+)");

    private void syncAppSourcesIntoScene() {
        Context ctx = appCtx;
        if (ctx != null) {
            assetLoader.reloadIfNeeded(ctx, scene);
            ClusterStateStore.get().applyToScene(ctx, scene);
        }

        // Lane guidance, camera alert and segmented traffic from NavController
        scene.laneActive = NavController.isLaneActive();
        scene.laneRecommended = NavController.lastLaneRecommended();
        scene.laneIcons = NavController.lastLaneIcons();
        scene.laneTypes = NavController.lastLaneTypes();
        scene.cameraActive = NavController.isCameraActive();
        scene.cameraText = NavController.lastCameraText();
        scene.cameraLimit = NavController.lastCameraLimit();
        scene.tmcActive = NavController.isTmcActive();
        scene.tmcStatus = NavController.lastTmcStatus();
        scene.tmcFrac = NavController.lastTmcFrac();

        // NavController live state (all 8 turn codes)
        String[] nav = NavController.lastNavState();
        boolean navVis = NavController.isCardVisible();
        scene.navActive = (navVis && nav != null && nav.length >= 5
                && (!nav[1].isEmpty() || !nav[2].isEmpty() || !nav[3].isEmpty() || !nav[4].isEmpty()))
                || scene.laneActive || scene.cameraActive || scene.tmcActive;
        if (scene.navActive && nav != null && nav.length >= 5) {
            String ic = nav[0] != null ? nav[0] : "";
            scene.navTurnCode = turnCodeForIcon(ic);
            scene.navTurnDist = nav[1] != null ? nav[1] : "";
            scene.navNextRoad = nav[2] != null ? nav[2] : "";
            scene.navRemain = nav[3] != null ? nav[3] : "";
            scene.navEta = nav[4] != null ? nav[4] : "";
        } else {
            // Clear stale guidance so idle nav card never shows the previous route.
            scene.navTurnCode = 0;
            scene.navTurnDist = "";
            scene.navNextRoad = "";
            scene.navRemain = "";
            scene.navEta = "";
        }

        // Traffic light & speed limit from DynInfo
        scene.navSpeedLimit = DynInfo.getLimitKmh();
        String tl = DynInfo.getTrafficText();
        if (tl != null && !tl.isEmpty()) {
            scene.trafficLightActive = true;
            scene.trafficLightColor = tl.contains("红") ? 1 : (tl.contains("绿") ? 2 : 3);
            Matcher m = P_TL_SEC.matcher(tl);
            scene.trafficLightSec = m.find() ? Integer.parseInt(m.group(1)) : 0;
        } else {
            scene.trafficLightActive = false;
        }

        // Lyrics, song metadata, album art & progress from NavNotificationService.
        // lastLyricWindow() returns 9 entries: index 4 is the CURRENT line (offsets -4..+4).
        String[] lyr = NavNotificationService.lastLyricWindow();
        int lyricLines = ClusterStateStore.get().lyricLines(ctx);
        scene.applyLyricWindow(lyr, lyricLines);
        String sTitle = NavNotificationService.lastSongTitle();
        String sArtist = NavNotificationService.lastSongArtist();
        scene.songTitle = sTitle != null ? sTitle : "";
        scene.songArtist = sArtist != null ? sArtist : "";
        scene.albumArt = AndroidClusterBackend.wrap(NavNotificationService.lastAlbumArtBitmap());
        scene.lyricProgressPermille = NavNotificationService.lastLyricPermille();
        int ps = NavNotificationService.lastLyricPosSec();
        int ds = NavNotificationService.lastLyricDurSec();
        if (ds > 0) {
            scene.lyricTimeElapsed = String.format(java.util.Locale.US, "%02d:%02d", ps / 60, ps % 60);
            scene.lyricTimeTotal = String.format(java.util.Locale.US, "%02d:%02d", ds / 60, ds % 60);
        }
        scene.clusterConnected = ctrlConnected && vidConnected;
        scene.animMs = SystemClock.elapsedRealtime();
        scene.outsideTempText = "";
    }

    /** Maps NavController icon resource names to the 8-code nav glyph set. */
    public static int turnCodeForIcon(String icon) {
        if (icon == null) return 0;
        if (icon.contains("SlightLeft")) return 3;
        if (icon.contains("SlightRight")) return 4;
        if (icon.contains("Uturn")) return 5;
        if (icon.contains("Roundabout")) return 6;
        if (icon.contains("Arrive")) return 7;
        if (icon.contains("Left")) return 1;
        if (icon.contains("Right")) return 2;
        return 0;
    }

    private boolean isAnimating(long nowMs) {
        ClusterStyle style = ClusterStyleRegistry.get(layout.getPresetId());
        boolean vinylPlaying = ClusterLayoutConfig.PRESET_VINYL_STAGE.equals(style.id())
                && scene.songTitle != null && !scene.songTitle.isEmpty();
        boolean flash = scene.subpageFlashUntilMs > 0 && nowMs < scene.subpageFlashUntilMs;
        return vinylPlaying || flash;
    }

    private static final class DirectBaos extends ByteArrayOutputStream {
        DirectBaos(int cap) { super(cap); }
        byte[] rawBuf() { return buf; }
    }

    private final byte[] nativeOut = new byte[280 * 1024];
    private byte[] encodedRaw;
    private int encodedLen;
    private boolean encodedNative;

    private void renderLoop() {
        try { Thread.currentThread().setPriority(Thread.NORM_PRIORITY + 1); } catch (Throwable ignored) {}
        DirectBaos baos = new DirectBaos(192 * 1024);
        byte[] txHdr = new byte[Cpv5Protocol.HDR_BYTES];
        Canvas reusableCanvas = new Canvas();
        AndroidClusterCanvas androidCanvas = new AndroidClusterCanvas(reusableCanvas);
        long lastUiNotifyMs = 0L;
        long fpsWindowStart = SystemClock.elapsedRealtime();
        int fpsCount = 0;

        while (running.get()) {
            try {
                long now = SystemClock.elapsedRealtime();
                OutputStream vos = vidOut;
                boolean streaming = (vos != null && displayEnabled && !UpgradeService.isRunning());
                boolean casting = scene.hasPip();
                boolean animating = isAnimating(now);
                int targetFps = 30;
                Context rctx = appCtx;
                if (rctx != null) targetFps = ClusterStateStore.get().targetFps(rctx);
                long castInterval = Math.max(16L, 1000L / Math.max(10, targetFps));
                if (!casting) adaptiveExtraMs = 0L;
                long baseInterval = animating ? 66L : (streaming ? (casting ? castInterval + adaptiveExtraMs : 45L) : 100L);
                long minInterval = baseInterval;
                long sinceRender = now - lastRenderMs;
                boolean due = dirty || animating || (streaming && sinceRender >= 400L) || sinceRender >= 1500L;
                if (!due) {
                    long nextDue = streaming ? (400L - sinceRender) : (1500L - sinceRender);
                    long wait = Math.max(20L, Math.min(streaming ? 200L : 400L, nextDue));
                    synchronized (renderSignal) {
                        renderSignal.wait(wait);
                    }
                    long t = SystemClock.elapsedRealtime();
                    if (streaming && lastJpegLen > 0 && t - lastSentMs >= 1000L) {
                        sendCachedJpeg(vos, txHdr, t);
                    }
                    continue;
                }
                if (sinceRender < minInterval) {
                    long wait = Math.max(5L, minInterval - sinceRender);
                    synchronized (renderSignal) {
                        renderSignal.wait(wait);
                    }
                    continue;
                }
                dirty = false;
                syncAppSourcesIntoScene();
                long fp = SceneFingerprint.compute(scene, layout, pipVersion);
                boolean changed = fp != lastFingerprint || !hasRendered || forceRender;
                if (!changed && !animating) {
                    lastRenderMs = now;
                    if (streaming && lastJpegLen > 0 && now - lastSentMs >= 1000L) {
                        sendCachedJpeg(vos, txHdr, now);
                    }
                    continue;
                }
                Bitmap bm = renderBitmap;
                if (bm == null || bm.isRecycled()) {
                    Thread.sleep(50);
                    continue;
                }
                reusableCanvas.setBitmap(bm);
                synchronized (scene) {
                    engine.render(androidCanvas, scene, layout);
                }
                reusableCanvas.setBitmap(null);

                // Publish completed frame atomically; old display becomes next render target
                synchronized (displayLock) {
                    Bitmap oldDisplay = displayBitmap;
                    displayBitmap = bm;
                    renderBitmap = oldDisplay;
                }

                if (now - lastUiNotifyMs >= 66L) {
                    lastUiNotifyMs = now;
                    FrameListener fl = listener;
                    if (fl != null) fl.onFrameRendered();
                }

                if (streaming) {
                    long encStart = SystemClock.elapsedRealtime();
                    boolean encodedOk = encodeFrame(bm, baos, casting);
                    long encEnd = SystemClock.elapsedRealtime();
                    lastEncodeMs = encEnd - encStart;
                    avgEncodeMs = avgEncodeMs <= 0f ? lastEncodeMs : (avgEncodeMs * 0.85f + lastEncodeMs * 0.15f);
                    if (encodedOk) {
                        long sentAt = SystemClock.elapsedRealtime();
                        boolean ok = sendEncoded(vos, txHdr, encodedRaw, encodedLen, sentAt);
                        long sendEnd = SystemClock.elapsedRealtime();
                        lastSendMs = sendEnd - sentAt;
                        if (ok) {
                            byte[] lb = lastJpegBuf;
                            if (lb.length < encodedLen) {
                                lb = new byte[Math.max(encodedLen, 280 * 1024)];
                                lastJpegBuf = lb;
                            }
                            System.arraycopy(encodedRaw, 0, lb, 0, encodedLen);
                            lastJpegLen = encodedLen;
                            lastJpegAtMs = sentAt;
                            if (encodedNative) {
                                lastSentNative = true;
                                errFramesAtNativeSend = clusterErrFrames;
                            }
                            lastSentMs = sentAt;
                            fpsCount++;
                        }
                        // Adaptive backpressure: if encode+send exceeds the frame budget,
                        // stretch the interval gradually (up to +120 ms) and recover slowly.
                        long workMs = lastEncodeMs + lastSendMs;
                        if (workMs > Math.max(8L, castInterval - 2L) && casting) {
                            adaptiveExtraMs = Math.min(120L, adaptiveExtraMs + Math.max(2L, workMs / 4L));
                        } else if (adaptiveExtraMs > 0L) {
                            adaptiveExtraMs = Math.max(0L, adaptiveExtraMs - 4L);
                        }
                    } else {
                        jpegBudget.onFailure();
                    }
                }

                lastFingerprint = fp;
                forceRender = false;
                hasRendered = true;
                lastRenderMs = now;

                if (now - fpsWindowStart >= 1000L) {
                    scene.liveFps = fpsCount;
                    fpsCount = 0;
                    fpsWindowStart = now;
                }
            } catch (Throwable t) {
                try { Thread.sleep(100); } catch (InterruptedException ignored) {}
            }
        }
    }

    private boolean sendEncoded(OutputStream vos, byte[] txHdr, byte[] raw, int len, long now) {
        if (vos == null || len <= 0 || len > Cpv5Protocol.MAX_PAYLOAD) return false;
        try {
            Cpv5Protocol.encodeHeaderInto(txHdr, Cpv5Protocol.MSG_FRAME_JPEG, 0, seqGen.getAndIncrement(), raw, len);
            synchronized (vos) {
                vos.write(txHdr, 0, Cpv5Protocol.HDR_BYTES);
                vos.write(raw, 0, len);
                vos.flush();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void sendCachedJpeg(OutputStream vos, byte[] txHdr, long now) {
        int len = lastJpegLen;
        byte[] jpg = lastJpegBuf;
        if (len <= 0 || jpg.length < len) return;
        if (sendEncoded(vos, txHdr, jpg, len, now)) lastSentMs = now;
    }

    /**
     * Adaptive JPEG policy:
     *  - pure instrument frames: Q92, fallback Q86 -> Q78 only if > 245KB;
     *  - casting/map frames: try Q90/Q86/Q82/Q78, targeting <= 235KB (never a cliff to Q74);
     *  - uses WP7 native 4:2:2/4:4:4 encoder when available, else Bitmap.compress 4:2:0.
     */
    private boolean encodeFrame(Bitmap bm, DirectBaos baos, boolean casting) {
        int targetQ = 92;
        Context ctx = appCtx;
        if (ctx != null) targetQ = ClusterStateStore.get().jpegQuality(ctx);
        jpegBudget.syncBaseQuality(targetQ);
        int[] qualities = jpegBudget.qualityLadder(casting ? 5 : 3);
        int targetKb = casting ? 235 : 245;
        boolean useNative = NativeJpeg.available() && !nativeJpegDisabled && isJpegNativeEnabled();
        if (useNative) {
            int chroma = getJpegChromaMode();
            int bestLen = -1, bestQ = qualities[0];
            for (int q : qualities) {
                int n = NativeJpeg.encode(bm, q, chroma, nativeOut);
                if (n <= 0) { bestLen = -1; break; }
                bestLen = n;
                bestQ = q;
                if (n <= targetKb * 1024 || q == qualities[qualities.length - 1]) {
                    encodedRaw = nativeOut;
                    encodedLen = n;
                    encodedNative = true;
                    lastJpegQuality = q;
                    if (n > targetKb * 1024) jpegBudget.onOverflow(q); else jpegBudget.onSuccess(q, n);
                    return n <= Cpv5Protocol.MAX_PAYLOAD;
                }
            }
            if (bestLen > 0 && bestLen <= Cpv5Protocol.MAX_PAYLOAD) {
                encodedRaw = nativeOut;
                encodedLen = bestLen;
                encodedNative = true;
                lastJpegQuality = bestQ;
                if (bestLen > targetKb * 1024) jpegBudget.onOverflow(bestQ); else jpegBudget.onSuccess(bestQ, bestLen);
                return true;
            }
        }
        int chosenLen = 0, chosenQ = qualities[0];
        for (int q : qualities) {
            baos.reset();
            bm.compress(Bitmap.CompressFormat.JPEG, q, baos);
            int n = baos.size();
            chosenLen = n;
            chosenQ = q;
            if (n <= targetKb * 1024 || q == qualities[qualities.length - 1]) break;
        }
        if (chosenLen <= 0 || chosenLen > Cpv5Protocol.MAX_PAYLOAD) {
            jpegBudget.onFailure();
            return false;
        }
        encodedRaw = baos.rawBuf();
        encodedLen = chosenLen;
        encodedNative = false;
        lastJpegQuality = chosenQ;
        if (chosenLen > targetKb * 1024) jpegBudget.onOverflow(chosenQ); else jpegBudget.onSuccess(chosenQ, chosenLen);
        return true;
    }

    private static boolean readExact(InputStream in, byte[] buf, int len) throws Exception {
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r < 0) return false;
            off += r;
        }
        return true;
    }

    private static void closeQuiet(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (Throwable ignored) {}
    }
}
