package com.clusterpad;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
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
 * Direct native mini-map Surface streamer via Amap Auto's AutoSimilarWidgetService
 * (com.autosimilarwidget.view.IAutoSimilarWidgetViewService).
 *
 * Advantages over screencap / MediaProjection:
 *  - Renders a pure, button-free 480x320 navigation map directly into our offscreen ImageReader
 *    Surface at 15-20 FPS — EVEN when Amap Auto is in the background!
 *  - Zero root, zero MediaProjection consent popup, zero full-screen 40 MB screenshot allocations!
 *  - Verified transaction order: addSurface=1, removedSurface=2, isMapRunning=3, setWidgetStateControl=4.
 */
public final class AmapMapSurfaceClient {
    public interface FrameCallback {
        void onFrame(Image img);
        void onStatus(String msg);
        void onUnavailable(String reason);
    }

    private static final String PKG = "com.autonavi.amapauto";
    private static final String SVC = "com.autonavi.amapauto.adapter.internal.widget.AutoSimilarWidgetService";
    private static final String DESC_SVC = "com.autosimilarwidget.view.IAutoSimilarWidgetViewService";
    private static final String DESC_STATE = "com.autosimilarwidget.view.IAutoWidgetStateProvider";

    private static final int TX_ADD_SURFACE = 1;
    private static final int TX_REMOVED_SURFACE = 2;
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
    private volatile long nextFrameAt = 0;

    private final Binder stateProvider = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(DESC_STATE);
                return true;
            }
            if (code >= FIRST_CALL_TRANSACTION && code <= 10) {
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
            AppLog.log(app, "AMAP_MAP", "AutoSimilarWidgetService 已连接，挂载 480x320 离屏地图 Surface");
            cb.onStatus("已直连高德原生地图引擎…");
            new Thread(() -> attachSurface(service), "amap-map-attach").start();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            remote = null;
            if (!stopped) {
                cb.onUnavailable("高德原生地图服务断开");
            }
        }
    };

    public AmapMapSurfaceClient(Context ctx, FrameCallback callback) {
        this.app = ctx.getApplicationContext();
        this.cb = callback;
    }

    public void start(int targetFps) {
        stopped = false;
        gotFirstFrame = false;
        try {
            readerThread = new HandlerThread("amap-map-reader");
            readerThread.start();
            readerHandler = new Handler(readerThread.getLooper());
            reader = ImageReader.newInstance(VideoEncoderV3.PIP_W, VideoEncoderV3.PIP_H, PixelFormat.RGBA_8888, 2);
            surface = reader.getSurface();
            final long minGapMs = Math.max(33, 1000 / Math.max(1, targetFps));
            reader.setOnImageAvailableListener(r -> {
                if (stopped) return;
                long now = SystemClock.elapsedRealtime();
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null) return;
                    if (!gotFirstFrame) {
                        gotFirstFrame = true;
                        AppLog.log(app, "AMAP_MAP", "收到高德原生离屏地图首帧 " + img.getWidth() + "x" + img.getHeight());
                    }
                    if (now >= nextFrameAt) {
                        nextFrameAt = now + minGapMs;
                        cb.onFrame(img);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (img != null) try { img.close(); } catch (Throwable ignored) {}
                }
            }, readerHandler);

            Intent i = new Intent();
            i.setComponent(new ComponentName(PKG, SVC));
            bound = app.bindService(i, conn, Context.BIND_AUTO_CREATE);
            if (!bound) {
                stop();
                cb.onUnavailable("当前高德版本无原生多屏地图服务");
                return;
            }
            // If no frame arrives within 4.5s, try legacy type=1 once, then report unavailable after 3.5s more
            main.postDelayed(() -> {
                if (stopped || gotFirstFrame) return;
                IBinder r = remote;
                if (r != null && activeType == TYPE_3X2_DYNAMIC) {
                    activeType = TYPE_3X2_LEGACY;
                    new Thread(() -> {
                        callSurfaceTx(r, TX_REMOVED_SURFACE, TYPE_3X2_DYNAMIC);
                        callSurfaceTx(r, TX_ADD_SURFACE, TYPE_3X2_LEGACY);
                    }, "amap-map-retry").start();
                    main.postDelayed(() -> {
                        if (!stopped && !gotFirstFrame) {
                            stop();
                            cb.onUnavailable("高德原生地图未出帧，切换通用投屏通道");
                        }
                    }, 3500);
                } else {
                    stop();
                    cb.onUnavailable("高德原生地图服务超时，切换通用投屏通道");
                }
            }, 4500);
        } catch (Throwable t) {
            stop();
            cb.onUnavailable("高德原生地图初始化失败: " + t.getClass().getSimpleName());
        }
    }

    private void attachSurface(IBinder svc) {
        if (stopped || svc == null || surface == null) return;
        // Register state provider first (optional)
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESC_SVC);
            d.writeStrongBinder(stateProvider);
            svc.transact(TX_SET_STATE_PROVIDER, d, r, 0);
            r.readException();
        } catch (Throwable ignored) {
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
            if (!ok) return false;
            reply.readException();
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { data.recycle(); } catch (Throwable ignored) {}
            try { reply.recycle(); } catch (Throwable ignored) {}
        }
    }

    public void stop() {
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
        try { if (reader != null) { reader.setOnImageAvailableListener(null, null); reader.close(); } } catch (Throwable ignored) {}
        reader = null;
        surface = null;
        try { if (readerThread != null) readerThread.quitSafely(); } catch (Throwable ignored) {}
        readerThread = null;
        readerHandler = null;
    }
}
