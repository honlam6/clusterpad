package com.clusterpad;

/**
 * Pure-Java wallpaper optics helpers: perceptual luminance sampling and fast Gaussian-like blur
 * (3-pass separable box blur over ARGB int arrays). Used by the 5-layer wallpaper pipeline and
 * by WallpaperManager on both Android and the JVM preview renderer (one-off, never per frame).
 */
public final class WallpaperOptics {
    private WallpaperOptics() {}

    /** Average perceptual luminance L = 0.299R + 0.587G + 0.114B normalized to 0..1. */
    public static float averageLuminance(int[] px, int w, int h) {
        if (px == null || w <= 0 || h <= 0) return 0.5f;
        int stepX = Math.max(1, w / 32);
        int stepY = Math.max(1, h / 12);
        double sum = 0;
        int n = 0;
        int max = Math.min(px.length, w * h);
        for (int y = 0; y < h; y += stepY) {
            int row = y * w;
            for (int x = 0; x < w; x += stepX) {
                int i = row + x;
                if (i >= max) continue;
                int c = px[i];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                sum += 0.299 * r + 0.587 * g + 0.114 * b;
                n++;
            }
        }
        return n == 0 ? 0.5f : (float) (sum / (n * 255.0));
    }

    /** Blurs RGB channels of ARGB pixels (radius 0 returns a copy). Alpha preserved. */
    public static int[] stackBlur(int[] src, int w, int h, int radius) {
        if (src == null) return null;
        int[] out = src.clone();
        if (radius <= 0 || w <= 1 || h <= 1) return out;
        int r = Math.min(64, radius);
        int[] tmp = new int[w * h];
        for (int pass = 0; pass < 3; pass++) {
            for (int ch = 0; ch < 3; ch++) boxBlurH(out, tmp, w, h, r, ch);
            for (int ch = 0; ch < 3; ch++) boxBlurV(tmp, out, w, h, r, ch);
        }
        return out;
    }

    private static int channel(int c, int ch) {
        return (c >>> (16 - ch * 8)) & 0xFF;
    }

    private static int setChannel(int c, int ch, int v) {
        int shift = 16 - ch * 8;
        return (c & ~(0xFF << shift)) | ((v & 0xFF) << shift);
    }

    private static void boxBlurH(int[] src, int[] dst, int w, int h, int r, int ch) {
        int win = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sum = 0;
            for (int x = -r; x <= r; x++) sum += channel(src[row + clamp(x, 0, w - 1)], ch);
            for (int x = 0; x < w; x++) {
                dst[row + x] = setChannel(src[row + x], ch, sum / win);
                sum -= channel(src[row + clamp(x - r, 0, w - 1)], ch);
                sum += channel(src[row + clamp(x + r + 1, 0, w - 1)], ch);
            }
        }
    }

    private static void boxBlurV(int[] src, int[] dst, int w, int h, int r, int ch) {
        int win = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int sum = 0;
            for (int y = -r; y <= r; y++) sum += channel(src[clamp(y, 0, h - 1) * w + x], ch);
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = setChannel(src[y * w + x], ch, sum / win);
                sum -= channel(src[clamp(y - r, 0, h - 1) * w + x], ch);
                sum += channel(src[clamp(y + r + 1, 0, h - 1) * w + x], ch);
            }
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
