package com.clusterpad;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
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
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * ClusterPad v3.9 Multi-Engine Screen & Background App Casting Controller.
 *
 * Engines:
 *  - ENGINE_AMAP_SURFACE: true background offscreen Amap map via AutoSimilarWidgetService (zero foreground steal!)
 *  - ENGINE_VDISP:        experimental background secondary VirtualDisplay + `am start --display`
 *  - ENGINE_MEDIAPROJ:    fast GPU-scaled MediaProjection -> 640x352 ImageReader (zero 12MB screencap copy!)
 *  - ENGINE_ADB:          optimized persistent `su`/`adb screencap` fallback (MIN_COOLDOWN_MS=25ms)
 *
 * Detailed per-frame timing (capture/encode/send ms) and diagnostic probes are logged under [MIRROR]/[CAST_PROBE].
 */
public final class StreamingController {
    public interface Stats { void onStats(double fps, long sent, long dropped, String note); }

    public static final String KEY_FLATTEN      = "mirror_flatten";      // legacy; defaults false in v3.7+
    public static final String KEY_SCALE_MODE   = "mirror_scale_mode";   // "cover" | "contain"
    public static final String KEY_SWAP_RB      = "mirror_swap_rb";
    public static final String KEY_FPS          = "mirror_fps";
    public static final String KEY_REGION       = "mirror_region";
    public static final String KEY_AUTO_NAV     = "mirror_auto_nav";
    public static final String KEY_PIP_MODE     = "mirror_pip_mode";     // true=画中画, false=全屏
    public static final String KEY_PIP_X        = "mirror_pip_x";
    public static final String KEY_PIP_Y        = "mirror_pip_y";
    public static final String KEY_PIP_W        = "mirror_pip_w";
    public static final String KEY_PIP_H        = "mirror_pip_h";
    public static final String KEY_PIP_OPACITY  = "mirror_pip_opacity";  // 30..100 (%)
    public static final String KEY_TARGET_PKG   = "mirror_target_pkg";
    public static final String KEY_TARGET_LABEL = "mirror_target_label";
    public static final String KEY_CAST_ENGINE  = "mirror_cast_engine";
    public static final String KEY_PIP_STYLE    = "mirror_pip_style";   // auto | free | full
    public static final String PIP_STYLE_AUTO   = "auto";
    public static final String PIP_STYLE_FREE   = "free";
    public static final String PIP_STYLE_FULL   = "full";

    public static final String ENGINE_AUTO         = "auto";
    public static final String ENGINE_AMAP_SURFACE = "amap_surface";
    public static final String ENGINE_VDISP        = "virtual_display";
    public static final String ENGINE_MEDIAPROJ    = "mediaprojection";
    public static final String ENGINE_ADB          = "adb_screencap";

    public static final String[] ENGINES = {
            ENGINE_AUTO, ENGINE_AMAP_SURFACE, ENGINE_VDISP, ENGINE_MEDIAPROJ, ENGINE_ADB
    };
    public static final String[] ENGINE_LABELS = {
            "自动优选", "高德离屏(后台)", "虚拟副屏(后台)", "录屏高速(前台)", "ADB截图(兜底)"
    };

    public static final String SCALE_COVER   = "cover";
    public static final String SCALE_CONTAIN = "contain";

    // Golden Borderless Center PiP (1.813:1 matching 2325x1280 head unit, zero overlap with OEM widgets!)
    public static final int BEST_PIP_X       = 368;
    public static final int BEST_PIP_Y       = 108;
    public static final int BEST_PIP_W       = 544;
    public static final int BEST_PIP_H       = 300;
    public static final int BEST_PIP_OPACITY = 95;

    private static final long MIN_COOLDOWN_MS = 25L; // Light yield for ADB screencap while maximizing fps

    private static final int LEGACY_FRAME_BYTES = 5 + ScreenFrameConverter.OUT_RGB565_BYTES;
    private static final int LEGACY_FRAME_LEN = 16 + LEGACY_FRAME_BYTES + 4;

    private static final Object ENCODE_LOCK = new Object();

    private static volatile boolean running = false;
    private static volatile boolean autoStarted = false;
    private static volatile boolean autoSuppressed = false;
    private static volatile long lastNavSeenAt = 0;
    private static volatile int session = 0;
    private static volatile boolean suAvailable = true;
    private static volatile String activeEngine = "";

    private static Thread adbThread;
    private static LocalAdb.Session adbSession;
    private static AmapMapSurfaceClient amapClient;
    private static VirtualDisplayCast vdispClient;
    private static MediaProjection mediaProjection;
    private static VirtualDisplay mpDisplay;
    private static ImageReader mpReader;
    private static HandlerThread mpThread;

    private static volatile long sent, dropped, bytesTotal;
    private static volatile long windowStart, windowFrames;
    private static volatile long lastCapMs, lastEncMs, lastSendMs;
    private static volatile long perfLogCount;
    private static volatile Stats stats;

    // Reusable encoding buffers — dynamically sized to active stream resolution (480x320 or 640x352)
    private static int bufW = 0, bufH = 0;
    private static byte[] legacyFrame;
    private static short[] prevRgb565;
    private static short[] currRgb565;
    private static final int REF_RING_SIZE = 4;
    private static final int[] REF_FIDS = new int[REF_RING_SIZE];
    private static short[][] refRingBufs;
    private static int refRingNext = 0;
    private static volatile boolean forceKeyframeNext = true;
    private static volatile long lastAckAt = 0;
    private static volatile long lastKeyAt = 0;
    private static final VideoEncoderV3.Scratch ENC_SCRATCH = new VideoEncoderV3.Scratch();
    private static Bitmap workBmp;
    private static ByteBuffer workBuf;
    private static ShortBuffer workShortBuf;
    private static Bitmap v5CropBmp;
    private static int[] v5ArgbPixels;
    private static int v5CropW = 0, v5CropH = 0;
    private static Bitmap v5FullBmp;
    private static ByteBuffer v5FullBuf;
    private static int v5FullW = 0, v5FullH = 0;
    private static Canvas v5Canvas;
    private static Paint v5Paint;
    private static Rect v5SrcRect;
    private static Rect v5DstRect;
    private static final ByteArrayOutputStream JPEG_BOS = new ByteArrayOutputStream(40960);
    private static int keyframeCounter = 0;
    private static boolean hasPrevFrame = false;

    // Cached options
    private static volatile boolean optFlatten = false;
    private static volatile String optScaleMode = SCALE_COVER;
    private static volatile boolean optSwapRb = false;
    private static volatile boolean optPip = true;
    private static volatile int optFps = 20;
    private static volatile float optRx = 0f, optRy = 0f, optRw = 1f, optRh = 1f;
    private static volatile int optPipX = BEST_PIP_X, optPipY = BEST_PIP_Y;
    private static volatile int optPipW = BEST_PIP_W, optPipH = BEST_PIP_H;
    private static volatile int optPipOpacity = BEST_PIP_OPACITY;
    private static volatile String optEngine = ENGINE_AUTO;
    private static volatile String optPipStyle = PIP_STYLE_AUTO;

    private StreamingController() {}

    public static boolean isRunning() { return running; }
    private static boolean v5LinkActive() {
        try { return Cpv5Transport.get().isVidConnected() || Cpv5Transport.get().isCtrlConnected(); }
        catch (Throwable ignored) { return false; }
    }
    public static boolean isAutoStarted() { return autoStarted; }
    public static String activeEngine() { return activeEngine; }

    /** Called by ReverseChannel when v3.3+ firmware sends subtype 24 Video ACK/NACK. */
    public static void onVideoAck(int fid, int status) {
        if (fid <= 0) return;
        synchronized (ENCODE_LOCK) {
            if (status == 0) {
                lastAckAt = SystemClock.elapsedRealtime();
                int px = bufW * bufH;
                if (refRingBufs != null && prevRgb565 != null && px > 0 && prevRgb565.length >= px) {
                    for (int i = 0; i < REF_RING_SIZE; i++) {
                        if (REF_FIDS[i] == fid && refRingBufs[i] != null && refRingBufs[i].length >= px) {
                            System.arraycopy(refRingBufs[i], 0, prevRgb565, 0, px);
                            hasPrevFrame = true;
                            break;
                        }
                    }
                }
            } else {
                forceKeyframeNext = true;
                hasPrevFrame = false;
            }
        }
    }

    public static String checkFirmwareSafety() {
        ReverseChannel rev = ReverseChannel.get();
        int v = rev.getFirmwareVersion();
        if (rev.isActive() && v > 0) {
            int major = (v >> 16) & 0xFFFF;
            int minor = v & 0xFFFF;
            if (major == 3 && minor < 6) {
                return "当前仪表固件为 " + rev.firmwareVersionLabel()
                        + "，存在显存崩溃缺陷，请先到「③ 刷写仪表」升级到 v3.7 后再投屏";
            }
        }
        return null;
    }

