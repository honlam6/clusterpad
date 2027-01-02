package com.clusterpad;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * v6.2 slim-APK firmware provisioning:
 *  - v5.0 flash package is cached at files/fw_cache/cluster_ICsystem_v5.zip and downloaded on
 *    demand (Gitee Release -> Cloudflare Worker -> GitHub mirrors) with mandatory SHA-256 +
 *    SafetyGuard verification; local cache is re-validated before every use.
 *  - Factory stock rollback backup is provisioned from a local /otadata stock package (or
 *    previously cached rollback zip) when available, otherwise downloaded on demand
 *    (udisk_rollback_V1.13.zip) and validated the same way.
 *  - No 15-20MB firmware binaries are bundled inside the APK anymore.
 */
public final class FirmwareRepository {
    public static final String V5_ZIP = "cluster_ICsystem_v5.zip";
    public static final String ROLLBACK_ZIP = "udisk_rollback_V1.13.zip";
    public static final String SUMS_NAME = "SHA256SUMS.txt";
    private static final long MAX_ASSET_BYTES = 64L * 1024 * 1024;

    public interface Progress {
        void onProgress(int pct, String msg);
    }

    private FirmwareRepository() {}

    public static File cacheDir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "fw_cache");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File v5ZipFile(Context ctx) {
        return new File(cacheDir(ctx), V5_ZIP);
    }

    public static File rollbackZipFile(Context ctx) {
        return new File(cacheDir(ctx), ROLLBACK_ZIP);
    }

    public static void clearCache(Context ctx) {
        File d = cacheDir(ctx);
        File[] cs = d.listFiles();
        if (cs != null) for (File c : cs) {
            //noinspection ResultOfMethodCallIgnored
            if (c.isFile()) c.delete();
        }
    }

    private static void emit(Progress cb, int pct, String msg) {
        if (cb != null) {
            try { cb.onProgress(Math.max(0, Math.min(100, pct)), msg); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------ pure helpers (host-testable)
    public static boolean verifySha256(File f, String expectedHex) {
        if (f == null || !f.isFile() || expectedHex == null || expectedHex.trim().isEmpty()) return false;
        try {
            return expectedHex.trim().equalsIgnoreCase(BackupManager.sha256(f));
        } catch (Exception e) {
            return false;
        }
    }

    public static String expectedSha(String sumsContent, String fileName) {
        return UpdateChecker.parseSha256Sums(sumsContent, fileName);
    }

    public static boolean isV5IntegrityOk(SafetyGuard.Report r) {
        return r != null && r.structureOk && r.crcOk && r.boundaryOk && r.modeOk
                && "v5".equals(r.detectedMode) && "HV10260P".equals(r.pkgHwid);
    }

    public static boolean isStockIntegrityOk(SafetyGuard.Report r) {
        return r != null && r.structureOk && r.crcOk && r.boundaryOk && r.modeOk
                && "assets-only".equals(r.detectedMode) && "HV10260P".equals(r.pkgHwid);
    }

    public static String integrityFailSummary(SafetyGuard.Report r) {
        if (r == null) return "未知错误";
        StringBuilder sb = new StringBuilder();
        for (String line : r.lines) {
            if (line.contains("FAIL") || line.contains("不匹配") || line.contains("异常")) {
                if (sb.length() > 0) sb.append("；");
                sb.append(line);
            }
        }
        if (sb.length() == 0) {
            sb.append("detected=").append(r.detectedMode)
                    .append(" structure=").append(r.structureOk)
                    .append(" crc=").append(r.crcOk)
                    .append(" boundary=").append(r.boundaryOk)
                    .append(" mode=").append(r.modeOk);
        }
        return sb.toString();
    }

    /** True when the zip is a U-disk rollback package containing update/instrument.zip. */
    public static boolean isRollbackPackage(File zip) {
        if (zip == null || !zip.isFile()) return false;
        try (ZipFile zf = new ZipFile(zip)) {
            return findInstrumentZipEntry(zf) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String findInstrumentZipEntry(ZipFile zf) {
        if (zf == null) return null;
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e == null || e.isDirectory()) continue;
            String nm = e.getName();
            if (nm != null && nm.toLowerCase(Locale.ROOT).endsWith("instrument.zip")) return nm;
        }
        return null;
    }

    public static boolean extractEntry(File zip, String entryName, File dst) {
        if (zip == null || !zip.isFile() || entryName == null || dst == null) return false;
        try (ZipFile zf = new ZipFile(zip)) {
            ZipEntry e = zf.getEntry(entryName);
            if (e == null || e.isDirectory() || e.getSize() > MAX_ASSET_BYTES) return false;
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            byte[] buf = new byte[65536];
            long total = 0;
            try (InputStream in = zf.getInputStream(e); FileOutputStream out = new FileOutputStream(dst)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_ASSET_BYTES) return false;
                    out.write(buf, 0, n);
                }
            }
            return dst.isFile() && dst.length() > 64;
        } catch (Throwable t) {
            return false;
        }
    }

    public static File extractInstrumentZipFromRollback(File rollbackZip, File tmpDir) {
        if (rollbackZip == null || !rollbackZip.isFile()) return null;
        try (ZipFile zf = new ZipFile(rollbackZip)) {
            String entry = findInstrumentZipEntry(zf);
            if (entry == null) return null;
            File tmp = new File(tmpDir, "stock_instrument_" + System.nanoTime() + ".zip");
            if (!extractEntry(rollbackZip, entry, tmp)) return null;
            return tmp;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ v5 flash package
    public static boolean isV5CachedValid(Context ctx) {
        File f = v5ZipFile(ctx);
        if (!f.isFile() || f.length() < 1024) return false;
        try {
            SafetyGuard.Report r = SafetyGuard.inspect(ctx, f, "v5", false, false);
            return isV5IntegrityOk(r);
        } catch (Throwable t) {
            return false;
        }
    }

    public static File ensureV5Zip(Context ctx, Progress cb) throws Exception {
        File dst = v5ZipFile(ctx);
        if (isV5CachedValid(ctx)) {
            emit(cb, 100, "已命中本地缓存 v5.0 固件（SHA/CRC/代码哈希校验通过）✓");
            AppLog.log(ctx, "FW", "使用本地缓存 v5 固件: " + dst.getAbsolutePath());
            return dst;
        }
        emit(cb, 2, "本地无 v5.0 固件缓存，正在从云端按需下载 " + V5_ZIP + " (约 11MB)…");
        downloadReleaseAsset(ctx, V5_ZIP, dst, (pct, msg) ->
                emit(cb, 2 + Math.min(90, pct * 90 / 100), msg));
        emit(cb, 94, "下载完成，正在执行完整 SHA-256 + SafetyGuard 体检…");
        SafetyGuard.Report r = SafetyGuard.inspect(ctx, dst, "v5", false, false);
        if (!isV5IntegrityOk(r)) {
            String why = integrityFailSummary(r);
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            throw new IOException("v5 固件安全体检未通过: " + why);
        }
        emit(cb, 100, "v5.0 固件已下载并通过 SHA-256 + SafetyGuard 体检 ✓");
        return dst;
    }

    // ------------------------------------------------------------ stock rollback backup
    public static boolean ensureStockBackup(Context ctx, Progress cb) throws Exception {
        if (BackupManager.hasValidBackup(ctx)) {
            emit(cb, 100, "原厂回滚备份已就绪 ✓");
            return true;
        }
        emit(cb, 3, "查找本车 /otadata 与本地原厂回滚包…");
        if (tryProvisionStockBackupFromLocal(ctx, cb)) {
            emit(cb, 100, "已复用本地原厂包并建立回滚备份 ✓");
            return true;
        }
        File cache = rollbackZipFile(ctx);
        if (cache.isFile() && cache.length() > 1024) {
            emit(cb, 40, "校验已缓存的原厂回滚包…");
            if (tryProvisionStockBackupFromFile(ctx, cache, BackupManager.ORIGIN_CLOUD_DOWNLOAD)) {
                emit(cb, 100, "已复用缓存原厂回滚包并建立备份 ✓");
                return true;
            }
            //noinspection ResultOfMethodCallIgnored
            cache.delete();
        }
        emit(cb, 5, "本地无原厂回滚包，正在从云端按需下载 " + ROLLBACK_ZIP + " (约 11MB)…");
        downloadReleaseAsset(ctx, ROLLBACK_ZIP, cache, (pct, msg) ->
                emit(cb, 5 + Math.min(75, pct * 75 / 100), msg));
        emit(cb, 85, "解压并校验原厂镜像 (SafetyGuard)…");
        if (!tryProvisionStockBackupFromFile(ctx, cache, BackupManager.ORIGIN_CLOUD_DOWNLOAD)) {
            //noinspection ResultOfMethodCallIgnored
            cache.delete();
            throw new IOException("云端原厂回滚包校验未通过，请改用「导入原厂备份」手动选择官方回滚包");
        }
        emit(cb, 100, "云端原厂回滚包已通过校验并建立备份 ✓");
        return true;
    }

    /** Pure helper: filter mount roots under /storage, /mnt/media_rw, /mnt/usb* (skip emulated/self). */
    public static List<File> collectUsbRoots(File[] storageChildren, File[] mediaRwChildren, File[] mntChildren) {
        List<File> out = new ArrayList<>();
        if (storageChildren != null) {
            for (File d : storageChildren) {
                if (d == null || !d.isDirectory() || !d.canRead()) continue;
                String nm = d.getName();
                if ("emulated".equals(nm) || "self".equals(nm)) continue;
                out.add(d);
            }
        }
        if (mediaRwChildren != null) {
            for (File d : mediaRwChildren) {
                if (d == null || !d.isDirectory() || !d.canRead()) continue;
                out.add(d);
            }
        }
        if (mntChildren != null) {
            for (File d : mntChildren) {
                if (d == null || !d.isDirectory() || !d.canRead()) continue;
                String low = d.getName().toLowerCase(Locale.ROOT);
                if (low.startsWith("usb") || low.startsWith("udisk")) out.add(d);
            }
        }
        return out;
    }

    /** Enumerate currently readable mounted USB flash drives on Android 9 head units. */
    public static List<File> listMountedUsbRoots() {
        return collectUsbRoots(
                safeListFiles(new File("/storage")),
                safeListFiles(new File("/mnt/media_rw")),
                safeListFiles(new File("/mnt")));
    }

    private static File[] safeListFiles(File dir) {
        try { return dir != null && dir.isDirectory() ? dir.listFiles() : null; }
        catch (Throwable ignored) { return null; }
    }

    /** Pure helper: build prioritized local scan directories including mounted USB roots + update/ subdirs. */
    public static List<String> buildLocalScanDirs(List<File> usbRoots) {
        List<String> dirs = new ArrayList<>();
        String[] base = {
                "/otadata", "/data/otadata", "/cache", "/cache/recovery",
                "/data/ota_package", "/data/fota", "/data/update",
                "/sdcard/update", "/sdcard/Download", "/sdcard/Download/update",
                "/sdcard/OTA", "/sdcard/ota", "/sdcard/ClusterPad", "/sdcard/ClusterPad/update",
                "/storage/emulated/0/update", "/storage/emulated/0/Download",
                "/storage/emulated/0/Download/update", "/storage/emulated/0/ClusterPad",
                "/storage/emulated/0/ClusterPad/update"
        };
        for (String b : base) dirs.add(b);
        if (usbRoots != null) {
            for (File root : usbRoots) {
                if (root == null) continue;
                String p = root.getAbsolutePath();
                if (!dirs.contains(p)) dirs.add(p);
                String up = p + "/update";
                if (!dirs.contains(up)) dirs.add(up);
            }
        }
        return dirs;
    }

    /** Pure helper: parse full paths from `ls -1d` output, prepending fallbackDir only if needed. */
    public static List<String> parseOtadataPaths(String lsOutput) {
        List<String> out = new ArrayList<>();
        if (lsOutput == null) return out;
        for (String line : lsOutput.split("\\r?\\n")) {
            String path = line.trim();
            if (path.isEmpty() || path.contains(" ")) continue;
            if (!path.startsWith("/otadata/") && !path.startsWith("/data/otadata/")) continue;
            if (!out.contains(path)) out.add(path);
        }
        return out;
    }

    /** Pure helper: prioritize instrument.zip / rollback / md5-named files ahead of arbitrary zips. */
    private static int candidatePriority(String lowName) {
        if (lowName.equals("instrument.zip")) return 0;
        if (lowName.contains("rollback")) return 1;
        if (lowName.matches("[0-9a-f]{32}")) return 2;
        if (lowName.equals("update.bin")) return 3;
        return 4;
    }

    private static String sniffMagic(File f) {
        byte[] m = new byte[4];
        try (FileInputStream in = new FileInputStream(f)) {
            if (in.read(m) < 4) return "";
        } catch (Throwable t) {
            return "";
        }
        if (m[0] == 'P' && m[1] == 'K') return "ZIP";
        if (m[0] == 'U' && m[1] == 'P' && m[2] == 'D' && m[3] == 'F') return "UPDF";
        return "";
    }

    public static boolean tryProvisionStockBackupFromLocal(Context ctx, Progress cb) {
        if (ctx == null) return false;
        // 1. Previously cached rollback package
        File cached = rollbackZipFile(ctx);
        if (cached.isFile() && tryProvisionStockBackupFromFile(ctx, cached, BackupManager.ORIGIN_CLOUD_DOWNLOAD)) {
            return true;
        }
        // 2. Directly readable OTA / download / USB directories (prefer /otadata and update/)
        List<String> dirs = buildLocalScanDirs(listMountedUsbRoots());
        for (String dir : dirs) {
            File[] list = safeListFiles(new File(dir));
            if (list == null) continue;
            List<File> cands = new ArrayList<>();
            for (File f : list) {
                if (f == null || !f.isFile()) continue;
                String low = f.getName().toLowerCase(Locale.ROOT);
                boolean cand = low.endsWith(".zip") || low.endsWith(".bin") || low.matches("[0-9a-f]{32}");
                if (!cand) continue;
                long len = f.length();
                if (len < 1024 || len > MAX_ASSET_BYTES) continue;
                cands.add(f);
            }
            java.util.Collections.sort(cands, (a, b) -> Integer.compare(
                    candidatePriority(a.getName().toLowerCase(Locale.ROOT)),
                    candidatePriority(b.getName().toLowerCase(Locale.ROOT))));
            int tried = 0;
            for (File f : cands) {
                if (tried >= 32) break;
                tried++;
                if (tryProvisionStockBackupFromFile(ctx, f, BackupManager.ORIGIN_LOCAL_OTADATA)) return true;
            }
        }
        // 3. LocalAdb fallback for root-only /otadata directories (`ls -1d` prints full paths!)
        try {
            String out = LocalAdb.shell(ctx, "ls -1d /otadata/* /data/otadata/* 2>/dev/null | head -n 12");
            for (String path : parseOtadataPaths(out)) {
                byte[] data = LocalAdb.shellBinary(ctx, "cat '" + path + "'", 40 * 1024 * 1024);
                if (data == null || data.length < 1024) continue;
                File tmp = new File(ctx.getCacheDir(), "ota_stock_" + System.nanoTime() + ".tmp");
                try {
                    try (FileOutputStream fos = new FileOutputStream(tmp)) { fos.write(data); }
                    if (tryProvisionStockBackupFromFile(ctx, tmp, BackupManager.ORIGIN_LOCAL_OTADATA)) return true;
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean tryProvisionStockBackupFromFile(Context ctx, File f, String origin) {
        if (ctx == null || f == null || !f.isFile() || f.length() < 1024) return false;
        try {
            String magic = sniffMagic(f);
            if ("UPDF".equals(magic)) {
                if (SafetyGuard.validateStockUpdateFile(ctx, f) != null) return false;
                BackupManager.saveBackupFromUpdateBin(ctx, f, origin);
                AppLog.log(ctx, "FW", "已复用本地原厂 update.bin 建立回滚备份 (" + f.getAbsolutePath() + ")");
                return true;
            }
            if (!"ZIP".equals(magic)) return false;
            if (!isRollbackPackage(f)) {
                if (SafetyGuard.validateStockZip(ctx, f) != null) return false;
                try (InputStream in = new FileInputStream(f)) {
                    BackupManager.saveBackupFromStream(ctx, in, origin);
                }
                AppLog.log(ctx, "FW", "已复用本地原厂回滚包建立备份 (" + f.getAbsolutePath() + ")");
                return true;
            }
            File tmp = extractInstrumentZipFromRollback(f, ctx.getCacheDir());
            if (tmp == null) return false;
            try {
                if (SafetyGuard.validateStockZip(ctx, tmp) != null) return false;
                try (InputStream in = new FileInputStream(tmp)) {
                    BackupManager.saveBackupFromStream(ctx, in, origin);
                }
                AppLog.log(ctx, "FW", "已从本地回滚包解压原厂镜像并建立备份 (" + f.getAbsolutePath() + ")");
                return true;
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ release asset download
    /**
     * Downloads a release asset through Gitee -> Worker -> GitHub(+mirrors) and verifies the
     * full-file SHA-256 against the release SHA256SUMS.txt before atomically installing it.
     */
    public static File downloadReleaseAsset(Context ctx, String assetName, File dst, Progress cb) throws Exception {
        List<String> mirrors = AppConfig.mirrorList(ctx);
        Exception lastEx = null;
        for (String[] src : UpdateChecker.releaseJsonCandidates(ctx)) {
            String label = src[1];
            try {
                emit(cb, 2, "查询 " + label + " 发布信息…");
                byte[] raw = UpdateChecker.httpGetBytes(src[0], 8000, 12000, 1024 * 1024, "application/json");
                String json = new String(raw, StandardCharsets.UTF_8);
                Map<String, String> assets = UpdateChecker.parseAssetUrls(json);
                String assetUrl = assets.get(assetName);
                if (assetUrl == null || assetUrl.isEmpty()) {
                    lastEx = new IOException(label + " 发布中未找到 " + assetName);
                    continue;
                }
                String sumsUrl = assets.get(SUMS_NAME);
                String expectedSha = "";
                if (sumsUrl != null && !sumsUrl.isEmpty()) {
                    for (String su : UpdateChecker.buildCandidateUrls(sumsUrl, mirrors)) {
                        try {
                            byte[] sraw = UpdateChecker.httpGetBytes(su, 8000, 15000, 512 * 1024, "*/*");
                            expectedSha = expectedSha(new String(sraw, StandardCharsets.UTF_8), assetName);
                            if (!expectedSha.isEmpty()) break;
                        } catch (Exception ignored) {}
                    }
                }
                if (expectedSha.isEmpty()) {
                    lastEx = new IOException(label + " 缺少 SHA256SUMS.txt 校验清单，拒绝未校验下载");
                    continue;
                }
                for (String u : UpdateChecker.buildCandidateUrls(assetUrl, mirrors)) {
                    File tmp = new File(dst.getParentFile(), dst.getName() + ".part");
                    try {
                        emit(cb, 5, "从 " + label + " 下载 " + assetName + "…");
                        downloadToFile(u, tmp, (pct, msg) -> emit(cb, 5 + Math.min(85, pct * 85 / 100), msg));
                        String got = BackupManager.sha256(tmp);
                        if (!expectedSha.equalsIgnoreCase(got)) {
                            //noinspection ResultOfMethodCallIgnored
                            tmp.delete();
                            throw new IOException("SHA-256 校验失败 (got=" + got.substring(0, 12) + "…)");
                        }
                        File parent = dst.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        AtomicFiles.moveReplace(tmp, dst);
                        emit(cb, 100, "SHA-256 校验通过 ✓");
                        AppLog.log(ctx, "FW", "固件下载成功 (" + label + "): " + assetName
                                + " sha256=" + got.substring(0, 12) + "… size=" + dst.length());
                        return dst;
                    } catch (Exception e) {
                        lastEx = e;
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                    }
                }
            } catch (Exception e) {
                lastEx = e;
                AppLog.log(ctx, "FW", "固件下载源 " + label + " 失败: " + e.getMessage());
            }
        }
        throw new IOException("固件下载失败（已尝试 Gitee / Worker / GitHub 镜像）: "
                + (lastEx == null ? "未知错误" : lastEx.getMessage()));
    }

    private static void downloadToFile(String urlStr, File dst, UpdateChecker.DownloadCallback cb) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(45000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "ClusterPad/" + AppConfig.APP_VERSION);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            long total = conn.getContentLengthLong();
            long got = 0;
            int lastPct = -5;
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    if (got > MAX_ASSET_BYTES) throw new IOException("固件包超过大小上限");
                    if (cb != null && total > 0) {
                        int pct = (int) (got * 100L / total);
                        if (pct - lastPct >= 5) {
                            lastPct = pct;
                            cb.onProgress(pct, "正在下载 " + (got / 1024 / 1024) + " / "
                                    + (total / 1024 / 1024) + " MB");
                        }
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }
}
