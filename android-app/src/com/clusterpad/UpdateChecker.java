package com.clusterpad;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/**
 * GitHub Releases auto-update checker with domestic mirror acceleration + direct fallback.
 * Note: GitHub mirrors and unauthenticated Releases API only work once the repo is Public.
 * Install prefers LocalAdb detached `pm install -r` (avoids head-unit installer issues),
 * falling back to system PackageInstaller via ApkFileProvider and Phone Web Studio download.
 */
public final class UpdateChecker {
    public static final class ReleaseInfo {
        public final String tag;
        public final String version;
        public final String title;
        public final String notes;
        public final String htmlUrl;
        public final String apkName;
        public final String apkUrl;
        public final String sumsUrl;
        public final boolean hasUpdate;
        public final String sourceUsed;

        public ReleaseInfo(String tag, String version, String title, String notes, String htmlUrl,
                           String apkName, String apkUrl, String sumsUrl, boolean hasUpdate, String sourceUsed) {
            this.tag = tag;
            this.version = version;
            this.title = title;
            this.notes = notes;
            this.htmlUrl = htmlUrl;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.sumsUrl = sumsUrl;
            this.hasUpdate = hasUpdate;
            this.sourceUsed = sourceUsed;
        }
    }

    public static final class CheckResult {
        public final boolean ok;
        public final ReleaseInfo release;
        public final String error;

        public CheckResult(boolean ok, ReleaseInfo release, String error) {
            this.ok = ok;
            this.release = release;
            this.error = error;
        }
    }

    public interface DownloadCallback {
        void onProgress(int pct, String msg);
    }

    private UpdateChecker() {}

    public static File latestDownloadedApk(Context ctx) {
        return new File(new File(ctx.getFilesDir(), "updates"), "update_latest.apk");
    }

