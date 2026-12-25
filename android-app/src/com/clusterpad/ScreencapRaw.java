package com.clusterpad;

/** Parser for raw `screencap` output: [u32 width][u32 height][u32 format][pixel data]. */
public final class ScreencapRaw {
    private ScreencapRaw() {}

    public static final class Info {
        public int width, height, format, headerBytes, rowStride;
        public boolean bgra;
        public String error;

        public boolean ok() { return error == null; }

        public String describe() {
            if (!ok()) return "invalid(" + error + ")";
            return width + "x" + height + " fmt=" + format + " stride=" + rowStride
                    + (bgra ? " BGRA" : " RGBA");
        }
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 24);
    }

    public static Info parse(byte[] raw) {
        return parse(raw, raw == null ? 0 : raw.length);
    }

    public static Info parse(byte[] raw, int len) {
        Info info = new Info();
        if (raw == null || len < 16 || len > raw.length) { info.error = "screencap 数据过短"; return info; }
        int w = le32(raw, 0), h = le32(raw, 4), fmt = le32(raw, 8);
        info.width = w; info.height = h; info.format = fmt;
        if (w < 80 || w > 4096 || h < 60 || h > 4096) {
            info.error = "尺寸异常 " + w + "x" + h;
            return info;
        }
        if (fmt == 5) info.bgra = true; // HAL_PIXEL_FORMAT_BGRA_8888
        else if (fmt != 1 && fmt != 2) { // 1=RGBA_8888, 2=RGBX_8888
            info.error = "不支持的原始像素格式 " + fmt;
            return info;
        }
        int[] headers = {12, 16};
        int[] strideCandidates = {
                w * 4,
                (w * 4 + 15) & ~15,
                (w * 4 + 31) & ~31,
                (w * 4 + 63) & ~63,
                (w * 4 + 127) & ~127,
                (w * 4 + 255) & ~255
        };
        for (int hdr : headers) {
            for (int stride : strideCandidates) {
                long need = (long) hdr + (long) stride * h;
                if (need == len) {
                    info.headerBytes = hdr;
                    info.rowStride = stride;
                    return info;
                }
            }
        }
        info.error = "像素数据长度不匹配 (len=" + len + ", " + w + "x" + h + ")";
        return info;
    }
}
