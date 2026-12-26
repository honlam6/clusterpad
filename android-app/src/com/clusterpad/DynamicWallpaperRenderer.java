package com.clusterpad;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;

/**
 * Experimental live dynamic wallpaper generator (procedural 640x352 ambient animations +
 * day/night slideshow crossfade). Rendered on head unit and pushed over the existing crash-safe
 * v3.7 STRM UDP 10005 channel (no firmware changes needed).
 */
public final class DynamicWallpaperRenderer {
    public static final String MODE_AURORA = "aurora";
    public static final String MODE_STARFIELD = "starfield";
    public static final String MODE_FLOW = "flow";
    public static final String MODE_SLIDESHOW = "slideshow";

    public static final String[] MODES = {MODE_AURORA, MODE_STARFIELD, MODE_FLOW, MODE_SLIDESHOW};
    public static final String[] LABELS = {"极光呼吸", "流光星空", "晨昏流光", "日夜轮播"};

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] starX = new float[48];
    private final float[] starY = new float[48];
    private final float[] starSpeed = new float[48];
    private final float[] starPhase = new float[48];
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();

    public DynamicWallpaperRenderer() {
        long seed = 0x51A7BEEFL;
        for (int i = 0; i < starX.length; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            starX[i] = ((seed >>> 33) & 0x7FFF) / (float) 0x7FFF;
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            starY[i] = ((seed >>> 33) & 0x7FFF) / (float) 0x7FFF;
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            starSpeed[i] = 0.015f + (((seed >>> 33) & 0x7FFF) / (float) 0x7FFF) * 0.045f;
            starPhase[i] = (i * 0.73f) % 6.283185f;
        }
    }

    public static String labelOf(String mode) {
        for (int i = 0; i < MODES.length; i++) {
            if (MODES[i].equals(mode)) return LABELS[i];
        }
        return LABELS[0];
    }

    public void render(Canvas c, int w, int h, String mode, double tSec, Bitmap dayWp, Bitmap nightWp) {
        dstRect.set(0, 0, w, h);
        if (MODE_STARFIELD.equals(mode)) {
            renderStarfield(c, w, h, tSec);
        } else if (MODE_FLOW.equals(mode)) {
            renderGradientFlow(c, w, h, tSec);
        } else if (MODE_SLIDESHOW.equals(mode)) {
            renderSlideshow(c, w, h, tSec, dayWp, nightWp);
        } else {
            renderAurora(c, w, h, tSec);
        }
    }

    private void renderAurora(Canvas c, int w, int h, double t) {
        p.reset();
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xFF040914, 0xFF071A2F, 0xFF04101E}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        float cx1 = (float) (w * (0.28 + 0.16 * Math.sin(t * 0.35)));
        float cy1 = (float) (h * (0.42 + 0.12 * Math.cos(t * 0.27)));
        p.setShader(new RadialGradient(cx1, cy1, w * 0.48f,
                new int[]{0xCC12D8A0, 0x550C7C98, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        float cx2 = (float) (w * (0.72 + 0.15 * Math.cos(t * 0.29)));
        float cy2 = (float) (h * (0.36 + 0.14 * Math.sin(t * 0.38)));
        p.setShader(new RadialGradient(cx2, cy2, w * 0.46f,
                new int[]{0xBB4B7BFF, 0x446636C8, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        float cx3 = (float) (w * (0.50 + 0.22 * Math.sin(t * 0.21 + 1.4)));
        float cy3 = (float) (h * (0.65 + 0.10 * Math.cos(t * 0.33)));
        p.setShader(new RadialGradient(cx3, cy3, w * 0.36f,
                new int[]{0x883CE0FF, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    private void renderStarfield(Canvas c, int w, int h, double t) {
        p.reset();
        p.setShader(new LinearGradient(0, 0, w, h,
                new int[]{0xFF03060E, 0xFF0A1430, 0xFF12183A}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        float nebX = (float) (w * (0.5 + 0.2 * Math.sin(t * 0.18)));
        p.setShader(new RadialGradient(nebX, h * 0.55f, w * 0.52f,
                new int[]{0x44426EFF, 0x181D3A78, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        for (int i = 0; i < starX.length; i++) {
            float x = (float) ((starX[i] + t * starSpeed[i]) % 1.0) * w;
            float y = starY[i] * h;
            float twinkle = 0.4f + 0.6f * (float) (0.5 + 0.5 * Math.sin(t * 2.1 + starPhase[i]));
            int alpha = Math.round(twinkle * 235f);
            float rad = 1.2f + (i % 4) * 0.65f;
            p.setColor(Color.argb(alpha, 220, 238, 255));
            c.drawCircle(x, y, rad, p);
        }
    }

    private void renderGradientFlow(Canvas c, int w, int h, double t) {
        float h1 = (float) ((t * 14.0) % 360.0);
        float h2 = (h1 + 52f) % 360f;
        float h3 = (h1 + 115f) % 360f;
        int c1 = Color.HSVToColor(new float[]{h1, 0.72f, 0.36f});
        int c2 = Color.HSVToColor(new float[]{h2, 0.78f, 0.52f});
        int c3 = Color.HSVToColor(new float[]{h3, 0.68f, 0.32f});
        float sx = (float) (w * 0.5 * (1.0 + Math.sin(t * 0.25)));
        p.reset();
        p.setShader(new LinearGradient(sx * 0.3f, 0, w - sx * 0.2f, h,
                new int[]{c1, c2, c3}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    private void renderSlideshow(Canvas c, int w, int h, double t, Bitmap dayWp, Bitmap nightWp) {
        if (dayWp == null && nightWp == null) {
            renderAurora(c, w, h, t);
            return;
        }
        if (dayWp != null && nightWp == null) {
            drawCover(c, dayWp, w, h, 255);
            return;
        }
        if (nightWp != null && dayWp == null) {
            drawCover(c, nightWp, w, h, 255);
            return;
        }
        // 12-second smooth crossfade cycle between day and night uploaded wallpapers
        double phase = (t % 12.0) / 12.0;
        float mix = (float) (0.5 - 0.5 * Math.cos(phase * Math.PI * 2.0));
        drawCover(c, dayWp, w, h, 255);
        drawCover(c, nightWp, w, h, Math.round(mix * 255f));
    }

    private void drawCover(Canvas c, Bitmap b, int w, int h, int alpha) {
        if (b == null || b.isRecycled() || alpha <= 0) return;
        float bw = b.getWidth(), bh = b.getHeight();
        float sc = Math.max(w / bw, h / bh);
        int cw = Math.round(w / sc), ch = Math.round(h / sc);
        int x0 = (b.getWidth() - cw) / 2;
        int y0 = (b.getHeight() - ch) / 2;
        srcRect.set(x0, y0, x0 + cw, y0 + ch);
        dstRect.set(0, 0, w, h);
        p.reset();
        p.setAlpha(alpha);
        p.setFilterBitmap(true);
        c.drawBitmap(b, srcRect, dstRect, p);
    }
}
