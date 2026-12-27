package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Real head-unit & cluster identity reader plus pure-Java model/version mismatch evaluator.
 * Baseline target: 2024 Baojun Yep Plus Flagship (SGMW E260S / AMT630HV100 / HWID HV10260P).
 */
public final class VehicleIdentity {
    public static final String EXPECTED_HWID = "HV10260P";
    public static final String KEY_112_HEX = "cluster_112_raw_hex";
    public static final String KEY_112_ASCII = "cluster_112_raw_ascii";
    public static final String KEY_112_TIME = "cluster_112_time";

    public enum Severity { MATCH, WARN_UNKNOWN, MISMATCH }

    public static final class MatchResult {
        public final Severity severity;
        public final String summary;
        public final List<String> reasons = new ArrayList<>();

        public MatchResult(Severity severity, String summary) {
            this.severity = severity;
            this.summary = summary;
        }
    }

    public static final class Snapshot {
        public final String model;
        public final String device;
        public final String brand;
        public final String product;
        public final String displayId;
        public final String cluster112Hex;
        public final String cluster112Ascii;
        public final String fwLabel;
        public final String oemTheme;

        public Snapshot(String model, String device, String brand, String product, String displayId,
                        String cluster112Hex, String cluster112Ascii, String fwLabel, String oemTheme) {
            this.model = nn(model);
            this.device = nn(device);
            this.brand = nn(brand);
            this.product = nn(product);
            this.displayId = nn(displayId);
            this.cluster112Hex = nn(cluster112Hex);
            this.cluster112Ascii = nn(cluster112Ascii);
            this.fwLabel = nn(fwLabel);
            this.oemTheme = nn(oemTheme);
        }

