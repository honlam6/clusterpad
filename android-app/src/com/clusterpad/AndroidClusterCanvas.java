package com.clusterpad;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.IdentityHashMap;

/**
 * Android Canvas implementation of the platform-independent ClusterCanvas, plus the
 * ClusterBackend factory (Bitmap offscreen buffers + pixel read/write for wallpaper optics).
 */
public final class AndroidClusterCanvas implements ClusterCanvas {
    private static final IdentityHashMap<ClusterShader, Shader> SHADER_CACHE = new IdentityHashMap<>();

    private final Canvas canvas;
    private final Paint fillPaint = new Paint();
    private final Paint strokePaint = new Paint();
    private final Paint textPaint = new Paint();
    private final Path androidPath = new Path();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();

    public AndroidClusterCanvas(Canvas canvas) {
        this.canvas = canvas;
        fillPaint.setAntiAlias(true);
        fillPaint.setFilterBitmap(true);
        fillPaint.setDither(true);
        strokePaint.setAntiAlias(true);
        textPaint.setAntiAlias(true);
        textPaint.setSubpixelText(true);
        textPaint.setLinearText(true);
    }

    private Paint paintFor(ClusterPaint cp, boolean isText) {
        Paint p = isText ? textPaint : (cp.style == ClusterPaint.STYLE_STROKE ? strokePaint : fillPaint);
        p.setAntiAlias(true);
        p.setFilterBitmap(true);
        p.setDither(true);
        p.setStyle(cp.style == ClusterPaint.STYLE_STROKE ? Paint.Style.STROKE : Paint.Style.FILL);
        p.setStrokeWidth(Math.max(0.1f, cp.strokeWidth));
        p.setStrokeCap(cp.cap == ClusterPaint.CAP_ROUND ? Paint.Cap.ROUND
                : (cp.cap == ClusterPaint.CAP_SQUARE ? Paint.Cap.SQUARE : Paint.Cap.BUTT));
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(cp.color);
        p.setAlpha((cp.color >>> 24) & 0xFF);
        if (cp.shader != null) p.setShader(nativeShader(cp.shader));
        else p.setShader(null);
        if (isText) {
            p.setTextSize(cp.textSize);
            p.setTypeface(AndroidFonts.forRole(cp.typeface));
            p.setTextAlign(cp.align == ClusterPaint.ALIGN_CENTER ? Paint.Align.CENTER
                    : (cp.align == ClusterPaint.ALIGN_RIGHT ? Paint.Align.RIGHT : Paint.Align.LEFT));
            p.setSubpixelText(true);
            p.setLinearText(true);
            try {
                p.setFontFeatureSettings(cp.typeface == ClusterPaint.TF_DIGIT ? "tnum" : "");
            } catch (Throwable ignored) {}
            if (cp.shadowRadius > 0f && cp.shadowColor != 0) {
                p.setShadowLayer(cp.shadowRadius, cp.shadowDx, cp.shadowDy, cp.shadowColor);
            } else {
                p.clearShadowLayer();
            }
        }
        return p;
    }

    private static Shader nativeShader(ClusterShader sh) {
        Shader cached = SHADER_CACHE.get(sh);
        if (cached != null) return cached;
        Shader built;
        if (sh.type == ClusterShader.RADIAL) {
            built = new RadialGradient(sh.x0, sh.y0, Math.max(0.5f, sh.radius), sh.colors, sh.stops, Shader.TileMode.CLAMP);
        } else {
            built = new LinearGradient(sh.x0, sh.y0, sh.x1, sh.y1, sh.colors, sh.stops, Shader.TileMode.CLAMP);
        }
        SHADER_CACHE.put(sh, built);
        return built;
    }

    private Path buildPath(ClusterPath p) {
        androidPath.reset();
        float[] pts = p.points();
        for (int i = 0; i < p.opCount(); i++) {
            int op = p.op(i);
            int o = p.pointStart(i);
            switch (op) {
                case ClusterPath.OP_MOVE: androidPath.moveTo(pts[o], pts[o + 1]); break;
                case ClusterPath.OP_LINE: androidPath.lineTo(pts[o], pts[o + 1]); break;
                case ClusterPath.OP_QUAD: androidPath.quadTo(pts[o], pts[o + 1], pts[o + 2], pts[o + 3]); break;
                case ClusterPath.OP_CUBIC:
                    androidPath.cubicTo(pts[o], pts[o + 1], pts[o + 2], pts[o + 3], pts[o + 4], pts[o + 5]);
                    break;
                case ClusterPath.OP_CLOSE: androidPath.close(); break;
                case ClusterPath.OP_ROUND_RECT:
                    dstRect.set(pts[o], pts[o + 1], pts[o + 2], pts[o + 3]);
                    androidPath.addRoundRect(dstRect, pts[o + 4], pts[o + 5], Path.Direction.CW);
                    break;
                case ClusterPath.OP_CIRCLE:
                    androidPath.addCircle(pts[o], pts[o + 1], pts[o + 2], Path.Direction.CW);
                    break;
                case ClusterPath.OP_OVAL:
                    dstRect.set(pts[o], pts[o + 1], pts[o + 2], pts[o + 3]);
                    androidPath.addOval(dstRect, Path.Direction.CW);
                    break;
                default: break;
            }
        }
        return androidPath;
    }

