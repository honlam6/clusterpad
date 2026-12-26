package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.ExifInterface;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * Unified image pipeline for all cluster assets:
 *  - format sniffing by magic bytes (PNG/JPEG/WebP/GIF/BMP) instead of trusting extensions;
 *  - EXIF orientation + sRGB decode, bounds/sample/OOM protection;
 *  - manual/automatic 1280x480 wallpaper crop with brightness/contrast/saturation;
 *  - 8-bit RGBA PNG output via PngCodec (never palette / 16-bit / RGB variants);
 *  - exact-size icon/car-layer normalization preserving alpha;
 *  - atomic file writes so a failed import never corrupts existing assets.
 */
public final class ImagePipeline {
    private ImagePipeline() {}

    public static final int WALLPAPER_W = 1280;
    public static final int WALLPAPER_H = 480;
    public static final int ICON_SIZE = 256;
    public static final int MAX_SOURCE_PIXELS = 160_000_000;

    public static final String KEY_BRIGHTNESS = "wp_brightness";
    public static final String KEY_CONTRAST = "wp_contrast";
    public static final String KEY_SATURATION = "wp_saturation";

    // ------------------------------------------------------------ prefs models
    public static final class CropSpec {
        public float cx = 0.5f, cy = 0.5f, zoom = 1f;

        public CropSpec() {}

        public CropSpec(float cx, float cy, float zoom) {
            this.cx = cx; this.cy = cy; this.zoom = zoom;
            clamp();
        }

        public void clamp() {
            cx = PixelOps.clampf(cx, 0f, 1f);
            cy = PixelOps.clampf(cy, 0f, 1f);
            zoom = PixelOps.clampf(zoom, 1f, 4f);
        }

        public String format() {
            return String.format(Locale.US, "%.4f,%.4f,%.3f", cx, cy, zoom);
        }

        public static CropSpec parse(String raw) {
            CropSpec s = new CropSpec();
            if (raw == null) return s;
            String[] p = raw.split(",");
            if (p.length != 3) return s;
            try {
                s.cx = Float.parseFloat(p[0].trim());
                s.cy = Float.parseFloat(p[1].trim());
                s.zoom = Float.parseFloat(p[2].trim());
            } catch (Exception ignored) {}
            s.clamp();
            return s;
        }
    }

    public static final class ColorAdj {
        public int brightness = 0;   // -50..50
        public int contrast = 0;     // -50..50
        public int saturation = 100; // 0..200

        public boolean isNeutral() { return brightness == 0 && contrast == 0 && saturation == 100; }
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    public static ColorAdj loadAdj(Context ctx) {
        ColorAdj a = new ColorAdj();
        SharedPreferences p = sp(ctx);
        a.brightness = PixelOps.clamp(p.getInt(KEY_BRIGHTNESS, 0), -50, 50);
        a.contrast = PixelOps.clamp(p.getInt(KEY_CONTRAST, 0), -50, 50);
        a.saturation = PixelOps.clamp(p.getInt(KEY_SATURATION, 100), 0, 200);
        return a;
    }

    public static void saveAdj(Context ctx, ColorAdj a) {
        sp(ctx).edit()
                .putInt(KEY_BRIGHTNESS, PixelOps.clamp(a.brightness, -50, 50))
                .putInt(KEY_CONTRAST, PixelOps.clamp(a.contrast, -50, 50))
                .putInt(KEY_SATURATION, PixelOps.clamp(a.saturation, 0, 200))
                .apply();
    }

    public static CropSpec loadCropSpec(Context ctx, String slot) {
        return CropSpec.parse(sp(ctx).getString("wp_" + slot + "_crop", null));
    }

    public static void saveCropSpec(Context ctx, String slot, CropSpec spec) {
        spec.clamp();
        sp(ctx).edit().putString("wp_" + slot + "_crop", spec.format()).apply();
    }