    /** Compare dotted semver strings (strips leading 'v' and trailing '-suffix'). */
    public static int compareVersions(String a, String b) {
        int[] pa = parseVersionParts(a);
        int[] pb = parseVersionParts(b);
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int[] parseVersionParts(String s) {
        if (s == null) return new int[]{0};
        String t = s.trim();
        if (t.startsWith("v") || t.startsWith("V")) t = t.substring(1);
        int dash = t.indexOf('-');
        if (dash >= 0) t = t.substring(0, dash);
        String[] parts = t.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (Exception ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    /** Extract expected SHA-256 hex digest for targetName from a SHA256SUMS.txt body. */
    public static String parseSha256Sums(String sumsContent, String targetName) {
        if (sumsContent == null || targetName == null || targetName.isEmpty()) return "";
        String want = targetName.trim();
        for (String rawLine : sumsContent.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            String[] toks = line.split("\\s+");
            if (toks.length < 2) continue;
            String hash = toks[0].trim().toLowerCase(Locale.US);
            String file = toks[1].trim();
            if (file.startsWith("*")) file = file.substring(1);
            if (hash.length() == 64 && hash.matches("[0-9a-f]{64}") && file.equals(want)) {
                return hash;
            }
        }
        return "";
    }

    /** Build ordered download candidate URLs: domestic mirrors first, direct GitHub fallback last.
     *  Non-GitHub URLs (e.g. our Cloudflare Worker proxy) are used as-is without mirror prefixing. */
    public static List<String> buildCandidateUrls(String githubUrl, List<String> mirrors) {
        List<String> out = new ArrayList<>();
        if (githubUrl == null || githubUrl.isEmpty()) return out;
        if (!githubUrl.startsWith("https://github.com/") && !githubUrl.startsWith("https://api.github.com/")) {
            out.add(githubUrl);
            return out;
        }
        if (mirrors != null) {
            for (String m : mirrors) {
                if (m == null || m.isEmpty()) continue;
                String prefix = m.endsWith("/") ? m : (m + "/");
                out.add(prefix + githubUrl);
            }
        }
        out.add(githubUrl);
        return out;
    }

    /**
     * Check latest release through a 3-tier domestic-friendly chain:
     *  1) Gitee Releases API (direct inside China, no proxy needed);
     *  2) Cloudflare Worker proxy /update/latest;
     *  3) GitHub API (wrapped by domestic mirrors, then direct).
     */
    /** Ordered release-metadata endpoints: Gitee (direct in CN) -> Worker proxy -> GitHub (+mirrors). */
    public static List<String[]> releaseJsonCandidates(Context ctx) {
        String repo = AppConfig.githubRepo(ctx);
        String giteeRepo = AppConfig.giteeRepo(ctx);
        List<String> mirrors = AppConfig.mirrorList(ctx);
        List<String[]> candidates = new ArrayList<>();
        candidates.add(new String[]{ "https://gitee.com/api/v5/repos/" + giteeRepo + "/releases/latest", "Gitee" });
        String worker = AppConfig.updateWorkerUrl(ctx);
        if (worker != null && !worker.isEmpty()) {
            candidates.add(new String[]{ worker + "/update/latest", "Cloudflare Worker" });
        }
        String apiUrl = "https://api.github.com/repos/" + repo + "/releases/latest";
        for (String u : buildCandidateUrls(apiUrl, mirrors)) {
            String label = u.startsWith("https://api.github.com/") ? "GitHub API" : "GitHub 镜像";
            candidates.add(new String[]{ u, label });
        }
        return candidates;
    }

    /** Public HTTP helper for firmware downloads (same UA/timeout conventions as update checks). */
    public static byte[] httpGetBytes(String url, int connMs, int readMs, int maxBytes, String accept) throws Exception {
        return httpGet(url, connMs, readMs, maxBytes, accept);
    }

    /** Find the matching '}' for an opening '{' at openIdx, skipping quoted strings and nested objects. */
    private static int findMatchingBrace(String s, int openIdx) {
        if (s == null || openIdx < 0 || openIdx >= s.length() || s.charAt(openIdx) != '{') return -1;
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) { esc = false; continue; }
                if (c == '\\') { esc = true; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    /** Find the matching ']' for an opening '[' at openIdx, skipping quoted strings. */
    private static int findMatchingBracket(String s, int openIdx) {
        if (s == null || openIdx < 0 || openIdx >= s.length() || s.charAt(openIdx) != '[') return -1;
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) { esc = false; continue; }
                if (c == '\\') { esc = true; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    /** Pure helper: map every asset name to its download URL from Gitee/Worker/GitHub release JSON. */
    public static Map<String, String> parseAssetUrls(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null) return out;
        int assetsIdx = json.indexOf("\"assets\"");
        if (assetsIdx < 0) return out;
        int lb = json.indexOf('[', assetsIdx);
        int rb = findMatchingBracket(json, lb);
        if (lb < 0 || rb <= lb) return out;
        String arr = json.substring(lb + 1, rb);
        int pos = 0;
        while (true) {
            int s = arr.indexOf('{', pos);
            if (s < 0) break;
            int e = findMatchingBrace(arr, s);
            if (e < 0) break;
            String obj = arr.substring(s + 1, e);
            String nm = firstStringField(obj, "name");
            String dl = firstStringField(obj, "browser_download_url");
            if (dl.isEmpty()) dl = firstStringField(obj, "download_url");
            if (!nm.isEmpty() && !dl.isEmpty() && !out.containsKey(nm)) out.put(nm, dl);
            pos = e + 1;
        }
        return out;
    }

    /**
     * Pure helper: choose the fresher release between two sources.
     * When both report the same version, keeps {@code current} (preserving domestic Gitee priority);
     * when {@code candidate} has a strictly newer version (e.g. Gitee sync lagged behind Worker/GitHub),
     * upgrades to {@code candidate}.
     */
    public static ReleaseInfo pickBestRelease(ReleaseInfo current, ReleaseInfo candidate) {
        if (candidate == null) return current;
        if (current == null) return candidate;
        return compareVersions(candidate.version, current.version) > 0 ? candidate : current;
    }

    public static CheckResult checkLatest(Context ctx) {
        List<String[]> candidates = releaseJsonCandidates(ctx);

        String lastErr = "";
        boolean saw404Or401 = false;
        ReleaseInfo best = null;
        for (String[] cand : candidates) {
            String url = cand[0], label = cand[1];
            boolean isPrimary = "Gitee".equals(label) || "Cloudflare Worker".equals(label);
            // Once we have a result from our fast primary sources (Gitee + Worker), skip slow GitHub fallbacks.
            if (best != null && !isPrimary) break;
            try {
                byte[] data = httpGet(url, 8000, 12000, 1024 * 1024, "application/json");
                String body = new String(data, StandardCharsets.UTF_8);
                ReleaseInfo info = parseReleaseJsonPure(body, AppConfig.APP_VERSION, label);
                if (info == null) info = parseReleaseJson(body, AppConfig.APP_VERSION, label);
                if (info != null) {
                    ReleaseInfo prev = best;
                    best = pickBestRelease(best, info);
                    if (prev != null && best == info) {
                        AppLog.log(ctx, "UPDATE", label + " 版本更新 (" + info.tag
                                + " > " + prev.tag + " from " + prev.sourceUsed + ")，优先采用");
                    }
                    // If a fallback (non-primary) succeeded when primaries failed, stop immediately.
                    if (!isPrimary) break;
                }
            } catch (HttpStatusException hse) {
                if (hse.code == 404 || hse.code == 401 || hse.code == 403) saw404Or401 = true;
                lastErr = "HTTP " + hse.code;
            } catch (Exception e) {
                lastErr = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        }
        if (best != null) {
            AppLog.log(ctx, "UPDATE", "检查更新成功 (" + best.sourceUsed + "): 最新 " + best.tag
                    + " (当前 v" + AppConfig.APP_VERSION + ")");
            return new CheckResult(true, best, "");
        }
        String msg;
        if (saw404Or401) {
            msg = "无法读取 Release（" + lastErr + "）。如果仓库当前仍是 Private 私有状态，请先转为 Public 公开仓库，或到「⚙ 高级」确认仓库名。";
        } else {
            msg = "检查更新失败：" + lastErr + "（请确认车机已联网或更换国内镜像）";
        }
        AppLog.log(ctx, "UPDATE", msg);
        return new CheckResult(false, null, msg);
    }

    /**
     * Pure-Java (regex based, host-testable) release JSON parser compatible with Gitee v5 API,
     * the Cloudflare Worker proxy and GitHub Releases API.
     */
    public static ReleaseInfo parseReleaseJsonPure(String json, String currentVer, String sourceUsed) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            String tag = firstStringField(json, "tag_name");
            if (tag.isEmpty()) return null;
            String ver = tag.startsWith("v") || tag.startsWith("V") ? tag.substring(1) : tag;
            int assetsIdx = json.indexOf("\"assets\"");
            String head = assetsIdx > 0 ? json.substring(0, assetsIdx) : json;
            String title = firstStringField(head, "name");
            if (title.isEmpty()) title = tag;
            String notes = firstStringField(head, "body");
            String htmlUrl = firstStringField(head, "html_url");
            String apkName = "", apkUrl = "", sumsUrl = "";
            if (assetsIdx >= 0) {
                int lb = json.indexOf('[', assetsIdx);
                int rb = findMatchingBracket(json, lb);
                if (lb >= 0 && rb > lb) {
                    String arr = json.substring(lb + 1, rb);
                    int pos = 0;
                    while (true) {
                        int s = arr.indexOf('{', pos);
                        if (s < 0) break;
                        int e = findMatchingBrace(arr, s);
                        if (e < 0) break;
                        String obj = arr.substring(s + 1, e);
                        String nm = firstStringField(obj, "name");
                        String dl = firstStringField(obj, "browser_download_url");
                        if (dl.isEmpty()) dl = firstStringField(obj, "download_url");
                        if (nm.endsWith(".apk") && apkUrl.isEmpty()) {
                            apkName = nm;
                            apkUrl = dl;
                        } else if ("SHA256SUMS.txt".equalsIgnoreCase(nm)) {
                            sumsUrl = dl;
                        }
                        pos = e + 1;
                    }
                }
            }
            boolean hasUpdate = compareVersions(ver, currentVer) > 0;
            return new ReleaseInfo(tag, ver, title, notes, htmlUrl, apkName, apkUrl, sumsUrl, hasUpdate, sourceUsed);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String firstStringField(String json, String key) {
        if (json == null || key == null) return "";
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"" + java.util.regex.Pattern.quote(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                    .matcher(json);
            if (!m.find()) return "";
            return unescapeJson(m.group(1));
        } catch (Throwable t) {
            return "";
        }
    }

    private static String unescapeJson(String s) {
        if (s == null || s.indexOf('\\') < 0) return s == null ? "" : s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != '\\' || i + 1 >= s.length()) { sb.append(ch); continue; }
            char n = s.charAt(++i);
            switch (n) {
                case 'n': sb.append('\n'); break;
                case 'r': sb.append('\r'); break;
                case 't': sb.append('\t'); break;
                case '"': sb.append('"'); break;
                case '\\': sb.append('\\'); break;
                case '/': sb.append('/'); break;
                case 'u':
                    if (i + 4 < s.length()) {
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                            i += 4;
                        } catch (Exception ignored) {}
                    }
                    break;
                default: sb.append(n); break;
            }
        }
        return sb.toString();
    }

    public static ReleaseInfo parseReleaseJson(String json, String currentVer, String sourceUsed) {
        try {
            JSONObject obj = new JSONObject(json);
            String tag = obj.optString("tag_name", "").trim();
            if (tag.isEmpty()) return null;
            String ver = tag.startsWith("v") || tag.startsWith("V") ? tag.substring(1) : tag;
            String title = obj.optString("name", tag);
            String notes = obj.optString("body", "");
            String htmlUrl = obj.optString("html_url", "");
            String apkName = "", apkUrl = "", sumsUrl = "";
            JSONArray assets = obj.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String nm = a.optString("name", "");
                    String dl = a.optString("browser_download_url", "");
                    if (nm.endsWith(".apk") && apkUrl.isEmpty()) {
                        apkName = nm;
                        apkUrl = dl;
                    } else if ("SHA256SUMS.txt".equalsIgnoreCase(nm)) {
                        sumsUrl = dl;
                    }
                }
            }
            boolean hasUpdate = compareVersions(ver, currentVer) > 0;
            return new ReleaseInfo(tag, ver, title, notes, htmlUrl, apkName, apkUrl, sumsUrl, hasUpdate, sourceUsed);
        } catch (Exception e) {
            return null;
        }
    }

