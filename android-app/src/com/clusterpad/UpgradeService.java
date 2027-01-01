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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Foreground service that stages, verifies, and streams firmware to the cluster.
 *  - Stops live map/video streaming before FOTA to avoid CPU/UDP contention
 *  - Copies external zip to private app-only staging file before SafetyGuard (eliminates TOCTOU)
 *  - Enters Protocol.Sender exclusive mode ONLY after pre-validation passes
 *  - Re-checks vehicle P-gear/speed immediately before 115/1 & 116/1
 *  - Always releases exclusive mode & WakeLock in both finally and onDestroy
 */
public class UpgradeService extends Service {
    public static final String ACTION_UPGRADE = "com.clusterpad.action.UPGRADE";
    public static final String ACTION_ROLLBACK = "com.clusterpad.action.ROLLBACK";
    public static final String EXTRA_ZIP = "zip";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_CONFIRMED = "confirmed";
    public static final String EXTRA_FORCE_OVERRIDE = "force_override";
    public static final String EXTRA_ASSET_REV = "asset_rev";
    public static final String KEY_LAST_RESULT = "last_upgrade_result";

    public static final int STAGE_NONE = 0;
    public static final int STAGE_CHECK = 1;
    public static final int STAGE_UPLOAD = 2;
    public static final int STAGE_VERIFY = 3;
    public static final int STAGE_INSTALL = 4;
    public static final int STAGE_DONE = 5;
    public static final int STAGE_FAIL = -1;

    public interface Listener {
        void onServiceProgress(int percent, String msg);
        void onServiceDone(boolean ok, String msg);
    }

    public interface StageListener {
        void onServiceStage(int stage, int percent, long elapsedMs, String detail);
    }

    private static volatile Listener listener;
    private static volatile StageListener stageListener;
    private static volatile boolean active = false;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static void setListener(Listener l) { listener = l; }
    public static void setStageListener(StageListener l) { stageListener = l; }
    public static boolean isRunning() { return active; }

