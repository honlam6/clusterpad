package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Real-time lyric / nav style settings pushed to the cluster via subtype 7 style frames. */
public final class UiStyle {
    public static final String KEY_LYRIC_FONT = "lyric_font_size";
    public static final String KEY_LYRIC_FIVE = "lyric_five_lines";
    public static final String KEY_NAV_FONT = "nav_font_size";
    public static final String KEY_GEO_PREFIX = "geo_";   // "geo_<widgetId>" = "x,y,w,h"

    private UiStyle() {}

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static int lyricFont(Context ctx) {
        return clamp(sp(ctx).getInt(KEY_LYRIC_FONT, 26), 16, 44);
    }

    public static int lyricSideFont(Context ctx) {
        return clamp(Math.round(lyricFont(ctx) * 0.65f), 12, 28);
    }

    public static int lyricFarFont(Context ctx) {
        return clamp(Math.round(lyricFont(ctx) * 0.52f), 10, 22);
    }

    public static int lyricLines(Context ctx) {
        return sp(ctx).getBoolean(KEY_LYRIC_FIVE, true) ? 5 : 3;
    }

    public static int navFont(Context ctx) {
        return clamp(sp(ctx).getInt(KEY_NAV_FONT, 26), 16, 40);
    }

    public static List<byte[]> lyricStyleFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>();
        int cur = lyricFont(ctx), side = lyricSideFont(ctx), far = lyricFarFont(ctx);
        boolean five = lyricLines(ctx) == 5;

        // Dynamically compute non-clipping label heights & Y positions so large fonts
        // NEVER clip the top of the next line (even without manually dragging geometry).
        int hCur = Math.round(cur * 1.48f) + 8;
        int hSide = Math.round(side * 1.48f) + 6;
        int hFar = Math.round(far * 1.48f) + 6;
        int gap = 4;
        if (five) {
            int total = hFar * 2 + hSide * 2 + hCur + gap * 4;
            if (total > 186) {
                gap = 2;
                int excess = (hFar * 2 + hSide * 2 + hCur + gap * 4) - 186;
                int trimFar = Math.min(Math.max(0, hFar - (far + 6)), (excess + 3) / 4);
                hFar -= trimFar;
                excess -= trimFar * 2;
                if (excess > 0) {
                    int trimSide = Math.min(Math.max(0, hSide - (side + 6)), (excess + 1) / 2);
                    hSide -= trimSide;
                    excess -= trimSide * 2;
                }
                if (excess > 0) {
                    int trimCur = Math.min(Math.max(0, hCur - (cur + 10)), excess);
                    hCur -= trimCur;
                }
            }
        }
        int y4 = 0;
        int y1 = five ? (y4 + hFar + gap) : 0;
        int y2 = y1 + hSide + gap;
        int y3 = y2 + hCur + gap;
        int y5 = y3 + hSide + gap;
        int boxH = five ? (y5 + hFar + 2) : (y3 + hSide + 2);
        int boxY = Math.max(146, Math.min(176, 336 - boxH));

        if (geometryIsDefault(ctx, Protocol.ID_LYRIC_BOX)) {
            f.add(Protocol.setGeometry(Protocol.ID_LYRIC_BOX, 340, boxY, 600, boxH));
        }
        if (geometryIsDefault(ctx, Protocol.ID_LYRIC4)) {
            f.add(Protocol.setGeometry(Protocol.ID_LYRIC4, 10, y4, 580, hFar));
        }
        if (geometryIsDefault(ctx, Protocol.ID_LYRIC1)) {
            f.add(Protocol.setGeometry(Protocol.ID_LYRIC1, 10, y1, 580, hSide));
        }
        if (geometryIsDefault(ctx, Protocol.ID_LYRIC2)) {
            f.add(Protocol.setGeometry(Protocol.ID_LYRIC2, 4, y2, 592, hCur));
        }
        if (geometryIsDefault(ctx, Protocol.ID_LYRIC3)) {
            f.add(Protocol.setGeometry(Protocol.ID_LYRIC3, 10, y3, 580, hSide));
        }
        if (geometryIsDefault(ctx, Protocol.ID_LYRIC5)) {
            f.add(Protocol.setGeometry(Protocol.ID_LYRIC5, 10, y5, 580, hFar));
        }

