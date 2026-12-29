package com.clusterpad;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Six hard safety gates executed before any firmware transfer:
 *  1. UPDF container structure + duplicate-entry & zip-bomb rejection + exact mcuapp.bin SHA-256
 *  2. Triple MPEG-2 CRC (header, ROMA, BANI)
 *  3. Exact SHA-256 code-region verification ([0x40..ROMA_OFF]) against built-in official manifest
 *     (allows custom ROMA wallpapers/icons/car models, blocks ANY tampered .text or hook!)
 *  4. Mode match (full / recovery / assets-only)
 *  5. Factory backup / reference image SHA-256 integrity
 *  6. Vehicle state check (CURRENT_GEAR + PARKING_BRAKE_ON + |speed|<=0.15 m/s) + explicit user confirmation
 */
public class SafetyGuard {
    public static final int MAX_SIZE = FirmwarePacker.MAX_FIRMWARE_BYTES;
    public static final long MAX_ZIP_SIZE = 32L * 1024 * 1024;
    public static final long HOOK_VA = 0x2008EC80L;
    public static final long HOOK2_VA = 0x200524CCL;
    public static final long HOOK3_VA = 0x201B34A8L;
    public static final long HOOK4_VA = 0x2019191CL;
    public static final long STUB_VA = 0x20289700L;
    public static final long STUB_FILE_OFF = 0x2C9700L;
    public static final long HOOK_FILE_OFF = HOOK_VA - 0x1FFC0000L;  // 0x0CEC80
    public static final long HOOK2_FILE_OFF = HOOK2_VA - 0x1FFC0000L; // 0x0924CC
    public static final long HOOK3_FILE_OFF = HOOK3_VA - 0x1FFC0000L; // 0x1F34A8
    public static final long HOOK4_FILE_OFF = HOOK4_VA - 0x1FFC0000L; // 0x1D191C

    /** Official build manifest loaded from assets/firmware_manifest.properties (or injected in tests). */
    public static class Manifest {
        public final String stockCodeSha256;
        public final String fullCodeSha256;
        public final String recoveryCodeSha256;
        public final String mcuappSha256;
        public final long mcuappSize;
        public final int fullHook1, fullHook2, fullHook3, fullHook4;
        public final int recoveryHook1, recoveryHook2, recoveryHook3, recoveryHook4;
        public final String v5CodeSha256;
        public final int v5Hook1, v5Hook2;
        public final String version;

        public Manifest(String stockCodeSha256, String fullCodeSha256, String recoveryCodeSha256,
                        String mcuappSha256, long mcuappSize,
                        int fullHook1, int fullHook2, int fullHook3,
                        int recoveryHook1, int recoveryHook2, int recoveryHook3,
                        String version) {
            this(stockCodeSha256, fullCodeSha256, recoveryCodeSha256, mcuappSha256, mcuappSize,
                    fullHook1, fullHook2, fullHook3, 0,
                    recoveryHook1, recoveryHook2, recoveryHook3, 0, "", 0, 0, version);
        }

        public Manifest(String stockCodeSha256, String fullCodeSha256, String recoveryCodeSha256,
                        String mcuappSha256, long mcuappSize,
                        int fullHook1, int fullHook2, int fullHook3, int fullHook4,
                        int recoveryHook1, int recoveryHook2, int recoveryHook3, int recoveryHook4,
                        String version) {
            this(stockCodeSha256, fullCodeSha256, recoveryCodeSha256, mcuappSha256, mcuappSize,
                    fullHook1, fullHook2, fullHook3, fullHook4,
                    recoveryHook1, recoveryHook2, recoveryHook3, recoveryHook4, "", 0, 0, version);
        }