    private static final String CHANNEL_ID = "clusterpad_upgrade";
    private static final int NOTIF_ID = 1001;
    private NotificationManager nm;
    private PowerManager.WakeLock wakeLock;
    private volatile boolean running = false;
    private volatile boolean exclusiveAcquired = false;
    private volatile FirmwareUpdater activeUpdater;
    private volatile long taskStartMs = 0L;
    private int lastProgress = 0;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "仪表固件升级",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("ClusterPad 固件传输与安装进度");
            nm.createNotificationChannel(ch);
        }
    }

    @Override public void onDestroy() {
        FirmwareUpdater u = activeUpdater;
        if (u != null) u.cancel();
        if (exclusiveAcquired) {
            exclusiveAcquired = false;
            Protocol.Sender.endExclusive();
        }
        releaseWakeLock();
        running = false;
        active = false;
        super.onDestroy();
    }

    private Notification buildNotification(int percent, String msg, boolean done) {
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(done ? "仪表固件升级" : "仪表固件升级中")
                .setContentText(msg == null ? "" : msg)
                .setOnlyAlertOnce(true)
                .setOngoing(!done);
        if (!done) b.setProgress(100, Math.max(0, Math.min(100, percent)), percent >= 85 && percent < 100);
        return b.build();
    }

    private void foreground(int percent, String msg) {
        try {
            startForeground(NOTIF_ID, buildNotification(percent, msg, false));
        } catch (Exception ignored) {}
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
        final boolean forceOverride = intent.getBooleanExtra(EXTRA_FORCE_OVERRIDE, false);
        final int assetRev = intent.getIntExtra(EXTRA_ASSET_REV, -1);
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
        active = true;
        acquireWakeLock();
        new Thread(() -> runTask(action, zipPath, mode, confirmed, forceOverride, assetRev), "clusterpad-upgrade").start();
        return START_NOT_STICKY;
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClusterPad:upgrade");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(25 * 60 * 1000L);
        } catch (Exception ignored) {}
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
        try { nm.notify(NOTIF_ID, buildNotification(lastProgress, msg, false)); } catch (Exception ignored) {}
    }

    private int lastLoggedPct = -5;

    private void emitProgress(int p) {
        final int pct = p;
        lastProgress = Math.max(0, Math.min(100, pct));
        if (pct >= 0 && (pct == 100 || pct - lastLoggedPct >= 5)) {
            lastLoggedPct = pct;
            AppLog.log(this, "UPGRADE", "进度 " + pct + "%");
        }
        MAIN.post(() -> {
            Listener l = listener;
            if (l != null) l.onServiceProgress(pct, null);
        });
        String phase = pct < 70 ? ("正在传输 " + pct + "%")
                : pct < 85 ? ("仪表校验中 " + pct + "%")
                : pct < 100 ? ("仪表安装中（请勿断电）")
                : "安装完成";
        try { nm.notify(NOTIF_ID, buildNotification(pct, phase, false)); } catch (Exception ignored) {}
    }

    private void emitStage(final int stage, final int pct, final String detail) {
        final long elapsed = taskStartMs > 0 ? Math.max(0L, System.currentTimeMillis() - taskStartMs) : 0L;
        MAIN.post(() -> {
            StageListener sl = stageListener;
            if (sl != null) sl.onServiceStage(stage, pct, elapsed, detail);
        });
    }

    private File stagePrivateZip(File src) throws IOException {
        if (src == null || !src.isFile() || src.length() <= 0) {
            throw new IOException("升级包不存在或为空");
        }
        if (src.length() > SafetyGuard.MAX_ZIP_SIZE) {
            throw new IOException("升级包超过大小上限");
        }
        File staged = new File(getFilesDir(), "staged_upgrade_" + System.nanoTime() + ".zip");
        byte[] buf = new byte[65536];
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(staged)) {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        // Restrict to owner read/write only
        //noinspection ResultOfMethodCallIgnored
        staged.setReadable(false, false);
        //noinspection ResultOfMethodCallIgnored
        staged.setReadable(true, true);
        //noinspection ResultOfMethodCallIgnored
        staged.setWritable(false, false);
        //noinspection ResultOfMethodCallIgnored
        staged.setWritable(true, true);
        return staged;
    }

    private void runTask(String action, String zipPath, String mode,
                         boolean confirmed, boolean forceOverride, int assetRev) {
        boolean ok = false;
        String resultMsg = "升级失败";
        File stagedZip = null;
        taskStartMs = System.currentTimeMillis();
        try {
            File srcZip = ACTION_ROLLBACK.equals(action)
                    ? BackupManager.backupFile(this)
                    : new File(zipPath == null ? "" : zipPath);
            String expectMode = ACTION_ROLLBACK.equals(action) ? "assets-only" : (mode == null ? "auto" : mode);
            AppLog.log(this, "UPGRADE", "开始任务 action=" + action + " src=" + srcZip.getAbsolutePath()
                    + " expectMode=" + expectMode + " confirmed=" + confirmed + " forceOverride=" + forceOverride);

            if (ACTION_ROLLBACK.equals(action) && !BackupManager.hasValidBackup(this)) {
                throw new IOException("原厂备份不存在或 SHA-256 校验失败");
            }

            // Stage into app-private directory BEFORE SafetyGuard to eliminate TOCTOU swaps
            emitStage(STAGE_CHECK, 0, "暂存升级包并执行安全体检…");
            emitLog("复制升级包至私有安全暂存区…");
            stagedZip = stagePrivateZip(srcZip);
            final String stagedSha = BackupManager.sha256(stagedZip);
            AppLog.log(this, "UPGRADE", "私有暂存 zip SHA-256=" + stagedSha + " size=" + stagedZip.length());

            emitLog("执行刷前安全校验…");
            SafetyGuard.Report report = SafetyGuard.inspect(this, stagedZip, expectMode, confirmed, forceOverride);
            for (String line : report.lines) {
                AppLog.log(this, "SAFETY", line);
                emitLog(line);
            }
            if (!report.ok) {
                throw new IOException("安全校验未通过，已拒绝刷写");
            }
            if (report.forceOverrideApplied) {
                emitLog("⚠ 用户已二次确认「坚持刷入」，继续传输（若失败请用 FAT32 U 盘官方回滚）");
            }

            // Stop live map/video streaming BEFORE FOTA so UDP 10005 & capture threads are silent
            if (StreamingController.isRunning()) {
                emitLog("已自动停止实时地图推流，避免刷写干扰");
                StreamingController.stop(this);
            }

            // Re-verify staged zip hash immediately before exclusive transfer
            if (!stagedSha.equalsIgnoreCase(BackupManager.sha256(stagedZip))) {
                throw new IOException("暂存升级包完整性变化，已中止");
            }

            // Acquire exclusive 10003 access ONLY after every safety gate passed
            Protocol.Sender.beginExclusive();
            exclusiveAcquired = true;
            AppLog.log(this, "UPGRADE", "已暂停自定义协议连接，独占仪表 10003 端口");

            SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            String host = sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST);
            int port = sp.getInt(ThemeState.KEY_PORT, Protocol.DEFAULT_PORT);
            String src = sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP);
            emitLog("开始向仪表发送升级包 zip (" + stagedZip.length() + " B)");
            emitStage(STAGE_UPLOAD, 0, "连接仪表准备上传…");

            FirmwareUpdater updater = new FirmwareUpdater(host, port, src, new FirmwareUpdater.Listener() {
                @Override public void onLog(String msg) { emitLog(msg); }
                @Override public void onProgress(int percent) { emitProgress(percent); }
            });
            updater.setStageListener((st, pct, detail) -> {
                int mapped;
                switch (st) {
                    case CONNECT:
                    case UPLOAD: mapped = STAGE_UPLOAD; break;
                    case FINALIZE:
                    case VERIFY:
                    case PRECHECK: mapped = STAGE_VERIFY; break;
                    case INSTALL: mapped = STAGE_INSTALL; break;
                    case DONE: mapped = STAGE_DONE; break;
                    default: mapped = STAGE_NONE; break;
                }
                emitStage(mapped, pct, detail);
            });
            updater.setPreInstallCheck(() -> {
                VehicleState.Result vr = VehicleState.check(this);
                if (vr.state == VehicleState.State.UNSAFE) {
                    throw new IOException("安装前复查车辆状态不安全: " + vr.message);
                }
            });
            activeUpdater = updater;
            updater.upgrade(stagedZip);
            if (!updater.getLast112Hex().isEmpty()) {
                VehicleIdentity.save112Response(this, updater.getLast112Hex(), updater.getLast112Ascii());
            }
            if (assetRev >= 0 && !ACTION_ROLLBACK.equals(action)) {
                AssetOptions.markFlashed(this, assetRev);
            }
            ok = true;
            resultMsg = "仪表已确认固件安装完成！";
            emitStage(STAGE_DONE, 100, resultMsg);
            emitLog(resultMsg);
        } catch (Throwable t) {
            resultMsg = "升级失败: " + (t.getMessage() == null ? t.toString() : t.getMessage());
            if (t instanceof FirmwareUpdater.DeviceException) {
                FirmwareUpdater.DeviceException de = (FirmwareUpdater.DeviceException) t;
                String reason = FirmwareUpdater.describeErrorCode(de.errorCode);
                resultMsg += " · 仪表拒绝码=" + de.errorCode + "（cmd=" + activeUpdaterCmd()
                        + "/" + activeUpdaterSub() + "：" + reason
                        + "）· 请确认 P 档/手刹/供电稳定后重试；若持续失败可用 FAT32 U 盘官方回滚包恢复原厂再刷";
                AppLog.log(this, "UPGRADE", "deviceReject errorCode=" + de.errorCode
                        + " cmd=" + activeUpdaterCmd() + " sub=" + activeUpdaterSub()
                        + " reason=" + reason
                        + " raw=" + activeUpdaterRaw());
            }
            AppLog.log(this, "UPGRADE", resultMsg);
            if (t instanceof Exception) {
                for (StackTraceElement el : t.getStackTrace()) AppLog.log(this, "UPGRADE", "  at " + el);
            }
            emitStage(STAGE_FAIL, lastProgress, resultMsg);
            emitLog(resultMsg);
        } finally {
            activeUpdater = null;
            if (stagedZip != null) {
                //noinspection ResultOfMethodCallIgnored
                stagedZip.delete();
            }
            finish(ok, resultMsg);
        }
    }

    private int activeUpdaterCmd() { FirmwareUpdater u = activeUpdater; return u == null ? -1 : u.getLastRejectCmd(); }
    private int activeUpdaterSub() { FirmwareUpdater u = activeUpdater; return u == null ? -1 : u.getLastRejectSub(); }
    private String activeUpdaterRaw() { FirmwareUpdater u = activeUpdater; return u == null ? "" : u.getLastResponseHex(); }

    private void finish(final boolean ok, final String msg) {
        AppLog.log(this, "UPGRADE", "任务结束 ok=" + ok + " msg=" + msg);
        getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_RESULT, (ok ? "OK: " : "FAIL: ") + msg).apply();
        try { nm.notify(NOTIF_ID, buildNotification(ok ? 100 : lastProgress, msg, true)); } catch (Exception ignored) {}
        if (exclusiveAcquired) {
            exclusiveAcquired = false;
            Protocol.Sender.endExclusive();
            AppLog.log(this, "UPGRADE", "已恢复自定义协议连接");
        }
        releaseWakeLock();
        running = false;
        active = false;
        MAIN.post(() -> {
            Listener l = listener;
            if (l != null) l.onServiceDone(ok, msg);
        });
        try { stopForeground(true); } catch (Exception ignored) {}
        stopSelf();
    }
}
