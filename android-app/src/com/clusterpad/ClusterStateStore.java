package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Single source of truth for live cockpit state shared by head-unit UI, phone console,
 * Cpv5Transport and the render engine. Every mutation is persisted and pushed to listeners.
 */
public final class ClusterStateStore {
    public static final String KEY_ACTIVE_STYLE = "v6_active_style";
    public static final String KEY_LYRIC_SCALE = "v5_lyric_scale";
    public static final String KEY_SHOW_ALBUM = "v5_show_album";
    public static final String KEY_LYRIC_OFFSET_MS = "lyric_offset_ms";
    public static final String KEY_BT_LYRICS = ThemeState.KEY_BT_LYRICS;
    public static final String KEY_AMAP_NAV = ThemeState.KEY_AMAP_NAV;
    public static final String KEY_SHOW_DATE = "v6_show_date";
    public static final String KEY_LYRIC_LINES = "v6_lyric_lines";
    public static final String KEY_JPEG_QUALITY = "v6_jpeg_quality";
    public static final String KEY_TARGET_FPS = "v6_target_fps";

    public interface Listener {
        void onStateChanged(String what);
    }

    private static final ClusterStateStore INSTANCE = new ClusterStateStore();
    public static ClusterStateStore get() { return INSTANCE; }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile Context appCtx;
    private volatile String activeStyleId = ClusterLayoutConfig.PRESET_HORIZON_PRO;

    private ClusterStateStore() {}

