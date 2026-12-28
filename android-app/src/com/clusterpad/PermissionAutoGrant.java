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

    public static boolean isWriteSecureGranted(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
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

    /** Human-readable status for the accessibility navigation reader. */
    public static String accessibilityStatusLabel(Context ctx) {
        if (NavAccessibilityService.isServiceConnected()) return "已连接";
        if (isAccessibilityGranted(ctx)) return "已授权·待连接";
        return "未授权";
    }

    /**
     * Toggle the accessibility component off then on in Secure settings to force
     * AccessibilityManagerService to rebind the service. Requires WRITE_SECURE_SETTINGS
     * (granted once via ADB/su); returns true if the settings write succeeded.
     */
    public static boolean tryRebindAccessibility(Context ctx) {
        if (ctx == null || !isAccessibilityGranted(ctx)) return false;
        try {
            android.content.ContentResolver cr = ctx.getContentResolver();
            String acc = Settings.Secure.getString(cr, "enabled_accessibility_services");
            if (acc == null || acc.isEmpty()) return false;
            String stripped = acc.replace(A11Y_COMP, "");
            while (stripped.contains("::")) stripped = stripped.replace("::", ":");
            if (stripped.startsWith(":")) stripped = stripped.substring(1);
            if (stripped.endsWith(":")) stripped = stripped.substring(0, stripped.length() - 1);
            Settings.Secure.putString(cr, "enabled_accessibility_services", stripped);
            Settings.Secure.putString(cr, "enabled_accessibility_services", acc);
            Settings.Secure.putInt(cr, "accessibility_enabled", 1);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** One-line ADB command users can paste in any PC/phone ADB tool to grant ALL permissions permanently. */
    public static String adbGrantOneLiner() {
        return "adb shell \"" + buildFullGrantShell() + "\"";
    }

    private static String buildFullGrantShell() {
        return "pm grant com.clusterpad android.permission.WRITE_SECURE_SETTINGS 2>/dev/null; "
                + "pm grant com.clusterpad android.permission.READ_EXTERNAL_STORAGE 2>/dev/null; "
                + "pm grant com.clusterpad android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null; "
                + "pm grant com.clusterpad android.car.permission.CAR_SPEED 2>/dev/null; "
                + "appops set com.clusterpad SYSTEM_ALERT_WINDOW allow 2>/dev/null; "
                + "appops set com.clusterpad PROJECT_MEDIA allow 2>/dev/null; "
                + "dumpsys deviceidle whitelist +com.clusterpad 2>/dev/null; "
                + "cmd notification allow_listener " + NL_COMP + " 2>/dev/null; "
                + "cur=$(settings get secure enabled_notification_listeners); "
                + "[ \"$cur\" = \"null\" ] && cur=\"\"; "
                + "case \":$cur:\" in *:" + NL_COMP + ":*) ;; *) "
                + "if [ -n \"$cur\" ]; then cur=\"$cur:" + NL_COMP + "\"; else cur=\"" + NL_COMP + "\"; fi; "
                + "settings put secure enabled_notification_listeners \"$cur\";; esac; "
                + "acc=$(settings get secure enabled_accessibility_services); "
                + "[ \"$acc\" = \"null\" ] && acc=\"\"; "
                + "case \":$acc:\" in *:" + A11Y_COMP + ":*) ;; *) "
                + "if [ -n \"$acc\" ]; then acc=\"$acc:" + A11Y_COMP + "\"; else acc=\"" + A11Y_COMP + "\"; fi; "
                + "settings put secure enabled_accessibility_services \"$acc\";; esac; "
                + "settings put secure accessibility_enabled 1; "
                + "echo PERM_DONE";
    }

    private static boolean tryDirectSecureWrite(Context app, boolean missingNl, boolean missingAcc) {
        if (!isWriteSecureGranted(app)) return false;
        try {
            android.content.ContentResolver cr = app.getContentResolver();
            if (missingNl) {
                String cur = Settings.Secure.getString(cr, "enabled_notification_listeners");
                if (cur == null || "null".equals(cur)) cur = "";
                if (!cur.contains(NL_COMP)) {
                    String next = cur.isEmpty() ? NL_COMP : (cur + ":" + NL_COMP);
                    Settings.Secure.putString(cr, "enabled_notification_listeners", next);
                }
            }
            if (missingAcc) {
                String acc = Settings.Secure.getString(cr, "enabled_accessibility_services");
                if (acc == null || "null".equals(acc)) acc = "";
                if (!acc.contains(A11Y_COMP)) {
                    String next = acc.isEmpty() ? A11Y_COMP : (acc + ":" + A11Y_COMP);
                    Settings.Secure.putString(cr, "enabled_accessibility_services", next);
                }
                Settings.Secure.putInt(cr, "accessibility_enabled", 1);
            }
            return isNotificationGranted(app) && isAccessibilityGranted(app);
        } catch (Throwable t) {
            AppLog.log(app, "PERM", "直接写 Secure 设置失败: " + t.getMessage());
            return false;
        }
    }

    private static String trySuShell(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.io.InputStream in = p.getInputStream();
            byte[] buf = new byte[512];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            p.waitFor();
            String s = bos.toString("UTF-8");
            return s.contains("PERM_DONE") ? s : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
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
        return "系统屏蔽了设置页，请使用「复制 ADB 全权命令」一键授权";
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
        if (isNotificationGranted(app) && !NavNotificationService.isListenerConnected()) {
            try {
                NotificationListenerService.requestRebind(new ComponentName(app, NavNotificationService.class));
                AppLog.log(app, "PERM", "已授权但未绑定，主动调用 requestRebind");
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
                boolean missingSecure = !isWriteSecureGranted(app);
                if (!missingNl && !missingAcc && !missingStorage && !missingSecure) {
                    if (!NavNotificationService.isListenerConnected()) {
                        try {
                            NotificationListenerService.requestRebind(
                                    new ComponentName(app, NavNotificationService.class));
                        } catch (Throwable ignored) {}
                    }
                    post(cb, true, "全部权限已授权（通知:" + notificationStatusLabel(app)
                            + " · 无障碍:" + accessibilityStatusLabel(app) + "）");
                    return;
                }

                // Tier 1: Direct Settings.Secure write if WRITE_SECURE_SETTINGS was granted once
                if ((missingNl || missingAcc) && tryDirectSecureWrite(app, missingNl, missingAcc)) {
                    AppLog.log(app, "PERM", "通过 WRITE_SECURE_SETTINGS 直接自愈通知监听+无障碍成功");
                    try {
                        NotificationListenerService.requestRebind(
                                new ComponentName(app, NavNotificationService.class));
                    } catch (Throwable ignored) {}
                    post(cb, true, "已通过永久安全权限自动开启通知监听+无障碍！");
                    return;
                }

                String sh = buildFullGrantShell();

                // Tier 2: Root su fallback
                String suOut = trySuShell(sh);
                if (suOut != null) {
                    AppLog.log(app, "PERM", "通过 su 暴力授权全部权限成功");
                    try {
                        NotificationListenerService.requestRebind(
                                new ComponentName(app, NavNotificationService.class));
                    } catch (Throwable ignored) {}
                    post(cb, true, "已通过 root(su) 一键开启通知+无障碍+全部权限！");
                    return;
                }

                // Tier 3: Fixed loopback ADB (127.0.0.1:service.adb.tcp.port / 5555 / 5557 / 5556 / 5558)
                AppLog.log(app, "PERM", "权限状态(missing: nl=" + missingNl + " acc=" + missingAcc
                        + " storage=" + missingStorage + " sec=" + missingSecure + ")，尝试本地 ADB 暴力授权");
                String out = LocalAdb.shell(app, sh);
                AppLog.log(app, "PERM", "本地 ADB 授权结果(" + LocalAdb.getLastDetail() + "): "
                        + (out == null ? "失败" : out.trim()));
                if (out != null && out.contains("PERM_DONE")) {
                    try {
                        NotificationListenerService.requestRebind(
                                new ComponentName(app, NavNotificationService.class));
                    } catch (Throwable ignored) {}
                    post(cb, true, "本地 ADB 一键授权完成（含通知监听+无障碍+永久自愈权限）！");
                } else {
                    post(cb, false, "本地 TCP ADB 未开启(" + LocalAdb.getLastDetail()
                            + ")；请点「复制 ADB 全权命令」用外部 ADB 执行一次即可永久自愈");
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
