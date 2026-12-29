package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Real-time lyric / nav style, 4 one-tap cockpit layout presets, and widget geometry engine (v3.0).
 *
 * Four built-in cockpit layout presets (switchable instantaneously at runtime):
 *  1. sky_balanced (默认·天幕均衡): 100% preserves left tire-pressure/power & right speed;
 *     slim frosted-glass nav banner + 3-line cinema lyrics in open center sky.
 *  2. hud_minimal  (极简领航): ultra-compact top island + low subtle lyrics, maximum wallpaper view.
 *  3. lyric_cinema (歌词剧场): large C-position 34px cinema lyrics + ultra-slim top nav strip (0 left block).
 *  4. left_cockpit (领航大卡): tall Porsche/SU7-style left-wing nav card (replaces left subpage while navigating),
 *     leaves full center sky open for big lyrics or Center PiP live map.
 */
public final class UiStyle {
    public static final String KEY_LYRIC_FONT = "lyric_font_size";
    public static final String KEY_LYRIC_FIVE = "lyric_five_lines";
    public static final String KEY_NAV_FONT = "nav_font_size";
    public static final String KEY_GEO_PREFIX = "geo_";
    public static final String KEY_LYRIC_OPACITY = "lyric_opacity";
    public static final String KEY_LAYOUT_PRESET = "layout_preset";
    public static final String KEY_SHOW_ALBUM = "show_album_art";

    public static final String PRESET_SKY_BALANCED = "sky_balanced";
    public static final String PRESET_HUD_MINIMAL  = "hud_minimal";
    public static final String PRESET_LYRIC_CINEMA = "lyric_cinema";
    public static final String PRESET_LEFT_COCKPIT = "left_cockpit";
    public static final String PRESET_FUSION_PRO   = "fusion_pro";

    public static final String[] PRESET_IDS = {
            PRESET_SKY_BALANCED, PRESET_FUSION_PRO, PRESET_LYRIC_CINEMA
    };
    public static final String[] PRESET_LABELS = {
            "现代极简（默认）",
            "全能融合（左歌词 + 地图）",
            "歌词剧场（大歌词）"
    };

    private UiStyle() {}

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static boolean supportsAutoLayout() {
        return ReverseChannel.get().supportsGeometryFix();
    }

    // ------------------------------------------------------------ layout presets
    public static String currentPreset(Context ctx) {
        if (ctx == null) return PRESET_SKY_BALANCED;
        String p = sp(ctx).getString(KEY_LAYOUT_PRESET, PRESET_SKY_BALANCED);
        for (String id : PRESET_IDS) if (id.equals(p)) return p;
        return PRESET_SKY_BALANCED;
    }

    public static String presetLabel(String presetId) {
        for (int i = 0; i < PRESET_IDS.length; i++) {
            if (PRESET_IDS[i].equals(presetId)) return PRESET_LABELS[i];
        }
        return PRESET_LABELS[0];
    }

    public static boolean showAlbum(Context ctx) {
        return ctx == null || sp(ctx).getBoolean(KEY_SHOW_ALBUM, true);
    }

    public static void setShowAlbum(Context ctx, boolean on) {
        if (ctx == null) return;
        sp(ctx).edit().putBoolean(KEY_SHOW_ALBUM, on).apply();
        sendLyricStyleForce(ctx);
        NavNotificationService.replayMediaMeta(ctx);
    }

    /**
     * Switch cockpit layout preset immediately: clears manual overrides, updates recommended
     * fonts for the preset, and atomically pushes all geometry + style frames to the cluster.
     */
    public static void applyLayoutPreset(Context ctx, String presetId) {
        if (ctx == null) return;
        String p = PRESET_SKY_BALANCED;
        for (String id : PRESET_IDS) if (id.equals(presetId)) { p = id; break; }

        int navF = 28, lyrF = 28;
        boolean five = false;
        if (PRESET_LYRIC_CINEMA.equals(p)) { navF = 26; lyrF = 30; }
        else if (PRESET_FUSION_PRO.equals(p)) { navF = 28; lyrF = 26; }

        SharedPreferences.Editor e = sp(ctx).edit();
        e.putString(KEY_LAYOUT_PRESET, p);
        e.putInt(KEY_NAV_FONT, navF);
        e.putInt(KEY_LYRIC_FONT, lyrF);
        e.putBoolean(KEY_LYRIC_FIVE, five);
        for (int id : WIDGET_IDS) e.remove(KEY_GEO_PREFIX + id);
        e.apply();

        Protocol.Sender s = Protocol.fromPrefs(ctx);
        List<byte[]> all = new ArrayList<>();
        all.addAll(presetGeometryFrames(ctx, p));
        all.addAll(lyricStyleFrames(ctx));
        all.addAll(navStyleFrames(ctx));
        s.sendAllForce(all);
        NavNotificationService.replayMediaMeta(ctx);
    }

    private static final String KEY_FONT_MIGRATED = "ui_v45_font_migrated";

