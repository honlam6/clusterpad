package com.clusterpad;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java 12-widget layout configuration with 2 original built-in modern presets
 * ("Starlight Minimal" and "Aero Dual-Arc"), zero-dependency JSON serialization,
 * hit-testing, and strict bounds clamping.
 */
public final class ClusterLayoutConfig {
    public static final String PRESET_STARLIGHT_MINIMAL = "starlight_minimal";
    public static final String PRESET_AERO_DUAL_ARC     = "aero_dual_arc";

    private String presetId;
    private final EnumMap<ClusterWidgetId, WidgetRect> rects = new EnumMap<>(ClusterWidgetId.class);

    private ClusterLayoutConfig(String presetId) {
        this.presetId = presetId;
    }

    public String getPresetId() {
        return presetId;
    }

    public boolean isDualArc() {
        return PRESET_AERO_DUAL_ARC.equals(presetId);
    }

    public synchronized WidgetRect get(ClusterWidgetId id) {
        return rects.get(id);
    }

    public synchronized void set(ClusterWidgetId id, WidgetRect r) {
        if (id == null || r == null) return;
        rects.put(id, r.clamped(id));
    }

    public synchronized ClusterLayoutConfig copy() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(presetId);
        c.rects.putAll(this.rects);
        return c;
    }

    /** Returns the topmost visible foreground widget containing (px, py), or null. */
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
        if (PRESET_AERO_DUAL_ARC.equals(presetId)) {
            return buildAeroDualArc();
        }
        return buildStarlightMinimal();
    }

    /** Preset 1: Starlight Minimal — balanced 3-column modern EV digital cockpit (0 overlaps). */
    private static ClusterLayoutConfig buildStarlightMinimal() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_STARLIGHT_MINIMAL);
        c.set(ClusterWidgetId.BG_PIP_LAYER,   new WidgetRect(0, 0, 1280, 480));
        c.set(ClusterWidgetId.TELLTALE_BAR,   new WidgetRect(24, 10, 996, 38));
        c.set(ClusterWidgetId.STATUS_BAR,     new WidgetRect(1036, 10, 220, 38));

        // Left wing (x=24..352)
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(24, 62, 328, 196));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(24, 274, 328, 188));

        // Center stage (x=372..908)
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(372, 62, 276, 42));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(664, 62, 244, 42));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(372, 116, 536, 112));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(372, 240, 536, 222));

        // Right wing (x=928..1256)
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(928, 62, 328, 176));
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(928, 252, 328, 86));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(928, 352, 328, 110));
        return c;
    }

    /** Preset 2: Aero Dual-Arc — symmetric twin performance arc dials + center stage (0 overlaps). */
    private static ClusterLayoutConfig buildAeroDualArc() {
        ClusterLayoutConfig c = new ClusterLayoutConfig(PRESET_AERO_DUAL_ARC);
        c.set(ClusterWidgetId.BG_PIP_LAYER,   new WidgetRect(0, 0, 1280, 480));
        c.set(ClusterWidgetId.TELLTALE_BAR,   new WidgetRect(24, 10, 996, 36));
        c.set(ClusterWidgetId.STATUS_BAR,     new WidgetRect(1036, 10, 220, 36));

        // Left dial pod (x=24..376)
        c.set(ClusterWidgetId.POWER_GAUGE,    new WidgetRect(24, 60, 352, 276));
        c.set(ClusterWidgetId.BATTERY_RANGE,  new WidgetRect(24, 348, 352, 114));

        // Center stage (x=396..884)
        c.set(ClusterWidgetId.GEAR_STRIP,     new WidgetRect(396, 60, 248, 40));
        c.set(ClusterWidgetId.TRAFFIC_LIMIT,  new WidgetRect(656, 60, 228, 40));
        c.set(ClusterWidgetId.NAV_CARD,       new WidgetRect(396, 110, 488, 104));
        c.set(ClusterWidgetId.CAR_STAGE,      new WidgetRect(396, 224, 488, 144));
        c.set(ClusterWidgetId.MEDIA_LYRIC,    new WidgetRect(396, 378, 488, 84));

        // Right dial pod (x=904..1256)
        c.set(ClusterWidgetId.SPEED_CLUSTER,  new WidgetRect(904, 60, 352, 276));
        c.set(ClusterWidgetId.TRIP_TPMS_CARD, new WidgetRect(904, 348, 352, 114));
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
        if (json == null || json.trim().isEmpty()) return forPreset(PRESET_STARLIGHT_MINIMAL);
        try {
            String preset = PRESET_STARLIGHT_MINIMAL;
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
            return forPreset(PRESET_STARLIGHT_MINIMAL);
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
