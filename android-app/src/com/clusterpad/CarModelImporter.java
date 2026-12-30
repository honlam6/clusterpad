package com.clusterpad;

import android.graphics.Bitmap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Universal 30-layer car-model importer.
 *  - accepts a folder (recursively, any depth <= 4) or a .zip;
 *  - matches NomCar*.png / .jpg / .jpeg / .webp / .bmp / .gif case-insensitively by stem;
 *  - normalizes every layer to the exact stock canvas size, preserves alpha, outputs 8-bit RGBA PNG;
 *  - validates all 30 layers before touching the existing set and swaps atomically.
 */
public final class CarModelImporter {
    private CarModelImporter() {}

    public interface Log { void onLog(String msg); }

    public static final class Result {
        public boolean ok;
        public int total, normalized, resized;
        public String message = "";
        public final List<String> missing = new ArrayList<>();
    }

    private static final long MAX_ENTRY_BYTES = 30L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 300L * 1024 * 1024;
    private static final int MAX_DEPTH = 4;

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        String s = dot > 0 ? name.substring(0, dot) : name;
        return s.toLowerCase(Locale.ROOT);
    }

    private static boolean skipName(String name) {
        if (name == null || name.isEmpty()) return true;
        if (name.startsWith(".") || name.startsWith("__MACOSX")) return true;
        return name.startsWith("._");
    }

    private static void log(Log l, String msg) {
        if (l != null) l.onLog(msg);
    }

    /** Legacy signature kept for source compatibility; the base firmware file is no longer needed. */
    public static Result importFrom(File baseFirmware, File source, File targetDir, Log log) {
        return importFrom(source, targetDir, log);
    }

    /**
     * v6.2: validates all 30 layers purely against the AssetSpec dimension table — no local
     * 20MB base firmware package required.
     */
    public static Result importFrom(File source, File targetDir, Log log) {
        Result r = new Result();
        File tempRoot = null;
        try {
            if (source == null || !source.exists()) throw new IOException("源路径无效");
            if (targetDir == null) throw new IOException("目标目录无效");

            Map<String, int[]> dimsByFile = AssetSpec.nomcarDimensions();
            Map<String, int[]> expected = new HashMap<>();
            for (String name : FirmwarePacker.NOMCAR_NAMES) {
                int[] dims = dimsByFile.get(name);
                if (dims == null || dims[0] <= 0 || dims[1] <= 0) {
                    throw new IOException("车模尺寸表缺少图层: " + name);
                }
                expected.put(stem(name), dims);
            }

            File parent = targetDir.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            long ts = System.currentTimeMillis();
            tempRoot = new File(parent, ".nomcar_import_" + ts);
            File extracted = new File(tempRoot, "src");
            File outDir = new File(tempRoot, "out");
            if (!extracted.mkdirs() || !outDir.mkdirs()) throw new IOException("无法创建临时目录");

            Map<String, File> found = new HashMap<>();
            if (source.isDirectory()) {
                log(log, "扫描车模文件夹: " + source.getAbsolutePath());
                collectDir(source, found, expected, 0, log);
            } else {
                String fmt = ImagePipeline.detectFormat(source);
                if ("PNG".equals(fmt) || "JPEG".equals(fmt) || "WEBP".equals(fmt)
                        || "GIF".equals(fmt) || "BMP".equals(fmt)) {
                    throw new IOException("这是单张图片，请选择包含 30 张车模图层的文件夹或 ZIP 包");
                }
                log(log, "扫描车模 ZIP: " + source.getName());
                collectZip(source, found, extracted, expected, log);
            }

            for (String name : FirmwarePacker.NOMCAR_NAMES) {
                if (!found.containsKey(stem(name))) r.missing.add(name);
            }
            if (!r.missing.isEmpty()) {
                StringBuilder sb = new StringBuilder("缺少 " + r.missing.size() + " 张车模图层: ");
                for (int i = 0; i < r.missing.size() && i < 6; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(r.missing.get(i));
                }
                if (r.missing.size() > 6) sb.append(" …");
                r.message = sb.toString();
                return r;
            }

            int idx = 0;
            for (String name : FirmwarePacker.NOMCAR_NAMES) {
                idx++;
                File sf = found.get(stem(name));
                int[] want = expected.get(stem(name));
                if (sf == null) throw new IOException("缺少 " + name);
                String fmt = ImagePipeline.detectFormat(sf);
                if (fmt == null) throw new IOException(name + " 格式不支持（支持 PNG/JPG/WebP/GIF/BMP）");
                int[] got = imageDims(sf);
                boolean dimsDiffer = got[0] != want[0] || got[1] != want[1];
                byte[] outPng;
                String fastErr = dimsDiffer ? "尺寸不同" : checkLayerFast(sf, want[0], want[1]);
                if (fastErr == null) {
                    // Verify pixels actually decode cleanly (catches malformed deflate/IDAT)
                    Bitmap probe = ImagePipeline.decodeCanonical(sf);
                    if (probe == null || probe.getWidth() != want[0] || probe.getHeight() != want[1]) {
                        fastErr = "快速路径解码验证失败";
                    }
                    if (probe != null) probe.recycle();
                }
                if (fastErr == null) {
                    outPng = readFile(sf, MAX_ENTRY_BYTES);
                } else {
                    if (dimsDiffer) r.resized++;
                    Bitmap bmp = ImagePipeline.normalizeCarLayer(sf, want[0], want[1]);
                    try {
                        outPng = ImagePipeline.encodeRgbaPng(bmp);
                    } finally {
                        bmp.recycle();
                    }
                    r.normalized++;
                }
                PngCodec.Info info = PngCodec.inspect(outPng);
                if (!info.ok() || !info.isRgba8() || info.width != want[0] || info.height != want[1]) {
                    throw new IOException(name + " 规范化失败: " + info);
                }
                writeFile(new File(outDir, name), outPng);
                if (idx % 5 == 0 || idx == FirmwarePacker.NOMCAR_NAMES.length) {
                    log(log, "已处理车模图层 " + idx + "/" + FirmwarePacker.NOMCAR_NAMES.length);
                }
            }
            r.total = FirmwarePacker.NOMCAR_NAMES.length;

            // Atomic swap: old -> backup, new -> target, then delete backup.
            File backup = new File(parent, targetDir.getName() + ".old_" + ts);
            boolean hadOld = targetDir.exists();
            if (hadOld && !targetDir.renameTo(backup)) {
                throw new IOException("无法备份旧车模目录");
            }
            if (!outDir.renameTo(targetDir)) {
                if (hadOld) {
                    //noinspection ResultOfMethodCallIgnored
                    backup.renameTo(targetDir);
                }
                throw new IOException("无法写入新车模目录");
            }
            if (hadOld) deleteTree(backup);
            r.ok = true;
            r.message = "车模导入成功 30/30(规范化 " + r.normalized + " 张, 缩放 " + r.resized + " 张)";
            log(log, r.message);
            return r;
        } catch (Throwable t) {
            r.ok = false;
            r.message = "车模导入失败: " + (t.getMessage() == null ? t.toString() : t.getMessage());
            log(log, r.message);
            return r;
        } finally {
            if (tempRoot != null) deleteTree(tempRoot);
        }
    }

    /** Pure-PNG dimension reader (falls back to Android BitmapFactory for JPEG/WebP/GIF/BMP). */
    static int[] imageDims(File f) throws IOException {
        if ("PNG".equals(ImagePipeline.detectFormat(f))) {
            byte[] data = readFile(f, MAX_ENTRY_BYTES);
            PngCodec.Info info = PngCodec.inspect(data);
            if (!info.ok()) throw new IOException(f.getName() + " PNG 损坏: " + info.error);
            return new int[]{ info.width, info.height };
        }
        return ImagePipeline.imageSize(f);
    }

    /**
     * Pure host-testable fast-path layer validation: 8-bit RGBA PNG with exact canvas size.
     * Returns null when valid, otherwise a human-readable reason.
     */
    public static String checkLayerFast(File sf, int wantW, int wantH) {
        if (sf == null || !sf.isFile()) return "文件不存在";
        if (!"PNG".equals(ImagePipeline.detectFormat(sf))) return "非 PNG（需规范化）";
        try {
            byte[] data = readFile(sf, MAX_ENTRY_BYTES);
            PngCodec.Info info = PngCodec.inspect(data);
            if (!info.ok()) return info.error;
            if (!info.isRgba8()) return "不是 8-bit RGBA PNG (" + info + ")";
            if (info.width != wantW || info.height != wantH) {
                return "尺寸 " + info.width + "x" + info.height + "，应为 " + wantW + "x" + wantH;
            }
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    private static void collectDir(File dir, Map<String, File> found, Map<String, int[]> expected,
                                   int depth, Log log) {
        if (depth > MAX_DEPTH) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f == null || skipName(f.getName())) continue;
            if (f.isDirectory()) {
                collectDir(f, found, expected, depth + 1, log);
            } else if (f.isFile()) {
                String key = stem(f.getName());
                if (!expected.containsKey(key)) continue;
                File prev = found.get(key);
                if (prev == null || f.getName().equalsIgnoreCase(key + ".png")) {
                    found.put(key, f);
                }
            }
        }
    }

    private static void collectZip(File zipFile, Map<String, File> found, File extracted,
                                   Map<String, int[]> expected, Log log) throws IOException {
        try (ZipFile zf = new ZipFile(zipFile)) {
            java.util.Enumeration<? extends ZipEntry> en = zf.entries();
            int entries = 0;
            long total = 0;
            byte[] buf = new byte[65536];
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e == null || e.isDirectory()) continue;
                if (++entries > 2000) throw new IOException("ZIP 内文件过多");
                String full = e.getName();
                int slash = Math.max(full.lastIndexOf('/'), full.lastIndexOf('\\'));
                String base = slash >= 0 ? full.substring(slash + 1) : full;
                if (skipName(base)) continue;
                String key = stem(base);
                if (!expected.containsKey(key) || found.containsKey(key)) continue;
                if (e.getSize() > MAX_ENTRY_BYTES) throw new IOException(base + " 文件过大");
                File dst = new File(extracted, key + ".bin");
                long n;
                long cnt = 0;
                try (InputStream in = zf.getInputStream(e);
                     FileOutputStream out = new FileOutputStream(dst)) {
                    while ((n = in.read(buf)) > 0) {
                        cnt += n;
                        total += n;
                        if (cnt > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) {
                            throw new IOException("ZIP 解压内容过大");
                        }
                        out.write(buf, 0, (int) n);
                    }
                }
                if (cnt == 0) {
                    //noinspection ResultOfMethodCallIgnored
                    dst.delete();
                    continue;
                }
                found.put(key, dst);
                log(log, "发现 ZIP 图层: " + full);
            }
        }
    }

    private static byte[] readFile(File f, long max) throws IOException {
        long len = f.length();
        if (len <= 0 || len > max) throw new IOException("文件大小异常: " + f.getName());
        byte[] b = new byte[(int) len];
        int off = 0, n;
        try (FileInputStream in = new FileInputStream(f)) {
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
        }
        if (off != b.length) throw new IOException("读取不完整: " + f.getName());
        return b;
    }

    private static void writeFile(File f, byte[] data) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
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
}