    /**
     * One-time upgrade for existing installs: bump old small font defaults to readable sizes
     * and widen the old 416x48 nav capsule (created by the 歌词剧场 preset) to 500x64 while
     * keeping the user's dragged x/y position.
     */
    public static void migrateDefaultsIfNeeded(Context ctx) {
        if (ctx == null) return;
        SharedPreferences p = sp(ctx);
        if (p.getBoolean(KEY_FONT_MIGRATED, false)) return;
        SharedPreferences.Editor e = p.edit();
        if (p.getInt(KEY_NAV_FONT, 27) < 30) e.putInt(KEY_NAV_FONT, 30);
        if (p.getInt(KEY_LYRIC_FONT, 32) < 36) e.putInt(KEY_LYRIC_FONT, 36);
        String geo = p.getString(KEY_GEO_PREFIX + Protocol.ID_NAV_CARD, null);
        if (geo != null) {
            String[] q = geo.split(",");
            if (q.length == 4) {
                try {
                    int x = Integer.parseInt(q[0].trim());
                    int y = Integer.parseInt(q[1].trim());
                    int w = Integer.parseInt(q[2].trim());
                    int h = Integer.parseInt(q[3].trim());
                    if (w <= 416 && h <= 48) {
                        if (x + 500 > 1280) x = Math.max(0, 1280 - 500);
                        if (y + 64 > 480) y = Math.max(0, 480 - 64);
                        e.putString(KEY_GEO_PREFIX + Protocol.ID_NAV_CARD, x + "," + y + ",500,64");
                    }
                } catch (Exception ignored) {}
            }
        }
        e.putBoolean(KEY_FONT_MIGRATED, true).apply();

        // v4.6 unified nav card: reset old nav geometry, move lyric box below the taller card.
        if (!p.getBoolean("ui_v46_nav_unified", false)) {
            SharedPreferences.Editor e2 = p.edit();
            int[] resetIds = {Protocol.ID_NAV_CARD, Protocol.ID_NAV_BG, Protocol.ID_NAV_ICON,
                    Protocol.ID_NAV_TURN, Protocol.ID_NAV_ROAD, Protocol.ID_NAV_REMAIN, Protocol.ID_NAV_ETA,
                    Protocol.ID_DYN1, Protocol.ID_DYN2, Protocol.ID_DYN7};
            for (int id : resetIds) e2.remove(KEY_GEO_PREFIX + id);
            String g12 = p.getString(KEY_GEO_PREFIX + Protocol.ID_LYRIC_BOX, null);
            if (g12 != null) {
                String[] q = g12.split(",");
                if (q.length == 4) {
                    try {
                        int x = Integer.parseInt(q[0].trim());
                        int y = Integer.parseInt(q[1].trim());
                        int w = Integer.parseInt(q[2].trim());
                        int h = Integer.parseInt(q[3].trim());
                        if (y < 186) e2.putString(KEY_GEO_PREFIX + Protocol.ID_LYRIC_BOX, x + ",186," + w + "," + h);
                    } catch (Exception ignored) {}
                }
            }
            e2.putBoolean("ui_v46_nav_unified", true).apply();
        }

        // v4.7 zero-overlap migration: clear old PRND-overlapping nav_card and floating DYN1/2/7 prefs.
        if (!p.getBoolean("ui_v47_layout_fix", false)) {
            SharedPreferences.Editor e3 = p.edit();
            int[] fixIds = {Protocol.ID_NAV_CARD, Protocol.ID_NAV_BG, Protocol.ID_NAV_ICON,
                    Protocol.ID_NAV_TURN, Protocol.ID_NAV_ROAD, Protocol.ID_NAV_REMAIN, Protocol.ID_NAV_ETA,
                    Protocol.ID_DYN1, Protocol.ID_DYN2, Protocol.ID_DYN7,
                    Protocol.ID_LYRIC_BOX, Protocol.ID_ALBUM_ART, Protocol.ID_ALBUM_FRAME,
                    Protocol.ID_SONG_TITLE, Protocol.ID_SONG_ARTIST,
                    Protocol.ID_LYRIC1, Protocol.ID_LYRIC2, Protocol.ID_LYRIC3,
                    Protocol.ID_LYRIC4, Protocol.ID_LYRIC5};
            for (int id : fixIds) e3.remove(KEY_GEO_PREFIX + id);
            e3.putBoolean("ui_v47_layout_fix", true).apply();
        }

        // v4.8: traffic light moved inside nav card; center-sky presets drop duplicate album header to clear NomCar.
        if (!p.getBoolean("ui_v48_layout_fix", false)) {
            SharedPreferences.Editor e4 = p.edit();
            int[] fixIds = {Protocol.ID_NAV_CARD, Protocol.ID_NAV_BG, Protocol.ID_NAV_ICON,
                    Protocol.ID_NAV_TURN, Protocol.ID_NAV_ROAD, Protocol.ID_NAV_REMAIN, Protocol.ID_NAV_ETA,
                    Protocol.ID_DYN1, Protocol.ID_DYN2, Protocol.ID_DYN7,
                    Protocol.ID_LYRIC_BOX, Protocol.ID_ALBUM_ART, Protocol.ID_ALBUM_FRAME,
                    Protocol.ID_SONG_TITLE, Protocol.ID_SONG_ARTIST,
                    Protocol.ID_LYRIC1, Protocol.ID_LYRIC2, Protocol.ID_LYRIC3,
                    Protocol.ID_LYRIC4, Protocol.ID_LYRIC5};
            for (int id : fixIds) e4.remove(KEY_GEO_PREFIX + id);
            e4.putBoolean("ui_v48_layout_fix", true).apply();
        }
    }

    // ------------------------------------------------------------ fonts
    public static int rawLyricFont(Context ctx) {
        return clamp(sp(ctx).getInt(KEY_LYRIC_FONT, 36), 18, 44);
    }

