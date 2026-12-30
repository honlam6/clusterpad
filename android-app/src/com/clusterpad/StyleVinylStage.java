package com.clusterpad;

/** Style 4: Vinyl Stage — 黑胶剧场 (true 2-column vinyl theater, real 18 deg/s spinning disc). */
public final class StyleVinylStage implements ClusterStyle {
    private static final float[] PIP_SAFE = { 28f, 62f, 742f, 280f };
    private final ClusterPaint stroke = new ClusterPaint();

    @Override public String id() { return ClusterLayoutConfig.PRESET_VINYL_STAGE; }
    @Override public String displayName() { return "黑胶剧场"; }
    @Override public String subtitle() { return "旋转黑胶唱臂 · 影院大字歌词"; }
    @Override public String badge() { return "沉浸音乐"; }
    @Override public int cardAccent(boolean night) { return night ? 0xFFC084FC : 0xFF7C3AED; }
    @Override public ClusterLayoutConfig defaultLayout() { return ClusterLayoutConfig.forPreset(id()); }
    @Override public ClusterPalette palette(boolean night) { return ClusterPalette.forStyle(id(), night); }

    @Override public void drawDecor(RenderCtx ctx) {
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        // Soft vertical divider light band between the vinyl stage and right telemetry column
        ClusterShader div = ctx.common.shaders().linear(9700, 788f, 58f, 788f, 462f,
                0x00FFFFFF, ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.45f : 0.30f));
        c.drawLine(788f, 58f, 788f, 462f, stroke.strokeShader(div, 2f));
        ctx.common.hairline(c, 28f, 1252f, 49f, pal.isNight);
    }

    @Override public void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r) {
        CommonWidgetDrawers w = ctx.common;
        switch (id) {
            case TELLTALE_BAR:   w.telltale(ctx, r); break;
            case STATUS_BAR:     w.statusBar(ctx, r); break;
            case MEDIA_LYRIC:    w.media.vinylStage(ctx, r); break;
            case NAV_CARD:       w.navCard(ctx, r, false); break;
            case SPEED_CLUSTER:  w.speedHero(ctx, r, true, 0.78f, true); break;
            case GEAR_STRIP:     w.gearStrip(ctx, r); break;
            case TRAFFIC_LIMIT:  w.trafficLimit(ctx, r); break;
            case POWER_GAUGE:    w.powerRibbon(ctx, r); break;
            case BATTERY_RANGE:  w.batteryRange(ctx, r); break;
            case TRIP_TPMS_CARD: w.tripTpmsCard(ctx, r); break;
            case CAR_STAGE:      w.carStage.draw(ctx, r); break;
            default: break;
        }
    }

    @Override public float[] pipSafeRect(ClusterLayoutConfig layout) { return ClusterStyle.carStageOr(layout, PIP_SAFE); }
}
