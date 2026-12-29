package com.clusterpad;

/**
 * Immutable geometry & style parameters for one ClusterPad v5.0 widget on the 1280x480 canvas.
 */
public final class WidgetRect {
    public static final int CANVAS_W = 1280;
    public static final int CANVAS_H = 480;

    public final int x;
    public final int y;
    public final int w;
    public final int h;
    public final float scale;
    public final float alpha;
    public final boolean visible;

    public WidgetRect(int x, int y, int w, int h, float scale, float alpha, boolean visible) {
        this.x = x;
        this.y = y;
        this.w = w;
        this.h = h;
        this.scale = scale;
        this.alpha = alpha;
        this.visible = visible;
    }

    public WidgetRect(int x, int y, int w, int h) {
        this(x, y, w, h, 1.0f, 1.0f, true);
    }

    public WidgetRect clamped(ClusterWidgetId id) {
        int minW = id != null ? id.minW : 64;
        int minH = id != null ? id.minH : 32;
        int cw = Math.max(minW, Math.min(CANVAS_W, w));
        int ch = Math.max(minH, Math.min(CANVAS_H, h));
        int cx = Math.max(0, Math.min(CANVAS_W - cw, x));
        int cy = Math.max(0, Math.min(CANVAS_H - ch, y));
        float cs = Float.isNaN(scale) ? 1.0f : Math.max(0.6f, Math.min(1.6f, scale));
        float ca = Float.isNaN(alpha) ? 1.0f : Math.max(0.15f, Math.min(1.0f, alpha));
        return new WidgetRect(cx, cy, cw, ch, cs, ca, visible);
    }

    public boolean contains(int px, int py) {
        return visible && px >= x && px <= x + w && py >= y && py <= y + h;
    }

    public boolean inResizeHandle(int px, int py, int handleSize) {
        return visible && px >= x + w - handleSize && px <= x + w + 8
                && py >= y + h - handleSize && py <= y + h + 8;
    }

    public WidgetRect moved(int dx, int dy, ClusterWidgetId id) {
        return new WidgetRect(x + dx, y + dy, w, h, scale, alpha, visible).clamped(id);
    }

    public WidgetRect resized(int dw, int dh, ClusterWidgetId id) {
        return new WidgetRect(x, y, w + dw, h + dh, scale, alpha, visible).clamped(id);
    }

    public WidgetRect withVisible(boolean vis) {
        return new WidgetRect(x, y, w, h, scale, alpha, vis);
    }

    public WidgetRect withScale(float s, ClusterWidgetId id) {
        return new WidgetRect(x, y, w, h, s, alpha, visible).clamped(id);
    }

    public WidgetRect withAlpha(float a, ClusterWidgetId id) {
        return new WidgetRect(x, y, w, h, scale, a, visible).clamped(id);
    }
}
