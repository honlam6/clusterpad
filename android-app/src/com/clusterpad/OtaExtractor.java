package com.clusterpad;

import android.content.Context;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Scans head-unit OTA/storage paths (using read-only LocalAdb fallback for /cache and /data)
 * to extract instrument cluster firmware packages (instrument.zip, update.bin, mcuapp.bin,
 * update_config.txt, instrument_versions.txt, or MD5-named OTA zips) together with vehicle
 * getprop & cmd-112 version info into a single zip exported to /sdcard/Download and exposed
 * on Phone Web Studio for easy sharing with the author.
 */
public final class OtaExtractor {
    private static final long MAX_SINGLE_FILE_BYTES = 120L * 1024 * 1024;
    private static final long MAX_TOTAL_BUNDLE_BYTES = 180L * 1024 * 1024;
    private static final String KEY_LAST_ZIP = "last_ota_extract_zip";

    private static final String[] SCAN_DIRS = {
            "/otadata",
            "/data/otadata",
            "/cache",
            "/cache/recovery",
            "/data/ota_package",
            "/data/fota",
            "/data/update",
            "/data/vendor/ota",
            "/sdcard/update",
            "/sdcard/Download",
            "/sdcard/OTA",
            "/sdcard/ota",
            "/sdcard",
            "/storage/emulated/0/update",
            "/storage/emulated/0/Download"
    };

    private static final Pattern RX_VIN = Pattern.compile("\\b[A-HJ-NPR-Z0-9]{17}\\b");
    private static final Pattern RX_MAC = Pattern.compile("\\b([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b");
    private static final Pattern RX_SENSITIVE_PROP = Pattern.compile(
            "(ro\\.serialno|ro\\.boot\\.serialno|persist\\.sys\\.vin|ro\\.boot\\.vin|ro\\.ril\\.imei|gsm\\.serial)\\]: \\[[^\\]]+\\]");

    public static final class ExtractResult {
        public final boolean ok;
        public final File zipFile;
        public final int otaFileCount;
        public final String message;
        public final List<String> foundPaths = new ArrayList<>();

        public ExtractResult(boolean ok, File zipFile, int otaFileCount, String message) {
            this.ok = ok;
            this.zipFile = zipFile;
            this.otaFileCount = otaFileCount;
            this.message = message;
        }
    }

    public interface ProgressListener {
        void onProgress(String msg);
    }

    private OtaExtractor() {}

