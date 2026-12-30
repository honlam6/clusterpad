package com.clusterpad;

/** Style 1: Horizon Pro — 星际视界 (wide 3D stage + centered hero car, NIO/SU7 inspired). */
public final class StyleHorizonPro implements ClusterStyle {
    private static final float[] PIP_SAFE = { 392f, 228f, 496f, 234f };

    @Override public String id() { return ClusterLayoutConfig.PRESET_HORIZON_PRO; }
    @Override public String displayName() { return "星际视界"; }
    @Override public String subtitle() { return "广角 3D 车道 · 居中实车 · 无边框信息翼"; }
    @Override public String badge() { return "默认旗舰"; }
    @Override public int cardAccent(boolean night) { return night ? 0xFF38BDF8 : 0xFF0284C7; }
    @Override public ClusterLayoutConfig defaultLayout() { return ClusterLayoutConfig.forPreset(id()); }
    @Override public ClusterPalette palette(boolean night) { return ClusterPalette.forStyle(id(), night); }

    @Override public void drawDecor(RenderCtx ctx) {
        ctx.common.hairline(ctx.c, 28f, 1252f, 49f, ctx.pal.isNight);
    }

    @Override public void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r) {
        CommonWidgetDrawers w = ctx.common;
        switch (id) {
            case TELLTALE_BAR:   w.telltale(ctx, r); break;
            case STATUS_BAR:     w.statusBar(ctx, r); break;
            case SPEED_CLUSTER:  w.speedHero(ctx, r, false, 0.70f, true); break;
            case POWER_GAUGE:    w.powerRibbon(ctx, r); break;
            case BATTERY_RANGE:  w.batteryRange(ctx, r); break;
            case GEAR_STRIP:     w.gearStrip(ctx, r); break;
            case TRAFFIC_LIMIT:  w.trafficLimit(ctx, r); break;
            case NAV_CARD:       w.navCard(ctx, r, false); break;
            case CAR_STAGE:      w.carStage.draw(ctx, r); break;
            case MEDIA_LYRIC:    w.media.lyricCard(ctx, r); break;
            case TRIP_TPMS_CARD: w.tripTpmsCard(ctx, r); break;
            default: break;
        }
    }

    @Override public float[] pipSafeRect(ClusterLayoutConfig layout) { return ClusterStyle.carStageOr(layout, PIP_SAFE); }
}
