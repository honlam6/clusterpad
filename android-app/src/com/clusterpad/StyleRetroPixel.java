package com.clusterpad;

import java.util.Locale;

/** Style 8: Retro Pixel — 复古电玩 (7-segment vector speed, 20-segment LED bar, synthwave grid). */
public final class StyleRetroPixel implements ClusterStyle {
    private static final float[] PIP_SAFE = { 412f, 214f, 456f, 246f };
    // bit0=a top, bit1=b upper-right, bit2=c lower-right, bit3=d bottom, bit4=e lower-left, bit5=f upper-left, bit6=g middle
    private static final int[] SEG_MASK = {
            0x3F, 0x06, 0x5B, 0x4F, 0x66, 0x6D, 0x7D, 0x07, 0x7F, 0x6F
    };
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();
    private final ClusterPath path = new ClusterPath();

    @Override public String id() { return ClusterLayoutConfig.PRESET_RETRO_PIXEL; }
    @Override public String displayName() { return "复古电玩"; }
    @Override public String subtitle() { return "七段数码管车速 · 合成波网格 · 赛博方盒"; }
    @Override public String badge() { return "潮玩个性"; }
    @Override public int cardAccent(boolean night) { return night ? 0xFFFF3EA5 : 0xFFDB2777; }
    @Override public ClusterLayoutConfig defaultLayout() { return ClusterLayoutConfig.forPreset(id()); }
    @Override public ClusterPalette palette(boolean night) { return ClusterPalette.forStyle(id(), night); }

    @Override public void drawDecor(RenderCtx ctx) {
        ctx.common.hairline(ctx.c, 28f, 1252f, 49f, ctx.pal.isNight);
    }

