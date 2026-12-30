package com.clusterpad;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Registry of all 8 ClusterPad v6.0 styles with full legacy-alias compatibility.
 * Head-unit UI and phone console both enumerate this registry (no hard-coded style lists).
 */
public final class ClusterStyleRegistry {
    private static final Map<String, ClusterStyle> BY_ID = new LinkedHashMap<>();
    private static final Map<String, String> ALIASES = new LinkedHashMap<>();
    private static final List<ClusterStyle> ALL = new ArrayList<>();

    static {
        register(new StyleHorizonPro());
        register(new StyleTaycanChrono());
        register(new StyleAuroraWing());
        register(new StyleVinylStage());
        register(new StyleCyberTrack());
        register(new StyleMinimalistZen());
        register(new StyleAeroHud());
        register(new StyleRetroPixel());
        alias("starlight", ClusterLayoutConfig.PRESET_HORIZON_PRO);
        alias("starlight_minimal", ClusterLayoutConfig.PRESET_HORIZON_PRO);
        alias("horizon", ClusterLayoutConfig.PRESET_HORIZON_PRO);
        alias("dual_arc", ClusterLayoutConfig.PRESET_TAYCAN_CHRONO);
        alias("aero_dual_arc", ClusterLayoutConfig.PRESET_TAYCAN_CHRONO);
        alias("taycan", ClusterLayoutConfig.PRESET_TAYCAN_CHRONO);
        alias("aurora", ClusterLayoutConfig.PRESET_AURORA_WING);
        alias("vinyl", ClusterLayoutConfig.PRESET_VINYL_STAGE);
        alias("cyber", ClusterLayoutConfig.PRESET_CYBER_TRACK);
        alias("zen", ClusterLayoutConfig.PRESET_MINIMALIST_ZEN);
        alias("minimalist", ClusterLayoutConfig.PRESET_MINIMALIST_ZEN);
        alias("hud", ClusterLayoutConfig.PRESET_AERO_HUD);
        alias("retro", ClusterLayoutConfig.PRESET_RETRO_PIXEL);
    }

    private ClusterStyleRegistry() {}

    private static void register(ClusterStyle s) {
        BY_ID.put(s.id(), s);
        ALL.add(s);
    }

    private static void alias(String a, String canonical) {
        ALIASES.put(a, canonical);
    }

    public static List<ClusterStyle> all() {
        return ALL;
    }

    public static int size() {
        return ALL.size();
    }

    public static ClusterStyle byIndex(int idx) {
        return ALL.get(Math.max(0, Math.min(ALL.size() - 1, idx)));
    }

    public static String canonicalId(String raw) {
        if (raw == null) return ClusterLayoutConfig.PRESET_HORIZON_PRO;
        String p = raw.trim().toLowerCase(Locale.ROOT);
        if (BY_ID.containsKey(p)) return p;
        String a = ALIASES.get(p);
        if (a != null) return a;
        return ClusterLayoutConfig.PRESET_HORIZON_PRO;
    }

    public static ClusterStyle get(String id) {
        ClusterStyle s = BY_ID.get(canonicalId(id));
        return s != null ? s : BY_ID.get(ClusterLayoutConfig.PRESET_HORIZON_PRO);
    }

    public static boolean exists(String id) {
        if (id == null) return false;
        String p = id.trim().toLowerCase(Locale.ROOT);
        return BY_ID.containsKey(p) || ALIASES.containsKey(p);
    }
}