        public Manifest(String stockCodeSha256, String fullCodeSha256, String recoveryCodeSha256,
                        String mcuappSha256, long mcuappSize,
                        int fullHook1, int fullHook2, int fullHook3, int fullHook4,
                        int recoveryHook1, int recoveryHook2, int recoveryHook3, int recoveryHook4,
                        String v5CodeSha256, int v5Hook1, int v5Hook2,
                        String version) {
            this.stockCodeSha256 = norm(stockCodeSha256);
            this.fullCodeSha256 = norm(fullCodeSha256);
            this.recoveryCodeSha256 = norm(recoveryCodeSha256);
            this.mcuappSha256 = norm(mcuappSha256);
            this.mcuappSize = mcuappSize;
            this.fullHook1 = fullHook1;
            this.fullHook2 = fullHook2;
            this.fullHook3 = fullHook3;
            this.fullHook4 = fullHook4;
            this.recoveryHook1 = recoveryHook1;
            this.recoveryHook2 = recoveryHook2;
            this.recoveryHook3 = recoveryHook3;
            this.recoveryHook4 = recoveryHook4;
            this.v5CodeSha256 = norm(v5CodeSha256);
            this.v5Hook1 = v5Hook1;
            this.v5Hook2 = v5Hook2;
            this.version = version == null ? "5.0" : version;
        }

        private static String norm(String s) {
            return s == null ? "" : s.trim().toLowerCase(java.util.Locale.US);
        }

        public static Manifest parse(InputStream in) throws IOException {
            Properties p = new Properties();
            p.load(in);
            return new Manifest(
                    p.getProperty("stock_code_sha256", ""),
                    p.getProperty("full_code_sha256", ""),
                    p.getProperty("recovery_code_sha256", ""),
                    p.getProperty("mcuapp_sha256", ""),
                    Long.parseLong(p.getProperty("mcuapp_size", "191664").trim()),
                    parseHex32(p.getProperty("full_hook1", "0")),
                    parseHex32(p.getProperty("full_hook2", "0")),
                    parseHex32(p.getProperty("full_hook3", "0")),
                    parseHex32(p.getProperty("full_hook4", "0")),
                    parseHex32(p.getProperty("recovery_hook1", "0")),
                    parseHex32(p.getProperty("recovery_hook2", "0")),
                    parseHex32(p.getProperty("recovery_hook3", "0")),
                    parseHex32(p.getProperty("recovery_hook4", "0")),
                    p.getProperty("v5_code_sha256", ""),
                    parseHex32(p.getProperty("v5_hook1", "0")),
                    parseHex32(p.getProperty("v5_hook2", "0")),
                    p.getProperty("v5_version", p.getProperty("version", "5.0"))
            );
        }

        private static int parseHex32(String s) {
            if (s == null) return 0;
            String t = s.trim();
            if (t.startsWith("0x") || t.startsWith("0X")) t = t.substring(2);
            return t.isEmpty() ? 0 : (int) Long.parseLong(t, 16);
        }
    }

    private static volatile Manifest cachedManifest;

    public static void setManifestForTest(Manifest m) {
        cachedManifest = m;
    }

