package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;

import org.json.JSONObject;

import java.io.File;

/**
 * Single entry point for every wallpaper operation (head-unit UI + phone console):
 *  - atomic save / delete single slot / one-tap reset ALL custom wallpapers to style default;
 *  - never falls back across day/night slots; optional "share one image day/night" (common.png);
 *  - persists the optical tuning params (dim night/day, blur radius, card opacity, sync flag);
 *  - always invalidates the live renderer assets + notifies ClusterStateStore (no false
 *    "needs reflash" dirty state and no legacy LiveWallpaperPusher traffic).
 */
public final class WallpaperManager {
    public static final String KEY_DIM_NIGHT = "wp_dim_night";
    public static final String KEY_DIM_DAY = "wp_dim_day";
    public static final String KEY_BLUR = "wp_blur_radius";
    public static final String KEY_CARD_OPACITY = "wp_card_opacity";
    public static final String KEY_SYNC_DAY_NIGHT = "wp_sync_day_night";
    public static final int DEFAULT_DIM_NIGHT = 32;
    public static final int DEFAULT_DIM_DAY = 20;
    public static final int DEFAULT_BLUR = 4;
    public static final int DEFAULT_CARD_OPACITY = 78;

    private WallpaperManager() {}

    // ------------------------------------------------------------ pure file helpers (JVM-testable)
    public static int clampDim(int v) { return Math.max(0, Math.min(80, v)); }
    public static int clampBlur(int v) { return Math.max(0, Math.min(16, v)); }
    public static int clampCardOpacity(int v) { return Math.max(40, Math.min(95, v)); }

    public static File wpDir(Context ctx) {
        return new File(ctx.getFilesDir(), "wallpapers");
    }

    /** File for a slot: day.png / night.png / common.png. */
    public static File slotFile(File wpDir, String slot) {
        return new File(wpDir, slot + ".png");
    }

    /**
     * Strict wallpaper resolution — never crosses slots or legacy directories.
     * When syncDayNight is on, common.png is used; otherwise exactly day.png / night.png.
     * Returns null when no custom wallpaper exists for the requested slot.
     */
    public static File resolveWallpaperFile(File wpDir, boolean night, boolean syncDayNight) {
        if (wpDir == null) return null;
        if (syncDayNight) {
            File common = new File(wpDir, "common.png");
            if (common.isFile() && common.length() > 0) return common;
        }
        File f = new File(wpDir, night ? "night.png" : "day.png");
        return (f.isFile() && f.length() > 0) ? f : null;
    }

    public static int deleteSlotFiles(File wpDir, String slot) {
        if (wpDir == null) return 0;
        int n = 0;
        if (new File(wpDir, slot + ".png").delete()) n++;
        if (new File(wpDir, slot + "_src").delete()) n++;
        return n;
    }

    public static int deleteAllFiles(File wpDir) {
        if (wpDir == null) return 0;
        int n = 0;
        for (String name : new String[]{ "day.png", "day_src", "night.png", "night_src", "common.png", "common_src" }) {
            if (new File(wpDir, name).delete()) n++;
        }
        return n;
    }

    // ------------------------------------------------------------ prefs config
    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    public static int dimNight(Context ctx) {
        return clampDim(sp(ctx).getInt(KEY_DIM_NIGHT, DEFAULT_DIM_NIGHT));
    }

    public static int dimDay(Context ctx) {
        return clampDim(sp(ctx).getInt(KEY_DIM_DAY, DEFAULT_DIM_DAY));
    }

    public static int blurRadius(Context ctx) {
        return clampBlur(sp(ctx).getInt(KEY_BLUR, DEFAULT_BLUR));
    }

    public static int cardOpacity(Context ctx) {
        return clampCardOpacity(sp(ctx).getInt(KEY_CARD_OPACITY, DEFAULT_CARD_OPACITY));
    }

    public static boolean syncDayNight(Context ctx) {
        return sp(ctx).getBoolean(KEY_SYNC_DAY_NIGHT, false);
    }

    public static void setDimNight(Context ctx, int v) {
        sp(ctx).edit().putInt(KEY_DIM_NIGHT, clampDim(v)).apply();
        invalidate(ctx);
    }

    public static void setDimDay(Context ctx, int v) {
        sp(ctx).edit().putInt(KEY_DIM_DAY, clampDim(v)).apply();
        invalidate(ctx);
    }

    public static void setBlurRadius(Context ctx, int v) {
        sp(ctx).edit().putInt(KEY_BLUR, clampBlur(v)).apply();
        invalidate(ctx);
    }

    public static void setCardOpacity(Context ctx, int v) {
        sp(ctx).edit().putInt(KEY_CARD_OPACITY, clampCardOpacity(v)).apply();
        invalidate(ctx);
    }