    public static File latestExtractZip(Context ctx) {
        String p = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LAST_ZIP, "");
        if (p == null || p.isEmpty()) return null;
        File f = new File(p);
        return (f.isFile() && f.length() > 0) ? f : null;
    }

    /** Pure-Java optional privacy redaction helper (host-testable). */
    public static String redactText(String input) {
        if (input == null || input.isEmpty()) return "";
        String out = RX_SENSITIVE_PROP.matcher(input).replaceAll("$1]: [<REDACTED>]");
        out = RX_MAC.matcher(out).replaceAll("<REDACTED_MAC>");
        out = RX_VIN.matcher(out).replaceAll("<REDACTED_VIN>");
        return out;
    }

    private static String baseNameOf(String path) {
        if (path == null) return "";
        String low = path.toLowerCase(Locale.ROOT);
        int slash = low.lastIndexOf('/');
        return slash >= 0 ? low.substring(slash + 1) : low;
    }

    /** SGMW /otadata caches store full OTA zips named by their own 32-hex MD5 (no extension). */
    public static boolean isMd5Named(String path) {
        String base = baseNameOf(path);
        return base.matches("[0-9a-f]{32}") || base.matches("[0-9a-f]{32}\\.zip");
    }

    /** Returns true when a file name matches known cluster OTA package files. */
    public static boolean isInterestingName(String path) {
        if (path == null) return false;
        String low = path.toLowerCase(Locale.ROOT);
        String base = baseNameOf(path);
        return base.equals("instrument.zip")
                || base.equals("instrument.zip.md5")
                || base.equals("instrument_versions.txt")
                || base.equals("update_config.txt")
                || base.equals("md5.txt")
                || base.equals("update.bin")
                || base.equals("mcuapp.bin")
                || base.matches("[0-9a-f]{32}")
                || (base.endsWith(".zip") && (base.contains("instrument") || base.contains("cluster")
                    || base.contains("ic") || base.contains("ota") || base.matches("[0-9a-f]{32}\\.zip")));
    }

    /** Check if a zip file looks like a cluster firmware / OTA package by inspecting entries. */
    public static boolean zipContainsClusterPayload(File f) {
        if (f == null || !f.isFile() || f.length() < 64 || f.length() > MAX_SINGLE_FILE_BYTES) return false;
        try (ZipFile zf = new ZipFile(f)) {
            int seen = 0;
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements() && ++seen <= 64) {
                String n = en.nextElement().getName().toLowerCase(Locale.ROOT);
                if (n.endsWith("update.bin") || n.endsWith("instrument.zip")
                        || n.endsWith("mcuapp.bin") || n.endsWith("update_config.txt")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static ExtractResult extract(Context ctx, boolean includeOtaFiles, boolean redact,
                                        String extraDir, ProgressListener listener) {
        File tmpStage = null;
        try {
            if (listener != null) listener.onProgress("正在采集车机与仪表版本指纹…");
            StringBuilder log = new StringBuilder();
            String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            VehicleIdentity.Snapshot snap = VehicleIdentity.capture(ctx);

            String getpropText = readAllProps(ctx);
            String infoTxt = buildVehicleInfoText(now, snap, getpropText, redact);

            List<String> candidates = new ArrayList<>();
            if (includeOtaFiles) {
                if (listener != null) listener.onProgress("正在扫描 OTA 缓存与存储目录…");
                Set<String> seen = new LinkedHashSet<>();
                List<String> dirs = new ArrayList<>();
                if (extraDir != null && !extraDir.trim().isEmpty()) dirs.add(extraDir.trim());
                for (String d : SCAN_DIRS) dirs.add(d);

                // 1. Direct Java scan (readable storage / SD card)
                for (String d : dirs) {
                    scanJavaDir(new File(d), 0, 3, seen);
                }

                // 2. Read-only LocalAdb scan for /cache, /data/ota*, /data/data/com.sgmw*
                if (listener != null) listener.onProgress("正在通过 LocalAdb 只读探测系统 OTA 目录…");
                String adbOut = LocalAdb.shell(ctx,
                        "find /otadata /data/otadata /cache /data/ota_package /data/fota /data/update /data/vendor "
                        + "/data/data/com.sgmw.fota /data/data/com.sgmw.ota /data/data/com.sgmw.update "
                        + "-maxdepth 4 -type f 2>/dev/null | head -n 400");
                if (adbOut != null) {
                    for (String line : adbOut.split("\\r?\\n")) {
                        String p = line.trim();
                        if (isInterestingName(p)) seen.add(p);
                    }
                } else {
                    log.append("LocalAdb scan skipped/unavailable: ").append(LocalAdb.getLastDetail()).append('\n');
                }
                // Also inspect top-level /data/data for any *fota*/*ota* dirs
                String otaDirs = LocalAdb.shell(ctx,
                        "find /data/data -maxdepth 1 -iname '*ota*' -o -iname '*fota*' -o -iname '*update*' 2>/dev/null | head -n 30");
                if (otaDirs != null) {
                    log.append("Discovered OTA-like /data/data dirs:\n").append(otaDirs.trim()).append('\n');
                    for (String d : otaDirs.split("\\r?\\n")) {
                        String dir = d.trim();
                        if (dir.isEmpty()) continue;
                        String sub = LocalAdb.shell(ctx, "find \"" + dir + "\" -maxdepth 4 -type f 2>/dev/null | head -n 100");
                        if (sub != null) {
                            for (String f : sub.split("\\r?\\n")) {
                                String p = f.trim();
                                if (isInterestingName(p)) seen.add(p);
                            }
                        }
                    }
                }
                candidates.addAll(seen);
            }

            // Stage output zip
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            String name = (includeOtaFiles ? "ClusterPad_OTA_Extract_" : "ClusterPad_VehicleInfo_")
                    + stamp + (redact ? "_redacted" : "") + ".zip";
            File dlDir = new File("/sdcard/Download");
            if (!dlDir.exists()) dlDir.mkdirs();
            File dstZip = dlDir.canWrite() ? new File(dlDir, name) : new File(ctx.getFilesDir(), name);
            tmpStage = new File(ctx.getCacheDir(), "ota_stage_" + System.nanoTime());
            tmpStage.mkdirs();

            long totalBytes = 0;
            int bundled = 0;
            List<String> foundList = new ArrayList<>();
            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(dstZip))) {
                addTextEntry(zos, "vehicle_info.txt", infoTxt);
                addTextEntry(zos, "diag_report.txt",
                        redact ? redactText(LanLogServer.buildDiagnosticBundle(ctx, ""))
                                : LanLogServer.buildDiagnosticBundle(ctx, ""));

                for (String path : candidates) {
                    if (bundled >= 24 || totalBytes >= MAX_TOTAL_BUNDLE_BYTES) break;
                    File f = new File(path);
                    File toPack = null;
                    File copiedTmp = null;
                    if (f.isFile() && f.canRead()) {
                        toPack = f;
                    } else if (path.startsWith("/")) {
                        // Try read-only copy via LocalAdb into readable tmp path
                        copiedTmp = new File(tmpStage, "adb_" + bundled + "_" + safeBaseName(path));
                        String safeSrc = path.replace("\"", "");
                        String res = LocalAdb.shell(ctx, "cp \"" + safeSrc + "\" \"" + copiedTmp.getAbsolutePath()
                                + "\" && chmod 644 \"" + copiedTmp.getAbsolutePath() + "\" && echo COPIED");
                        if (res != null && res.contains("COPIED") && copiedTmp.isFile() && copiedTmp.length() > 0) {
                            toPack = copiedTmp;
                        }
                    }
                    if (toPack == null || toPack.length() <= 0 || toPack.length() > MAX_SINGLE_FILE_BYTES) {
                        if (copiedTmp != null) {
                            //noinspection ResultOfMethodCallIgnored
                            copiedTmp.delete();
                        }
                        continue;
                    }
                    String low = path.toLowerCase(Locale.ROOT);
                    if ((low.endsWith(".zip") || isMd5Named(path)) && !low.endsWith("instrument.zip")
                            && !zipContainsClusterPayload(toPack)) {
                        if (copiedTmp != null) {
                            //noinspection ResultOfMethodCallIgnored
                            copiedTmp.delete();
                        }
                        continue;
                    }
                    if (totalBytes + toPack.length() > MAX_TOTAL_BUNDLE_BYTES) {
                        if (copiedTmp != null) {
                            //noinspection ResultOfMethodCallIgnored
                            copiedTmp.delete();
                        }
                        log.append("Skipped (bundle cap): ").append(path).append('\n');
                        continue;
                    }
                    if (listener != null) listener.onProgress("正在打包: " + safeBaseName(path));
                    String entryName = "ota_files/" + sanitizeEntryPath(path);
                    try (FileInputStream fis = new FileInputStream(toPack)) {
                        ZipEntry ze = new ZipEntry(entryName);
                        zos.putNextEntry(ze);
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = fis.read(buf)) > 0) zos.write(buf, 0, n);
                        zos.closeEntry();
                    }
                    totalBytes += toPack.length();
                    bundled++;
                    foundList.add(path + " (" + (toPack.length() / 1024) + " KB)");
                    log.append("Packed: ").append(path).append(" -> ").append(entryName)
                            .append(" (").append(toPack.length()).append(" B)\n");
                    if (copiedTmp != null) {
                        //noinspection ResultOfMethodCallIgnored
                        copiedTmp.delete();
                    }
                }
                addTextEntry(zos, "scan_log.txt", redact ? redactText(log.toString()) : log.toString());
            }

            ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST_ZIP, dstZip.getAbsolutePath()).apply();

            String msg;
            if (!includeOtaFiles) {
                msg = "已导出车型指纹包: " + dstZip.getName() + "（" + (dstZip.length() / 1024) + " KB）";
            } else if (bundled > 0) {
                msg = "已提取 " + bundled + " 个 OTA 相关文件 → " + dstZip.getName()
                        + "（" + (dstZip.length() / 1024) + " KB）";
            } else {
                msg = "未扫到现成 OTA 缓存包，但已生成车型指纹与扫描日志 → " + dstZip.getName()
                        + "（可在「④ 手机控台」网页下载发给作者）";
            }
            AppLog.log(ctx, "OTA", msg);
            ExtractResult r = new ExtractResult(true, dstZip, bundled, msg);
            r.foundPaths.addAll(foundList);
            return r;
        } catch (Throwable t) {
            String err = "OTA 提取失败: " + t.getMessage();
            AppLog.log(ctx, "OTA", err);
            return new ExtractResult(false, null, 0, err);
        } finally {
            deleteRecursive(tmpStage);
        }
    }

    private static void scanJavaDir(File dir, int depth, int maxDepth, Set<String> out) {
        if (dir == null || depth > maxDepth || !dir.isDirectory() || !dir.canRead()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (out.size() >= 400) return;
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (name.equals("Android") && depth == 0) continue;
                scanJavaDir(f, depth + 1, maxDepth, out);
            } else if (isInterestingName(f.getAbsolutePath())) {
                out.add(f.getAbsolutePath());
            }
        }
    }

    private static String readAllProps(Context ctx) {
        String adb = LocalAdb.shell(ctx, "getprop");
        if (adb != null && !adb.trim().isEmpty()) return adb;
        // Fallback subset without LocalAdb
        String[] keys = {"ro.product.model", "ro.product.device", "ro.product.brand", "ro.product.name",
                "ro.product.manufacturer", "ro.build.display.id", "ro.build.version.release",
                "ro.build.fingerprint", "ro.hardware", "service.adb.tcp.port"};
        StringBuilder sb = new StringBuilder("(LocalAdb unavailable, partial props only)\n");
        for (String k : keys) {
            sb.append('[').append(k).append("]: [").append(VehicleIdentity.getProp(k)).append("]\n");
        }
        return sb.toString();
    }

    private static String buildVehicleInfoText(String now, VehicleIdentity.Snapshot snap,
                                               String getpropText, boolean redact) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== ClusterPad v").append(AppConfig.APP_VERSION).append(" 车型与仪表指纹 ===\n");
        sb.append("采集时间: ").append(now).append('\n');
        sb.append("隐私脱敏: ").append(redact ? "已启用（已替换 VIN/MAC/序列号）" : "未脱敏（请勿直接发公开群/Issue）").append('\n');
        sb.append("Build.MODEL: ").append(Build.MODEL).append('\n');
        sb.append("Build.DEVICE: ").append(Build.DEVICE).append('\n');
        sb.append("Build.BRAND: ").append(Build.BRAND).append('\n');
        sb.append("Build.PRODUCT: ").append(Build.PRODUCT).append('\n');
        sb.append("Build.DISPLAY: ").append(Build.DISPLAY).append('\n');
        sb.append("仪表心跳固件: ").append(snap.fwLabel.isEmpty() ? "(离线)" : snap.fwLabel).append('\n');
        sb.append("仪表原生日夜: ").append(snap.oemTheme).append('\n');
        sb.append("cmd 112 ASCII: ").append(snap.cluster112Ascii.isEmpty() ? "(尚未采集)" : snap.cluster112Ascii).append('\n');
        sb.append("cmd 112 RAW HEX: ").append(snap.cluster112Hex.isEmpty() ? "(尚未采集)" : snap.cluster112Hex).append('\n');
        sb.append("\n--- getprop ---\n").append(getpropText == null ? "" : getpropText);
        return redact ? redactText(sb.toString()) : sb.toString();
    }

    private static String safeBaseName(String path) {
        int i = path.lastIndexOf('/');
        String b = i >= 0 ? path.substring(i + 1) : path;
        return b.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String sanitizeEntryPath(String path) {
        String s = path.replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);
        return s.replace("..", "_");
    }

    private static void addTextEntry(ZipOutputStream zos, String name, String text) throws Exception {
        byte[] b = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        ZipEntry ze = new ZipEntry(name);
        zos.putNextEntry(ze);
        zos.write(b);
        zos.closeEntry();
    }

    private static void deleteRecursive(File f) {
        if (f == null) return;
        if (f.isDirectory()) {
            File[] ch = f.listFiles();
            if (ch != null) for (File c : ch) deleteRecursive(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
