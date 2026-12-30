package com.clusterpad;

import java.util.Locale;

/** Style 7: Aero HUD — 战机平显 (vertical ruler tapes, tactical center viewport, amber in SPORT). */
public final class StyleAeroHud implements ClusterStyle {
    private static final float[] PIP_SAFE = { 408f, 114f, 464f, 218f };
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();
    private final ClusterPath path = new ClusterPath();

    @Override public String id() { return ClusterLayoutConfig.PRESET_AERO_HUD; }
    @Override public String displayName() { return "战机平显"; }
    @Override public String subtitle() { return "垂直滚动标尺 · 战术视窗 · 硬核方盒子"; }
    @Override public String badge() { return "硬核 HUD"; }
    @Override public int cardAccent(boolean night) { return night ? 0xFF22D3EE : 0xFF0891B2; }
    @Override public ClusterLayoutConfig defaultLayout() { return ClusterLayoutConfig.forPreset(id()); }
    @Override public ClusterPalette palette(boolean night) { return ClusterPalette.forStyle(id(), night); }

    @Override public ClusterPalette paletteFor(ClusterSceneState st, boolean night) {
        ClusterPalette p = palette(night);
        if (st != null && st.signals != null && st.signals.driveMode == 3) {
            return p.withAccent(0xFFF59E0B, p.regen);
        }
        if (st != null && st.signals != null && st.signals.driveMode == 2) {
            return p.withAccent(0xFF10B981, p.regen);
        }
        return p;
    }

    @Override public void drawDecor(RenderCtx ctx) {
        VehicleSignals sig = ctx.st.signals;
        // Right vertical speed ruler (x=1172..1256, y=72..444) — left ruler is the POWER_GAUGE widget
        boolean over = ctx.st.navSpeedLimit > 0 && sig.speedKmh > ctx.st.navSpeedLimit;
        drawRuler(ctx, 1172f, 72f, 84f, 372f, 0f, 140f, sig.speedKmh, 20f,
                over ? ctx.pal.danger : ctx.pal.accent, "SPD", true);
        ctx.common.hairline(ctx.c, 24f, 1256f, 49f, ctx.pal.isNight);
    }

