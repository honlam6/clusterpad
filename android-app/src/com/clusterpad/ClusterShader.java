package com.clusterpad;

/**
 * Immutable pure-Java gradient description (linear or radial) usable by both the Android
 * Canvas backend and the JVM AWT preview backend. Styles cache these instances so the render
 * hot path allocates zero gradients per frame.
 */
public final class ClusterShader {
    public static final int LINEAR = 0;
    public static final int RADIAL = 1;

    public final int type;
    public final float x0, y0, x1, y1;
    public final float radius;
    public final int[] colors;
    public final float[] stops;

    private ClusterShader(int type, float x0, float y0, float x1, float y1, float radius,
                          int[] colors, float[] stops) {
        this.type = type;
        this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1;
        this.radius = radius;
        this.colors = colors;
        this.stops = stops;
    }

    public static ClusterShader linear(float x0, float y0, float x1, float y1, int... colors) {
        return new ClusterShader(LINEAR, x0, y0, x1, y1, 0f, colors.clone(), defaultStops(colors.length));
    }

    public static ClusterShader linear(float x0, float y0, float x1, float y1, int[] colors, float[] stops) {
        return new ClusterShader(LINEAR, x0, y0, x1, y1, 0f, colors.clone(), stops.clone());
    }

    public static ClusterShader vertical(float y0, float y1, int... colors) {
        return linear(0f, y0, 0f, y1, colors);
    }

    public static ClusterShader horizontal(float x0, float x1, int... colors) {
        return linear(x0, 0f, x1, 0f, colors);
    }

    public static ClusterShader radial(float cx, float cy, float r, int... colors) {
        return new ClusterShader(RADIAL, cx, cy, 0f, 0f, r, colors.clone(), defaultStops(colors.length));
    }

    public static ClusterShader radial(float cx, float cy, float r, int[] colors, float[] stops) {
        return new ClusterShader(RADIAL, cx, cy, 0f, 0f, r, colors.clone(), stops.clone());
    }

    private static float[] defaultStops(int n) {
        float[] s = new float[Math.max(2, n)];
        for (int i = 0; i < s.length; i++) s[i] = i / (float) (s.length - 1);
        return s;
    }
}