    private SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    public synchronized void init(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        SharedPreferences p = sp(appCtx);
        String raw = p.getString(KEY_ACTIVE_STYLE, "");
        if (raw.isEmpty()) {
            String layoutJson = p.getString(Cpv5Transport.KEY_V5_LAYOUT_JSON, "");
            if (!layoutJson.isEmpty()) {
                String preset = ClusterLayoutConfig.forPreset(ClusterLayoutConfig.fromJson(layoutJson).getPresetId()).getPresetId();
                raw = preset;
            }
        }
        activeStyleId = ClusterStyleRegistry.canonicalId(raw);
        p.edit().putString(KEY_ACTIVE_STYLE, activeStyleId).apply();
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    public void notifyChanged(String what) {
        for (Listener l : listeners) {
            try { l.onStateChanged(what); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------ style
    public String activeStyleId() {
        return activeStyleId;
    }

    public void setActiveStyle(Context ctx, String id) {
        String canon = ClusterStyleRegistry.canonicalId(id);
        activeStyleId = canon;
        if (ctx != null) sp(ctx).edit().putString(KEY_ACTIVE_STYLE, canon).apply();
        Cpv5Transport.get().setPreset(canon);
        notifyChanged("style");
    }

    // ------------------------------------------------------------ theme / display
    public String themeMode(Context ctx) {
        return sp(ctx).getString(ThemeState.KEY_THEME_MODE, ThemeState.THEME_MODE_AUTO);
    }

    public void setThemeMode(Context ctx, String mode) {
        String m = (ThemeState.THEME_MODE_DAY.equals(mode) || ThemeState.THEME_MODE_NIGHT.equals(mode))
                ? mode : ThemeState.THEME_MODE_AUTO;
        if (ctx != null) sp(ctx).edit().putString(ThemeState.KEY_THEME_MODE, m).apply();
        Cpv5Transport.get().setThemeMode(m);
        notifyChanged("theme");
    }

    public boolean displayEnabled(Context ctx) {
        return sp(ctx).getBoolean(Cpv5Transport.KEY_V5_DISPLAY_ON, true);
    }

    public void setDisplayEnabled(Context ctx, boolean on) {
        Cpv5Transport.get().setDisplayEnabled(on);
        notifyChanged("display");
    }

    // ------------------------------------------------------------ wallpaper config
    public int wpDimNight(Context ctx) { return WallpaperManager.dimNight(ctx); }
    public int wpDimDay(Context ctx) { return WallpaperManager.dimDay(ctx); }
    public int wpBlur(Context ctx) { return WallpaperManager.blurRadius(ctx); }
    public int wpCardOpacity(Context ctx) { return WallpaperManager.cardOpacity(ctx); }
    public boolean wpSyncDayNight(Context ctx) { return WallpaperManager.syncDayNight(ctx); }

    public void setWpDimNight(Context ctx, int v) { WallpaperManager.setDimNight(ctx, v); notifyChanged("wallpaper"); }
    public void setWpDimDay(Context ctx, int v) { WallpaperManager.setDimDay(ctx, v); notifyChanged("wallpaper"); }
    public void setWpBlur(Context ctx, int v) { WallpaperManager.setBlurRadius(ctx, v); notifyChanged("wallpaper"); }
    public void setWpCardOpacity(Context ctx, int v) { WallpaperManager.setCardOpacity(ctx, v); notifyChanged("wallpaper"); }
    public void setWpSyncDayNight(Context ctx, boolean on) { WallpaperManager.setSyncDayNight(ctx, on); notifyChanged("wallpaper"); }

    // ------------------------------------------------------------ lyric / nav config
    public int lyricScale(Context ctx) {
        return Math.max(70, Math.min(150, sp(ctx).getInt(KEY_LYRIC_SCALE, 100)));
    }

    public void setLyricScale(Context ctx, int v) {
        int s = Math.max(70, Math.min(150, v));
        sp(ctx).edit().putInt(KEY_LYRIC_SCALE, s).apply();
        Cpv5Transport.get().markDirty();
        notifyChanged("lyric");
    }

    public boolean showAlbum(Context ctx) {
        return sp(ctx).getBoolean(KEY_SHOW_ALBUM, true);
    }

    public void setShowAlbum(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_SHOW_ALBUM, on).apply();
        Cpv5Transport.get().markDirty();
        notifyChanged("lyric");
    }

    /** Configurable synced lyric line count: 1, 3, 5, 7 or 9 (default 3). */
    public int lyricLines(Context ctx) {
        SharedPreferences p = sp(ctx);
        int n;
        if (p.contains(KEY_LYRIC_LINES)) n = p.getInt(KEY_LYRIC_LINES, 3);
        else n = p.getBoolean(UiStyle.KEY_LYRIC_FIVE, false) ? 5 : 3;
        return ClusterSceneState.normalizeLyricLines(n);
    }

    public void setLyricLines(Context ctx, int n) {
        int v = ClusterSceneState.normalizeLyricLines(n);
        if (ctx != null) {
            sp(ctx).edit().putInt(KEY_LYRIC_LINES, v)
                    .putBoolean(UiStyle.KEY_LYRIC_FIVE, v == 5).apply();
        }
        Cpv5Transport.get().markDirty();
        notifyChanged("lyric");
    }

    /** Remembered JPEG target quality for the v5 stream (60..95, default 92). */
    public int jpegQuality(Context ctx) {
        int q = sp(ctx).getInt(KEY_JPEG_QUALITY, 92);
        return Math.max(60, Math.min(95, q));
    }

    public void setJpegQuality(Context ctx, int q) {
        int v = Math.max(60, Math.min(95, q));
        if (ctx != null) sp(ctx).edit().putInt(KEY_JPEG_QUALITY, v).apply();
        Cpv5Transport.get().markDirty();
        notifyChanged("cast");
    }

    /** Target frame rate for the v5 render/cast loop (10..60, default 30). */
    public int targetFps(Context ctx) {
        int f = sp(ctx).getInt(KEY_TARGET_FPS, 30);
        return Math.max(10, Math.min(60, f));
    }

    public void setTargetFps(Context ctx, int fps) {
        int v = Math.max(10, Math.min(60, fps));
        if (ctx != null) sp(ctx).edit().putInt(KEY_TARGET_FPS, v).apply();
        Cpv5Transport.get().markDirty();
        notifyChanged("cast");
    }

    public int lyricOffsetMs(Context ctx) {
        return sp(ctx).getInt(KEY_LYRIC_OFFSET_MS, 0);
    }

    public void setLyricOffsetMs(Context ctx, int ms) {
        sp(ctx).edit().putInt(KEY_LYRIC_OFFSET_MS, Math.max(-10000, Math.min(10000, ms))).apply();
        notifyChanged("lyric");
    }

    public boolean btLyrics(Context ctx) {
        return sp(ctx).getBoolean(KEY_BT_LYRICS, true);
    }

    public void setBtLyrics(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_BT_LYRICS, on).apply();
        notifyChanged("lyric");
    }

    public boolean amapNav(Context ctx) {
        return sp(ctx).getBoolean(KEY_AMAP_NAV, true);
    }

    public void setAmapNav(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_AMAP_NAV, on).apply();
        if (!on) {
            try { NavController.hideCard(ctx); } catch (Throwable ignored) {}
        }
        notifyChanged("nav");
    }

    public boolean showDate(Context ctx) {
        return sp(ctx).getBoolean(KEY_SHOW_DATE, false);
    }

    public void setShowDate(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_SHOW_DATE, on).apply();
        Cpv5Transport.get().markDirty();
        notifyChanged("status");
    }

