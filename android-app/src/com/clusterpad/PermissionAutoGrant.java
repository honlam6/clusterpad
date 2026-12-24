package com.clusterpad;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;

import java.util.concurrent.atomic.AtomicBoolean;

/** Self-grant and diagnostic helpers for notification listener, accessibility and storage. */
public final class PermissionAutoGrant {
    public interface Callback { void onResult(boolean ok, String message); }

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile long lastRun = 0;
    private static final String NL_COMP = "com.clusterpad/com.clusterpad.NavNotificationService";
    private static final String A11Y_COMP = "com.clusterpad/com.clusterpad.NavAccessibilityService";

    private PermissionAutoGrant() {}

    public static boolean isNotificationGranted(Context ctx) {
        if (ctx == null) return false;
        try {
            String nl = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            return nl != null && nl.contains(NL_COMP);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isAccessibilityGranted(Context ctx) {
        if (ctx == null) return false;
        try {
            String acc = Settings.Secure.getString(ctx.getContentResolver(), "enabled_accessibility_services");
            return acc != null && acc.contains(A11Y_COMP);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isStorageGranted(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Human-readable status for the notification listener. */
    public static String notificationStatusLabel(Context ctx) {
        if (NavNotificationService.isListenerConnected()) return "已连接";
        if (isNotificationGranted(ctx)) return "已授权·未绑定";
        return "未授权";
    }

    /** Open notification listener settings with fallbacks for stripped OEM head-unit ROMs. */
    public static String openNotificationSettings(Activity act) {
        if (act == null) return "无页面上下文";
        Intent[] candidates = new Intent[]{
                new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"),
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + act.getPackageName())),
                new Intent(Settings.ACTION_SETTINGS)
        };
        String[] labels = {"通知使用权设置", "应用详情（请在此开启通知权限/应用管家）", "系统设置"};
        for (int i = 0; i < candidates.length; i++) {
            try {
                act.startActivity(candidates[i]);
                return "已打开：" + labels[i];
            } catch (Throwable ignored) {}
        }
        return "系统屏蔽了设置页，请从车机应用管家手动开启通知权限";
    }

    /** Throttled background check called from services/onCreate. */
    public static void ensure(Context ctx) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastRun < 60_000) return;
        run(ctx, false, null);
    }

    /** Immediate user-triggered attempt (bypasses cooldown, requests rebind if already granted). */
    public static void ensureNow(Context ctx, Callback cb) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        boolean nlOk = isNotificationGranted(app);
        if (nlOk && !NavNotificationService.isListenerConnected()) {
            try {
                NotificationListenerService.requestRebind(new ComponentName(app, NavNotificationService.class));
                AppLog.log(app, "PERM", "已授权但未绑定，主动调用 requestRebind");
                post(cb, true, "通知监听已授权，已请求系统重新绑定，请稍候 2 秒…");
                return;
            } catch (Throwable t) {
                AppLog.log(app, "PERM", "requestRebind 失败: " + t.getMessage());
            }
        }
        run(app, true, cb);
    }

    private static void post(Callback cb, boolean ok, String msg) {
        if (cb == null) return;
        new Handler(Looper.getMainLooper()).post(() -> cb.onResult(ok, msg));
    }

    private static void run(Context ctx, boolean force, Callback cb) {
        if (ctx == null) return;
        if (!force && SystemClock.elapsedRealtime() - lastRun < 60_000) return;
        if (!RUNNING.compareAndSet(false, true)) {
            post(cb, false, "正在执行自动授权，请稍候…");
            return;
        }
        lastRun = SystemClock.elapsedRealtime();
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                boolean missingNl = !isNotificationGranted(app);
                boolean missingAcc = !isAccessibilityGranted(app);
                boolean missingStorage = !isStorageGranted(app);
                if (!missingNl && !missingAcc && !missingStorage) {
                    if (!NavNotificationService.isListenerConnected()) {
                        try {
                            NotificationListenerService.requestRebind(
                                    new ComponentName(app, NavNotificationService.class));
                        } catch (Throwable ignored) {}
                    }
                    post(cb, true, "全部权限已授权（通知监听" + (NavNotificationService.isListenerConnected() ? "已连接" : "重绑中") + "）");
                    return;
                }
                StringBuilder sh = new StringBuilder();
                if (missingNl) {
                    sh.append("cur=$(settings get secure enabled_notification_listeners); ")
                      .append("[ \"$cur\" = \"null\" ] && cur=\"\"; ")
                      .append("case \":$cur:\" in *\":").append(NL_COMP).append(":\"*) ;; *) ")
                      .append("if [ -n \"$cur\" ]; then cur=\"$cur:").append(NL_COMP).append("\"; else cur=\"").append(NL_COMP).append("\"; fi; ")
                      .append("settings put secure enabled_notification_listeners \"$cur\";; esac; ");
                }
                if (missingAcc) {
                    sh.append("cur=$(settings get secure enabled_accessibility_services); ")
                      .append("[ \"$cur\" = \"null\" ] && cur=\"\"; ")
                      .append("case \":$cur:\" in *\":").append(A11Y_COMP).append(":\"*) ;; *) ")
                      .append("if [ -n \"$cur\" ]; then cur=\"$cur:").append(A11Y_COMP).append("\"; else cur=\"").append(A11Y_COMP).append("\"; fi; ")
                      .append("settings put secure enabled_accessibility_services \"$cur\"; ")
                      .append("settings put secure accessibility_enabled 1;; esac; ");
                }
                if (missingStorage) {
                    sh.append("pm grant com.clusterpad android.permission.READ_EXTERNAL_STORAGE 2>/dev/null; ");
                }
                sh.append("echo PERM_DONE");
                AppLog.log(app, "PERM", "权限缺失，尝试本地 ADB 自动补授权");
                String out = LocalAdb.shell(app, sh.toString());
                AppLog.log(app, "PERM", "本地 ADB 授权结果: " + (out == null ? "无连接/未授权" : out.trim()));
                if (out != null && out.contains("PERM_DONE")) {
                    try {
                        NotificationListenerService.requestRebind(
                                new ComponentName(app, NavNotificationService.class));
                    } catch (Throwable ignored) {}
                    post(cb, true, "ADB 自动授权完成，正在重新绑定通知监听…");
                } else {
                    post(cb, false, "车机本地 ADB 未开启(5555/5557)，请在应用管家或设置页手动开启通知监听");
                }
            } catch (Throwable t) {
                AppLog.log(app, "PERM", "自动授权异常: " + t.getMessage());
                post(cb, false, "自动授权异常: " + t.getMessage());
            } finally {
                RUNNING.set(false);
            }
        }, "perm-autogrant").start();
    }
}
