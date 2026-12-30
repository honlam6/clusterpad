package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal anonymous usage counter (strictly zero PII):
 *  - random install UUID generated locally on first run;
 *  - at most one successful ping per calendar day: install id + app version + version code +
 *    active style id + firmware version + casting flag (never VIN / serial / MAC / model /
 *    location / account / logs);
 *  - KEY_LAST_DAY is written ONLY after an HTTP 2xx response, so failures retry with
 *    30s -> 2m -> 10m -> 30m exponential backoff (never locked out for the whole day);
 *  - supports primary/backup endpoints (custom domain first when configured).
 */
public final class UsageStats {
    public static final String KEY_ENABLED = "usage_stats_enabled";
    public static final String KEY_URL_OVERRIDE = "usage_stats_url";
    private static final String KEY_ID = "usage_stats_install_id";
    private static final String KEY_LAST_DAY = "usage_stats_last_day";
    private static final String KEY_LAST_RESULT = "usage_stats_last_result";
    private static final String KEY_FAIL_COUNT = "usage_stats_fail_count";
    private static final String KEY_LAST_FAIL_AT = "usage_stats_last_fail_at";
    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);

    private UsageStats() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    /** Primary endpoint (kept for compatibility). */
    public static String endpoint(Context ctx) {
        List<String> all = endpoints(ctx);
        return all.isEmpty() ? "" : all.get(0);
    }

    /** All configured endpoints in priority order: user override, else AppConfig.USAGE_STATS_URLS. */
    public static List<String> endpoints(Context ctx) {
        List<String> out = new ArrayList<>();
        if (ctx != null) {
            String u = prefs(ctx).getString(KEY_URL_OVERRIDE, "");
            if (u != null && !u.trim().isEmpty()) {
                for (String part : u.split("[,;\\s]+")) {
                    String t = part.trim();
                    if (!t.isEmpty() && !out.contains(t)) out.add(t);
                }
                if (!out.isEmpty()) return out;
            }
        }
        if (AppConfig.USAGE_STATS_URLS != null) {
            for (String s : AppConfig.USAGE_STATS_URLS) {
                if (s != null && !s.trim().isEmpty() && !out.contains(s.trim())) out.add(s.trim());
            }
        }
        return out;
    }

    /** Stable random UUID generated locally; not derived from any device identifier. */
    public static String installId(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        String id = sp.getString(KEY_ID, "");
        if (id != null && !id.isEmpty()) return id;
        id = UUID.randomUUID().toString();
        sp.edit().putString(KEY_ID, id).apply();
        return id;
    }

    public static String buildPingUrl(String baseUrl, String installId, String version, int versionCode) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) return "";
        String sep = baseUrl.contains("?") ? "&" : "?";
        try {
            return baseUrl.trim() + sep
                    + "id=" + URLEncoder.encode(installId == null ? "" : installId, "UTF-8")
                    + "&v=" + URLEncoder.encode(version == null ? "" : version, "UTF-8")
                    + "&c=" + versionCode;
        } catch (Exception e) {
            return "";
        }
    }

    /** Pure helper for tests: build the anonymous ping URL with optional style/fw/cast dimensions. */
    public static String buildPingUrl(String baseUrl, String installId, String version, int versionCode,
                                      String styleId, String fwHex, boolean casting) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) return "";
        String sep = baseUrl.contains("?") ? "&" : "?";
        try {
            StringBuilder sb = new StringBuilder(160);
            sb.append(baseUrl.trim()).append(sep)
                    .append("id=").append(URLEncoder.encode(installId == null ? "" : installId, "UTF-8"))
                    .append("&v=").append(URLEncoder.encode(version == null ? "" : version, "UTF-8"))
                    .append("&c=").append(versionCode);
            if (styleId != null && !styleId.isEmpty()) {
                sb.append("&s=").append(URLEncoder.encode(styleId, "UTF-8"));
            }
            if (fwHex != null && !fwHex.isEmpty()) {
                sb.append("&fw=").append(URLEncoder.encode(fwHex, "UTF-8"));
            }
            sb.append("&cast=").append(casting ? '1' : '0');
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Pure helper: exponential retry backoff for failed attempts (0 -> first attempt immediately). */
    public static long backoffMs(int failCount) {
        if (failCount <= 0) return 0L;
        if (failCount == 1) return 30_000L;
        if (failCount == 2) return 120_000L;
        if (failCount == 3) return 600_000L;
        return 1_800_000L;
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    private static String stamp() {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date());
    }

    /** True when today's report has not succeeded yet and the backoff window has elapsed. */
    public static boolean shouldRetry(Context ctx, long nowMs) {
        if (ctx == null) return false;
        Context app = ctx.getApplicationContext();
        if (!isEnabled(app)) return false;
        if (endpoints(app).isEmpty()) return false;
        SharedPreferences sp = prefs(app);
        if (today().equals(sp.getString(KEY_LAST_DAY, ""))) return false;
        int fails = sp.getInt(KEY_FAIL_COUNT, 0);
        if (fails <= 0) return true;
        long lastFail = sp.getLong(KEY_LAST_FAIL_AT, 0L);
        return nowMs - lastFail >= backoffMs(fails);
    }

    public static String statusLabel(Context ctx) {
        if (!isEnabled(ctx)) return "已关闭";
        List<String> eps = endpoints(ctx);
        if (eps.isEmpty()) return "已启用（未配置统计地址，暂不上报）";
        SharedPreferences sp = prefs(ctx);
        String last = sp.getString(KEY_LAST_RESULT, "");
        if (last.isEmpty()) return "已启用（等待首次上报）";
        int fails = sp.getInt(KEY_FAIL_COUNT, 0);
        String suffix = fails > 0 ? ("（连续失败 " + fails + " 次，将自动重试）") : "";
        return "已启用 · 最近: " + last + suffix;
    }

    /** Called on service start / app resume / watchdog retry; non-blocking, respects backoff. */
    public static void reportAsync(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (!isEnabled(app)) return;
        final List<String> eps = endpoints(app);
        if (eps.isEmpty()) return;
        if (!shouldRetry(app, System.currentTimeMillis())) return;
        if (!IN_FLIGHT.compareAndSet(false, true)) return;
        final String urlSuffix = buildQueryParams(app);
        new Thread(() -> {
            try {
                sendPing(app, eps, urlSuffix);
            } finally {
                IN_FLIGHT.set(false);
            }
        }, "usage-stats").start();
    }

    /** Manual trigger from Tab 4 / phone diagnostics: clears daily lock + backoff and sends now. */
    public static void reportNow(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        prefs(app).edit()
                .remove(KEY_LAST_DAY)
                .putInt(KEY_FAIL_COUNT, 0)
                .putLong(KEY_LAST_FAIL_AT, 0L)
                .apply();
        reportAsync(app);
    }

    private static String buildQueryParams(Context app) {
        String style = app.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getString(ClusterStateStore.KEY_ACTIVE_STYLE, ClusterLayoutConfig.PRESET_HORIZON_PRO);
        String fw = "";
        try {
            int v = Cpv5Transport.get().getFwVersion();
            if (v != 0) fw = String.format(Locale.US, "%x", v);
        } catch (Throwable ignored) {}
        boolean cast = false;
        try { cast = StreamingController.isRunning(); } catch (Throwable ignored) {}
        String url = buildPingUrl("http://x", installId(app), AppConfig.APP_VERSION, AppConfig.APP_VERSION_CODE,
                style, fw, cast);
        int idx = url.indexOf('?');
        return idx >= 0 ? url.substring(idx + 1) : "";
    }

    private static void sendPing(Context app, List<String> endpoints, String query) {
        String lastErr = "未知错误";
        for (String base : endpoints) {
            HttpURLConnection conn = null;
            try {
                String url = base + (base.contains("?") ? "&" : "?") + query;
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestMethod("GET");
                conn.setUseCaches(false);
                conn.setRequestProperty("User-Agent", "ClusterPad/" + AppConfig.APP_VERSION);
                int code = conn.getResponseCode();
                InputStream in = null;
                try {
                    in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                    if (in != null) {
                        byte[] b = new byte[64];
                        //noinspection ResultOfMethodCallIgnored
                        in.read(b);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) {}
                }
                if (code >= 200 && code < 300) {
                    String result = "已上报 HTTP " + code + " @ " + stamp();
                    prefs(app).edit()
                            .putString(KEY_LAST_DAY, today())
                            .putInt(KEY_FAIL_COUNT, 0)
                            .putLong(KEY_LAST_FAIL_AT, 0L)
                            .putString(KEY_LAST_RESULT, result)
                            .apply();
                    AppLog.log(app, "STATS", "匿名统计上报成功: " + result + " (" + base + ")");
                    return;
                }
                lastErr = "HTTP " + code;
                AppLog.log(app, "STATS", "匿名统计上报返回 " + code + " (" + base + ")，尝试备用地址");
            } catch (Throwable t) {
                lastErr = t.getClass().getSimpleName();
                AppLog.log(app, "STATS", "匿名统计上报失败(" + base + "): " + lastErr + " " + t.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        SharedPreferences sp = prefs(app);
        int fails = sp.getInt(KEY_FAIL_COUNT, 0) + 1;
        String result = "失败: " + lastErr + " @ " + stamp();
        sp.edit()
                .putInt(KEY_FAIL_COUNT, fails)
                .putLong(KEY_LAST_FAIL_AT, System.currentTimeMillis())
                .putString(KEY_LAST_RESULT, result)
                .apply();
        AppLog.log(app, "STATS", "匿名统计上报最终失败(" + fails + "): " + result);
    }
}
