package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;

/**
 * Factory stock firmware backup + SHA-256 verification.
 * Explicitly distinguishes bundled reference stock image vs user-imported OEM zip,
 * and replaces files atomically via AtomicFiles.moveReplace (never deletes prior backup first).
 */
public class BackupManager {
    private static final String KEY_SHA = "backup_sha256";
    private static final String KEY_ORIGIN = "backup_origin";
    public static final String ORIGIN_BUNDLED = "bundled_ref";
    public static final String ORIGIN_USER_ZIP = "user_imported_zip";
    public static final String ORIGIN_LOCAL_OTADATA = "local_otadata";
    public static final String ORIGIN_CLOUD_DOWNLOAD = "cloud_rollback";

    public static File backupFile(Context ctx) {
        return new File(ctx.getFilesDir(), "factory_stock_backup.zip");
    }

    public static String originLabel(Context ctx) {
        String o = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ORIGIN, ORIGIN_BUNDLED);
        if (ORIGIN_USER_ZIP.equals(o)) return "用户导入官方原厂包";
        if (ORIGIN_LOCAL_OTADATA.equals(o)) return "本车 /otadata 原厂包";
        if (ORIGIN_CLOUD_DOWNLOAD.equals(o)) return "云端校验原厂回滚包";
        return "参考原厂镜像";
    }

    public static boolean hasValidBackup(Context ctx) {
        File f = backupFile(ctx);
        if (!f.isFile() || f.length() <= 0) return false;
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        String want = sp.getString(KEY_SHA, "");
        if (want == null || want.isEmpty()) return false;
        try {
            return want.equalsIgnoreCase(sha256(f));
        } catch (Exception e) {
            return false;
        }
    }

    public static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** Save an already-validated OEM zip stream atomically as the factory backup. */
    public static String saveBackupFromStream(Context ctx, InputStream in) throws Exception {
        return saveBackupFromStream(ctx, in, ORIGIN_USER_ZIP);
    }

    public static String saveBackupFromStream(Context ctx, InputStream in, String origin) throws Exception {
        File dst = backupFile(ctx);
        File tmp = AtomicFiles.createSiblingTemp(dst, "factory_backup");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            try (OutputStream out = new FileOutputStream(tmp)) {
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                }
            }
            if (tmp.length() < 1024) throw new IOException("备份文件过小");
            String err = SafetyGuard.validateStockZip(ctx, tmp);
            if (err != null) throw new IOException("非有效原厂备份包: " + err);
            String sha = hex(md.digest());
            AtomicFiles.moveReplace(tmp, dst);
            //noinspection ResultOfMethodCallIgnored
            dst.setReadOnly();
            ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_SHA, sha)
                    .putString(KEY_ORIGIN, origin == null ? ORIGIN_USER_ZIP : origin)
                    .apply();
            return sha;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
    }

    /** Explicitly store the current backup hash (used after test/import). */
    public static void recordBackupHash(Context ctx, String sha) {
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SHA, sha).apply();
    }

    /**
     * Package a verified stock update.bin together with the matching bundled mcuapp.bin.
     * Refuses any update.bin whose code region SHA-256 does not match our verified stock manifest,
     * preventing mismatched AP + MCU combinations!
     */
    public static String saveBackupFromUpdateBin(Context ctx, File updateBin) throws Exception {
        return saveBackupFromUpdateBin(ctx, updateBin, ORIGIN_BUNDLED);
    }

    public static String saveBackupFromUpdateBin(Context ctx, File updateBin, String origin) throws Exception {
        String err = SafetyGuard.validateStockUpdateFile(ctx, updateBin);
        if (err != null) {
            throw new IOException("拒绝配对未知版本的 update.bin 与内置 mcuapp.bin: " + err);
        }
        File dst = backupFile(ctx);
        File tmpZip = AtomicFiles.createSiblingTemp(dst, "factory_backup_zip");
        try {
            FirmwarePacker.writeUpdateZip(updateBin, ctx.getAssets().open("mcuapp.bin"), tmpZip);
            String sha = sha256(tmpZip);
            AtomicFiles.moveReplace(tmpZip, dst);
            //noinspection ResultOfMethodCallIgnored
            dst.setReadOnly();
            ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_SHA, sha)
                    .putString(KEY_ORIGIN, origin == null ? ORIGIN_BUNDLED : origin)
                    .apply();
            return sha;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            tmpZip.delete();
            throw e;
        }
    }

    public static boolean isStockFirmware(Context ctx, File updateBin) {
        return SafetyGuard.validateStockUpdateFile(ctx, updateBin) == null;
    }

    /** Auto-backup verified stock firmware the first time it is imported. */
    public static boolean autoBackupIfStock(Context ctx, File updateBin) {
        if (hasValidBackup(ctx)) return false;
        if (SafetyGuard.validateStockUpdateFile(ctx, updateBin) != null) return false;
        try {
            saveBackupFromUpdateBin(ctx, updateBin, ORIGIN_BUNDLED);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
