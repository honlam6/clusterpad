package com.clusterpad;

import java.util.Locale;

/** Style 2: Taycan Chrono — 泰坎双环 (precision 60-tick twin optical dials, Taycan inspired). */
public final class StyleTaycanChrono implements ClusterStyle {
    private static final float[] PIP_SAFE = { 396f, 208f, 488f, 158f };
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();

    @Override public String id() { return ClusterLayoutConfig.PRESET_TAYCAN_CHRONO; }
    @Override public String displayName() { return "泰坎双环"; }
    @Override public String subtitle() { return "60 刻度精密光学双环 · 激光指针"; }
    @Override public String badge() { return "机械精密"; }
    @Override public int cardAccent(boolean night) { return night ? 0xFF7DD3FC : 0xFF0B5CAD; }
    @Override public ClusterLayoutConfig defaultLayout() { return ClusterLayoutConfig.forPreset(id()); }
    @Override public ClusterPalette palette(boolean night) { return ClusterPalette.forStyle(id(), night); }

    @Override public void drawDecor(RenderCtx ctx) {
        ctx.common.hairline(ctx.c, 24f, 1256f, 49f, ctx.pal.isNight);
    }

    @Override public void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r) {
        CommonWidgetDrawers w = ctx.common;
        switch (id) {
            case TELLTALE_BAR:   w.telltale(ctx, r); break;
            case STATUS_BAR:     w.statusBar(ctx, r); break;
            case POWER_GAUGE:    w.dial.chronoPowerDial(ctx, r); break;
            case SPEED_CLUSTER:  w.dial.chronoSpeedDial(ctx, r); break;
            case BATTERY_RANGE:  drawThinBattery(ctx, r); break;
            case GEAR_STRIP:     w.gearStrip(ctx, r); break;
            case TRAFFIC_LIMIT:  w.trafficLimit(ctx, r); break;
            case NAV_CARD:       w.navCard(ctx, r, false); break;
            case CAR_STAGE:      w.carStage.draw(ctx, r); break;
            case MEDIA_LYRIC:    w.media.miniLyric(ctx, r); break;
            case TRIP_TPMS_CARD: w.tripTpmsCard(ctx, r); break;
            default: break;
        }
    }

    /** Slim battery & range strip below the left chrono dial. */
    private void drawThinBattery(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        float bx = r.x + 12f, bw = r.w - 24f;
        int socCol = sig.charging ? pal.regen : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));
        c.drawText(sig.rangeKm + " km", bx, r.y + 26f,
                ctx.common.t(28f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.socPct + "%", bx + bw, r.y + 26f,
                ctx.common.t(24f, socCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        float by = r.y + 38f, bh = 8f;
        c.drawRoundRect(bx, by, bx + bw, by + bh, 4f, 4f, fill.fill(pal.trackBg));
        float frac = Math.max(0f, Math.min(1f, sig.socPct / 100f));
        if (frac > 0.01f) {
            c.drawRoundRect(bx, by, bx + bw * frac, by + bh, 4f, 4f,
                    fill.fillShader(ctx.common.shaders().linear(9600, bx, by, bx + bw, by, pal.regen, pal.accent)));
        }
        String info = sig.charging
                ? String.format(Locale.US, "快充 %.1f kW · 剩 %d 分", Math.abs(sig.powerKw), sig.chargeRemainMin)
                : (sig.voltageV + "V · " + sig.currentA + "A · ODO " + sig.odoKm + " km");
        c.drawText(info, bx, r.y + r.h - 8f,
                ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
    }

    @Override public float[] pipSafeRect(ClusterLayoutConfig layout) { return ClusterStyle.carStageOr(layout, PIP_SAFE); }
}
