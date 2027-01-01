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

import java.util.ArrayList;
import java.util.List;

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
    private static final String DESC_INFO_CB = "com.sgmw.navigation.NavigationInfoCallback";

    // NavigationService transaction codes
    private static final int TX_REGISTER_INFO_CB = 10;
    private static final int TX_UNREGISTER_INFO_CB = 11;
    private static final int TX_IS_GUIDING = 20;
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
    private static volatile String remoteDesc = "";
    private static volatile long lastCallbackAt = 0;

    public static String statusLine() {
        StringBuilder sb = new StringBuilder();
        sb.append(serviceConnected ? "已连接" : "未连接");
        sb.append(callbackRegistered ? "·回调已注册" : "·回调未注册");
        if (!remoteDesc.isEmpty()) sb.append("·desc=").append(remoteDesc);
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

    /** Pure-Java helper (host-testable): find the first JSON object string among parcel strings. */
    public static String extractJsonObject(String... candidates) {
        if (candidates == null) return null;
        for (String c : candidates) {
            if (c == null) continue;
            String t = c.trim();
            if (t.startsWith("{") && t.endsWith("}")) return t;
        }
        return null;
    }

    private static String[] readRemainingStrings(Parcel data, int maxCount) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < maxCount && data.dataAvail() >= 4; i++) {
            int pos = data.dataPosition();
            try {
                String s = data.readString();
                if (s != null && !s.isEmpty()) out.add(s);
            } catch (Throwable ignored) {
                data.setDataPosition(pos);
                break;
            }
        }
        return out.toArray(new String[0]);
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
                        // Android writeInterfaceToken prepends int32 strictModePolicy (and sometimes header)
                        // before the interface descriptor String16, which previously caused readString() to
                        // land on DESC_WIDGET_CB instead of the JSON payload.
                        String[] strs = readRemainingStrings(data, 4);
                        String json = extractJsonObject(strs);
                        if (json == null) {
                            // Fallback: try skipping leading int32 strictModePolicy explicitly
                            data.setDataPosition(0);
                            if (data.dataAvail() >= 4) {
                                data.readInt();
                                json = extractJsonObject(readRemainingStrings(data, 4));
                            }
                        }
                        if (reply != null) reply.writeNoException();
                        if (json != null) {
                            lastCallbackAt = SystemClock.elapsedRealtime();
                            handleTbtJson(json);
                        } else if (strs.length > 0) {
                            lastUnknown = "tbt-no-json:" + strs[0];
                        }
                        return true;
                    }
                    case CB_ON_START_NAVI: {
                        try { data.enforceInterface(DESC_WIDGET_CB); } catch (Throwable ignored) {}
                        if (reply != null) reply.writeNoException();
                        AppLog.log(ctx, "PSMAP", "onWidgetStartNavi");
                        NavController.handlePsmapStart(ctx);
                        return true;
                    }
                    case CB_ON_STOP_NAVI: {
                        try { data.enforceInterface(DESC_WIDGET_CB); } catch (Throwable ignored) {}
                        if (reply != null) reply.writeNoException();
                        AppLog.log(ctx, "PSMAP", "onWidgetStopNavi -> 清除 psmap 导航源");
                        NavController.clearSource(ctx, NavController.SRC_PSMAP, "onWidgetStopNavi");
                        return true;
                    }
                    case 3: { // onWidgetUpdateLaneInfo(String) — LaneModelWrapper JSON
                        String[] strs = readRemainingStrings(data, 4);
                        String laneJson = extractJsonObject(strs);
                        if (laneJson == null) {
                            data.setDataPosition(0);
                            if (data.dataAvail() >= 4) {
                                data.readInt();
                                laneJson = extractJsonObject(readRemainingStrings(data, 4));
                            }
                        }
                        if (reply != null) reply.writeNoException();
                        if (laneJson != null) {
                            lastCallbackAt = SystemClock.elapsedRealtime();
                            lastUnknown = "lane=" + (laneJson.length() > 80 ? laneJson.substring(0, 80) + "…" : laneJson);
                            NavController.handlePsmapLane(ctx, laneJson);
                        } else if (strs.length > 0) {
                            lastUnknown = "lane=" + (strs[0].length() > 80 ? strs[0].substring(0, 80) + "…" : strs[0]);
                        }
                        return true;
                    }
                    case 4: { // onWidgetHideLaneInfo()
                        try { data.enforceInterface(DESC_WIDGET_CB); } catch (Throwable ignored) {}
                        if (reply != null) reply.writeNoException();
                        NavController.handlePsmapLaneCodes(ctx, null);
                        return true;
                    }
                    case 7: { // onWidgetUpdateExitDirectionInfo(Bundle)
                        try {
                            data.enforceInterface(DESC_WIDGET_CB);
                            boolean has = data.readInt() != 0;
                            if (has) {
                                android.os.Bundle b = android.os.Bundle.CREATOR.createFromParcel(data);
                                String exit = b.getString("exitName");
                                if (exit == null) exit = b.getString("exitNameInfo");
                                if (exit != null && !exit.isEmpty()) lastUnknown = "exit=" + exit;
                            }
                        } catch (Throwable ignored) {}
                        if (reply != null) reply.writeNoException();
                        return true;
                    }
                    case 8: // onWidgetIsBaojun(boolean)
                    case 1: // onWidgetUpdateTbtNextRoadImage(boolean, Bitmap, String)
                    case 9: { // onWidgetUpdateTbtNearRoadImage(boolean, Bitmap, String)
                        try { data.enforceInterface(DESC_WIDGET_CB); } catch (Throwable ignored) {}
                        if (reply != null) reply.writeNoException();
                        return true;
                    }
                    case 10: { // onWidgetUpdateTbtNearInfo(String)
                        try { data.enforceInterface(DESC_WIDGET_CB); } catch (Throwable ignored) {}
                        String s = data.readString();
                        if (reply != null) reply.writeNoException();
                        if (s != null && !s.isEmpty()) {
                            lastUnknown = "near=" + (s.length() > 80 ? s.substring(0, 80) + "…" : s);
                            AppLog.log(ctx, "PSMAP", "TbtNearInfo raw=" + s);
                        }
                        return true;
                    }
                    default: {
                        if (code >= FIRST_CALL_TRANSACTION && code <= 20) {
                            String[] strs = readRemainingStrings(data, 4);
                            String p = extractJsonObject(strs);
                            if (p == null) {
                                data.setDataPosition(0);
                                if (data.dataAvail() >= 4) {
                                    data.readInt();
                                    p = extractJsonObject(readRemainingStrings(data, 4));
                                }
                            }
                            if (reply != null) reply.writeNoException();
                            if (p != null && (p.contains("distanceNextRoad") || p.contains("routeRemainDis") || p.contains("maneuverIcon"))) {
                                lastCallbackAt = SystemClock.elapsedRealtime();
                                handleTbtJson(p);
                            }
                            String label = p != null ? p : (strs.length > 0 ? strs[strs.length - 1] : "");
                            if (!label.isEmpty() && !label.equals(DESC_WIDGET_CB)) {
                                lastUnknown = "code=" + code + " " + (label.length() > 60 ? label.substring(0, 60) + "…" : label);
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

    /** NavigationInfoCallback (tx 10): start/stop, TBT, lane codes, route length, traffic. */
    private final Binder infoCallback = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(DESC_INFO_CB);
                return true;
            }
            try {
                switch (code) {
                    case 1: {
                        data.enforceInterface(DESC_INFO_CB);
                        boolean active = data.readInt() != 0;
                        if (reply != null) reply.writeNoException();
                        lastCallbackAt = SystemClock.elapsedRealtime();
                        if (active) NavController.handlePsmapStart(ctx);
                        else NavController.clearSource(ctx, NavController.SRC_PSMAP, "psmap info active=false");
                        return true;
                    }
                    case 4: {
                        data.enforceInterface(DESC_INFO_CB);
                        String road = data.readString();
                        int seg = data.readInt();
                        int dist = data.readInt();
                        int sec = data.readInt();
                        if (reply != null) reply.writeNoException();
                        lastCallbackAt = SystemClock.elapsedRealtime();
                        if (seg >= 0 || dist >= 0 || (road != null && !road.isEmpty())) {
                            NavController.handlePsmapTbt(ctx, seg, road, dist, sec);
                        }
                        return true;
                    }
                    case 5: {
                        data.enforceInterface(DESC_INFO_CB);
                        int size = data.readInt();
                        if (size < 0 || size > NavController.MAX_LANES) {
                            if (reply != null) reply.writeNoException();
                            return true; // malformed packet: ignore instead of clearing lanes
                        }
                        int[] codes = size == 0 ? null : new int[size];
                        for (int i = 0; i < size; i++) codes[i] = data.readInt();
                        if (reply != null) reply.writeNoException();
                        lastCallbackAt = SystemClock.elapsedRealtime();
                        NavController.handlePsmapLaneCodes(ctx, codes);
                        return true;
                    }
                    case 6: {
                        data.enforceInterface(DESC_INFO_CB);
                        if (reply != null) reply.writeNoException();
                        NavController.handlePsmapLaneCodes(ctx, null);
                        return true;
                    }
                    case 12: {
                        data.enforceInterface(DESC_INFO_CB);
                        long length = data.readLong();
                        if (reply != null) reply.writeNoException();
                        return true;
                    }
                    case 13: {
                        data.enforceInterface(DESC_INFO_CB);
                        String raw = data.readString();
                        long remaining = data.dataAvail() >= 8 ? data.readLong() : -1L;
                        if (reply != null) reply.writeNoException();
                        lastCallbackAt = SystemClock.elapsedRealtime();
                        NavController.handlePsmapTraffic(ctx, raw, remaining);
                        return true;
                    }
                    default:
                        if (code >= FIRST_CALL_TRANSACTION && code <= 20) {
                            if (reply != null) reply.writeNoException();
                            return true;
                        }
                }
            } catch (Throwable t) {
                AppLog.log(ctx, "PSMAP", "info callback code=" + code + " err=" + t.getMessage());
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
            try {
                String d = service.getInterfaceDescriptor();
                if (d != null && !d.trim().isEmpty()) remoteDesc = d.trim();
            } catch (Throwable ignored) {}
            try { service.linkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
            AppLog.log(ctx, "PSMAP", "NavigationAidlService 已连接 desc=" + remoteDesc);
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

        // Register the NavigationInfoCallback (TBT/lane codes/traffic). Older ROMs may not
        // expose it; failure is non-fatal and the widget callback still works.
        Parcel di = Parcel.obtain();
        Parcel ri = Parcel.obtain();
        try {
            di.writeInterfaceToken(DESC_SVC);
            di.writeStrongBinder(infoCallback);
            svc.transact(TX_REGISTER_INFO_CB, di, ri, 0);
            ri.readException();
            AppLog.log(ctx, "PSMAP", "registerNavigationInfoCallback 成功");
        } catch (Throwable t) {
            AppLog.log(ctx, "PSMAP", "registerNavigationInfoCallback 不支持: " + t.getMessage());
        } finally {
            di.recycle();
            ri.recycle();
        }

        // Query guiding state (tx 20) so binding mid-navigation still shows the card.
        Parcel dg = Parcel.obtain();
        Parcel rg = Parcel.obtain();
        try {
            dg.writeInterfaceToken(DESC_SVC);
            if (svc.transact(TX_IS_GUIDING, dg, rg, 0) && rg.dataAvail() >= 4) {
                rg.readException();
                if (rg.dataAvail() >= 4 && rg.readInt() != 0) {
                    NavController.handlePsmapStart(ctx);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            dg.recycle();
            rg.recycle();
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
        Parcel di = Parcel.obtain();
        Parcel ri = Parcel.obtain();
        try {
            di.writeInterfaceToken(DESC_SVC);
            di.writeStrongBinder(infoCallback);
            svc.transact(TX_UNREGISTER_INFO_CB, di, ri, 0);
            ri.readException();
        } catch (Throwable ignored) {
        } finally {
            di.recycle();
            ri.recycle();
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
