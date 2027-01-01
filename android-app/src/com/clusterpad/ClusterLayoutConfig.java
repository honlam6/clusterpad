package com.clusterpad;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java 12-widget layout configuration with 8 flagship modern cockpit presets (1280x480):
 *  1. horizon_pro     星际视界
 *  2. taycan_chrono   泰坎双环
 *  3. aurora_wing     极光翼境
 *  4. vinyl_stage     黑胶剧场
 *  5. cyber_track     赛道竞速
 *  6. minimalist_zen  极简禅意
 *  7. aero_hud        战机平显
 *  8. retro_pixel     复古电玩
 * All 12 widgets remain individually movable, resizable, scalable, and toggleable.
 * Legacy aliases (starlight, dual_arc, aero_dual_arc) are mapped to their canonical styles.
 */
public final class ClusterLayoutConfig {
    public static final String PRESET_HORIZON_PRO       = "horizon_pro";
    public static final String PRESET_TAYCAN_CHRONO     = "taycan_chrono";
    public static final String PRESET_AURORA_WING       = "aurora_wing";
    public static final String PRESET_VINYL_STAGE       = "vinyl_stage";
    public static final String PRESET_CYBER_TRACK       = "cyber_track";
    public static final String PRESET_MINIMALIST_ZEN    = "minimalist_zen";
    public static final String PRESET_AERO_HUD          = "aero_hud";
    public static final String PRESET_RETRO_PIXEL       = "retro_pixel";

    // Backward-compatible aliases
    public static final String PRESET_STARLIGHT_MINIMAL = PRESET_HORIZON_PRO;
    public static final String PRESET_AERO_DUAL_ARC     = PRESET_TAYCAN_CHRONO;

    public static final String[] ALL_PRESETS = {
            PRESET_HORIZON_PRO, PRESET_TAYCAN_CHRONO, PRESET_AURORA_WING, PRESET_VINYL_STAGE,
            PRESET_CYBER_TRACK, PRESET_MINIMALIST_ZEN, PRESET_AERO_HUD, PRESET_RETRO_PIXEL
    };

    private String presetId;
    private final EnumMap<ClusterWidgetId, WidgetRect> rects = new EnumMap<>(ClusterWidgetId.class);

    private ClusterLayoutConfig(String presetId) {
        this.presetId = presetId;
    }

    public String getPresetId() { return presetId; }
    public boolean isDualArc() { return PRESET_TAYCAN_CHRONO.equals(presetId); }
    public boolean isAuroraWing() { return PRESET_AURORA_WING.equals(presetId); }
    public boolean isVinylStage() { return PRESET_VINYL_STAGE.equals(presetId); }
    public boolean isHorizonPro() { return PRESET_HORIZON_PRO.equals(presetId); }
    public boolean isCyberTrack() { return PRESET_CYBER_TRACK.equals(presetId); }
    public boolean isMinimalistZen() { return PRESET_MINIMALIST_ZEN.equals(presetId); }
    public boolean isAeroHud() { return PRESET_AERO_HUD.equals(presetId); }
    public boolean isRetroPixel() { return PRESET_RETRO_PIXEL.equals(presetId); }

    public synchronized WidgetRect get(ClusterWidgetId id) { return rects.get(id); }

    public synchronized void set(ClusterWidgetId id, WidgetRect r) {
        if (id == null || r == null) return;
        rects.put(id, r.clamped(id));
    }

