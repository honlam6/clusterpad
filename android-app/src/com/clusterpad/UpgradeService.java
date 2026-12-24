package com.clusterpad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.text.TextUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Foreground service that validates and streams the firmware to the cluster. */
public class UpgradeService extends Service {
    public static final String ACTION_UPGRADE = "com.clusterpad.action.UPGRADE";
    public static final String ACTION_ROLLBACK = "com.clusterpad.action.ROLLBACK";
    public static final String EXTRA_ZIP = "zip";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_CONFIRMED = "confirmed";
    public static final String KEY_LAST_RESULT = "last_upgrade_result";

    public interface Listener {
        void onServiceProgress(int percent, String msg);
        void onServiceDone(boolean ok, String msg);
    }

    private static volatile Listener listener;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static void setListener(Listener l) { listener = l; }

    private static final String CHANNEL_ID = "clusterpad_upgrade";
    private static final int NOTIF_ID = 1001;
    private NotificationManager nm;
    private PowerManager.WakeLock wakeLock;
    private volatile boolean running = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "仪表固件升级",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("ClusterPad 固件传输进度");
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(int percent, String msg, boolean done) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(done ? "仪表固件升级" : "仪表固件传输中")
                .setContentText(msg == null ? "" : msg)
                .setOnlyAlertOnce(true)
                .setOngoing(!done);
        if (!done) b.setProgress(100, Math.max(0, Math.min(100, percent)), false);
        return b.build();
    }

    private void foreground(int percent, String msg) {
        try {
            startForeground(NOTIF_ID, buildNotification(percent, msg, false));
        } catch (Exception ignored) {
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        final String action = intent.getAction();
        final String zipPath = intent.getStringExtra(EXTRA_ZIP);
        final String mode = intent.getStringExtra(EXTRA_MODE);
        final boolean confirmed = intent.getBooleanExtra(EXTRA_CONFIRMED, false);
        foreground(0, "初始化安全校验…");
        if (running) {
            AppLog.log(this, "UPGRADE", "忽略并发请求: 已有升级任务正在执行");
            MAIN.post(() -> {
                Listener l = listener;
                if (l != null) l.onServiceDone(false, "已有升级任务正在执行");
            });
            return START_NOT_STICKY;
        }
        running = true;
        Protocol.Sender.beginExclusive();
        AppLog.log(this, "UPGRADE", "已暂停自定义协议连接，独占仪表 10003 端口");
        acquireWakeLock();
        new Thread(() -> runTask(action, zipPath, mode, confirmed), "clusterpad-upgrade").start();
        return START_NOT_STICKY;
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClusterPad:upgrade");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(20 * 60 * 1000L);
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
        wakeLock = null;
    }

    private void emitLog(String m) {
        final String msg = m;
        AppLog.log(this, "UPGRADE", msg);
        MAIN.post(() -> {
            Listener l = listener;
            if (l != null) l.onServiceProgress(-1, msg);
        });
        nm.notify(NOTIF_ID, buildNotification(0, msg, false));
    }

    private int lastLoggedPct = -5;

    private void emitProgress(int p) {
        final int pct = p;
        if (pct >= 0 && (pct == 100 || pct - lastLoggedPct >= 5)) {
            lastLoggedPct = pct;
            AppLog.log(this, "UPGRADE", "进度 " + pct + "%");
        }
        MAIN.post(() -> {
            Listener l = listener;
            if (l != null) l.onServiceProgress(pct, null);
        });
        nm.notify(NOTIF_ID, buildNotification(pct, "正在传输 " + pct + "%", false));
    }

    private void runTask(String action, String zipPath, String mode, boolean confirmed) {
        boolean ok = false;
        String resultMsg = "升级失败";
        try {
            File zip = ACTION_ROLLBACK.equals(action) ? BackupManager.backupFile(this) : new File(zipPath == null ? "" : zipPath);
            String expectMode = ACTION_ROLLBACK.equals(action) ? "assets-only" : (mode == null ? "auto" : mode);
            AppLog.log(this, "UPGRADE", "开始任务 action=" + action + " zip=" + zip.getAbsolutePath()
                    + " size=" + zip.length() + " expectMode=" + expectMode + " confirmed=" + confirmed);
            try {
                AppLog.log(this, "UPGRADE", "zip SHA-256=" + BackupManager.sha256(zip)
                        + " backupValid=" + BackupManager.hasValidBackup(this));
            } catch (Exception ignored) {}
            if (ACTION_ROLLBACK.equals(action) && !BackupManager.hasValidBackup(this)) {
                throw new IOException("原厂备份不存在或 SHA-256 校验失败");
            }
            emitLog("执行刷前安全校验…");
            SafetyGuard.Report report = SafetyGuard.inspect(this, zip, expectMode, confirmed);
            for (String line : report.lines) {
                AppLog.log(this, "SAFETY", line);
                emitLog(line);
            }
            if (!report.ok) {
                throw new IOException("安全校验未通过，已拒绝刷写");
            }
            // IMPORTANT: the cluster's 116 install handler is a zip installer
            // (minizip: unzLocateFile "update.bin" + "mcuapp.bin"). Send the zip itself,
            // NOT the extracted update.bin.
            AppLog.log(this, "UPGRADE", "发送升级包 zip 本体 name=" + zip.getName()
                    + " size=" + zip.length());
            SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            String host = sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST);
            int port = sp.getInt(ThemeState.KEY_PORT, Protocol.DEFAULT_PORT);
            String src = sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP);
            emitLog("开始向仪表发送升级包 zip (" + zip.length() + " B)");
            FirmwareUpdater updater = new FirmwareUpdater(host, port, src, new FirmwareUpdater.Listener() {
                @Override public void onLog(String msg) { emitLog(msg); }
                @Override public void onProgress(int percent) { emitProgress(percent); }
            });
            updater.upgrade(zip);
            ok = true;
            resultMsg = "升级包已发送，仪表将解压安装并重启";
            emitLog(resultMsg);
        } catch (Throwable t) {
            resultMsg = "升级失败: " + (t.getMessage() == null ? t.toString() : t.getMessage());
            AppLog.log(this, "UPGRADE", resultMsg);
            if (t instanceof Exception) {
                for (StackTraceElement el : t.getStackTrace()) AppLog.log(this, "UPGRADE", "  at " + el);
            }
            emitLog(resultMsg);
        } finally {
            finish(ok, resultMsg);
        }
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) deleteTree(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private void finish(final boolean ok, final String msg) {
        AppLog.log(this, "UPGRADE", "任务结束 ok=" + ok + " msg=" + msg);
        getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_RESULT, (ok ? "OK: " : "FAIL: ") + msg).apply();
        try { nm.notify(NOTIF_ID, buildNotification(100, msg, true)); } catch (Exception ignored) {}
        Protocol.Sender.endExclusive();
        AppLog.log(this, "UPGRADE", "已恢复自定义协议连接");
        releaseWakeLock();
        running = false;
        MAIN.post(() -> {
            Listener l = listener;
            if (l != null) l.onServiceDone(ok, msg);
        });
        try { stopForeground(true); } catch (Exception ignored) {}
        stopSelf();
    }
}
