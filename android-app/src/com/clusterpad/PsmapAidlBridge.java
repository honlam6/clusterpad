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
import android.os.SystemClock;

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

    private static volatile boolean serviceConnected = false;
    private static volatile boolean callbackRegistered = false;
    private static volatile String lastError = "";
    private static volatile String lastRaw = "";
    private static volatile String lastUnknown = "";
    private static volatile long lastCallbackAt = 0;

    public static String statusLine() {
        StringBuilder sb = new StringBuilder();
        sb.append(serviceConnected ? "已连接" : "未连接");
        sb.append(callbackRegistered ? "·回调已注册" : "·回调未注册");
        long t = lastCallbackAt;
        if (t > 0) sb.append("·").append((SystemClock.elapsedRealtime() - t) / 1000L).append("秒前TBT");
        if (!lastError.isEmpty()) sb.append("·").append(lastError);
        if (!lastUnknown.isEmpty()) sb.append("·其他回调=").append(lastUnknown);
        if (!lastRaw.isEmpty()) {
            String s = lastRaw.length() > 90 ? lastRaw.substring(0, 90) + "…" : lastRaw;
            sb.append("·raw=").append(s.replace('\n', ' '));
        }
        return sb.toString();
    }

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
                        data.readString(); // consume interface descriptor (tolerate ROM descriptor changes)
                        String json = data.readString();
                        if (reply != null) reply.writeNoException();
                        lastCallbackAt = SystemClock.elapsedRealtime();
                        handleTbtJson(json);
                        return true;
                    }
                    case CB_ON_START_NAVI: {
                        data.readString();
                        if (reply != null) reply.writeNoException();
                        AppLog.log(ctx, "PSMAP", "onWidgetStartNavi");
                        return true;
                    }
                    case CB_ON_STOP_NAVI: {
                        data.readString();
                        if (reply != null) reply.writeNoException();
                        AppLog.log(ctx, "PSMAP", "onWidgetStopNavi -> 清除 psmap 导航源");
                        NavController.clearSource(ctx, NavController.SRC_PSMAP, "onWidgetStopNavi");
                        return true;
                    }
                    default: {
                        if (code >= FIRST_CALL_TRANSACTION && code <= 20) {
                            String desc = null, payload = null;
                            try { desc = data.readString(); } catch (Throwable ignored) {}
                            try { payload = data.readString(); } catch (Throwable ignored) {}
                            if (reply != null) reply.writeNoException();
                            String p = (payload != null && payload.trim().startsWith("{")) ? payload
                                    : ((desc != null && desc.trim().startsWith("{")) ? desc : (payload != null ? payload : desc));
                            // Only treat unknown codes as TBT if they explicitly carry structured TBT keys
                            if (p != null && p.trim().startsWith("{")
                                    && (p.contains("distanceNextRoad") || p.contains("routeRemainDis") || p.contains("maneuverIcon"))) {
                                lastCallbackAt = SystemClock.elapsedRealtime();
                                handleTbtJson(p.trim());
                            }
                            if (p != null && !p.isEmpty()) {
                                lastUnknown = "code=" + code + " " + (p.length() > 60 ? p.substring(0, 60) + "…" : p);
                            } else {
                                lastUnknown = "code=" + code;
                            }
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
            serviceConnected = false;
            callbackRegistered = false;
            lastError = "binderDied";
            scheduleReconnect();
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            remote = service;
            serviceConnected = true;
            lastError = "";
            try { service.linkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
            AppLog.log(ctx, "PSMAP", "NavigationAidlService 已连接");
            new Thread(() -> registerCallback(service), "psmap-reg").start();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            IBinder r = remote;
            remote = null;
            serviceConnected = false;
            callbackRegistered = false;
            lastError = "disconnected";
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
        serviceConnected = false;
        callbackRegistered = false;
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
            callbackRegistered = true;
            lastError = "";
            AppLog.log(ctx, "PSMAP", "registerNaviWidgetCallback 成功");
        } catch (Throwable t) {
            callbackRegistered = false;
            lastError = "register失败:" + t.getMessage();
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
            lastRaw = json;
            // Some ROM versions wrap the payload in a nested object.
            if (!hasAnyTbtKey(obj)) {
                for (String wrap : new String[]{"data", "tbt", "result", "info", "naviInfo"}) {
                    JSONObject sub = obj.optJSONObject(wrap);
                    if (sub != null && hasAnyTbtKey(sub)) { obj = sub; break; }
                }
            }
            int distNext = optIntFlex(obj, -1, "distanceNextRoad", "segRemainDis", "SEG_REMAIN_DIS",
                    "nextDis", "nextDistance", "nextRoadDis", "segRemainDistance", "distance", "dist");
            String nextRoad = optStrFlex(obj, "nextRouteName", "nextRoadName", "NEXT_ROAD_NAME",
                    "curRoadName", "roadName", "road_name", "nextRoad", "road_name_next");
            int remainDist = optIntFlex(obj, -1, "remainDist", "routeRemainDis", "ROUTE_REMAIN_DIS",
                    "remainDistance", "routeRemainDistance", "remainDis", "routeDis");
            int remainTime = optIntFlex(obj, -1, "remainTime", "routeRemainTime", "ROUTE_REMAIN_TIME",
                    "remainTimeSec", "routeTime", "remainSecond");
            if (!json.equals(lastTbtLog)) {
                lastTbtLog = json;
                AppLog.log(ctx, "PSMAP", "TBT raw=" + json);
            }
            NavController.handlePsmapTbt(ctx, distNext, nextRoad, remainDist, remainTime);
        } catch (Throwable t) {
            lastError = "解析失败:" + t.getMessage();
            AppLog.log(ctx, "PSMAP", "解析 TBT JSON 失败: " + t.getMessage() + " raw=" + json);
        }
    }

    private static boolean hasAnyTbtKey(JSONObject obj) {
        for (String k : new String[]{"distanceNextRoad", "segRemainDis", "SEG_REMAIN_DIS", "nextDis",
                "nextRouteName", "nextRoadName", "NEXT_ROAD_NAME", "curRoadName",
                "remainDist", "routeRemainDis", "ROUTE_REMAIN_DIS", "remainTime",
                "routeRemainTime", "ROUTE_REMAIN_TIME"}) {
            if (obj.has(k) && !obj.isNull(k)) return true;
        }
        return false;
    }
}
