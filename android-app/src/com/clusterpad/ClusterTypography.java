package com.clusterpad;

/**
 * Automotive 70cm-viewing-distance typography rules and text helpers shared by all styles.
 * Main speed 72-124px, primary data 28-42px, nav/lyric main lines 20-26px, secondary labels >= 15px
 * (the old 11-13px "ant text" sizes are eliminated).
 */
public final class ClusterTypography {
    public static final float MIN_LABEL_PX = 15f;
    public static final float MIN_BODY_PX = 15f;
    public static final float SPEED_MIN_PX = 72f;
    public static final float SPEED_MAX_PX = 124f;
    public static final float PRIMARY_MIN_PX = 28f;
    public static final float NAV_MAIN_MIN_PX = 20f;
    public static final String DIGIT_FONT_ASSET = "fonts/ClusterPadDigits.ttf";

    private ClusterTypography() {}

    public static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** Big speed font size for a speed widget rect: always within 72..124px. */
    public static float speedSize(WidgetRect r, float fillFrac) {
        if (r == null) return 96f;
        float base = Math.min(r.h * fillFrac, r.w * 0.46f);
        return clamp(base * Math.max(0.6f, Math.min(1.6f, r.scale)), SPEED_MIN_PX, SPEED_MAX_PX);
    }

    /** Secondary label size: never below 15px even for small/compact widgets. */
    public static float labelSize(float desired, float scale) {
        return Math.max(MIN_LABEL_PX, desired * Math.max(0.8f, Math.min(1.4f, scale)));
    }

    /** Primary numeric size: never below 28px. */
    public static float primarySize(float desired, float scale) {
        return Math.max(PRIMARY_MIN_PX, desired * Math.max(0.7f, Math.min(1.5f, scale)));
    }

    /** Nav / lyric main line: never below 20px. */
    public static float navMainSize(float desired, float scale) {
        return Math.max(NAV_MAIN_MIN_PX, desired * Math.max(0.7f, Math.min(1.5f, scale)));
    }

    /** Ellipsizes text with a single trailing ellipsis to fit maxWidth using the paint's current font. */
    public static String ellipsize(ClusterCanvas c, ClusterPaint p, String s, float maxW) {
        if (s == null || s.isEmpty()) return "";
        if (maxW <= 0f) return "";
        if (c.measureText(s, p) <= maxW) return s;
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (c.measureText(s.substring(0, mid) + "…", p) <= maxW) lo = mid;
            else hi = mid - 1;
        }
        return lo > 0 ? s.substring(0, lo) + "…" : "…";
    }

    public static int round(float v) {
        return Math.round(v);
    }
}
