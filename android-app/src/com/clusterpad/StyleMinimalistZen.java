package com.clusterpad;

/** Style 6: Minimalist Zen — 极简禅意 (right 62% hero nav / casting stage, Tesla/Li inspired). */
public final class StyleMinimalistZen implements ClusterStyle {
    private static final float[] PIP_SAFE = { 468f, 58f, 788f, 404f };
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();

    @Override public String id() { return ClusterLayoutConfig.PRESET_MINIMALIST_ZEN; }
    @Override public String displayName() { return "极简禅意"; }
    @Override public String subtitle() { return "极致留白 · 右侧 62% 超大领航/投屏舞台"; }
    @Override public String badge() { return "长途领航"; }
    @Override public int cardAccent(boolean night) { return night ? 0xFF60A5FA : 0xFF2563EB; }
    @Override public ClusterLayoutConfig defaultLayout() { return ClusterLayoutConfig.forPreset(id()); }
    @Override public ClusterPalette palette(boolean night) { return ClusterPalette.forStyle(id(), night); }

    @Override public void drawDecor(RenderCtx ctx) {
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        ClusterShader div = ctx.common.shaders().linear(9900, 456f, 58f, 456f, 462f,
                0x00FFFFFF, ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.35f : 0.22f));
        c.drawLine(456f, 58f, 456f, 462f, stroke.strokeShader(div, 2f));
        ctx.common.hairline(c, 24f, 1256f, 49f, pal.isNight);
    }

    @Override public void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r) {
        switch (id) {
            case TELLTALE_BAR:   ctx.common.telltale(ctx, r); break;
            case STATUS_BAR:     ctx.common.statusBar(ctx, r); break;
            case SPEED_CLUSTER:  ctx.common.speedHero(ctx, r, true, 0.80f, false); break;
            case GEAR_STRIP:     drawVerticalGear(ctx, r); break;
            case BATTERY_RANGE:  drawCompactBattery(ctx, r); break;
            case CAR_STAGE:      ctx.common.carStage.draw(ctx, r); break;
            case NAV_CARD:       ctx.common.navCard(ctx, r, true); break;
            case TRAFFIC_LIMIT:  ctx.common.trafficLimit(ctx, r); break;
            case MEDIA_LYRIC:    ctx.common.media.lyricCard(ctx, r); break;
            case TRIP_TPMS_CARD: ctx.common.tripTpmsCard(ctx, r); break;
            default: break;
        }
    }

    private void drawVerticalGear(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, 20f);
        char[] gears = { 'P', 'R', 'N', 'D' };
        float cx = r.x + r.w * 0.5f;
        float cellW = 58f, cellH = 32f, gapX = 10f, gapY = 6f;
        float startX = cx - cellW - gapX * 0.5f;
        float startY = r.y + 14f;
        for (int i = 0; i < 4; i++) {
            boolean act = sig.gear == gears[i];
            float x = startX + (i % 2) * (cellW + gapX);
            float y = startY + (i / 2) * (cellH + gapY);
            if (act) {
                c.drawRoundRect(x, y, x + cellW, y + cellH, 10f, 10f,
                        fill.fill(gears[i] == 'R' ? pal.danger : pal.accent));
                c.drawText(String.valueOf(gears[i]), x + cellW * 0.5f, y + 23f,
                        ctx.common.t(22f, 0xFFFFFFFF, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            } else {
                c.drawRoundRect(x, y, x + cellW, y + cellH, 10f, 10f,
                        fill.fill(pal.isNight ? 0x12FFFFFF : 0x0E0F172A));
                c.drawText(String.valueOf(gears[i]), x + cellW * 0.5f, y + 22.5f,
                        ctx.common.t(20f, pal.textMuted, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            }
        }
        String mode = sig.driveModeLabel();
        int mCol = sig.driveModeColor(pal);
        ClusterPaint mp = ctx.common.t(15f, mCol, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_CENTER);
        float tw = c.measureText(mode, mp) + 22f;
        float by = r.y + r.h - 34f;
        c.drawRoundRect(cx - tw * 0.5f, by, cx + tw * 0.5f, by + 24f, 12f, 12f,
                fill.fill(ClusterPalette.withAlpha(mCol, 0.20f)));
        c.drawText(mode, cx, by + 17f, mp);
    }

    private void drawCompactBattery(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, r.h * 0.42f);
        float bx = r.x + 14f, bw = r.w - 28f;
        int socCol = sig.charging ? pal.regen : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));
        c.drawText(sig.rangeKm + " km", bx, r.y + 30f,
                ctx.common.t(26f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.socPct + "%", bx + bw, r.y + 30f,
                ctx.common.t(22f, socCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        float by = r.y + 40f, bh = 10f;
        c.drawRoundRect(bx, by, bx + bw, by + bh, 5f, 5f, fill.fill(pal.trackBg));
        float frac = Math.max(0f, Math.min(1f, sig.socPct / 100f));
        if (frac > 0.01f) {
            c.drawRoundRect(bx, by, bx + bw * frac, by + bh, 5f, 5f,
                    fill.fillShader(ctx.common.shaders().linear(9950, bx, by, bx + bw, by, pal.regen, pal.accent)));
        }
    }

    @Override public float[] pipSafeRect(ClusterLayoutConfig layout) { return PIP_SAFE; }
}
