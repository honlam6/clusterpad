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
 * 113/4 -> 115/1 -> 116/1. Streams update zip in 1,024,000-byte chunks and
 * reconnects/re-handshakes for resume on transient network blips, while failing
 * immediately on explicit device BREAK rejections (DeviceException).
 */
public class FirmwareUpdater {
    public interface Listener {
        void onLog(String msg);
        void onProgress(int percent);
    }

    public enum Stage {
        CONNECT, UPLOAD, FINALIZE, VERIFY, PRECHECK, INSTALL, DONE
    }

    public interface StageListener {
        void onStage(Stage stage, int percent, String detail);
    }

    /** Optional hook invoked right before 115/1 & 116/1 to re-verify vehicle P-gear/speed. */
    public interface PreInstallCheck {
        void verifyBeforeInstall() throws IOException;
    }

    private static final byte[] HEAD = {(byte) 0xFF, 0x5A, (byte) 0xFF, (byte) 0xA5};
    private static final byte[] TAIL = {(byte) 0xFF, (byte) 0xA5, (byte) 0xFF, 0x5A};
    private static final byte[] BREAK = {0, 0, 0, 0};
    private static final int CHUNK = 1024000;

    /**
     * Canonical OEM remote filename on cluster /sd/.
     * E260S cmd=116/1 never deletes /sd/<name> after flashing; only cmd=113/1 deletes an
     * existing /sd/<name> when the same filename is re-uploaded with a different MD5.
     * Always sending "instrument.zip" prevents /sd/ from filling up across flashes.
     */
    public static final String REMOTE_FILENAME = "instrument.zip";
    // Use a non-existent subdirectory so FreeRTOS+FAT ff_fopen("/sd/__cp_sd_clean__/x.zip.md5", "wb")
    // deterministically fails with "Path not found" (never relying on '?' wildcard rejection).
    static final String SD_FORMAT_TRIGGER_NAME = "__cp_sd_clean__/x.zip";

    // Disassembly-verified E260S FOTA error codes (analysis/app.asm 0x2008e3b0..0x2008f800)
    public static final int ERR_SD_MD5_CREATE_FAIL = 7111; // 0x1BC7 (cmd 113/1)
    public static final int ERR_SD_WRITE_FAIL      = 7121; // 0x1BD1 (cmd 113/2 fopen/fwrite fail, usually /sd full)
    public static final int ERR_INVALID_LEN        = 7122; // 0x1BD2 (cmd 113/2 invalid packet length/state)
    public static final int ERR_OFFSET_MISMATCH    = 7123; // 0x1BD3 (cmd 113/2 offset != saved length)
    public static final int ERR_MD5_VERIFY_FAIL    = 7141; // 0x1BE5 (cmd 113/4 MD5 check failed)
    public static final int ERR_SPEED_NOT_ZERO     = 7301; // 0x1C85 (cmd 115/1 vehicle moving)
    public static final int ERR_NOT_IN_P_GEAR      = 7302; // 0x1C86 (cmd 115/1 not in P gear / ignition)
    public static final int ERR_INSTALL_FAIL       = 7411; // 0x1CF3 (cmd 116/1 unzip/flash failed)

    public static String describeErrorCode(int code) {
        switch (code) {
            case ERR_SD_MD5_CREATE_FAIL: return "仪表 /sd 分区创建校验文件失败（可能空间已满或文件系统异常）";
            case ERR_SD_WRITE_FAIL:      return "仪表 /sd 缓存分区写入失败或空间已满（历史残留升级包占满 /sd）";
            case ERR_INVALID_LEN:        return "传输分片长度或状态异常";
            case ERR_OFFSET_MISMATCH:    return "断点偏移与仪表已接收长度不一致";
            case ERR_MD5_VERIFY_FAIL:    return "仪表校验升级包 MD5 失败";
            case ERR_SPEED_NOT_ZERO:     return "车辆未停稳（车速不为 0）";
            case ERR_NOT_IN_P_GEAR:      return "未满足 P 档 / 上电安装条件";
            case ERR_INSTALL_FAIL:       return "仪表解压或写入固件失败";
            default:                     return "仪表拒绝（错误码 " + code + "）";
        }
    }

