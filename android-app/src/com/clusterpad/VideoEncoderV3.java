package com.clusterpad;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Pure-Java ClusterPad v3.3 video encoder & UDP chunker (host-testable, zero Android deps).
 * Uses bounded reusable Scratch buffers to eliminate per-tile/per-frame GC churn.
 */
public final class VideoEncoderV3 {
    public static final int FMT_RAW  = 5;
    public static final int FMT_TILE = 6;
    public static final int FMT_JPEG = 7;

    public static final int FLAG_KEYFRAME = 0x01;
    public static final int FLAG_CRC32    = 0x04;

    public static final int PIP_W = 480;
    public static final int PIP_H = 320;
    public static final int HD_W  = 640;
    public static final int HD_H  = 352;
    public static final int FULL_W = 800;
    public static final int FULL_H = 300;

    public static final int UDP_MAGIC = 0x33565043; // "CPV3" LE
    public static final int UDP_HDR_BYTES = 14;
    public static final int UDP_MAX_PAYLOAD = 1360; // safe under 1500 MTU (14+1360=1374 B)
    public static final int MAX_SLOT_BYTES = 65536;
    public static final int MAX_CHUNKS = 64;
    public static final int TILE_SIZE = 32;

    /** Reusable per-encoder scratch state (guarded by caller's lock) for bounded/zero-churn encoding. */
    public static final class Scratch {
        final short[] tileFlat = new short[TILE_SIZE * TILE_SIZE];
        final byte[] tileBuf = new byte[TILE_SIZE * TILE_SIZE * 3 + 16];
        final byte[] outBuf = new byte[MAX_SLOT_BYTES];
        final CRC32 crc32 = new CRC32();
    }

    private VideoEncoderV3() {}

    /** Backward-compatible convenience overload. */
    public static byte[] encodeTileDeltaRle16(short[] curr, short[] prev, int w, int h, boolean forceFull) {
        return encodeTileDeltaRle16(curr, prev, w, h, forceFull, new Scratch());
    }

    /**
     * Encode dirty 32x32 tiles between prevRgb565 (may be null for keyframe) and currRgb565.
     * Returns empty byte[0] if identical, or null if encoded size exceeds maxAllowedBytes.
     */
    public static byte[] encodeTileDeltaRle16(short[] curr, short[] prev, int w, int h,
                                              boolean forceFull, Scratch sc) {
        int len = encodeTileDeltaInto(curr, prev, w, h, forceFull, sc, MAX_SLOT_BYTES - 4);
        if (len < 0) return null;
        if (len == 0) return new byte[0];
        byte[] res = new byte[len];
        System.arraycopy(sc.outBuf, 0, res, 0, len);
        return res;
    }

    /**
     * Encode directly into sc.outBuf with zero heap allocations.
     * Returns: 0 = identical frame, >0 = encoded byte length in sc.outBuf, -1 = too large (use JPEG).
     */
    public static int encodeTileDeltaInto(short[] curr, short[] prev, int w, int h,
                                          boolean forceFull, Scratch sc, int maxBytes) {
        if (curr == null || sc == null || curr.length < w * h || w <= 0 || h <= 0) return -1;
        int limit = Math.min(maxBytes, sc.outBuf.length);
        byte[] out = sc.outBuf;
        out[0] = (byte) (w & 0xFF);
        out[1] = (byte) ((w >> 8) & 0xFF);
        out[2] = (byte) (h & 0xFF);
        out[3] = (byte) ((h >> 8) & 0xFF);
        int pos = 6;
        int tileCount = 0;

        for (int ty = 0; ty < h; ty += TILE_SIZE) {
            int th = Math.min(TILE_SIZE, h - ty);
            for (int tx = 0; tx < w; tx += TILE_SIZE) {
                int tw = Math.min(TILE_SIZE, w - tx);
                if (!forceFull && prev != null && prev.length == curr.length
                        && tileEquals(curr, prev, w, tx, ty, tw, th)) {
                    continue;
                }
                int plen = rle16Tile(curr, w, tx, ty, tw, th, sc.tileFlat, sc.tileBuf);
                if (pos + 10 + plen > limit) {
                    return -1; // Too busy for lossless tile delta -> use JPEG!
                }
                out[pos++] = (byte) (tx & 0xFF); out[pos++] = (byte) ((tx >> 8) & 0xFF);
                out[pos++] = (byte) (ty & 0xFF); out[pos++] = (byte) ((ty >> 8) & 0xFF);
                out[pos++] = (byte) (tw & 0xFF); out[pos++] = (byte) ((tw >> 8) & 0xFF);
                out[pos++] = (byte) (th & 0xFF); out[pos++] = (byte) ((th >> 8) & 0xFF);
                out[pos++] = (byte) (plen & 0xFF); out[pos++] = (byte) ((plen >> 8) & 0xFF);
                System.arraycopy(sc.tileBuf, 0, out, pos, plen);
                pos += plen;
                tileCount++;
            }
        }
        if (tileCount == 0) return 0;
        out[4] = (byte) (tileCount & 0xFF);
        out[5] = (byte) ((tileCount >> 8) & 0xFF);
        return pos;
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

    private static int rle16Tile(short[] img, int stride, int tx, int ty, int tw, int th,
                                 short[] flat, byte[] dst) {
        int n = tw * th;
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

    /** Append 4-byte LE IEEE CRC32 in-place inside buf[0..len+4). Returns len+4, or -1 if out of room. */
    public static int appendCrc32InPlace(byte[] buf, int len, CRC32 crc) {
        if (buf == null || len < 4 || len + 4 > MAX_SLOT_BYTES || len + 4 > buf.length) return -1;
        crc.reset();
        crc.update(buf, 0, len);
        int v = (int) crc.getValue();
        buf[len]     = (byte) (v & 0xFF);
        buf[len + 1] = (byte) ((v >>> 8) & 0xFF);
        buf[len + 2] = (byte) ((v >>> 16) & 0xFF);
        buf[len + 3] = (byte) ((v >>> 24) & 0xFF);
        return len + 4;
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
            writeUdpHeader(pkt, frameId, c, totalChunks, fmt, flags, off);
            System.arraycopy(framePayload, off, pkt, UDP_HDR_BYTES, len);
            pkts.add(pkt);
            off += len;
        }
        return pkts;
    }

    public static void writeUdpHeader(byte[] pkt, int frameId, int chunkIdx, int totalChunks,
                                      int fmt, int flags, int byteOffset) {
        pkt[0] = (byte) (UDP_MAGIC & 0xFF);
        pkt[1] = (byte) ((UDP_MAGIC >> 8) & 0xFF);
        pkt[2] = (byte) ((UDP_MAGIC >> 16) & 0xFF);
        pkt[3] = (byte) ((UDP_MAGIC >> 24) & 0xFF);
        pkt[4] = (byte) (frameId & 0xFF);
        pkt[5] = (byte) ((frameId >> 8) & 0xFF);
        pkt[6] = (byte) (chunkIdx & 0xFF);
        pkt[7] = (byte) ((chunkIdx >> 8) & 0xFF);
        pkt[8] = (byte) (totalChunks & 0xFF);
        pkt[9] = (byte) ((totalChunks >> 8) & 0xFF);
        pkt[10] = (byte) (fmt & 0xFF);
        pkt[11] = (byte) (flags & 0xFF);
        pkt[12] = (byte) (byteOffset & 0xFF);
        pkt[13] = (byte) ((byteOffset >> 8) & 0xFF);
    }
}
