package com.clusterpad;

import java.nio.ByteBuffer;

/**
 * Pure-Java screen frame converter (host-testable): converts an RGBA/RGBX/BGRA
 * source frame (ImageReader plane or raw `screencap` buffer) into the cluster's
 * 1280x480 RGB565 little-endian mirror payload.
 *
 * Source bytes are in memory order R,G,B,A (standard Android RGBA_8888). The
 * cluster bitmap is standard RGB565 (RRRRRGGGGGGBBBBB in LE uint16), so the old
 * direct-int shift (which took blue as red) is intentionally corrected here.
 */
public final class ScreenFrameConverter {
    private ScreenFrameConverter() {}

    public static final int OUT_W = 1280;
    public static final int OUT_H = 480;
    public static final int OUT_RGB565_BYTES = OUT_W * OUT_H * 2;

    /**
     * @param src         source buffer (absolute reads only; position is not modified)
     * @param base        byte offset of first pixel
     * @param srcW,srcH   source dimensions in pixels
     * @param rowStride   source bytes per row
     * @param pixelStride bytes per pixel (usually 4)
     * @param rx,ry,rw,rh normalized source region [0..1]
     * @param flatten     true = stretch region to full 1280x480; false = keep aspect + black bars
     * @param swapRB      compensate red/blue swap if the head unit reports BGR
     * @param out         destination array, writes OUT_RGB565_BYTES at outOff
     */
    public static void convert(ByteBuffer src, int base, int srcW, int srcH, int rowStride, int pixelStride,
                               float rx, float ry, float rw, float rh,
                               boolean flatten, boolean swapRB,
                               byte[] out, int outOff) {
        if (src == null || out == null || srcW <= 0 || srcH <= 0 || rowStride <= 0 || pixelStride < 3) {
            throw new IllegalArgumentException("invalid frame params");
        }
        if (out.length < outOff + OUT_RGB565_BYTES) throw new IllegalArgumentException("output too small");
        int x0 = PixelOps.clamp(Math.round(PixelOps.clampf(rx, 0f, 1f) * srcW), 0, srcW - 1);
        int y0 = PixelOps.clamp(Math.round(PixelOps.clampf(ry, 0f, 1f) * srcH), 0, srcH - 1);
        int rwPx = PixelOps.clamp(Math.round(PixelOps.clampf(rw, 0.0001f, 1f) * srcW), 1, srcW - x0);
        int rhPx = PixelOps.clamp(Math.round(PixelOps.clampf(rh, 0.0001f, 1f) * srcH), 1, srcH - y0);

        int dstLeft = 0, dstTop = 0, dstW = OUT_W, dstH = OUT_H;
        if (!flatten) {
            float scale = Math.min(OUT_W / (float) rwPx, OUT_H / (float) rhPx);
            dstW = Math.max(1, Math.min(OUT_W, Math.round(rwPx * scale)));
            dstH = Math.max(1, Math.min(OUT_H, Math.round(rhPx * scale)));
            dstLeft = (OUT_W - dstW) / 2;
            dstTop = (OUT_H - dstH) / 2;
        }
        int dstRight = dstLeft + dstW, dstBottom = dstTop + dstH;

        // Precompute source x per output column inside the image region.
        int[] sxOf = new int[Math.max(1, dstW)];
        for (int x = 0; x < dstW; x++) {
            sxOf[x] = x0 + (int) ((long) x * rwPx / dstW);
        }
        for (int y = 0; y < OUT_H; y++) {
            int rowOff = outOff + y * OUT_W * 2;
            if (y < dstTop || y >= dstBottom) {
                for (int i = 0; i < OUT_W * 2; i++) out[rowOff + i] = 0;
                continue;
            }
            int sy = y0 + (int) ((long) (y - dstTop) * rhPx / dstH);
            int srcRow = base + sy * rowStride;
            int i = rowOff;
            for (int x = 0; x < dstLeft; x++) {
                out[i++] = 0; out[i++] = 0;
            }
            for (int x = 0; x < dstW; x++) {
                int idx = srcRow + sxOf[x] * pixelStride;
                int r = src.get(idx) & 0xFF;
                int g = src.get(idx + 1) & 0xFF;
                int b = src.get(idx + 2) & 0xFF;
                if (swapRB) { int t = r; r = b; b = t; }
                int v = ((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3);
                out[i++] = (byte) v;
                out[i++] = (byte) (v >> 8);
            }
            for (int x = dstRight; x < OUT_W; x++) {
                out[i++] = 0; out[i++] = 0;
            }
        }
    }

    /** Normalize a crop-spec (center/zoom cover crop for target aspect) into a source region. */
    public static float[] regionFromCropSpec(float cx, float cy, float zoom, int srcW, int srcH,
                                             int targetW, int targetH) {
        zoom = PixelOps.clampf(zoom, 1f, 4f);
        float cover = Math.max(targetW / (float) srcW, targetH / (float) srcH) * zoom;
        float visW = targetW / cover, visH = targetH / cover;
        float halfW = visW / 2f, halfH = visH / 2f;
        float px = PixelOps.clampf(PixelOps.clampf(cx, 0f, 1f) * srcW, halfW, srcW - halfW);
        float py = PixelOps.clampf(PixelOps.clampf(cy, 0f, 1f) * srcH, halfH, srcH - halfH);
        float left = (px - halfW) / srcW, top = (py - halfH) / srcH;
        return new float[]{
                PixelOps.clampf(left, 0f, 1f),
                PixelOps.clampf(top, 0f, 1f),
                PixelOps.clampf(visW / srcW, 0.01f, 1f),
                PixelOps.clampf(visH / srcH, 0.01f, 1f)
        };
    }

    /** Approximate inverse for re-opening the crop editor; regions off the 8:3 aspect center-cover. */
    public static float[] cropSpecFromRegion(float rx, float ry, float rw, float rh, int srcW, int srcH,
                                             int targetW, int targetH) {
        float cover = Math.max(targetW / (float) srcW, targetH / (float) srcH);
        float visW = Math.max(1f, rw * srcW), visH = Math.max(1f, rh * srcH);
        float zW = targetW / (cover * visW), zH = targetH / (cover * visH);
        float zoom = PixelOps.clampf((zW + zH) / 2f, 1f, 4f);
        float cx = PixelOps.clampf(rx + rw / 2f, 0f, 1f);
        float cy = PixelOps.clampf(ry + rh / 2f, 0f, 1f);
        return new float[]{cx, cy, zoom};
    }
}