    // ------------------------------------------------------------ cast config
    public boolean castPipMode(Context ctx) { return StreamingController.pipModeEnabled(ctx); }
    public void setCastPipMode(Context ctx, boolean on) { StreamingController.setPipMode(ctx, on); notifyChanged("cast"); }
    public int castOpacity(Context ctx) { return StreamingController.pipOpacity(ctx); }
    public void setCastOpacity(Context ctx, int pct) { StreamingController.setPipOpacity(ctx, pct); notifyChanged("cast"); }

    // ------------------------------------------------------------ connection / metrics
    public Cpv5Transport.ConnState connectionState() {
        return Cpv5Transport.get().getConnState();
    }

    public int liveFps() {
        return Cpv5Transport.get().getScene().liveFps;
    }

    /** Pushes all persisted config into the render scene (called by the transport each frame sync). */
    public void applyToScene(Context ctx, ClusterSceneState st) {
        if (ctx == null || st == null) return;
        st.lyricScale = lyricScale(ctx);
        st.showAlbum = showAlbum(ctx);
        st.showDate = showDate(ctx);
        st.lyricLineCount = lyricLines(ctx);
        WallpaperManager.applyToScene(ctx, st);
        try {
            st.pipMode = StreamingController.pipStyle(ctx);
            int[] pr = StreamingController.pipRect(ctx);
            st.pipX = pr[0]; st.pipY = pr[1]; st.pipW = pr[2]; st.pipH = pr[3];
            st.pipOpacity = Math.max(0.3f, Math.min(1f, StreamingController.pipOpacity(ctx) / 100f));
            st.pipHasCustomRegion = StreamingController.hasCustomRegion(ctx);
        } catch (Throwable ignored) {}
    }

    /** Full state snapshot for the phone console /api/state. */
    public JSONObject toJson(Context ctx) {
        JSONObject j = new JSONObject();
        try {
            j.put("activeStyle", activeStyleId);
            j.put("themeMode", themeMode(ctx));
            j.put("displayEnabled", displayEnabled(ctx));
            j.put("lyricScale", lyricScale(ctx));
            j.put("lyricLines", lyricLines(ctx));
            j.put("showAlbum", showAlbum(ctx));
            j.put("showDate", showDate(ctx));
            j.put("jpegQuality", jpegQuality(ctx));
            j.put("targetFps", targetFps(ctx));
            j.put("btLyrics", btLyrics(ctx));
            j.put("amapNav", amapNav(ctx));
            j.put("lyricOffsetMs", lyricOffsetMs(ctx));
            j.put("wp", WallpaperManager.toJson(ctx));
        } catch (Throwable ignored) {}
        return j;
    }
}
