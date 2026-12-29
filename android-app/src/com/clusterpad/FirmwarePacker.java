package com.clusterpad;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pure-Java port of firmware/repack.py: parses the UPDF/ROMA container and
 * rebuilds asset tables + checksums. Resource replacements operate on a base
 * update.bin that the user selects (stock = assets-only, patched = full).
 */
public class FirmwarePacker {
    public static final int ROMA_OFF = 0x4C0000;
    public static final int APP_OFF = 0x40000;
    public static final int BANI_OFF = 0x3C0000;
    public static final int HOOK_FILE_OFF = 0x0CEC80;
    public static final int STUB_FILE_OFF = 0x2C9700;
    public static final int MAX_FIRMWARE_BYTES = 0x14C0000; // UPDF/ROMA partition end
    public static final String IMG_PREFIX = "assets/default/raw/images/xx/";
    public static final String HWID = "HV10260P";

    public static final String[] NOMCAR_NAMES = {
            "NomCar.png", "NomCarAmbient.png", "NomCarBrakeH.png", "NomCarBrakeL.png",
            "NomCarBrakeR.png", "NomCarBrakeR_RO.png", "NomCarDoorLeftFC.png",
            "NomCarDoorLeftFO.png", "NomCarDoorLeftRC.png", "NomCarDoorLeftRO.png",
            "NomCarDoorRightFC.png", "NomCarDoorRightFO.png", "NomCarDoorRightRC.png",
            "NomCarDoorRightRO.png", "NomCarDoorTailC.png", "NomCarDoorTailO.png",
            "NomCarHighBeam.png", "NomCarLowBeam.png", "NomCarPositionL_DoorOpen.png",
            "NomCarPositionM_DoorOpen.png", "NomCarPositionR_DoorOpen.png",
            "NomCarPosition_DoorClose.png", "NomCarRearFog.png", "NomCarReversingLight.png",
            "NomCarTurnLeft.png", "NomCarTurnLeft_DoorOpen.png", "NomCarTurnRight_FCRC.png",
            "NomCarTurnRight_FCRO.png", "NomCarTurnRight_FORC.png", "NomCarTurnRight_FORO.png"
    };

