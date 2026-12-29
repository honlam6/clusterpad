package com.clusterpad;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java 12-widget layout configuration with 4 distinct flagship modern cockpit presets:
 *  1. horizon_pro   (星际视界 — Borderless 3D EV wide-stage, NIO/SU7/Li Auto inspired)
 *  2. taycan_chrono (泰坎双环 — Precision 60-tick twin optical dials, Taycan inspired)
 *  3. aurora_wing   (极光翼境 — Symmetric luminous aerodynamic wings + center hero speed)
 *  4. vinyl_stage   (黑胶剧场 — Immersive vinyl record & cinema lyric stage)
 * All 12 widgets remain individually movable, resizable, scalable, and toggleable.
 */
public final class ClusterLayoutConfig {
    public static final String PRESET_HORIZON_PRO       = "horizon_pro";
    public static final String PRESET_TAYCAN_CHRONO     = "taycan_chrono";
    public static final String PRESET_AURORA_WING       = "aurora_wing";
    public static final String PRESET_VINYL_STAGE       = "vinyl_stage";

    // Backward-compatible aliases
    public static final String PRESET_STARLIGHT_MINIMAL = PRESET_HORIZON_PRO;
    public static final String PRESET_AERO_DUAL_ARC     = PRESET_TAYCAN_CHRONO;

    private String presetId;
    private final EnumMap<ClusterWidgetId, WidgetRect> rects = new EnumMap<>(ClusterWidgetId.class);

    private ClusterLayoutConfig(String presetId) {
        this.presetId = presetId;
    }

    public String getPresetId() { return presetId; }
    public boolean isDualArc() { return PRESET_TAYCAN_CHRONO.equals(presetId); }
    public boolean isAuroraWing() { return PRESET_AURORA_WING.equals(presetId); }
    public boolean isVinylStage() { return PRESET_VINYL_STAGE.equals(presetId); }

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

    public static ClusterLayoutConfig forPreset(String presetId) {
        if (PRESET_TAYCAN_CHRONO.equals(presetId) || "aero_dual_arc".equals(presetId)) {
            return buildTaycanChrono();
        }
        if (PRESET_AURORA_WING.equals(presetId)) {
            return buildAuroraWing();
        }
        if (PRESET_VINYL_STAGE.equals(presetId)) {
            return buildVinylStage();
        }
        return buildHorizonPro();
    }

    /** Preset 1: Horizon Pro — Open borderless 3D EV horizon cockpit (0 overlaps). */
    private static ClusterLayoutConfig buildHorizonPro() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_HORIZON_PRO);
        c.set(ClusterWidgetId.BG_PIP_LAYER,   new WidgetRect(0, 0, 1280, 480));
        c.set(ClusterWidgetId.TELLTALE_BAR,   new WidgetRect(28, 12, 980, 36));
        c.set(ClusterWidgetId.STATUS_BAR,     new WidgetRect(1024, 12, 228, 36));

        // Left: Borderless sculptural Speed + Power ribbon + Battery/Range
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(28, 66, 336, 174));
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(28, 254, 336, 86));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(28, 354, 336, 108));

        // Center: Open 3D road & hero car stage + floating gear/traffic + sleek nav
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(388, 66, 260, 40));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(664, 66, 228, 40));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(388, 118, 504, 106));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(388, 236, 504, 226));

        // Right: Floating atmospheric lyrics + Trip/TPMS
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(916, 66, 336, 194));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(916, 274, 336, 188));
        return c;
    }

    /** Preset 2: Taycan Chrono — Precision twin 60-tick optical dials + center stage (0 overlaps). */
    private static ClusterLayoutConfig buildTaycanChrono() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_TAYCAN_CHRONO);
        c.set(ClusterWidgetId.BG_PIP_LAYER,   new WidgetRect(0, 0, 1280, 480));
        c.set(ClusterWidgetId.TELLTALE_BAR,   new WidgetRect(28, 10, 980, 34));
        c.set(ClusterWidgetId.STATUS_BAR,     new WidgetRect(1024, 10, 228, 34));

        // Left Precision Power/Regen Chrono Dial
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(20, 56, 368, 310));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(28, 374, 352, 92));

        // Center Stage
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(408, 56, 244, 38));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(664, 56, 208, 38));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(408, 104, 464, 98));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(408, 212, 464, 156));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(408, 378, 464, 88));

        // Right Precision Speed Chrono Dial
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(892, 56, 368, 310));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(900, 374, 352, 92));
        return c;
    }

    /** Preset 3: Aurora Wing — Symmetric aerodynamic light-wings + center hero speed (0 overlaps). */
    private static ClusterLayoutConfig buildAuroraWing() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_AURORA_WING);
        c.set(ClusterWidgetId.BG_PIP_LAYER,   new WidgetRect(0, 0, 1280, 480));
        c.set(ClusterWidgetId.TELLTALE_BAR,   new WidgetRect(28, 10, 980, 34));
        c.set(ClusterWidgetId.STATUS_BAR,     new WidgetRect(1024, 10, 228, 34));

        // Left Wing: Power + Battery + Trip
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(24, 58, 356, 178));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(24, 248, 356, 100));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(24, 360, 356, 104));

        // Center Hero: Giant Centered Speed + Gear/Traffic + Hero Car
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(404, 54, 472, 160));
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(404, 224, 244, 38));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(660, 224, 216, 38));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(404, 272, 472, 192));

        // Right Wing: Nav + Media
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(900, 58, 356, 184));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(900, 256, 356, 208));
        return c;
    }

    /** Preset 4: Vinyl Stage — Immersive vinyl record + cinema lyrics + right telemetry column (0 overlaps). */
    private static ClusterLayoutConfig buildVinylStage() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_VINYL_STAGE);
        c.set(ClusterWidgetId.BG_PIP_LAYER,   new WidgetRect(0, 0, 1280, 480));
        c.set(ClusterWidgetId.TELLTALE_BAR,   new WidgetRect(28, 10, 980, 34));
        c.set(ClusterWidgetId.STATUS_BAR,     new WidgetRect(1024, 10, 228, 34));

        // Left Wide Vinyl & Cinema Lyric Stage
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(28, 60, 540, 290));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(28, 362, 540, 102));

        // Center Compact Car & Status
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(588, 60, 288, 40));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(588, 112, 288, 40));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(588, 164, 288, 186));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(588, 362, 288, 102));

        // Right Sculptural Speed + Power + Battery
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(896, 60, 356, 184));
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(896, 256, 356, 94));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(896, 362, 356, 102));
        return c;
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
            if (mp.find()) preset = mp.group(1);
            ClusterLayoutConfig cfg = forPreset(preset);
            Matcher mw = P_WIDGET.matcher(json);
            while (mw.find()) {
                ClusterWidgetId id = ClusterWidgetId.fromKey(mw.group(1));
                if (id == null) continue;
                String body = mw.group(2);
                WidgetRect def = cfg.get(id);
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
