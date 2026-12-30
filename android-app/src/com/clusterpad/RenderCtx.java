package com.clusterpad;

/**
 * Per-frame render context passed to ClusterStyle implementations.
 * Holds only reused object references — no allocation per frame.
 */
public final class RenderCtx {
    public ClusterCanvas c;
    public ClusterSceneState st;
    public ClusterPalette pal;
    public ClusterLayoutConfig layout;
    public ClusterStyle style;
    public CommonWidgetDrawers common;
    public long timeMs;
}