    private static final int[] CRC_TBL = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int c = i << 24;
            for (int k = 0; k < 8; k++) {
                c = (c & 0x80000000) != 0 ? (c << 1) ^ 0x04C11DB7 : c << 1;
            }
            CRC_TBL[i] = c;
        }
    }

    private byte[] blob;
    private int romaSize, count;
    private String[] names;
    private int[] offs, sizes;
    private byte[][] replacements;
    private Map<String, Integer> index;

    public FirmwarePacker(File base) throws IOException {
        blob = readAll(base);
        parse();
    }

    public FirmwarePacker(byte[] base) throws IOException {
        blob = base;
        parse();
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            long len = f.length();
            if (len <= 0 || len > 40L * 1024 * 1024) throw new IOException("固件尺寸异常: " + len);
            byte[] b = new byte[(int) len];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            if (off != b.length) throw new IOException("固件读取不完整");
            return b;
        }
    }

    public static int crcMpeg2(byte[] d, int off, int len, int init) {
        int c = init;
        int end = off + len;
        for (int i = off; i < end; i++) {
            c = (c << 8) ^ CRC_TBL[((c >>> 24) ^ (d[i] & 0xFF)) & 0xFF];
        }
        return c;
    }

    public static int crcMpeg2WithZero(byte[] d, int off, int len, int zeroRel, int init) {
        int c = init;
        int end = off + len;
        int zStart = off + zeroRel, zEnd = zStart + 4;
        for (int i = off; i < end; i++) {
            int b = (i >= zStart && i < zEnd) ? 0 : (d[i] & 0xFF);
            c = (c << 8) ^ CRC_TBL[((c >>> 24) ^ b) & 0xFF];
        }
        return c;
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 24);
    }

    private static void putLe32(byte[] b, int p, int v) {
        b[p] = (byte) v; b[p + 1] = (byte) (v >>> 8); b[p + 2] = (byte) (v >>> 16); b[p + 3] = (byte) (v >>> 24);
    }

    private static boolean asciiEq(byte[] b, int off, String s) {
        byte[] t = s.getBytes(StandardCharsets.US_ASCII);
        if (off < 0 || off + t.length > b.length) return false;
        for (int i = 0; i < t.length; i++) if (b[off + i] != t[i]) return false;
        return true;
    }

    private void parse() throws IOException {
        if (blob.length < 0x40 || !asciiEq(blob, 0, "UPDF")) throw new IOException("不是有效的 UPDF 固件（update.bin）");
        if (le32(blob, 4) != 3) throw new IOException("不支持的 UPDF 版本: " + le32(blob, 4));
        if (!asciiEq(blob, 0x10, HWID)) throw new IOException("硬件标识不是 " + HWID);
        if (le32(blob, 8) != blob.length) throw new IOException("固件总长度字段不匹配");
        int hcrc = le32(blob, 0x0C);
        if (crcMpeg2WithZero(blob, 0, blob.length, 0x0C, 0xFFFFFFFF) != hcrc)
            throw new IOException("固件头部 CRC 校验失败");
        if (blob.length < ROMA_OFF + 16 || !asciiEq(blob, ROMA_OFF, "ROMA")) throw new IOException("缺少 ROMA 资源段");
        count = le32(blob, ROMA_OFF + 4);
        romaSize = le32(blob, ROMA_OFF + 8);
        int rcrc = le32(blob, ROMA_OFF + 12);
        if (count <= 0 || count > 4000 || 16 + 72L * count > romaSize || ROMA_OFF + (long) romaSize > blob.length)
            throw new IOException("ROMA 资源表结构异常");
        if (crcMpeg2WithZero(blob, ROMA_OFF, romaSize, 12, 0xFFFFFFFF) != rcrc)
            throw new IOException("ROMA CRC 校验失败");
        names = new String[count];
        offs = new int[count];
        sizes = new int[count];
        index = new HashMap<>(count * 2);
        int p = ROMA_OFF + 16;
        for (int i = 0; i < count; i++) {
            int e = p + i * 72;
            int nl = 0;
            while (nl < 64 && blob[e + nl] != 0) nl++;
            names[i] = new String(blob, e, nl, StandardCharsets.ISO_8859_1);
            offs[i] = le32(blob, e + 64);
            sizes[i] = le32(blob, e + 68);
            if (offs[i] < 0 || sizes[i] < 0 || (long) offs[i] + sizes[i] > romaSize)
                throw new IOException("资源越界: " + names[i]);
            index.put(names[i], i);
        }
        replacements = new byte[count][];
    }

    public boolean hasAsset(String name) { return index.containsKey(name); }

    public byte[] getAssetBytes(String name) {
        Integer i = index.get(name);
        if (i == null) return null;
        if (replacements[i] != null) return replacements[i];
        byte[] out = new byte[sizes[i]];
        System.arraycopy(blob, ROMA_OFF + offs[i], out, 0, sizes[i]);
        return out;
    }

    public void setAsset(String name, byte[] data) throws IOException {
        Integer i = index.get(name);
        if (i == null) throw new IOException("固件中不存在资源: " + name);
        replacements[i] = data;
    }

    public static int[] pngSize(byte[] d) throws IOException {
        if (d == null || d.length < 24 || d[0] != (byte) 0x89 || d[1] != 'P' || d[2] != 'N' || d[3] != 'G')
            throw new IOException("不是 PNG");
        int w = ((d[16] & 0xFF) << 24) | ((d[17] & 0xFF) << 16) | ((d[18] & 0xFF) << 8) | (d[19] & 0xFF);
        int h = ((d[20] & 0xFF) << 24) | ((d[21] & 0xFF) << 16) | ((d[22] & 0xFF) << 8) | (d[23] & 0xFF);
        return new int[]{w, h};
    }

    // ------------------------------------------------------------ image ops
    /** Always encode 8-bit RGBA PNG via the shared pipeline (no palette/RGB variants). */
    private static byte[] compressPng(Bitmap bmp) throws IOException {
        return ImagePipeline.encodeRgbaPng(bmp);
    }

    private static void drawCenterCrop(Canvas c, Bitmap src, RectF dst, Paint p) {
        float sw = src.getWidth(), sh = src.getHeight();
        float dw = dst.width(), dh = dst.height();
        float scale = Math.max(dw / sw, dh / sh);
        float cw = dw / scale, ch = dh / scale;
        float left = (sw - cw) / 2f, top = (sh - ch) / 2f;
        Rect s = new Rect((int) left, (int) top, (int) (left + cw), (int) (top + ch));
        c.drawBitmap(src, s, dst, p);
    }

    public static byte[] encodeWallpaper(Bitmap src, float nightDim, boolean bottomBand) throws IOException {
        Bitmap out = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.BLACK); // flatten any alpha to opaque
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        drawCenterCrop(c, src, new RectF(0, 0, 1280, 480), p);
        float dim = Math.max(0f, Math.min(0.85f, nightDim));
        if (dim > 0.001f) {
            Paint o = new Paint();
            o.setColor(Color.argb((int) (dim * 255), 0, 0, 0));
            c.drawRect(0, 0, 1280, 480, o);
        }
        if (bottomBand) {
            Paint g = new Paint();
            g.setShader(new LinearGradient(0, 360, 0, 480,
                    Color.argb(0, 0, 0, 0), Color.argb(165, 0, 0, 0), Shader.TileMode.CLAMP));
            c.drawRect(0, 360, 1280, 480, g);
        }
        byte[] png = compressPng(out);
        out.recycle();
        return png;
    }

    public void replaceDayWallpaper(Bitmap day) throws IOException {
        if (day == null) throw new IOException("白天壁纸为空");
        setAsset(IMG_PREFIX + "Bg_2.png", encodeWallpaper(day, 0f, false));
    }

    public void replaceNightWallpaper(Bitmap night, float nightDimAlpha) throws IOException {
        if (night == null) throw new IOException("夜间壁纸为空");
        byte[] nightPng = encodeWallpaper(night, nightDimAlpha, true);
        setAsset(IMG_PREFIX + "Bg_1.png", nightPng);
    }

    public void replaceWallpapers(Bitmap day, Bitmap night, float nightDimAlpha) throws IOException {
        if (day == null || night == null) throw new IOException("需要同时提供日间与夜间壁纸");
        replaceDayWallpaper(day);
        replaceNightWallpaper(night, nightDimAlpha);
    }

    /** Restore exact OEM stock wallpapers (Bg_1.png / Bg_2.png) from stock base firmware. */
    public void restoreStockWallpapers(FirmwarePacker stock) throws IOException {
        if (stock == null) throw new IOException("原厂底包为空");
        for (String fn : new String[]{"Bg_1.png", "Bg_2.png"}) {
            byte[] raw = stock.getAssetBytes(IMG_PREFIX + fn);
            if (raw != null && hasAsset(IMG_PREFIX + fn)) setAsset(IMG_PREFIX + fn, raw);
        }
    }

    /** Restore exact OEM stock drive-mode badges (16 PNGs) from stock base firmware. */
    public void restoreStockDriveModeIcons(FirmwarePacker stock) throws IOException {
        if (stock == null) throw new IOException("原厂底包为空");
        String[] keys = {"ECO", "ECO1", "Std", "Spt"};
        for (String k : keys) {
            for (int v = 1; v <= 2; v++) {
                String n1 = IMG_PREFIX + "DriveModeBg_" + k + "_EV" + v + ".png";
                String n2 = IMG_PREFIX + "DriveModeBg_" + k + "_HPEV" + v + ".png";
                byte[] b1 = stock.getAssetBytes(n1);
                byte[] b2 = stock.getAssetBytes(n2);
                if (b1 != null && hasAsset(n1)) setAsset(n1, b1);
                if (b2 != null && hasAsset(n2)) setAsset(n2, b2);
            }
        }
    }

    /** Restore exact OEM stock 30-layer car model from stock base firmware. */
    public void restoreStockNomCar(FirmwarePacker stock) throws IOException {
        if (stock == null) throw new IOException("原厂底包为空");
        for (String fn : NOMCAR_NAMES) {
            String asset = IMG_PREFIX + fn;
            byte[] raw = stock.getAssetBytes(asset);
            if (raw != null && hasAsset(asset)) setAsset(asset, raw);
        }
    }

    private static byte[] encodeDriveBadge(int w, int h, Bitmap icon, String text, boolean light) throws IOException {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        boolean ev = h >= 35;
        float iconSize = ev ? 27f : 17f;
        float ix = ev ? 2f : 1.5f;
        float iy = (h - iconSize) / 2f;
        drawCenterCrop(c, icon, new RectF(ix, iy, ix + iconSize, iy + iconSize), bp);

        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tp.setColor(light ? 0xFFDAE2E6 : 0xFF080D11);
        tp.setTextAlign(Paint.Align.LEFT);
        float tx = ev ? 33f : 20f;
        float maxW = w - tx - 2f;
        float size = ev ? 25f : 15f;
        tp.setTextSize(size);
        while (tp.measureText(text) > maxW && size > 8f) {
            size -= 0.5f;
            tp.setTextSize(size);
        }
        Paint.FontMetrics fm = tp.getFontMetrics();
        float baseline = h / 2f - (fm.ascent + fm.descent) / 2f;
        c.drawText(text, tx, baseline, tp);
        byte[] png = compressPng(out);
        out.recycle();
        return png;
    }

    /** Replace only one mode family; "ECO" covers ECO + ECO1, other keys are Std / Spt. */
    public void replaceDriveModeIcon(String key, Bitmap icon) throws IOException {
        if (key == null || icon == null) throw new IOException("模式图标为空");
        String[] keys = {"ECO", "ECO1", "Std", "Spt"};
        String[] evText = {"经济模式", "经济模式+", "标准模式", "运动模式"};
        String[] hText = {"经济", "经济+", "标准", "运动"};
        boolean matched = false;
        for (int i = 0; i < keys.length; i++) {
            boolean hit = keys[i].equals(key) || ("ECO".equals(key) && "ECO1".equals(keys[i]));
            if (!hit) continue;
            matched = true;
            for (int v = 1; v <= 2; v++) {
                boolean light = (v == 1); // 1 = night/light text, 2 = day/dark text
                setAsset(IMG_PREFIX + "DriveModeBg_" + keys[i] + "_EV" + v + ".png",
                        encodeDriveBadge(158, 39, icon, evText[i], light));
                setAsset(IMG_PREFIX + "DriveModeBg_" + keys[i] + "_HPEV" + v + ".png",
                        encodeDriveBadge(67, 25, icon, hText[i], light));
            }
        }
        if (!matched) throw new IOException("未知模式键: " + key);
    }

    public void replaceDriveModeIcons(Bitmap eco, Bitmap std, Bitmap spt) throws IOException {
        if (eco == null || std == null || spt == null) throw new IOException("需要提供经济/标准/运动三个图标");
        replaceDriveModeIcon("ECO", eco);
        replaceDriveModeIcon("Std", std);
        replaceDriveModeIcon("Spt", spt);
    }

    /**
     * Every car layer is normalized to the exact stock canvas size and 8-bit RGBA PNG.
     * Files already in canonical format take a zero-reencode fast path; JPEG/WebP/palette/
     * wrong-size layers are converted automatically instead of breaking the firmware.
     */
    public void replaceNomCarAssets(File folder) throws IOException {
        if (folder == null || !folder.isDirectory()) throw new IOException("车模目录无效");
        List<String> missing = new ArrayList<>();
        for (String fn : NOMCAR_NAMES) {
            if (!new File(folder, fn).isFile()) missing.add(fn);
        }
        if (!missing.isEmpty()) {
            StringBuilder sb = new StringBuilder("缺少 " + missing.size() + " 张车模图层: ");
            for (int i = 0; i < missing.size() && i < 6; i++) {
                if (i > 0) sb.append(", ");
                sb.append(missing.get(i));
            }
            if (missing.size() > 6) sb.append(" …");
            throw new IOException(sb.toString());
        }
        int converted = 0, resized = 0;
        for (String fn : NOMCAR_NAMES) {
            String asset = IMG_PREFIX + fn;
            File f = new File(folder, fn);
            int[] want = pngSize(getAssetBytes(asset));
            String fastErr = ImagePipeline.validateRgbaPng(f, want[0], want[1]);
            if (fastErr == null) {
                setAsset(asset, readAll(f));
                continue;
            }
            int[] got = null;
            try { got = ImagePipeline.imageSize(f); } catch (Exception ignored) {}
            if (got != null && (got[0] != want[0] || got[1] != want[1])) resized++;
            Bitmap layer = ImagePipeline.normalizeCarLayer(f, want[0], want[1]);
            try {
                byte[] png = ImagePipeline.encodeRgbaPng(layer);
                PngCodec.Info info = PngCodec.inspect(png);
                if (!info.ok() || !info.isRgba8() || info.width != want[0] || info.height != want[1]) {
                    throw new IOException(fn + " 规范化失败: " + info);
                }
                setAsset(asset, png);
            } finally {
                layer.recycle();
            }
            converted++;
        }
    }

    // ------------------------------------------------------------ rebuild
    public byte[] buildUpdateBin() throws IOException {
        int tableBytes = 16 + 72 * count;
        int pos = (tableBytes + 63) & ~63;
        int firstOff = pos;
        int[] newOff = new int[count];
        int[] newSize = new int[count];
        for (int i = 0; i < count; i++) {
            newOff[i] = pos;
            int len = replacements[i] != null ? replacements[i].length : sizes[i];
            newSize[i] = len;
            pos += len;
            pos = (pos + 63) & ~63;
            if ((long) ROMA_OFF + pos > MAX_FIRMWARE_BYTES) {
                throw new IOException("固件超出分区上限: " + (ROMA_OFF + pos) + " > " + MAX_FIRMWARE_BYTES
                        + "，请压缩壁纸或减少资源体积");
            }
        }
        int newRomaSize = pos;
        byte[] roma = new byte[newRomaSize];
        Arrays.fill(roma, (byte) 0xFF);
        Arrays.fill(roma, 0, firstOff, (byte) 0);
        // header
        roma[0] = 'R'; roma[1] = 'O'; roma[2] = 'M'; roma[3] = 'A';
        putLe32(roma, 4, count);
        putLe32(roma, 8, newRomaSize);
        putLe32(roma, 12, 0);
        for (int i = 0; i < count; i++) {
            int e = 16 + i * 72;
            byte[] nb = names[i].getBytes(StandardCharsets.ISO_8859_1);
            System.arraycopy(nb, 0, roma, e, Math.min(64, nb.length));
            putLe32(roma, e + 64, newOff[i]);
            putLe32(roma, e + 68, newSize[i]);
            if (replacements[i] != null) {
                System.arraycopy(replacements[i], 0, roma, newOff[i], replacements[i].length);
            } else {
                System.arraycopy(blob, ROMA_OFF + offs[i], roma, newOff[i], sizes[i]);
            }
        }
        int rcrc = crcMpeg2(roma, 0, newRomaSize, 0xFFFFFFFF);
        putLe32(roma, 12, rcrc);

        byte[] out = new byte[ROMA_OFF + newRomaSize];
        System.arraycopy(blob, 0, out, 0, ROMA_OFF);
        System.arraycopy(roma, 0, out, ROMA_OFF, newRomaSize);
        putLe32(out, 0x08, out.length);
        putLe32(out, 0x38, newRomaSize);
        putLe32(out, 0x0C, 0);
        int hcrc = crcMpeg2(out, 0, out.length, 0xFFFFFFFF);
        putLe32(out, 0x0C, hcrc);
        return out;
    }

    private static final long FIXED_ZIP_TIME = 315532800000L; // 1980-01-01 00:00:00 UTC

    private static ZipEntry fixedEntry(String name) {
        ZipEntry e = new ZipEntry(name);
        e.setTime(FIXED_ZIP_TIME);
        return e;
    }

    public static void writeUpdateZip(File updateBin, InputStream mcuapp, File zipFile) throws IOException {
        File parent = zipFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            byte[] buf = new byte[65536];
            zos.putNextEntry(fixedEntry("mcuapp.bin"));
            int n;
            while ((n = mcuapp.read(buf)) > 0) zos.write(buf, 0, n);
            zos.closeEntry();
            zos.putNextEntry(fixedEntry("update.bin"));
            try (FileInputStream fis = new FileInputStream(updateBin)) {
                while ((n = fis.read(buf)) > 0) zos.write(buf, 0, n);
            }
            zos.closeEntry();
        } finally {
            try { mcuapp.close(); } catch (Exception ignored) {}
        }
    }

    /** Stream a zip whose update.bin is a stock base (used for factory backup). */
    public static void writeUpdateZipFromBytes(byte[] updateBytes, InputStream mcuapp, File zipFile) throws IOException {
        File parent = zipFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            byte[] buf = new byte[65536];
            zos.putNextEntry(fixedEntry("mcuapp.bin"));
            int n;
            while ((n = mcuapp.read(buf)) > 0) zos.write(buf, 0, n);
            zos.closeEntry();
            zos.putNextEntry(fixedEntry("update.bin"));
            ByteArrayInputStream bis = new ByteArrayInputStream(updateBytes);
            while ((n = bis.read(buf)) > 0) zos.write(buf, 0, n);
            zos.closeEntry();
        } finally {
            try { mcuapp.close(); } catch (Exception ignored) {}
        }
    }

    /** Pack built-in v5.0 HW-JPEG display engine (base_v5_update.bin + mcuapp.bin) into a flashable zip. */
    public static void packV5FromAssets(android.content.Context ctx, File zipFile) throws IOException {
        File parent = zipFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream mcuapp = ctx.getAssets().open("mcuapp.bin");
             InputStream upd = ctx.getAssets().open("base_v5_update.bin");
             ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            byte[] buf = new byte[65536];
            int n;
            zos.putNextEntry(fixedEntry("mcuapp.bin"));
            while ((n = mcuapp.read(buf)) > 0) zos.write(buf, 0, n);
            zos.closeEntry();
            zos.putNextEntry(fixedEntry("update.bin"));
            while ((n = upd.read(buf)) > 0) zos.write(buf, 0, n);
            zos.closeEntry();
        }
    }
}

