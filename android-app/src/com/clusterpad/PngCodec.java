package com.clusterpad;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Pure-Java PNG codec for the exact format the cluster firmware renders reliably:
 * 8-bit RGBA (color type 6, bit depth 8), compression 0, filter 0, non-interlaced,
 * with at least one non-empty IDAT chunk and valid chunk CRCs.
 */
public final class PngCodec {
    private PngCodec() {}

    private static final byte[] SIG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    public static final class Info {
        public int width, height, bitDepth, colorType, compressionMethod, filterMethod, interlace;
        public int idatCount;
        public long idatBytes;
        public String error;

        public boolean ok() { return error == null; }
        public boolean isRgba8() {
            return error == null
                    && bitDepth == 8
                    && colorType == 6
                    && compressionMethod == 0
                    && filterMethod == 0
                    && interlace == 0
                    && idatCount > 0
                    && idatBytes > 0;
        }
        public boolean isPalette() { return error == null && colorType == 3; }

        @Override public String toString() {
            if (!ok()) return "invalid(" + error + ")";
            return width + "x" + height + " depth=" + bitDepth + " colorType=" + colorType
                    + " comp=" + compressionMethod + " flt=" + filterMethod + " ilace=" + interlace
                    + " idat=" + idatCount + "(" + idatBytes + "B)";
        }
    }

    private static int be32(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static void putBe32(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24); b[p + 1] = (byte) (v >>> 16); b[p + 2] = (byte) (v >>> 8); b[p + 3] = (byte) v;
    }

    /** Parse and strictly validate PNG structure + IHDR fields + IDAT presence + chunk CRCs. */
    public static Info inspect(byte[] png) {
        Info info = new Info();
        if (png == null || png.length < 8) { info.error = "PNG 数据为空"; return info; }
        for (int i = 0; i < 8; i++) {
            if (png[i] != SIG[i]) { info.error = "不是 PNG 文件"; return info; }
        }
        int p = 8;
        boolean gotIhdr = false, gotIend = false;
        while (p + 12 <= png.length) {
            long len = ((png[p] & 0xFFL) << 24) | ((png[p + 1] & 0xFFL) << 16)
                    | ((png[p + 2] & 0xFFL) << 8) | (png[p + 3] & 0xFFL);
            if (len > 64L * 1024 * 1024 || p + 12 + len > png.length) {
                info.error = "PNG 数据块越界";
                return info;
            }
            String type = new String(png, p + 4, 4, StandardCharsets.US_ASCII);
            int dataOff = p + 8;
            int dataLen = (int) len;
            CRC32 crc = new CRC32();
            crc.update(png, p + 4, 4 + dataLen);
            long want = ((png[dataOff + dataLen] & 0xFFL) << 24)
                    | ((png[dataOff + dataLen + 1] & 0xFFL) << 16)
                    | ((png[dataOff + dataLen + 2] & 0xFFL) << 8)
                    | (png[dataOff + dataLen + 3] & 0xFFL);
            if (crc.getValue() != want) { info.error = "PNG CRC 校验失败(" + type + ")"; return info; }
            if (!gotIhdr) {
                if (!"IHDR".equals(type) || dataLen != 13) { info.error = "PNG 缺少 IHDR"; return info; }
                info.width = be32(png, dataOff);
                info.height = be32(png, dataOff + 4);
                info.bitDepth = png[dataOff + 8] & 0xFF;
                info.colorType = png[dataOff + 9] & 0xFF;
                info.compressionMethod = png[dataOff + 10] & 0xFF;
                info.filterMethod = png[dataOff + 11] & 0xFF;
                info.interlace = png[dataOff + 12] & 0xFF;
                gotIhdr = true;
                if (info.width <= 0 || info.height <= 0 || info.width > 16384 || info.height > 16384) {
                    info.error = "PNG 尺寸异常 " + info.width + "x" + info.height;
                    return info;
                }
                if (info.compressionMethod != 0 || info.filterMethod != 0 || info.interlace > 1) {
                    info.error = "PNG IHDR 参数非法 (comp=" + info.compressionMethod
                            + " flt=" + info.filterMethod + " ilace=" + info.interlace + ")";
                    return info;
                }
            } else if ("IDAT".equals(type)) {
                info.idatCount++;
                info.idatBytes += dataLen;
            } else if ("IEND".equals(type)) {
                if (dataLen != 0) { info.error = "PNG IEND 长度非零"; return info; }
                gotIend = true;
                p += 12 + dataLen;
                break;
            }
            p += 12 + dataLen;
        }
        if (!gotIhdr) info.error = "PNG 缺少 IHDR";
        else if (info.idatCount == 0 || info.idatBytes <= 0) info.error = "PNG 缺少有效 IDAT 像素块";
        else if (!gotIend) info.error = "PNG 缺少 IEND";
        else if (p != png.length) info.error = "PNG 尾部有多余数据";
        return info;
    }