    @Override public void save() { canvas.save(); }
    @Override public void restore() { canvas.restore(); }
    @Override public void clipRect(float l, float t, float r, float b) { canvas.clipRect(l, t, r, b); }
    @Override public void clipRoundRect(float l, float t, float r, float b, float rx, float ry) {
        androidPath.reset();
        dstRect.set(l, t, r, b);
        androidPath.addRoundRect(dstRect, rx, ry, Path.Direction.CW);
        canvas.clipPath(androidPath);
    }
    @Override public void clipCircle(float cx, float cy, float r) {
        androidPath.reset();
        androidPath.addCircle(cx, cy, r, Path.Direction.CW);
        canvas.clipPath(androidPath);
    }
    @Override public void clipPath(ClusterPath p) { canvas.clipPath(buildPath(p)); }
    @Override public void translate(float dx, float dy) { canvas.translate(dx, dy); }
    @Override public void rotate(float degrees, float px, float py) { canvas.rotate(degrees, px, py); }

    @Override public void drawRect(float l, float t, float r, float b, ClusterPaint p) {
        canvas.drawRect(l, t, r, b, paintFor(p, false));
    }
    @Override public void drawRoundRect(float l, float t, float r, float b, float rx, float ry, ClusterPaint p) {
        dstRect.set(l, t, r, b);
        canvas.drawRoundRect(dstRect, rx, ry, paintFor(p, false));
    }
    @Override public void drawOval(float l, float t, float r, float b, ClusterPaint p) {
        dstRect.set(l, t, r, b);
        canvas.drawOval(dstRect, paintFor(p, false));
    }
    @Override public void drawCircle(float cx, float cy, float r, ClusterPaint p) {
        canvas.drawCircle(cx, cy, r, paintFor(p, false));
    }
    @Override public void drawLine(float x1, float y1, float x2, float y2, ClusterPaint p) {
        ClusterPaint q = p;
        if (q.style != ClusterPaint.STYLE_STROKE) {
            q = strokePaintWrapper(p);
        }
        canvas.drawLine(x1, y1, x2, y2, paintFor(q, false));
    }
    private final ClusterPaint lineTmp = new ClusterPaint();
    private ClusterPaint strokePaintWrapper(ClusterPaint p) {
        lineTmp.color = p.color;
        lineTmp.style = ClusterPaint.STYLE_STROKE;
        lineTmp.strokeWidth = p.strokeWidth;
        lineTmp.cap = p.cap;
        lineTmp.shader = p.shader;
        return lineTmp;
    }
    @Override public void drawArc(float l, float t, float r, float b, float startDeg, float sweepDeg,
                                 boolean useCenter, ClusterPaint p) {
        dstRect.set(l, t, r, b);
        canvas.drawArc(dstRect, startDeg, sweepDeg, useCenter, paintFor(p, false));
    }
    @Override public void drawPath(ClusterPath p, ClusterPaint paint) {
        canvas.drawPath(buildPath(p), paintFor(paint, false));
    }
    @Override public void drawText(String s, float x, float y, ClusterPaint p) {
        if (s == null || s.isEmpty()) return;
        canvas.drawText(s, x, y, paintFor(p, true));
    }
    @Override public float measureText(String s, ClusterPaint p) {
        if (s == null || s.isEmpty()) return 0f;
        return paintFor(p, true).measureText(s);
    }
    @Override public void drawImage(ClusterImage img, float sx, float sy, float sw, float sh,
                                    float dx, float dy, float dw, float dh, int alpha) {
        if (img == null || !img.valid() || !(img.impl instanceof Bitmap)) return;
        Bitmap bm = (Bitmap) img.impl;
        if (bm.isRecycled()) return;
        Paint p = fillPaint;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setFilterBitmap(true);
        p.setDither(true);
        p.setAlpha(Math.max(0, Math.min(255, alpha)));
        srcRect.set(Math.round(sx), Math.round(sy), Math.round(sx + sw), Math.round(sy + sh));
        dstRect.set(dx, dy, dx + dw, dy + dh);
        canvas.drawBitmap(bm, srcRect, dstRect, p);
        p.setAlpha(255);
    }
}
