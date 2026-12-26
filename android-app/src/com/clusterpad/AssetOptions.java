package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Tracks per-category firmware packaging asset source ("stock" | "builtin" | "custom")
 * and a race-free monotonic revision counter so any upload/reset/toggle immediately marks
 * the package as dirty (unflashed) and invalidates any previously built zip.
 */
public final class AssetOptions {
    public static final String SRC_STOCK = "stock";     // Extract original PNGs from bundled base_stock_update.bin
    public static final String SRC_BUILTIN = "builtin"; // Keep assets already inside selected base_update.bin
    public static final String SRC_CUSTOM = "custom";   // Apply user-uploaded assets from app filesDir

    public static final String KEY_WP_SRC = "asset_src_wp";
    public static final String KEY_ICON_SRC = "asset_src_icon";
    public static final String KEY_CAR_SRC = "asset_src_car";
    public static final String KEY_REV = "asset_change_rev";
    public static final String KEY_BUILT_REV = "asset_built_rev";
    public static final String KEY_FLASHED_REV = "asset_flashed_rev";

    private AssetOptions() {}

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    public static String normalizeSource(String v) {
        if (SRC_STOCK.equals(v)) return SRC_STOCK;
        if (SRC_CUSTOM.equals(v)) return SRC_CUSTOM;
        return SRC_BUILTIN;
    }

    public static String labelOf(String src) {
        if (SRC_STOCK.equals(src)) return "原厂";
        if (SRC_CUSTOM.equals(src)) return "我的自选";
        return "内置定制";
    }

    public static String wpSource(Context ctx) {
        return normalizeSource(sp(ctx).getString(KEY_WP_SRC, SRC_CUSTOM));
    }

    public static String iconSource(Context ctx) {
        return normalizeSource(sp(ctx).getString(KEY_ICON_SRC, SRC_CUSTOM));
    }

    public static String carSource(Context ctx) {
        return normalizeSource(sp(ctx).getString(KEY_CAR_SRC, SRC_CUSTOM));
    }

    public static void setWpSource(Context ctx, String src) {
        setKey(ctx, KEY_WP_SRC, normalizeSource(src));
    }

    public static void setIconSource(Context ctx, String src) {
        setKey(ctx, KEY_ICON_SRC, normalizeSource(src));
    }

    public static void setCarSource(Context ctx, String src) {
        setKey(ctx, KEY_CAR_SRC, normalizeSource(src));
    }

    private static void setKey(Context ctx, String key, String val) {
        SharedPreferences p = sp(ctx);
        String old = p.getString(key, "");
        if (val.equals(old)) return;
        int rev = p.getInt(KEY_REV, 0) + 1;
        p.edit().putString(key, val).putInt(KEY_REV, rev).apply();
    }

    /** Call whenever wallpaper/icon/car files or night_dim/base firmware change. */
    public static void markDirty(Context ctx) {
        SharedPreferences p = sp(ctx);
        int rev = p.getInt(KEY_REV, 0) + 1;
        p.edit().putInt(KEY_REV, rev).apply();
    }

    public static int currentRev(Context ctx) {
        return sp(ctx).getInt(KEY_REV, 0);
    }

    public static void markBuilt(Context ctx, int revSnapshot) {
        sp(ctx).edit().putInt(KEY_BUILT_REV, revSnapshot).apply();
    }

    public static void markFlashed(Context ctx, int revSnapshot) {
        SharedPreferences p = sp(ctx);
        p.edit().putInt(KEY_FLASHED_REV, Math.max(p.getInt(KEY_FLASHED_REV, 0), revSnapshot)).apply();
    }

    public static boolean needsRebuild(Context ctx) {
        SharedPreferences p = sp(ctx);
        int rev = p.getInt(KEY_REV, 0);
        return rev > p.getInt(KEY_BUILT_REV, 0);
    }

    /** True whenever user changed assets after the last completed flash. */
    public static boolean isDirtySinceFlash(Context ctx) {
        SharedPreferences p = sp(ctx);
        int rev = p.getInt(KEY_REV, 0);
        return rev > 0 && rev > p.getInt(KEY_FLASHED_REV, 0);
    }

    public static String summary(Context ctx) {
        return "壁纸=" + labelOf(wpSource(ctx))
                + " · 图标=" + labelOf(iconSource(ctx))
                + " · 车模=" + labelOf(carSource(ctx));
    }
}
