package com.clusterpad;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;

/**
 * Experimental secondary VirtualDisplay background app casting engine (Android 9+).
 * Launches the target app onto an offscreen display via `am start --display <id>` (using LocalAdb)
 * so the user's foreground head-unit screen stays completely free for other apps!
 *
 * All steps, capabilities, errors, display IDs, and first-frame latency are logged under [VDISP]
 * so field-test logs immediately tell whether the OEM Android 9 ROM permits multi-display launch.
 */
public final class VirtualDisplayCast {
    public interface FrameCallback {
        void onFrame(Image img);
        void onStatus(String msg);
        void onUnavailable(String reason);
    }

    private final Context app;
    private final FrameCallback cb;
    private HandlerThread readerThread;
    private Handler readerHandler;
    private ImageReader reader;
    private VirtualDisplay vdisp;
    private volatile boolean stopped = false;
    private volatile boolean gotFirstFrame = false;
    private volatile long startAt = 0;
    private volatile long nextFrameAt = 0;
    private volatile int frameCount = 0;
    private int displayId = -1;

    public VirtualDisplayCast(Context ctx, FrameCallback callback) {
        this.app = ctx.getApplicationContext();
        this.cb = callback;
    }

    public int getDisplayId() { return displayId; }

    /** Read-only probe logging Android multi-display flags and `am start --display` support. */
    public static String probeCapabilities(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) {
                Display[] ds = dm.getDisplays();
                sb.append("displays=").append(ds == null ? 0 : ds.length);
                if (ds != null) {
                    for (Display d : ds) {
                        sb.append(" [id=").append(d.getDisplayId())
                                .append(" ").append(d.getName())
                                .append(" flags=0x").append(Integer.toHexString(d.getFlags())).append("]");
                    }
                }
            }
        } catch (Throwable t) {
            sb.append("dmErr=").append(t.getMessage());
        }
        try {
            String overlay = LocalAdb.shell(ctx, "settings get global overlay_display_devices");
            String desktop = LocalAdb.shell(ctx, "settings get global force_desktop_mode_on_external_displays");
            String amHelp = LocalAdb.shell(ctx, "am start --help 2>&1 | grep -i display || echo NO_DISPLAY_FLAG");
            sb.append(" | overlay=").append(clean(overlay))
                    .append(" desktop=").append(clean(desktop))
                    .append(" amDisplay=").append(clean(amHelp));
        } catch (Throwable t) {
            sb.append(" | adbProbeErr=").append(t.getMessage());
        }
        return sb.toString();
    }

    private static String clean(String s) {
        if (s == null) return "null";
        String t = s.trim().replace('\n', ' ');
        return t.length() > 140 ? t.substring(0, 140) + "…" : t;
    }

    public void start(String targetPkg, int width, int height, int densityDpi, int targetFps) {
        stopped = false;
        gotFirstFrame = false;
        frameCount = 0;
        startAt = SystemClock.elapsedRealtime();
        if (targetPkg == null || targetPkg.isEmpty() || targetPkg.equals(app.getPackageName())) {
            cb.onUnavailable("请先选择一个要后台投屏的第三方 App");
            return;
        }
        int w = Math.max(320, width);
        int h = Math.max(200, height);
        int dpi = Math.max(120, Math.min(320, densityDpi));
        try {
            DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) {
                cb.onUnavailable("无法获取 DisplayManager");
                return;
            }
            readerThread = new HandlerThread("vdisp-reader");
            readerThread.start();
            readerHandler = new Handler(readerThread.getLooper());
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
            Surface surface = reader.getSurface();

            final long minGapMs = Math.max(25, 1000 / Math.max(2, targetFps));
            reader.setOnImageAvailableListener(r -> {
                if (stopped) return;
                long now = SystemClock.elapsedRealtime();
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null) return;
                    if (now >= nextFrameAt) {
                        nextFrameAt = now + minGapMs;
                        frameCount++;
                        if (!gotFirstFrame && frameCount == 1) {
                            AppLog.log(app, "VDISP", "收到初始帧(1) id=" + displayId
                                    + " " + img.getWidth() + "x" + img.getHeight()
                                    + " 耗时=" + (now - startAt) + "ms（等待第2帧确认未冻结）");
                        } else if (!gotFirstFrame && frameCount >= 2) {
                            gotFirstFrame = true;
                            AppLog.log(app, "VDISP", "确认虚拟副屏持续出帧! id=" + displayId
                                    + " frame=" + frameCount + " 耗时=" + (now - startAt) + "ms");
                        }
                        cb.onFrame(img);
                    }
                } catch (Throwable t) {
                    AppLog.log(app, "VDISP", "onImageAvailable 异常: " + t.getMessage());
                } finally {
                    if (img != null) try { img.close(); } catch (Throwable ignored) {}
                }
            }, readerHandler);

            // Try public presentation virtual display first (no private permission required for own content)
            int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION;
            try {
                vdisp = dm.createVirtualDisplay("ClusterPadBG", w, h, dpi, surface, flags);
            } catch (SecurityException se) {
                AppLog.log(app, "VDISP", "PUBLIC 标志被拒 (" + se.getMessage() + ")，尝试 OWN_CONTENT_ONLY");
                vdisp = dm.createVirtualDisplay("ClusterPadBG", w, h, dpi, surface,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY);
            }
            if (vdisp == null || vdisp.getDisplay() == null) {
                stop();
                cb.onUnavailable("createVirtualDisplay 返回空");
                return;
            }
            displayId = vdisp.getDisplay().getDisplayId();
            AppLog.log(app, "VDISP", "虚拟副屏创建成功 id=" + displayId + " " + w + "x" + h + "@" + dpi + "dpi flags=0x"
                    + Integer.toHexString(flags));
            cb.onStatus("正在将 " + targetPkg + " 启动到后台副屏 #" + displayId + "…");

            new Thread(() -> launchOnVirtualDisplay(targetPkg, displayId), "vdisp-launch").start();

            // Require sustained frames (>=2): on spm8666p2_64_mce Android 9, am start --display may
            // silently ignore --display and leave VirtualDisplay frozen at 1 initial blank frame.
            readerHandler.postDelayed(() -> {
                if (!stopped && !gotFirstFrame) {
                    AppLog.log(app, "VDISP", "3.5s 内虚拟副屏 #" + displayId + " 仅采集 " + frameCount
                            + " 帧（车机 ROM 可能不支持副屏启动，放弃并回退）");
                    stop();
                    cb.onUnavailable("虚拟副屏未持续出帧（仅 " + frameCount + " 帧，此车机 ROM 不支持后台副屏投屏）");
                }
            }, 3500);
        } catch (Throwable t) {
            AppLog.log(app, "VDISP", "创建虚拟副屏失败: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            stop();
            cb.onUnavailable("虚拟副屏创建失败: " + t.getClass().getSimpleName());
        }
    }

    private void launchOnVirtualDisplay(String pkg, int dId) {
        if (stopped) return;
        String amHelp = LocalAdb.shell(app, "am start --help 2>&1 | grep -i display || echo NO_DISPLAY_FLAG");
        if (amHelp != null && amHelp.contains("NO_DISPLAY_FLAG")) {
            AppLog.log(app, "VDISP", "检测到当前车机 am start 不支持 --display 参数，立即回退避免白等");
            if (readerHandler != null) {
                readerHandler.post(() -> {
                    if (!stopped) {
                        stop();
                        cb.onUnavailable("车机 ROM 不支持 am start --display 后台副屏");
                    }
                });
            }
            return;
        }
        String component = "";
        try {
            Intent launch = app.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                ComponentName cn = launch.getComponent();
                if (cn != null) component = cn.flattenToShortString();
            }
        } catch (Throwable ignored) {}
        String cmd = component.isEmpty()
                ? "am start --display " + dId + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p " + pkg
                : "am start --display " + dId + " -f 0x10008000 -n " + component;
        String res = LocalAdb.shell(app, cmd);
        AppLog.log(app, "VDISP", "ADB cmd=[" + cmd + "] => " + clean(res));
        if (res == null || res.contains("Error") || res.contains("Exception") || res.contains("Unknown option")
                || res.contains("not allowed")) {
            String dump = LocalAdb.shell(app, "dumpsys display | grep -A 5 'ClusterPadBG' || echo NONE");
            AppLog.log(app, "VDISP", "displays check: " + clean(dump));
        }
    }

    public void stop() {
        if (stopped) return;
        stopped = true;
        try {
            if (vdisp != null) {
                vdisp.release();
                vdisp = null;
            }
        } catch (Throwable ignored) {}
        try {
            if (reader != null) {
                reader.setOnImageAvailableListener(null, null);
                reader.close();
            }
        } catch (Throwable ignored) {}
        reader = null;
        try { if (readerThread != null) readerThread.quitSafely(); } catch (Throwable ignored) {}
        readerThread = null;
        readerHandler = null;
        AppLog.log(app, "VDISP", "已停止 id=" + displayId + " (总采集帧=" + frameCount + ")");
        displayId = -1;
    }
}