    private static byte[] deflate(byte[] raw) {
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION);
        def.setInput(raw);
        def.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, raw.length / 4));
        byte[] buf = new byte[65536];
        while (!def.finished()) {
            int n = def.deflate(buf);
            if (n > 0) out.write(buf, 0, n);
        }
        def.end();
        return out.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] hdr = new byte[8];
        putBe32(hdr, 0, data.length);
        byte[] t = type.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(t, 0, hdr, 4, 4);
        out.write(hdr, 0, 8);
        out.write(data, 0, data.length);
        CRC32 crc = new CRC32();
        crc.update(t, 0, 4);
        crc.update(data, 0, data.length);
        byte[] c = new byte[4];
        putBe32(c, 0, (int) crc.getValue());
        out.write(c, 0, 4);
    }

    /** Encode non-premultiplied ARGB pixels as 8-bit RGBA PNG (filter Sub). */
    public static byte[] encodeRgba(int[] argb, int w, int h) throws IOException {
        if (argb == null || w <= 0 || h <= 0 || argb.length < w * h) {
            throw new IOException("PNG 编码参数无效");
        }
        if (w > 16384 || h > 16384) throw new IOException("PNG 尺寸过大: " + w + "x" + h);
        int rowBytes = 1 + w * 4;
        long rawLen = (long) rowBytes * h;
        if (rawLen > 256L * 1024 * 1024) throw new IOException("PNG 原始数据过大: " + rawLen);
        byte[] raw = new byte[(int) rawLen];
        int p = 0;
        for (int y = 0; y < h; y++) {
            raw[p++] = 1; // Sub filter
            int lr = 0, lg = 0, lb = 0, la = 0;
            int base = y * w;
            for (int x = 0; x < w; x++) {
                int c = argb[base + x];
                int a = (c >>> 24) & 0xFF;
                int r = (c >>> 16) & 0xFF;
                int g = (c >>> 8) & 0xFF;
                int b = c & 0xFF;
                raw[p++] = (byte) ((r - lr) & 0xFF);
                raw[p++] = (byte) ((g - lg) & 0xFF);
                raw[p++] = (byte) ((b - lb) & 0xFF);
                raw[p++] = (byte) ((a - la) & 0xFF);
                lr = r; lg = g; lb = b; la = a;
            }
        }
        byte[] comp = deflate(raw);
        ByteArrayOutputStream out = new ByteArrayOutputStream(comp.length + 128);
        out.write(SIG, 0, SIG.length);
        byte[] ihdr = new byte[13];
        putBe32(ihdr, 0, w);
        putBe32(ihdr, 4, h);
        ihdr[8] = 8;   // bit depth
        ihdr[9] = 6;   // RGBA
        ihdr[10] = 0;  // compression
        ihdr[11] = 0;  // filter method
        ihdr[12] = 0;  // non-interlaced
        writeChunk(out, "IHDR", ihdr);
        writeChunk(out, "IDAT", comp);
        writeChunk(out, "IEND", new byte[0]);
        byte[] result = out.toByteArray();
        Info check = inspect(result);
        if (!check.ok() || !check.isRgba8() || check.width != w || check.height != h) {
            throw new IOException("PNG 编码自检失败: " + check);
        }
        return result;
    }
}
