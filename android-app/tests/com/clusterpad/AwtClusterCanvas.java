package com.clusterpad;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * JVM AWT implementation of ClusterCanvas + ClusterBackend so the offline preview renderer
 * executes the exact same ClusterRenderEngine and 8 ClusterStyle implementations as the device.
 */
public final class AwtClusterCanvas implements ClusterCanvas {
    private Graphics2D g;
    private final BufferedImage target;
    private static Font digitFont, normalFont, boldFont;
    private final Map<Integer, Font> fontCache = new HashMap<>();
    private final Deque<Graphics2D> stateStack = new ArrayDeque<>();

    static {
        try {
            File f = new File("android-app/assets/fonts/ClusterPadDigits.ttf");
            if (f.isFile()) digitFont = Font.createFont(Font.TRUETYPE_FONT, f);
        } catch (Throwable ignored) {}
        normalFont = pickCjkFont(Font.PLAIN);
        boldFont = pickCjkFont(Font.BOLD);
    }

    private static Font pickCjkFont(int style) {
        String[] prefs = { "PingFang SC", "Noto Sans CJK SC", "Heiti SC", "Hiragino Sans GB", "SansSerif" };
        for (String name : prefs) {
            Font f = new Font(name, style, 14);
            if (f.canDisplay('电')) return f;
        }
        return new Font(Font.SANS_SERIF, style, 14);
    }

    public AwtClusterCanvas(Graphics2D g) {
        this(g, null);
    }

    public AwtClusterCanvas(Graphics2D g, BufferedImage target) {
        this.g = g;
        this.target = target;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }

