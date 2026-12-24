package com.clusterpad;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;

import org.json.JSONObject;

/**
 * Official AIDL client for the built-in Wuling navigation app (com.sgmw.psmap).
 * Binds to exported com.sgmw.navigation.NavigationAidlService (no permissions required,
 * same interface used by SystemUI/Launcher) and receives live TBT JSON updates via
 * NaviWidgetInfoCallback.
 */
public class PsmapAidlBridge {
    private static final String PSMAP_PKG = "com.sgmw.psmap";
    private static final String PSMAP_SVC = "com.sgmw.navigation.NavigationAidlService";
    private static final String DESC_SVC = "com.sgmw.navigation.NavigationService";
    private static final String DESC_WIDGET_CB = "com.sgmw.navigation.NaviWidgetInfoCallback";

    // NavigationService transaction codes
    private static final int TX_REGISTER_WIDGET_CB = 28;
    private static final int TX_UNREGISTER_WIDGET_CB = 29;
    private static final int TX_RETRY_WIDGET_DATA = 30;

    // NaviWidgetInfoCallback transaction codes
    private static final int CB_ON_TBT_INFO = 2;
    private static final int CB_ON_START_NAVI = 5;
    private static final int CB_ON_STOP_NAVI = 6;

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile IBinder remote;
    private volatile boolean bound = false;
    private volatile boolean stopped = false;
    private volatile String lastTbtLog = "";

