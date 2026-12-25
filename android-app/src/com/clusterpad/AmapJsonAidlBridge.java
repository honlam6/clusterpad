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
 * Direct AIDL bridge to Amap Auto (com.autonavi.amapauto) JsonProtocolService.
 *
 * Root cause proved from real Wuling LingOS car_dump/logcat.txt:
 *  - Wuling's Android 9 ROM marks AUTONAVI_STANDARD_BROADCAST_SEND as a protected-broadcast,
 *    causing ActivityManager to block third-party com.autonavi.amapauto (uid=10042) with
 *    "Permission Denial: not allowed to send broadcast AUTONAVI_STANDARD_BROADCAST_SEND".
 *  - Binding directly to com.autonavi.amapauto/.protocol.service.JsonProtocolService over
 *    Binder IPC bypasses the protected-broadcast restriction cleanly without root!
 */
public class AmapJsonAidlBridge {
    private static final String PKG = "com.autonavi.amapauto";
    private static final String SERVICE = "com.autonavi.amapauto.protocol.service.JsonProtocolService";
    private static final String ACTION = "com.autonavi.amapauto.aidl.json_protocol_service";
    private static final String DEFAULT_DESC = "com.autonavi.amapauto.aidl.IJsonProtocolInterface";
    private static final String CB_DESC = "com.autonavi.amapauto.aidl.IJsonProtocolReceiveInterface";
    private static final String AUTHOR = "com.clusterpad";

    private static final AmapJsonAidlBridge INSTANCE = new AmapJsonAidlBridge();
    public static AmapJsonAidlBridge get() { return INSTANCE; }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Context appCtx;
    private volatile IBinder remote;
    private volatile String remoteDesc = DEFAULT_DESC;
    private volatile boolean bound = false;
    private volatile boolean stopped = true;
    private volatile boolean callbackRegistered = false;
    private volatile long lastMsgAt = 0;
    private volatile String lastStatus = "未连接";
    private volatile String lastJsonPreview = "";

    private AmapJsonAidlBridge() {}

    public static String statusLine() {
        AmapJsonAidlBridge b = INSTANCE;
        StringBuilder sb = new StringBuilder(b.lastStatus);
        if (b.callbackRegistered) sb.append("·回调已注册");
        long t = b.lastMsgAt;
        if (t > 0) sb.append("·").append((SystemClock.elapsedRealtime() - t) / 1000L).append("秒前有数据");
        if (!b.lastJsonPreview.isEmpty()) sb.append("·").append(b.lastJsonPreview);
        return sb.toString();
    }

