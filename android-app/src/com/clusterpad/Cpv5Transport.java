package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dual-port CPV5 transport & adaptive 15-30 fps render loop for ClusterPad v5.0.
 *  - TCP 10004: receives TELEMETRY_RAW (112B pkt10 + 56B pkt11), detects legacy v4.x firmware,
 *               sends DISPLAY_CTRL & KEEPALIVE.
 *  - TCP 10006: renders 1280x480 Canvas via ClusterRenderEngine -> Baseline JPEG -> cluster HW decoder.
 *  - Shares the exact rendered Bitmap with ClusterPreviewView and latest JPEG with LanLogServer.
 */
public final class Cpv5Transport {
    public static final String KEY_V5_LAYOUT_JSON = "v5_layout_json";
    public static final String KEY_V5_DISPLAY_ON  = "v5_display_enabled";

    private static final Cpv5Transport INSTANCE = new Cpv5Transport();
    public static Cpv5Transport get() { return INSTANCE; }

    public interface FrameListener {
        void onFrameRendered();
    }

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger seqGen = new AtomicInteger(1);
    private final ClusterRenderEngine engine = new ClusterRenderEngine();
    private final TripComputer tripComputer = new TripComputer();
    private final CarModelAssetLoader assetLoader = new CarModelAssetLoader();
    private final ClusterSceneState scene = new ClusterSceneState();

    private volatile Context appCtx;
    private volatile ClusterLayoutConfig layout = ClusterLayoutConfig.forPreset(ClusterLayoutConfig.PRESET_STARLIGHT_MINIMAL);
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

    private volatile ServerSocket ctrlServer, vidServer;
    private volatile Socket ctrlSock, vidSock;
    private volatile OutputStream ctrlOut, vidOut;
    private volatile Bitmap frameBitmap;
    private Bitmap backBitmap;
    private volatile byte[] lastJpeg = new byte[0];
    private volatile FrameListener listener;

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

    private volatile long lastPreviewReqMs = 0L;
    private volatile long lastJpegAtMs = 0L;

    public byte[] getLastJpeg() {
        long now = System.currentTimeMillis();
        lastPreviewReqMs = now;
        byte[] cur = lastJpeg;
        if (cur != null && cur.length > 0 && vidConnected && (now - lastJpegAtMs) < 1500L) {
            return cur;
        }
        Bitmap bm = frameBitmap;
        if (bm != null && !bm.isRecycled()) {
            try {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(96 * 1024);
                bm.compress(Bitmap.CompressFormat.JPEG, 82, baos);
                byte[] jpg = baos.toByteArray();
                lastJpeg = jpg;
                lastJpegAtMs = now;
                return jpg;
            } catch (Throwable ignored) {}
        }
        return cur != null ? cur : new byte[0];
    }

    public Bitmap getFrameBitmap() { return frameBitmap; }

    public String statusSummary() {
        if (legacyV4Detected) return "检测到旧版 v4.x 固件 · 请在「刷写仪表」刷入 v5.0";
        if (ctrlConnected && vidConnected) {
            if (!displayEnabled) return "v5.0 已连接 · 当前显示原厂界面（点击可切回）";
            String base = clusterVideoActive
                    ? ("v5.0 仪表已接管 · " + scene.liveFps + "fps · 已解码 " + clusterDecodedFrames + " 帧")
                    : ("v5.0 已连双通道 · 正在推送首帧 (" + clusterDecodedFrames + ")");
            if (clusterErrFrames > 0) base += " · 异常 " + clusterErrFrames;
            return base;
        }
        if (ctrlConnected) return "v5.0 控制通道已连(10004) · 等待画面通道(10006)…";
        if (vidConnected) return "v5.0 画面通道已连(10006) · 等待遥测通道(10004)…";
        return "v5.0 等待仪表连入 (刷完重启后保持本 App 运行)";
    }

