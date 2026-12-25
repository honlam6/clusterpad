package com.clusterpad;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

/** Host JVM tests for pure-Java modules (no Android runtime required). */
public class TestPureModules {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new RuntimeException("FAIL: " + msg);
    }

    private static int rgb565(int r, int g, int b) {
        return ((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3);
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static void main(String[] args) {
        testPng();
        testPixelOps();
        testScreencapParser();
        testScreenConverter();
        testVideoEncoderV3();
        System.out.println("ALL PURE MODULE TESTS OK");
    }

    private static void testPng() {
        int w = 333, h = 211;
        int[] px = new int[w * h];
        Random r = new Random(42);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int alpha = (x == 0 && y == 0) ? 0 : (x == w - 1 && y == h - 1) ? 128 : 255;
                px[y * w + x] = (alpha << 24) | (((x * 7) & 255) << 16) | (((y * 11) & 255) << 8) | ((x + y) & 255);
            }
        }
        try {
            byte[] png = PngCodec.encodeRgba(px, w, h);
            PngCodec.Info info = PngCodec.inspect(png);
            check(info.ok() && info.isRgba8() && info.width == w && info.height == h, "png inspect " + info);
            byte[] bad = png.clone();
            bad[bad.length / 2] ^= 0x55;
            check(!PngCodec.inspect(bad).ok(), "png corruption not detected");
            check(!PngCodec.inspect(java.util.Arrays.copyOf(png, png.length - 5)).ok(), "png truncation not detected");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void testPixelOps() {
        int[] neutral = {0xFF102030};
        PixelOps.adjustColor(neutral, 0, 0, 100);
        check(neutral[0] == 0xFF102030, "neutral changed");
        int[] b = {0xFF102030};
        PixelOps.adjustColor(b, 50, 0, 100);
        check(((b[0] >> 16) & 255) == 0x10 + 100 && ((b[0] >>> 24) & 255) == 255, "brightness/alpha");
        int[] c = {0xFF808080};
        PixelOps.adjustColor(c, 0, 50, 100);
        check(((c[0] >> 16) & 255) == 128, "contrast center");
        int[] s = {0xFFFF0000};
        PixelOps.adjustColor(s, 0, 0, 0);
        int r0 = (s[0] >> 16) & 255, g0 = (s[0] >> 8) & 255, b0 = s[0] & 255;
        check(r0 == g0 && g0 == b0, "saturation 0 not gray");
    }

    private static byte[] screencap(int w, int h, int header, int stride, int fmt) {
        byte[] raw = new byte[header + stride * h];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, w); bb.putInt(4, h); bb.putInt(8, fmt);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int o = header + y * stride + x * 4;
                if (x < w / 2) { raw[o] = (byte) 255; } else { raw[o + 2] = (byte) 255; }
                if (y < h / 2) raw[o + 1] = (byte) 200;
                raw[o + 3] = (byte) 255;
            }
        }
        return raw;
    }

    private static void testScreencapParser() {
        int w = 2325, h = 1280;
        byte[] raw12 = screencap(w, h, 12, w * 4, 1);
        ScreencapRaw.Info a = ScreencapRaw.parse(raw12);
        check(a.ok() && a.width == w && a.height == h && a.headerBytes == 12 && a.rowStride == w * 4, "parse12 " + a.describe());
        int stride16 = (w * 4 + 63) & ~63;
        byte[] raw16 = screencap(w, h, 16, stride16, 1);
        ScreencapRaw.Info b = ScreencapRaw.parse(raw16);
        check(b.ok() && b.headerBytes == 16 && b.rowStride == stride16, "parse16 " + b.describe());
        byte[] bad = java.util.Arrays.copyOf(raw12, raw12.length - 7);
        check(!ScreencapRaw.parse(bad).ok(), "bad length not detected");
    }

    private static void testScreenConverter() {
        int sw = 2325, sh = 1280, stride = sw * 4;
        byte[] raw = screencap(sw, sh, 12, stride, 1);
        // flatten full-screen: top-left red+green, top-right blue+green, bottom-left red
        byte[] out = new byte[ScreenFrameConverter.OUT_RGB565_BYTES];
        long t = System.currentTimeMillis();
        ScreenFrameConverter.convert(ByteBuffer.wrap(raw), 12, sw, sh, stride, 4,
                0, 0, 1, 1, true, false, out, 0);
        long dt = System.currentTimeMillis() - t;
        check(le16(out, 0) == rgb565(255, 200, 0), "top-left color/order " + Integer.toHexString(le16(out, 0)));
        check(le16(out, 1279 * 2) == rgb565(0, 200, 255), "top-right color/order");
        check(le16(out, 479 * 1280 * 2) == rgb565(255, 0, 0), "bottom-left color/order");
        // swap RB
        byte[] outSwap = new byte[ScreenFrameConverter.OUT_RGB565_BYTES];
        ScreenFrameConverter.convert(ByteBuffer.wrap(raw), 12, sw, sh, stride, 4,
                0, 0, 1, 1, true, true, outSwap, 0);
        check(le16(outSwap, 0) == rgb565(0, 200, 255), "swapRB");
        // fit letterbox: black bars on left/right
        byte[] fit = new byte[ScreenFrameConverter.OUT_RGB565_BYTES];
        ScreenFrameConverter.convert(ByteBuffer.wrap(raw), 12, sw, sh, stride, 4,
                0, 0, 1, 1, false, false, fit, 0);
        check(le16(fit, 0) == 0, "fit bar not black");
        // crop left quarter region and flatten
        byte[] crop = new byte[ScreenFrameConverter.OUT_RGB565_BYTES];
        ScreenFrameConverter.convert(ByteBuffer.wrap(raw), 12, sw, sh, stride, 4,
                0, 0, 0.25f, 0.5f, true, false, crop, 0);
        check(le16(crop, 0) == rgb565(255, 200, 0), "crop top-left");
        check(le16(crop, 1279 * 2) == rgb565(255, 200, 0), "crop right edge should still be red");
        // region from crop specs
        float[] reg = ScreenFrameConverter.regionFromCropSpec(0.5f, 0.5f, 1f, sw, sh, 1280, 480);
        check(reg[2] > 0.99f && Math.abs(reg[3] - 0.681f) < 0.02f, "regionFromCropSpec " + java.util.Arrays.toString(reg));
        System.out.println("ScreenFrameConverter OK (" + dt + " ms for 1280x480)");
    }

    private static void testVideoEncoderV3() {
        int w = VideoEncoderV3.PIP_W, h = VideoEncoderV3.PIP_H;
        short[] f1 = new short[w * h];
        short[] f2 = new short[w * h];
        short bg = (short) rgb565(16, 26, 44);
        short road = (short) rgb565(48, 162, 255);
        java.util.Arrays.fill(f1, bg);
        java.util.Arrays.fill(f2, bg);
        // Draw road line across f1 & f2, then change only 1 tile in f2
        for (int y = 0; y < h; y++) { f1[y * w + 240] = road; f2[y * w + 240] = road; }
        for (int y = 64; y < 96; y++) {
            for (int x = 64; x < 96; x++) f2[y * w + x] = (short) rgb565(255, 80, 80);
        }
        // 1. Keyframe encodes cleanly and compresses huge flat map dramatically
        byte[] key = VideoEncoderV3.encodeTileDeltaRle16(f1, null, w, h, true);
        check(key != null && key.length > 6 && key.length < 15000, "tile keyframe size=" + (key == null ? -1 : key.length));
        // 2. Identical frame returns empty array (0 network traffic!)
        byte[] same = VideoEncoderV3.encodeTileDeltaRle16(f1, f1, w, h, false);
        check(same != null && same.length == 0, "identical frame should skip");
        // 3. Single dirty tile delta is tiny (< 100 B!)
        byte[] delta = VideoEncoderV3.encodeTileDeltaRle16(f2, f1, w, h, false);
        check(delta != null && delta.length > 10 && delta.length < 200, "single tile delta=" + (delta == null ? -1 : delta.length));
        check(le16(delta, 4) == 1, "expected exactly 1 dirty tile, got " + le16(delta, 4));
        // 4. UDP chunking + header verification
        byte[] fakeJpeg = new byte[12000];
        for (int i = 0; i < fakeJpeg.length; i++) fakeJpeg[i] = (byte) (i * 31);
        byte[] wrapped = VideoEncoderV3.wrapJpegFrame(w, h, fakeJpeg);
        check(wrapped != null && wrapped.length == 4 + fakeJpeg.length, "wrapJpegFrame");
        java.util.List<byte[]> pkts = VideoEncoderV3.chunkUdp(42, VideoEncoderV3.FMT_JPEG, 0, wrapped);
        check(pkts != null && pkts.size() == 9, "expected 9 UDP chunks, got " + (pkts == null ? -1 : pkts.size()));
        int reasm = 0;
        for (int i = 0; i < pkts.size(); i++) {
            byte[] p = pkts.get(i);
            check(p[0] == 'C' && p[1] == 'P' && p[2] == 'V' && p[3] == '3', "CPV3 magic");
            check(le16(p, 4) == 42 && le16(p, 6) == i && le16(p, 8) == pkts.size(), "chunk hdr");
            check(p[10] == VideoEncoderV3.FMT_JPEG, "fmt=7");
            check(le16(p, 12) == reasm, "chunk offset");
            reasm += p.length - VideoEncoderV3.UDP_HDR_BYTES;
        }
        check(reasm == wrapped.length, "UDP reassembled size mismatch");
        System.out.println("VideoEncoderV3 OK (key=" + key.length + "B, 1-tile-delta=" + delta.length + "B, udpChunks=" + pkts.size() + ")");
    }
}