    public static File downloadAndVerifyApk(Context ctx, ReleaseInfo info, DownloadCallback cb) throws Exception {
        if (info == null || info.apkUrl == null || info.apkUrl.isEmpty()) {
            throw new Exception("该 Release 未附带 APK 安装包");
        }
        List<String> mirrors = AppConfig.mirrorList(ctx);
        String expectedSha = "";
        if (info.sumsUrl != null && !info.sumsUrl.isEmpty()) {
            if (cb != null) cb.onProgress(5, "正在获取 SHA256 校验清单…");
            for (String u : buildCandidateUrls(info.sumsUrl, mirrors)) {
                try {
                    byte[] raw = httpGet(u, 8000, 15000, 512 * 1024, "*/*");
                    expectedSha = parseSha256Sums(new String(raw, StandardCharsets.UTF_8), info.apkName);
                    if (!expectedSha.isEmpty()) break;
                } catch (Exception ignored) {}
            }
        }

        File dir = new File(ctx.getFilesDir(), "updates");
        if (!dir.exists()) dir.mkdirs();
        File dst = latestDownloadedApk(ctx);
        File tmp = new File(dir, "update_download.apk");
        Exception lastEx = null;
        for (String u : buildCandidateUrls(info.apkUrl, mirrors)) {
            try {
                if (cb != null) cb.onProgress(10, "正在下载 " + info.apkName + "…");
                downloadToFile(u, tmp, cb);
                lastEx = null;
                break;
            } catch (Exception e) {
                lastEx = e;
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
        if (lastEx != null) throw new Exception("所有下载源均失败: " + lastEx.getMessage());
        if (!tmp.isFile() || tmp.length() < 100 * 1024) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new Exception("下载的 APK 文件异常或过小");
        }

        String gotSha = BackupManager.sha256(tmp);
        if (!expectedSha.isEmpty() && !expectedSha.equalsIgnoreCase(gotSha)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new Exception("APK SHA-256 校验失败！已拒绝安装 (got=" + gotSha.substring(0, 12) + "…)");
        }
        if (!verifyApkSignatureMatches(ctx, tmp)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new Exception("新 APK 签名与当前已安装版本不一致（或安装包损坏），已拒绝覆盖安装以免丢失数据！");
        }
        AtomicFiles.moveReplace(tmp, dst);
        if (cb != null) cb.onProgress(100, "校验通过，准备安装");
        AppLog.log(ctx, "UPDATE", "APK 下载校验成功: " + info.apkName + " sha256=" + gotSha.substring(0, 12));
        return dst;
    }

    /** Verify downloaded archive has the exact same signing certificate as current running app. */
    @SuppressWarnings("deprecation")
    public static boolean verifyApkSignatureMatches(Context ctx, File apk) {
        try {
            PackageManager pm = ctx.getPackageManager();
            // Android 9 (API 28) AOSP bug: getPackageArchiveInfo() only collects certificates when
            // GET_SIGNATURES is included alongside GET_SIGNING_CERTIFICATES.
            int flags = Build.VERSION.SDK_INT >= 28
                    ? (PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_SIGNATURES)
                    : PackageManager.GET_SIGNATURES;
            PackageInfo cur = pm.getPackageInfo(ctx.getPackageName(), flags);
            PackageInfo next = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            if (cur == null || next == null) {
                AppLog.log(ctx, "UPDATE", "签名校验失败: cur=" + (cur != null) + " next=" + (next != null));
                return false;
            }
            if (!ctx.getPackageName().equals(next.packageName)) {
                AppLog.log(ctx, "UPDATE", "包名不匹配: " + next.packageName);
                return false;
            }
            String curHash = firstSignerSha256(cur);
            String nextHash = firstSignerSha256(next);
            boolean ok = !curHash.isEmpty() && curHash.equals(nextHash);
            if (!ok) {
                AppLog.log(ctx, "UPDATE", "签名证书不匹配: cur=" + curHash + " next=" + nextHash);
            }
            return ok;
        } catch (Throwable t) {
            AppLog.log(ctx, "UPDATE", "签名校验异常: " + t.getMessage());
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static String firstSignerSha256(PackageInfo pi) throws Exception {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            sigs = pi.signingInfo.hasMultipleSigners()
                    ? pi.signingInfo.getApkContentsSigners()
                    : pi.signingInfo.getSigningCertificateHistory();
        }
        if (sigs == null || sigs.length == 0) sigs = pi.signatures;
        if (sigs == null || sigs.length == 0) return "";
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(sigs[0].toByteArray());
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        return sb.toString();
    }

    private static final String KEY_PENDING_OTA_RELAUNCH = "pending_ota_relaunch";
    private static final String STAGED_TMP_APK = "/data/local/tmp/cp_upd.apk";
    private static final String STAGED_TMP_LOG = "/data/local/tmp/cp_upd.log";

    public static void setPendingOtaRelaunch(Context ctx, boolean pending) {
        if (ctx == null) return;
        try {
            // commit() synchronously so the flag is persisted before pm install-commit kills us.
            ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_PENDING_OTA_RELAUNCH, pending).commit();
        } catch (Throwable ignored) {}
    }

    public static boolean consumePendingOtaRelaunch(Context ctx) {
        if (ctx == null) return false;
        try {
            android.content.SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            boolean v = sp.getBoolean(KEY_PENDING_OTA_RELAUNCH, false);
            if (v) sp.edit().putBoolean(KEY_PENDING_OTA_RELAUNCH, false).apply();
            return v;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Pure helper: extract numeric session ID from `pm install-create` output. */
    public static int parseInstallSessionId(String out) {
        if (out == null || out.isEmpty()) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\[(\\d+)\\]")
                .matcher(out);
        if (!m.find()) return -1;
        try {
            int id = Integer.parseInt(m.group(1));
            return id > 0 ? id : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Pure helper: parse byte count returned by `wc -c < file` / `stat -c %s file`. */
    public static long parseRemoteFileSize(String out) {
        if (out == null) return -1L;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(out.trim());
        if (!m.find()) return -1L;
        try {
            return Long.parseLong(m.group(1));
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** Pure helper: only add `-d` when actually installing an older versionCode. */
    public static boolean needsDowngradeFlag(long curVersionCode, long nextVersionCode) {
        return curVersionCode > 0 && nextVersionCode > 0 && nextVersionCode < curVersionCode;
    }

    /** Pure helper: build a fully detached shell command (setsid + </dev/null) immune to PTY hangup. */
    public static String buildDetachedRelaunchCmd(String tmpApkPath, String logPath) {
        String body = "sleep 2; rm -f \"" + tmpApkPath + "\"; "
                + "if [ ! -f /data/local/tmp/cp_upd.cancel ]; then "
                + "for i in 1 2 3 4 5 6 7 8 9 10; do pidof com.clusterpad >/dev/null 2>&1 || break; sleep 1; done; "
                + "sleep 1; am start -f 0x10000000 -n com.clusterpad/.MainActivity; "
                + "fi; rm -f /data/local/tmp/cp_upd.cancel";
        return "rm -f /data/local/tmp/cp_upd.cancel; "
                + "if command -v setsid >/dev/null 2>&1; then "
                + "setsid sh -c 'trap \"\" HUP; " + body + "' </dev/null >\"" + logPath + "\" 2>&1 & "
                + "else nohup sh -c 'trap \"\" HUP; " + body + "' </dev/null >\"" + logPath + "\" 2>&1 & fi; "
                + "echo LAUNCHED";
    }

    private static void copyFileStreaming(File src, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, dst.getName() + ".part");
        try (java.io.FileInputStream in = new java.io.FileInputStream(src);
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            try { out.getFD().sync(); } catch (Exception ignored) {}
        }
        AtomicFiles.moveReplace(tmp, dst);
    }

    @SuppressWarnings("deprecation")
    private static long[] readVersionCodes(Context ctx, File apk) {
        long curCode = -1L, nextCode = -1L;
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo cur = pm.getPackageInfo(ctx.getPackageName(), 0);
            PackageInfo next = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            if (Build.VERSION.SDK_INT >= 28) {
                if (cur != null) curCode = cur.getLongVersionCode();
                if (next != null) nextCode = next.getLongVersionCode();
            } else {
                if (cur != null) curCode = cur.versionCode;
                if (next != null) nextCode = next.versionCode;
            }
        } catch (Throwable ignored) {}
        return new long[]{curCode, nextCode};
    }

    private static String stageApkForAdb(Context ctx, File apk) {
        long wantSize = apk.length();
        // 1. Best path: direct ADB sync: SEND (zero storage permission, zero /sdcard dependency).
        if (LocalAdb.pushFile(ctx, apk, STAGED_TMP_APK)) {
            long got = parseRemoteFileSize(LocalAdb.shell(ctx, "wc -c < " + STAGED_TMP_APK));
            if (got == wantSize) {
                AppLog.log(ctx, "UPDATE", "已通过 LocalAdb sync 直推安装包 (" + wantSize + " B)");
                return null;
            }
            AppLog.log(ctx, "UPDATE", "sync 直推大小不符 (got=" + got + ", want=" + wantSize + ")，尝试目录回退");
        } else {
            AppLog.log(ctx, "UPDATE", "LocalAdb sync 直推不可用 (" + LocalAdb.getLastDetail() + ")，尝试目录中转");
        }

        // 2. Fallback: app external dir (no runtime permission required on Android 9), then /sdcard/Download.
        List<File> stagingTargets = new ArrayList<>();
        try {
            File ext = ctx.getExternalFilesDir("updates");
            if (ext != null) stagingTargets.add(new File(ext, "ClusterPad_update.apk"));
        } catch (Throwable ignored) {}
        stagingTargets.add(new File("/sdcard/Download/ClusterPad_update.apk"));

        String lastErr = LocalAdb.getLastDetail();
        for (File pub : stagingTargets) {
            try {
                copyFileStreaming(apk, pub);
                String cpRes = LocalAdb.shell(ctx,
                        "cp \"" + pub.getAbsolutePath() + "\" " + STAGED_TMP_APK
                                + " && chmod 644 " + STAGED_TMP_APK + " && wc -c < " + STAGED_TMP_APK,
                        30000);
                //noinspection ResultOfMethodCallIgnored
                pub.delete();
                long got = parseRemoteFileSize(cpRes);
                if (got == wantSize) {
                    AppLog.log(ctx, "UPDATE", "已通过 " + pub.getParent() + " 中转至 " + STAGED_TMP_APK);
                    return null;
                }
                lastErr = "中转失败 (" + pub.getAbsolutePath() + "): "
                        + (cpRes == null ? LocalAdb.getLastDetail() : cpRes.trim());
            } catch (Throwable t) {
                lastErr = pub.getAbsolutePath() + ": " + t.getMessage();
            }
        }
        return "LocalAdb 不可用或无法写入临时安装包 (" + lastErr + ")";
    }

    /**
     * Install via LocalAdb using direct `sync:` push (with externalFilesDir streaming fallback)
     * and synchronous `pm install-create` / `install-write` / `install-commit` so failures are
     * reported accurately instead of returning fake success from a killed `nohup` subshell.
     * Returns null when install was committed/triggered successfully, else error message.
     */
    public static String installViaLocalAdb(Context ctx, File apk) {
        try {
            if (apk == null || !apk.isFile() || apk.length() < 1024) {
                return "安装包不存在或损坏";
            }
            // Capture any previous install log for diagnostics.
            String prevLog = LocalAdb.shell(ctx, "tail -n 6 " + STAGED_TMP_LOG + " 2>/dev/null || true", 5000);
            if (prevLog != null && !prevLog.trim().isEmpty()) {
                AppLog.log(ctx, "UPDATE", "上次安装日志: " + prevLog.trim().replace('\n', ' '));
            }

            String stageErr = stageApkForAdb(ctx, apk);
            if (stageErr != null) return stageErr;

            long[] codes = readVersionCodes(ctx, apk);
            boolean allowDowngrade = needsDowngradeFlag(codes[0], codes[1]);
            String flags = "-r" + (allowDowngrade ? " -d" : "");
            long apkSize = apk.length();

            // Preferred: atomic session install (validates & streams completely before killing our process).
            String createRes = LocalAdb.shell(ctx, "pm install-create " + flags, 15000);
            int sessionId = parseInstallSessionId(createRes);
            if (sessionId > 0) {
                String writeRes = LocalAdb.shell(ctx,
                        "pm install-write -S " + apkSize + " " + sessionId + " base.apk " + STAGED_TMP_APK,
                        60000);
                if (writeRes == null || !writeRes.contains("Success")) {
                    LocalAdb.shell(ctx, "pm install-abandon " + sessionId + "; rm -f " + STAGED_TMP_APK, 10000);
                    return "LocalAdb 写入安装会话失败: "
                            + (writeRes == null ? LocalAdb.getLastDetail() : writeRes.trim());
                }
                setPendingOtaRelaunch(ctx, true);
                // Launch detached relauncher as backup alongside BootAndWakeReceiver MY_PACKAGE_REPLACED.
                LocalAdb.shell(ctx, buildDetachedRelaunchCmd(STAGED_TMP_APK, STAGED_TMP_LOG), 8000);
                AppLog.log(ctx, "UPDATE", "已提交 LocalAdb 安装会话 #" + sessionId + " (" + flags + ")");
                String commitRes = LocalAdb.shell(ctx, "pm install-commit " + sessionId, 60000);
                if (commitRes != null && commitRes.contains("Failure")) {
                    setPendingOtaRelaunch(ctx, false);
                    LocalAdb.shell(ctx, "touch /data/local/tmp/cp_upd.cancel; pm install-abandon "
                            + sessionId + "; rm -f " + STAGED_TMP_APK, 10000);
                    return "LocalAdb 安装被系统拒绝: " + commitRes.trim();
                }
                if (commitRes != null && commitRes.contains("Success")) {
                    LocalAdb.shell(ctx, "rm -f " + STAGED_TMP_APK, 5000);
                    AppLog.log(ctx, "UPDATE", "LocalAdb 会话 #" + sessionId + " 安装成功");
                } else {
                    // Socket EOF/reset during commit is expected when PackageManager replaces & kills our process.
                    AppLog.log(ctx, "UPDATE", "LocalAdb 会话 #" + sessionId + " 已提交（等待系统完成替换并重启）");
                }
                return null;
            }

            // Fallback for stripped ROMs without `pm install-create`: synchronous `pm install`.
            AppLog.log(ctx, "UPDATE", "pm install-create 不可用 ("
                    + (createRes == null ? LocalAdb.getLastDetail() : createRes.trim())
                    + ")，回退 pm install " + flags);
            setPendingOtaRelaunch(ctx, true);
            LocalAdb.shell(ctx, buildDetachedRelaunchCmd(STAGED_TMP_APK, STAGED_TMP_LOG), 8000);
            String res = LocalAdb.shell(ctx, "pm install " + flags + " " + STAGED_TMP_APK, 60000);
            if (res != null && res.contains("Failure")) {
                setPendingOtaRelaunch(ctx, false);
                LocalAdb.shell(ctx, "touch /data/local/tmp/cp_upd.cancel; rm -f " + STAGED_TMP_APK, 5000);
                return "LocalAdb pm install 失败: " + res.trim();
            }
            if (res != null && res.contains("Success")) {
                LocalAdb.shell(ctx, "rm -f " + STAGED_TMP_APK, 5000);
                AppLog.log(ctx, "UPDATE", "LocalAdb pm install 覆盖安装成功");
                return null;
            }
            // If socket dropped mid-install, wait briefly? Actually our process is killed on success.
            AppLog.log(ctx, "UPDATE", "LocalAdb pm install 已发出（无同步响应: " + LocalAdb.getLastDetail() + "）");
            return null;
        } catch (Throwable t) {
            setPendingOtaRelaunch(ctx, false);
            return "LocalAdb 安装失败: " + t.getMessage();
        }
    }

    /** Fallback: open Android system package installer via ApkFileProvider. */
    public static void launchSystemInstaller(Context ctx, File apk) throws Exception {
        Uri uri = Uri.parse("content://" + ApkFileProvider.AUTHORITY + "/" + apk.getName());
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ctx.startActivity(i);
    }

    private static final class HttpStatusException extends Exception {
        final int code;
        HttpStatusException(int code) { super("HTTP " + code); this.code = code; }
    }

    private static byte[] httpGet(String urlStr, int connMs, int readMs, int maxBytes, String accept) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(connMs);
        conn.setReadTimeout(readMs);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "ClusterPad/" + AppConfig.APP_VERSION);
        conn.setRequestProperty("Accept", accept);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new HttpStatusException(code);
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (bos.size() + n > maxBytes) throw new Exception("响应过大");
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void downloadToFile(String urlStr, File dst, DownloadCallback cb) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(45000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "ClusterPad/" + AppConfig.APP_VERSION);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new HttpStatusException(code);
            long total = conn.getContentLengthLong();
            long got = 0;
            int lastPct = -5;
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    if (got > 100L * 1024 * 1024) throw new Exception("APK 超过 100MB 上限");
                    if (cb != null && total > 0) {
                        int pct = 10 + (int) (got * 85L / total);
                        if (pct - lastPct >= 5) {
                            lastPct = pct;
                            cb.onProgress(pct, "正在下载 " + (got / 1024 / 1024) + " / " + (total / 1024 / 1024) + " MB");
                        }
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }
}
