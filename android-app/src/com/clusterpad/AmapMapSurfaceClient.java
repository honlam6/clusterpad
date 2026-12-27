package com.clusterpad;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Surface;

/**
 * Direct background offscreen map streamer via Amap Auto's AutoSimilarWidgetService
 * (com.autosimilarwidget.view.IAutoSimilarWidgetViewService).
 *
 * Upgraded for v3.9:
 *  - Uses 640x352 HD offscreen ImageReader (matching v3.7+ STRM bitmap aspect 1.818:1,
 *    with zero 12MB screencap copies and zero foreground app interruption!).
 *  - Logs every probe, bind, transaction, first-frame latency, and fallback reason under [MAPSURF]
 *    so field test logs immediately explain whether the car's Amap build exposes this service.
 */
public final class AmapMapSurfaceClient {
    public interface FrameCallback {
        void onFrame(Image img);
        void onStatus(String msg);
        void onUnavailable(String reason);
    }

    public static final String PKG = "com.autonavi.amapauto";
    public static final String SVC = "com.autonavi.amapauto.adapter.internal.widget.AutoSimilarWidgetService";
    private static final String DESC_SVC = "com.autosimilarwidget.view.IAutoSimilarWidgetViewService";
    private static final String DESC_STATE = "com.autosimilarwidget.view.IAutoWidgetStateProvider";

    private static final int TX_ADD_SURFACE = 1;
    private static final int TX_REMOVED_SURFACE = 2;
    private static final int TX_IS_MAP_RUNNING = 3;
    private static final int TX_SET_STATE_PROVIDER = 4;

    private static final int TYPE_3X2_DYNAMIC = 5;
    private static final int TYPE_3X2_LEGACY = 1;

    private final Context app;
    private final FrameCallback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread readerThread;
    private Handler readerHandler;
    private ImageReader reader;
    private Surface surface;
    private volatile IBinder remote;
    private volatile boolean bound = false;
    private volatile boolean stopped = false;
    private volatile boolean gotFirstFrame = false;
    private volatile int activeType = TYPE_3X2_DYNAMIC;
    private volatile long startAt = 0;
    private volatile long nextFrameAt = 0;
    private volatile int frameCount = 0;