    public static void setSyncDayNight(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_SYNC_DAY_NIGHT, on).apply();
        invalidate(ctx);
    }

    /** Copies the persisted optical params into the render scene. */
    public static void applyToScene(Context ctx, ClusterSceneState st) {
        if (ctx == null || st == null) return;
        st.wpDimNight = dimNight(ctx);
        st.wpDimDay = dimDay(ctx);
        st.wpBlurRadius = blurRadius(ctx);
        st.wpCardOpacity = cardOpacity(ctx);
    }

    public static JSONObject toJson(Context ctx) {
        JSONObject j = new JSONObject();
        try {
            j.put("dimNight", dimNight(ctx));
            j.put("dimDay", dimDay(ctx));
            j.put("blur", blurRadius(ctx));
            j.put("cardOpacity", cardOpacity(ctx));
            j.put("syncDayNight", syncDayNight(ctx));
        } catch (Throwable ignored) {}
        return j;
    }

    /** Applies a partial JSON config (phone console sliders / API). */
    public static void applyJson(Context ctx, JSONObject j) {
        if (ctx == null || j == null) return;
        SharedPreferences.Editor e = sp(ctx).edit();
        if (j.has("dimNight")) e.putInt(KEY_DIM_NIGHT, clampDim(j.optInt("dimNight", dimNight(ctx))));
        if (j.has("dimDay")) e.putInt(KEY_DIM_DAY, clampDim(j.optInt("dimDay", dimDay(ctx))));
        if (j.has("blur")) e.putInt(KEY_BLUR, clampBlur(j.optInt("blur", blurRadius(ctx))));
        if (j.has("cardOpacity")) e.putInt(KEY_CARD_OPACITY, clampCardOpacity(j.optInt("cardOpacity", cardOpacity(ctx))));
        if (j.has("syncDayNight")) e.putBoolean(KEY_SYNC_DAY_NIGHT, j.optBoolean("syncDayNight", syncDayNight(ctx)));
        e.apply();
        invalidate(ctx);
    }

    // ------------------------------------------------------------ save / delete / reset
    /** Saves a rendered 1280x480 wallpaper for the given slot (also common.png when sync is on). */
    public static void saveRendered(Context ctx, String slot, Bitmap rendered, byte[] srcBytes,
                                    ImagePipeline.CropSpec spec, String srcName) throws Exception {
        File wd = wpDir(ctx);
        if (!wd.exists() && !wd.mkdirs()) throw new Exception("无法创建壁纸目录");
        byte[] png = ImagePipeline.encodeRgbaPng(rendered);
        ImagePipeline.atomicWrite(new File(wd, slot + ".png"), png);
        if (srcBytes != null && srcBytes.length > 0) {
            ImagePipeline.atomicWrite(new File(wd, slot + "_src"), srcBytes);
        }
        if (spec != null) ImagePipeline.saveCropSpec(ctx, slot, spec);
        if (srcName != null && !srcName.isEmpty()) {
            sp(ctx).edit().putString("wp_" + slot + "_name", srcName).apply();
        }
        if (syncDayNight(ctx)) {
            ImagePipeline.atomicWrite(new File(wd, "common.png"), png);
            if (srcBytes != null && srcBytes.length > 0) {
                ImagePipeline.atomicWrite(new File(wd, "common_src"), srcBytes);
            }
        }
        invalidate(ctx);
    }

    public static void deleteSlot(Context ctx, String slot) {
        File wd = wpDir(ctx);
        deleteSlotFiles(wd, slot);
        if ("day".equals(slot)) sp(ctx).edit().remove("wp_day_name").apply();
        if ("night".equals(slot)) sp(ctx).edit().remove("wp_night_name").apply();
        if (!new File(wd, "day.png").isFile() && !new File(wd, "night.png").isFile()
                && !new File(wd, "common.png").isFile()) {
            sp(ctx).edit().putBoolean(KEY_SYNC_DAY_NIGHT, false).apply();
        }
        invalidate(ctx);
    }

    /** One-tap reset: removes every custom wallpaper and returns to the style's native backdrop. */
    public static void resetAll(Context ctx) {
        File wd = wpDir(ctx);
        deleteAllFiles(wd);
        // Legacy v3/v4 wallpapers are no longer read anywhere — clean them up once here.
        File legacy = new File(ctx.getFilesDir(), "custom_wallpapers");
        if (legacy.isDirectory()) {
            File[] cs = legacy.listFiles();
            if (cs != null) for (File c : cs) {
                if (c.isFile()) c.delete();
            }
        }
        sp(ctx).edit().remove("wp_day_name").remove("wp_night_name")
                .putBoolean(KEY_SYNC_DAY_NIGHT, false).apply();
        invalidate(ctx);
    }

    /** Restores the bundled yellow Yep Plus 30-layer car model (removes custom nomcar files). */
    public static void resetCarModelDefault(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "nomcar");
        if (dir.isDirectory()) {
            File[] cs = dir.listFiles();
            if (cs != null) for (File c : cs) {
                if (c.isFile()) c.delete();
            }
        }
        File legacy = new File(ctx.getFilesDir(), "custom_car");
        if (legacy.isDirectory()) {
            File[] cs = legacy.listFiles();
            if (cs != null) for (File c : cs) {
                if (c.isFile()) c.delete();
            }
        }
        invalidate(ctx);
    }

    /** Invalidates live renderer assets (engine backdrop cache + asset loader) and notifies UI/console. */
    public static void invalidate(Context ctx) {
        try { Cpv5Transport.get().invalidateAssets(); } catch (Throwable ignored) {}
        try { ClusterStateStore.get().notifyChanged("wallpaper"); } catch (Throwable ignored) {}
    }
}