    public static int rawNavFont(Context ctx) {
        return clamp(sp(ctx).getInt(KEY_NAV_FONT, 30), 16, 40);
    }

    public static int lyricFont(Context ctx) {
        int v = rawLyricFont(ctx);
        return supportsAutoLayout() ? v : Math.min(v, 40);
    }

    public static int lyricSideFont(Context ctx) {
        return clamp(Math.round(lyricFont(ctx) * 0.68f), 16, 26);
    }

    public static int lyricFarFont(Context ctx) {
        return clamp(Math.round(lyricFont(ctx) * 0.52f), 14, 20);
    }

    public static int lyricLines(Context ctx) {
        return sp(ctx).getBoolean(KEY_LYRIC_FIVE, false) ? 5 : 3;
    }

    public static int navFont(Context ctx) {
        int v = rawNavFont(ctx);
        return supportsAutoLayout() ? v : Math.min(v, 27);
    }

    public static int navRoadFont(Context ctx) {
        int v = clamp(Math.round(navFont(ctx) * 0.80f), 16, 32);
        return supportsAutoLayout() ? v : Math.min(v, 20);
    }

    public static int navSmallFont(Context ctx) {
        int v = clamp(Math.round(navFont(ctx) * 0.66f), 14, 24);
        return supportsAutoLayout() ? v : Math.min(v, 16);
    }

    // ------------------------------------------------------------ style frames
    public static List<byte[]> lyricStyleFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>();
        int cur = lyricFont(ctx), side = lyricSideFont(ctx), far = lyricFarFont(ctx);
        boolean five = lyricLines(ctx) == 5;