    @Override public void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r) {
        switch (id) {
            case TELLTALE_BAR:   ctx.common.telltale(ctx, r); break;
            case STATUS_BAR:     ctx.common.statusBar(ctx, r); break;
            case POWER_GAUGE:    drawPowerRuler(ctx, r); break;
            case SPEED_CLUSTER:  drawTacticalSpeed(ctx, r); break;
            case BATTERY_RANGE:  drawEnergyColumn(ctx, r); break;
            case GEAR_STRIP:     ctx.common.gearStrip(ctx, r); break;
            case TRAFFIC_LIMIT:  ctx.common.trafficLimit(ctx, r); break;
            case CAR_STAGE:      ctx.common.carStage.draw(ctx, r, ClusterPalette.withAlpha(ctx.pal.accent, ctx.pal.isNight ? 0.30f : 0.22f), true); break;
            case NAV_CARD:       ctx.common.navCard(ctx, r, false); break;
            case TRIP_TPMS_CARD: ctx.common.tripTpmsCard(ctx, r); break;
            case MEDIA_LYRIC:    ctx.common.media.lyricCard(ctx, r); break;
            default: break;
        }
    }

    private void drawPowerRuler(RenderCtx ctx, WidgetRect r) {
        VehicleSignals sig = ctx.st.signals;
        int col = sig.powerKw < -0.2f ? ctx.pal.regen : (sig.driveMode == 0 ? ctx.pal.accent : sig.driveModeColor(ctx.pal));
        drawRuler(ctx, r.x, r.y, r.w, r.h, -30f, 90f, sig.powerKw, 30f, col, "PWR", false);
    }

    /**
     * Vertical rolling scale with triangular pointer pill.
     * @param ticksRight true = ticks drawn on the right edge, labels on the left (decor ruler);
     *                   false = ticks on the left edge, labels on the right (POWER_GAUGE widget).
     */
    private void drawRuler(RenderCtx ctx, float x, float y, float w, float h,
                           float min, float max, float value, float majorStep,
                           int accent, String tag, boolean ticksRight) {
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        // Tag sits in the top margin (y=62) while the tick band starts at y=80 — zero overlap.
        float yTop = 80f, yBot = 436f;
        c.drawText(tag, x + w * 0.5f, 62f,
                ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_CENTER));
        c.drawLine(x + w * 0.5f, yTop, x + w * 0.5f, yBot, stroke.stroke(pal.trackBg, 2f));

        float tickX0, tickX1, labelX;
        int labelAlign;
        if (ticksRight) {
            tickX0 = x + w - 20f; tickX1 = x + w - 2f; labelX = x + w - 24f; labelAlign = ClusterPaint.ALIGN_RIGHT;
        } else {
            tickX0 = x + 2f; tickX1 = x + 20f; labelX = x + 24f; labelAlign = ClusterPaint.ALIGN_LEFT;
        }
        int steps = Math.round((max - min) / (majorStep / 2f));
        for (int i = 0; i <= steps; i++) {
            float v = min + i * (majorStep / 2f);
            float py = yBot - (v - min) / (max - min) * (yBot - yTop);
            boolean major = Math.abs(v % majorStep) < 0.01f || Math.abs(Math.abs(v % majorStep) - majorStep) < 0.01f;
            int tc = major ? (pal.isNight ? 0x66FFFFFF : 0x660F172A) : (pal.isNight ? 0x2CFFFFFF : 0x2C0F172A);
            c.drawLine(tickX0, py, tickX1, py, stroke.stroke(tc, major ? 2.4f : 1.8f));
            if (major) {
                c.drawText(String.valueOf(Math.round(v)), labelX, py + 5.2f,
                        ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_DIGIT, labelAlign));
            }
        }
        float clamped = Math.max(min, Math.min(max, value));
        float vy = yBot - (clamped - min) / (max - min) * (yBot - yTop);
        // Pointer pill + value readout
        c.drawRoundRect(x + 2f, vy - 12f, x + w - 2f, vy + 12f, 12f, 12f,
                fill.fill(ClusterPalette.withAlpha(accent, 0.88f)));
        String val = Math.abs(value) >= 100 ? String.valueOf(Math.round(value)) : String.format(Locale.US, "%.0f", value);
        c.drawText(val, x + w * 0.5f, vy + 5.4f,
                ctx.common.t(16f, 0xFFFFFFFF, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
        if (ticksRight) {
            path.reset();
            path.moveTo(x + 2f, vy);
            path.lineTo(x - 8f, vy - 8f);
            path.lineTo(x - 8f, vy + 8f);
            path.close();
            c.drawPath(path, fill.fill(accent));
        } else {
            path.reset();
            path.moveTo(x + w - 2f, vy);
            path.lineTo(x + w + 8f, vy - 8f);
            path.lineTo(x + w + 8f, vy + 8f);
            path.close();
            c.drawPath(path, fill.fill(accent));
        }
    }

    private void drawTacticalSpeed(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        VehicleSignals sig = st.signals;
        ClusterPalette pal = ctx.pal;
        boolean over = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        ctx.common.glass(ctx, r, 16f);
        // Tactical corner brackets
        ClusterPaint bp = stroke.stroke(ClusterPalette.withAlpha(pal.accent, 0.85f), 2.6f);
        float l = r.x + 8f, t = r.y + 8f, rr = r.x + r.w - 8f, b = r.y + r.h - 8f, arm = 18f;
        c.drawLine(l, t, l + arm, t, bp); c.drawLine(l, t, l, t + arm, bp);
        c.drawLine(rr - arm, t, rr, t, bp); c.drawLine(rr, t, rr, t + arm, bp);
        c.drawLine(l, b, l + arm, b, bp); c.drawLine(l, b - arm, l, b, bp);
        c.drawLine(rr - arm, b, rr, b, bp); c.drawLine(rr, b - arm, rr, b, bp);
        c.drawText("SPD", r.x + 18f, r.y + 30f, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT));
        float size = ClusterTypography.speedSize(r, 0.62f);
        ClusterPaint p = ctx.common.t(size, over ? pal.danger : pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER);
        if (ctx.common.hasWallpaper(ctx)) p.shadow(12f, 0f, 3f, 0xCC000000);
        c.drawText(String.valueOf(sig.speedKmh), r.x + r.w * 0.5f, r.y + r.h * 0.70f, p);
        p.noShadow();
        c.drawText("km/h", r.x + r.w - 16f, r.y + r.h - 14f,
                ctx.common.t(17f, pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT));
    }

    private void drawEnergyColumn(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, 18f);
        float bx = r.x + 14f, bw = r.w - 28f;
        c.drawText("能量 / 续航", bx, r.y + 27f, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        int socCol = sig.charging ? pal.regen : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));
        c.drawText(sig.rangeKm + " km", bx, r.y + 68f, ctx.common.t(34f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.socPct + "%", bx + bw, r.y + 66f, ctx.common.t(26f, socCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        float by = r.y + 84f, bh = 10f;
        c.drawRoundRect(bx, by, bx + bw, by + bh, 5f, 5f, fill.fill(pal.trackBg));
        float frac = Math.max(0f, Math.min(1f, sig.socPct / 100f));
        if (frac > 0.01f) {
            c.drawRoundRect(bx, by, bx + bw * frac, by + bh, 5f, 5f,
                    fill.fillShader(ctx.common.shaders().linear(9960, bx, by, bx + bw, by, pal.regen, pal.accent)));
        }
        float y1 = r.y + 122f, y2 = r.y + 152f, y3 = r.y + 182f;
        c.drawText("电池电压", bx, y1, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.voltageV + " V", bx + bw, y1, ctx.common.t(18f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        c.drawText("放电电流", bx, y2, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.currentA + " A", bx + bw, y2, ctx.common.t(18f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        c.drawText("电机转速", bx, y3, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.motorRpm + " rpm", bx + bw, y3, ctx.common.t(18f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        c.drawText("ODO " + sig.odoKm + " km", bx, r.y + r.h - 8f,
                ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
    }

    @Override public float[] pipSafeRect(ClusterLayoutConfig layout) { return ClusterStyle.carStageOr(layout, PIP_SAFE); }
}
