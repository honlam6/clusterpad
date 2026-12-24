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

/** Read-only factory firmware backup + SHA-256 verification. */
public class BackupManager {
    private static final String KEY_SHA = "backup_sha256";

    public static File backupFile(Context ctx) {
        return new File(ctx.getFilesDir(), "factory_stock_backup.zip");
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

    /** Save an already-validated zip as the read-only factory backup. */
    public static String saveBackupFromStream(Context ctx, InputStream in) throws Exception {
        File dst = backupFile(ctx);
        File tmp = new File(ctx.getFilesDir(), "factory_backup.tmp");
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        int n;
        try (OutputStream out = new FileOutputStream(tmp)) {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                md.update(buf, 0, n);
            }
        }
        String sha = hex(md.digest());
        if (tmp.length() < 1024) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("备份文件过小");
        }
        if (dst.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dst.setWritable(true);
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
        }
        if (!tmp.renameTo(dst)) throw new IOException("备份写入失败");
        //noinspection ResultOfMethodCallIgnored
        dst.setReadOnly();
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SHA, sha).apply();
        return sha;
    }

    /** Explicitly store the current backup hash (used after test/import). */
    public static void recordBackupHash(Context ctx, String sha) {
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SHA, sha).apply();
    }

    public static String saveBackupFromUpdateBin(Context ctx, File updateBin) throws Exception {
        File tmpZip = new File(ctx.getFilesDir(), "factory_backup.tmp");
        FirmwarePacker.writeUpdateZip(updateBin, ctx.getAssets().open("mcuapp.bin"), tmpZip);
        String sha = sha256(tmpZip);
        File dst = backupFile(ctx);
        if (dst.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dst.setWritable(true);
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
        }
        if (!tmpZip.renameTo(dst)) throw new IOException("备份写入失败");
        //noinspection ResultOfMethodCallIgnored
        dst.setReadOnly();
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SHA, sha).apply();
        return sha;
    }

    public static boolean isStockFirmware(File updateBin) {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(updateBin, "r")) {
            if (raf.length() < SafetyGuard.HOOK_FILE_OFF + 4) return false;
            raf.seek(SafetyGuard.HOOK_FILE_OFF);
            int b0 = raf.read(), b1 = raf.read(), b2 = raf.read(), b3 = raf.read();
            int word = b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
            return word != SafetyGuard.expectedHookWord();
        } catch (Exception e) {
            return false;
        }
    }

    /** Auto-backup stock firmware the first time it is imported. */
    public static boolean autoBackupIfStock(Context ctx, File updateBin) {
        if (hasValidBackup(ctx)) return false;
        if (!isStockFirmware(updateBin)) return false;
        if (SafetyGuard.validateStockUpdateFile(updateBin) != null) return false;
        try {
            saveBackupFromUpdateBin(ctx, updateBin);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
