package com.clusterpad;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java ClusterPad v3.0 video encoder & UDP chunker (host-testable, zero Android deps).
 *
 * Wire formats matching firmware/cp_firmware.c byte-for-byte:
 *  - fmt 6 (Tile-Delta RLE-16 RGB565):
 *      [u16 w][u16 h][u16 tileCount]
 *      tile: [u16 tx][u16 ty][u16 tw][u16 th][u16 payloadBytes][rle16 stream...]
 *      rle16 token:
 *        (tag & 0x80) != 0 -> repeat (tag & 0x7F)+1 of next LE u16 pixel
 *        (tag & 0x80) == 0 -> literal (tag+1) LE u16 pixels
 *  - fmt 7 (Baseline JPEG -> RGB565):
 *      [u16 w][u16 h][jpeg bytes...]
 *  - UDP 10005 datagram packet (CPV3):
 *      [u32 magic 0x33565043][u16 frameId][u16 chunkIdx][u16 totalChunks]
 *      [u8 fmt][u8 flags][u16 byteOffset][payload <= 1380 B]
 */
public final class VideoEncoderV3 {
    public static final int FMT_RAW  = 5;
    public static final int FMT_TILE = 6;
    public static final int FMT_JPEG = 7;

    public static final int PIP_W = 480;
    public static final int PIP_H = 320;
    public static final int FULL_W = 800;
    public static final int FULL_H = 300;

    public static final int UDP_MAGIC = 0x33565043; // "CPV3" LE
    public static final int UDP_HDR_BYTES = 14;
    public static final int UDP_MAX_PAYLOAD = 1360; // safe under 1500 MTU (14+1360=1374 B)
    public static final int MAX_SLOT_BYTES = 65536;
    public static final int MAX_CHUNKS = 64;
    public static final int TILE_SIZE = 32;

    private VideoEncoderV3() {}

    /**
     * Encode dirty 32x32 tiles between prevRgb565 (may be null for keyframe) and currRgb565.
     * Returns null if encoded size exceeds MAX_SLOT_BYTES (caller should fall back to JPEG).
     */
    public static byte[] encodeTileDeltaRle16(short[] curr, short[] prev, int w, int h, boolean forceFull) {
        if (curr == null || curr.length < w * h || w <= 0 || h <= 0) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        // Reserve 6-byte header
        out.write(w & 0xFF); out.write((w >> 8) & 0xFF);
        out.write(h & 0xFF); out.write((h >> 8) & 0xFF);
        out.write(0); out.write(0); // placeholder for tileCount

        int tileCount = 0;
        byte[] tileBuf = new byte[TILE_SIZE * TILE_SIZE * 3 + 16];
        for (int ty = 0; ty < h; ty += TILE_SIZE) {
            int th = Math.min(TILE_SIZE, h - ty);
            for (int tx = 0; tx < w; tx += TILE_SIZE) {
                int tw = Math.min(TILE_SIZE, w - tx);
                if (!forceFull && prev != null && prev.length == curr.length
                        && tileEquals(curr, prev, w, tx, ty, tw, th)) {
                    continue;
                }
                int plen = rle16Tile(curr, w, tx, ty, tw, th, tileBuf);
                if (out.size() + 10 + plen > MAX_SLOT_BYTES) {
                    return null; // Too busy for lossless tile delta -> use JPEG!
                }
                out.write(tx & 0xFF); out.write((tx >> 8) & 0xFF);
                out.write(ty & 0xFF); out.write((ty >> 8) & 0xFF);
                out.write(tw & 0xFF); out.write((tw >> 8) & 0xFF);
                out.write(th & 0xFF); out.write((th >> 8) & 0xFF);
                out.write(plen & 0xFF); out.write((plen >> 8) & 0xFF);
                out.write(tileBuf, 0, plen);
                tileCount++;
            }
        }
        if (tileCount == 0) return new byte[0]; // Identical frame -> skip network send!
        byte[] res = out.toByteArray();
        res[4] = (byte) (tileCount & 0xFF);
        res[5] = (byte) ((tileCount >> 8) & 0xFF);
        return res;
    }

    private static boolean tileEquals(short[] a, short[] b, int stride, int tx, int ty, int tw, int th) {
        for (int y = 0; y < th; y++) {
            int row = (ty + y) * stride + tx;
            for (int x = 0; x < tw; x++) {
                if (a[row + x] != b[row + x]) return false;
            }
        }
        return true;
    }