    public synchronized void start(Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        if (appCtx != null) {
            SharedPreferences sp = appCtx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            String saved = sp.getString(KEY_V5_LAYOUT_JSON, "");
            if (!saved.isEmpty()) layout = ClusterLayoutConfig.fromJson(saved);
            displayEnabled = sp.getBoolean(KEY_V5_DISPLAY_ON, true);
            applyThemeModeLocked(sp.getString(ThemeState.KEY_THEME_MODE, ThemeState.THEME_MODE_AUTO));
        }
        if (!running.compareAndSet(false, true)) return;
        if (frameBitmap == null || frameBitmap.isRecycled()) {
            frameBitmap = Bitmap.createBitmap(ClusterRenderEngine.W, ClusterRenderEngine.H, Bitmap.Config.ARGB_8888);
        }
        if (backBitmap == null || backBitmap.isRecycled()) {
            backBitmap = Bitmap.createBitmap(ClusterRenderEngine.W, ClusterRenderEngine.H, Bitmap.Config.ARGB_8888);
        }
        ctrlThread = new Thread(this::ctrlAcceptLoop, "CPV5-Ctrl");
        vidThread = new Thread(this::vidAcceptLoop, "CPV5-Vid");
        renderThread = new Thread(this::renderLoop, "CPV5-Render");
        ctrlThread.setDaemon(true);
        vidThread.setDaemon(true);
        renderThread.setDaemon(true);
        ctrlThread.start();
        vidThread.start();
        renderThread.start();
        AppLog.log(appCtx, "CPV5", "Transport started (TCP 10004 ctrl/telemetry + TCP 10006 HW-JPEG)");
    }

    public synchronized void stop() {
        running.set(false);
        closeQuiet(ctrlSock); closeQuiet(vidSock);
        closeQuiet(ctrlServer); closeQuiet(vidServer);
        ctrlSock = null; vidSock = null;
        ctrlOut = null; vidOut = null;
        ctrlConnected = false; vidConnected = false;
    }

    public void markDirty() { dirty = true; }

    public void setThemeMode(String mode) {
        synchronized (scene) {
            applyThemeModeLocked(mode);
        }
        assetLoader.invalidate();
        dirty = true;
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
        dirty = true;
    }

    private final Object pipWriteLock = new Object();
    private Bitmap pipFrontBitmap, pipBackBitmap;
    private Canvas pipFrontCanvas, pipBackCanvas;

    public void setPipMapBitmap(Bitmap src) {
        setPipMapBitmap(src, false, true);
    }

    public void setPipMapBitmap(Bitmap src, boolean fullScreen, boolean coverScale) {
        if (src == null || src.isRecycled()) {
            synchronized (scene) {
                scene.pipMapBitmap = null;
                scene.pipFullScreen = false;
            }
            dirty = true;
            return;
        }
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) return;

        // Copy into back buffer OUTSIDE synchronized(scene) — zero render-thread contention!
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

