package com.clusterpad;

import android.content.Context;

import java.util.List;

/**
 * Drives the top-right glassmorphic capsule pill (custom_pill_bg + dyn_1 traffic light + dyn_2 speed limit).
 */
public final class DynInfo {
    private DynInfo() {}

    private static final long TRAFFIC_TTL_MS = 30_000;
    private static final long LIMIT_TTL_MS = 15_000;

    private static volatile long trafficAt, limitAt;
    private static volatile String trafficText = "", limitText = "";

    private static Protocol.Sender sender(Context ctx) {
        return Protocol.fromPrefs(ctx);
    }

    private static boolean enabled(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getBoolean(ThemeState.KEY_AMAP_NAV, true);
    }

    private static ThemeState.Profile profile(Context ctx) {
        return ThemeState.forName(ThemeState.effectiveTheme(ctx));
    }

    public static void updateTraffic(Context ctx, List<TrafficLights.DirLight> lights) {
        String text = TrafficLights.format(lights);
        if (text.equals(trafficText)) return;
        trafficText = text;
        trafficAt = nowMs();
        push(ctx);
    }

    public static void updateSpeed(Context ctx, int limitKmh, int speedKmh) {
        if (limitKmh <= 0 && speedKmh <= 0) return;
        StringBuilder sb = new StringBuilder();
        if (limitKmh > 0) sb.append("限速 ").append(limitKmh);
        else if (speedKmh > 0) sb.append(speedKmh).append(" km/h");
        String text = sb.toString();
        if (text.equals(limitText)) return;
        limitText = text;
        limitAt = nowMs();
        push(ctx);
    }

    public static void tick(Context ctx) {
        long now = nowMs();
        boolean expT = trafficAt > 0 && now - trafficAt > TRAFFIC_TTL_MS && !trafficText.isEmpty();
        boolean expL = limitAt > 0 && now - limitAt > LIMIT_TTL_MS && !limitText.isEmpty();
        if (expT) { trafficText = ""; trafficAt = 0; }
        if (expL) { limitText = ""; limitAt = 0; }
        if (expT || expL) {
            if (trafficText.isEmpty() && limitText.isEmpty()) hide(ctx);
            else push(ctx);
        }
    }

    private static long nowMs() {
        return android.os.SystemClock.elapsedRealtime();
    }

    private static synchronized void push(Context ctx) {
        if (!enabled(ctx)) return;
        Protocol.Sender s = sender(ctx);
        if (s == null) return;
        ThemeState.Profile p = profile(ctx);
        java.util.List<byte[]> f = new java.util.ArrayList<>();
        boolean any = !trafficText.isEmpty() || !limitText.isEmpty();
        if (ReverseChannel.get().supportsV3()) {
            f.add(Protocol.setImage(Protocol.ID_PILL_BG, p.pillBg));
            f.add(Protocol.setVisible(Protocol.ID_PILL_BG, any));
        }
        if (!trafficText.isEmpty()) {
            boolean red = trafficText.contains("红");
            f.add(Protocol.setStyle(Protocol.ID_DYN1, "font_size", "18"));
            f.add(Protocol.setColor(Protocol.ID_DYN1, red ? "#FF6B6B" : p.trafficOk));
            f.add(Protocol.setText(Protocol.ID_DYN1, trafficText));
            f.add(Protocol.setVisible(Protocol.ID_DYN1, true));
        } else {
            f.add(Protocol.setVisible(Protocol.ID_DYN1, false));
        }
        if (!limitText.isEmpty()) {
            boolean over = isOverSpeed(limitText);
            f.add(Protocol.setStyle(Protocol.ID_DYN2, "font_size", "18"));
            f.add(Protocol.setColor(Protocol.ID_DYN2, over ? "#FF6B6B" : p.speedAccent));
            f.add(Protocol.setText(Protocol.ID_DYN2, limitText));
            f.add(Protocol.setVisible(Protocol.ID_DYN2, true));
        } else {
            f.add(Protocol.setVisible(Protocol.ID_DYN2, false));
        }
        s.sendAll(f);
    }

    private static boolean isOverSpeed(String text) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("限(?:速\\s*)?(\\d+)\\s*·\\s*(\\d+)").matcher(text);
            if (m.find()) return Integer.parseInt(m.group(2)) > Integer.parseInt(m.group(1)) + 5;
        } catch (Exception ignored) {}
        return false;
    }

    private static void hide(Context ctx) {
        Protocol.Sender s = sender(ctx);
        if (s == null) return;
        java.util.List<byte[]> f = new java.util.ArrayList<>(3);
        f.add(Protocol.setVisible(Protocol.ID_DYN1, false));
        f.add(Protocol.setVisible(Protocol.ID_DYN2, false));
        if (ReverseChannel.get().supportsV3()) f.add(Protocol.setVisible(Protocol.ID_PILL_BG, false));
        s.sendAll(f);
    }
}