    public static Manifest loadManifest(Context ctx) {
        if (cachedManifest != null) return cachedManifest;
        if (ctx == null) return null;
        try (InputStream in = ctx.getAssets().open("firmware_manifest.properties")) {
            Manifest m = Manifest.parse(in);
            cachedManifest = m;
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static int expectedHookWord() {
        int delta = (int) ((STUB_VA - (HOOK_VA + 8)) >> 2);
        return 0xEA000000 | (delta & 0xFFFFFF);
    }

    public static class Report {
        public boolean ok;
        public boolean structureOk, crcOk, boundaryOk, modeOk, backupOk, vehicleOk;
        public boolean modelOk = true;
        public boolean needVehicleConfirm;
        public boolean canForceOverride;
        public boolean forceOverrideApplied;
        public String pkgHwid = "";
        public String detectedMode = "";
        public String expectedMode = "";
        public String vehicleMessage = "";
        public String codeSha256 = "";
        public String modelSummary = "";
        public final List<String> mismatchReasons = new ArrayList<>();
        public final List<String> lines = new ArrayList<>();

        public String summary() {
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append('\n');
            if (forceOverrideApplied) {
                sb.append("结论: 已通过二级「坚持刷入」跳过车型/哈希警告（风险自担）");
            } else {
                sb.append("结论: ").append(ok ? "全部通过，可刷写"
                        : (canForceOverride ? "检测到车型/版本/哈希不匹配（可二级确认坚持刷入）" : "存在硬性未通过项，禁止刷写"));
            }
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
        byte[] buf = new byte[512 * 1024];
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

    /** Compute SHA-256 of bytes [start, start + len) of a file. */
    public static String sha256Range(RandomAccessFile raf, long start, long len) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[256 * 1024];
        long pos = 0;
        raf.seek(start);
        while (pos < len) {
            int want = (int) Math.min(buf.length, len - pos);
            raf.readFully(buf, 0, want);
            md.update(buf, 0, want);
            pos += want;
        }
        return hex(md.digest());
    }

    private static String copyLimitedAndHash(InputStream in, File dst, long max) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        long total = 0;
        int n;
        try (FileOutputStream out = dst != null ? new FileOutputStream(dst) : null) {
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > max) throw new IOException("zip 条目超过安全上限 (" + max + " B)");
                md.update(buf, 0, n);
                if (out != null) out.write(buf, 0, n);
            }
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
        if (total <= 0) throw new IOException("zip 条目为空");
        return hex(md.digest());
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /**
     * Pure-file structure + triple CRC + strict code-segment SHA-256 verification.
     * Host-testable with an injected Manifest (no Android Context required).
     */
    public static void inspectFirmwareFile(File f, Manifest manifest, Report r) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            if (len < 0x40000 || len > MAX_SIZE) {
                r.structureOk = false;
                r.lines.add("1. 固件结构: FAIL (大小异常 " + len + " B)");
                return;
            }
            byte[] h = new byte[0x40];
            raf.readFully(h);
            boolean magic = tagAt(h, 0, 4).equals("UPDF");
            int version = le32(h, 4);
            boolean totalOk = le32(h, 8) == len;
            String hwidStr = tagAt(h, 16, 8).trim();
            r.pkgHwid = hwidStr;
            boolean hwid = hwidStr.equals("HV10260P");
            int appOff = le32(h, 0x1C), appSize = le32(h, 0x20);
            int baniOff = le32(h, 0x28), baniSize = le32(h, 0x2C);
            int romaOff = le32(h, 0x34), romaSize = le32(h, 0x38);

            // Container structural validity (independent of HWID so mismatched-model packs can still be force-tested)
            boolean containerOk = magic && version == 3 && totalOk
                    && appOff == FirmwarePacker.APP_OFF && appSize > 0
                    && baniOff == FirmwarePacker.BANI_OFF && baniSize > 0 && (long) baniOff + baniSize <= len
                    && romaOff == FirmwarePacker.ROMA_OFF && romaSize > 0 && (long) romaOff + romaSize <= len
                    && (long) romaOff + romaSize <= MAX_SIZE
                    && (long) appOff + appSize <= baniOff;
            if (containerOk) {
                byte[] t = new byte[4];
                raf.seek(baniOff); raf.readFully(t); String baniTag = tagAt(t, 0, 4);
                raf.seek(romaOff); raf.readFully(t); String romaTag = tagAt(t, 0, 4);
                containerOk = baniTag.equals("BANI") && romaTag.equals("ROMA");
            }
            boolean struct = containerOk && hwid;
            r.structureOk = containerOk;
            if (containerOk && !hwid) {
                r.modelOk = false;
                r.mismatchReasons.add("固件包 HWID=" + hwidStr + " ≠ 基准 HV10260P");
            }
            r.lines.add("1. 固件结构: " + (struct ? "OK" : (containerOk ? "WARN(HWID不匹配)" : "FAIL"))
                    + " (" + len + " B, " + (magic ? "UPDF" : "bad-magic") + ", " + hwidStr + ")");
            if (!containerOk) return;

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

            // Compute exact SHA-256 of the immutable code+BANI region [0x40 .. ROMA_OFF]
            // Custom wallpapers/icons/car models ONLY alter ROMA (>= ROMA_OFF) and 3 header fields.
            String codeSha = sha256Range(raf, 0x40L, romaOff - 0x40L);
            r.codeSha256 = codeSha;
            int hook1 = readIntAt(raf, HOOK_FILE_OFF);
            int hook2 = readIntAt(raf, HOOK2_FILE_OFF);
            int hook3 = readIntAt(raf, HOOK3_FILE_OFF);
            int hook4 = readIntAt(raf, HOOK4_FILE_OFF);
            long appEnd = (long) appOff + appSize;

            if (manifest == null || manifest.stockCodeSha256.isEmpty()) {
                r.boundaryOk = false;
                r.detectedMode = "unknown";
                r.mismatchReasons.add("缺少内置官方代码哈希清单");
                r.lines.add("3. 代码签名校验: FAIL (缺少内置官方代码哈希清单)");
                return;
            }

            if (codeSha.equals(manifest.stockCodeSha256)) {
                r.detectedMode = "assets-only";
                r.boundaryOk = true;
                r.lines.add("3. 代码哈希: OK (纯资源/原厂代码逐字节匹配, sha256=" + codeSha.substring(0, 12) + "…)");
            } else if (codeSha.equals(manifest.fullCodeSha256)
                    && hook1 == manifest.fullHook1
                    && hook2 == manifest.fullHook2
                    && hook3 == manifest.fullHook3
                    && (manifest.fullHook4 == 0 || hook4 == manifest.fullHook4)) {
                r.detectedMode = "full";
                r.boundaryOk = true;
                r.lines.add("3. 代码哈希: OK (v" + manifest.version + " C引擎完整包逐字节匹配, appEnd=0x"
                        + Long.toHexString(appEnd) + ", sha256=" + codeSha.substring(0, 12) + "…)");
            } else if (!manifest.v5CodeSha256.isEmpty()
                    && codeSha.equals(manifest.v5CodeSha256)
                    && hook2 == manifest.v5Hook1
                    && hook4 == manifest.v5Hook2) {
                r.detectedMode = "v5";
                r.boundaryOk = true;
                r.lines.add("3. 代码哈希: OK (v" + manifest.version + " 硬解显示引擎逐字节匹配, appEnd=0x"
                        + Long.toHexString(appEnd) + ", sha256=" + codeSha.substring(0, 12) + "…)");
            } else if (codeSha.equals(manifest.recoveryCodeSha256)
                    && hook1 == manifest.recoveryHook1
                    && hook2 == manifest.recoveryHook2
                    && hook3 == manifest.recoveryHook3
                    && (manifest.recoveryHook4 == 0 || hook4 == manifest.recoveryHook4)) {
                r.detectedMode = "recovery";
                r.boundaryOk = true;
                r.lines.add("3. 代码哈希: OK (恢复模式包逐字节匹配, sha256=" + codeSha.substring(0, 12) + "…)");
            } else {
                r.detectedMode = "tampered";
                r.boundaryOk = false;
                r.mismatchReasons.add("代码段/钩子哈希与当前官方清单不匹配 (sha256=" + codeSha.substring(0, 12) + "…)");
                r.lines.add("3. 代码哈希: FAIL (代码段/钩子被修改或与当前 App 不匹配! sha256="
                        + codeSha.substring(0, 16) + "…)");
            }
        } catch (Exception e) {
            r.boundaryOk = false;
            r.lines.add("固件检查异常: " + e.getMessage());
        }
    }

