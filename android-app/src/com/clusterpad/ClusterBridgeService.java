package com.clusterpad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Lightweight persistent foreground service that keeps:
 *  1) Built-in Wuling psmap NavigationAidlService bound (Tier 1)
 *  2) Official Amap standard broadcast receiver alive 24/7 (Tier 2)
 *  3) Date/theme sync and 45s stale nav-card auto-hide watchdog
 */
public class ClusterBridgeService extends Service {
    private static final String CHANNEL_ID = "clusterpad_bridge";
    private static final int NOTIF_ID = 1002;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AmapNavReceiver amapReceiver = new AmapNavReceiver();
    private PsmapAidlBridge psmapBridge;
    private boolean registered = false;
    private String lastDate = "";
    private String lastAutoTheme = "";

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            try {
                SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
                Protocol.Sender sender = Protocol.fromPrefs(ClusterBridgeService.this);

                if (sp.getBoolean(ThemeState.KEY_THEME_AUTO, false)) {
                    String t = ThemeState.effectiveTheme(ClusterBridgeService.this);
                    if (!t.equals(lastAutoTheme)) {
                        lastAutoTheme = t;
                        ThemeState.apply(sender, t);
                    }
                } else {
                    lastAutoTheme = "";
                }

                if (sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) {
                    String today = ThemeState.todayLabel();
                    if (!today.equals(lastDate)) {
                        lastDate = today;
                        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(ClusterBridgeService.this));
                        sender.send(Protocol.setColor(Protocol.ID_DATE, p.date));
                        sender.send(Protocol.setText(Protocol.ID_DATE, today));
                        sender.send(Protocol.setVisible(Protocol.ID_DATE, true));
                    }
                }

                NavController.checkTimeout(ClusterBridgeService.this);
                DynInfo.tick(ClusterBridgeService.this);
                // tell the cluster where our reverse listener actually lives (it may
                // have been built with a different default port)
                if (ReverseChannel.get().isActive()) {
                    // reverse already up; nothing to advertise
                } else {
                    Protocol.Sender snd = Protocol.fromPrefs(ClusterBridgeService.this);
                    snd.send(Protocol.setReverseTarget("192.168.2.99",
                            ReverseChannel.get().getPort()));
                }
            } catch (Throwable ignored) {
            }
            ui.postDelayed(this, 10000);
        }
    };

    public static void ensureRunning(Context ctx) {
        try {
            Intent i = new Intent(ctx, ClusterBridgeService.class);
            ctx.startForegroundService(i);
        } catch (Throwable ignored) {
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        startForeground(NOTIF_ID, buildNotification());
        if (!registered) {
            try {
                registerReceiver(amapReceiver, NavController.navIntentFilter());
                registered = true;
                AppLog.log(this, "BRIDGE", "常驻导航/同步服务已启动");
            } catch (Exception e) {
                AppLog.log(this, "BRIDGE", "注册高德广播失败: " + e.getMessage());
            }
        }
        psmapBridge = new PsmapAidlBridge(this);
        psmapBridge.start();
        PermissionAutoGrant.ensure(this);
        // reverse channel: the cluster actively connects in here (TCP rev_port);
        // Protocol.Sender routes daily frames over it whenever it is active
        ReverseChannel.get().ensureStarted(this);
        ui.post(watchdog);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // vehicle day/night signal flipped: re-push colors when following the system
        if (ThemeState.isFollowSystem(this)) {
            ThemeState.applyCurrent(Protocol.fromPrefs(this), this);
        }
    }

    @Override public void onDestroy() {
        ui.removeCallbacks(watchdog);
        if (psmapBridge != null) {
            psmapBridge.stop();
            psmapBridge = null;
        }
        if (registered) {
            try { unregisterReceiver(amapReceiver); } catch (Exception ignored) {}
            registered = false;
        }
        AppLog.log(this, "BRIDGE", "常驻导航/同步服务已停止");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "仪表联动服务", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("ClusterPad 仪表联动运行中")
                .setContentText("内置导航 AIDL / 高德广播 / 歌词实时同步")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