        public String compactSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append("车机: ").append(model.isEmpty() ? "未知" : model);
            if (!device.isEmpty() && !device.equals(model)) sb.append(" (").append(device).append(')');
            sb.append(" | 仪表心跳: ").append(fwLabel.isEmpty() ? "离线" : fwLabel);
            if (!cluster112Ascii.isEmpty()) sb.append(" | 112: ").append(cluster112Ascii);
            else if (!cluster112Hex.isEmpty()) {
                String h = cluster112Hex.length() > 32 ? cluster112Hex.substring(0, 32) + "…" : cluster112Hex;
                sb.append(" | 112 hex: ").append(h);
            } else {
                sb.append(" | 112: 尚未采集");
            }
            return sb.toString();
        }
    }

    private VehicleIdentity() {}

    private static String nn(String s) {
        return s == null ? "" : s.trim();
    }

    public static String getProp(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object v = sp.getMethod("get", String.class, String.class).invoke(null, key, "");
            return v instanceof String ? ((String) v).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void save112Response(Context ctx, String hex, String ascii) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_112_HEX, nn(hex))
                .putString(KEY_112_ASCII, nn(ascii))
                .putLong(KEY_112_TIME, System.currentTimeMillis())
                .apply();
    }

    public static Snapshot capture(Context ctx) {
        String model = firstNonEmpty(getProp("ro.product.model"), Build.MODEL);
        String device = firstNonEmpty(getProp("ro.product.device"), Build.DEVICE);
        String brand = firstNonEmpty(getProp("ro.product.brand"), Build.BRAND);
        String product = firstNonEmpty(getProp("ro.product.name"), Build.PRODUCT);
        String displayId = firstNonEmpty(getProp("ro.build.display.id"), Build.DISPLAY);
        String hex = "", ascii = "";
        if (ctx != null) {
            SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            hex = sp.getString(KEY_112_HEX, "");
            ascii = sp.getString(KEY_112_ASCII, "");
        }
        ReverseChannel rev = ReverseChannel.get();
        return new Snapshot(model, device, brand, product, displayId, hex, ascii,
                rev.isActive() ? rev.firmwareVersionLabel() : "", rev.oemThemeLabel());
    }

    public static String firstNonEmpty(String a, String b) {
        String sa = nn(a);
        return !sa.isEmpty() ? sa : nn(b);
    }

    /** Extract clean ASCII tokens from raw bytes (for logging/comparing cmd 112 responses). */
    public static String extractPrintableAscii(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) {
            int c = b & 0xFF;
            if (c >= 0x20 && c <= 0x7E) sb.append((char) c);
            else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') sb.append(' ');
        }
        return sb.toString().trim().replaceAll("\\s+", " ");
    }

    public static String toHex(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        return sb.toString();
    }

    /**
     * Pure-Java compatibility evaluation (host-testable).
     * Flags definite mismatches against E260S / HV10260P without falsely rejecting unknown Android build strings
     * (many SGMW trims report generic MT6771/alps model strings).
     */
    public static MatchResult evaluateModelMatch(String headUnitModel, String headUnitProduct,
                                                 String cluster112Ascii, String pkgHwid) {
        List<String> mismatch = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        String pkg = nn(pkgHwid);
        String c112 = nn(cluster112Ascii).toUpperCase(Locale.US);
        String combinedHu = (nn(headUnitModel) + " " + nn(headUnitProduct)).toUpperCase(Locale.US);

        if (!pkg.isEmpty() && !EXPECTED_HWID.equals(pkg)) {
            mismatch.add("固件包 HWID=" + pkg + "（本机基准为 " + EXPECTED_HWID + "）");
        }
        if (!c112.isEmpty()) {
            // If cluster 112 explicitly reports an HV* hardware ID different from HV10260P, flag mismatch.
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("HV[0-9A-Z]{4,8}").matcher(c112);
            boolean sawAnyHv = false;
            boolean sawMatchHv = false;
            while (m.find()) {
                sawAnyHv = true;
                String id = m.group();
                if (EXPECTED_HWID.equals(id)) sawMatchHv = true;
                else mismatch.add("仪表 112 返回硬件标识=" + id + "（基准为 " + EXPECTED_HWID + "）");
            }
            if (!sawAnyHv && c112.contains("630") && !c112.contains("630H")) {
                unknown.add("仪表 112 响应未包含标准 630H/HV10260P 标识: " + c112);
            }
            if (sawAnyHv && !sawMatchHv) {
                // mismatch already populated above
            }
            // Real-car E260S cmd 112 example: "p 26131554 8450555 E260SP600HA0140007"
            java.util.regex.Matcher cm = java.util.regex.Pattern.compile("([EFN]\\d{3}[A-Z]?|CN\\d{3}[A-Z]?)").matcher(c112);
            while (cm.find()) {
                String code = cm.group(1);
                if (!code.equals("E260S") && !code.startsWith("E260")) {
                    mismatch.add("仪表 112 包含其他车型代码=" + code + "（基准为 E260S）");
                }
            }
        } else {
            unknown.add("尚未读取到仪表 112 原始版本响应");
        }

        // Check known other SGMW / non-E260S model codes if explicitly exposed in ro.product.*
        java.util.regex.Matcher em = java.util.regex.Pattern.compile("\\b(E\\d{3}[A-Z]?|F\\d{3}[A-Z]?|N\\d{3}[A-Z]?|CN\\d{3}[A-Z]?)\\b").matcher(combinedHu);
        while (em.find()) {
            String code = em.group(1);
            if (!code.equals("E260S") && !code.startsWith("E260")) {
                mismatch.add("车机属性包含其他车型代码=" + code + "（基准为 E260S）");
            }
        }

        if (!mismatch.isEmpty()) {
            MatchResult r = new MatchResult(Severity.MISMATCH, "检测到车型或硬件标识不匹配");
            r.reasons.addAll(mismatch);
            return r;
        }
        if (!unknown.isEmpty()) {
            MatchResult r = new MatchResult(Severity.WARN_UNKNOWN, "暂无法 100% 确认车型（首次读取或通用型号）");
            r.reasons.addAll(unknown);
            return r;
        }
        String matchedTag = c112.contains("E260S") && !c112.contains(EXPECTED_HWID)
                ? "E260S / " + EXPECTED_HWID
                : EXPECTED_HWID;
        return new MatchResult(Severity.MATCH, "与基准车型/硬件标识一致 (" + matchedTag + ")");
    }
}