    private final Binder widgetCallback = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(DESC_WIDGET_CB);
                return true;
            }
            try {
                switch (code) {
                    case CB_ON_TBT_INFO: {
                        data.enforceInterface(DESC_WIDGET_CB);
                        String json = data.readString();
                        if (reply != null) reply.writeNoException();
                        handleTbtJson(json);
                        return true;
                    }
                    case CB_ON_START_NAVI: {
                        data.enforceInterface(DESC_WIDGET_CB);
                        if (reply != null) reply.writeNoException();
                        AppLog.log(ctx, "PSMAP", "onWidgetStartNavi");
                        return true;
                    }
                    case CB_ON_STOP_NAVI: {
                        data.enforceInterface(DESC_WIDGET_CB);
                        if (reply != null) reply.writeNoException();
                        AppLog.log(ctx, "PSMAP", "onWidgetStopNavi -> 隐藏导航卡");
                        NavController.hideCard(ctx);
                        return true;
                    }
                    default: {
                        // Acknowledge other callbacks (lane/bitmap/exit/baojun) cleanly
                        if (code >= FIRST_CALL_TRANSACTION && code <= 16) {
                            data.enforceInterface(DESC_WIDGET_CB);
                            if (reply != null) reply.writeNoException();
                            return true;
                        }
                    }
                }
            } catch (Throwable t) {
                AppLog.log(ctx, "PSMAP", "callback code=" + code + " err=" + t.getMessage());
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private final IBinder.DeathRecipient deathRecipient = new IBinder.DeathRecipient() {
        @Override public void binderDied() {
            AppLog.log(ctx, "PSMAP", "NavigationAidlService 进程异常退出，准备重连");
            remote = null;
            bound = false;
            scheduleReconnect();
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            remote = service;
            try { service.linkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
            AppLog.log(ctx, "PSMAP", "NavigationAidlService 已连接");
            new Thread(() -> registerCallback(service), "psmap-reg").start();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            IBinder r = remote;
            remote = null;
            if (r != null) {
                try { r.unlinkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
            }
            AppLog.log(ctx, "PSMAP", "NavigationAidlService 断开，准备重连");
            scheduleReconnect();
        }
    };

    public PsmapAidlBridge(Context context) {
        this.ctx = context.getApplicationContext();
    }

    public void start() {
        stopped = false;
        bindNow();
    }

    public void stop() {
        stopped = true;
        ui.removeCallbacksAndMessages(null);
        IBinder r = remote;
        remote = null;
        if (r != null) {
            try { r.unlinkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
            new Thread(() -> unregisterCallback(r), "psmap-unreg").start();
        }
        if (bound) {
            bound = false;
            try { ctx.unbindService(conn); } catch (Throwable ignored) {}
        }
    }

    private void bindNow() {
        if (stopped || bound) return;
        try {
            Intent i = new Intent();
            i.setClassName(PSMAP_PKG, PSMAP_SVC);
            bound = ctx.bindService(i, conn, Context.BIND_AUTO_CREATE);
            if (!bound) {
                AppLog.log(ctx, "PSMAP", "bindService 返回 false（可能未安装 psmap）");
                scheduleReconnect();
            }
        } catch (Throwable t) {
            AppLog.log(ctx, "PSMAP", "bindService 异常: " + t.getMessage());
            scheduleReconnect();
        }
    }

    private void scheduleReconnect() {
        if (stopped) return;
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(() -> {
            if (!stopped && remote == null) {
                bound = false;
                bindNow();
            }
        }, 5000);
    }

    private void registerCallback(IBinder svc) {
        if (stopped || svc == null) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        boolean ok = false;
        try {
            data.writeInterfaceToken(DESC_SVC);
            data.writeStrongBinder(widgetCallback);
            svc.transact(TX_REGISTER_WIDGET_CB, data, reply, 0);
            reply.readException();
            ok = true;
            AppLog.log(ctx, "PSMAP", "registerNaviWidgetCallback 成功");
        } catch (Throwable t) {
            AppLog.log(ctx, "PSMAP", "registerNaviWidgetCallback 失败: " + t.getMessage());
        } finally {
            data.recycle();
            reply.recycle();
        }
        if (!ok) {
            scheduleReconnect();
            return;
        }

        // Request initial widget state
        Parcel d2 = Parcel.obtain();
        Parcel r2 = Parcel.obtain();
        try {
            d2.writeInterfaceToken(DESC_SVC);
            svc.transact(TX_RETRY_WIDGET_DATA, d2, r2, 0);
            r2.readException();
        } catch (Throwable ignored) {
        } finally {
            d2.recycle();
            r2.recycle();
        }
    }

    private void unregisterCallback(IBinder svc) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESC_SVC);
            data.writeStrongBinder(widgetCallback);
            svc.transact(TX_UNREGISTER_WIDGET_CB, data, reply, 0);
            reply.readException();
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int optIntFlex(JSONObject obj, int def, String... keys) {
        for (String k : keys) {
            if (!obj.has(k) || obj.isNull(k)) continue;
            Object v = obj.opt(k);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                try { return Integer.parseInt(((String) v).trim()); } catch (Exception ignored) {}
            }
        }
        return def;
    }

    private static String optStrFlex(JSONObject obj, String... keys) {
        for (String k : keys) {
            if (!obj.has(k) || obj.isNull(k)) continue;
            String s = obj.optString(k, "").trim();
            if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
        }
        return "";
    }

    private void handleTbtJson(String json) {
        if (json == null || json.trim().isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(json);
            int distNext = optIntFlex(obj, -1, "distanceNextRoad", "segRemainDis", "SEG_REMAIN_DIS", "nextDis");
            String nextRoad = optStrFlex(obj, "nextRouteName", "nextRoadName", "NEXT_ROAD_NAME", "curRoadName");
            int remainDist = optIntFlex(obj, -1, "remainDist", "routeRemainDis", "ROUTE_REMAIN_DIS");
            int remainTime = optIntFlex(obj, -1, "remainTime", "routeRemainTime", "ROUTE_REMAIN_TIME");
            if (!json.equals(lastTbtLog)) {
                lastTbtLog = json;
                AppLog.log(ctx, "PSMAP", "TBT raw=" + json);
            }
            NavController.handlePsmapTbt(ctx, distNext, nextRoad, remainDist, remainTime);
        } catch (Throwable t) {
            AppLog.log(ctx, "PSMAP", "解析 TBT JSON 失败: " + t.getMessage() + " raw=" + json);
        }
    }
}
