package com.clusterpad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;

import java.util.ArrayList;
import java.util.List;

/**
 * Persistent foreground service keeping:
 *  1) Built-in Wuling psmap NavigationAidlService bound (Tier 1)
 *  2) Standard navigation broadcast receiver alive 24/7 (Tier 2/3)
 *  3) Reverse channel listener active & full state replay on ANY reconnect (date/theme/style/geometry)
 *  4) Periodic date visibility assertion (recovers from cluster boot animation race!)
 *  5) NotificationListenerService health check + auto-rebind
 */
public class ClusterBridgeService extends Service {
    private static final String CHANNEL_ID = "clusterpad_bridge";
    private static final int NOTIF_ID = 1002;
    private static final long DATE_ASSERT_INTERVAL_MS = 30_000L;
    private static final long NL_REBIND_INTERVAL_MS = 60_000L;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AmapNavReceiver amapReceiver = new AmapNavReceiver();
    private PsmapAidlBridge psmapBridge;
    private boolean registered = false;
    private String lastDate = "";
    private long lastDateAssertAt = 0;
    private long lastNlCheckAt = 0;
    private long lastA11yRebindAt = 0;
    private String lastAutoTheme = "";
    private boolean lastAutoLayout = false;
    private boolean listenersAttached = false;
    private BroadcastReceiver wakeReceiver;
    private IntentFilter wakeFilter;

    private final ReverseChannel.Listener revListener = new ReverseChannel.Listener() {
        @Override public void onConnectionChanged(boolean connected, String endpoint) {
            if (connected && !v5ActiveNow()) {
                ui.post(() -> {
                    SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
                    String src = sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP).trim();
                    int rport = ReverseChannel.get().getPort();
                    if (!Protocol.DEFAULT_SRC_IP.equals(src) || rport != ReverseChannel.DEFAULT_PORT) {
                        Protocol.fromPrefs(ClusterBridgeService.this).send(Protocol.setReverseTarget(src, rport));
                    }
                });
            }
        }

        @Override public void onReadyChanged(boolean ready, String endpoint) {
            if (ready) {
                ui.post(() -> {
                    AppLog.log(ClusterBridgeService.this, "BRIDGE",
                            "反向通道就绪(" + ReverseChannel.get().firmwareVersionLabel() + ")，执行全量状态重放: " + endpoint);
                    forceReplayAll("rev-ready");
                });
            }
        }

