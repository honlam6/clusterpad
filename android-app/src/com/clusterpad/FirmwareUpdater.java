package com.clusterpad;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Stock FOTA meter protocol (TCP 10003): 112 -> 113/1 -> 113/2* -> 113/3 ->
 * 113/4 -> 115/1 -> 116/1. Streams update.bin in 1,024,000-byte chunks and
 * reconnects/re-handshakes for resume when a chunk fails.
 */
public class FirmwareUpdater {
    public interface Listener {
        void onLog(String msg);
        void onProgress(int percent);
    }

    private static final byte[] HEAD = {(byte) 0xFF, 0x5A, (byte) 0xFF, (byte) 0xA5};
    private static final byte[] TAIL = {(byte) 0xFF, (byte) 0xA5, (byte) 0xFF, 0x5A};
    private static final byte[] BREAK = {0, 0, 0, 0};
    private static final int CHUNK = 1024000;

    private final String host, srcIp;
    private final int port;
    private final Listener listener;
    private Socket sock;
    private DataInputStream in;
    private OutputStream out;
    private List<byte[]> lastWords;

    public FirmwareUpdater(String host, int port, String srcIp, Listener l) {
        this.host = host;
        this.port = port;
        this.srcIp = srcIp == null ? "" : srcIp.trim();
        this.listener = l;
    }

    static class DeviceException extends IOException {
        DeviceException(String msg) { super(msg); }
    }

    public static byte[] le(int v) {
        return new byte[]{(byte) v, (byte) (v >>> 8), (byte) (v >>> 16), (byte) (v >>> 24)};
    }

    private static int fromLe(byte[] w) {
        return (w[0] & 0xFF) | ((w[1] & 0xFF) << 8) | ((w[2] & 0xFF) << 16) | ((w[3] & 0xFF) << 24);
    }

    private static boolean eq(byte[] a, byte[] b) {
        return Arrays.equals(a, b);
    }

    private void log(String m) { if (listener != null) listener.onLog(m); }
    private void progress(int p) { if (listener != null) listener.onProgress(Math.max(0, Math.min(100, p))); }

    private Socket dial(boolean fixedSrcPort) throws IOException {
        Socket s = new Socket();
        s.setTcpNoDelay(true);
        s.setKeepAlive(true);
        s.setReuseAddress(true);
        s.setSoLinger(true, 0);
        if (!srcIp.isEmpty()) {
            try {
                // Match stock SGMWFota SocketClient: bind 192.168.2.99:10003 first.
                s.bind(new InetSocketAddress(srcIp, fixedSrcPort ? 10003 : 0));
            } catch (Exception e) {
                try { s.close(); } catch (Exception ignored) {}
                if (fixedSrcPort) throw new IOException("绑定源端口失败: " + e.getMessage());
                try { s.bind(new InetSocketAddress(0)); } catch (Exception ignored) {}
            }
        }
        try {
            s.connect(new InetSocketAddress(host, port), 3000);
        } catch (IOException e) {
            try { s.close(); } catch (Exception ignored) {}
            throw e;
        }
        return s;
    }

    private void connect() throws IOException {
        close();
        Socket s;
        try {
            s = dial(true);
        } catch (IOException first) {
            // A stale 4-tuple on 192.168.2.99:10003 can make the fixed source port time out.
            // Retry from an ephemeral source port on the same interface.
            s = dial(false);
            log("固定源端口 10003 连接失败，已改用临时源端口连接");
        }
        sock = s;
        in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        out = new BufferedOutputStream(s.getOutputStream(), 256 * 1024);
    }

    private void close() {
        try { if (sock != null) sock.close(); } catch (Exception ignored) {}
        sock = null; in = null; out = null;
    }

    private void writeFrame(int cmd, int sub, int arg, byte[] payload) throws IOException {
        out.write(HEAD);
        out.write(le(cmd));
        out.write(le(sub));
        out.write(le(arg));
        if (payload != null && payload.length > 0) out.write(payload);
        out.write(TAIL);
        out.flush();
    }

    private List<byte[]> readResponse() throws IOException {
        List<byte[]> words = new ArrayList<>();
        byte[] w = new byte[4];
        while (true) {
            in.readFully(w);
            words.add(w.clone());
            if (eq(w, TAIL)) break;
            if (words.size() > 200000) throw new IOException("仪表响应过长");
        }
        return words;
    }

    private List<byte[]> exchange(int cmd, int sub, int arg, byte[] payload, int timeoutMs) throws Exception {
        if (sock == null || sock.isClosed()) throw new IOException("socket closed");
        sock.setSoTimeout(timeoutMs);
        writeFrame(cmd, sub, arg, payload);
        List<byte[]> words = readResponse();
        if (words.size() < 4) throw new IOException("响应过短");
        if (!eq(words.get(1), le(cmd))) throw new IOException("响应命令不匹配");
        if (eq(words.get(3), BREAK)) {
            int code = words.size() > 5 ? fromLe(words.get(5)) : -1;
            throw new IOException("仪表返回错误码 " + code);
        }
        lastWords = words;
        return words;
    }

    private static byte[] merge(byte[]... arrs) {
        int n = 0;
        for (byte[] a : arrs) if (a != null) n += a.length;
        byte[] r = new byte[n];
        int p = 0;
        for (byte[] a : arrs) {
            if (a == null) continue;
            System.arraycopy(a, 0, r, p, a.length);
            p += a.length;
        }
        return r;
    }