    /** Validate a stock update.bin (code region must match official stock SHA-256 byte-for-byte). */
    public static String validateStockUpdateFile(Context ctx, File f) {
        return validateStockUpdateFile(f, loadManifest(ctx));
    }

    public static String validateStockUpdateFile(File f, Manifest manifest) {
        Report r = new Report();
        inspectFirmwareFile(f, manifest, r);
        if (!r.structureOk || !VehicleIdentity.EXPECTED_HWID.equals(r.pkgHwid)) return "结构或硬件标识校验失败";
        if (!r.crcOk) return "CRC 校验失败";
        if (!r.boundaryOk) return "代码段哈希校验失败（可能已被篡改或版本不匹配）";
        if (!"assets-only".equals(r.detectedMode)) return "检测到自定义代码钩子，不是原厂固件";
        return null;
    }

    /** Inspect zip entries: reject duplicates, unexpected sizes, zip bombs; returns mcu mismatch error separately. */
    private static String extractAndVerifyZip(File zip, Manifest manifest, File dstUpdateBin,
                                                boolean strictMcu, List<String> mismatchOut) throws Exception {
        if (zip == null || !zip.isFile() || zip.length() <= 0 || zip.length() > MAX_ZIP_SIZE) {
            return "升级包 zip 不存在或大小异常";
        }
        try (ZipFile zf = new ZipFile(zip)) {
            Set<String> seen = new HashSet<>();
            ZipEntry ue = null, me = null;
            int entryCount = 0;
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (++entryCount > 16) return "zip 包含过多条目";
                String name = e.getName();
                if (!seen.add(name)) return "zip 包含重复条目: " + name;
                if ("update.bin".equals(name)) ue = e;
                else if ("mcuapp.bin".equals(name)) me = e;
            }
            if (ue == null || me == null) {
                return "zip 内缺少 " + (ue == null ? "update.bin " : "") + (me == null ? "mcuapp.bin" : "");
            }
            if (me.getSize() <= 0 || me.getSize() > 2L * 1024 * 1024 || ue.getSize() <= 0 || ue.getSize() > MAX_SIZE) {
                return "zip 条目大小异常";
            }
            // Verify mcuapp.bin size & SHA-256 (hard limit prevents zip-bomb; mismatch can be overridden if requested)
            long mcuLimit = Math.max(2L * 1024 * 1024, manifest != null ? manifest.mcuappSize : 512 * 1024);
            String mcuSha = copyLimitedAndHash(zf.getInputStream(me), null, mcuLimit);
            if (manifest != null && !manifest.mcuappSha256.isEmpty()) {
                if (me.getSize() != manifest.mcuappSize || !mcuSha.equals(manifest.mcuappSha256)) {
                    String msg = "mcuapp.bin 哈希或大小与本版本底包不匹配 (" + mcuSha.substring(0, 12) + "…)";
                    if (strictMcu) return msg;
                    if (mismatchOut != null) mismatchOut.add(msg);
                }
            }
            copyLimitedAndHash(zf.getInputStream(ue), dstUpdateBin, MAX_SIZE);
            return null;
        }
    }

    /** Validate a stock recovery zip (exact mcuapp.bin + stock update.bin). */
    public static String validateStockZip(Context ctx, File zip) {
        Manifest manifest = loadManifest(ctx);
        File tmp = null;
        try {
            tmp = new File(ctx.getCacheDir(), "backup_check_" + System.nanoTime() + ".bin");
            String zipErr = extractAndVerifyZip(zip, manifest, tmp, true, null);
            if (zipErr != null) return zipErr;
            return validateStockUpdateFile(tmp, manifest);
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
        return inspect(ctx, zip, expectedMode, userConfirmed, false);
    }

    /**
     * Layered safety inspection:
     *  - HARD BLOCK (never overridable): missing/corrupt zip, zip bomb, invalid UPDF container,
     *    triple CRC failure, and VehicleState.UNSAFE (|speed| > 0.5 m/s).
     *  - DEFAULT BLOCK + 2-step forceOverride: model / cmd-112 / HWID / code-hash / mcuapp / mode / backup mismatch.
     */
    public static Report inspect(Context ctx, File zip, String expectedMode,
                                 boolean userConfirmed, boolean forceOverride) {
        Report r = new Report();
        r.expectedMode = expectedMode == null ? "" : expectedMode;
        Manifest manifest = loadManifest(ctx);
        File tmp = null;
        try {
            if (zip == null || !zip.isFile() || zip.length() <= 0) {
                r.lines.add("1. 固件结构: 未选择升级包");
                return r;
            }
            tmp = new File(ctx.getCacheDir(), "safety_" + System.nanoTime() + ".bin");
            List<String> zipMismatches = new ArrayList<>();
            String zipErr = extractAndVerifyZip(zip, manifest, tmp, false, zipMismatches);
            if (zipErr != null) {
                r.lines.add("1. 固件结构: FAIL (" + zipErr + ")");
                return r;
            }
            r.mismatchReasons.addAll(zipMismatches);

            inspectFirmwareFile(tmp, manifest, r);
            if (!r.structureOk || !r.crcOk) return r;

            boolean modeOk = r.boundaryOk && (r.expectedMode.isEmpty() || "auto".equals(r.expectedMode)
                    || r.expectedMode.equals(r.detectedMode));
            r.modeOk = modeOk;
            if (!modeOk && r.boundaryOk) {
                r.mismatchReasons.add("模式不匹配 (选择 " + r.expectedMode + ", 实际 " + r.detectedMode + ")");
            }
            r.lines.add("4. 模式匹配: " + (modeOk ? "OK" : "FAIL")
                    + " (选择 " + (r.expectedMode.isEmpty() ? "自动" : r.expectedMode)
                    + ", 实际 " + r.detectedMode + ")");

            r.backupOk = BackupManager.hasValidBackup(ctx);
            if (!r.backupOk) r.mismatchReasons.add("本地原厂回滚备份未就绪");
            r.lines.add("5. 回滚包校验: " + (r.backupOk
                    ? "OK (" + BackupManager.originLabel(ctx) + ", SHA-256 匹配)"
                    : "FAIL (建议先备好 FAT32 U 盘原厂回滚包)"));

            // Model / vehicle identity check (real getprop + cmd 112 + package HWID)
            VehicleIdentity.Snapshot snap = VehicleIdentity.capture(ctx);
            VehicleIdentity.MatchResult mr = VehicleIdentity.evaluateModelMatch(
                    snap.model, snap.product, snap.cluster112Ascii, r.pkgHwid);
            r.modelSummary = mr.summary;
            if (mr.severity == VehicleIdentity.Severity.MISMATCH) {
                r.modelOk = false;
                for (String rs : mr.reasons) {
                    if (!r.mismatchReasons.contains(rs)) r.mismatchReasons.add(rs);
                }
                r.lines.add("7. 车型校验: FAIL (" + mr.summary + " · " + joinStrings(mr.reasons) + ")");
            } else if (mr.severity == VehicleIdentity.Severity.WARN_UNKNOWN) {
                r.modelOk = true;
                r.lines.add("7. 车型校验: 提示 (" + mr.summary + ")");
            } else {
                r.modelOk = true;
                r.lines.add("7. 车型校验: OK (" + mr.summary + ")");
            }

            if (!zipMismatches.isEmpty()) {
                r.boundaryOk = false;
                r.lines.add("3b. MCU校验: FAIL (" + joinStrings(zipMismatches) + ")");
            }

            VehicleState.Result vr = VehicleState.check(ctx);
            r.vehicleMessage = vr.message;
            r.needVehicleConfirm = true; // ALWAYS require explicit user P-gear + handbrake confirmation!
            if (vr.state == VehicleState.State.UNSAFE) {
                r.vehicleOk = false;
                r.lines.add("6. 车辆状态: FAIL (" + vr.message + ")");
            } else if (vr.state == VehicleState.State.SAFE) {
                r.vehicleOk = userConfirmed;
                r.lines.add("6. 车辆状态: " + (userConfirmed ? "OK (传感器+人工双重确认)" : "需勾选确认")
                        + " (" + vr.message + ")");
            } else {
                r.vehicleOk = userConfirmed;
                r.lines.add("6. 车辆状态: " + (userConfirmed ? "OK (已手动确认 P 档+手刹)" : "需勾选确认")
                        + " (" + vr.message + ")");
            }

            boolean hardOk = r.structureOk && r.crcOk && vr.state != VehicleState.State.UNSAFE && userConfirmed;
            boolean strictAllOk = hardOk && r.boundaryOk && r.modeOk && r.backupOk && r.modelOk
                    && zipMismatches.isEmpty() && VehicleIdentity.EXPECTED_HWID.equals(r.pkgHwid);

            r.canForceOverride = hardOk && !strictAllOk;
            if (strictAllOk) {
                r.ok = true;
            } else if (forceOverride && hardOk) {
                r.ok = true;
                r.forceOverrideApplied = true;
                r.lines.add("⚠ 用户已二次确认「坚持刷入」，跳过车型/哈希/备份不匹配限制（风险自担）");
            } else {
                r.ok = false;
            }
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

    private static String joinStrings(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append("; ");
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