    private static int rle16Tile(short[] img, int stride, int tx, int ty, int tw, int th, byte[] dst) {
        int n = tw * th;
        short[] flat = new short[n];
        int k = 0;
        for (int y = 0; y < th; y++) {
            int row = (ty + y) * stride + tx;
            System.arraycopy(img, row, flat, k, tw);
            k += tw;
        }
        int p = 0;
        int i = 0;
        while (i < n) {
            int run = 1;
            short v = flat[i];
            while (i + run < n && run < 128 && flat[i + run] == v) run++;
            if (run >= 3) {
                dst[p++] = (byte) (0x80 | (run - 1));
                dst[p++] = (byte) (v & 0xFF);
                dst[p++] = (byte) ((v >> 8) & 0xFF);
                i += run;
            } else {
                int litStart = i;
                int lit = 0;
                while (i < n && lit < 128) {
                    if (i + 2 < n && flat[i] == flat[i + 1] && flat[i] == flat[i + 2]) break;
                    i++;
                    lit++;
                }
                if (lit == 0) { lit = 1; i++; }
                dst[p++] = (byte) (lit - 1);
                for (int j = 0; j < lit; j++) {
                    short lv = flat[litStart + j];
                    dst[p++] = (byte) (lv & 0xFF);
                    dst[p++] = (byte) ((lv >> 8) & 0xFF);
                }
            }
        }
        return p;
    }

    /** Wrap raw Baseline JPEG bytes with [u16 w][u16 h] prefix matching cp_firmware.c fmt=7. */
    public static byte[] wrapJpegFrame(int w, int h, byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length == 0 || jpegBytes.length + 4 > MAX_SLOT_BYTES) return null;
        byte[] out = new byte[4 + jpegBytes.length];
        out[0] = (byte) (w & 0xFF);
        out[1] = (byte) ((w >> 8) & 0xFF);
        out[2] = (byte) (h & 0xFF);
        out[3] = (byte) ((h >> 8) & 0xFF);
        System.arraycopy(jpegBytes, 0, out, 4, jpegBytes.length);
        return out;
    }

    /** Split a compressed frame payload (<= 64 KB) into CPV3 UDP 10005 datagrams. */
    public static List<byte[]> chunkUdp(int frameId, int fmt, int flags, byte[] framePayload) {
        if (framePayload == null || framePayload.length == 0 || framePayload.length > MAX_SLOT_BYTES) return null;
        int totalChunks = (framePayload.length + UDP_MAX_PAYLOAD - 1) / UDP_MAX_PAYLOAD;
        if (totalChunks < 1 || totalChunks > MAX_CHUNKS) return null;
        List<byte[]> pkts = new ArrayList<>(totalChunks);
        int off = 0;
        for (int c = 0; c < totalChunks; c++) {
            int len = Math.min(UDP_MAX_PAYLOAD, framePayload.length - off);
            byte[] pkt = new byte[UDP_HDR_BYTES + len];
            pkt[0] = (byte) (UDP_MAGIC & 0xFF);
            pkt[1] = (byte) ((UDP_MAGIC >> 8) & 0xFF);
            pkt[2] = (byte) ((UDP_MAGIC >> 16) & 0xFF);
            pkt[3] = (byte) ((UDP_MAGIC >> 24) & 0xFF);
            pkt[4] = (byte) (frameId & 0xFF);
            pkt[5] = (byte) ((frameId >> 8) & 0xFF);
            pkt[6] = (byte) (c & 0xFF);
            pkt[7] = (byte) ((c >> 8) & 0xFF);
            pkt[8] = (byte) (totalChunks & 0xFF);
            pkt[9] = (byte) ((totalChunks >> 8) & 0xFF);
            pkt[10] = (byte) (fmt & 0xFF);
            pkt[11] = (byte) (flags & 0xFF);
            pkt[12] = (byte) (off & 0xFF);
            pkt[13] = (byte) ((off >> 8) & 0xFF);
            System.arraycopy(framePayload, off, pkt, UDP_HDR_BYTES, len);
            pkts.add(pkt);
            off += len;
        }
        return pkts;
    }
}