    private final String host, srcIp;
    private final int port;
    private final Listener listener;
    private StageListener stageListener;
    private PreInstallCheck preInstallCheck;
    private volatile boolean cancelled = false;
    private volatile Socket sock;
    private DataInputStream in;
    private OutputStream out;
    private List<byte[]> lastWords;
    private long sdFormatWaitMs = 5000L;

    public FirmwareUpdater(String host, int port, String srcIp, Listener l) {
        this.host = host;
        this.port = port;
        this.srcIp = srcIp == null ? "" : srcIp.trim();
        this.listener = l;
    }

    void setSdFormatWaitMsForTest(long ms) {
        this.sdFormatWaitMs = Math.max(0L, ms);
    }

    public void setStageListener(StageListener l) {
        this.stageListener = l;
    }

    public void setPreInstallCheck(PreInstallCheck check) {
        this.preInstallCheck = check;
    }

    private void emitStage(Stage stage, int percent, String detail) {
        StageListener sl = stageListener;
        if (sl != null) sl.onStage(stage, Math.max(0, Math.min(100, percent)), detail);
    }

    public void cancel() {
        cancelled = true;
        close();
    }

    public static class DeviceException extends IOException {
        public final int errorCode;
        DeviceException(String msg, int code) {
            super(msg);
            this.errorCode = code;
        }
        DeviceException(String msg) {
            this(msg, -1);
        }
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
        if (cancelled) throw new IOException("刷写已取消");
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
            if (cancelled) throw first;
            s = dial(false);
            log("固定源端口 10003 连接失败，已改用临时源端口连接");
        }
        sock = s;
        in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        out = new BufferedOutputStream(s.getOutputStream(), 256 * 1024);
    }

    private void close() {
        Socket s = sock;
        sock = null; in = null; out = null;
        try { if (s != null) s.close(); } catch (Exception ignored) {}
    }

    private void writeFrame(int cmd, int sub, int arg, byte[] payload) throws IOException {
        if (cancelled) throw new IOException("刷写已取消");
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

    private List<byte[]> exchange(int cmd, int sub, int arg, byte[] payload, int timeoutMs) throws IOException {
        Socket s = sock;
        if (s == null || s.isClosed()) throw new IOException("socket closed");
        lastRejectCmd = -1;
        lastRejectSub = -1;
        lastRejectCode = -1;
        s.setSoTimeout(timeoutMs);
        writeFrame(cmd, sub, arg, payload);
        List<byte[]> words = readResponse();
        validateResponse(words, cmd, sub);
        lastWords = words;
        return words;
    }

    private static String wordsHex(List<byte[]> words) {
        if (words == null) return "";
        StringBuilder sb = new StringBuilder();
        for (byte[] w : words) {
            if (sb.length() > 0) sb.append(' ');
            for (byte b : w) sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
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

    private volatile String last112Hex = "";
    private volatile String last112Ascii = "";
    private volatile String lastResponseHex = "";
    private volatile int lastRejectCmd = -1, lastRejectSub = -1, lastRejectCode = -1;

    public String getLastResponseHex() { return lastResponseHex; }
    public int getLastRejectCmd() { return lastRejectCmd; }
    public int getLastRejectSub() { return lastRejectSub; }
    public int getLastRejectCode() { return lastRejectCode; }

    public String getLast112Hex() { return last112Hex; }
    public String getLast112Ascii() { return last112Ascii; }

    private void record112(List<byte[]> words) {
        if (words == null || words.isEmpty()) return;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        for (byte[] w : words) {
            if (w != null) bos.write(w, 0, w.length);
        }
        byte[] all = bos.toByteArray();
        // Strip HEAD(4) + TAIL(4) if present for cleaner payload representation
        byte[] body = all.length > 8 ? Arrays.copyOfRange(all, 4, all.length - 4) : all;
        last112Hex = VehicleIdentity.toHex(body);
        last112Ascii = VehicleIdentity.extractPrintableAscii(body);
    }

    /** Standalone read-only cmd 112 probe to inspect cluster hardware/version string safely. */
    public static String[] queryVersion112(String host, int port, String srcIp) throws IOException {
        FirmwareUpdater probe = new FirmwareUpdater(host, port, srcIp, null);
        try {
            probe.connect();
            List<byte[]> words = probe.exchange(112, 1, 0, null, 4000);
            probe.record112(words);
            return new String[]{probe.last112Hex, probe.last112Ascii};
        } finally {
            probe.close();
        }
    }

    private int handshake(byte[] hdr, int size) throws IOException {
        List<byte[]> verWords = exchange(112, 1, 0, null, 60000);
        record112(verWords);
        log("112 版本查询 OK" + (last112Ascii.isEmpty() ? "" : " (" + last112Ascii + ")"));
        exchange(113, 1, hdr.length, hdr, 60000);
        int offset = 0;
        if (lastWords != null && lastWords.size() >= 2) {
            offset = fromLe(lastWords.get(lastWords.size() - 2));
        }
        if (offset < 0 || offset > size) throw new DeviceException("服务端返回非法 offset=" + offset);
        log("113/1 就绪，断点 offset=" + offset + " / " + size);
        return offset;
    }

    private void validateResponse(List<byte[]> words, int cmd, int sub) throws DeviceException {
        lastResponseHex = wordsHex(words);
        if (words.size() < 4) throw new DeviceException("响应过短 (cmd=" + cmd + "/" + sub + ", raw=" + lastResponseHex + ")");
        if (!eq(words.get(1), le(cmd))) {
            throw new DeviceException("响应命令不匹配 (expected cmd=" + cmd + "/" + sub
                    + ", raw=" + lastResponseHex + ")");
        }
        if (eq(words.get(3), BREAK)) {
            int code = words.size() > 5 ? fromLe(words.get(5)) : -1;
            lastRejectCmd = cmd;
            lastRejectSub = sub;
            lastRejectCode = code;
            throw new DeviceException("仪表明确拒绝 (cmd=" + cmd + "/" + sub + ", errorCode=" + code
                    + ", raw=" + lastResponseHex + ")", code);
        }
    }

    private void requestInstall(long timeoutMs) throws IOException {
        writeFrame(116, 1, 0, null);
        log("116/1 已发送，等待仪表解压安装并重启（断线将每 2 秒重连只读）");
        long startMs = System.currentTimeMillis();
        long lastBeatMs = startMs;
        long deadline = startMs + timeoutMs;
        List<byte[]> words = new ArrayList<>();
        byte[] w = new byte[4];
        int wpos = 0;
        int reconnectCount = 0;

        while (System.currentTimeMillis() < deadline && !cancelled) {
            long now = System.currentTimeMillis();
            if (now - lastBeatMs >= 15000L) {
                lastBeatMs = now;
                long elapsedSec = (now - startMs) / 1000L;
                log("等待仪表安装重启中… 已耗时 " + elapsedSec + "s（请保持供电，勿熄火断电）");
                emitStage(Stage.INSTALL, 92, "仪表安装中 · 已耗时 " + elapsedSec + "s");
            }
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
                        validateResponse(words, 116, 1);
                        lastWords = words;
                        return;
                    }
                    if (words.size() > 200000) throw new IOException("仪表响应过长");
                }
            } catch (java.net.SocketTimeoutException te) {
                continue;
            } catch (DeviceException de) {
                throw de;
            } catch (Exception e) {
                if (cancelled || System.currentTimeMillis() >= deadline) break;
                reconnectCount++;
                log("116 连接中断(" + e.getMessage() + ")，2 秒后重连只读");
                words.clear();
                wpos = 0;
                close();
                try { Thread.sleep(2000); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
        }
        if (cancelled) throw new IOException("刷写已取消");
        throw new IOException("116 安装结果等待超时(" + (timeoutMs / 1000) + "s)。若仪表黑屏重启或回到旧版本，请使用 FAT32 U 盘官方回滚包恢复。");
    }

    /**
     * Triggers the stock E260S cluster FOTA /sd cleanup & remount mechanism
     * (analysis/app.asm 0x2008e658..0x2008e684): when fopen("/sd/<name>.md5", "wb") fails
     * 4 consecutive times in cmd=113/1, the cluster calls FF_SDDiskFormatRemount("/sd")
     * to clear stale FOTA files (e.g. historical staged_upgrade_*.zip leaks).
     */
    private void triggerSdFormatAndRemount() throws IOException {
        byte[] badName = new byte[128];
        byte[] nb = SD_FORMAT_TRIGGER_NAME.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(nb, 0, badName, 0, Math.min(nb.length, 128));
        byte[] dummyMd5 = "00000000000000000000000000000000".getBytes(StandardCharsets.US_ASCII);
        byte[] probeHdr = merge(badName, le(16), dummyMd5);
        log("检测到仪表 /sd 缓存空间已满或写入异常，触发仪表内置 /sd 清理重挂（4 次 113/1 探针）…");
        for (int i = 1; i <= 4; i++) {
            if (cancelled) throw new IOException("刷写已取消");
            try {
                if (sock == null || sock.isClosed()) connect();
                exchange(113, 1, probeHdr.length, probeHdr, 15000);
                log("清理探针 " + i + "/4 返回正常（跳过）");
            } catch (DeviceException de) {
                log("清理探针 " + i + "/4 已触发拒绝 (" + de.errorCode + ")");
            } catch (IOException ioe) {
                log("清理探针 " + i + "/4 连接断开(" + ioe.getMessage() + ")，重连继续");
                connect();
            }
        }
        if (sdFormatWaitMs > 0L) {
            log("等待仪表完成 /sd 格式化与重挂 (" + (sdFormatWaitMs / 1000L) + "s)…");
            try {
                Thread.sleep(sdFormatWaitMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
        }
        // Wait until FOTA task finishes synchronous FF_SDDiskFormatRemount("/sd") and answers 112/1 again.
        long retryDelay = sdFormatWaitMs > 100L ? 2000L : sdFormatWaitMs;
        IOException lastReadyErr = null;
        for (int attempt = 1; attempt <= 4; attempt++) {
            try {
                connect();
                exchange(112, 1, 0, null, 8000);
                log("仪表 /sd 清理重挂完成，恢复握手上传 (112 OK)");
                return;
            } catch (IOException e) {
                lastReadyErr = e;
                log("等待 /sd 重挂完成 (" + attempt + "/4): " + e.getMessage());
                if (attempt < 4 && retryDelay > 0L) {
                    try { Thread.sleep(retryDelay); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("interrupted");
                    }
                }
            }
        }
        if (lastReadyErr != null) throw lastReadyErr;
    }

    public void upgrade(File file) throws Exception {
        if (file == null || !file.isFile()) throw new IOException("固件文件不存在");
        if (file.length() <= 0 || file.length() > 40L * 1024 * 1024) throw new IOException("固件大小异常");
        final int size = (int) file.length();
        // Always use canonical OEM filename "instrument.zip" so cmd=113/1 overwrites any previous
        // /sd/instrument.zip instead of leaking staged_upgrade_<nanoTime>.zip files until /sd fills up.
        final String name = REMOTE_FILENAME;
        byte[] nameBytes = new byte[128];
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nb, 0, nameBytes, 0, Math.min(nb.length, 128));
        byte[] md5 = md5(file).getBytes(StandardCharsets.US_ASCII);
        byte[] hdr = merge(nameBytes, le(size), md5);
        byte[] chunkPrefix = merge(nameBytes, le(size));
        if (hdr.length != 164) throw new IOException("header 长度错误: " + hdr.length);

        try {
            emitStage(Stage.CONNECT, 0, "连接仪表 " + host + ":" + port);
            log("连接 " + host + ":" + port + (srcIp.isEmpty() ? "" : " (源 " + srcIp + ")"));
            connect();
            boolean sdCleaned = false;
            int offset;
            try {
                offset = handshake(hdr, size);
            } catch (DeviceException de) {
                if (de.errorCode == ERR_SD_MD5_CREATE_FAIL && !sdCleaned) {
                    sdCleaned = true;
                    triggerSdFormatAndRemount();
                    offset = handshake(hdr, size);
                } else {
                    throw de;
                }
            }
            // Map upload transfer to 0..70% so verify/install have honest distinct stages
            int initPct = (int) (offset * 70L / size);
            progress(initPct);
            emitStage(Stage.UPLOAD, initPct, "上传升级包 " + (offset / 1024) + " / " + (size / 1024) + " KB");

            RandomAccessFile raf = new RandomAccessFile(file, "r");
            byte[] chunk = new byte[CHUNK];
            int consecutiveFailures = 0;
            int totalRetries = 0;
            try {
                while (offset < size) {
                    if (cancelled) throw new IOException("刷写已取消");
                    int n = (int) Math.min(CHUNK, size - offset);
                    raf.seek(offset);
                    raf.readFully(chunk, 0, n);
                    byte[] part = (n == CHUNK) ? chunk : Arrays.copyOf(chunk, n);
                    byte[] payload = merge(chunkPrefix, le(n), le(offset), part);
                    try {
                        exchange(113, 2, payload.length, payload, 130000);
                    } catch (DeviceException de) {
                        // Error 7121 (0x1BD1): cluster /sd/ fopen/fwrite failed (usually /sd full from
                        // legacy staged_upgrade_<nanoTime>.zip files). Trigger OEM /sd format-remount ONCE.
                        if (de.errorCode == ERR_SD_WRITE_FAIL && !sdCleaned) {
                            sdCleaned = true;
                            emitStage(Stage.UPLOAD, 0, "仪表 /sd 缓存已满，正在自动清理并重试…");
                            triggerSdFormatAndRemount();
                            offset = handshake(hdr, size);
                            consecutiveFailures = 0;
                            continue;
                        }
                        // All other explicit device rejections MUST NOT be retried!
                        throw de;
                    } catch (IOException e) {
                        if (cancelled) throw e;
                        consecutiveFailures++;
                        totalRetries++;
                        log("113/2 网络抖动(" + e.getMessage() + ")，连续第 " + consecutiveFailures
                                + " 次重连续传 (累计 " + totalRetries + ")");
                        if (consecutiveFailures > 3 || totalRetries > 12) {
                            throw new IOException("113/2 重连失败: " + e.getMessage(), e);
                        }
                        connect();
                        offset = handshake(hdr, size);
                        continue;
                    }
                    consecutiveFailures = 0; // Reset consecutive error streak on every successful chunk!
                    offset += n;
                    int upPct = (int) (offset * 70L / size);
                    progress(upPct);
                    emitStage(Stage.UPLOAD, upPct, "上传升级包 " + (offset / 1024) + " / " + (size / 1024) + " KB");
                }
            } finally {
                try { raf.close(); } catch (Exception ignored) {}
            }

            progress(72);
            emitStage(Stage.FINALIZE, 72, "结束传输 (113/3)");
            log("113/3 结束传输");
            exchange(113, 3, 0, null, 60000);

            progress(78);
            emitStage(Stage.VERIFY, 78, "仪表校验完整性 (113/4)");
            log("113/4 仪表校验升级包完整性（请勿断电）");
            exchange(113, 4, hdr.length, hdr, 300000);

            if (preInstallCheck != null) {
                preInstallCheck.verifyBeforeInstall();
            }
            progress(85);
            emitStage(Stage.PRECHECK, 85, "安装条件检查 (115/1)");
            log("115/1 仪表安装条件检查");
            exchange(115, 1, 0, null, 60000);

            if (preInstallCheck != null) {
                preInstallCheck.verifyBeforeInstall();
            }
            progress(90);
            emitStage(Stage.INSTALL, 90, "仪表解压写入并重启中 (116/1)");
            log("116/1 开始安装（仪表将解压写入并重启，请耐心等待）");
            requestInstall(300000L);
            progress(100);
            emitStage(Stage.DONE, 100, "仪表已确认安装成功");
            log("仪表已返回 116 安装成功确认！");
        } finally {
            close();
        }
    }
}