    private final Binder callbackBinder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(CB_DESC);
                return true;
            }
            if (code >= FIRST_CALL_TRANSACTION && code <= 20) {
                try {
                    String s1 = null, s2 = null;
                    try { s1 = data.readString(); } catch (Throwable ignored) {}
                    try { s2 = data.readString(); } catch (Throwable ignored) {}
                    if (reply != null) reply.writeNoException();
                    String json = pickJson(s2, s1);
                    if (json != null) onIncomingJson(json);
                    return true;
                } catch (Throwable t) {
                    if (appCtx != null) AppLog.log(appCtx, "AMAP_AIDL", "cb err code=" + code + ": " + t.getMessage());
                }
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private static String pickJson(String a, String b) {
        if (a != null && a.trim().startsWith("{")) return a.trim();
        if (b != null && b.trim().startsWith("{")) return b.trim();
        return null;
    }

    private void onIncomingJson(String json) {
        lastMsgAt = SystemClock.elapsedRealtime();
        lastJsonPreview = json.length() > 70 ? json.substring(0, 70) + "…" : json;
        if (appCtx != null) {
            NavController.handleAmapJson(appCtx, json);
        }
    }

    private final IBinder.DeathRecipient deathRecipient = () -> {
        remote = null;
        bound = false;
        callbackRegistered = false;
        lastStatus = "高德服务重启中";
        scheduleReconnect(4000);
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            remote = service;
            lastStatus = "已连接";
            try {
                String d = service.getInterfaceDescriptor();
                if (d != null && !d.trim().isEmpty()) remoteDesc = d.trim();
            } catch (Throwable ignored) {
                remoteDesc = DEFAULT_DESC;
            }
            try { service.linkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
            if (appCtx != null) AppLog.log(appCtx, "AMAP_AIDL", "JsonProtocolService 已连接 desc=" + remoteDesc);
            new Thread(() -> registerAndProbe(service), "amap-json-reg").start();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            IBinder r = remote;
            remote = null;
            callbackRegistered = false;
            lastStatus = "已断开";
            if (r != null) try { r.unlinkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
            scheduleReconnect(5000);
        }
    };

    public synchronized void start(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        stopped = false;
        bindNow();
    }

    public synchronized void stop() {
        stopped = true;
        callbackRegistered = false;
        ui.removeCallbacksAndMessages(null);
        IBinder r = remote;
        remote = null;
        if (r != null) try { r.unlinkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
        if (bound && appCtx != null) {
            bound = false;
            try { appCtx.unbindService(conn); } catch (Throwable ignored) {}
        }
        lastStatus = "已停止";
    }

    private void bindNow() {
        if (stopped || bound || appCtx == null) return;
        try {
            Intent i = new Intent(ACTION);
            i.setComponent(new ComponentName(PKG, SERVICE));
            bound = appCtx.bindService(i, conn, Context.BIND_AUTO_CREATE);
            if (!bound) {
                lastStatus = "未安装或未运行高德车机版";
                scheduleReconnect(15000);
            }
        } catch (Throwable t) {
            lastStatus = "绑定异常:" + t.getClass().getSimpleName();
            scheduleReconnect(15000);
        }
    }

    private void scheduleReconnect(long delayMs) {
        if (stopped) return;
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(() -> {
            if (!stopped && remote == null) {
                bound = false;
                bindNow();
            }
        }, delayMs);
    }

    private void registerAndProbe(IBinder svc) {
        if (stopped || svc == null) return;
        // Try standard AmapAuto callback registration transactions (tx 2 or tx 3 depending on version)
        // Signature variants: (String author, IBinder cb) or (IBinder cb)
        boolean regOk = tryRegisterTx(svc, 2, true) || tryRegisterTx(svc, 3, true)
                || tryRegisterTx(svc, 2, false) || tryRegisterTx(svc, 3, false);
        callbackRegistered = regOk;
        if (appCtx != null) AppLog.log(appCtx, "AMAP_AIDL", "回调注册=" + regOk);
        requestGuideSnapshot();
    }

    private boolean tryRegisterTx(IBinder svc, int txCode, boolean withAuthor) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(remoteDesc);
            if (withAuthor) data.writeString(AUTHOR);
            data.writeStrongBinder(callbackBinder);
            boolean ok = svc.transact(txCode, data, reply, 0);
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

    /** Send a lightweight JSON protocol query (tx 1: request(author, json)) to pull current guide/state. */
    public void requestGuideSnapshot() {
        IBinder svc = remote;
        if (stopped || svc == null || !svc.isBinderAlive()) return;
        new Thread(() -> {
            // Query current guide info (protocolId 30402 / 80001) & navi status (30400)
            sendJsonTx1(svc, "{\"protocolId\":30402,\"needResponse\":true,\"requestAuthor\":\"" + AUTHOR + "\",\"messageType\":\"request\",\"data\":{}}");
            sendJsonTx1(svc, "{\"protocolId\":80001,\"needResponse\":true,\"requestAuthor\":\"" + AUTHOR + "\",\"messageType\":\"request\",\"data\":{}}");
        }, "amap-json-query").start();
    }

    private void sendJsonTx1(IBinder svc, String json) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(remoteDesc);
            data.writeString(AUTHOR);
            data.writeString(json);
            if (svc.transact(1, data, reply, 0)) {
                reply.readException();
                // Some AmapAuto versions return synchronous JSON response in reply!
                if (reply.dataAvail() > 4) {
                    String resp = reply.readString();
                    if (resp != null && resp.trim().startsWith("{")) {
                        onIncomingJson(resp.trim());
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try { data.recycle(); } catch (Throwable ignored) {}
            try { reply.recycle(); } catch (Throwable ignored) {}
        }
    }
}
