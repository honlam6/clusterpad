package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dedicated zero-HOL-blocking UDP 10005 sender for ClusterPad v3.x compressed video frames.
 * Reuses a single packet buffer + DatagramPacket under LOCK to avoid per-packet GC churn.
 */
public final class UdpVideoSender {
    public static final int DEFAULT_UDP_PORT = 10005;

    private static final Object LOCK = new Object();
    private static DatagramSocket sock;
    private static InetAddress dstAddr;
    private static String boundSrc = "";
    private static String dstHost = "";
    private static final AtomicInteger FRAME_SEQ = new AtomicInteger(1);
    private static final byte[] PKT_BUF = new byte[VideoEncoderV3.UDP_HDR_BYTES + VideoEncoderV3.UDP_MAX_PAYLOAD];
    private static final DatagramPacket DP = new DatagramPacket(PKT_BUF, PKT_BUF.length);

    private UdpVideoSender() {}

    public static boolean sendFrame(Context ctx, int fmt, byte[] payload) {
        return sendFrameWithFlags(ctx, fmt, 0, payload, payload == null ? 0 : payload.length) > 0;
    }

    /**
     * Sends framePayload[0..payloadLen) in CPV3 UDP chunks using reusable buffers.
     * Returns the assigned 16-bit frameId (1..65535) on success, or -1 on error.
     */
    public static int sendFrameWithFlags(Context ctx, int fmt, int flags, byte[] framePayload, int payloadLen) {
        if (ctx == null || framePayload == null || payloadLen <= 0
                || payloadLen > VideoEncoderV3.MAX_SLOT_BYTES || payloadLen > framePayload.length) {
            return -1;
        }
        int totalChunks = (payloadLen + VideoEncoderV3.UDP_MAX_PAYLOAD - 1) / VideoEncoderV3.UDP_MAX_PAYLOAD;
        if (totalChunks < 1 || totalChunks > VideoEncoderV3.MAX_CHUNKS) return -1;

        int fid = FRAME_SEQ.getAndIncrement() & 0xFFFF;
        if (fid == 0) fid = FRAME_SEQ.getAndIncrement() & 0xFFFF;

        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        String host = sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST).trim();
        String src = sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP).trim();

        synchronized (LOCK) {
            try {
                if (sock == null || sock.isClosed() || !src.equals(boundSrc) || !host.equals(dstHost)) {
                    closeLocked();
                    DatagramSocket s = new DatagramSocket(null);
                    s.setReuseAddress(true);
                    s.setSendBufferSize(256 * 1024);
                    if (!src.isEmpty()) {
                        try { s.bind(new InetSocketAddress(src, 0)); } catch (Exception ignored) { s.bind(null); }
                    } else {
                        s.bind(null);
                    }
                    dstAddr = InetAddress.getByName(host);
                    sock = s;
                    boundSrc = src;
                    dstHost = host;
                }
                DP.setAddress(dstAddr);
                DP.setPort(DEFAULT_UDP_PORT);
                int off = 0;
                for (int c = 0; c < totalChunks; c++) {
                    int len = Math.min(VideoEncoderV3.UDP_MAX_PAYLOAD, payloadLen - off);
                    VideoEncoderV3.writeUdpHeader(PKT_BUF, fid, c, totalChunks, fmt, flags, off);
                    System.arraycopy(framePayload, off, PKT_BUF, VideoEncoderV3.UDP_HDR_BYTES, len);
                    DP.setData(PKT_BUF, 0, VideoEncoderV3.UDP_HDR_BYTES + len);
                    sock.send(DP);
                    off += len;
                    if (((c + 1) & 3) == 0 && c + 1 < totalChunks) {
                        java.util.concurrent.locks.LockSupport.parkNanos(300_000L);
                    }
                }
                return fid;
            } catch (Throwable t) {
                closeLocked();
                return -1;
            }
        }
    }

    public static void close() {
        synchronized (LOCK) {
            closeLocked();
        }
    }

    private static void closeLocked() {
        if (sock != null) {
            try { sock.close(); } catch (Throwable ignored) {}
        }
        sock = null;
        dstAddr = null;
        boundSrc = "";
        dstHost = "";
    }
}
