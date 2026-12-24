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
    private static final int[] PORTS = {5557, 5555};

    private LocalAdb() {}

    public static String shell(Context ctx, String command) {
        if (ctx == null || command == null || command.isEmpty()) return null;
        for (int port : PORTS) {
            try {
                String out = shellOnPort(ctx.getApplicationContext(), port, command);
                if (out != null) return out;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final class Packet {
        final int cmd, arg0, arg1;
        final byte[] data;
        Packet(int cmd, int arg0, int arg1, byte[] data) {
            this.cmd = cmd; this.arg0 = arg0; this.arg1 = arg1; this.data = data;
        }
    }

    private static String shellOnPort(Context ctx, int port, String command) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2500);
            socket.setSoTimeout(6000);
            OutputStream out = socket.getOutputStream();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            send(out, CMD_CNXN, 0x01000000, 262144, "host::\0".getBytes(StandardCharsets.UTF_8));
            boolean connected = false;
            boolean signed = false;
            Pair<RSAPrivateKey, RSAPublicKey> keys = null;
            while (!connected) {
                Packet p = read(in);
                if (p == null) return null;
                if (p.cmd == CMD_AUTH) {
                    if (p.arg0 != 1) return null;
                    if (keys == null) keys = loadOrCreateKeys(ctx);
                    if (!signed) {
                        Signature sig = Signature.getInstance("SHA1withRSA");
                        sig.initSign(keys.first);
                        sig.update(p.data);
                        send(out, CMD_AUTH, AUTH_SIGNATURE, 0, sig.sign());
                        signed = true;
                    } else {
                        String pub = adbPublicKey(keys.second) + " clusterpad@headunit\0";
                        send(out, CMD_AUTH, AUTH_RSAPUBLICKEY, 0, pub.getBytes(StandardCharsets.UTF_8));
                        socket.setSoTimeout(20000);
                    }
                } else if (p.cmd == CMD_CNXN) {
                    connected = true;
                } else {
                    return null;
                }
            }
            send(out, CMD_OPEN, 1, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int remoteId = 0;
            while (true) {
                Packet p = read(in);
                if (p == null) {
                    String s = bos.toString("UTF-8");
                    return s.isEmpty() ? null : s;
                }
                if (p.cmd == CMD_CLSE) {
                    try { send(out, CMD_CLSE, 1, remoteId, new byte[0]); } catch (Throwable ignored) {}
                    String s = bos.toString("UTF-8");
                    return s;
                } else if (p.cmd == CMD_WRTE) {
                    bos.write(p.data);
                    try { send(out, CMD_OKAY, 1, p.arg0, new byte[0]); } catch (Throwable ignored) {}
                } else if (p.cmd == CMD_OKAY) {
                    remoteId = p.arg0;
                }
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }

    private static final class Pair<A, B> {
        final A first; final B second;
        Pair(A a, B b) { first = a; second = b; }
    }

    private static synchronized Pair<RSAPrivateKey, RSAPublicKey> loadOrCreateKeys(Context ctx) throws Exception {
        File privF = new File(ctx.getFilesDir(), "adb_key.pkcs8");
        File pubF = new File(ctx.getFilesDir(), "adb_key.x509");
        if (privF.isFile() && pubF.isFile() && privF.length() > 100 && pubF.length() > 100) {
            KeyFactory kf = KeyFactory.getInstance("RSA");
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(readAll(privF)));
            PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(readAll(pubF)));
            return new Pair<>((RSAPrivateKey) priv, (RSAPublicKey) pub);
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        writeAll(privF, kp.getPrivate().getEncoded());
        writeAll(pubF, kp.getPublic().getEncoded());
        return new Pair<>((RSAPrivateKey) kp.getPrivate(), (RSAPublicKey) kp.getPublic());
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