    @Override public void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r) {
        switch (id) {
            case TELLTALE_BAR:   ctx.common.telltale(ctx, r); break;
            case STATUS_BAR:     ctx.common.statusBar(ctx, r); break;
            case SPEED_CLUSTER:  drawSevenSegSpeed(ctx, r); break;
            case POWER_GAUGE:    drawLedBar(ctx, r); break;
            case BATTERY_RANGE:  drawBlockBattery(ctx, r); break;
            case GEAR_STRIP:     drawPixelGear(ctx, r); break;
            case TRAFFIC_LIMIT:  ctx.common.trafficLimit(ctx, r); break;
            case NAV_CARD:       ctx.common.navCard(ctx, r, false); break;
            case CAR_STAGE:      drawSynthwaveStage(ctx, r); break;
            case MEDIA_LYRIC:    ctx.common.media.lyricCard(ctx, r); break;
            case TRIP_TPMS_CARD: ctx.common.tripTpmsCard(ctx, r); break;
            default: break;
        }
    }

    private void drawSevenSegSpeed(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        VehicleSignals sig = st.signals;
        ClusterPalette pal = ctx.pal;
        boolean over = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        int litCol = over ? pal.danger : pal.accent;
        int offCol = pal.isNight ? 0x24FFFFFF : 0x1E0F172A;

        int speed = Math.max(0, Math.min(999, sig.speedKmh));
        float digitH = Math.min(112f, r.h * 0.74f);
        float digitW = digitH * 0.52f;
        float gap = 14f;
        float totalW = digitW * 3 + gap * 2;
        float sx = r.x + Math.max(0f, (r.w - totalW) * 0.5f - 6f);
        float sy = r.y + Math.max(6f, (r.h - digitH) * 0.46f);

        for (int i = 0; i < 3; i++) {
            int d = (speed / (i == 0 ? 100 : (i == 1 ? 10 : 1))) % 10;
            int mask = SEG_MASK[d];
            boolean leading = (i == 0 && speed < 100) || (i == 1 && speed < 10);
            drawDigit(c, sx + i * (digitW + gap), sy, digitW, digitH, mask,
                    leading ? offCol : litCol, offCol, !leading);
        }
        c.drawText("km/h", r.x + r.w - 6f, r.y + r.h - 8f,
                ctx.common.t(18f, over ? pal.danger : pal.textSecondary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        c.drawText("SPEED", r.x + 4f, r.y + 20f,
                ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT));
    }

    private void drawDigit(ClusterCanvas c, float x, float y, float w, float h, int mask,
                           int litCol, int offCol, boolean litEnabled) {
        float t = Math.max(8f, w * 0.21f);
        float half = h * 0.5f;
        // Horizontal segments: a(0), g(6), d(3)
        drawSeg(c, x + t * 0.6f, y, x + w - t * 0.6f, y + t, (mask & 1) != 0 && litEnabled, litCol, offCol, true);
        drawSeg(c, x + t * 0.6f, y + half - t * 0.5f, x + w - t * 0.6f, y + half + t * 0.5f, (mask & 0x40) != 0 && litEnabled, litCol, offCol, true);
        drawSeg(c, x + t * 0.6f, y + h - t, x + w - t * 0.6f, y + h, (mask & 8) != 0 && litEnabled, litCol, offCol, true);
        // Vertical segments: f(5) upper-left, b(1) upper-right, e(4) lower-left, c(2) lower-right
        drawSeg(c, x, y + t * 0.7f, x + t, y + half - t * 0.35f, (mask & 0x20) != 0 && litEnabled, litCol, offCol, false);
        drawSeg(c, x + w - t, y + t * 0.7f, x + w, y + half - t * 0.35f, (mask & 2) != 0 && litEnabled, litCol, offCol, false);
        drawSeg(c, x, y + half + t * 0.35f, x + t, y + h - t * 0.7f, (mask & 0x10) != 0 && litEnabled, litCol, offCol, false);
        drawSeg(c, x + w - t, y + half + t * 0.35f, x + w, y + h - t * 0.7f, (mask & 4) != 0 && litEnabled, litCol, offCol, false);
    }

    private void drawSeg(ClusterCanvas c, float l, float t, float r, float b, boolean lit,
                         int litCol, int offCol, boolean horizontal) {
        if (lit) {
            // Neon glow halo + crisp core
            float g = 3f;
            c.drawRoundRect(l - g, t - g, r + g, b + g, (b - t) * 0.5f + g, (b - t) * 0.5f + g,
                    fill.fill(ClusterPalette.withAlpha(litCol, 0.24f)));
            c.drawRoundRect(l, t, r, b, (b - t) * 0.5f, (b - t) * 0.5f, fill.fill(litCol));
            if (horizontal) {
                c.drawRoundRect(l + 3f, t + 2f, r - 3f, t + Math.max(3f, (b - t) * 0.36f),
                        (b - t) * 0.18f, (b - t) * 0.18f, fill.fill(0x55FFFFFF));
            }
        } else {
            c.drawRoundRect(l, t, r, b, (b - t) * 0.5f, (b - t) * 0.5f, fill.fill(offCol));
        }
    }

    private void drawLedBar(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, 16f);
        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        c.drawText(sig.powerKw < -0.2f ? "能量回收" : "输出功率", r.x + 14f, r.y + 25f,
                ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.powerValid ? String.format(Locale.US, "%+.1f kW", sig.powerKw) : "-- kW",
                r.x + r.w - 14f, r.y + 25f, ctx.common.t(18f, pCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        int segs = 20;
        float bx = r.x + 14f, bw = r.w - 28f, by = r.y + 40f, bh = 36f;
        float gap = 3f, sw = (bw - (segs - 1) * gap) / segs;
        int lit;
        if (sig.powerKw < -0.2f) lit = Math.round(segs * Math.min(1f, -sig.powerKw / 30f));
        else lit = Math.round(segs * Math.max(0f, Math.min(1f, sig.powerKw / 90f)));
        for (int i = 0; i < segs; i++) {
            float sx = bx + i * (sw + gap);
            int col;
            if (i < lit) {
                if (sig.powerKw < -0.2f) col = pal.regen;
                else if (i < 8) col = pal.regen;
                else if (i < 14) col = pal.accent;
                else if (i < 18) col = pal.warn;
                else col = pal.danger;
            } else {
                col = pal.isNight ? 0x1EFFFFFF : 0x160F172A;
            }
            c.drawRoundRect(sx, by, sx + sw, by + bh, 3f, 3f, fill.fill(col));
        }
    }

    private void drawBlockBattery(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, 16f);
        float bx = r.x + 14f, bw = r.w - 28f;
        int socCol = sig.charging ? pal.regen : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));
        c.drawText(sig.rangeKm + " km", bx, r.y + 32f, ctx.common.t(28f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.socPct + "%", bx + bw, r.y + 32f, ctx.common.t(24f, socCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        // Pixel battery frame with 10 cell blocks
        float barY = r.y + 44f, barH = 26f, nubW = 6f;
        c.drawRoundRect(bx, barY, bx + bw - nubW - 2f, barY + barH, 6f, 6f, stroke.stroke(pal.textMuted, 2.4f));
        c.drawRect(bx + bw - nubW, barY + 6f, bx + bw, barY + barH - 6f, fill.fill(pal.textMuted));
        int cells = 10;
        float pad = 5f, innerW = (bw - nubW - 2f) - pad * 2f;
        float cgap = 3f, cw = (innerW - (cells - 1) * cgap) / cells;
        int lit = Math.round(cells * Math.max(0f, Math.min(1f, sig.socPct / 100f)));
        for (int i = 0; i < cells; i++) {
            float cx = bx + pad + i * (cw + cgap);
            int col = i < lit ? (i < 2 ? pal.danger : (i < 4 ? pal.warn : socCol)) : (pal.isNight ? 0x22FFFFFF : 0x160F172A);
            c.drawRoundRect(cx, barY + pad, cx + cw, barY + barH - pad, 2f, 2f, fill.fill(col));
        }
        c.drawText("电量", bx, r.y + r.h - 10f, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        c.drawText("ODO " + sig.odoKm + " km", bx + bw, r.y + r.h - 10f,
                ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT));
    }

    private void drawPixelGear(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, 10f);
        char[] gears = { 'P', 'R', 'N', 'D' };
        float cy = r.y + r.h * 0.5f;
        float x = r.x + 10f;
        for (int i = 0; i < 4; i++) {
            boolean act = sig.gear == gears[i];
            float bx = x + i * 34f;
            if (act) {
                c.drawRoundRect(bx, cy - 13f, bx + 26f, cy + 13f, 5f, 5f,
                        fill.fill(gears[i] == 'R' ? pal.danger : pal.accent));
                c.drawText(String.valueOf(gears[i]), bx + 13f, cy + 6f,
                        ctx.common.t(17f, 0xFFFFFFFF, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            } else {
                c.drawRoundRect(bx, cy - 13f, bx + 26f, cy + 13f, 5f, 5f, stroke.stroke(pal.textMuted, 1.8f));
                c.drawText(String.valueOf(gears[i]), bx + 13f, cy + 5.6f,
                        ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            }
        }
        c.drawText(sig.driveModeLabel(), r.x + r.w - 12f, cy + 5.4f,
                ctx.common.t(15f, sig.driveModeColor(pal), ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_RIGHT));
    }

    private void drawSynthwaveStage(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        float horizon = r.y + r.h * 0.34f;
        // Sky gradient
        ClusterShader sky = ctx.common.shaders().linear(9970, r.x, r.y, r.x, horizon,
                pal.isNight ? 0xFF1A0B33 : 0xFFF3E8FF, pal.isNight ? 0xFF2B1055 : 0xFFE9D5FF);
        c.drawRoundRect(r.x, r.y, r.x + r.w, horizon, 14f, 14f, fill.fillShader(sky));
        // Synthwave sun
        float sunR = Math.min(r.w * 0.20f, 48f);
        float sunX = r.x + r.w * 0.5f, sunY = horizon - 6f;
        ClusterShader sun = ctx.common.shaders().linear(9980, sunX, sunY - sunR, sunX, sunY + sunR * 0.4f,
                pal.isNight ? 0xFFFFE066 : 0xFFFDE047, pal.isNight ? 0xFFFF3EA5 : 0xFFEC4899);
        c.save();
        c.clipRect(r.x, r.y, r.x + r.w, horizon);
        c.drawCircle(sunX, sunY, sunR, fill.fillShader(sun));
        c.restore();
        // Perspective grid below horizon
        float bot = r.y + r.h;
        ClusterPaint grid = stroke.stroke(ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.45f : 0.32f), 1.8f);
        for (int i = 1; i <= 7; i++) {
            float t = i / 7f;
            float gy = horizon + (bot - horizon) * t * t;
            c.drawLine(r.x, gy, r.x + r.w, gy, grid);
        }
        for (int i = -6; i <= 6; i++) {
            float bx = r.x + r.w * 0.5f + i * r.w * 0.11f;
            c.drawLine(sunX, horizon, bx, bot, grid);
        }
        // Horizon glow line
        c.drawLine(r.x, horizon, r.x + r.w, horizon, stroke.stroke(pal.accent, 2.4f));
        // Reuse the shared car stage on top of the synthwave grid (road carpet/lane edges already drawn above)
        ctx.common.carStage.draw(ctx, r, 0, false, false);
    }

    @Override public float[] pipSafeRect(ClusterLayoutConfig layout) { return ClusterStyle.carStageOr(layout, PIP_SAFE); }
}