            // O(1) pointer swap under scene lock (~50ns)
            synchronized (scene) {
                Bitmap oldFront = pipFrontBitmap;
                Canvas oldFrontC = pipFrontCanvas;
                pipFrontBitmap = back;
                pipFrontCanvas = backC;
                pipBackBitmap = oldFront;
                pipBackCanvas = oldFrontC;
                scene.pipMapBitmap = pipFrontBitmap;
                scene.pipFullScreen = fullScreen;
                scene.pipCoverScale = coverScale;
            }
        }
        dirty = true;
    }

    public void setLayout(ClusterLayoutConfig cfg) {
        if (cfg == null) return;
        this.layout = cfg;
        this.dirty = true;
        if (appCtx != null) {
            appCtx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_V5_LAYOUT_JSON, cfg.toJson()).apply();
        }
    }

    public void setPreset(String presetId) {
        setLayout(ClusterLayoutConfig.forPreset(presetId));
    }

    public void setDisplayEnabled(boolean enable) {
        displayEnabled = enable;
        if (appCtx != null) {
            appCtx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_V5_DISPLAY_ON, enable).apply();
        }
        sendDisplayCtrlAsync(enable);
        dirty = true;
    }

    public void setEditMode(boolean edit, ClusterWidgetId selected) {
        scene.editMode = edit;
        scene.selectedWidget = selected;
        dirty = true;
    }

    public void setPipFrame(Bitmap bm) {
        scene.pipMapBitmap = bm;
        dirty = true;
    }

    public void cycleInfoCardPage() {
        scene.infoCardPage = (scene.infoCardPage + 1) % 3;
        dirty = true;
    }

    private void sendDisplayCtrlAsync(final boolean enable) {
        new Thread(() -> {
            OutputStream os = ctrlOut;
            if (os == null) return;
            try {
                byte[] pl = new byte[] { (byte) (enable ? 1 : 0), 0, 0, 0 };
                byte[] f = Cpv5Protocol.encodeFrame(Cpv5Protocol.MSG_DISP_CTRL, 0, seqGen.getAndIncrement(), pl, pl.length);
                synchronized (os) { os.write(f); os.flush(); }
            } catch (Throwable ignored) {}
        }, "CPV5-CtrlTx").start();
    }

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
                    AppLog.log(appCtx, "CPV5", "Cluster connected on TCP 10004 from " + s.getRemoteSocketAddress());
                    sendDisplayCtrlAsync(displayEnabled);
                    handleCtrlClient(s);
                    ctrlConnected = false;
                    ctrlOut = null;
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
        clusterErrFrames = Cpv5Protocol.rdLe32(pl, 20);
        clusterVideoActive = (pl[24] & 0xFF) != 0;
        int subSeq = Cpv5Protocol.rdLe32(pl, 28);
        int dayNight = pl[32] & 0xFF;
        System.arraycopy(pl, 36, telP10, 0, 112);
        System.arraycopy(pl, 36 + 112, telP11, 0, 56);

        VehicleSignals sig = VehicleSignals.parse(telP10, telP11, dayNight, subSeq);
        tripComputer.update(sig, System.currentTimeMillis());

        if (lastSubpageSeq >= 0 && subSeq != lastSubpageSeq) {
            scene.infoCardPage = (scene.infoCardPage + 1) % 3;
        }
        lastSubpageSeq = subSeq;

        synchronized (scene) {
            scene.signals = sig;
            scene.trip = tripComputer.snapshot();
            scene.clusterConnected = ctrlConnected && vidConnected;
        }
        dirty = true;
    }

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
                    dirty = true;
                    AppLog.log(appCtx, "CPV5", "Cluster connected on TCP 10006 HW-JPEG stream");
                    try {
                        InputStream in = s.getInputStream();
                        byte[] tmp = new byte[64];
                        while (running.get() && in.read(tmp) >= 0) { /* drain */ }
                    } catch (Throwable ignored) {}
                    vidConnected = false;
                    vidOut = null;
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
        if (ctx != null) assetLoader.reloadIfNeeded(ctx, scene);

        // NavController live state
        String[] nav = NavController.lastNavState();
        boolean navVis = NavController.isCardVisible();
        scene.navActive = navVis && nav != null && nav.length >= 5 && (!nav[1].isEmpty() || !nav[2].isEmpty());
        if (scene.navActive) {
            String ic = nav[0] != null ? nav[0] : "";
            scene.navTurnCode = ic.contains("Left") ? 1 : (ic.contains("Right") ? 2 : 0);
            scene.navTurnDist = nav[1] != null ? nav[1] : "";
            scene.navNextRoad = nav[2] != null ? nav[2] : "";
            scene.navRemain = nav[3] != null ? nav[3] : "";
            scene.navEta = nav[4] != null ? nav[4] : "";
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

        // Lyrics, song metadata, album art & progress from NavNotificationService
        String[] lyr = NavNotificationService.lastLyricLines();
        if (lyr != null && lyr.length >= 3) {
            scene.lyricPrev = lyr[0] != null ? lyr[0] : "";
            scene.lyricCurr = lyr[1] != null ? lyr[1] : "";
            scene.lyricNext = lyr[2] != null ? lyr[2] : "";
        }
        String sTitle = NavNotificationService.lastSongTitle();
        String sArtist = NavNotificationService.lastSongArtist();
        scene.songTitle = sTitle != null ? sTitle : "";
        scene.songArtist = sArtist != null ? sArtist : "";
        scene.albumArt = NavNotificationService.lastAlbumArtBitmap();
        scene.lyricProgressPermille = NavNotificationService.lastLyricPermille();
        int ps = NavNotificationService.lastLyricPosSec();
        int ds = NavNotificationService.lastLyricDurSec();
        if (ds > 0) {
            scene.lyricTimeElapsed = String.format(java.util.Locale.US, "%02d:%02d", ps / 60, ps % 60);
            scene.lyricTimeTotal = String.format(java.util.Locale.US, "%02d:%02d", ds / 60, ds % 60);
        }
        scene.clusterConnected = ctrlConnected && vidConnected;
    }

    private static final class DirectBaos extends ByteArrayOutputStream {
        DirectBaos(int cap) { super(cap); }
        byte[] rawBuf() { return buf; }
    }

    private void renderLoop() {
        try { Thread.currentThread().setPriority(Thread.NORM_PRIORITY + 1); } catch (Throwable ignored) {}
        DirectBaos baos = new DirectBaos(192 * 1024);
        byte[] txHdr = new byte[Cpv5Protocol.HDR_BYTES];
        Canvas reusableCanvas = new Canvas();
        long lastRenderMs = 0L;
        long lastUiNotifyMs = 0L;
        long fpsWindowStart = System.currentTimeMillis();
        int fpsCount = 0;

        while (running.get()) {
            try {
                long now = System.currentTimeMillis();
                OutputStream vos = vidOut;
                boolean streaming = (vos != null && displayEnabled);
                boolean casting = (scene.pipMapBitmap != null);
                long minInterval = streaming ? (casting ? 33L : 45L) : 100L;
                long idleRefresh = streaming ? 800L : 2000L; // keepalive/clock refresh
                long elapsed = now - lastRenderMs;
                boolean needRender = (dirty && elapsed >= minInterval) || elapsed >= idleRefresh;
                if (!needRender) {
                    Thread.sleep(streaming ? 6 : 35);
                    continue;
                }
                dirty = false;
                lastRenderMs = now;
                syncAppSourcesIntoScene();

                Bitmap bm = backBitmap;
                if (bm == null || bm.isRecycled()) {
                    Thread.sleep(50);
                    continue;
                }
                reusableCanvas.setBitmap(bm);
                synchronized (scene) {
                    engine.render(reusableCanvas, scene, layout);
                }
                // Publish completed frame to UI thread atomically
                Bitmap prevFront = frameBitmap;
                frameBitmap = bm;
                backBitmap = prevFront;

                // Smooth ~15fps head-unit preview redraw without starving touch input
                if (now - lastUiNotifyMs >= 66L) {
                    lastUiNotifyMs = now;
                    FrameListener fl = listener;
                    if (fl != null) fl.onFrameRendered();
                }

                // Single-pass Q86 zero-copy JPEG stream directly to TCP 10006 (256KB hardware ceiling;
                // only re-encode if an extreme frame exceeds 245KB so normal/map frames never drop to Q74!)
                if (streaming) {
                    baos.reset();
                    bm.compress(Bitmap.CompressFormat.JPEG, 86, baos);
                    if (baos.size() > 245 * 1024) {
                        baos.reset();
                        bm.compress(Bitmap.CompressFormat.JPEG, 74, baos);
                    }
                    int jpgLen = baos.size();
                    byte[] raw = baos.rawBuf();
                    if (jpgLen > 0 && jpgLen <= Cpv5Protocol.MAX_PAYLOAD) {
                        if (now - lastPreviewReqMs < 5000L) {
                            lastJpeg = java.util.Arrays.copyOf(raw, jpgLen);
                            lastJpegAtMs = now;
                        }
                        Cpv5Protocol.encodeHeaderInto(txHdr, Cpv5Protocol.MSG_FRAME_JPEG, 0,
                                seqGen.getAndIncrement(), raw, jpgLen);
                        synchronized (vos) {
                            vos.write(txHdr, 0, Cpv5Protocol.HDR_BYTES);
                            vos.write(raw, 0, jpgLen);
                            vos.flush();
                        }
                        fpsCount++;
                    }
                }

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