    private static Color col(int argb) {
        return new Color((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF);
    }

    private Font fontFor(ClusterPaint p) {
        Font base;
        if (p.typeface == ClusterPaint.TF_DIGIT) {
            base = digitFont != null ? digitFont : boldFont;
        } else if (p.typeface == ClusterPaint.TF_BOLD) {
            base = boldFont;
        } else {
            base = normalFont;
        }
        int key = (base.hashCode() * 31) ^ Float.floatToIntBits(p.textSize);
        Font cached = fontCache.get(key);
        if (cached == null) {
            cached = base.deriveFont(p.textSize);
            fontCache.put(key, cached);
        }
        return cached;
    }

    private void applyPaint(ClusterPaint p, boolean isText) {
        if (p.shader != null) {
            if (p.shader.type == ClusterShader.RADIAL) {
                float r = Math.max(0.5f, p.shader.radius);
                Color[] cs = new Color[p.shader.colors.length];
                for (int i = 0; i < cs.length; i++) cs[i] = col(p.shader.colors[i]);
                g.setPaint(new RadialGradientPaint(p.shader.x0, p.shader.y0, r, p.shader.stops, cs));
            } else {
                if (p.shader.x0 == p.shader.x1 && p.shader.y0 == p.shader.y1) {
                    g.setPaint(col(p.shader.colors[0]));
                } else {
                    Color[] cs = new Color[p.shader.colors.length];
                    for (int i = 0; i < cs.length; i++) cs[i] = col(p.shader.colors[i]);
                    g.setPaint(new LinearGradientPaint(p.shader.x0, p.shader.y0, p.shader.x1, p.shader.y1,
                            p.shader.stops, cs));
                }
            }
        } else {
            g.setPaint(col(p.color));
        }
        if (p.style == ClusterPaint.STYLE_STROKE && !isText) {
            int cap = p.cap == ClusterPaint.CAP_ROUND ? BasicStroke.CAP_ROUND
                    : (p.cap == ClusterPaint.CAP_SQUARE ? BasicStroke.CAP_SQUARE : BasicStroke.CAP_BUTT);
            g.setStroke(new BasicStroke(Math.max(0.1f, p.strokeWidth), cap, BasicStroke.JOIN_ROUND));
        }
    }

    private Path2D buildPath(ClusterPath p) {
        Path2D.Double path = new Path2D.Double();
        float[] pts = p.points();
        for (int i = 0; i < p.opCount(); i++) {
            int op = p.op(i);
            int o = p.pointStart(i);
            switch (op) {
                case ClusterPath.OP_MOVE: path.moveTo(pts[o], pts[o + 1]); break;
                case ClusterPath.OP_LINE: path.lineTo(pts[o], pts[o + 1]); break;
                case ClusterPath.OP_QUAD: path.quadTo(pts[o], pts[o + 1], pts[o + 2], pts[o + 3]); break;
                case ClusterPath.OP_CUBIC:
                    path.curveTo(pts[o], pts[o + 1], pts[o + 2], pts[o + 3], pts[o + 4], pts[o + 5]);
                    break;
                case ClusterPath.OP_CLOSE: path.closePath(); break;
                case ClusterPath.OP_ROUND_RECT:
                    path.append(new RoundRectangle2D.Float(pts[o], pts[o + 1], pts[o + 2] - pts[o],
                            pts[o + 3] - pts[o + 1], pts[o + 4] * 2f, pts[o + 5] * 2f), false);
                    break;
                case ClusterPath.OP_CIRCLE:
                    path.append(new Ellipse2D.Float(pts[o] - pts[o + 2], pts[o + 1] - pts[o + 2],
                            pts[o + 2] * 2f, pts[o + 2] * 2f), false);
                    break;
                case ClusterPath.OP_OVAL:
                    path.append(new Ellipse2D.Float(pts[o], pts[o + 1], pts[o + 2] - pts[o],
                            pts[o + 3] - pts[o + 1]), false);
                    break;
                default: break;
            }
        }
        return path;
    }

    @Override public void save() {
        stateStack.push(g);
        g = (Graphics2D) g.create();
    }

    @Override public void restore() {
        if (stateStack.isEmpty()) return;
        g.dispose();
        g = stateStack.pop();
    }

    @Override public void clipRect(float l, float t, float r, float b) {
        g.clip(new Rectangle2D.Float(l, t, r - l, b - t));
    }

    @Override public void clipRoundRect(float l, float t, float r, float b, float rx, float ry) {
        g.clip(new RoundRectangle2D.Float(l, t, r - l, b - t, rx * 2f, ry * 2f));
    }

    @Override public void clipCircle(float cx, float cy, float r) {
        g.clip(new Ellipse2D.Float(cx - r, cy - r, r * 2f, r * 2f));
    }

    @Override public void clipPath(ClusterPath path) {
        g.clip(buildPath(path));
    }

    @Override public void translate(float dx, float dy) { g.translate(dx, dy); }
    @Override public void rotate(float degrees, float px, float py) { g.rotate(Math.toRadians(degrees), px, py); }

    @Override public void drawRect(float l, float t, float r, float b, ClusterPaint p) {
        applyPaint(p, false);
        Shape s = new Rectangle2D.Float(l, t, r - l, b - t);
        if (p.style == ClusterPaint.STYLE_STROKE) g.draw(s); else g.fill(s);
    }

    @Override public void drawRoundRect(float l, float t, float r, float b, float rx, float ry, ClusterPaint p) {
        applyPaint(p, false);
        float rr = Math.min(Math.max(rx, ry), Math.min(r - l, b - t) * 0.5f);
        Shape s = new RoundRectangle2D.Float(l, t, r - l, b - t, rr * 2f, rr * 2f);
        if (p.style == ClusterPaint.STYLE_STROKE) g.draw(s); else g.fill(s);
    }

    @Override public void drawOval(float l, float t, float r, float b, ClusterPaint p) {
        applyPaint(p, false);
        Shape s = new Ellipse2D.Float(l, t, r - l, b - t);
        if (p.style == ClusterPaint.STYLE_STROKE) g.draw(s); else g.fill(s);
    }

    @Override public void drawCircle(float cx, float cy, float r, ClusterPaint p) {
        applyPaint(p, false);
        Shape s = new Ellipse2D.Float(cx - r, cy - r, r * 2f, r * 2f);
        if (p.style == ClusterPaint.STYLE_STROKE) g.draw(s); else g.fill(s);
    }

    @Override public void drawLine(float x1, float y1, float x2, float y2, ClusterPaint p) {
        applyPaint(p, false);
        g.draw(new Line2D.Float(x1, y1, x2, y2));
    }

    @Override public void drawArc(float l, float t, float r, float b, float startDeg, float sweepDeg,
                                 boolean useCenter, ClusterPaint p) {
        applyPaint(p, false);
        Arc2D.Double arc = new Arc2D.Double(l, t, r - l, b - t, -startDeg, -sweepDeg,
                useCenter ? Arc2D.PIE : Arc2D.OPEN);
        if (p.style == ClusterPaint.STYLE_STROKE) g.draw(arc); else g.fill(arc);
    }

    @Override public void drawPath(ClusterPath path, ClusterPaint p) {
        applyPaint(p, false);
        Shape s = buildPath(path);
        if (p.style == ClusterPaint.STYLE_STROKE) g.draw(s); else g.fill(s);
    }

    @Override public void drawText(String s, float x, float y, ClusterPaint p) {
        if (s == null || s.isEmpty()) return;
        applyPaint(p, true);
        Font f = fontFor(p);
        g.setFont(f);
        float tx = x;
        if (p.align != ClusterPaint.ALIGN_LEFT) {
            FontMetrics fm = g.getFontMetrics(f);
            float w = fm.stringWidth(s);
            tx = p.align == ClusterPaint.ALIGN_CENTER ? x - w * 0.5f : x - w;
        }
        if (p.shadowRadius > 0f && p.shadowColor != 0) {
            Color sc = col(p.shadowColor);
            g.setPaint(sc);
            g.drawString(s, tx + p.shadowDx, y + p.shadowDy);
            applyPaint(p, true);
        }
        g.drawString(s, tx, y);
    }

    @Override public float measureText(String s, ClusterPaint p) {
        if (s == null || s.isEmpty()) return 0f;
        Font f = fontFor(p);
        g.setFont(f);
        return g.getFontMetrics(f).stringWidth(s);
    }

    @Override public void drawImage(ClusterImage img, float sx, float sy, float sw, float sh,
                                    float dx, float dy, float dw, float dh, int alpha) {
        if (img == null || !img.valid() || !(img.impl instanceof BufferedImage)) return;
        BufferedImage bi = (BufferedImage) img.impl;
        int a = Math.max(0, Math.min(255, alpha));
        if (a == 0 || sw <= 0 || sh <= 0 || dw <= 0 || dh <= 0) return;
        AlphaComposite prev = (AlphaComposite) g.getComposite();
        if (a < 255) g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, a / 255f));
        int sx1 = Math.round(sx), sy1 = Math.round(sy);
        int sx2 = Math.round(sx + sw), sy2 = Math.round(sy + sh);
        sx1 = Math.max(0, Math.min(bi.getWidth(), sx1));
        sy1 = Math.max(0, Math.min(bi.getHeight(), sy1));
        sx2 = Math.max(sx1, Math.min(bi.getWidth(), sx2));
        sy2 = Math.max(sy1, Math.min(bi.getHeight(), sy2));
        int dx1 = Math.round(dx), dy1 = Math.round(dy);
        int dx2 = Math.round(dx + dw), dy2 = Math.round(dy + dh);
        if (sx2 > sx1 && sy2 > sy1 && dx2 != dx1 && dy2 != dy1) {
            g.drawImage(bi, dx1, dy1, dx2, dy2, sx1, sy1, sx2, sy2, null);
        }
        g.setComposite(prev);
    }
}
