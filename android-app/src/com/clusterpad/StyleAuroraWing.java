package com.clusterpad;

/** Style 3: Aurora Wing — 极光翼境 (symmetric wings strictly y=54..148, zero overlap). */
public final class StyleAuroraWing implements ClusterStyle {
    private static final float[] PIP_SAFE = { 396f, 248f, 488f, 216f };
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();

    @Override public String id() { return ClusterLayoutConfig.PRESET_AURORA_WING; }
    @Override public String displayName() { return "极光翼境"; }
    @Override public String subtitle() { return "对称极光羽翼 · 居中王者车速"; }
    @Override public String badge() { return "概念轿跑"; }
    @Override public int cardAccent(boolean night) { return night ? 0xFF2DD4BF : 0xFF0F766E; }
    @Override public ClusterLayoutConfig defaultLayout() { return ClusterLayoutConfig.forPreset(id()); }
    @Override public ClusterPalette palette(boolean night) { return ClusterPalette.forStyle(id(), night); }

    @Override public void drawDecor(RenderCtx ctx) {
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        boolean night = pal.isNight;
        float pFrac = Math.min(1f, Math.abs(sig.powerKw) / 80f);
        int pCol = sig.powerKw < -0.2f ? pal.regen : pal.accent;
        drawWing(ctx, true, pFrac, pCol, night);
        boolean over = ctx.st.navSpeedLimit > 0 && sig.speedKmh > ctx.st.navSpeedLimit;
        drawWing(ctx, false, Math.min(1f, sig.speedKmh / 140f), over ? pal.danger : pal.accent, night);
        ctx.common.hairline(ctx.c, 28f, 1252f, 49f, night);
    }

    /** Swept cockpit aurora wing strictly inside y=54..148, left x=32..360, right x=920..1248. */
    private void drawWing(RenderCtx ctx, boolean left, float frac, int colActive, boolean night) {
        ClusterCanvas c = ctx.c;
        int segs = 22;
        int litCount = Math.round(segs * Math.max(0f, Math.min(1f, frac)));
        float x0 = left ? 40f : 1240f;
        float x1 = left ? 344f : 936f;
        float y0 = 146f, y1 = 80f;
        float dir = left ? 1f : -1f;

        c.drawLine(x0, y0, x1, y1, stroke.stroke(night ? 0x28FFFFFF : 0x220F172A, 2.8f));
        if (litCount > 0) {
            float tf = Math.min(1f, litCount / (float) segs);
            float lx = x0 + (x1 - x0) * tf;
            float ly = y0 + (y1 - y0) * tf;
            c.drawLine(x0, y0, lx, ly, stroke.stroke(ClusterPalette.withAlpha(colActive, night ? 0.24f : 0.15f), 12f));
            c.drawLine(x0, y0, lx, ly, stroke.stroke(colActive, 4.6f));
        }
        for (int i = 0; i < segs; i++) {
            float t = i / (float) (segs - 1);
            float bx = x0 + (x1 - x0) * t;
            float by = y0 + (y1 - y0) * t;
            float h = 8f + t * 10f;
            boolean lit = i < litCount;
            int col = lit ? ClusterPalette.withAlpha(colActive, 0.65f + 0.35f * t)
                    : (night ? 0x28FFFFFF : 0x240F172A);
            c.drawLine(bx, by - 3f, bx - dir * 5f, by - 3f - h, stroke.stroke(col, lit ? 4.2f : 2.6f));
        }
    }

    @Override public void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r) {
        CommonWidgetDrawers w = ctx.common;
        switch (id) {
            case TELLTALE_BAR:   w.telltale(ctx, r); break;
            case STATUS_BAR:     w.statusBar(ctx, r); break;
            case SPEED_CLUSTER:  w.speedHero(ctx, r, true, 0.80f, true); break;
            case GEAR_STRIP:     w.gearStrip(ctx, r); break;
            case TRAFFIC_LIMIT:  w.trafficLimit(ctx, r); break;
            case CAR_STAGE:      w.carStage.draw(ctx, r); break;
            case POWER_GAUGE:    w.powerRibbon(ctx, r); break;
            case BATTERY_RANGE:  w.batteryRange(ctx, r); break;
            case TRIP_TPMS_CARD: w.tripTpmsCard(ctx, r); break;
            case NAV_CARD:       w.navCard(ctx, r, false); break;
            case MEDIA_LYRIC:    w.media.lyricCard(ctx, r); break;
            default: break;
        }
    }

    @Override public float[] pipSafeRect(ClusterLayoutConfig layout) { return ClusterStyle.carStageOr(layout, PIP_SAFE); }
}