        f.add(Protocol.setStyle(Protocol.ID_LYRIC2, "font_size", String.valueOf(cur)));
        f.add(Protocol.setStyle(Protocol.ID_LYRIC1, "font_size", String.valueOf(side)));
        f.add(Protocol.setStyle(Protocol.ID_LYRIC3, "font_size", String.valueOf(side)));
        f.add(Protocol.setStyle(Protocol.ID_LYRIC4, "font_size", String.valueOf(far)));
        f.add(Protocol.setStyle(Protocol.ID_LYRIC5, "font_size", String.valueOf(far)));
        if (ReverseChannel.get().supportsV3()) {
            boolean fusion = PRESET_FUSION_PRO.equals(currentPreset(ctx));
            f.add(Protocol.setStyle(Protocol.ID_SONG_TITLE, "font_size", fusion ? "23" : "22"));
            f.add(Protocol.setStyle(Protocol.ID_SONG_ARTIST, "font_size", fusion ? "17" : "16"));
        }
        f.add(Protocol.setVisible(Protocol.ID_LYRIC4, five));
        f.add(Protocol.setVisible(Protocol.ID_LYRIC5, five));
        if (!five) {
            f.add(Protocol.setText(Protocol.ID_LYRIC4, ""));
            f.add(Protocol.setText(Protocol.ID_LYRIC5, ""));
        }
        f.addAll(autoLayoutFrames(ctx, true));
        // Hide duplicate album header in center-sky presets so pure 3-line lyrics stay clear above NomCar.
        boolean fusionPreset = PRESET_FUSION_PRO.equals(currentPreset(ctx));
        boolean showHdr = fusionPreset && showAlbum(ctx);
        f.add(Protocol.setVisible(Protocol.ID_ALBUM_ART, showHdr));
        f.add(Protocol.setVisible(Protocol.ID_ALBUM_FRAME, showHdr));
        f.add(Protocol.setVisible(Protocol.ID_SONG_TITLE, showHdr));
        f.add(Protocol.setVisible(Protocol.ID_SONG_ARTIST, showHdr));
        // Disable (+1,+1) pseudo-bold ghost layer (causes double-vision on cluster LCD).
        f.add(Protocol.setVisible(Protocol.ID_LYRIC2B, false));
        f.add(Protocol.setText(Protocol.ID_LYRIC2B, ""));
        f.addAll(opacityFrames(ctx));
        return f;
    }

    public static int lyricOpacity(Context ctx) {
        return clamp(sp(ctx).getInt(KEY_LYRIC_OPACITY, 100), 10, 100);
    }

    public static List<byte[]> opacityFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>();
        int pct = lyricOpacity(ctx);
        if (pct >= 100) return f;
        int alpha = Math.round(pct * 255f / 100f);
        int[] ids = {Protocol.ID_LYRIC1, Protocol.ID_LYRIC2,
                Protocol.ID_LYRIC3, Protocol.ID_LYRIC4, Protocol.ID_LYRIC5};
        boolean v3 = ReverseChannel.get().supportsV3();
        for (int id : ids) {
            f.add(v3 ? Protocol.setOpacity(id, alpha) : Protocol.setStyle(id, "opacity", String.valueOf(alpha)));
        }
        return f;
    }

    public static List<byte[]> navStyleFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>();
        int main = navFont(ctx);
        int road = navRoadFont(ctx);
        int small = navSmallFont(ctx);
        f.add(Protocol.setStyle(Protocol.ID_NAV_TURN, "font_size", String.valueOf(main)));
        f.add(Protocol.setStyle(Protocol.ID_NAV_ROAD, "font_size", String.valueOf(road)));
        f.add(Protocol.setStyle(Protocol.ID_NAV_REMAIN, "font_size", String.valueOf(small)));
        f.add(Protocol.setStyle(Protocol.ID_NAV_ETA, "font_size", String.valueOf(small)));
        f.addAll(autoLayoutFrames(ctx, false));
        return f;
    }

    public static void sendLyricStyleForce(Context ctx) {
        Protocol.fromPrefs(ctx).sendAllForce(lyricStyleFrames(ctx));
    }

    public static void sendNavStyleForce(Context ctx) {
        Protocol.fromPrefs(ctx).sendAllForce(navStyleFrames(ctx));
    }

    public static void sendAll(Context ctx) {
        Protocol.Sender s = Protocol.fromPrefs(ctx);
        List<byte[]> batch = new ArrayList<>();
        String preset = currentPreset(ctx);
        if (supportsAutoLayout()) {
            batch.addAll(presetGeometryFrames(ctx, preset));
        }
        batch.addAll(lyricStyleFrames(ctx));
        batch.addAll(navStyleFrames(ctx));
        batch.addAll(customGeometryFrames(ctx));
        s.sendAllForce(batch);
    }

    // ------------------------------------------------------------ widget geometry
    public static final int[] WIDGET_IDS = {
            Protocol.ID_DATE, Protocol.ID_NAV_TURN, Protocol.ID_NAV_ROAD, Protocol.ID_NAV_REMAIN,
            Protocol.ID_NAV_ETA, Protocol.ID_LYRIC1, Protocol.ID_LYRIC2, Protocol.ID_LYRIC3,
            Protocol.ID_NAV_CARD, Protocol.ID_DRIVING_BG, Protocol.ID_NAV_ICON,
            Protocol.ID_LYRIC_BOX, Protocol.ID_LYRIC4, Protocol.ID_LYRIC5,
            Protocol.ID_DYN1, Protocol.ID_DYN2, Protocol.ID_DYN3, Protocol.ID_DYN4,
            Protocol.ID_DYN5, Protocol.ID_DYN6, Protocol.ID_DYN7, Protocol.ID_DYN8,
            Protocol.ID_NAV_BG, Protocol.ID_PILL_BG,
            Protocol.ID_ALBUM_ART, Protocol.ID_ALBUM_FRAME, Protocol.ID_SONG_TITLE, Protocol.ID_SONG_ARTIST
    };

    public static final String[] WIDGET_NAMES = {
            "日期", "导航距离", "路名", "剩余", "ETA", "歌词1", "歌词2", "歌词3",
            "导航卡", "背景", "转向图标", "歌词容器", "歌词4", "歌词5",
            "红绿灯读秒", "限速·车速", "动态3", "动态4", "动态5", "动态框", "动态图1", "动态图2",
            "导航卡底图", "右上胶囊底图", "专辑封面", "封面相框", "歌曲名", "歌手名"
    };

    // Firmware v3.2 default geometry ("极简全景" — bottom-center date + big crisp lyrics + 0% left tire-pressure block!)
    private static final int[][] WIDGET_DEFAULTS = {
            {480, 440, 320, 34},   // date (beloved original bottom-center below car model!)
            {80, 10, 114, 34},     // nav_turn
            {198, 12, 214, 30},    // nav_road
            {80, 46, 208, 22},     // nav_remain
            {292, 46, 120, 22},    // nav_eta
            {10, 62, 540, 26},     // lyric_1
            {4, 92, 552, 44},      // lyric_2
            {10, 140, 540, 26},    // lyric_3
            {426, 94, 428, 74},    // nav_card (atmospheric frosted glass center pill)
            {0, 0, 1280, 480},     // driving background
            {20, 13, 48, 48},      // nav_icon
            {360, 168, 560, 168},  // lyric_box (big 32px lyrics + optional 54x54 cover & 22px song title)
            {10, 46, 540, 20},     // lyric_4
            {10, 150, 540, 20},    // lyric_5
            {916, 88, 194, 30},    // dyn1 = traffic light
            {1114, 88, 112, 30},   // dyn2 = speed limit
            {40, 326, 320, 30},    // dyn3
            {40, 360, 320, 30},    // dyn4
            {40, 394, 320, 30},    // dyn5
            {40, 260, 300, 60},    // dyn6
            {40, 300, 64, 64},     // dyn7
            {40, 370, 64, 64},     // dyn8
            {0, 0, 428, 74},       // nav_bg
            {904, 84, 336, 38},    // pill_bg
            {138, 2, 54, 54},      // album_art (relative to lyric_box)
            {138, 2, 54, 54},      // album_frame
            {204, 4, 286, 28},     // song_title
            {204, 34, 286, 22}     // song_artist
    };

    public static int widgetIndex(int id) {
        for (int i = 0; i < WIDGET_IDS.length; i++) if (WIDGET_IDS[i] == id) return i;
        return -1;
    }

    public static String widgetName(int id) {
        int i = widgetIndex(id);
        return i >= 0 ? WIDGET_NAMES[i] : ("控件#" + id);
    }

    public static int[] defaultGeometry(int id) {
        int i = widgetIndex(id);
        return i >= 0 ? WIDGET_DEFAULTS[i].clone() : new int[]{0, 0, 0, 0};
    }

    /**
     * Preset-specific default geometry.
     * Verified against driving_page.bin safe zones (1280x480):
     *   - MainGear (P R N D): (538, 59, 208, 26) -> bottom y=85; nav cards start at y>=96!
     *   - Left subpage slot:  (44, 114, 304, 286)
     *   - Right Speed_dat:    (922, 187, 217, 157)
     *   - Center NomCar zone: y>=318
     * NOTE: ID_DYN1 (traffic light), ID_DYN2 (limit number), and ID_DYN7 (NavLimitSign)
     * are ROOT widgets (parentOf == 0), so their coordinates MUST be screen-absolute!
     */
    public static int[] presetGeometry(String preset, int id) {
        if (PRESET_SKY_BALANCED.equals(preset)) {
            // Single unified nav card (360,96,560,96) with traffic light inside row 3 + sky lyrics (y=198..308)
            switch (id) {
                case Protocol.ID_NAV_CARD:    return new int[]{360, 96, 560, 96};
                case Protocol.ID_NAV_BG:      return new int[]{0, 0, 560, 96};
                case Protocol.ID_NAV_ICON:    return new int[]{16, 18, 60, 60};
                case Protocol.ID_NAV_TURN:    return new int[]{88, 6, 148, 34};
                case Protocol.ID_NAV_ROAD:    return new int[]{240, 10, 232, 28};
                case Protocol.ID_NAV_REMAIN:  return new int[]{88, 42, 224, 22};
                case Protocol.ID_NAV_ETA:     return new int[]{316, 42, 160, 22};
                case Protocol.ID_DYN7:        return new int[]{850, 116, 56, 56};   // inside right of nav card
                case Protocol.ID_DYN2:        return new int[]{850, 130, 56, 28};   // centered in NavLimitSign
                case Protocol.ID_DYN1:        return new int[]{448, 163, 384, 22};  // inside row 3 of nav card!
                case Protocol.ID_LYRIC_BOX:   return new int[]{360, 198, 560, 106};
                case Protocol.ID_ALBUM_ART:   return new int[]{120, 2, 44, 44};
                case Protocol.ID_ALBUM_FRAME: return new int[]{120, 2, 44, 44};
                case Protocol.ID_SONG_TITLE:  return new int[]{174, 4, 280, 24};
                case Protocol.ID_SONG_ARTIST: return new int[]{174, 26, 280, 20};
                case Protocol.ID_LYRIC1:      return new int[]{10, 0, 540, 28};
                case Protocol.ID_LYRIC2:      return new int[]{4, 32, 552, 40};
                case Protocol.ID_LYRIC3:      return new int[]{10, 76, 540, 28};
            }
        } else if (PRESET_HUD_MINIMAL.equals(preset)) {
            // Ultra-slim top nav pill (444,96,392,76) with traffic light inside row 3
            switch (id) {
                case Protocol.ID_NAV_CARD:    return new int[]{444, 96, 392, 76};
                case Protocol.ID_NAV_BG:      return new int[]{0, 0, 392, 76};
                case Protocol.ID_NAV_ICON:    return new int[]{14, 18, 40, 40};
                case Protocol.ID_NAV_TURN:    return new int[]{64, 6, 108, 26};
                case Protocol.ID_NAV_ROAD:    return new int[]{174, 8, 148, 22};
                case Protocol.ID_NAV_REMAIN:  return new int[]{64, 33, 152, 18};
                case Protocol.ID_NAV_ETA:     return new int[]{218, 33, 106, 18};
                case Protocol.ID_DYN7:        return new int[]{776, 110, 48, 48};
                case Protocol.ID_DYN2:        return new int[]{776, 122, 48, 24};
                case Protocol.ID_DYN1:        return new int[]{508, 150, 260, 18};
                case Protocol.ID_LYRIC_BOX:   return new int[]{390, 194, 500, 104};
                case Protocol.ID_ALBUM_ART:   return new int[]{100, 2, 42, 42};
                case Protocol.ID_ALBUM_FRAME: return new int[]{100, 2, 42, 42};
                case Protocol.ID_SONG_TITLE:  return new int[]{150, 4, 240, 22};
                case Protocol.ID_SONG_ARTIST: return new int[]{150, 25, 240, 18};
                case Protocol.ID_LYRIC1:      return new int[]{10, 4, 480, 26};
                case Protocol.ID_LYRIC2:      return new int[]{4, 34, 492, 36};
                case Protocol.ID_LYRIC3:      return new int[]{10, 74, 480, 26};
            }
        } else if (PRESET_LYRIC_CINEMA.equals(preset)) {
            // Slimmer nav island (380,96,520,86) with traffic light inside row 3 + larger sky lyrics (y=190..308)
            switch (id) {
                case Protocol.ID_NAV_CARD:    return new int[]{380, 96, 520, 86};
                case Protocol.ID_NAV_BG:      return new int[]{0, 0, 520, 86};
                case Protocol.ID_NAV_ICON:    return new int[]{14, 17, 52, 52};
                case Protocol.ID_NAV_TURN:    return new int[]{78, 6, 134, 30};
                case Protocol.ID_NAV_ROAD:    return new int[]{216, 9, 226, 26};
                case Protocol.ID_NAV_REMAIN:  return new int[]{78, 37, 206, 20};
                case Protocol.ID_NAV_ETA:     return new int[]{290, 37, 152, 20};
                case Protocol.ID_DYN7:        return new int[]{834, 113, 52, 52};
                case Protocol.ID_DYN2:        return new int[]{834, 125, 52, 28};
                case Protocol.ID_DYN1:        return new int[]{458, 155, 360, 20};
                case Protocol.ID_LYRIC_BOX:   return new int[]{340, 190, 600, 112};
                case Protocol.ID_ALBUM_ART:   return new int[]{140, 2, 46, 46};
                case Protocol.ID_ALBUM_FRAME: return new int[]{140, 2, 46, 46};
                case Protocol.ID_SONG_TITLE:  return new int[]{196, 4, 280, 24};
                case Protocol.ID_SONG_ARTIST: return new int[]{196, 27, 280, 20};
                case Protocol.ID_LYRIC1:      return new int[]{10, 2, 580, 28};
                case Protocol.ID_LYRIC2:      return new int[]{4, 34, 592, 44};
                case Protocol.ID_LYRIC3:      return new int[]{10, 82, 580, 28};
            }
        } else if (PRESET_LEFT_COCKPIT.equals(preset)) {
            // Left-wing tall nav card (traffic light inside bottom row) + center sky lyrics
            switch (id) {
                case Protocol.ID_NAV_CARD:    return new int[]{44, 114, 304, 200};
                case Protocol.ID_NAV_BG:      return new int[]{0, 0, 304, 200};
                case Protocol.ID_NAV_ICON:    return new int[]{18, 18, 56, 56};
                case Protocol.ID_NAV_TURN:    return new int[]{86, 20, 148, 42};
                case Protocol.ID_NAV_ROAD:    return new int[]{18, 92, 268, 36};
                case Protocol.ID_NAV_REMAIN:  return new int[]{18, 136, 166, 22};
                case Protocol.ID_NAV_ETA:     return new int[]{188, 136, 102, 22};
                case Protocol.ID_DYN7:        return new int[]{288, 130, 48, 48};
                case Protocol.ID_DYN2:        return new int[]{288, 142, 48, 24};
                case Protocol.ID_DYN1:        return new int[]{62, 280, 268, 22};
                case Protocol.ID_LYRIC_BOX:   return new int[]{370, 116, 540, 176};
                case Protocol.ID_ALBUM_ART:   return new int[]{120, 2, 46, 46};
                case Protocol.ID_ALBUM_FRAME: return new int[]{120, 2, 46, 46};
                case Protocol.ID_SONG_TITLE:  return new int[]{176, 4, 240, 24};
                case Protocol.ID_SONG_ARTIST: return new int[]{176, 28, 240, 18};
                case Protocol.ID_LYRIC1:      return new int[]{10, 56, 520, 26};
                case Protocol.ID_LYRIC2:      return new int[]{4, 86, 532, 46};
                case Protocol.ID_LYRIC3:      return new int[]{10, 136, 520, 26};
            }
        } else if (PRESET_FUSION_PRO.equals(preset)) {
            // Left Album+Song+Lyrics (44,114,304,286) + Centered Nav Card (376,96,528,96) with traffic light inside row 3
            switch (id) {
                case Protocol.ID_NAV_CARD:    return new int[]{376, 96, 528, 96};
                case Protocol.ID_NAV_BG:      return new int[]{0, 0, 528, 96};
                case Protocol.ID_NAV_ICON:    return new int[]{14, 18, 60, 60};
                case Protocol.ID_NAV_TURN:    return new int[]{84, 6, 140, 34};
                case Protocol.ID_NAV_ROAD:    return new int[]{228, 10, 214, 28};
                case Protocol.ID_NAV_REMAIN:  return new int[]{84, 42, 206, 22};
                case Protocol.ID_NAV_ETA:     return new int[]{294, 42, 154, 22};
                case Protocol.ID_DYN7:        return new int[]{834, 116, 56, 56};
                case Protocol.ID_DYN2:        return new int[]{834, 130, 56, 28};
                case Protocol.ID_DYN1:        return new int[]{460, 163, 360, 22};
                case Protocol.ID_LYRIC_BOX:   return new int[]{44, 114, 304, 286};
                case Protocol.ID_ALBUM_ART:   return new int[]{14, 10, 68, 68};
                case Protocol.ID_ALBUM_FRAME: return new int[]{14, 10, 68, 68};
                case Protocol.ID_SONG_TITLE:  return new int[]{94, 14, 196, 30};
                case Protocol.ID_SONG_ARTIST: return new int[]{94, 48, 196, 22};
                case Protocol.ID_LYRIC1:      return new int[]{8, 100, 288, 28};
                case Protocol.ID_LYRIC2:      return new int[]{6, 136, 292, 54};
                case Protocol.ID_LYRIC3:      return new int[]{8, 200, 288, 28};
            }
        }
        return defaultGeometry(id);
    }

    public static List<byte[]> presetGeometryFrames(Context ctx, String preset) {
        List<byte[]> f = new ArrayList<>();
        if (!supportsAutoLayout()) return f;
        int[] ids = {
                Protocol.ID_DATE, Protocol.ID_NAV_CARD, Protocol.ID_NAV_BG,
                Protocol.ID_NAV_ICON, Protocol.ID_NAV_TURN, Protocol.ID_NAV_ROAD,
                Protocol.ID_NAV_REMAIN, Protocol.ID_NAV_ETA,
                Protocol.ID_LYRIC_BOX, Protocol.ID_ALBUM_ART, Protocol.ID_ALBUM_FRAME,
                Protocol.ID_SONG_TITLE, Protocol.ID_SONG_ARTIST,
                Protocol.ID_LYRIC1, Protocol.ID_LYRIC2,
                Protocol.ID_LYRIC3, Protocol.ID_LYRIC4, Protocol.ID_LYRIC5,
                Protocol.ID_DYN1, Protocol.ID_DYN2, Protocol.ID_DYN7
        };
        for (int id : ids) {
            if (!geometryIsDefault(ctx, id)) continue;
            int[] g = autoGeometry(ctx, id);
            if (g == null) g = presetGeometry(preset, id);
            f.add(Protocol.setGeometry(id, g[0], g[1], g[2], g[3]));
        }
        return f;
    }

    public static int parentOf(int id) {
        switch (id) {
            case Protocol.ID_NAV_BG:
            case Protocol.ID_NAV_TURN:
            case Protocol.ID_NAV_ROAD:
            case Protocol.ID_NAV_REMAIN:
            case Protocol.ID_NAV_ETA:
            case Protocol.ID_NAV_ICON:
                return Protocol.ID_NAV_CARD;
            case Protocol.ID_ALBUM_ART:
            case Protocol.ID_ALBUM_FRAME:
            case Protocol.ID_SONG_TITLE:
            case Protocol.ID_SONG_ARTIST:
            case Protocol.ID_LYRIC1:
            case Protocol.ID_LYRIC2:
            case Protocol.ID_LYRIC3:
            case Protocol.ID_LYRIC4:
            case Protocol.ID_LYRIC5:
            case Protocol.ID_LYRIC2B:
                return Protocol.ID_LYRIC_BOX;
            default:
                return 0;
        }
    }

    private static int[] rawPrefGeometry(Context ctx, int id) {
        String raw = sp(ctx).getString(KEY_GEO_PREFIX + id, null);
        if (raw == null) return null;
        String[] p = raw.split(",");
        if (p.length != 4) return null;
        try {
            int x = Integer.parseInt(p[0].trim()), y = Integer.parseInt(p[1].trim());
            int w = Integer.parseInt(p[2].trim()), h = Integer.parseInt(p[3].trim());
            int[] d = presetGeometry(currentPreset(ctx), id);
            if (x == -1) x = d[0];
            if (y == -1) y = d[1];
            if (w <= 0) w = d[2];
            if (h <= 0) h = d[3];
            return new int[]{x, y, w, h};
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Pure non-overlapping lyric box geometry solver (host-testable!).
     * Guarantees album cover + title + artist NEVER overlap LYRIC1..5 in ANY preset or font size.
     */
    public static int[] computeLyricLayout(String preset, boolean albumOn,
                                           int curFont, int sideFont, int farFont,
                                           boolean five, int[] boxPref, int id) {
        int[] baseBox = presetGeometry(preset, Protocol.ID_LYRIC_BOX);
        int boxX = boxPref != null ? boxPref[0] : baseBox[0];
        int boxY = boxPref != null ? boxPref[1] : baseBox[1];
        int boxW = boxPref != null ? boxPref[2] : baseBox[2];
        int baseH = boxPref != null ? boxPref[3] : baseBox[3];

        boolean fusion = PRESET_FUSION_PRO.equals(preset);
        int headerH = 0;
        if (albumOn) {
            int[] alb = presetGeometry(preset, Protocol.ID_ALBUM_ART);
            headerH = alb[1] + alb[3] + (fusion ? 10 : 8);
        }

        if (id == Protocol.ID_ALBUM_ART || id == Protocol.ID_ALBUM_FRAME
                || id == Protocol.ID_SONG_TITLE || id == Protocol.ID_SONG_ARTIST) {
            return presetGeometry(preset, id);
        }

        int hCur = Math.max(36, (int) Math.ceil(curFont * 1.42));
        int hSide = Math.max(22, (int) Math.ceil(sideFont * 1.45));
        int hFar = Math.max(20, (int) Math.ceil(farFont * 1.45));
        int gap = 4;
        int contentH = five
                ? hFar + gap + hSide + gap + hCur + gap + hSide + gap + hFar
                : hSide + gap + hCur + gap + hSide;
        int minBoxH = headerH + contentH + 6;
        int boxH = Math.max(baseH, minBoxH);
        int availH = Math.max(contentH, boxH - headerH);
        int top = headerH + Math.max(0, (availH - contentH) / 2);

        int y4 = five ? top : 0;
        int y1 = five ? (y4 + hFar + gap) : top;
        int y2 = y1 + hSide + gap;
        int y3 = y2 + hCur + gap;
        int y5 = five ? (y3 + hSide + gap) : 0;
        int padX = fusion ? 6 : 10;
        int curPadX = fusion ? 6 : 4;

        switch (id) {
            case Protocol.ID_LYRIC_BOX: return new int[]{boxX, boxY, boxW, boxH};
            case Protocol.ID_LYRIC4:    return new int[]{padX, y4, Math.max(40, boxW - padX * 2), hFar};
            case Protocol.ID_LYRIC1:    return new int[]{padX, y1, Math.max(40, boxW - padX * 2), hSide};
            case Protocol.ID_LYRIC2:    return new int[]{curPadX, y2, Math.max(40, boxW - curPadX * 2), hCur};
            case Protocol.ID_LYRIC3:    return new int[]{padX, y3, Math.max(40, boxW - padX * 2), hSide};
            case Protocol.ID_LYRIC5:    return new int[]{padX, y5, Math.max(40, boxW - padX * 2), hFar};
            default: return null;
        }
    }

    private static int[] autoLyricGeometry(Context ctx, int id) {
        String preset = currentPreset(ctx);
        boolean albumOn = PRESET_FUSION_PRO.equals(preset) && showAlbum(ctx);
        int[] boxPref = rawPrefGeometry(ctx, Protocol.ID_LYRIC_BOX);
        return computeLyricLayout(preset, albumOn, lyricFont(ctx), lyricSideFont(ctx),
                lyricFarFont(ctx), lyricLines(ctx) == 5, boxPref, id);
    }

    private static int[] autoNavGeometry(Context ctx, int id) {
        String preset = currentPreset(ctx);
        switch (id) {
            case Protocol.ID_NAV_CARD:
            case Protocol.ID_NAV_BG:
            case Protocol.ID_NAV_ICON:
            case Protocol.ID_NAV_TURN:
            case Protocol.ID_NAV_ROAD:
            case Protocol.ID_NAV_REMAIN:
            case Protocol.ID_NAV_ETA:
            case Protocol.ID_DYN1:
            case Protocol.ID_DYN2:
            case Protocol.ID_DYN7:
                return presetGeometry(preset, id);
            default:
                return null;
        }
    }

    private static int[] autoGeometry(Context ctx, int id) {
        int[] g = autoLyricGeometry(ctx, id);
        if (g == null) g = autoNavGeometry(ctx, id);
        return g;
    }

    public static int[] geometry(Context ctx, int id) {
        int[] pref = rawPrefGeometry(ctx, id);
        if (pref != null) return pref;
        String preset = currentPreset(ctx);
        if (supportsAutoLayout()) {
            int[] auto = autoGeometry(ctx, id);
            if (auto != null) return auto;
        }
        return presetGeometry(preset, id);
    }

    public static int[] absoluteGeometry(Context ctx, int id) {
        int[] g = geometry(ctx, id);
        int p = parentOf(id);
        if (p > 0) {
            int[] pg = geometry(ctx, p);
            g[0] += pg[0];
            g[1] += pg[1];
        }
        return g;
    }

    public static boolean geometryIsDefault(Context ctx, int id) {
        return sp(ctx).getString(KEY_GEO_PREFIX + id, null) == null;
    }

    public static void saveGeometry(Context ctx, int id, int x, int y, int w, int h) {
        sp(ctx).edit().putString(KEY_GEO_PREFIX + id, x + "," + y + "," + w + "," + h).apply();
    }

    public static void saveAbsoluteGeometry(Context ctx, int id, int x, int y, int w, int h) {
        int p = parentOf(id);
        if (p > 0) {
            int[] pg = geometry(ctx, p);
            x -= pg[0];
            y -= pg[1];
        }
        saveGeometry(ctx, id, x, y, w, h);
    }

    public static void resetGeometryToDefaults(Context ctx) {
        applyLayoutPreset(ctx, PRESET_SKY_BALANCED);
    }

    public static void clearGeometry(Context ctx, int id) {
        sp(ctx).edit().remove(KEY_GEO_PREFIX + id).apply();
        Protocol.fromPrefs(ctx).send(geometryFrame(ctx, id));
    }

    public static byte[] geometryFrame(Context ctx, int id) {
        if (id == Protocol.ID_LYRIC2B) {
            int[] g = geometry(ctx, Protocol.ID_LYRIC2);
            return Protocol.setGeometry(id, g[0] + 1, g[1] + 1, g[2], g[3]);
        }
        int[] g = geometry(ctx, id);
        return Protocol.setGeometry(id, g[0], g[1], g[2], g[3]);
    }

    public static List<byte[]> geometryFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>(WIDGET_IDS.length);
        for (int id : WIDGET_IDS) f.add(geometryFrame(ctx, id));
        return f;
    }

    public static List<byte[]> customGeometryFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>();
        for (int id : WIDGET_IDS) {
            if (!geometryIsDefault(ctx, id)) f.add(geometryFrame(ctx, id));
        }
        return f;
    }

    public static List<byte[]> autoLayoutFrames(Context ctx, boolean lyric) {
        List<byte[]> f = new ArrayList<>();
        if (!supportsAutoLayout()) return f;
        int[] ids = lyric
                ? new int[]{Protocol.ID_LYRIC_BOX, Protocol.ID_ALBUM_ART, Protocol.ID_ALBUM_FRAME,
                            Protocol.ID_SONG_TITLE, Protocol.ID_SONG_ARTIST,
                            Protocol.ID_LYRIC1, Protocol.ID_LYRIC2,
                            Protocol.ID_LYRIC3, Protocol.ID_LYRIC4, Protocol.ID_LYRIC5}
                : new int[]{Protocol.ID_NAV_CARD, Protocol.ID_NAV_BG, Protocol.ID_NAV_ICON,
                            Protocol.ID_NAV_TURN, Protocol.ID_NAV_ROAD, Protocol.ID_NAV_REMAIN,
                            Protocol.ID_NAV_ETA, Protocol.ID_DYN1, Protocol.ID_DYN2, Protocol.ID_DYN7};
        for (int id : ids) {
            if (!geometryIsDefault(ctx, id)) continue;
            int[] g = autoGeometry(ctx, id);
            if (g != null) f.add(Protocol.setGeometry(id, g[0], g[1], g[2], g[3]));
        }
        return f;
    }
}