    private final Binder stateProvider = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(DESC_STATE);
                return true;
            }
            if (code >= FIRST_CALL_TRANSACTION && code <= 12) {
                try { data.enforceInterface(DESC_STATE); } catch (Throwable ignored) {}
                if (reply != null) reply.writeNoException();
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            if (stopped) return;
            remote = service;
            String desc = "";
            try { desc = service.getInterfaceDescriptor(); } catch (Throwable t) { desc = "err:" + t.getMessage(); }
            AppLog.log(app, "MAPSURF", "onServiceConnected: " + name.flattenToShortString()
                    + " desc=" + desc + " elapsed=" + (SystemClock.elapsedRealtime() - startAt) + "ms");
            cb.onStatus("已直连高德后台离屏地图引擎…");
            new Thread(() -> attachSurface(service), "amap-map-attach").start();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            remote = null;
            AppLog.log(app, "MAPSURF", "onServiceDisconnected: " + (name == null ? "?" : name.flattenToShortString()));
            if (!stopped) {
                cb.onUnavailable("高德离屏地图服务断开");
            }
        }
    };

    public AmapMapSurfaceClient(Context ctx, FrameCallback callback) {
        this.app = ctx.getApplicationContext();
        this.cb = callback;
    }

    /** Lightweight read-only probe for field-test diagnostics. */
    public static String probeAvailability(Context ctx) {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(PKG, SVC));
            ResolveInfo ri = ctx.getPackageManager().resolveService(i, 0);
            if (ri == null) {
                return "未找到 " + PKG + "/" + SVC + "（此车机高德版本可能未暴露离屏服务）";
            }
            return "已发现服务 exported=" + (ri.serviceInfo != null && ri.serviceInfo.exported)
                    + " perm=" + (ri.serviceInfo == null ? "?" : String.valueOf(ri.serviceInfo.permission));
        } catch (Throwable t) {
            return "探测异常: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    public void start(int width, int height, int targetFps) {
        stopped = false;
        gotFirstFrame = false;
        frameCount = 0;
        startAt = SystemClock.elapsedRealtime();
        int w = Math.max(320, width);
        int h = Math.max(200, height);
        try {
            AppLog.log(app, "MAPSURF", "启动高德离屏 Surface " + w + "x" + h + " targetFps=" + targetFps
                    + " | " + probeAvailability(app));
            readerThread = new HandlerThread("amap-map-reader");
            readerThread.start();
            readerHandler = new Handler(readerThread.getLooper());
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
            surface = reader.getSurface();
            final long minGapMs = Math.max(25, 1000 / Math.max(2, targetFps));
            reader.setOnImageAvailableListener(r -> {
                if (stopped) return;
                long now = SystemClock.elapsedRealtime();
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null) return;
                    if (!gotFirstFrame) {
                        gotFirstFrame = true;
                        AppLog.log(app, "MAPSURF", "收到首帧! " + img.getWidth() + "x" + img.getHeight()
                                + " fmt=" + img.getFormat()
                                + " 耗时=" + (now - startAt) + "ms type=" + activeType);
                    }
                    if (now >= nextFrameAt) {
                        nextFrameAt = now + minGapMs;
                        frameCount++;
                        cb.onFrame(img);
                    }
                } catch (Throwable t) {
                    AppLog.log(app, "MAPSURF", "onImageAvailable 异常: " + t.getMessage());
                } finally {
                    if (img != null) try { img.close(); } catch (Throwable ignored) {}
                }
            }, readerHandler);

            Intent i = new Intent();
            i.setComponent(new ComponentName(PKG, SVC));
            bound = app.bindService(i, conn, Context.BIND_AUTO_CREATE);
            AppLog.log(app, "MAPSURF", "bindService(" + SVC + ") => " + bound);
            if (!bound) {
                stop();
                cb.onUnavailable("高德未暴露离屏服务 (bindService=false)");
                return;
            }
            // Retry legacy type=1 after 2.5s if no frame arrives, then fail cleanly after 2.0s more
            main.postDelayed(() -> {
                if (stopped || gotFirstFrame) return;
                IBinder r = remote;
                if (r != null && activeType == TYPE_3X2_DYNAMIC) {
                    activeType = TYPE_3X2_LEGACY;
                    AppLog.log(app, "MAPSURF", "2.5s 未出帧，重试 legacy type=" + TYPE_3X2_LEGACY);
                    new Thread(() -> {
                        callSurfaceTx(r, TX_REMOVED_SURFACE, TYPE_3X2_DYNAMIC);
                        callSurfaceTx(r, TX_ADD_SURFACE, TYPE_3X2_LEGACY);
                    }, "amap-map-retry").start();
                    main.postDelayed(() -> {
                        if (!stopped && !gotFirstFrame) {
                            AppLog.log(app, "MAPSURF", "4.5s 仍未出帧，放弃高德离屏并回退");
                            stop();
                            cb.onUnavailable("高德离屏地图未出帧（若 isMapRunning=0 请先打开高德；或改用录屏高速+桌面框选区域）");
                        }
                    }, 2000);
                } else if (r == null) {
                    AppLog.log(app, "MAPSURF", "2.5s 未连接 onServiceConnected，放弃高德离屏");
                    stop();
                    cb.onUnavailable("高德离屏服务连接超时");
                }
            }, 2500);
        } catch (Throwable t) {
            AppLog.log(app, "MAPSURF", "初始化异常: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            stop();
            cb.onUnavailable("高德离屏初始化失败: " + t.getClass().getSimpleName());
        }
    }

    private void attachSurface(IBinder svc) {
        if (stopped || svc == null || surface == null) return;
        // Probe isMapRunning (tx=3)
        int mapRunning = -1;
        Parcel d0 = Parcel.obtain();
        Parcel r0 = Parcel.obtain();
        try {
            d0.writeInterfaceToken(DESC_SVC);
            boolean ok = svc.transact(TX_IS_MAP_RUNNING, d0, r0, 0);
            r0.readException();
            mapRunning = r0.dataAvail() >= 4 ? r0.readInt() : -1;
            AppLog.log(app, "MAPSURF", "tx isMapRunning ok=" + ok + " val=" + mapRunning);
        } catch (Throwable t) {
            AppLog.log(app, "MAPSURF", "tx isMapRunning 忽略: " + t.getMessage());
        } finally {
            try { d0.recycle(); } catch (Throwable ignored) {}
            try { r0.recycle(); } catch (Throwable ignored) {}
        }

        if (mapRunning == 0) {
            cb.onStatus("检测到高德引擎未在运行(isMapRunning=0)，尝试激活离屏输出…");
        }

        // Register state provider (optional)
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESC_SVC);
            d.writeStrongBinder(stateProvider);
            boolean ok = svc.transact(TX_SET_STATE_PROVIDER, d, r, 0);
            r.readException();
            AppLog.log(app, "MAPSURF", "tx setWidgetStateControl ok=" + ok);
        } catch (Throwable t) {
            AppLog.log(app, "MAPSURF", "tx setWidgetStateControl 忽略: " + t.getMessage());
        } finally {
            try { d.recycle(); } catch (Throwable ignored) {}
            try { r.recycle(); } catch (Throwable ignored) {}
        }

        activeType = TYPE_3X2_DYNAMIC;
        if (!callSurfaceTx(svc, TX_ADD_SURFACE, TYPE_3X2_DYNAMIC)) {
            activeType = TYPE_3X2_LEGACY;
            callSurfaceTx(svc, TX_ADD_SURFACE, TYPE_3X2_LEGACY);
        }
    }

    private boolean callSurfaceTx(IBinder svc, int tx, int type) {
        Surface s = surface;
        if (svc == null || s == null || !s.isValid()) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESC_SVC);
            data.writeInt(1); // non-null Surface Parcelable flag
            s.writeToParcel(data, 0);
            data.writeInt(type);
            boolean ok = svc.transact(tx, data, reply, 0);
            if (!ok) {
                AppLog.log(app, "MAPSURF", "callSurfaceTx tx=" + tx + " type=" + type + " returned false");
                return false;
            }
            reply.readException();
            AppLog.log(app, "MAPSURF", "callSurfaceTx tx=" + tx + " type=" + type + " OK");
            return true;
        } catch (Throwable t) {
            AppLog.log(app, "MAPSURF", "callSurfaceTx tx=" + tx + " type=" + type
                    + " err=" + t.getClass().getSimpleName() + ": " + t.getMessage());
            return false;
        } finally {
            try { data.recycle(); } catch (Throwable ignored) {}
            try { reply.recycle(); } catch (Throwable ignored) {}
        }
    }

    public void stop() {
        if (stopped) return;
        stopped = true;
        main.removeCallbacksAndMessages(null);
        IBinder r = remote;
        remote = null;
        if (r != null) {
            try { callSurfaceTx(r, TX_REMOVED_SURFACE, activeType); } catch (Throwable ignored) {}
        }
        if (bound) {
            bound = false;
            try { app.unbindService(conn); } catch (Throwable ignored) {}
        }
        try {
            if (reader != null) {
                reader.setOnImageAvailableListener(null, null);
                reader.close();
            }
        } catch (Throwable ignored) {}
        reader = null;
        surface = null;
        try { if (readerThread != null) readerThread.quitSafely(); } catch (Throwable ignored) {}
        readerThread = null;
        readerHandler = null;
        AppLog.log(app, "MAPSURF", "已停止 (总采集帧=" + frameCount + ")");
    }
}
