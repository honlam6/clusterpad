package com.clusterpad;

/**
 * Pluggable instrument style contract (Single Source of Truth).
 * Every style supplies its own 1280x480 layout, palette, decoration layer and widget rendering.
 * All coordinates are absolute instrument pixels; decorations must never overlap widget rects.
 */
public interface ClusterStyle {
    String id();
    String displayName();
    String subtitle();
    String badge();

    /** Accent color used for the style-grid card in head-unit UI and phone console. */
    int cardAccent(boolean night);

    /** Default 12-widget layout for this style. */
    ClusterLayoutConfig defaultLayout();

    /** Day/night palette tuned for this style. */
    ClusterPalette palette(boolean night);

    /** Optional state-dependent palette (e.g. Aero HUD switches to amber in SPORT mode). */
    default ClusterPalette paletteFor(ClusterSceneState st, boolean night) {
        return palette(night);
    }

    /** Background decoration layer (wings, synthwave grid, rulers, vinyl glow...). */
    void drawDecor(RenderCtx ctx);

    /** Draws one widget in this style's visual language. */
    void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r);

    /** Safe zone {x,y,w,h} used by the adaptive PiP window (fits captured aspect without cropping). */
    float[] pipSafeRect(ClusterLayoutConfig layout);
}
