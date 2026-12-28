package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/**
 * Minimal anonymous usage counter (no personal data):
 *  - generates one random install UUID locally on first run;
 *  - at most once per calendar day sends ONLY: install id + app version + version code;
 *  - never sends VIN / serial / MAC / model / location / account / logs;
 *  - can be switched off in 高级设置; when USAGE_STATS_URL is empty nothing is sent.
 */
public final class UsageStats {
    public static final String KEY_ENABLED = "usage_stats_enabled";
    public static final String KEY_URL_OVERRIDE = "usage_stats_url";
    private static final String KEY_ID = "usage_stats_install_id";
    private static final String KEY_LAST_DAY = "usage_stats_last_day";
    private static final String KEY_LAST_RESULT = "usage_stats_last_result";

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

    public static String endpoint(Context ctx) {
        String u = prefs(ctx).getString(KEY_URL_OVERRIDE, "");
        if (u != null && !u.trim().isEmpty()) return u.trim();
        return AppConfig.USAGE_STATS_URL == null ? "" : AppConfig.USAGE_STATS_URL.trim();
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

    /** Pure helper for tests: build the anonymous ping URL. */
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

    public static String statusLabel(Context ctx) {
        if (!isEnabled(ctx)) return "已关闭";
        String url = endpoint(ctx);
        if (url.isEmpty()) return "已启用（未配置统计地址，暂不上报）";
        String last = prefs(ctx).getString(KEY_LAST_RESULT, "");
        return last.isEmpty() ? "已启用（等待首次上报）" : ("已启用 · 最近: " + last);
    }

    /** Called on service/app start; sends at most one ping per calendar day, non-blocking. */
    public static void reportAsync(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (!isEnabled(app)) return;
        final String base = endpoint(app);
        if (base.isEmpty()) return;
        final SharedPreferences sp = prefs(app);
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        if (today.equals(sp.getString(KEY_LAST_DAY, ""))) return;
        sp.edit().putString(KEY_LAST_DAY, today).apply();
        final String url = buildPingUrl(base, installId(app), AppConfig.APP_VERSION, AppConfig.APP_VERSION_CODE);
        if (url.isEmpty()) return;
        new Thread(() -> sendPing(app, url), "usage-stats").start();
    }

    /** Manual trigger from 高级设置: ignores the daily throttle and sends once now. */
    public static void reportNow(Context ctx) {
        if (ctx == null) return;
        prefs(ctx.getApplicationContext()).edit().putString(KEY_LAST_DAY, "").apply();
        reportAsync(ctx);
    }

    private static void sendPing(Context app, String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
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
            String result = "HTTP " + code + " @ " + new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date());
            prefs(app).edit().putString(KEY_LAST_RESULT, result).apply();
            AppLog.log(app, "STATS", "匿名统计上报: " + result);
        } catch (Throwable t) {
            prefs(app).edit().putString(KEY_LAST_RESULT,
                    "失败: " + t.getClass().getSimpleName() + " @ " + new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date())).apply();
            AppLog.log(app, "STATS", "匿名统计上报失败: " + t.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