        @Override public void onOemThemeChanged(int oemTheme) {
            ui.post(() -> {
                if (!ThemeState.isFollowSystem(ClusterBridgeService.this)) return;
                String t = ThemeState.effectiveTheme(ClusterBridgeService.this);
                lastAutoTheme = t;
                Protocol.Sender sender = Protocol.fromPrefs(ClusterBridgeService.this);
                ThemeState.apply(sender, t);
                syncDate(sender, true);
                NavNotificationService.onThemeChanged(ClusterBridgeService.this);
                LiveWallpaperPusher.pushCurrentThemeAsync(ClusterBridgeService.this, false);
                AppLog.log(ClusterBridgeService.this, "BRIDGE",
                        "跟随车机日夜切换 -> " + ("day".equals(t) ? "白天(黑字)" : "夜间(白字)"));
            });
        }
    };

    private final Protocol.Sender.Listener senderListener = (connected, endpoint) -> {
        if (connected && !v5ActiveNow()) {
            ui.post(() -> {
                AppLog.log(this, "BRIDGE", "旧链路重连，补发日期/主题/样式: " + endpoint);
                forceReplayAll("legacy-connect");
            });
        }
    };

    private boolean v5ActiveNow() {
        Cpv5Transport v5 = Cpv5Transport.get();
        return !v5.isLegacyV4Detected() && (v5.isCtrlConnected() || v5.isVidConnected());
    }

    private void forceReplayAll(String reason) {
        if (v5ActiveNow()) {
            AppLog.log(this, "BRIDGE", "v5.0 实时渲染模式，跳过旧版 v4 状态重放 (" + reason + ")");
            return;
        }
        try {
            lastDate = "";
            lastAutoTheme = "";
            lastDateAssertAt = 0;
            Protocol.Sender sender = Protocol.fromPrefs(this);
            String theme = ThemeState.effectiveTheme(this);
            ThemeState.apply(sender, theme);
            syncDate(sender, true);
            java.util.List<byte[]> customGeo = UiStyle.customGeometryFrames(this);
            if (!customGeo.isEmpty()) sender.sendAllForce(customGeo);
            sender.sendAllForce(UiStyle.lyricStyleFrames(this));
            sender.sendAllForce(UiStyle.navStyleFrames(this));
            NavNotificationService.replayMediaMeta(this);
            if (ReverseChannel.get().supportsNativeSubpages()) {
                NavNotificationService.syncSubpageConfig(this);
            }
            if (ReverseChannel.get().supportsLiveWallpaper()) {
                LiveWallpaperPusher.pushIfCustomExistsAsync(this);
            }
            // Replay last nav card / lyric text + visibility as well (not just styles).
            sender.invalidateCache();
            AppLog.log(this, "BRIDGE", "全量重放完成 (" + reason + ", theme=" + theme + ", geo=" + customGeo.size() + ")");
        } catch (Throwable t) {
            AppLog.log(this, "BRIDGE", "全量重放异常: " + t.getMessage());
        }
    }

    private void syncDate(Protocol.Sender sender, boolean force) {
        SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) return;
        String today = ThemeState.todayLabel();
        long now = SystemClock.elapsedRealtime();
        boolean changed = !today.equals(lastDate);
        boolean periodicDue = force || (now - lastDateAssertAt >= DATE_ASSERT_INTERVAL_MS);
        if (!changed && !periodicDue) return;

        lastDate = today;
        lastDateAssertAt = now;
        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(this));
        List<byte[]> frames = new ArrayList<>(3);
        frames.add(Protocol.setColor(Protocol.ID_DATE, p.date));
        frames.add(Protocol.setText(Protocol.ID_DATE, today));
        frames.add(Protocol.setVisible(Protocol.ID_DATE, true));
        if (periodicDue) {
            // Bypass dedup periodically so a cluster reboot / boot animation race always recovers
            sender.sendAllForce(frames);
        } else {
            sender.sendAll(frames);
        }
    }

    private void checkNotificationListener() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastNlCheckAt < NL_REBIND_INTERVAL_MS) return;
        lastNlCheckAt = now;
        if (NavNotificationService.isListenerConnected()) return;
        try {
            String nl = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
            String compStr = getPackageName() + "/" + NavNotificationService.class.getName();
            if (nl != null && nl.contains(compStr)) {
                AppLog.log(this, "BRIDGE", "通知监听已授权但未绑定，请求系统重绑");
                NotificationListenerService.requestRebind(new ComponentName(this, NavNotificationService.class));
            } else {
                AppLog.log(this, "BRIDGE", "通知监听权限缺失，歌词/通知导航不可用，尝试自动补授权");
                PermissionAutoGrant.ensure(this);
            }
        } catch (Throwable t) {
            AppLog.log(this, "BRIDGE", "检查通知监听异常: " + t.getMessage());
        }
    }

    private final Runnable mirrorTicker = new Runnable() {
        @Override public void run() {
            try {
                StreamingController.autoTick(ClusterBridgeService.this);
            } catch (Throwable ignored) {}
            ui.postDelayed(this, 1000L);
        }
    };

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            try {
                Cpv5Transport v5 = Cpv5Transport.get();
                boolean legacy = v5.isLegacyV4Detected() || !(v5.isCtrlConnected() || v5.isVidConnected());
                if (legacy) {
                    Protocol.Sender sender = Protocol.fromPrefs(ClusterBridgeService.this);
                    if (ThemeState.isFollowSystem(ClusterBridgeService.this)) {
                        String t = ThemeState.effectiveTheme(ClusterBridgeService.this);
                        if (!t.equals(lastAutoTheme)) {
                            lastAutoTheme = t;
                            ThemeState.apply(sender, t);
                            syncDate(sender, true);
                            NavNotificationService.onThemeChanged(ClusterBridgeService.this);
                        }
                    } else {
                        lastAutoTheme = "";
                    }
                    // Firmware version arrives in the heartbeat; re-push fonts/auto-layout when it changes.
                    boolean autoLayout = ReverseChannel.get().supportsGeometryFix();
                    if (autoLayout != lastAutoLayout) {
                        lastAutoLayout = autoLayout;
                        UiStyle.sendAll(ClusterBridgeService.this);
                        AppLog.log(ClusterBridgeService.this, "BRIDGE", "固件能力变化: " + ReverseChannel.get().firmwareVersionLabel()
                                + (autoLayout ? " 自动排版/拖动已启用" : " 旧固件模式(字号限幅)"));
                    }
                    syncDate(sender, false);
                } else {
                    // v5.0 live-render mode: no legacy v4 frames; watchdog guards v5 services only.
                    lastAutoTheme = "";
                }
                NavController.checkTimeout(ClusterBridgeService.this);
                DynInfo.tick(ClusterBridgeService.this);
                checkNotificationListener();
                // Passive Amap JsonProtocol AIDL (flags=0 never launches Amap); callback push only.
                AmapJsonAidlBridge.get().tick();
                v5.maybeArchiveTripOnIdle(ClusterBridgeService.this);
                UsageStats.reportAsync(ClusterBridgeService.this);
            } catch (Throwable t) {
                AppLog.log(ClusterBridgeService.this, "BRIDGE", "watchdog 异常: " + t.getMessage());
            }
            ui.postDelayed(this, 10_000L);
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
                AppLog.log(this, "BRIDGE", "注册导航广播失败: " + e.getMessage());
            }
        }
        if (wakeReceiver == null) {
            wakeReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    String act = i == null ? null : i.getAction();
                    if (Intent.ACTION_SCREEN_ON.equals(act) || Intent.ACTION_USER_PRESENT.equals(act)) {
                        // Sleep/wake recovery: refresh first frame + re-check nav AIDL bindings.
                        Cpv5Transport.get().start(ClusterBridgeService.this);
                        Cpv5Transport.get().forceRefresh();
                        try { AmapJsonAidlBridge.get().start(ClusterBridgeService.this); } catch (Throwable ignored) {}
                        if (psmapBridge != null) try { psmapBridge.start(); } catch (Throwable ignored) {}
                        AppLog.log(ClusterBridgeService.this, "BRIDGE", "屏幕唤醒/解锁(" + act + ")：已刷新首帧并重检导航绑定");
                    } else if ("android.net.conn.CONNECTIVITY_CHANGE".equals(act)) {
                        UsageStats.reportAsync(ClusterBridgeService.this);
                    }
                }
            };
            wakeFilter = new IntentFilter();
            wakeFilter.addAction(Intent.ACTION_SCREEN_ON);
            wakeFilter.addAction(Intent.ACTION_USER_PRESENT);
            wakeFilter.addAction("android.net.conn.CONNECTIVITY_CHANGE");
            try { registerReceiver(wakeReceiver, wakeFilter); } catch (Throwable ignored) {}
        }
        UiStyle.migrateDefaultsIfNeeded(this);
        psmapBridge = new PsmapAidlBridge(this);
        psmapBridge.start();
        AmapJsonAidlBridge.get().start(this);
        UsageStats.reportAsync(this);
        PermissionAutoGrant.ensure(this);
        Cpv5Transport.get().start(this);
        ClusterStateStore.get().init(this);
        if (!listenersAttached) {
            listenersAttached = true;
            Protocol.fromPrefs(this).addListener(senderListener);
            ReverseChannel.get().addListener(revListener);
        }
        ui.post(watchdog);
        ui.post(mirrorTicker);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Cpv5Transport.get().start(this);
        return START_STICKY;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (ThemeState.isFollowSystem(this)) {
            ThemeState.applyCurrent(Protocol.fromPrefs(this), this);
            syncDate(Protocol.fromPrefs(this), true);
        }
    }

    @Override public void onDestroy() {
        ui.removeCallbacks(watchdog);
        ui.removeCallbacks(mirrorTicker);
        if (listenersAttached) {
            listenersAttached = false;
            ReverseChannel.get().removeListener(revListener);
            try { Protocol.fromPrefs(this).removeListener(senderListener); } catch (Throwable ignored) {}
        }
        if (psmapBridge != null) {
            psmapBridge.stop();
            psmapBridge = null;
        }
        AmapJsonAidlBridge.get().stop();
        Cpv5Transport.get().stop();
        if (registered) {
            try { unregisterReceiver(amapReceiver); } catch (Exception ignored) {}
            registered = false;
        }
        if (wakeReceiver != null) {
            try { unregisterReceiver(wakeReceiver); } catch (Exception ignored) {}
            wakeReceiver = null;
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
                .setContentText("内置导航 AIDL / 高德广播 / 歌词 / 日期实时同步")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
