package com.clusterpad;

import android.content.Context;

import java.util.List;

/**
 * Drives the unified navigation card extras: speed-limit sign (custom_dyn_7 image + dyn_2 number)
 * and traffic-light countdown line (custom_dyn_1), rendered inside the single nav card instead of
 * separate floating capsules.
 */
public final class DynInfo {
    private DynInfo() {}

    private static final long TRAFFIC_TTL_MS = 30_000;
    private static final long LIMIT_TTL_MS = 15_000;

    private static volatile long trafficAt, limitAt;
    private static volatile String trafficText = "", limitText = "";
    private static volatile int limitKmh = 0, curSpeedKmh = -1;

    public static String getTrafficText() { return trafficText; }
    public static int getLimitKmh() { return limitKmh; }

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
        Cpv5Transport.get().markDirty();
        push(ctx);
    }

    public static void updateSpeed(Context ctx, int limitKmh, int speedKmh) {
        // Never show a standalone current-speed capsule; only show the speed-limit badge.
        DynInfo.limitKmh = limitKmh > 0 ? limitKmh : 0;
        DynInfo.curSpeedKmh = speedKmh;
        String text = DynInfo.limitKmh > 0 ? ("限速 " + DynInfo.limitKmh) : "";
        if (text.equals(limitText)) {
            if (text.isEmpty()) return;
            Cpv5Transport.get().markDirty();
            push(ctx); // color may change when speed crosses the limit
            return;
        }
        limitText = text;
        limitAt = text.isEmpty() ? 0 : nowMs();
        Cpv5Transport.get().markDirty();
        push(ctx);
    }

    public static void tick(Context ctx) {
        long now = nowMs();
        boolean expT = trafficAt > 0 && now - trafficAt > TRAFFIC_TTL_MS && !trafficText.isEmpty();
        boolean expL = limitAt > 0 && now - limitAt > LIMIT_TTL_MS && !limitText.isEmpty();
        if (expT) { trafficText = ""; trafficAt = 0; }
        if (expL) { limitText = ""; limitAt = 0; limitKmh = 0; }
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
        boolean v2 = ReverseChannel.get().supportsNavCardV2();
        java.util.List<byte[]> f = new java.util.ArrayList<>();
        boolean any = !trafficText.isEmpty() || !limitText.isEmpty();
        // Old top-right capsule is retired; everything lives inside the nav card now.
        f.add(Protocol.setVisible(Protocol.ID_PILL_BG, false));

        if (!trafficText.isEmpty()) {
            boolean red = trafficText.contains("红");
            boolean green = trafficText.contains("绿");
            int[] dg = UiStyle.geometry(ctx, Protocol.ID_DYN1);
            f.add(Protocol.setGeometry(Protocol.ID_DYN1, dg[0], dg[1], dg[2], dg[3]));
            f.add(Protocol.setStyle(Protocol.ID_DYN1, "font_size", "16"));
            f.add(Protocol.setStyle(Protocol.ID_DYN1, "text_align_h", "left"));
            f.add(Protocol.setStyle(Protocol.ID_DYN1, "bg_color", p.cardBg));
            f.add(Protocol.setStyle(Protocol.ID_DYN1, "border_width", "0"));
            f.add(Protocol.setStyle(Protocol.ID_DYN1, "round_radius", "0"));
            f.add(Protocol.setColor(Protocol.ID_DYN1, red ? "#D93025" : (green ? p.trafficOk : p.speedAccent)));
            f.add(Protocol.setText(Protocol.ID_DYN1, trafficText));
            f.add(Protocol.setVisible(Protocol.ID_DYN1, true));
        } else {
            f.add(Protocol.setVisible(Protocol.ID_DYN1, false));
        }

        if (!limitText.isEmpty()) {
            boolean over = limitKmh > 0 && curSpeedKmh > limitKmh + 5;
            if (v2) {
                int[] g7 = UiStyle.geometry(ctx, Protocol.ID_DYN7);
                int[] g2 = UiStyle.geometry(ctx, Protocol.ID_DYN2);
                f.add(Protocol.setGeometry(Protocol.ID_DYN7, g7[0], g7[1], g7[2], g7[3]));
                f.add(Protocol.setGeometry(Protocol.ID_DYN2, g2[0], g2[1], g2[2], g2[3]));
                f.add(Protocol.setImage(Protocol.ID_DYN7, "NavLimitSign"));
                f.add(Protocol.setVisible(Protocol.ID_DYN7, true));
                f.add(Protocol.setStyle(Protocol.ID_DYN2, "font_name", "Montserrat_Semi_Bold"));
                f.add(Protocol.setStyle(Protocol.ID_DYN2, "font_size", "22"));
                f.add(Protocol.setStyle(Protocol.ID_DYN2, "text_align_h", "center"));
                f.add(Protocol.setColor(Protocol.ID_DYN2, over ? "#D62828" : "#111820"));
                f.add(Protocol.setText(Protocol.ID_DYN2, String.valueOf(limitKmh)));
                f.add(Protocol.setVisible(Protocol.ID_DYN2, true));
            } else {
                f.add(Protocol.setVisible(Protocol.ID_DYN7, false));
                f.add(Protocol.setStyle(Protocol.ID_DYN2, "font_size", "20"));
                f.add(Protocol.setColor(Protocol.ID_DYN2, over ? "#FF6B6B" : p.speedAccent));
                f.add(Protocol.setText(Protocol.ID_DYN2, limitText));
                f.add(Protocol.setVisible(Protocol.ID_DYN2, true));
            }
        } else {
            f.add(Protocol.setVisible(Protocol.ID_DYN2, false));
            f.add(Protocol.setVisible(Protocol.ID_DYN7, false));
        }
        if (!any) {
            f.add(Protocol.setVisible(Protocol.ID_DYN1, false));
            f.add(Protocol.setVisible(Protocol.ID_DYN2, false));
            f.add(Protocol.setVisible(Protocol.ID_DYN7, false));
        }
        s.sendAll(f);
    }

    private static void hide(Context ctx) {
        Protocol.Sender s = sender(ctx);
        if (s == null) return;
        java.util.List<byte[]> f = new java.util.ArrayList<>(4);
        f.add(Protocol.setVisible(Protocol.ID_DYN1, false));
        f.add(Protocol.setVisible(Protocol.ID_DYN2, false));
        f.add(Protocol.setVisible(Protocol.ID_DYN7, false));
        f.add(Protocol.setVisible(Protocol.ID_PILL_BG, false));
        s.sendAll(f);
    }
}