    public static String engineLabel(String eng) {
        if (eng == null) return "自动优选";
        for (int i = 0; i < ENGINES.length; i++) {
            if (ENGINES[i].equals(eng)) return ENGINE_LABELS[i];
        }
        return eng;
    }

    public static String modeLabel() {
        if (!running) return "未运行";
        String shape = optPip ? ("画中画 " + optPipW + "×" + optPipH) : "全屏";
        String res = (v5LinkActive() || ReverseChannel.get().supportsHdStream()) ? "1280×720" : "480×320";
        String eng = activeEngine.isEmpty() ? "" : (" · " + engineLabel(activeEngine));
        return shape + " · " + res + eng;
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------ options
    public static void reloadOptions(Context ctx) {
        if (ctx == null) return;
        SharedPreferences p = sp(ctx);
        optFlatten = p.getBoolean(KEY_FLATTEN, false);
        String sm = p.getString(KEY_SCALE_MODE, SCALE_COVER);
        optScaleMode = SCALE_CONTAIN.equals(sm) ? SCALE_CONTAIN : SCALE_COVER;
        optSwapRb = p.getBoolean(KEY_SWAP_RB, false);
        optPip = p.getBoolean(KEY_PIP_MODE, true);
        optFps = PixelOps.clamp(p.getInt(KEY_FPS, 20), 2, 30);
        optPipW = PixelOps.clamp(p.getInt(KEY_PIP_W, BEST_PIP_W), 220, 960);
        optPipH = PixelOps.clamp(p.getInt(KEY_PIP_H, BEST_PIP_H), 140, 440);
        optPipX = PixelOps.clamp(p.getInt(KEY_PIP_X, BEST_PIP_X), 0, Math.max(0, 1280 - optPipW));
        optPipY = PixelOps.clamp(p.getInt(KEY_PIP_Y, BEST_PIP_Y), 0, Math.max(0, 480 - optPipH));
        optPipOpacity = PixelOps.clamp(p.getInt(KEY_PIP_OPACITY, BEST_PIP_OPACITY), 30, 100);
        optEngine = p.getString(KEY_CAST_ENGINE, ENGINE_AUTO);
        optPipStyle = p.getString(KEY_PIP_STYLE, PIP_STYLE_AUTO);
        if (!optPip) optPipStyle = PIP_STYLE_FULL;
        float[] region = parseRegion(p.getString(KEY_REGION, null));
        optRx = region[0]; optRy = region[1]; optRw = region[2]; optRh = region[3];
    }

    public static String castEngine(Context ctx) { reloadOptions(ctx); return optEngine; }
    public static void setCastEngine(Context ctx, String eng) {
        String v = ENGINE_AUTO;
        if (eng != null) {
            for (String e : ENGINES) if (e.equals(eng)) { v = e; break; }
        }
        sp(ctx).edit().putString(KEY_CAST_ENGINE, v).apply();
        optEngine = v;
        AppLog.log(ctx, "MIRROR", "切换投屏引擎模式: " + engineLabel(v) + " (" + v + ")");
    }

    public static boolean flattenEnabled(Context ctx) { reloadOptions(ctx); return optFlatten; }
    public static String scaleMode(Context ctx) { reloadOptions(ctx); return optScaleMode; }
    public static boolean swapRbEnabled(Context ctx) { reloadOptions(ctx); return optSwapRb; }
    public static boolean pipModeEnabled(Context ctx) { reloadOptions(ctx); return optPip; }
    /** 0 = adaptive window (fits captured aspect in style safe zone), 1 = free rect, 2 = fullscreen. */
    public static int pipStyle(Context ctx) {
        reloadOptions(ctx);
        if (!optPip) return 2;
        return PIP_STYLE_FREE.equals(optPipStyle) ? 1 : 0;
    }
    public static void setPipStyle(Context ctx, int mode) {
        if (ctx == null) return;
        String st = mode == 1 ? PIP_STYLE_FREE : (mode == 2 ? PIP_STYLE_FULL : PIP_STYLE_AUTO);
        sp(ctx).edit().putString(KEY_PIP_STYLE, st).putBoolean(KEY_PIP_MODE, mode != 2).apply();
        reloadOptions(ctx);
        invalidateKeyframe();
        if (running) pushStreamSurfaceConfig(ctx);
    }
    public static String pipStyleLabel(Context ctx) {
        int m = pipStyle(ctx);
        return m == 2 ? "全屏沉浸" : (m == 1 ? "自由画中画" : "自适应画中画");
    }
    public static int fps(Context ctx) { reloadOptions(ctx); return optFps; }
    public static boolean autoNavEnabled(Context ctx) { return sp(ctx).getBoolean(KEY_AUTO_NAV, false); }
    public static int[] pipRect(Context ctx) { reloadOptions(ctx); return new int[]{optPipX, optPipY, optPipW, optPipH}; }
    public static int pipOpacity(Context ctx) { reloadOptions(ctx); return optPipOpacity; }

    public static String targetAppPackage(Context ctx) {
        return ctx == null ? "" : sp(ctx).getString(KEY_TARGET_PKG, "");
    }

    public static String targetAppLabel(Context ctx) {
        if (ctx == null) return "当前车机屏幕";
        String lbl = sp(ctx).getString(KEY_TARGET_LABEL, "");
        return lbl == null || lbl.trim().isEmpty() ? "当前车机屏幕" : lbl.trim();
    }

    public static void setTargetApp(Context ctx, String pkg, String label) {
        if (ctx == null) return;
        sp(ctx).edit()
                .putString(KEY_TARGET_PKG, pkg == null ? "" : pkg.trim())
                .putString(KEY_TARGET_LABEL, label == null || label.trim().isEmpty() ? "当前车机屏幕" : label.trim())
                .apply();
    }

    public static void setAutoNav(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_AUTO_NAV, on).apply();
        if (!on) autoSuppressed = false;
    }