    // ------------------------------------------------------------ format / decode
    /** Sniff image type from magic bytes; returns PNG/JPEG/WEBP/GIF/BMP or null (or HEIC for clear error). */
    public static String detectFormat(File f) {
        if (f == null || !f.isFile()) return null;
        byte[] b = new byte[16];
        int n;
        try (InputStream in = new FileInputStream(f)) {
            n = in.read(b);
        } catch (Exception e) {
            return null;
        }
        if (n >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "PNG";
        if (n >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "JPEG";
        if (n >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "WEBP";
        if (n >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return "GIF";
        if (n >= 2 && b[0] == 'B' && b[1] == 'M') return "BMP";
        return null;
    }

    public static boolean isHeicFormat(File f) {
        if (f == null || !f.isFile()) return false;
        byte[] b = new byte[16];
        int n;
        try (InputStream in = new FileInputStream(f)) {
            n = in.read(b);
        } catch (Exception e) {
            return false;
        }
        if (n >= 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
            String brand = new String(b, 8, 4, java.nio.charset.StandardCharsets.US_ASCII).toLowerCase(java.util.Locale.US);
            return brand.equals("heic") || brand.equals("heix") || brand.equals("hevc")
                    || brand.equals("hevx") || brand.equals("heim") || brand.equals("mif1")
                    || brand.equals("msf1");
        }
        return false;
    }

    public static int[] imageSize(File f) throws IOException {
        if (f == null || !f.isFile()) throw new IOException("文件不存在");
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("图片损坏或格式不受支持: " + f.getName());
        }
        return new int[]{bounds.outWidth, bounds.outHeight};
    }

    /**
     * Decode a source image with EXIF rotation applied, sRGB color space and
     * bounds-safe downsampling. maxDim <= 0 means no sampling.
     */
    public static Bitmap decodeOriented(File f, int maxDim) throws IOException {
        if (f == null || !f.isFile()) throw new IOException("文件不存在");
        String fmt = detectFormat(f);
        if (fmt == null) {
            if (isHeicFormat(f)) {
                throw new IOException("检测到 iPhone HEIC/HEIF 格式，车机暂不支持；请在手机相册截图或改为 JPG/PNG 后再上传");
            }
            throw new IOException("不支持的图片格式（支持 PNG/JPG/WebP/GIF/BMP）");
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        int ow = bounds.outWidth, oh = bounds.outHeight;
        if (ow <= 0 || oh <= 0) throw new IOException("图片损坏或无法解码: " + f.getName());
        if ((long) ow * oh > MAX_SOURCE_PIXELS) throw new IOException("图片分辨率过大: " + ow + "x" + oh);

        int effectiveMax = maxDim > 0 ? maxDim : 4096;
        int sample = 1;
        while (ow / sample > effectiveMax || oh / sample > effectiveMax) sample *= 2;
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
        opt.inScaled = false;
        opt.inDither = false;
        try {
            opt.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
        } catch (Throwable ignored) {}
        Bitmap bmp;
        try {
            bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
        } catch (OutOfMemoryError oom) {
            throw new IOException("图片过大，内存不足");
        } catch (Throwable t) {
            throw new IOException("图片解码失败: " + t.getMessage());
        }
        if (bmp == null) throw new IOException("图片解码失败（文件可能损坏）");
        Bitmap rotated = applyExifOrientation(bmp, f);
        return rotated;
    }

    private static Bitmap applyExifOrientation(Bitmap src, File f) {
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try {
            ExifInterface exif = new ExifInterface(f.getAbsolutePath());
            orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (Throwable ignored) {}
        if (orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED) {
            return src;
        }
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.setScale(-1f, 1f); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.setRotate(180f); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.setScale(1f, -1f); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: m.setRotate(90f); m.postScale(-1f, 1f); break;
            case ExifInterface.ORIENTATION_ROTATE_90: m.setRotate(90f); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: m.setRotate(270f); m.postScale(-1f, 1f); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.setRotate(270f); break;
            default: return src;
        }
        try {
            Bitmap out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (out == null) return src;
            if (out != src) src.recycle();
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    /** Decode an already-normalized PNG (no sampling, no EXIF) for preview. */
    public static Bitmap decodeCanonical(File f) {
        if (f == null || !f.isFile()) return null;
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
        opt.inScaled = false;
        try {
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ render / encode
    /** Crop a source bitmap to 1280x480 with cover/zoom/center and apply color adjustment. */
    public static Bitmap renderWallpaper(Bitmap src, CropSpec spec, ColorAdj adj) throws IOException {
        if (src == null) throw new IOException("壁纸源图为空");
        if (spec == null) spec = new CropSpec();
        if (adj == null) adj = new ColorAdj();
        spec.clamp();
        int sw = src.getWidth(), sh = src.getHeight();
        if (sw <= 0 || sh <= 0) throw new IOException("壁纸源图尺寸无效");
        float cover = Math.max(WALLPAPER_W / (float) sw, WALLPAPER_H / (float) sh);
        float scale = cover * spec.zoom;
        float visW = WALLPAPER_W / scale;
        float visH = WALLPAPER_H / scale;
        float halfW = visW / 2f, halfH = visH / 2f;
        float cx = PixelOps.clampf(spec.cx * sw, halfW, sw - halfW);
        float cy = PixelOps.clampf(spec.cy * sh, halfH, sh - halfH);
        int rw = Math.max(1, Math.min(sw, Math.round(visW)));
        int rh = Math.max(1, Math.min(sh, Math.round(visH)));
        int left = PixelOps.clamp(Math.round(cx - halfW), 0, Math.max(0, sw - rw));
        int top = PixelOps.clamp(Math.round(cy - halfH), 0, Math.max(0, sh - rh));

        Bitmap out = Bitmap.createBitmap(WALLPAPER_W, WALLPAPER_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.BLACK); // flatten any source alpha onto opaque black
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(src, new Rect(left, top, left + rw, top + rh),
                new Rect(0, 0, WALLPAPER_W, WALLPAPER_H), p);
        if (!adj.isNeutral()) {
            int[] px = new int[WALLPAPER_W * WALLPAPER_H];
            out.getPixels(px, 0, WALLPAPER_W, 0, 0, WALLPAPER_W, WALLPAPER_H);
            PixelOps.adjustColor(px, adj.brightness, adj.contrast, adj.saturation);
            out.setPixels(px, 0, WALLPAPER_W, 0, 0, WALLPAPER_W, WALLPAPER_H);
        }
        return out;
    }

    /** Always encodes 8-bit RGBA PNG (color type 6) and self-validates. */
    public static byte[] encodeRgbaPng(Bitmap bmp) throws IOException {
        if (bmp == null) throw new IOException("位图为空");
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        return PngCodec.encodeRgba(px, w, h);
    }

    public static void writePngAtomic(File dst, Bitmap bmp) throws IOException {
        atomicWrite(dst, encodeRgbaPng(bmp));
    }

    /** Normalize a drive-mode icon: EXIF-oriented, center-square cover, 256x256 RGBA, alpha preserved. */
    public static Bitmap normalizeIcon(File src, int size) throws IOException {
        // Sample based on SHORT edge so wide/tall banner logos don't lose center-crop detail
        int[] dims = imageSize(src);
        int shortEdge = Math.min(dims[0], dims[1]);
        int longEdge = Math.max(dims[0], dims[1]);
        int targetMin = Math.max(size * 2, 512);
        int maxDim = shortEdge > targetMin
                ? Math.min(4096, Math.max(targetMin, (int) ((long) longEdge * targetMin / Math.max(1, shortEdge))))
                : Math.min(4096, Math.max(longEdge, targetMin));
        Bitmap in = decodeOriented(src, maxDim);
        try {
            int sw = in.getWidth(), sh = in.getHeight();
            int s = Math.min(sw, sh);
            int left = (sw - s) / 2, top = (sh - s) / 2;
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(in, new Rect(left, top, left + s, top + s), new Rect(0, 0, size, size), p);
            return out;
        } finally {
            in.recycle();
        }
    }

    /** Normalize one car-model layer to the exact canvas size; preserve alpha, center-fit if aspect differs. */
    public static Bitmap normalizeCarLayer(File src, int wantW, int wantH) throws IOException {
        if (wantW <= 0 || wantH <= 0) throw new IOException("目标尺寸无效");
        Bitmap in = decodeOriented(src, Math.max(wantW, wantH) * 4);
        try {
            int sw = in.getWidth(), sh = in.getHeight();
            Bitmap out = Bitmap.createBitmap(wantW, wantH, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            if (sw == wantW && sh == wantH) {
                c.drawBitmap(in, 0, 0, p);
            } else {
                float scale = Math.min(wantW / (float) sw, wantH / (float) sh);
                int dw = Math.max(1, Math.round(sw * scale));
                int dh = Math.max(1, Math.round(sh * scale));
                int left = (wantW - dw) / 2, top = (wantH - dh) / 2;
                c.drawBitmap(in, null, new Rect(left, top, left + dw, top + dh), p);
            }
            return out;
        } finally {
            in.recycle();
        }
    }

    // ------------------------------------------------------------ validation / io
    private static byte[] readAllLimited(File f, long max) throws IOException {
        long len = f.length();
        if (len <= 0) throw new IOException("文件为空: " + f.getName());
        if (len > max) throw new IOException("文件过大: " + len + " B");
        byte[] b = new byte[(int) len];
        int off = 0, n;
        try (InputStream in = new FileInputStream(f)) {
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
        }
        if (off != b.length) throw new IOException("文件读取不完整");
        return b;
    }

    /** Returns null when f is a valid RGBA8 PNG of exact size, else a readable error. */
    public static String validateRgbaPng(File f, int wantW, int wantH) {
        try {
            byte[] data = readAllLimited(f, 30L * 1024 * 1024);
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

    public static String validateCanonicalWallpaper(File f) {
        return validateRgbaPng(f, WALLPAPER_W, WALLPAPER_H);
    }

    public static void atomicWrite(File dst, byte[] data) throws IOException {
        File target = dst.getAbsoluteFile();
        File tmp = AtomicFiles.createSiblingTemp(target, "img");
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
                out.flush();
                try { out.getFD().sync(); } catch (Exception ignored) {}
            }
            AtomicFiles.moveReplace(tmp, target);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
    }

    public static void atomicCopy(File src, File dst) throws IOException {
        byte[] data = readAllLimited(src, 60L * 1024 * 1024);
        atomicWrite(dst, data);
    }

    /** Human-readable source description, e.g. "JPEG 4032×3024". */
    public static String describe(File f) {
        try {
            String fmt = detectFormat(f);
            int[] sz = imageSize(f);
            return (fmt == null ? "未知" : fmt) + " " + sz[0] + "×" + sz[1];
        } catch (Exception e) {
            return "未知";
        }
    }
}
