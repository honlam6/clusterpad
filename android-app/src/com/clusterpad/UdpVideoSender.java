package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dedicated zero-HOL-blocking UDP 10005 sender for ClusterPad v3.0 compressed video frames.
 * Physically decoupled from TCP 10004 control frames so map streaming can never delay
 * navigation cues, lyrics, or theme changes.
 */
public final class UdpVideoSender {
    public static final int DEFAULT_UDP_PORT = 10005;

    private static final Object LOCK = new Object();
    private static DatagramSocket sock;
    private static InetAddress dstAddr;
    private static String boundSrc = "";
    private static String dstHost = "";
    private static final AtomicInteger FRAME_SEQ = new AtomicInteger(1);

    private UdpVideoSender() {}

    public static boolean sendFrame(Context ctx, int fmt, byte[] payload) {
        if (ctx == null || payload == null || payload.length == 0) return false;
        int fid = FRAME_SEQ.getAndIncrement() & 0xFFFF;
        if (fid == 0) fid = FRAME_SEQ.getAndIncrement() & 0xFFFF;
        List<byte[]> pkts = VideoEncoderV3.chunkUdp(fid, fmt, 0, payload);
        if (pkts == null || pkts.isEmpty()) return false;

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
                for (byte[] p : pkts) {
                    DatagramPacket dp = new DatagramPacket(p, p.length, dstAddr, DEFAULT_UDP_PORT);
                    sock.send(dp);
                }
                return true;
            } catch (Throwable t) {
                closeLocked();
                return false;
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
