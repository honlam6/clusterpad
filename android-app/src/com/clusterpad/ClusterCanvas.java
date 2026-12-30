package com.clusterpad;

/**
 * Platform-independent 2D drawing surface. One implementation wraps android.graphics.Canvas
 * (device + in-app preview) and one wraps java.awt.Graphics2D (offline JVM preview/tests),
 * so every instrument style is rendered by the exact same drawing code on both platforms.
 */
public interface ClusterCanvas {
    void save();
    void restore();

    void clipRect(float l, float t, float r, float b);
    void clipRoundRect(float l, float t, float r, float b, float rx, float ry);
    void clipCircle(float cx, float cy, float r);
    void clipPath(ClusterPath path);

    void translate(float dx, float dy);
    void rotate(float degrees, float px, float py);

    void drawRect(float l, float t, float r, float b, ClusterPaint p);
    void drawRoundRect(float l, float t, float r, float b, float rx, float ry, ClusterPaint p);
    void drawOval(float l, float t, float r, float b, ClusterPaint p);
    void drawCircle(float cx, float cy, float r, ClusterPaint p);
    void drawLine(float x1, float y1, float x2, float y2, ClusterPaint p);
    void drawArc(float l, float t, float r, float b, float startDeg, float sweepDeg,
                 boolean useCenter, ClusterPaint p);
    void drawPath(ClusterPath path, ClusterPaint p);

    void drawText(String text, float x, float y, ClusterPaint p);
    float measureText(String text, ClusterPaint p);

    /** Draws the (sx,sy,sw,sh) source rectangle of img into (dx,dy,dw,dh) with alpha 0..255. */
    void drawImage(ClusterImage img, float sx, float sy, float sw, float sh,
                   float dx, float dy, float dw, float dh, int alpha);
}
