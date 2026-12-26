package com.clusterpad;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Six hard safety gates executed before any firmware transfer. */
public class SafetyGuard {
    public static final int MAX_SIZE = FirmwarePacker.MAX_FIRMWARE_BYTES;
    public static final long HOOK_VA = 0x2008EC80L;
    public static final long STUB_VA = 0x20289700L;
    public static final long STUB_FILE_OFF = 0x2C9700L;
    public static final long HOOK_FILE_OFF = HOOK_VA - 0x1FFC0000L; // 0x0cec80

    public static int expectedHookWord() {
        int delta = (int) ((STUB_VA - (HOOK_VA + 8)) >> 2);
        return 0xEA000000 | (delta & 0xFFFFFF);
    }

    public static class Report {
        public boolean ok;
        public boolean structureOk, crcOk, boundaryOk, modeOk, backupOk, vehicleOk;
        public boolean needVehicleConfirm;
        public String detectedMode = "";
        public String expectedMode = "";
        public String vehicleMessage = "";
        public final List<String> lines = new ArrayList<>();

        public String summary() {
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append('\n');
            sb.append("结论: ").append(ok ? "全部通过，可刷写" : "存在未通过项，禁止刷写");
            return sb.toString();
        }
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 24);
    }

    private static int readIntAt(RandomAccessFile raf, long off) throws IOException {
        byte[] b = new byte[4];
        raf.seek(off);
        raf.readFully(b);
        return le32(b, 0);
    }

    private static String tagAt(byte[] b, int p, int n) {
        return new String(b, p, n, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private static int crcRange(RandomAccessFile raf, long start, long len,
                                long zeroAbsStart, long zeroLen, int init) throws IOException {
        byte[] buf = new byte[1024 * 1024];
        int c = init;
        long pos = 0;
        raf.seek(start);
        while (pos < len) {
            int want = (int) Math.min(buf.length, len - pos);
            raf.readFully(buf, 0, want);
            long absStart = start + pos;
            long z0 = zeroAbsStart, z1 = zeroAbsStart + zeroLen;
            long ov0 = Math.max(absStart, z0), ov1 = Math.min(absStart + want, z1);
            if (ov0 < ov1) {
                for (long k = ov0; k < ov1; k++) buf[(int) (k - absStart)] = 0;
            }
            c = FirmwarePacker.crcMpeg2(buf, 0, want, c);
            pos += want;
        }
        return c;
    }

    private static void copyLimited(InputStream in, File dst, long max) throws IOException {
        byte[] buf = new byte[65536];
        long total = 0;
        int n;
        try (FileOutputStream out = new FileOutputStream(dst)) {
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > max) throw new IOException("update.bin 超过安全上限");
                out.write(buf, 0, n);
            }
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    /** Structure + triple CRC + code boundary check on an extracted update.bin. */
    private static void inspectFirmwareFile(File f, Report r) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            byte[] h = new byte[0x40];
            raf.readFully(h);
            boolean magic = tagAt(h, 0, 4).equals("UPDF");
            int version = le32(h, 4);
            boolean totalOk = le32(h, 8) == len;
            boolean hwid = tagAt(h, 16, 8).equals("HV10260P");
            int appOff = le32(h, 0x1C), appSize = le32(h, 0x20);
            int baniOff = le32(h, 0x28), baniSize = le32(h, 0x2C);
            int romaOff = le32(h, 0x34), romaSize = le32(h, 0x38);

            boolean struct = magic && version == 3 && totalOk && hwid
                    && len <= MAX_SIZE && len >= 0x40000
                    && baniOff > 0 && baniSize > 0 && (long) baniOff + baniSize <= len
                    && romaOff > 0 && romaSize > 0 && (long) romaOff + romaSize <= len
                    && (long) romaOff + romaSize <= MAX_SIZE
                    && (long) appOff + appSize <= len;
            if (struct) {
                byte[] t = new byte[4];
                raf.seek(baniOff); raf.readFully(t); String baniTag = tagAt(t, 0, 4);
                raf.seek(romaOff); raf.readFully(t); String romaTag = tagAt(t, 0, 4);
                struct = baniTag.equals("BANI") && romaTag.equals("ROMA");
            }
            r.structureOk = struct;
            r.lines.add("1. 固件结构: " + (struct ? "OK" : "FAIL") + " (" + len + " B, "
                    + (magic ? "UPDF" : "bad-magic") + ", " + (hwid ? "HV10260P" : "bad-hwid") + ")");
            if (!struct) return;

            int hcrc = le32(h, 0x0C);
            int calcH = crcRange(raf, 0, len, 0x0C, 4, 0xFFFFFFFF);
            int rcrc = readIntAt(raf, romaOff + 12L);
            int calcR = crcRange(raf, romaOff, romaSize, romaOff + 12L, 4, 0xFFFFFFFF);
            int bcrc = readIntAt(raf, baniOff + 0x24L);
            int calcB = crcRange(raf, baniOff, baniSize, baniOff + 0x24L, 4, 0xFFFFFFFF);
            boolean crcOk = calcH == hcrc && calcR == rcrc && calcB == bcrc;
            r.crcOk = crcOk;
            r.lines.add("2. 三重 CRC: " + (crcOk ? "OK" : "FAIL")
                    + String.format(" (hdr %08x/%08x, roma %08x/%08x, bani %08x/%08x)",
                    calcH, hcrc, calcR, rcrc, calcB, bcrc));
            if (!crcOk) return;

            long appEnd = (long) appOff + appSize;
            boolean boundary = appOff == FirmwarePacker.APP_OFF && appSize > 0 && appEnd <= baniOff;
            int hook = readIntAt(raf, HOOK_FILE_OFF);
            int hook2 = readIntAt(raf, 0x200524CCL - 0x1FFC0000L);
            int hook3 = readIntAt(raf, 0x201B34A8L - 0x1FFC0000L);
            boolean patched = hook == expectedHookWord();
            boolean hasRevHook = (hook2 >>> 24) == 0xEA;
            boolean hasAwtkHook = hook3 != 0xEBFC04CD && (hook3 >>> 24) == 0xEB;
            if (patched) {
                r.detectedMode = hasRevHook ? "full" : "recovery";
                byte[] stub = new byte[0x10000];
                raf.seek(STUB_FILE_OFF);
                int got = raf.read(stub);
                int last = -1;
                for (int i = 0; i < got; i++) if ((stub[i] & 0xFF) != 0xFF) last = i;
                long stubEnd = STUB_FILE_OFF + last + 1;
                if (last < 0 || appEnd < stubEnd) {
                    boundary = false;
                    r.lines.add("3. 代码边界: FAIL (stub 末端 0x" + Long.toHexString(stubEnd)
                            + " 超出分区末端 0x" + Long.toHexString(appEnd) + ")");
                } else {
                    String tag = (hasRevHook && hasAwtkHook)
                            ? "v3.3 C引擎完整包(主线程安全+RGBA8888安全刷新+UDP视频)"
                            : (hasRevHook ? "完整动态包(含反向通道)" : "恢复模式包(无反向通道)");
                    r.lines.add("3. 代码边界: OK (" + tag + ", 分区末端 0x" + Long.toHexString(appEnd)
                            + " 覆盖 stub 0x" + Long.toHexString(stubEnd) + ")");
                }
            } else {
                r.detectedMode = "assets-only";
                r.lines.add("3. 代码边界: " + (boundary ? "OK" : "FAIL")
                        + " (纯资源包, 无代码钩子, appEnd=0x" + Long.toHexString(appEnd) + ")");
            }
            r.boundaryOk = boundary;
        } catch (Exception e) {
            r.lines.add("固件检查异常: " + e.getMessage());
        }
    }

    /** Validate a stock update.bin (used before creating/verifying factory backups). */
    public static String validateStockUpdateFile(File f) {
        Report r = new Report();
        inspectFirmwareFile(f, r);
        if (!r.structureOk) return "结构校验失败";
        if (!r.crcOk) return "CRC 校验失败";
        if (!r.boundaryOk) return "代码边界校验失败";
        if (!"assets-only".equals(r.detectedMode)) return "检测到自定义代码钩子，不是原厂固件";
        return null;
    }

    /** Validate a stock recovery zip (mcuapp.bin + update.bin without code hook). */
    public static String validateStockZip(Context ctx, File zip) {
        File tmp = null;
        try (ZipFile zf = new ZipFile(zip)) {
            ZipEntry ue = zf.getEntry("update.bin");
            ZipEntry me = zf.getEntry("mcuapp.bin");
            if (ue == null || me == null || me.getSize() == 0 || ue.getSize() == 0)
                return "zip 内缺少 mcuapp.bin 或 update.bin";
            if (ue.getSize() > MAX_SIZE) return "update.bin 超过安全上限";
            tmp = new File(ctx.getCacheDir(), "backup_check_" + System.currentTimeMillis() + ".bin");
            copyLimited(zf.getInputStream(ue), tmp, MAX_SIZE);
            return validateStockUpdateFile(tmp);
        } catch (Exception e) {
            return "读取备份失败: " + e.getMessage();
        } finally {
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    public static Report inspect(Context ctx, File zip, String expectedMode, boolean userConfirmed) {
        Report r = new Report();
        r.expectedMode = expectedMode == null ? "" : expectedMode;
        File tmp = null;
        try {
            if (zip == null || !zip.isFile() || zip.length() <= 0) {
                r.lines.add("1. 固件结构: 未选择升级包");
                return r;
            }
            try (ZipFile zf = new ZipFile(zip)) {
                ZipEntry ue = zf.getEntry("update.bin");
                ZipEntry me = zf.getEntry("mcuapp.bin");
                if (ue == null || me == null) {
                    r.lines.add("1. 固件结构: zip 内缺少 " + (ue == null ? "update.bin " : "") + (me == null ? "mcuapp.bin" : ""));
                    return r;
                }
                if (me.getSize() == 0 || ue.getSize() == 0 || ue.getSize() > MAX_SIZE) {
                    r.lines.add("1. 固件结构: zip 条目大小异常");
                    return r;
                }
                tmp = new File(ctx.getCacheDir(), "safety_" + System.currentTimeMillis() + ".bin");
                copyLimited(zf.getInputStream(ue), tmp, MAX_SIZE);
            }

            inspectFirmwareFile(tmp, r);
            if (!r.structureOk || !r.crcOk) return r;

            boolean modeOk = r.expectedMode.isEmpty() || "auto".equals(r.expectedMode)
                    || r.expectedMode.equals(r.detectedMode);
            r.modeOk = modeOk;
            r.lines.add("4. 模式匹配: " + (modeOk ? "OK" : "FAIL")
                    + " (选择 " + (r.expectedMode.isEmpty() ? "自动" : r.expectedMode)
                    + ", 实际 " + r.detectedMode + ")");

            r.backupOk = BackupManager.hasValidBackup(ctx);
            r.lines.add("5. 原厂备份: " + (r.backupOk ? "OK (SHA-256 匹配)" : "FAIL (请先导入原厂包生成备份)"));

            VehicleState.Result vr = VehicleState.check(ctx);
            r.vehicleMessage = vr.message;
            if (vr.state == VehicleState.State.SAFE) {
                r.vehicleOk = true;
                r.lines.add("6. 车辆状态: OK (" + vr.message + ")");
            } else if (vr.state == VehicleState.State.UNSAFE) {
                r.vehicleOk = false;
                r.lines.add("6. 车辆状态: FAIL (" + vr.message + ")");
            } else {
                r.needVehicleConfirm = true;
                r.vehicleOk = userConfirmed;
                r.lines.add("6. 车辆状态: " + (userConfirmed ? "OK (已手动确认 P 档+手刹)" : "需确认")
                        + " (" + vr.message + ")");
            }
            r.ok = r.structureOk && r.crcOk && r.boundaryOk && r.modeOk && r.backupOk && r.vehicleOk;
            return r;
        } catch (Exception e) {
            r.ok = false;
            r.lines.add("校验异常: " + e.getMessage());
            return r;
        } finally {
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }
}