        f.add(Protocol.setStyle(Protocol.ID_LYRIC2, "font_size", String.valueOf(cur)));
        f.add(Protocol.setStyle(Protocol.ID_LYRIC1, "font_size", String.valueOf(side)));
        f.add(Protocol.setStyle(Protocol.ID_LYRIC3, "font_size", String.valueOf(side)));
        f.add(Protocol.setStyle(Protocol.ID_LYRIC4, "font_size", String.valueOf(far)));
        f.add(Protocol.setStyle(Protocol.ID_LYRIC5, "font_size", String.valueOf(far)));
        // Always hide duplicate bold underlayer so two lines can never overlap on the cluster
        f.add(Protocol.setVisible(Protocol.ID_LYRIC2B, false));
        f.add(Protocol.setText(Protocol.ID_LYRIC2B, ""));
        f.add(Protocol.setVisible(Protocol.ID_LYRIC4, five));
        f.add(Protocol.setVisible(Protocol.ID_LYRIC5, five));
        if (!five) {
            f.add(Protocol.setText(Protocol.ID_LYRIC4, ""));
            f.add(Protocol.setText(Protocol.ID_LYRIC5, ""));
        }
        f.addAll(opacityFrames(ctx));
        return f;
    }

    /** Text opacity (10-100%) applied to active lyric lines. */
    public static final String KEY_LYRIC_OPACITY = "lyric_opacity";

    public static int lyricOpacity(Context ctx) {
        return clamp(sp(ctx).getInt(KEY_LYRIC_OPACITY, 100), 10, 100);
    }

    public static List<byte[]> opacityFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>();
        int pct = lyricOpacity(ctx);
        if (pct >= 100) return f;
        String v = String.valueOf(Math.round(pct * 255f / 100f));
        int[] ids = {Protocol.ID_LYRIC1, Protocol.ID_LYRIC2,
                Protocol.ID_LYRIC3, Protocol.ID_LYRIC4, Protocol.ID_LYRIC5};
        for (int id : ids) f.add(Protocol.setStyle(id, "opacity", v));
        return f;
    }

    public static List<byte[]> navStyleFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>();
        int main = navFont(ctx);
        int road = clamp(Math.round(main * 0.77f), 12, 32);
        int small = clamp(Math.round(main * 0.58f), 10, 24);
        f.add(Protocol.setStyle(Protocol.ID_NAV_TURN, "font_size", String.valueOf(main)));
        f.add(Protocol.setStyle(Protocol.ID_NAV_ROAD, "font_size", String.valueOf(road)));
        f.add(Protocol.setStyle(Protocol.ID_NAV_REMAIN, "font_size", String.valueOf(small)));
        f.add(Protocol.setStyle(Protocol.ID_NAV_ETA, "font_size", String.valueOf(small)));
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
        s.sendAllForce(lyricStyleFrames(ctx));
        s.sendAllForce(navStyleFrames(ctx));
        List<byte[]> geo = customGeometryFrames(ctx);
        if (!geo.isEmpty()) s.sendAll(geo);
    }

    // ------------------------------------------------------------ widget geometry
    // Widget ids in display order; children of nav_card / lyric_box use firmware-local
    // coordinates exactly as the default AWTK layout defines them. Ids 15-22 are the
    // firmware's dynamic spare slots (subtype 9 activates them).
    public static final int[] WIDGET_IDS = {
            Protocol.ID_DATE, Protocol.ID_NAV_TURN, Protocol.ID_NAV_ROAD, Protocol.ID_NAV_REMAIN,
            Protocol.ID_NAV_ETA, Protocol.ID_LYRIC1, Protocol.ID_LYRIC2, Protocol.ID_LYRIC3,
            Protocol.ID_NAV_CARD, Protocol.ID_DRIVING_BG, Protocol.ID_NAV_ICON,
            Protocol.ID_LYRIC_BOX, Protocol.ID_LYRIC4, Protocol.ID_LYRIC5,
            Protocol.ID_DYN1, Protocol.ID_DYN2, Protocol.ID_DYN3, Protocol.ID_DYN4,
            Protocol.ID_DYN5, Protocol.ID_DYN6, Protocol.ID_DYN7, Protocol.ID_DYN8};

    public static final String[] WIDGET_NAMES = {
            "日期", "导航转向", "路名", "剩余", "ETA", "歌词1", "歌词2", "歌词3",
            "导航卡", "背景", "转向图标", "歌词容器", "歌词4", "歌词5",
            "红绿灯读秒", "限速·车速", "动态3", "动态4", "动态5", "动态框", "动态图1", "动态图2"};

    // Firmware default geometry {x, y, w, h} per widget id (static table)
    private static final int[][] WIDGET_DEFAULTS = {
            {480, 440, 320, 34},   // date
            {70, 12, 110, 32},     // nav_turn
            {182, 14, 186, 28},    // nav_road
            {70, 46, 175, 22},     // nav_remain
            {248, 46, 120, 22},    // nav_eta
            {10, 28, 580, 32},     // lyric_1
            {4, 62, 592, 52},      // lyric_2
            {10, 116, 580, 32},    // lyric_3
            {450, 94, 380, 76},    // nav_card
            {0, 0, 1280, 480},     // driving background
            {14, 15, 46, 46},      // nav_icon
            {340, 162, 600, 180},  // lyric_box
            {10, 0, 580, 26},      // lyric_4
            {10, 150, 580, 26},    // lyric_5
            {450, 6, 380, 42},     // dyn label 1 = traffic-light countdown (DynInfo)
            {840, 6, 240, 42},     // dyn label 2 = speed limit / current speed (DynInfo)
            {40, 140, 300, 32},    // dyn label 3
            {40, 180, 300, 32},    // dyn label 4
            {40, 220, 300, 32},    // dyn label 5
            {40, 260, 300, 60},    // dyn view
            {40, 300, 64, 64},     // dyn image 1
            {40, 370, 64, 64}      // dyn image 2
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

    /** Persisted last-sent geometry, falling back to the firmware default table. */
    public static int[] geometry(Context ctx, int id) {
        String raw = sp(ctx).getString(KEY_GEO_PREFIX + id, null);
        if (raw != null) {
            String[] p = raw.split(",");
            if (p.length == 4) {
                try {
                    return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]),
                            Integer.parseInt(p[2]), Integer.parseInt(p[3])};
                } catch (Exception ignored) {}
            }
        }
        return defaultGeometry(id);
    }

    public static boolean geometryIsDefault(Context ctx, int id) {
        return sp(ctx).getString(KEY_GEO_PREFIX + id, null) == null;
    }

    public static void saveGeometry(Context ctx, int id, int x, int y, int w, int h) {
        sp(ctx).edit().putString(KEY_GEO_PREFIX + id, x + "," + y + "," + w + "," + h).apply();
    }

    /** Clear every saved geometry so the firmware defaults apply again, then re-push them. */
    public static void resetGeometryToDefaults(Context ctx) {
        SharedPreferences.Editor e = sp(ctx).edit();
        for (int id : WIDGET_IDS) e.remove(KEY_GEO_PREFIX + id);
        e.apply();
        Protocol.fromPrefs(ctx).sendAll(geometryFrames(ctx));
    }

    /** Forget one widget's persisted geometry and re-push its firmware default. */
    public static void clearGeometry(Context ctx, int id) {
        sp(ctx).edit().remove(KEY_GEO_PREFIX + id).apply();
        Protocol.fromPrefs(ctx).send(geometryFrame(ctx, id));
    }

    public static byte[] geometryFrame(Context ctx, int id) {
        if (id == Protocol.ID_LYRIC2B) {
            // bold underlayer always trails the current line by 1px
            int[] g = geometry(ctx, Protocol.ID_LYRIC2);
            return Protocol.setGeometry(id, g[0] + 1, g[1] + 1, g[2], g[3]);
        }
        int[] g = geometry(ctx, id);
        return Protocol.setGeometry(id, g[0], g[1], g[2], g[3]);
    }

    /** One setGeometry frame per known widget (replayed on connect and on app start). */
    public static List<byte[]> geometryFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>(WIDGET_IDS.length);
        for (int id : WIDGET_IDS) f.add(geometryFrame(ctx, id));
        return f;
    }

    /** Only customized (non-default) widget geometries — avoids flooding connect replay. */
    public static List<byte[]> customGeometryFrames(Context ctx) {
        List<byte[]> f = new ArrayList<>();
        for (int id : WIDGET_IDS) {
            if (!geometryIsDefault(ctx, id) || (id == Protocol.ID_LYRIC2B && !geometryIsDefault(ctx, Protocol.ID_LYRIC2))) {
                f.add(geometryFrame(ctx, id));
            }
        }
        return f;
    }
}
