package com.clusterpad;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.concurrent.atomic.AtomicBoolean;

/** One-shot self-grant of notification-listener / accessibility / storage via loopback ADB. */
public final class PermissionAutoGrant {
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile long lastRun = 0;
    private static final String NL_COMP = "com.clusterpad/com.clusterpad.NavNotificationService";
    private static final String A11Y_COMP = "com.clusterpad/com.clusterpad.NavAccessibilityService";

    private PermissionAutoGrant() {}

    public static void ensure(Context ctx) {
        if (ctx == null) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastRun < 60_000 || !RUNNING.compareAndSet(false, true)) return;
        lastRun = now;
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                StringBuilder sh = new StringBuilder();
                String nl = null, acc = null;
                try { nl = Settings.Secure.getString(app.getContentResolver(), "enabled_notification_listeners"); } catch (Throwable ignored) {}
                try { acc = Settings.Secure.getString(app.getContentResolver(), "enabled_accessibility_services"); } catch (Throwable ignored) {}
                boolean missingNl = nl == null || !nl.contains(NL_COMP);
                boolean missingAcc = acc == null || !acc.contains(A11Y_COMP);
                boolean missingStorage = app.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED;
                if (!missingNl && !missingAcc && !missingStorage) {
                    RUNNING.set(false);
                    return;
                }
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
                AppLog.log(app, "PERM", "权限缺失，尝试本地 ADB 自动补授权: " + sh);
                String out = LocalAdb.shell(app, sh.toString());
                AppLog.log(app, "PERM", "本地 ADB 授权结果: " + (out == null ? "无连接/未授权" : out.trim()));
            } catch (Throwable t) {
                AppLog.log(app, "PERM", "自动授权异常: " + t.getMessage());
            } finally {
                RUNNING.set(false);
            }
        }, "perm-autogrant").start();
    }
}
