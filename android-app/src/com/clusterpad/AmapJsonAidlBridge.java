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

import java.util.ArrayList;
import java.util.List;

/**
 * Direct AIDL bridge to Amap Auto (com.autonavi.amapauto) JsonProtocolService.
 *
 * Root cause proved from real Wuling LingOS car_dump/logcat.txt:
 *  - Wuling's Android 9 ROM marks AUTONAVI_STANDARD_BROADCAST_SEND as a protected-broadcast,
 *    causing ActivityManager to block third-party com.autonavi.amapauto (uid=10042) with
 *    "Permission Denial: not allowed to send broadcast AUTONAVI_STANDARD_BROADCAST_SEND".
 *  - Binding directly to com.autonavi.amapauto/.protocol.service.JsonProtocolService over
 *    Binder IPC bypasses the protected-broadcast restriction cleanly without root!
 *
 * v4.1: restored after it was accidentally dropped in v3.7. IMPORTANT: binding uses flags=0
 * (NOT BIND_AUTO_CREATE) so we never auto-launch Amap Auto in the background. The binding
 * stays pending and connects automatically when the user actually opens Amap navigation.
 */
public class AmapJsonAidlBridge {
    private static final String PKG = "com.autonavi.amapauto";
    private static final String SERVICE = "com.autonavi.amapauto.protocol.service.JsonProtocolService";
    private static final String ACTION = "com.autonavi.amapauto.aidl.json_protocol_service";
    private static final String DEFAULT_DESC = "com.autonavi.amapauto.aidl.IJsonProtocolInterface";
    private static final String CB_DESC = "com.autonavi.amapauto.aidl.IJsonProtocolReceiveInterface";
    private static final String AUTHOR = "com.clusterpad";
    private static final long SNAPSHOT_INTERVAL_MS = 5000L;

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
    private volatile long lastSnapshotAt = 0;

    private AmapJsonAidlBridge() {}
    public static String statusLine() {
        AmapJsonAidlBridge b = INSTANCE;
        StringBuilder sb = new StringBuilder(b.lastStatus);
        if (b.callbackRegistered) sb.append("·回调已注册");
        long t = b.lastMsgAt;
        if (t > 0) sb.append("·").append((SystemClock.elapsedRealtime() - t) / 1000L).append("秒前有数据");
        if (b.remote != null && b.remoteDesc != null && !b.remoteDesc.isEmpty()) {
            sb.append("·desc=").append(b.remoteDesc);
        }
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
                    String[] strs = readRemainingStrings(data, 4);
                    String json = pickJson(strs);
                    if (json == null) {
                        // Some AIDL callbacks prepend int32 strictModePolicy before the payload.
                        data.setDataPosition(0);
                        if (data.dataAvail() >= 4) {
                            data.readInt();
                            json = pickJson(readRemainingStrings(data, 4));
                        }
                    }
                    if (reply != null) reply.writeNoException();
                    if (json != null) {
                        onIncomingJson(json);
                    } else if (appCtx != null && strs.length > 0) {
                        String preview = strs[0].length() > 60 ? strs[0].substring(0, 60) + "…" : strs[0];
                        AppLog.log(appCtx, "AMAP_AIDL", "cb code=" + code + " 非JSON=" + preview);
                    }
                    return true;
                } catch (Throwable t) {
                    if (appCtx != null) AppLog.log(appCtx, "AMAP_AIDL", "cb err code=" + code + ": " + t.getMessage());
                }
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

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

    private static String pickJson(String... strs) {
        if (strs == null) return null;
        for (String s : strs) {
            if (s == null) continue;
            String t = s.trim();
            if (t.startsWith("{") && t.endsWith("}")) return t;
        }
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

    /** Called from the service watchdog: retries pending binding. NEVER sends tx1 requests
     *  automatically because Amap's protocol engine treats external requests as a UI wake-up
     *  and self-launches MainMapActivity (androidauto://launch_do_nothing). Navigation data
     *  arrives passively via the registered callback (tx2) when Amap is actually navigating. */
    public void tick() {
        if (stopped || appCtx == null) return;
        if (remote == null && !bound) {
            bindNow();
        }
    }

    private void bindNow() {
        if (stopped || bound || appCtx == null) return;
        try {
            Intent i = new Intent(ACTION);
            i.setComponent(new ComponentName(PKG, SERVICE));
            // flags=0: register a pending binding WITHOUT starting Amap Auto in the background.
            // It connects automatically once the user launches Amap navigation.
            bound = appCtx.bindService(i, conn, 0);
            if (!bound) {
                lastStatus = "未安装或未绑定高德车机版";
                scheduleReconnect(15000);
            } else {
                lastStatus = "等待高德运行(被动)";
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
            if (stopped) return;
            if (remote == null) {
                if (bound && appCtx != null) {
                    try { appCtx.unbindService(conn); } catch (Throwable ignored) {}
                }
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
        if (appCtx != null) AppLog.log(appCtx, "AMAP_AIDL", "回调注册=" + regOk + "（被动接收推送，不主动请求/不拉起高德）");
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

}