    private static String md5(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] buf = new byte[65536];
        try (FileInputStream fis = new FileInputStream(f)) {
            int n;
            while ((n = fis.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private int handshake(byte[] hdr, int size) throws Exception {
        exchange(112, 1, 0, null, 60000);
        log("112 版本查询 OK");
        exchange(113, 1, hdr.length, hdr, 60000);
        int offset = 0;
        if (lastWords != null && lastWords.size() >= 2) {
            offset = fromLe(lastWords.get(lastWords.size() - 2));
        }
        if (offset < 0 || offset > size) throw new IOException("服务端返回非法 offset=" + offset);
        log("113/1 就绪，断点 offset=" + offset + " / " + size);
        return offset;
    }

    private void validateResponse(List<byte[]> words, int cmd) throws DeviceException {
        if (words.size() < 4) throw new DeviceException("响应过短");
        if (!eq(words.get(1), le(cmd))) throw new DeviceException("响应命令不匹配");
        if (eq(words.get(3), BREAK)) {
            int code = words.size() > 5 ? fromLe(words.get(5)) : -1;
            throw new DeviceException("仪表返回错误码 " + code);
        }
    }

    /**
     * Send 116/1 once, then wait up to timeoutMs for the install result frame.
     * If the connection drops (cluster reboots during install), reconnect every 2s
     * and only read the response (never resend 116/1), matching stock SGMWFota.
     */
    private void requestInstall(long timeoutMs) throws Exception {
        writeFrame(116, 1, 0, null);
        log("116/1 已发送，等待仪表安装结果（断线将每 2 秒重连只读）");
        long deadline = System.currentTimeMillis() + timeoutMs;
        List<byte[]> words = new ArrayList<>();
        byte[] w = new byte[4];
        int wpos = 0;
        int reconnectCount = 0;

        while (System.currentTimeMillis() < deadline) {
            try {
                if (sock == null || sock.isClosed()) {
                    connect();
                    sock.setSoTimeout(5000);
                    if (reconnectCount > 0) log("116 重连成功，只读等待结果（第 " + reconnectCount + " 次）");
                }
                sock.setSoTimeout(5000);
                int b = in.read();
                if (b < 0) throw new IOException("connection closed");
                w[wpos++] = (byte) b;
                if (wpos == 4) {
                    byte[] word = w.clone();
                    words.add(word);
                    wpos = 0;
                    if (eq(word, TAIL)) {
                        validateResponse(words, 116);
                        lastWords = words;
                        return;
                    }
                    if (words.size() > 200000) throw new IOException("仪表响应过长");
                }
            } catch (java.net.SocketTimeoutException te) {
                // No response yet; keep waiting on the same connection until deadline.
                continue;
            } catch (DeviceException de) {
                throw de;
            } catch (Exception e) {
                if (System.currentTimeMillis() >= deadline) break;
                reconnectCount++;
                log("116 连接中断(" + e + ")，2 秒后重连只读");
                words.clear();
                wpos = 0;
                close();
                try { Thread.sleep(2000); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
        }
        throw new IOException("116 安装结果等待超时(900s)");
    }

    public void upgrade(File file) throws Exception {
        if (file == null || !file.isFile()) throw new IOException("固件文件不存在");
        if (file.length() <= 0 || file.length() > 40L * 1024 * 1024) throw new IOException("固件大小异常");
        final int size = (int) file.length();
        final String name = file.getName();
        byte[] nameBytes = new byte[128];
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nb, 0, nameBytes, 0, Math.min(nb.length, 128));
        byte[] md5 = md5(file).getBytes(StandardCharsets.US_ASCII);
        byte[] hdr = merge(nameBytes, le(size), md5);
        byte[] chunkPrefix = merge(nameBytes, le(size));
        if (hdr.length != 164) throw new IOException("header 长度错误: " + hdr.length);

        log("连接 " + host + ":" + port + (srcIp.isEmpty() ? "" : " (源 " + srcIp + ")"));
        connect();
        int offset = handshake(hdr, size);
        progress((int) (offset * 100L / size));

        RandomAccessFile raf = new RandomAccessFile(file, "r");
        byte[] chunk = new byte[CHUNK];
        int reconnectCount = 0;
        try {
            while (offset < size) {
                int n = (int) Math.min(CHUNK, size - offset);
                raf.seek(offset);
                raf.readFully(chunk, 0, n);
                byte[] part = new byte[n];
                System.arraycopy(chunk, 0, part, 0, n);
                // 113/2 format: name[128] + totalSize[4] + chunkLen[4] + offset[4] + data
                byte[] payload = merge(chunkPrefix, le(n), le(offset), part);
                try {
                    exchange(113, 2, payload.length, payload, 130000);
                } catch (Exception e) {
                    reconnectCount++;
                    log("113/2 失败(" + e + ")，第 " + reconnectCount + " 次重连续传");
                    if (reconnectCount > 3) throw new IOException("113/2 连续重连失败: " + e);
                    connect();
                    offset = handshake(hdr, size);
                    continue;
                }
                offset += n;
                progress((int) (offset * 100L / size));
            }
        } finally {
            try { raf.close(); } catch (Exception ignored) {}
        }

        log("113/3 结束传输");
        exchange(113, 3, 0, null, 60000);
        log("113/4 校验文件");
        exchange(113, 4, hdr.length, hdr, 300000);
        log("115/1 安装条件检查");
        exchange(115, 1, 0, null, 60000);
        log("116/1 开始安装（仪表将重启升级）");
        requestInstall(900000L);
        progress(100);
        log("仪表已接受安装请求");
        close();
    }
}