    public static void setFlatten(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_FLATTEN, on).apply();
        reloadOptions(ctx);
        invalidateKeyframe();
    }

    public static void setScaleMode(Context ctx, String mode) {
        String m = SCALE_CONTAIN.equals(mode) ? SCALE_CONTAIN : SCALE_COVER;
        sp(ctx).edit().putString(KEY_SCALE_MODE, m).putBoolean(KEY_FLATTEN, false).apply();
        reloadOptions(ctx);
        invalidateKeyframe();
    }

    public static void setSwapRb(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_SWAP_RB, on).apply();
        reloadOptions(ctx);
        invalidateKeyframe();
    }

    public static void setPipMode(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_PIP_MODE, on).apply();
        reloadOptions(ctx);
        invalidateKeyframe();
        if (running && ctx != null) {
            pushStreamSurfaceConfig(ctx);
        }
    }

    public static void setPipRect(Context ctx, int x, int y, int w, int h) {
        if (ctx == null) return;
        w = PixelOps.clamp(w, 220, 960);
        h = PixelOps.clamp(h, 140, 440);
        x = PixelOps.clamp(x, 0, Math.max(0, 1280 - w));
        y = PixelOps.clamp(y, 0, Math.max(0, 480 - h));
        sp(ctx).edit()
                .putInt(KEY_PIP_X, x).putInt(KEY_PIP_Y, y)
                .putInt(KEY_PIP_W, w).putInt(KEY_PIP_H, h)
                .apply();
        reloadOptions(ctx);
        invalidateKeyframe();
        if (running && optPip) pushStreamSurfaceConfig(ctx);
    }

    public static void setPipOpacity(Context ctx, int pct) {
        if (ctx == null) return;
        int v = PixelOps.clamp(pct, 30, 100);
        sp(ctx).edit().putInt(KEY_PIP_OPACITY, v).apply();
        reloadOptions(ctx);
        if (running) pushStreamOpacity(ctx);
    }

    /** One-tap Golden Best Layout: borderless 544x300 (1.813:1) centered in open sky @ 95% opacity. */
    public static void applyBestPipLayout(Context ctx) {
        if (ctx == null) return;
        sp(ctx).edit()
                .putBoolean(KEY_PIP_MODE, true)
                .putInt(KEY_PIP_X, BEST_PIP_X)
                .putInt(KEY_PIP_Y, BEST_PIP_Y)
                .putInt(KEY_PIP_W, BEST_PIP_W)
                .putInt(KEY_PIP_H, BEST_PIP_H)
                .putInt(KEY_PIP_OPACITY, BEST_PIP_OPACITY)
                .putString(KEY_SCALE_MODE, SCALE_COVER)
                .putBoolean(KEY_FLATTEN, false)
                .putString(KEY_REGION, "0,0,1,1")
                .apply();
        reloadOptions(ctx);
        invalidateKeyframe();
        if (running) pushStreamSurfaceConfig(ctx);
    }

    public static void setFps(Context ctx, int fps) {
        sp(ctx).edit().putInt(KEY_FPS, PixelOps.clamp(fps, 2, 30)).apply();
        reloadOptions(ctx);
    }

    public static float[] currentRegion(Context ctx) {
        reloadOptions(ctx);
        return new float[]{optRx, optRy, optRw, optRh};
    }

    public static boolean isFullRegion(float rx, float ry, float rw, float rh) {
        return rx <= 0.005f && ry <= 0.005f && rw >= 0.99f && rh >= 0.99f;
    }

    public static boolean hasCustomRegion(Context ctx) {
        reloadOptions(ctx);
        return !isFullRegion(optRx, optRy, optRw, optRh);
    }

    /** Preset normalized crop regions for head-unit split-screen layouts (pure-Java, host-testable). */
    public static float[] presetRegionForName(String name) {
        if ("split_map".equals(name)) return new float[]{0.00f, 0.09f, 0.68f, 0.72f};
        if ("left67".equals(name)) return new float[]{0f, 0f, 0.67f, 1f};
        if ("right33".equals(name)) return new float[]{0.67f, 0f, 0.33f, 1f};
        return new float[]{0f, 0f, 1f, 1f};
    }

    /**
     * Choose MediaProjection ImageReader size:
     * - Full screen: GPU-scaled directly to stream resolution (640x352 / 480x320) for max FPS.
     * - Partial crop (e.g. split-screen map): keep crisp native size (capped at 1280x720) so cropping
     *   a sub-region never upscales blurry pixels.
     */
    public static int[] computeProjectionSize(int realW, int realH, int outW, int outH, boolean hasCrop) {
        if (!hasCrop || realW <= 0 || realH <= 0) {
            return new int[]{Math.max(320, outW), Math.max(200, outH)};
        }
        int maxW = 1920, maxH = 1080;
        float scale = Math.min(1f, Math.min(maxW / (float) realW, maxH / (float) realH));
        int w = Math.max(outW, (Math.round(realW * scale) + 1) & ~1);
        int h = Math.max(outH, (Math.round(realH * scale) + 1) & ~1);
        return new int[]{w, h};
    }

    /** Resize PiP rectangle around its center to match the cropped region's aspect ratio within safe bounds. */
    public static int[] pipRectMatchingAspect(int curX, int curY, int curW, int curH, float srcAspect) {
        float asp = PixelOps.clampf(srcAspect, 0.6f, 3.0f);
        int cx = curX + curW / 2;
        int cy = curY + curH / 2;
        int w = PixelOps.clamp(curW, 220, 960);
        int h = Math.round(w / asp);
        if (h > 440) { h = 440; w = Math.round(h * asp); }
        if (h < 140) { h = 140; w = Math.round(h * asp); }
        w = PixelOps.clamp(w, 220, 960);
        h = PixelOps.clamp(h, 140, 440);
        int x = PixelOps.clamp(cx - w / 2, 0, Math.max(0, 1280 - w));
        int y = PixelOps.clamp(cy - h / 2, 0, Math.max(0, 480 - h));
        return new int[]{x, y, w, h};
    }

    public static String regionLabel(Context ctx) {
        reloadOptions(ctx);
        if (isFullRegion(optRx, optRy, optRw, optRh)) return "整屏";
        if (optRx <= 0.02f && Math.abs(optRy - 0.09f) <= 0.03f
                && Math.abs(optRw - 0.68f) <= 0.04f && Math.abs(optRh - 0.72f) <= 0.04f) {
            return "LingOS分屏地图";
        }
        if (optRx <= 0.005f && optRw >= 0.63f && optRw <= 0.70f && optRh >= 0.95f) return "左侧主窗(地图区)";
        if (optRx >= 0.64f && optRx <= 0.70f && optRw >= 0.30f && optRh >= 0.95f) return "右侧卡片区";
        return String.format(Locale.US, "%.0f%%,%.0f%% %.0f%%×%.0f%%",
                optRx * 100, optRy * 100, optRw * 100, optRh * 100);
    }

    public static void setRegion(Context ctx, float rx, float ry, float rw, float rh) {
        rx = PixelOps.clampf(rx, 0f, 1f);
        ry = PixelOps.clampf(ry, 0f, 1f);
        rw = PixelOps.clampf(rw, 0.05f, 1f - Math.min(0.95f, rx));
        rh = PixelOps.clampf(rh, 0.05f, 1f - Math.min(0.95f, ry));
        if (rx + rw > 1f) rw = 1f - rx;
        if (ry + rh > 1f) rh = 1f - ry;
        sp(ctx).edit().putString(KEY_REGION, String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f",
                rx, ry, rw, rh)).apply();
        reloadOptions(ctx);
        invalidateKeyframe();
    }

    public static void resetRegion(Context ctx) {
        sp(ctx).edit().putString(KEY_REGION, "0,0,1,1").apply();
        reloadOptions(ctx);
        invalidateKeyframe();
    }

    private static void invalidateKeyframe() {
        synchronized (ENCODE_LOCK) {
            hasPrevFrame = false;
            forceKeyframeNext = true;
            keyframeCounter = 0;
            lastKeyAt = 0;
            java.util.Arrays.fill(REF_FIDS, 0);
        }
    }

    private static void pushStreamSurfaceConfig(Context ctx) {
        try {
            Protocol.Sender s = Protocol.fromPrefs(ctx);
            List<byte[]> frames = new ArrayList<>(3);
            if (optPip) {
                frames.add(Protocol.streamControl(1, optPipX, optPipY, optPipW, optPipH));
                int alpha = Math.round(optPipOpacity * 255f / 100f);
                frames.add(Protocol.setOpacity(Protocol.ID_STREAM, alpha));
            } else {
                frames.add(Protocol.streamControl(2, 0, 0, 1280, 480));
                frames.add(Protocol.setOpacity(Protocol.ID_STREAM, 255));
            }
            // Hide legacy map mask frame in case cluster is still on v3.6 firmware!
            frames.add(Protocol.setVisible(Protocol.ID_MAP_MASK, false));
            s.sendAllForce(frames);
        } catch (Throwable ignored) {}
    }

    private static void pushStreamOpacity(Context ctx) {
        try {
            int alpha = optPip ? Math.round(optPipOpacity * 255f / 100f) : 255;
            Protocol.fromPrefs(ctx).sendForce(Protocol.setOpacity(Protocol.ID_STREAM, alpha));
        } catch (Throwable ignored) {}
    }

    private static float[] parseRegion(String raw) {
        float[] r = {0f, 0f, 1f, 1f};
        if (raw == null) return r;
        String[] p = raw.split(",");
        if (p.length != 4) return r;
        try {
            r[0] = PixelOps.clampf(Float.parseFloat(p[0].trim()), 0f, 1f);
            r[1] = PixelOps.clampf(Float.parseFloat(p[1].trim()), 0f, 1f);
            r[2] = PixelOps.clampf(Float.parseFloat(p[2].trim()), 0.05f, 1f);
            r[3] = PixelOps.clampf(Float.parseFloat(p[3].trim()), 0.05f, 1f);
            if (r[0] + r[2] > 1f) r[2] = 1f - r[0];
            if (r[1] + r[3] > 1f) r[3] = 1f - r[1];
        } catch (Exception ignored) {}
        return r;
    }

    // ------------------------------------------------------------ start / stop
    public static void startAutoMap(Context ctx, Stats cb) {
        startAdb(ctx, cb, false, true);
    }

    public static void startAdb(Context ctx, Stats cb) {
        startAdb(ctx, cb, false, true);
    }

    public static void startAdbNoLaunch(Context ctx, Stats cb) {
        startAdb(ctx, cb, false, false);
    }

    private static synchronized void startAdb(Context ctx, Stats cb, boolean auto, boolean launchTarget) {
        if (ctx == null) return;
        String fwErr = checkFirmwareSafety();
        if (fwErr != null) {
            stats = cb;
            AppLog.log(ctx, "MIRROR", fwErr);
            report(0, 0, 0, fwErr);
            return;
        }
        if (running) stopInternal(ctx, false);
        Context app = ctx.getApplicationContext();
        stats = cb;
        reloadOptions(app);
        resetCounters();
        autoStarted = auto;
        if (!auto) autoSuppressed = false;
        running = true;
        final int mySession = ++session;
        pushStreamSurfaceConfig(app);

        String targetPkg = targetAppPackage(app);
        String eng = optEngine == null ? ENGINE_AUTO : optEngine;
        AppLog.log(app, "MIRROR", "启动投屏 session=" + mySession + " enginePref=" + eng
                + " target=" + (targetPkg.isEmpty() ? "<当前屏幕>" : targetPkg)
                + " fps=" + optFps + " pip=" + optPip + " fw=" + ReverseChannel.get().firmwareVersionLabel());

        if (ENGINE_AMAP_SURFACE.equals(eng)) {
            startAmapSurfaceInternal(app, mySession, false, launchTarget);
        } else if (ENGINE_VDISP.equals(eng)) {
            startVirtualDisplayInternal(app, mySession, targetPkg, false, launchTarget);
        } else if (ENGINE_ADB.equals(eng) || ENGINE_MEDIAPROJ.equals(eng)) {
            startAdbFallbackInternal(app, mySession, launchTarget);
        } else {
            // ENGINE_AUTO: prefer zero-steal true background engines first!
            if (AmapMapSurfaceClient.PKG.equals(targetPkg)) {
                startAmapSurfaceInternal(app, mySession, true, launchTarget);
            } else if (!targetPkg.isEmpty() && !targetPkg.equals(app.getPackageName())) {
                startVirtualDisplayInternal(app, mySession, targetPkg, true, launchTarget);
            } else {
                startAdbFallbackInternal(app, mySession, launchTarget);
            }
        }
    }

    private static void startAmapSurfaceInternal(Context app, int mySession, boolean allowFallback, boolean launchTarget) {
        activeEngine = ENGINE_AMAP_SURFACE;
        ReverseChannel rev = ReverseChannel.get();
        int w = (v5LinkActive() || rev.supportsHdStream()) ? VideoEncoderV3.HD_W : VideoEncoderV3.PIP_W;
        int h = (v5LinkActive() || rev.supportsHdStream()) ? VideoEncoderV3.HD_H : VideoEncoderV3.PIP_H;
        report(0, 0, 0, "正在直连高德后台离屏地图…");
        AmapMapSurfaceClient c = new AmapMapSurfaceClient(app, new AmapMapSurfaceClient.FrameCallback() {
            @Override public void onFrame(Image img) {
                encodeImageFrame(app, mySession, img, true);
            }
            @Override public void onStatus(String msg) {
                if (running && mySession == session) report(0, sent, dropped, msg);
            }
            @Override public void onUnavailable(String reason) {
                if (!running || mySession != session) return;
                AppLog.log(app, "MIRROR", "高德离屏不可用: " + reason + " allowFallback=" + allowFallback);
                if (allowFallback) {
                    startVirtualDisplayInternal(app, mySession, AmapMapSurfaceClient.PKG, true, launchTarget);
                } else {
                    report(0, sent, dropped, "高德离屏不可用: " + reason);
                    stopInternal(app, false);
                }
            }
        });
        amapClient = c;
        c.start(w, h, optFps);
    }

    private static void startVirtualDisplayInternal(Context app, int mySession, String targetPkg,
                                                    boolean allowFallback, boolean launchTarget) {
        if (targetPkg == null || targetPkg.isEmpty() || targetPkg.equals(app.getPackageName())) {
            if (allowFallback) {
                startAdbFallbackInternal(app, mySession, launchTarget);
            } else {
                report(0, 0, 0, "请先选择要后台投屏的第三方 App");
                stopInternal(app, false);
            }
            return;
        }
        activeEngine = ENGINE_VDISP;
        ReverseChannel rev = ReverseChannel.get();
        int w = (v5LinkActive() || rev.supportsHdStream()) ? VideoEncoderV3.HD_W : VideoEncoderV3.PIP_W;
        int h = (v5LinkActive() || rev.supportsHdStream()) ? VideoEncoderV3.HD_H : VideoEncoderV3.PIP_H;
        report(0, 0, 0, "正在创建虚拟副屏后台启动 " + targetAppLabel(app) + "…");
        VirtualDisplayCast vc = new VirtualDisplayCast(app, new VirtualDisplayCast.FrameCallback() {
            @Override public void onFrame(Image img) {
                encodeImageFrame(app, mySession, img, true);
            }
            @Override public void onStatus(String msg) {
                if (running && mySession == session) report(0, sent, dropped, msg);
            }
            @Override public void onUnavailable(String reason) {
                if (!running || mySession != session) return;
                AppLog.log(app, "MIRROR", "虚拟副屏不可用: " + reason + " allowFallback=" + allowFallback);
                if (allowFallback) {
                    startAdbFallbackInternal(app, mySession, launchTarget);
                } else {
                    report(0, sent, dropped, "虚拟副屏不可用: " + reason);
                    stopInternal(app, false);
                }
            }
        });
        vdispClient = vc;
        vc.start(targetPkg, w, h, 160, optFps);
    }

    /** Fast foreground GPU-scaled MediaProjection capture (zero adbd screencap IPC!). */
    public static synchronized void startMediaProjection(Context ctx, int resultCode, Intent data, Stats cb) {
        boolean shouldLaunch = ctx != null && !hasCustomRegion(ctx) && !targetAppPackage(ctx).isEmpty();
        startMediaProjection(ctx, resultCode, data, shouldLaunch, cb);
    }

    public static synchronized void startMediaProjection(Context ctx, int resultCode, Intent data,
                                                         boolean launchTarget, Stats cb) {
        if (ctx == null || data == null) return;
        String fwErr = checkFirmwareSafety();
        if (fwErr != null) {
            stats = cb;
            report(0, 0, 0, fwErr);
            return;
        }
        if (running) stopInternal(ctx, false);
        Context app = ctx.getApplicationContext();
        stats = cb;
        reloadOptions(app);
        resetCounters();
        autoStarted = false;
        autoSuppressed = false;
        running = true;
        activeEngine = ENGINE_MEDIAPROJ;
        final int mySession = ++session;
        pushStreamSurfaceConfig(app);
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) app.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            MediaProjection proj = mpm.getMediaProjection(resultCode, data);
            if (proj == null) {
                report(0, 0, 0, "MediaProjection 授权失败");
                stopInternal(app, false);
                return;
            }
            mediaProjection = proj;
            boolean v5Active = Cpv5Transport.get().isVidConnected() || Cpv5Transport.get().isCtrlConnected();
            ReverseChannel rev = ReverseChannel.get();
            int outW = v5Active ? 1280 : (rev.supportsHdStream() ? VideoEncoderV3.HD_W : VideoEncoderV3.PIP_W);
            int outH = v5Active ? 720 : (rev.supportsHdStream() ? VideoEncoderV3.HD_H : VideoEncoderV3.PIP_H);
            boolean hasCrop = !isFullRegion(optRx, optRy, optRw, optRh);
            int[] real = realSize(app);
            int[] capSize = computeProjectionSize(real[0], real[1], outW, outH, v5Active || hasCrop);
            int w = capSize[0];
            int h = capSize[1];
            HandlerThread ht = new HandlerThread("mp-cast-reader");
            ht.start();
            mpThread = ht;
            Handler hd = new Handler(ht.getLooper());
            ImageReader ir = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
            mpReader = ir;
            final long[] nextAt = {0};
            final int targetFps = v5Active ? Math.max(20, optFps) : optFps;
            final long minGapMs = Math.max(25L, 1000L / Math.max(2, targetFps));
            ir.setOnImageAvailableListener(r -> {
                if (!running || mySession != session) return;
                long now = SystemClock.elapsedRealtime();
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null) return;
                    if (now >= nextAt[0]) {
                        nextAt[0] = now + minGapMs;
                        encodeImageFrame(app, mySession, img, false);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (img != null) try { img.close(); } catch (Throwable ignored) {}
                }
            }, hd);
            mpDisplay = proj.createVirtualDisplay("ClusterPadMP", w, h, 160,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.getSurface(), null, hd);
            AppLog.log(app, "MIRROR", "MediaProjection 高清录屏已启动 capture=" + w + "x" + h
                    + " v5=" + v5Active + " crop=" + (hasCrop ? regionLabel(app) : "full")
                    + " launchTarget=" + launchTarget + " targetFps=" + targetFps);
            report(0, 0, 0, "高清录屏 " + w + "×" + h + (hasCrop ? " · 局部裁剪" : ""));
            if (launchTarget && !hasCrop) {
                new Thread(() -> launchTargetAppIfSelected(app), "clusterpad-launch-mp").start();
            }
        } catch (Throwable t) {
            AppLog.log(app, "MIRROR", "MediaProjection 启动失败: " + t.getMessage());
            report(0, 0, 0, "录屏启动失败，回退 ADB 截图");
            startAdbFallbackInternal(app, mySession, false);
        }
    }

    private static void startAdbFallbackInternal(Context app, int mySession, boolean launchTarget) {
        activeEngine = ENGINE_ADB;
        report(0, 0, 0, "正在启动 ADB 截图投屏" + (optPip ? "(画中画)" : "(全屏)") + "…");
        launchAdbThread(app, mySession);
        if (launchTarget) {
            new Thread(() -> launchTargetAppIfSelected(app), "clusterpad-launch-target").start();
        }
    }

    private static void encodeImageFrame(Context app, int mySession, Image img, boolean fullFrame) {
        if (!running || mySession != session || img == null) return;
        try {
            long t0 = SystemClock.elapsedRealtime();
            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return;
            Image.Plane p = planes[0];
            ByteBuffer buf = p.getBuffer();
            if (buf == null) return;
            lastCapMs = 0;
            buf.position(0);
            float rx = fullFrame ? 0f : optRx;
            float ry = fullFrame ? 0f : optRy;
            float rw = fullFrame ? 1f : optRw;
            float rh = fullFrame ? 1f : optRh;
            encodeAndTransmit(app, buf, 0, img.getWidth(), img.getHeight(),
                    p.getRowStride(), p.getPixelStride(), rx, ry, rw, rh, optFlatten, optSwapRb);
            long used = SystemClock.elapsedRealtime() - t0;
            if ((++perfLogCount) % 45 == 1) {
                AppLog.log(app, "MIRROR", "perf[" + activeEngine + "] " + img.getWidth() + "x" + img.getHeight()
                        + " enc+tx=" + used + "ms (enc=" + lastEncMs + "ms send=" + lastSendMs
                        + "ms) sent=" + sent + " drop=" + dropped);
            }
        } catch (Throwable t) {
            dropped++;
            AppLog.log(app, "MIRROR", "encodeImageFrame 异常: " + t.getMessage());
        }
    }

    /**
     * Launch the user-selected head-unit App ONLY when the user explicitly starts casting
     * (or switches target while casting). Uses caller context first, then verifies/falls back
     * via LocalAdb `am start` so Android 9 OEM background restrictions cannot silently block it.
     */
    public static boolean launchTargetAppIfSelected(Context ctx) {
        if (ctx == null) return false;
        String pkg = targetAppPackage(ctx);
        if (pkg == null || pkg.isEmpty() || pkg.equals(ctx.getPackageName())) return false;
        String label = targetAppLabel(ctx);
        String component = "";
        boolean startedByIntent = false;
        try {
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                if (launch.getComponent() != null) {
                    component = launch.getComponent().flattenToShortString();
                }
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                ctx.startActivity(launch);
                startedByIntent = true;
                AppLog.log(ctx, "MIRROR", "已通过 Intent 启动目标投屏 App: " + label + " (" + pkg + ")");
            }
        } catch (Throwable t) {
            AppLog.log(ctx, "MIRROR", "Intent 启动目标 App 失败(" + pkg + "): " + t.getMessage());
        }

        // Wait briefly and verify foreground via LocalAdb; if OEM blocked Intent (or Phone Web triggered it),
        // launch explicitly via `am start` (with safe component name sanitization).
        try { Thread.sleep(350); } catch (InterruptedException ignored) {}
        try {
            String top = LocalAdb.shell(ctx, "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity' | head -n 2");
            boolean onTop = top != null && top.contains(pkg);
            if (!onTop) {
                String safePkg = pkg.replaceAll("[^a-zA-Z0-9._]", "");
                String cmd;
                if (!component.isEmpty()) {
                    String safeComp = component.replaceAll("[^a-zA-Z0-9._/$]", "");
                    cmd = "am start -W --activity-reorder-to-front -n " + safeComp;
                } else {
                    cmd = "monkey -p " + safePkg + " -c android.intent.category.LAUNCHER 1";
                }
                String res = LocalAdb.shell(ctx, cmd);
                AppLog.log(ctx, "MIRROR", "LocalAdb 兜底拉起目标 App(" + safePkg + "): "
                        + (res == null ? LocalAdb.getLastDetail() : res.trim().replace('\n', ' ')));
                if (res != null && !res.contains("Error")) return true;
            } else {
                AppLog.log(ctx, "MIRROR", "确认目标 App 已在前台: " + label + " (" + pkg + ")");
                return true;
            }
        } catch (Throwable ignored) {}
        return startedByIntent;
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
        invalidateKeyframe();
    }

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
            report(0, sent, dropped, "内存不足，请稍后再试");
            return;
        }
        LocalAdb.Session sess = new LocalAdb.Session();
        adbSession = sess;
        try {
            while (running && mySession == session) {
                long t0 = SystemClock.elapsedRealtime();
                long tCap0 = SystemClock.elapsedRealtime();
                int len = captureViaSu(rawBuf);
                boolean viaSu = len > 0;
                if (len <= 0) len = sess.shellBinaryInto(app, "screencap", rawBuf);
                long capMs = SystemClock.elapsedRealtime() - tCap0;
                lastCapMs = capMs;
                if (mySession != session || !running) break;
                if (len <= 0) {
                    fail++;
                    dropped++;
                    report(0, sent, dropped, "截图重试中(" + LocalAdb.getLastDetail() + ")");
                    sleepQuiet(PixelOps.clamp(500 * fail, 500, 3500));
                    continue;
                }
                ScreencapRaw.Info info = ScreencapRaw.parse(rawBuf, len);
                if (!info.ok()) {
                    fail++;
                    dropped++;
                    report(0, sent, dropped, "帧解析跳过: " + info.error);
                    sleepQuiet(400);
                    continue;
                }
                try {
                    boolean swap = optSwapRb || info.bgra;
                    encodeAndTransmit(app, ByteBuffer.wrap(rawBuf, 0, len), info.headerBytes,
                            info.width, info.height, info.rowStride, 4,
                            optRx, optRy, optRw, optRh, optFlatten, swap);
                    fail = 0;
                    if ((++perfLogCount) % 25 == 1) {
                        AppLog.log(app, "MIRROR", "perf[adb:" + (viaSu ? "su" : "adbd") + "] "
                                + info.width + "x" + info.height + " (" + (len / 1024) + "KB) cap="
                                + capMs + "ms enc=" + lastEncMs + "ms send=" + lastSendMs
                                + "ms sent=" + sent + " drop=" + dropped);
                    }
                } catch (Throwable t) {
                    fail++;
                    dropped++;
                    report(0, sent, dropped, "编码跳过: " + t.getClass().getSimpleName());
                    sleepQuiet(350);
                    continue;
                }
                long frameMs = Math.max(40L, 1000L / Math.max(2, optFps));
                long used = SystemClock.elapsedRealtime() - t0;
                long sleepMs = Math.max(MIN_COOLDOWN_MS, frameMs - used);
                sleepQuiet(sleepMs);
            }
        } finally {
            sess.close();
            if (adbSession == sess) adbSession = null;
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
        activeEngine = "";
        session++;
        invalidateKeyframe();
        Cpv5Transport.get().setPipMapBitmap(null);
        if (wasRunning) {
            try {
                if (ctx != null) {
                    Protocol.Sender s = Protocol.fromPrefs(ctx);
                    s.send(Protocol.streamControl(0));
                    s.send(Protocol.setVisible(Protocol.ID_MAP_MASK, false));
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

        VirtualDisplayCast vc = vdispClient;
        vdispClient = null;
        if (vc != null) try { vc.stop(); } catch (Throwable ignored) {}

        VirtualDisplay md = mpDisplay;
        mpDisplay = null;
        if (md != null) try { md.release(); } catch (Throwable ignored) {}

        ImageReader ir = mpReader;
        mpReader = null;
        if (ir != null) try { ir.setOnImageAvailableListener(null, null); ir.close(); } catch (Throwable ignored) {}

        MediaProjection mp = mediaProjection;
        mediaProjection = null;
        if (mp != null) try { mp.stop(); } catch (Throwable ignored) {}

        HandlerThread ht = mpThread;
        mpThread = null;
        if (ht != null) try { ht.quitSafely(); } catch (Throwable ignored) {}

        LocalAdb.Session s = adbSession;
        adbSession = null;
        if (s != null) try { s.close(); } catch (Throwable ignored) {}
        Thread t = adbThread;
        adbThread = null;
        if (t != null) try { t.interrupt(); } catch (Throwable ignored) {}

        // Release large capture/encode bitmaps immediately (15-30MB)
        synchronized (ENCODE_LOCK) {
            if (v5CropBmp != null && !v5CropBmp.isRecycled()) v5CropBmp.recycle();
            v5CropBmp = null; v5CropW = 0; v5CropH = 0;
            if (v5FullBmp != null && !v5FullBmp.isRecycled()) v5FullBmp.recycle();
            v5FullBmp = null; v5FullW = 0; v5FullH = 0;
            v5FullBuf = null;
            v5ArgbPixels = null;
            if (workBmp != null && !workBmp.isRecycled()) workBmp.recycle();
            workBmp = null;
            workBuf = null; workShortBuf = null;
            bufW = 0; bufH = 0;
            currRgb565 = null; prevRgb565 = null; refRingBufs = null;
            legacyFrame = null;
        }
        Cpv5Transport.get().clearPip();
    }

    /**
     * One-tap comprehensive field-test probe logged under [CAST_PROBE] so tomorrow's car test
     * diagnostic export immediately reveals background/high-fps capabilities and bottlenecks.
     */
    public static String runCastDiagnosticProbe(Context ctx) {
        StringBuilder sb = new StringBuilder();
        ReverseChannel rev = ReverseChannel.get();
        sb.append("=== ClusterPad v").append(AppConfig.APP_VERSION).append(" 投屏与壁纸热推探测 ===\n");
        sb.append("仪表固件: ").append(rev.firmwareVersionLabel())
                .append(" | hd=").append(rev.supportsHdStream())
                .append(" | liveWp(sub26)=").append(rev.supportsLiveWallpaper())
                .append(" | nativeSubpage(sub27/28)=").append(rev.supportsNativeSubpages()).append("\n");
        sb.append("原生功能块: 第").append(TripHistoryStore.getSubpagePos() + 1)
                .append("/").append(TripHistoryStore.getSubpageTotal())
                .append("块 (").append(TripHistoryStore.subpageKindLabel(TripHistoryStore.getSubpageKind(), TripHistoryStore.getSubpageChrg())).append(")\n");
        sb.append("壁纸热推状态: ").append(LiveWallpaperPusher.statusSummary()).append("\n");
        sb.append("当前投屏选项: engine=").append(castEngine(ctx))
                .append(" target=").append(targetAppPackage(ctx))
                .append(" region=").append(regionLabel(ctx))
                .append(" fps=").append(fps(ctx)).append(" pip=").append(pipModeEnabled(ctx)).append("\n");
        sb.append("悬浮框选权限: ").append(RegionOverlayService.canDraw(ctx) ? "已授权" : "未授权").append("\n");
        sb.append("高德离屏服务: ").append(AmapMapSurfaceClient.probeAvailability(ctx)).append("\n");
        try {
            String psSvcs = LocalAdb.shell(ctx, "dumpsys package com.sgmw.psmap 2>/dev/null | grep -iE 'widget|surface|mirror|similar|cast|aidl' | head -n 12");
            sb.append("SGMW导航(psmap)服务探测: ")
                    .append(psSvcs == null || psSvcs.trim().isEmpty() ? "(无匹配/不可读)" : psSvcs.trim().replace('\n', ' '))
                    .append("\n");
        } catch (Throwable t) {
            sb.append("SGMW导航(psmap)服务探测 err=").append(t.getMessage()).append("\n");
        }
        sb.append("多屏/虚拟副屏: ").append(VirtualDisplayCast.probeCapabilities(ctx)).append("\n");
        try {
            String wm = LocalAdb.shell(ctx, "wm size; wm density");
            sb.append("屏幕参数: ").append(wm == null ? "ADB不可用" : wm.trim().replace('\n', ' ')).append("\n");
        } catch (Throwable t) {
            sb.append("屏幕参数 err=").append(t.getMessage()).append("\n");
        }
        try {
            int[] rs = realSize(ctx);
            long t0 = SystemClock.elapsedRealtime();
            byte[] raw = LocalAdb.shellBinary(ctx, "screencap", 16 * 1024 * 1024);
            long ms = SystemClock.elapsedRealtime() - t0;
            sb.append("ADB screencap 测速: ").append(ms).append("ms size=")
                    .append(raw == null ? -1 : (raw.length / 1024)).append("KB (screen=")
                    .append(rs[0]).append("x").append(rs[1]).append(")\n");
        } catch (Throwable t) {
            sb.append("ADB screencap 测速 err=").append(t.getMessage()).append("\n");
        }
        sb.append("VHAL 只读探测: ").append(VhalProbe.runReadOnlyProbe(ctx)).append("\n");
        String out = sb.toString();
        AppLog.log(ctx, "CAST_PROBE", "\n" + out);
        return out;
    }

    // ------------------------------------------------------------ v3.7 HD encode & UDP transmit
    private static void ensureEncodeBuffersLocked(int outW, int outH) {
        int px = outW * outH;
        if (bufW == outW && bufH == outH && currRgb565 != null && workBmp != null && !workBmp.isRecycled()) {
            return;
        }
        bufW = outW;
        bufH = outH;
        currRgb565 = new short[px];
        prevRgb565 = new short[px];
        refRingBufs = new short[REF_RING_SIZE][];
        for (int i = 0; i < REF_RING_SIZE; i++) refRingBufs[i] = new short[px];
        java.util.Arrays.fill(REF_FIDS, 0);
        hasPrevFrame = false;
        forceKeyframeNext = true;
        workBuf = ByteBuffer.allocate(px * 2);
        workBuf.order(ByteOrder.LITTLE_ENDIAN);
        workShortBuf = workBuf.asShortBuffer();
        if (workBmp != null && !workBmp.isRecycled()) workBmp.recycle();
        workBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565);
    }

    private static void encodeAndTransmit(Context app, ByteBuffer src, int base,
                                          int srcW, int srcH, int rowStride, int pixelStride,
                                          float rx, float ry, float rw, float rh,
                                          boolean flatten, boolean swapRB) {
        if (src == null || srcW <= 0 || srcH <= 0 || pixelStride < 3 || rowStride < srcW * pixelStride) {
            dropped++;
            return;
        }
        boolean v5Active = Cpv5Transport.get().isVidConnected() || Cpv5Transport.get().isCtrlConnected();
        if (v5Active) {
            boolean cover = !flatten && !SCALE_CONTAIN.equals(optScaleMode);
            int outCropW = 0, outCropH = 0;
            synchronized (ENCODE_LOCK) {
                Bitmap bmp = extractV5BitmapFast(src, base, srcW, srcH, rowStride, pixelStride,
                        rx, ry, rw, rh, swapRB);
                if (bmp == null) {
                    bmp = extractV5ArgbCropLocked(src, base, srcW, srcH, rowStride, pixelStride,
                            rx, ry, rw, rh, swapRB);
                }
                if (bmp != null) {
                    outCropW = bmp.getWidth();
                    outCropH = bmp.getHeight();
                    Cpv5Transport.get().setPipMapBitmap(bmp, !optPip, cover);
                    sent++;
                    windowFrames++;
                } else {
                    dropped++;
                }
            }
            long now = SystemClock.elapsedRealtime();
            if (now - windowStart >= 1000) {
                double fps = windowFrames * 1000.0 / Math.max(1, now - windowStart);
                windowStart = now;
                windowFrames = 0;
                String tag = "v5高清 " + outCropW + "×" + outCropH + (optPip ? " (画中画)" : " (全屏)");
                report(fps, sent, dropped, tag);
            }
            return;
        }

        ReverseChannel rev = ReverseChannel.get();
        if (!rev.supportsV3()) {
            sendLegacyRawFrame(src, base, srcW, srcH, rowStride, pixelStride, swapRB);
            return;
        }

        final int outW = (v5LinkActive() || rev.supportsHdStream()) ? VideoEncoderV3.HD_W : VideoEncoderV3.PIP_W;
        final int outH = (v5LinkActive() || rev.supportsHdStream()) ? VideoEncoderV3.HD_H : VideoEncoderV3.PIP_H;
        final int outPx = outW * outH;
        final int dispW = optPip ? optPipW : 1280;
        final int dispH = optPip ? optPipH : 480;
        final boolean cover = !flatten && !SCALE_CONTAIN.equals(optScaleMode);
        final boolean ackEnabled = rev.supportsVideoAck();

        int payloadLen = -1;
        int fmt = VideoEncoderV3.FMT_TILE;
        int flags = ackEnabled ? VideoEncoderV3.FLAG_CRC32 : 0;
        long nowMs = SystemClock.elapsedRealtime();

        synchronized (ENCODE_LOCK) {
            ensureEncodeBuffersLocked(outW, outH);
            resampleBoxRgb565(src, base, srcW, srcH, rowStride, pixelStride,
                    rx, ry, rw, rh, dispW, dispH, cover, flatten, swapRB,
                    currRgb565, outW, outH);

            boolean timeKeyDue = (lastKeyAt == 0) || (nowMs - lastKeyAt >= 3000L);
            boolean ackStale = ackEnabled && lastKeyAt > 0 && lastAckAt < lastKeyAt && (nowMs - lastKeyAt >= 1200L);
            boolean forceKey = forceKeyframeNext || !hasPrevFrame || (++keyframeCounter >= 40) || timeKeyDue || ackStale;

            if (!forceKey) {
                int tileLen = VideoEncoderV3.encodeTileDeltaInto(
                        currRgb565, prevRgb565, outW, outH, false, ENC_SCRATCH, 38000);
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
                int[] qualities = {76, 62, 48};
                for (int q : qualities) {
                    JPEG_BOS.reset();
                    workBmp.compress(Bitmap.CompressFormat.JPEG, q, JPEG_BOS);
                    if (JPEG_BOS.size() + 8 <= VideoEncoderV3.MAX_SLOT_BYTES) break;
                }
                int jlen = JPEG_BOS.size();
                if (jlen > 0 && jlen + 8 <= VideoEncoderV3.MAX_SLOT_BYTES) {
                    byte[] out = ENC_SCRATCH.outBuf;
                    out[0] = (byte) (outW & 0xFF);
                    out[1] = (byte) ((outW >> 8) & 0xFF);
                    out[2] = (byte) (outH & 0xFF);
                    out[3] = (byte) ((outH >> 8) & 0xFF);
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

            long tSend0 = SystemClock.elapsedRealtime();
            lastEncMs = tSend0 - nowMs;
            int fid = UdpVideoSender.sendFrameWithFlags(app, fmt, flags, ENC_SCRATCH.outBuf, payloadLen);
            lastSendMs = SystemClock.elapsedRealtime() - tSend0;
            if (fid > 0) {
                if (ackEnabled) {
                    int slot = refRingNext;
                    refRingNext = (refRingNext + 1) % REF_RING_SIZE;
                    System.arraycopy(currRgb565, 0, refRingBufs[slot], 0, outPx);
                    REF_FIDS[slot] = fid;
                } else {
                    System.arraycopy(currRgb565, 0, prevRgb565, 0, outPx);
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
                    + " " + outW + "×" + outH + " ~" + avgKb + "KB";
            report(fps, sent, dropped, tag);
        }
    }

    /**
     * Pure host-testable native-resolution ARGB_8888 crop extractor for v5.0 HD screen-casting.
     * Strictly bounds-checked against ByteBuffer limit; preserves every native pixel without
     * 16-bit RGB_565 color loss or forced downscaling.
     */
    public static boolean extractArgbCrop(ByteBuffer src, int base, int srcW, int srcH,
                                          int rowStride, int pixelStride,
                                          int x0, int y0, int cropW, int cropH,
                                          boolean swapRB, int[] dst) {
        if (src == null || dst == null || srcW <= 0 || srcH <= 0 || cropW <= 0 || cropH <= 0) return false;
        if (pixelStride < 3 || rowStride < srcW * pixelStride || dst.length < cropW * cropH) return false;
        int limit = src.limit();
        if (base < 0 || base >= limit) return false;
        int xStart = PixelOps.clamp(x0, 0, srcW - 1);
        int yStart = PixelOps.clamp(y0, 0, srcH - 1);
        int cw = Math.min(cropW, srcW - xStart);
        int ch = Math.min(cropH, srcH - yStart);
        if (cw <= 0 || ch <= 0) return false;

        int dstRow = 0;
        for (int y = 0; y < ch; y++) {
            int rowOff = base + (yStart + y) * rowStride + xStart * pixelStride;
            int lastByte = rowOff + (cw - 1) * pixelStride + 2;
            if (rowOff < 0 || lastByte >= limit) {
                java.util.Arrays.fill(dst, dstRow, dstRow + cw, 0xFF000000);
                dstRow += cw;
                continue;
            }
            int p = rowOff;
            if (swapRB) {
                for (int x = 0; x < cw; x++, p += pixelStride) {
                    int b = src.get(p) & 0xFF;
                    int g = src.get(p + 1) & 0xFF;
                    int r = src.get(p + 2) & 0xFF;
                    dst[dstRow + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            } else {
                for (int x = 0; x < cw; x++, p += pixelStride) {
                    int r = src.get(p) & 0xFF;
                    int g = src.get(p + 1) & 0xFF;
                    int b = src.get(p + 2) & 0xFF;
                    dst[dstRow + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
            dstRow += cw;
        }
        return true;
    }

    /**
     * Zero-per-pixel-loop v5 HD capture: copies the source plane rows into a reusable direct
     * ByteBuffer (native memcpy), uploads once via Bitmap.copyPixelsFromBuffer, then lets Skia
     * crop + bilinear-scale the selected region in a single pass (Canvas.drawBitmap).
     */
    private static Bitmap extractV5BitmapFast(ByteBuffer src, int base, int srcW, int srcH,
                                              int rowStride, int pixelStride,
                                              float rx, float ry, float rw, float rh, boolean swapRB) {
        if (src == null || swapRB || pixelStride != 4 || srcW <= 0 || srcH <= 0) return null;
        if (rowStride < srcW * 4) return null;
        int limit = src.limit();
        if (base < 0 || base + (long) (srcH - 1) * rowStride + (long) srcW * 4 > limit) return null;
        int x0 = PixelOps.clamp(Math.round(PixelOps.clampf(rx, 0f, 1f) * srcW), 0, srcW - 1);
        int y0 = PixelOps.clamp(Math.round(PixelOps.clampf(ry, 0f, 1f) * srcH), 0, srcH - 1);
        int cropW = PixelOps.clamp(Math.round(PixelOps.clampf(rw, 0.0001f, 1f) * srcW), 1, srcW - x0);
        int cropH = PixelOps.clamp(Math.round(PixelOps.clampf(rh, 0.0001f, 1f) * srcH), 1, srcH - y0);
        try {
            if (v5FullBmp == null || v5FullBmp.isRecycled() || v5FullW != srcW || v5FullH != srcH) {
                if (v5FullBmp != null && !v5FullBmp.isRecycled()) v5FullBmp.recycle();
                v5FullBmp = Bitmap.createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888);
                v5FullW = srcW;
                v5FullH = srcH;
            }
            int need = srcW * srcH * 4;
            if (v5FullBuf == null || v5FullBuf.capacity() < need) v5FullBuf = ByteBuffer.allocateDirect(need);
            v5FullBuf.clear();
            int oldPos = src.position(), oldLim = src.limit();
            if (rowStride == srcW * 4) {
                src.position(base);
                src.limit(base + need);
                v5FullBuf.put(src);
            } else {
                for (int y = 0; y < srcH; y++) {
                    int off = base + y * rowStride;
                    src.position(off);
                    src.limit(off + srcW * 4);
                    v5FullBuf.put(src);
                }
            }
            src.limit(oldLim);
            src.position(oldPos);
            v5FullBuf.flip();
            v5FullBmp.copyPixelsFromBuffer(v5FullBuf);

            int maxW = 1280, maxH = 800;
            float scale = Math.min(1f, Math.min(maxW / (float) cropW, maxH / (float) cropH));
            int outW = Math.max(1, Math.round(cropW * scale));
            int outH = Math.max(1, Math.round(cropH * scale));
            if (v5CropBmp == null || v5CropBmp.isRecycled() || v5CropW != outW || v5CropH != outH) {
                if (v5CropBmp != null && !v5CropBmp.isRecycled()) v5CropBmp.recycle();
                v5CropBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
                v5CropW = outW;
                v5CropH = outH;
            }
            if (v5Canvas == null) v5Canvas = new Canvas();
            if (v5Paint == null) v5Paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            if (v5SrcRect == null) v5SrcRect = new Rect();
            if (v5DstRect == null) v5DstRect = new Rect();
            v5SrcRect.set(x0, y0, x0 + cropW, y0 + cropH);
            v5DstRect.set(0, 0, outW, outH);
            v5Canvas.setBitmap(v5CropBmp);
            v5Canvas.drawBitmap(v5FullBmp, v5SrcRect, v5DstRect, v5Paint);
            v5Canvas.setBitmap(null);
            return v5CropBmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap extractV5ArgbCropLocked(ByteBuffer src, int base, int srcW, int srcH,
                                                  int rowStride, int pixelStride,
                                                  float rx, float ry, float rw, float rh,
                                                  boolean swapRB) {
        int x0 = PixelOps.clamp(Math.round(PixelOps.clampf(rx, 0f, 1f) * srcW), 0, srcW - 1);
        int y0 = PixelOps.clamp(Math.round(PixelOps.clampf(ry, 0f, 1f) * srcH), 0, srcH - 1);
        int cropW = PixelOps.clamp(Math.round(PixelOps.clampf(rw, 0.0001f, 1f) * srcW), 1, srcW - x0);
        int cropH = PixelOps.clamp(Math.round(PixelOps.clampf(rh, 0.0001f, 1f) * srcH), 1, srcH - y0);
        int px = cropW * cropH;
        if (v5ArgbPixels == null || v5ArgbPixels.length < px) {
            v5ArgbPixels = new int[px];
        }
        if (v5CropBmp == null || v5CropBmp.isRecycled() || v5CropW != cropW || v5CropH != cropH) {
            if (v5CropBmp != null && !v5CropBmp.isRecycled()) v5CropBmp.recycle();
            v5CropBmp = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888);
            v5CropW = cropW;
            v5CropH = cropH;
        }
        if (!extractArgbCrop(src, base, srcW, srcH, rowStride, pixelStride,
                x0, y0, cropW, cropH, swapRB, v5ArgbPixels)) {
            return null;
        }
        v5CropBmp.setPixels(v5ArgbPixels, 0, cropW, 0, 0, cropW, cropH);
        return v5CropBmp;
    }

    /**
     * Pure host-testable 2x2 box-filtered resampler with true display aspect-ratio preservation!
     * Accounts for the actual cluster display widget dimensions (dispW x dispH) so when the GPU
     * scales the (outW x outH) texture to (dispW x dispH), pixels stay 1:1 square with zero squashing!
     */
    public static void resampleBoxRgb565(ByteBuffer src, int base, int srcW, int srcH, int rowStride,
                                         int pixelStride, float rx, float ry, float rw, float rh,
                                         int dispW, int dispH, boolean cover, boolean flatten,
                                         boolean swapRB, short[] dst, int outW, int outH) {
        int limit = src.limit();
        if (base < 0 || base >= limit || outW <= 0 || outH <= 0) return;

        int x0 = PixelOps.clamp(Math.round(PixelOps.clampf(rx, 0f, 1f) * srcW), 0, srcW - 1);
        int y0 = PixelOps.clamp(Math.round(PixelOps.clampf(ry, 0f, 1f) * srcH), 0, srcH - 1);
        int rwPx = PixelOps.clamp(Math.round(PixelOps.clampf(rw, 0.0001f, 1f) * srcW), 1, srcW - x0);
        int rhPx = PixelOps.clamp(Math.round(PixelOps.clampf(rh, 0.0001f, 1f) * srcH), 1, srcH - y0);

        float dispAspect = Math.max(0.1f, dispW / (float) Math.max(1, dispH));
        float srcAspect = rwPx / (float) Math.max(1, rhPx);

        int dstLeft = 0, dstTop = 0, dstW = outW, dstH = outH;
        if (!flatten) {
            if (cover) {
                // Center-crop the source region to match dispAspect -> 1:1 square pixels & zero black bars!
                if (srcAspect > dispAspect * 1.005f) {
                    int newW = Math.max(1, Math.min(rwPx, Math.round(rhPx * dispAspect)));
                    x0 += (rwPx - newW) / 2;
                    rwPx = newW;
                } else if (srcAspect < dispAspect * 0.995f) {
                    int newH = Math.max(1, Math.min(rhPx, Math.round(rwPx / dispAspect)));
                    y0 += (rhPx - newH) / 2;
                    rhPx = newH;
                }
            } else {
                // Contain: fit full source region inside (dispW x dispH), mapped back to texture coords (outW x outH)
                if (srcAspect > dispAspect * 1.005f) {
                    float fracH = dispAspect / srcAspect;
                    dstH = Math.max(1, Math.min(outH, Math.round(outH * fracH)));
                    dstTop = (outH - dstH) / 2;
                } else if (srcAspect < dispAspect * 0.995f) {
                    float fracW = srcAspect / dispAspect;
                    dstW = Math.max(1, Math.min(outW, Math.round(outW * fracW)));
                    dstLeft = (outW - dstW) / 2;
                }
            }
        }
        int dstRight = dstLeft + dstW, dstBottom = dstTop + dstH;

        int[] sxA = new int[dstW];
        int[] sxB = new int[dstW];
        int maxX = srcW - 1;
        for (int x = 0; x < dstW; x++) {
            int cx0 = x0 + (int) ((long) x * rwPx / dstW);
            int cx1 = x0 + (int) (((long) x * 2L + 1L) * rwPx / (dstW * 2L));
            if (cx0 > maxX) cx0 = maxX;
            if (cx1 > maxX) cx1 = maxX;
            sxA[x] = cx0 * pixelStride;
            sxB[x] = cx1 * pixelStride;
        }
        int maxY = srcH - 1;

        for (int y = 0; y < outH; y++) {
            int rowOff = y * outW;
            if (y < dstTop || y >= dstBottom) {
                for (int x = 0; x < outW; x++) dst[rowOff + x] = 0;
                continue;
            }
            int dy = y - dstTop;
            int cy0 = y0 + (int) ((long) dy * rhPx / dstH);
            int cy1 = y0 + (int) (((long) dy * 2L + 1L) * rhPx / (dstH * 2L));
            if (cy0 > maxY) cy0 = maxY;
            if (cy1 > maxY) cy1 = maxY;
            int row0 = base + cy0 * rowStride;
            int row1 = base + cy1 * rowStride;

            for (int x = 0; x < dstLeft; x++) dst[rowOff + x] = 0;

            int maxColOff = Math.max(sxA[dstW - 1], sxB[dstW - 1]);
            if (row0 >= 0 && row1 >= 0 && row0 + maxColOff + 2 < limit && row1 + maxColOff + 2 < limit) {
                // Fast 2x2 area-average path (crisp anti-aliased text & map roads, zero bounds checks inside loop)
                for (int x = 0; x < dstW; x++) {
                    int i00 = row0 + sxA[x];
                    int i01 = row0 + sxB[x];
                    int i10 = row1 + sxA[x];
                    int i11 = row1 + sxB[x];
                    int r = ((src.get(i00) & 0xFF) + (src.get(i01) & 0xFF)
                            + (src.get(i10) & 0xFF) + (src.get(i11) & 0xFF)) >> 2;
                    int g = ((src.get(i00 + 1) & 0xFF) + (src.get(i01 + 1) & 0xFF)
                            + (src.get(i10 + 1) & 0xFF) + (src.get(i11 + 1) & 0xFF)) >> 2;
                    int b = ((src.get(i00 + 2) & 0xFF) + (src.get(i01 + 2) & 0xFF)
                            + (src.get(i10 + 2) & 0xFF) + (src.get(i11 + 2) & 0xFF)) >> 2;
                    if (swapRB) { int t = r; r = b; b = t; }
                    dst[rowOff + dstLeft + x] = (short) (((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
                }
            } else {
                for (int x = 0; x < dstW; x++) {
                    int idx = row0 + sxA[x];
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

    /**
     * Zero-OOM screenshot grabber for the region crop dialog:
     * downsamples directly from raw screencap bytes into a compact ~700 KB RGB_565 Bitmap
     * (max 800px wide), avoiding the 45 MB ARGB_8888 spike that crashed on low-RAM head units!
     */
    public static Bitmap grabScreenshot(Context ctx) {
        try {
            int[] real = realSize(ctx);
            long strideMax = ((long) real[0] * 4L + 255L) & ~255L;
            long need = Math.min(16L * 1024 * 1024, Math.max(4L * 1024 * 1024, strideMax * real[1] + 65536L));
            byte[] raw = new byte[(int) need];
            int len = captureViaSu(raw);
            if (len <= 0) len = LocalAdb.shellBinaryInto(ctx, "screencap", raw);
            if (len <= 0) return null;
            ScreencapRaw.Info info = ScreencapRaw.parse(raw, len);
            if (!info.ok()) return null;

            int sw = info.width, sh = info.height;
            int outW = Math.min(800, sw);
            int outH = Math.max(1, Math.round(sh * (outW / (float) sw)));
            short[] rgb565 = new short[outW * outH];
            resampleBoxRgb565(ByteBuffer.wrap(raw, 0, len), info.headerBytes,
                    sw, sh, info.rowStride, 4,
                    0f, 0f, 1f, 1f, outW, outH, true, false, info.bgra,
                    rgb565, outW, outH);
            ByteBuffer bb = ByteBuffer.allocate(outW * outH * 2).order(ByteOrder.LITTLE_ENDIAN);
            bb.asShortBuffer().put(rgb565);
            bb.rewind();
            Bitmap bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565);
            bmp.copyPixelsFromBuffer(bb);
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
                AppLog.log(ctx, "MIRROR", "导航开始，自动开启实时投屏");
                startAdb(ctx, null, true, false);
            }
        } else {
            if (running && autoStarted && now - lastNavSeenAt > 6000L) {
                AppLog.log(ctx, "MIRROR", "导航结束，自动停止投屏并恢复浮层");
                stopInternal(ctx, false);
            }
            if (now - lastNavSeenAt > 6000L) autoSuppressed = false;
        }
    }
}
