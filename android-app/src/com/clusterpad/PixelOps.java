package com.clusterpad;

/**
 * Pure-Java pixel transforms (host-testable, no Android dependencies).
 * Color adjustment is applied to rendered 1280x480 wallpapers in one linear pass.
 */
public final class PixelOps {
    private PixelOps() {}

    public static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static float clampf(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * Adjust brightness (-50..50), contrast (-50..50), saturation (0..200, 100=original)
     * in place. Alpha is preserved. No-op when all values are neutral.
     */
    public static void adjustColor(int[] px, int brightness, int contrast, int saturation) {
        if (px == null) return;
        int br = clamp(brightness, -50, 50) * 2;          // -100..100 offset
        int co = clamp(contrast, -50, 50);
        int sa = clamp(saturation, 0, 200);
        if (br == 0 && co == 0 && sa == 100) return;
        float cf = 1f + co / 100f;                        // 0.5..1.5
        float sf = sa / 100f;                             // 0..2
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int a = (c >>> 24) & 0xFF;
            float r = (c >>> 16) & 0xFF;
            float g = (c >>> 8) & 0xFF;
            float b = c & 0xFF;
            r = (r + br - 128f) * cf + 128f;
            g = (g + br - 128f) * cf + 128f;
            b = (b + br - 128f) * cf + 128f;
            float luma = 0.299f * r + 0.587f * g + 0.114f * b;
            r = luma + (r - luma) * sf;
            g = luma + (g - luma) * sf;
            b = luma + (b - luma) * sf;
            int ri = (int) (r + 0.5f);
            int gi = (int) (g + 0.5f);
            int bi = (int) (b + 0.5f);
            if (ri < 0) ri = 0; else if (ri > 255) ri = 255;
            if (gi < 0) gi = 0; else if (gi > 255) gi = 255;
            if (bi < 0) bi = 0; else if (bi > 255) bi = 255;
            px[i] = (a << 24) | (ri << 16) | (gi << 8) | bi;
        }
    }
}
