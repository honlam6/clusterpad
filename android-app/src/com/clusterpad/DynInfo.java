package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.List;

/**
 * Drives the firmware's dynamic spare widgets (ids 15/16) with live driving info:
 * traffic-light countdowns and speed-limit / current-speed. The spare widgets are
 * always addressable by id, so plain text/color/visibility ops suffice — no
 * create handshake needed for the built-in info slots.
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
        trafficAt = SystemClock();
        push(ctx);
    }

    /** limitKmh <= 0 means unknown; speedKmh <= 0 means unknown. */
    public static void updateSpeed(Context ctx, int limitKmh, int speedKmh) {
        if (limitKmh <= 0 && speedKmh <= 0) return;
        StringBuilder sb = new StringBuilder();
        if (limitKmh > 0) sb.append("限").append(limitKmh);
        if (speedKmh > 0) sb.append(sb.length() > 0 ? " · " : "").append(speedKmh).append("km/h");
        String text = sb.toString();
        if (text.equals(limitText)) return;
        limitText = text;
        limitAt = SystemClock();
        push(ctx);
    }

    /** Called from the 10 s watchdog to expire stale info. */
    public static void tick(Context ctx) {
        long now = SystemClock();
        if ((trafficAt > 0 && now - trafficAt > TRAFFIC_TTL_MS && !trafficText.isEmpty())
                || (limitAt > 0 && now - limitAt > LIMIT_TTL_MS && !limitText.isEmpty())) {
            trafficText = "";
            limitText = "";
            trafficAt = 0;
            limitAt = 0;
            hide(ctx);
        }
    }

    private static long SystemClock() {
        return android.os.SystemClock.elapsedRealtime();
    }

    private static synchronized void push(Context ctx) {
        if (!enabled(ctx)) return;
        Protocol.Sender s = sender(ctx);
        if (s == null) return;
        ThemeState.Profile p = profile(ctx);
        java.util.List<byte[]> f = new java.util.ArrayList<>();
        if (!trafficText.isEmpty()) {
            f.add(Protocol.setGeometry(Protocol.ID_DYN1, UiStyle.geometry(ctx, Protocol.ID_DYN1)[0],
                    UiStyle.geometry(ctx, Protocol.ID_DYN1)[1],
                    UiStyle.geometry(ctx, Protocol.ID_DYN1)[2],
                    UiStyle.geometry(ctx, Protocol.ID_DYN1)[3]));
            f.add(Protocol.setStyle(Protocol.ID_DYN1, "font_size", "22"));
            f.add(Protocol.setColor(Protocol.ID_DYN1, p.eta));
            f.add(Protocol.setText(Protocol.ID_DYN1, trafficText));
            f.add(Protocol.setVisible(Protocol.ID_DYN1, true));
        }
        if (!limitText.isEmpty()) {
            boolean over = limitText.contains("限") && isOverSpeed(limitText);
            f.add(Protocol.setGeometry(Protocol.ID_DYN2, UiStyle.geometry(ctx, Protocol.ID_DYN2)[0],
                    UiStyle.geometry(ctx, Protocol.ID_DYN2)[1],
                    UiStyle.geometry(ctx, Protocol.ID_DYN2)[2],
                    UiStyle.geometry(ctx, Protocol.ID_DYN2)[3]));
            f.add(Protocol.setStyle(Protocol.ID_DYN2, "font_size", "24"));
            f.add(Protocol.setColor(Protocol.ID_DYN2, over ? "#FF6B6B" : p.eta));
            f.add(Protocol.setText(Protocol.ID_DYN2, limitText));
            f.add(Protocol.setVisible(Protocol.ID_DYN2, true));
        }
        s.sendAll(f);
    }

    private static boolean isOverSpeed(String limitText) {
        // "限80 · 96km/h" -> over when speed exceeds the limit by more than 5
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("限(\\d+)\\s*·\\s*(\\d+)").matcher(limitText);
            if (m.find()) return Integer.parseInt(m.group(2)) > Integer.parseInt(m.group(1)) + 5;
        } catch (Exception ignored) {}
        return false;
    }

    private static void hide(Context ctx) {
        Protocol.Sender s = sender(ctx);
        if (s == null) return;
        s.send(Protocol.setVisible(Protocol.ID_DYN1, false));
        s.send(Protocol.setVisible(Protocol.ID_DYN2, false));
    }
}