    public synchronized ClusterLayoutConfig copy() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(presetId);
        c.rects.putAll(this.rects);
        return c;
    }

    public synchronized ClusterWidgetId hitTest(int px, int py) {
        ClusterWidgetId[] ids = ClusterWidgetId.values();
        for (int i = ids.length - 1; i >= 0; i--) {
            ClusterWidgetId id = ids[i];
            if (id == ClusterWidgetId.BG_PIP_LAYER) continue;
            WidgetRect r = rects.get(id);
            if (r != null && r.contains(px, py)) return id;
        }
        return null;
    }

    /** Normalizes every historical alias to its canonical style id. */
    public static String normalizePreset(String presetId) {
        if (presetId == null) return PRESET_HORIZON_PRO;
        String p = presetId.trim().toLowerCase(Locale.ROOT);
        switch (p) {
            case "starlight":
            case "starlight_minimal":
            case "horizon":
            case "horizonpro":
            case "horizon_pro":
                return PRESET_HORIZON_PRO;
            case "dual_arc":
            case "aero_dual_arc":
            case "taycan":
            case "taycan_chrono":
                return PRESET_TAYCAN_CHRONO;
            case "aurora":
            case "aurora_wing":
                return PRESET_AURORA_WING;
            case "vinyl":
            case "vinyl_stage":
                return PRESET_VINYL_STAGE;
            case "cyber":
            case "cyber_track":
                return PRESET_CYBER_TRACK;
            case "zen":
            case "minimalist":
            case "minimalist_zen":
                return PRESET_MINIMALIST_ZEN;
            case "hud":
            case "aero_hud":
                return PRESET_AERO_HUD;
            case "retro":
            case "retro_pixel":
                return PRESET_RETRO_PIXEL;
            default:
                return PRESET_HORIZON_PRO;
        }
    }

    public static ClusterLayoutConfig forPreset(String presetId) {
        String id = normalizePreset(presetId);
        switch (id) {
            case PRESET_TAYCAN_CHRONO:  return buildTaycanChrono();
            case PRESET_AURORA_WING:    return buildAuroraWing();
            case PRESET_VINYL_STAGE:    return buildVinylStage();
            case PRESET_CYBER_TRACK:    return buildCyberTrack();
            case PRESET_MINIMALIST_ZEN: return buildMinimalistZen();
            case PRESET_AERO_HUD:       return buildAeroHud();
            case PRESET_RETRO_PIXEL:    return buildRetroPixel();
            default:                    return buildHorizonPro();
        }
    }

    private static void topBar(ClusterLayoutConfig c) {
        c.set(ClusterWidgetId.BG_PIP_LAYER, new WidgetRect(0, 0, 1280, 480));
        // Status bar ends at x=1208 so the fixed right turn arrow (x=1246) keeps its own 38px zone.
        c.set(ClusterWidgetId.TELLTALE_BAR, new WidgetRect(28, 8, 976, 36));
        c.set(ClusterWidgetId.STATUS_BAR,   new WidgetRect(1012, 8, 196, 36));
    }

    /** Style 1: Horizon Pro — 星际视界 (wide 3D stage + centered hero model). */
    private static ClusterLayoutConfig buildHorizonPro() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_HORIZON_PRO);
        topBar(c);
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(28, 62, 336, 156));
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(28, 232, 336, 90));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(28, 336, 336, 144));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(392, 60, 240, 42));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(640, 60, 248, 42));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(392, 114, 496, 102));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(392, 228, 496, 252));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(916, 60, 336, 196));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(916, 270, 336, 210));
        return c;
    }

    /** Style 2: Taycan Chrono — 泰坎双环 (precision twin 60-tick optical dials). */
    private static ClusterLayoutConfig buildTaycanChrono() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_TAYCAN_CHRONO);
        topBar(c);
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(24, 58, 352, 306));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(36, 378, 328, 102));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(396, 58, 250, 38));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(652, 58, 232, 38));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(396, 106, 488, 92));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(396, 208, 488, 158));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(396, 378, 488, 102));
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(904, 58, 352, 306));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(916, 378, 328, 102));
        return c;
    }

    /** Style 3: Aurora Wing — 极光翼境 (wings strictly y=54..148, zero overlap). */
    private static ClusterLayoutConfig buildAuroraWing() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_AURORA_WING);
        topBar(c);
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(28, 158, 340, 86));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(28, 254, 340, 98));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(28, 362, 340, 118));
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(396, 52, 488, 136));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(396, 198, 250, 40));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(654, 198, 230, 40));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(396, 248, 488, 232));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(912, 158, 340, 130));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(912, 298, 340, 182));
        return c;
    }

    /** Style 4: Vinyl Stage — 黑胶剧场 (true 2-column vinyl theater, car stage hidden by default). */
    private static ClusterLayoutConfig buildVinylStage() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_VINYL_STAGE);
        topBar(c);
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(28, 62, 742, 280));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(28, 358, 742, 122));
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(806, 58, 446, 140));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(806, 208, 222, 40));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(1036, 208, 216, 40));
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(806, 260, 216, 90));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(1036, 260, 216, 90));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(806, 360, 446, 120));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(28, 62, 742, 280, 1f, 1f, false));
        return c;
    }

    /** Style 5: Cyber Track — 赛道竞速 (top RPM band, 2x2 TPMS heat matrix). */
    private static ClusterLayoutConfig buildCyberTrack() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_CYBER_TRACK);
        topBar(c);
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(28, 104, 372, 186));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(28, 306, 372, 174));
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(424, 104, 436, 160));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(424, 272, 214, 44));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(648, 272, 212, 44));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(884, 104, 368, 188));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(884, 302, 368, 74));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(884, 384, 368, 96));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(424, 330, 436, 150, 1f, 1f, false));
        return c;
    }

    /** Style 6: Minimalist Zen — 极简禅意 (right 62% hero navigation / casting stage). */
    private static ClusterLayoutConfig buildMinimalistZen() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_MINIMALIST_ZEN);
        topBar(c);
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(24, 58, 260, 126, 1f, 1f, false));
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(24, 58, 260, 126));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(292, 58, 152, 126));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(24, 194, 420, 58));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(24, 262, 420, 218));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(468, 58, 640, 166));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(1120, 58, 136, 166));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(468, 240, 396, 240));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(880, 240, 376, 240));
        return c;
    }

    /** Style 7: Aero HUD — 战机平显 (vertical ruler tapes + tactical center viewport). */
    private static ClusterLayoutConfig buildAeroHud() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_AERO_HUD);
        topBar(c);
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(24, 72, 84, 372));
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(124, 72, 266, 152));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(124, 238, 266, 242));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(408, 58, 230, 44));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(642, 58, 230, 44));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(408, 114, 464, 218));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(408, 344, 464, 136));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(890, 72, 266, 184));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(890, 270, 266, 210));
        return c;
    }

    /** Style 8: Retro Pixel — 复古电玩 (7-segment speed + synthwave grid). */
    private static ClusterLayoutConfig buildRetroPixel() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_RETRO_PIXEL);
        topBar(c);
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(36, 68, 352, 162));
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(36, 246, 352, 94));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(36, 354, 352, 126));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(412, 64, 216, 40));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(636, 64, 232, 40));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(412, 112, 456, 90));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(412, 214, 456, 266));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(884, 64, 368, 190));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(884, 268, 368, 212));
        return c;
    }

    /**
     * v6.6 one-time migration for layouts saved before presets filled the screen:
     * any widget whose bottom edge sits in the old 440..479px bottom-margin band is extended
     * down to the 480px canvas edge, preserving x/y/w/scale/alpha/visibility.
     */
    public synchronized ClusterLayoutConfig extendBottomToCanvas() {
        ClusterLayoutConfig out = copy();
        for (ClusterWidgetId id : ClusterWidgetId.values()) {
            if (id == ClusterWidgetId.BG_PIP_LAYER) continue;
            WidgetRect r = out.get(id);
            if (r == null) continue;
            int bottom = r.y + r.h;
            if (bottom >= 440 && bottom < WidgetRect.CANVAS_H) {
                int newH = WidgetRect.CANVAS_H - r.y;
                if (newH > r.h) {
                    out.set(id, new WidgetRect(r.x, r.y, r.w, newH, r.scale, r.alpha, r.visible));
                }
            }
        }
        return out;
    }

    public synchronized String toJson() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"preset\":\"").append(presetId).append("\",\"widgets\":{");
        boolean first = true;
        for (Map.Entry<ClusterWidgetId, WidgetRect> e : rects.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            WidgetRect r = e.getValue();
            sb.append('"').append(e.getKey().key).append("\":{")
              .append("\"x\":").append(r.x)
              .append(",\"y\":").append(r.y)
              .append(",\"w\":").append(r.w)
              .append(",\"h\":").append(r.h)
              .append(",\"scale\":").append(String.format(Locale.US, "%.2f", r.scale))
              .append(",\"alpha\":").append(String.format(Locale.US, "%.2f", r.alpha))
              .append(",\"visible\":").append(r.visible)
              .append('}');
        }
        sb.append("}}");
        return sb.toString();
    }

    private static final Pattern P_PRESET = Pattern.compile("\"preset\"\\s*:\\s*\"([a-zA-Z0-9_\\-]+)\"");
    private static final Pattern P_WIDGET = Pattern.compile("\"([a-z_]+)\"\\s*:\\s*\\{([^}]*)\\}");

    public static ClusterLayoutConfig fromJson(String json) {
        if (json == null || json.trim().isEmpty()) return forPreset(PRESET_HORIZON_PRO);
        try {
            String preset = PRESET_HORIZON_PRO;
            Matcher mp = P_PRESET.matcher(json);
            if (mp.find()) preset = normalizePreset(mp.group(1));
            ClusterLayoutConfig cfg = forPreset(preset);
            Matcher mw = P_WIDGET.matcher(json);
            while (mw.find()) {
                ClusterWidgetId id = ClusterWidgetId.fromKey(mw.group(1));
                if (id == null) continue;
                String body = mw.group(2);
                WidgetRect def = cfg.get(id);
                if (def == null) def = new WidgetRect(0, 0, 100, 100);
                int x = parseIntField(body, "x", def.x);
                int y = parseIntField(body, "y", def.y);
                int w = parseIntField(body, "w", def.w);
                int h = parseIntField(body, "h", def.h);
                float sc = parseFloatField(body, "scale", def.scale);
                float al = parseFloatField(body, "alpha", def.alpha);
                boolean vis = parseBoolField(body, "visible", def.visible);
                cfg.set(id, new WidgetRect(x, y, w, h, sc, al, vis));
            }
            return cfg;
        } catch (Throwable ignored) {
            return forPreset(PRESET_HORIZON_PRO);
        }
    }

    private static int parseIntField(String body, String key, int def) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(-?\\d+)").matcher(body);
        return m.find() ? Integer.parseInt(m.group(1)) : def;
    }

    private static float parseFloatField(String body, String key, float def) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").matcher(body);
        return m.find() ? Float.parseFloat(m.group(1)) : def;
    }

    private static boolean parseBoolField(String body, String key, boolean def) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(true|false)").matcher(body);
        return m.find() ? Boolean.parseBoolean(m.group(1)) : def;
    }
}
