package com.clusterpad;

import android.graphics.Bitmap;

import java.nio.ByteBuffer;

/**
 * Optional WP7 native JPEG encoder (libcp_jpeg.so): baseline JPEG with 4:2:2 / 4:4:4 chroma
 * (no 4:2:0 half-resolution chroma smear on thin colored lines and small map text).
 * Gracefully degrades to Bitmap.compress (Q92 4:2:0) when the native library is not packaged
 * or the device decoder rejects a 4:2:2 frame.
 */
public final class NativeJpeg {
    public static final int CHROMA_422 = 0;
    public static final int CHROMA_444 = 1;
    private static final boolean LOADED;
    private static ByteBuffer pixelBuf;

    static {
        boolean ok = false;
        try {
            System.loadLibrary("cp_jpeg");
            ok = true;
        } catch (Throwable ignored) {
        }
        LOADED = ok;
    }

    private NativeJpeg() {}

    public static boolean available() {
        return LOADED;
    }

    private static native int encodeSharpJpeg(ByteBuffer argb, int w, int h, int q, byte[] out);
    private static native int encodeSharpJpeg444(ByteBuffer argb, int w, int h, int q, byte[] out);

    /**
     * Encodes an ARGB_8888 Bitmap into out (caller provides >= 280KB buffer).
     * Returns the JPEG byte length, or -1 if unavailable/failed (caller falls back to Bitmap.compress).
     * Input memory layout of Bitmap.copyPixelsToBuffer is BGRA on little-endian Android devices.
     */
    public static synchronized int encode(Bitmap bm, int quality, int chromaMode, byte[] out) {
        if (!LOADED || bm == null || bm.isRecycled() || out == null) return -1;
        try {
            int w = bm.getWidth(), h = bm.getHeight();
            if (w <= 0 || h <= 0) return -1;
            int need = w * h * 4;
            if (pixelBuf == null || pixelBuf.capacity() < need) {
                pixelBuf = ByteBuffer.allocateDirect(need);
            }
            pixelBuf.clear();
            bm.copyPixelsToBuffer(pixelBuf);
            pixelBuf.flip();
            int len = chromaMode == CHROMA_444
                    ? encodeSharpJpeg444(pixelBuf, w, h, quality, out)
                    : encodeSharpJpeg(pixelBuf, w, h, quality, out);
            return (len > 0 && len <= out.length) ? len : -1;
        } catch (Throwable t) {
            return -1;
        }
    }
}
