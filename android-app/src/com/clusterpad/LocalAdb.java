package com.clusterpad;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Minimal loopback ADB shell client used only for granting our own app permissions. */
public final class LocalAdb {
    private static final int CMD_CNXN = 0x4e584e43;
    private static final int CMD_AUTH = 0x48545541;
    private static final int CMD_OPEN = 0x4e45504f;
    private static final int CMD_OKAY = 0x59414b4f;
    private static final int CMD_CLSE = 0x45534c43;
    private static final int CMD_WRTE = 0x45545257;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_RSAPUBLICKEY = 3;
    private static final int[] DEFAULT_PORTS = {5555, 5557, 5556, 5558};
    // ASN.1 DigestInfo prefix for SHA-1 (RFC 3447): adbd signs the raw 20-byte token as a SHA-1 digest.
    private static final byte[] SHA1_DIGEST_INFO = new byte[]{
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };
    private static volatile String lastDetail = "";

    private LocalAdb() {}

    public static String getLastDetail() { return lastDetail; }

    private static int[] candidatePorts() {
        java.util.LinkedHashSet<Integer> set = new java.util.LinkedHashSet<>();
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String v = (String) sp.getMethod("get", String.class, String.class)
                    .invoke(null, "service.adb.tcp.port", "");
            if (v != null && !v.trim().isEmpty()) {
                int p = Integer.parseInt(v.trim());
                if (p > 0 && p <= 65535) set.add(p);
            }
        } catch (Throwable ignored) {}
        for (int p : DEFAULT_PORTS) set.add(p);
        int[] out = new int[set.size()];
        int i = 0;
        for (Integer p : set) out[i++] = p;
        return out;
    }

    public static String shell(Context ctx, String command) {
        byte[] out = execShell(ctx, command, 4 * 1024 * 1024, true);
        return out == null ? null : new String(out, StandardCharsets.UTF_8);
    }

    /** Binary-safe shell execution (raw `screencap` frames); returns null on failure. */
    public static byte[] shellBinary(Context ctx, String command, int maxBytes) {
        return execShell(ctx, command, maxBytes, false);
    }

    /**
     * Zero-allocation binary shell into a caller buffer (returns bytes written, or -1).
     * Used by the high-frequency screencap loop to avoid multiple 12MB copies per frame.
     */
    public static int shellBinaryInto(Context ctx, String command, byte[] dst) {
        if (ctx == null || command == null || dst == null) return -1;
        for (int port : candidatePorts()) {
            try {
                int n = shellOnPortInto(ctx.getApplicationContext(), port, command, dst);
                if (n > 0) {
                    lastDetail = "127.0.0.1:" + port + " OK";
                    return n;
                }
            } catch (Throwable ignored) {}
        }
        lastDetail = "127.0.0.1:adbd 不可用/超时";
        return -1;
    }

    private static byte[] execShell(Context ctx, String command, int maxBytes, boolean text) {
        if (ctx == null || command == null || command.isEmpty()) return null;
        StringBuilder errs = new StringBuilder();
        for (int port : candidatePorts()) {
            try {
                byte[] out = shellOnPort(ctx.getApplicationContext(), port, command, maxBytes);
                if (out != null && out.length > 0) {
                    lastDetail = "127.0.0.1:" + port + " OK";
                    return out;
                }
                errs.append(port).append(":auth/eof ");
            } catch (Throwable t) {
                errs.append(port).append(":").append(t.getClass().getSimpleName()).append(" ");
            }
        }
        lastDetail = errs.toString().trim();
        return null;
    }

    private static final class Packet {
        final int cmd, arg0, arg1;
        final byte[] data;
        Packet(int cmd, int arg0, int arg1, byte[] data) {
            this.cmd = cmd; this.arg0 = arg0; this.arg1 = arg1; this.data = data;
        }
    }

    private static byte[] signAdbToken(RSAPrivateKey priv, byte[] token) throws Exception {
        byte[] payload = new byte[SHA1_DIGEST_INFO.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO, 0, payload, 0, SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, payload, SHA1_DIGEST_INFO.length, token.length);
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, priv);
        return cipher.doFinal(payload);
    }

    /**
     * Persistent authenticated ADB loopback session: eliminates per-frame TCP handshake
     * and 2048-bit RSA signature overhead during live screen casting.
     */
    public static final class Session {
        private Socket socket;
        private OutputStream out;
        private DataInputStream in;
        private int nextLocalId = 1;
        private int activePort = -1;

        public synchronized int shellBinaryInto(Context ctx, String command, byte[] dst) {
            if (ctx == null || command == null || dst == null) return -1;
            for (int attempt = 0; attempt < 2; attempt++) {
                if (socket == null || socket.isClosed()) {
                    if (!connect(ctx.getApplicationContext())) return -1;
                }
                try {
                    int localId = nextLocalId++;
                    if (nextLocalId > 0x70000000) nextLocalId = 1;
                    socket.setSoTimeout(12000);
                    send(out, CMD_OPEN, localId, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
                    int pos = 0;
                    int remoteId = 0;
                    while (true) {
                        Packet p = read(in);
                        if (p == null) {
                            close();
                            break;
                        }
                        if (p.arg1 != localId && p.cmd != CMD_CNXN) continue;
                        if (p.cmd == CMD_CLSE) {
                            try { send(out, CMD_CLSE, localId, remoteId, new byte[0]); } catch (Throwable ignored) {}
                            if (pos > 0) {
                                lastDetail = "127.0.0.1:" + activePort + " OK(长连接)";
                                return pos;
                            }
                            break;
                        } else if (p.cmd == CMD_WRTE) {
                            if (pos + p.data.length > dst.length) {
                                close();
                                throw new IOException("ADB 输出超过缓冲区: " + dst.length);
                            }
                            System.arraycopy(p.data, 0, dst, pos, p.data.length);
                            pos += p.data.length;
                            send(out, CMD_OKAY, localId, p.arg0, new byte[0]);
                        } else if (p.cmd == CMD_OKAY) {
                            remoteId = p.arg0;
                        }
                    }
                } catch (Throwable ignored) {
                    close();
                }
            }
            return -1;
        }

        private boolean connect(Context app) {
            close();
            for (int port : candidatePorts()) {
                Socket s = new Socket();
                try {
                    s.setTcpNoDelay(true);
                    s.connect(new InetSocketAddress("127.0.0.1", port), 1500);
                    s.setSoTimeout(6000);
                    OutputStream os = s.getOutputStream();
                    DataInputStream is = new DataInputStream(s.getInputStream());
                    if (authenticate(app, s, os, is)) {
                        socket = s;
                        out = os;
                        in = is;
                        activePort = port;
                        nextLocalId = 1;
                        return true;
                    }
                    try { s.close(); } catch (Throwable ignored) {}
                } catch (Throwable ignored) {
                    try { s.close(); } catch (Throwable ignored2) {}
                }
            }
            lastDetail = "127.0.0.1:adbd 不可用/超时";
            return false;
        }

        public synchronized void close() {
            Socket s = socket;
            socket = null;
            out = null;
            in = null;
            activePort = -1;
            if (s != null) try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean authenticate(Context ctx, Socket socket, OutputStream out, DataInputStream in) throws Exception {
        send(out, CMD_CNXN, 0x01000000, 262144, "host::\0".getBytes(StandardCharsets.UTF_8));
        boolean signed = false;
        Pair<RSAPrivateKey, RSAPublicKey> keys = null;
        while (true) {
            Packet p = read(in);
            if (p == null) return false;
            if (p.cmd == CMD_AUTH) {
                if (p.arg0 != 1) return false;
                if (keys == null) keys = loadOrCreateKeys(ctx);
                if (!signed) {
                    send(out, CMD_AUTH, AUTH_SIGNATURE, 0, signAdbToken(keys.first, p.data));
                    signed = true;
                } else {
                    String pub = adbPublicKey(keys.second) + " clusterpad@headunit\0";
                    send(out, CMD_AUTH, AUTH_RSAPUBLICKEY, 0, pub.getBytes(StandardCharsets.UTF_8));
                    socket.setSoTimeout(15000);
                }
            } else if (p.cmd == CMD_CNXN) {
                return true;
            } else {
                return false;
            }
        }
    }

    private static int shellOnPortInto(Context ctx, int port, String command, byte[] dst) throws Exception {
        Socket socket = new Socket();
        try {
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1500);
            socket.setSoTimeout(6000);
            OutputStream out = socket.getOutputStream();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            if (!authenticate(ctx, socket, out, in)) return -1;
            socket.setSoTimeout(15000);
            send(out, CMD_OPEN, 1, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
            int pos = 0;
            int remoteId = 0;
            while (true) {
                Packet p = read(in);
                if (p == null) return pos > 0 ? pos : -1;
                if (p.cmd == CMD_CLSE) {
                    try { send(out, CMD_CLSE, 1, remoteId, new byte[0]); } catch (Throwable ignored) {}
                    return pos > 0 ? pos : -1;
                } else if (p.cmd == CMD_WRTE) {
                    if (pos + p.data.length > dst.length) throw new IOException("ADB 输出超过缓冲区: " + dst.length);
                    System.arraycopy(p.data, 0, dst, pos, p.data.length);
                    pos += p.data.length;
                    try { send(out, CMD_OKAY, 1, p.arg0, new byte[0]); } catch (Throwable ignored) {}
                } else if (p.cmd == CMD_OKAY) {
                    remoteId = p.arg0;
                }
            }
        } finally {
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }

    private static byte[] shellOnPort(Context ctx, int port, String command, int maxBytes) throws Exception {
        Socket socket = new Socket();
        try {
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1500);
            socket.setSoTimeout(6000);
            OutputStream out = socket.getOutputStream();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            if (!authenticate(ctx, socket, out, in)) return null;
            socket.setSoTimeout(15000);
            send(out, CMD_OPEN, 1, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.min(maxBytes, 65536));
            int remoteId = 0;
            while (true) {
                Packet p = read(in);
                if (p == null) return bos.size() > 0 ? bos.toByteArray() : null;
                if (p.cmd == CMD_CLSE) {
                    try { send(out, CMD_CLSE, 1, remoteId, new byte[0]); } catch (Throwable ignored) {}
                    return bos.size() > 0 ? bos.toByteArray() : null;
                } else if (p.cmd == CMD_WRTE) {
                    if (bos.size() + p.data.length > maxBytes) {
                        throw new IOException("ADB 输出超过上限: " + maxBytes);
                    }
                    bos.write(p.data);
                    try { send(out, CMD_OKAY, 1, p.arg0, new byte[0]); } catch (Throwable ignored) {}
                } else if (p.cmd == CMD_OKAY) {
                    remoteId = p.arg0;
                }
            }
        } finally {
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }

    private static final class Pair<A, B> {
        final A first; final B second;
        Pair(A a, B b) { first = a; second = b; }
    }

    private static Pair<RSAPrivateKey, RSAPublicKey> cachedKeys;

    private static synchronized Pair<RSAPrivateKey, RSAPublicKey> loadOrCreateKeys(Context ctx) throws Exception {
        if (cachedKeys != null) return cachedKeys;
        File privF = new File(ctx.getFilesDir(), "adb_key.pkcs8");
        File pubF = new File(ctx.getFilesDir(), "adb_key.x509");
        if (privF.isFile() && pubF.isFile() && privF.length() > 100 && pubF.length() > 100) {
            KeyFactory kf = KeyFactory.getInstance("RSA");
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(readAll(privF)));
            PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(readAll(pubF)));
            cachedKeys = new Pair<>((RSAPrivateKey) priv, (RSAPublicKey) pub);
            return cachedKeys;
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        writeAll(privF, kp.getPrivate().getEncoded());
        writeAll(pubF, kp.getPublic().getEncoded());
        cachedKeys = new Pair<>((RSAPrivateKey) kp.getPrivate(), (RSAPublicKey) kp.getPublic());
        return cachedKeys;
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) { out.write(data); }
    }

    private static String adbPublicKey(RSAPublicKey pub) {
        BigInteger modulus = pub.getModulus();
        byte[] n = toLittleEndianFixed(modulus, 256);
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(modulus.mod(r32).modInverse(r32)).mod(r32);
        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        byte[] rr = toLittleEndianFixed(r.multiply(r).mod(modulus), 256);
        byte[] blob = new byte[524];
        put32(blob, 0, 64);
        put32(blob, 4, n0inv.intValue());
        System.arraycopy(n, 0, blob, 8, 256);
        System.arraycopy(rr, 0, blob, 264, 256);
        put32(blob, 520, pub.getPublicExponent().intValue());
        return Base64.getEncoder().encodeToString(blob);
    }

    private static byte[] toLittleEndianFixed(BigInteger v, int len) {
        byte[] be = v.toByteArray();
        byte[] le = new byte[len];
        for (int i = 0; i < len; i++) {
            int j = (be.length - 1) - i;
            le[i] = j >= 0 ? be[j] : (byte) 0;
        }
        return le;
    }

    private static void send(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws IOException {
        byte[] h = new byte[24];
        put32(h, 0, cmd);
        put32(h, 4, arg0);
        put32(h, 8, arg1);
        put32(h, 12, data.length);
        int sum = 0;
        for (byte b : data) sum += (b & 0xFF);
        put32(h, 16, sum);
        put32(h, 20, ~cmd);
        out.write(h);
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static Packet read(DataInputStream in) throws IOException {
        byte[] h = new byte[24];
        in.readFully(h);
        int cmd = get32(h, 0), arg0 = get32(h, 4), arg1 = get32(h, 8), len = get32(h, 12);
        if (len < 0 || len > 1048576) return null;
        byte[] data = new byte[len];
        if (len > 0) in.readFully(data);
        return new Packet(cmd, arg0, arg1, data);
    }

    private static void put32(byte[] b, int off, int v) {
        b[off] = (byte) v; b[off + 1] = (byte) (v >> 8); b[off + 2] = (byte) (v >> 16); b[off + 3] = (byte) (v >> 24);
    }

    private static int get32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }
}
