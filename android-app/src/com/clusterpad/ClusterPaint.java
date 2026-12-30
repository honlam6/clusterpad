package com.clusterpad;

/**
 * Mutable pure-Java paint state (color, stroke, text, gradient, shadow). Drawers reuse cached
 * instances and mutate them in place, so the per-frame render path performs zero allocations.
 */
public final class ClusterPaint {
    public static final int STYLE_FILL = 0;
    public static final int STYLE_STROKE = 1;

    public static final int ALIGN_LEFT = 0;
    public static final int ALIGN_CENTER = 1;
    public static final int ALIGN_RIGHT = 2;

    public static final int TF_NORMAL = 0;
    public static final int TF_BOLD = 1;
    public static final int TF_DIGIT = 2;

    public static final int CAP_BUTT = 0;
    public static final int CAP_ROUND = 1;
    public static final int CAP_SQUARE = 2;

    public int color = 0xFFFFFFFF;
    public int style = STYLE_FILL;
    public float strokeWidth = 1f;
    public float textSize = 15f;
    public int typeface = TF_NORMAL;
    public int align = ALIGN_LEFT;
    public int cap = CAP_ROUND;
    public int join = 1;
    public ClusterShader shader = null;
    public float shadowRadius = 0f;
    public float shadowDx = 0f;
    public float shadowDy = 0f;
    public int shadowColor = 0;

    public ClusterPaint fill(int argb) {
        this.style = STYLE_FILL;
        this.color = argb;
        this.shader = null;
        return this;
    }

    public ClusterPaint fillShader(ClusterShader sh) {
        this.style = STYLE_FILL;
        this.shader = sh;
        return this;
    }

    public ClusterPaint stroke(int argb, float width) {
        this.style = STYLE_STROKE;
        this.color = argb;
        this.strokeWidth = width;
        this.shader = null;
        return this;
    }

    public ClusterPaint strokeShader(ClusterShader sh, float width) {
        this.style = STYLE_STROKE;
        this.shader = sh;
        this.strokeWidth = width;
        return this;
    }

    public ClusterPaint text(float size, int argb, int tf, int alignMode) {
        this.style = STYLE_FILL;
        this.textSize = size;
        this.color = argb;
        this.typeface = tf;
        this.align = alignMode;
        this.shader = null;
        return this;
    }

    public ClusterPaint alpha(int a) {
        int base = this.color;
        this.color = ((a & 0xFF) << 24) | (base & 0x00FFFFFF);
        return this;
    }

    public ClusterPaint shadow(float radius, float dx, float dy, int argb) {
        this.shadowRadius = radius;
        this.shadowDx = dx;
        this.shadowDy = dy;
        this.shadowColor = argb;
        return this;
    }

    public ClusterPaint noShadow() {
        this.shadowRadius = 0f;
        this.shadowColor = 0;
        return this;
    }

    public ClusterPaint cap(int c) {
        this.cap = c;
        return this;
    }
}
