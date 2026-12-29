package com.clusterpad;

import java.util.zip.CRC32;

/**
 * Pure-Java ClusterPad v5.0 wire protocol ("CPV5") framing & CRC32 codec.
 * Zero Android dependencies (host-testable).
 */
public final class Cpv5Protocol {
    public static final int MAGIC = 0x35565043; // "CPV5" LE
    public static final int PROTO_VER = 1;
    public static final int HDR_BYTES = 20;
    public static final int MAX_PAYLOAD = 262144; // 256 KB max JPEG frame

    public static final int MSG_TELEMETRY_RAW = 0x01;
    public static final int MSG_DISP_CTRL     = 0x10;
    public static final int MSG_KEEPALIVE     = 0x12;
    public static final int MSG_FRAME_JPEG    = 0x21;
    public static final int MSG_ACK           = 0x81;

    public static final int CTRL_PORT = 10004;
    public static final int VID_PORT  = 10006;

    public static final class Header {
        public final int version;
        public final int type;
        public final int flags;
        public final int seq;
        public final int payloadLen;
        public final int crc32;

        public Header(int version, int type, int flags, int seq, int payloadLen, int crc32) {
            this.version = version;
            this.type = type;
            this.flags = flags;
            this.seq = seq;
            this.payloadLen = payloadLen;
            this.crc32 = crc32;
        }
    }

    private Cpv5Protocol() {}

    public static int rdLe16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static int rdLe32(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    public static void wrLe16(byte[] b, int off, int v) {
        b[off]     = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    public static void wrLe32(byte[] b, int off, int v) {
        b[off]     = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    public static int crc32(byte[] buf, int off, int len) {
        if (buf == null || len <= 0) return 0;
        CRC32 c = new CRC32();
        c.update(buf, off, len);
        return (int) c.getValue();
    }

    public static boolean verifyCrc32(byte[] buf, int off, int len, int expectedCrc) {
        if (len == 0) return expectedCrc == 0;
        if (buf == null || off < 0 || len < 0 || off + len > buf.length) return false;
        return crc32(buf, off, len) == expectedCrc;
    }

    public static byte[] encodeFrame(int type, int flags, int seq, byte[] payload, int len) {
        int plen = (payload == null || len <= 0) ? 0 : Math.min(len, payload.length);
        if (plen > MAX_PAYLOAD) throw new IllegalArgumentException("Payload exceeds 256KB: " + plen);
        byte[] out = new byte[HDR_BYTES + plen];
        wrLe32(out, 0, MAGIC);
        out[4] = (byte) PROTO_VER;
        out[5] = (byte) (type & 0xFF);
        wrLe16(out, 6, flags);
        wrLe32(out, 8, seq);
        wrLe32(out, 12, plen);
        int crc = plen > 0 ? crc32(payload, 0, plen) : 0;
        wrLe32(out, 16, crc);
        if (plen > 0) System.arraycopy(payload, 0, out, HDR_BYTES, plen);
        return out;
    }

    /** Zero-allocation header encoder for hot-path JPEG streaming. */
    public static void encodeHeaderInto(byte[] hdr20, int type, int flags, int seq, byte[] payload, int plen) {
        if (plen < 0 || plen > MAX_PAYLOAD) throw new IllegalArgumentException("Payload out of range: " + plen);
        wrLe32(hdr20, 0, MAGIC);
        hdr20[4] = (byte) PROTO_VER;
        hdr20[5] = (byte) (type & 0xFF);
        wrLe16(hdr20, 6, flags);
        wrLe32(hdr20, 8, seq);
        wrLe32(hdr20, 12, plen);
        wrLe32(hdr20, 16, plen > 0 ? crc32(payload, 0, plen) : 0);
    }

    public static Header decodeHeader(byte[] hdr) {
        if (hdr == null || hdr.length < HDR_BYTES) return null;
        if (rdLe32(hdr, 0) != MAGIC) return null;
        int ver = hdr[4] & 0xFF;
        if (ver != PROTO_VER) return null;
        int type = hdr[5] & 0xFF;
        int flags = rdLe16(hdr, 6);
        int seq = rdLe32(hdr, 8);
        int plen = rdLe32(hdr, 12);
        if (plen < 0 || plen > MAX_PAYLOAD) return null;
        int crc = rdLe32(hdr, 16);
        return new Header(ver, type, flags, seq, plen, crc);
    }

    /** Detects legacy v3/v4 ClusterPad reverse-channel header (type=0x72, magic != CPV5). */
    public static boolean isLegacyV4Header(byte[] hdr) {
        if (hdr == null || hdr.length < 8) return false;
        int w0 = rdLe32(hdr, 0);
        if (w0 == MAGIC) return false;
        int w1 = rdLe32(hdr, 4);
        return w0 == 0x00000072 || w1 == 0x00000072;
    }
}
