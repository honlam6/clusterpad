package com.clusterpad;

import java.util.List;

/**
 * ClusterPad v6.0 single-source 1280x480 render engine.
 * Orchestrates:
 *  - cached 5-layer optical backdrop (cover wallpaper -> depth blur -> auto-luminance scrim ->
 *    vignette/top-bottom HUD bands -> adaptive frosted cards handled by drawers)
 *  - pluggable ClusterStyle decoration + 12-widget rendering from ClusterStyleRegistry
 *  - adaptive / free-rect / fullscreen PiP casting (no double cover cropping)
 *  - safety alert banner with speed-widget avoidance and WYSIWYG edit overlay
 * Pure Java: runs identically on Android Canvas and in the JVM AWT preview renderer.
 */
public final class ClusterRenderEngine {
    public static final int W = 1280;
    public static final int H = 480;

    private final ClusterBackend backend;
    private final CommonWidgetDrawers common = new CommonWidgetDrawers();
    private final RenderCtx ctx = new RenderCtx();
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();
    private final ClusterPaint text = new ClusterPaint();
    private final ClusterPath path = new ClusterPath();
    private final ShaderCache shaders = new ShaderCache();

    private ClusterImage bgCache;
    private boolean bgCacheValid = false;
    private boolean cNight;
    private String cStyle = "";
    private int cMood = 0;
    private ClusterImage cWallpaper;
    private int cWpAlpha = -1;
    private float cDimNight = -1f, cDimDay = -1f, cBlur = -1f, cCardOp = -1f;

    private ClusterImage blurredSrc;
    private ClusterImage blurredImg;
    private int blurredRadius = -1;

    private ClusterImage lumSrc;
    private float lumValue = 0.5f;

    public ClusterRenderEngine(ClusterBackend backend) {
        this.backend = backend;
    }

    public void invalidateBackdrop() {
        bgCacheValid = false;
    }

    public CommonWidgetDrawers common() {
        return common;
    }

    public void render(ClusterCanvas c, ClusterSceneState st, ClusterLayoutConfig layout) {
        if (c == null || st == null || layout == null) return;
        VehicleSignals sig = st.signals != null ? st.signals : VehicleSignals.empty();
        ClusterStyle style = ClusterStyleRegistry.get(layout.getPresetId());
        boolean night = st.effectiveNight();
        ClusterPalette pal = style.paletteFor(st, night);

        ctx.c = c;
        ctx.st = st;
        ctx.pal = pal;
        ctx.layout = layout;
        ctx.style = style;
        ctx.common = common;
        ctx.timeMs = st.animMs;

        // 1. Cached 5-layer backdrop
        ensureBackdrop(st, style, pal, layout, night);
        if (bgCache != null && bgCache.valid()) {
            c.drawImage(bgCache, 0f, 0f, W, H, 0f, 0f, W, H, 255);
        }

        // 2. Style decoration layer
        style.drawDecor(ctx);

        // 3. Widgets
        boolean pipActive = st.hasPip();
        drawWidget(style, layout, ClusterWidgetId.TELLTALE_BAR);
        drawWidget(style, layout, ClusterWidgetId.STATUS_BAR);
        if (!pipActive || ClusterLayoutConfig.PRESET_MINIMALIST_ZEN.equals(style.id())) {
            drawWidget(style, layout, ClusterWidgetId.CAR_STAGE);
        }
        drawWidget(style, layout, ClusterWidgetId.SPEED_CLUSTER);
        drawWidget(style, layout, ClusterWidgetId.POWER_GAUGE);
        drawWidget(style, layout, ClusterWidgetId.BATTERY_RANGE);
        drawWidget(style, layout, ClusterWidgetId.GEAR_STRIP);
        drawWidget(style, layout, ClusterWidgetId.TRAFFIC_LIMIT);
        drawWidget(style, layout, ClusterWidgetId.NAV_CARD);
        drawWidget(style, layout, ClusterWidgetId.MEDIA_LYRIC);
        drawWidget(style, layout, ClusterWidgetId.TRIP_TPMS_CARD);

        // 4. Live PiP map / screen cast overlay
        if (pipActive) drawPip(c, st, style, layout, pal);

        // 5. Safety alert banner (auto-avoids the main speed widget)
        if (hasAnyAlert(sig)) {
            List<VehicleSignals.SafetyAlert> alerts = sig.activeAlerts();
            if (!alerts.isEmpty()) common.safetyBanner(ctx, alerts.get(0));
        }

        // 6. Interactive edit overlay
        if (st.editMode) drawEditOverlay(c, layout, st.selectedWidget, pal);
    }

    private void drawWidget(ClusterStyle style, ClusterLayoutConfig layout, ClusterWidgetId id) {
        WidgetRect r = layout.get(id);
        if (r == null || !r.visible) return;
        style.drawWidget(ctx, id, r);
    }

    private static final long ALERT_MASK =
            VehicleSignals.LAMP_THERMAL_RUNAWAY | VehicleSignals.LAMP_INSULATION_FAULT
            | VehicleSignals.LAMP_MOTOR_OVERHEAT | VehicleSignals.LAMP_BRAKE_RED
            | VehicleSignals.LAMP_DOOR_OPEN | VehicleSignals.LAMP_HOOD_OPEN
            | VehicleSignals.LAMP_TAIL_OPEN | VehicleSignals.LAMP_TPMS
            | VehicleSignals.LAMP_ABS | VehicleSignals.LAMP_AIRBAG
            | VehicleSignals.LAMP_SEATBELT_DRV | VehicleSignals.LAMP_SEATBELT_PSG
            | VehicleSignals.LAMP_POWER_LIMIT;

    private static boolean hasAnyAlert(VehicleSignals sig) {
        if (sig.doorMask != 0) return true;
        if ((sig.lampMask & ALERT_MASK) != 0) return true;
        if (sig.tpms != null) {
            for (VehicleSignals.TpmsWheel w : sig.tpms) {
                if (w != null && w.alarm) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 5-layer wallpaper backdrop
    private void ensureBackdrop(ClusterSceneState st, ClusterStyle style, ClusterPalette pal,
                                ClusterLayoutConfig layout, boolean night) {
        WidgetRect bgR = layout.get(ClusterWidgetId.BG_PIP_LAYER);
        ClusterImage wp = (bgR != null && bgR.visible && st.wallpaperBitmap != null && st.wallpaperBitmap.valid())
                ? st.wallpaperBitmap : null;
        int wpAlpha = (bgR != null && wp != null) ? Math.round(bgR.alpha * 255) : -1;
        int mood = moodColor(st, pal, layout, style);
        boolean same = bgCacheValid && bgCache != null && bgCache.valid()
                && cNight == night && cStyle.equals(style.id()) && cMood == mood
                && cWallpaper == wp && cWpAlpha == wpAlpha
                && cDimNight == st.wpDimNight && cDimDay == st.wpDimDay
                && cBlur == st.wpBlurRadius && cCardOp == st.wpCardOpacity;
        if (same) return;

        if (bgCache == null || !bgCache.valid()) {
            bgCache = backend.createImage(W, H);
        }
        ClusterCanvas c = backend.canvasFor(bgCache);
        c.save();
        renderBackdrop(c, st, pal, style, layout, wp, wpAlpha, mood, night);
        c.restore();

        cNight = night;
        cStyle = style.id();
        cMood = mood;
        cWallpaper = wp;
        cWpAlpha = wpAlpha;
        cDimNight = st.wpDimNight;
        cDimDay = st.wpDimDay;
        cBlur = st.wpBlurRadius;
        cCardOp = st.wpCardOpacity;
        bgCacheValid = true;
    }

    private static int moodColor(ClusterSceneState st, ClusterPalette pal, ClusterLayoutConfig layout, ClusterStyle style) {
        VehicleSignals sig = st.signals != null ? st.signals : VehicleSignals.empty();
        if (sig.powerKw < -1f) return pal.regen;
        if (sig.driveMode >= 2) return sig.driveModeColor(pal);
        if (ClusterLayoutConfig.PRESET_VINYL_STAGE.equals(style.id())) return 0xFF8B5CF6;
        return pal.accent;
    }

    private void renderBackdrop(ClusterCanvas c, ClusterSceneState st, ClusterPalette pal,
                                ClusterStyle style, ClusterLayoutConfig layout,
                                ClusterImage wp, int wpAlpha, int moodCol, boolean night) {
        // Base gradient
        int top = night ? 0xFF03060D : 0xFFE2EAF4;
        int mid = night ? 0xFF070E1C : 0xFFEEF3FA;
        int bot = night ? 0xFF03070F : 0xFFDAE4F0;
        ClusterShader base = ClusterShader.linear(0f, 0f, 0f, H,
                new int[]{ top, mid, bot }, new float[]{ 0f, 0.48f, 1f });
        c.drawRect(0, 0, W, H, fill.fillShader(base));

        boolean vinyl = ClusterLayoutConfig.PRESET_VINYL_STAGE.equals(style.id());
        float gx = vinyl ? 240f : W * 0.5f;
        float gy = vinyl ? 210f : H * 0.58f;
        ClusterShader glow = ClusterShader.radial(gx, gy, 540f,
                ClusterPalette.withAlpha(moodCol, night ? 0.24f : 0.13f), 0x00000000);
        c.drawRect(0, 0, W, H, fill.fillShader(glow));

        if (wp != null && wp.valid()) {
            // Layer 1: aspect-preserving cover wallpaper (never stretched)
            ClusterImage img = wp;
            float blur = Math.max(0f, Math.min(16f, st.wpBlurRadius));
            if (blur >= 1f) img = blurredWallpaper(wp, Math.round(blur));
            if (img != null && img.valid()) {
                drawImageCover(c, img, 0f, 0f, W, H, wpAlpha);
            }
            // Layer 3: auto-luminance scrim + user brightness/dim slider
            float lum = luminance(wp);
            float scrimAlpha;
            int scrimColor;
            if (night) {
                float userDim = Math.max(0f, Math.min(0.8f, st.wpDimNight / 100f));
                float auto = Math.max(0f, lum - 0.22f) * 1.1f;
                scrimAlpha = Math.max(0f, Math.min(0.88f, userDim + auto));
                scrimColor = 0xFF040812;
            } else {
                float userDim = Math.max(0f, Math.min(0.8f, st.wpDimDay / 100f));
                float auto = Math.max(0f, 0.55f - lum) * 0.9f;
                scrimAlpha = Math.max(0f, Math.min(0.85f, userDim + auto));
                scrimColor = 0xFFEEF3FA;
            }
            int a = Math.round(scrimAlpha * 255f * (wpAlpha / 255f));
            if (a > 0) c.drawRect(0, 0, W, H, fill.fill(ClusterPalette.setAlpha(scrimColor, a)));

            // Layer 4: edge vignette + top/bottom HUD eye-care scrim bands
            int edge = night ? 0x66000000 : 0x260F172A;
            ClusterShader vig = ClusterShader.radial(W * 0.5f, H * 0.5f, 780f, 0x00000000, edge);
            c.drawRect(0, 0, W, H, fill.fillShader(vig));
            int topC = night ? 0xB803060D : 0xCCF1F5F9;
            int botC = night ? 0xB803060D : 0xCCF1F5F9;
            ClusterShader topSh = shaders.linear(2, 0f, 0f, 0f, 58f, topC, 0x00000000 | (topC & 0x00FFFFFF));
            c.drawRect(0, 0, W, 58f, fill.fillShader(topSh));
            ClusterShader botSh = shaders.linear(3, 0f, H - 68f, 0f, H, 0x00000000 | (botC & 0x00FFFFFF), botC);
            c.drawRect(0, H - 68f, W, H, fill.fillShader(botSh));
        }

        // Subtle horizon hairline
        ClusterShader hl = ClusterShader.linear(80f, 50f, W - 80f, 50f,
                new int[]{ 0x00FFFFFF, night ? 0x3494C5FF : 0x220F172A, 0x00FFFFFF },
                new float[]{ 0f, 0.5f, 1f });
        c.drawLine(80f, 50f, W - 80f, 50f, stroke.strokeShader(hl, 1.2f));
    }

    private ClusterImage blurredWallpaper(ClusterImage wp, int radius) {
        if (blurredSrc == wp && blurredRadius == radius && blurredImg != null && blurredImg.valid()) {
            return blurredImg;
        }
        try {
            int[] px = backend.readPixels(wp);
            if (px == null || px.length < wp.width * wp.height) return wp;
            int[] blurred = WallpaperOptics.stackBlur(px, wp.width, wp.height, radius);
            blurredImg = backend.fromPixels(blurred, wp.width, wp.height);
            blurredSrc = wp;
            blurredRadius = radius;
            return blurredImg != null ? blurredImg : wp;
        } catch (Throwable t) {
            return wp;
        }
    }

    private float luminance(ClusterImage wp) {
        if (lumSrc == wp) return lumValue;
        try {
            int[] px = backend.readPixels(wp);
            lumValue = WallpaperOptics.averageLuminance(px, wp.width, wp.height);
        } catch (Throwable t) {
            lumValue = 0.5f;
        }
        lumSrc = wp;
        return lumValue;
    }

    private void drawImageCover(ClusterCanvas c, ClusterImage img, float dx, float dy, float dw, float dh, int alpha) {
        if (img == null || !img.valid()) return;
        float srcAsp = img.width / (float) img.height;
        float dstAsp = dw / dh;
        float sx, sy, sw, sh;
        if (srcAsp > dstAsp) {
            sh = img.height;
            sw = Math.max(1f, img.height * dstAsp);
            sx = (img.width - sw) * 0.5f;
            sy = 0f;
        } else {
            sw = img.width;
            sh = Math.max(1f, img.width / dstAsp);
            sx = 0f;
            sy = (img.height - sh) * 0.5f;
        }
        c.drawImage(img, sx, sy, sw, sh, dx, dy, dw, dh, alpha);
    }

    private void drawImageFit(ClusterCanvas c, ClusterImage img, float dx, float dy, float dw, float dh,
                              boolean cover, int alpha) {
        if (img == null || !img.valid()) return;
        if (cover) {
            drawImageCover(c, img, dx, dy, dw, dh, alpha);
            return;
        }
        float srcAsp = img.width / (float) img.height;
        float dstAsp = dw / dh;
        float fw, fh;
        if (srcAsp > dstAsp) {
            fw = dw;
            fh = dw / srcAsp;
        } else {
            fh = dh;
            fw = dh * srcAsp;
        }
        float lx = dx + (dw - fw) * 0.5f;
        float ty = dy + (dh - fh) * 0.5f;
        c.drawImage(img, 0f, 0f, img.width, img.height, lx, ty, fw, fh, alpha);
    }

    // ------------------------------------------------------------ PiP overlay
    private void drawPip(ClusterCanvas c, ClusterSceneState st, ClusterStyle style,
                         ClusterLayoutConfig layout, ClusterPalette pal) {
        ClusterImage bm = st.pipMapBitmap;
        if (bm == null || !bm.valid()) return;
        float srcAsp = bm.width / (float) bm.height;
        float x, y, w, h;
        boolean full = st.pipMode == 2;
        boolean cover;
        float radius;
        int alpha = full ? 255 : Math.round(Math.max(0.2f, Math.min(1f, st.pipOpacity)) * 255f);
        if (full) {
            x = 0; y = 0; w = W; h = H;
            cover = !st.pipHasCustomRegion;
            radius = 0f;
        } else if (st.pipMode == 1) {
            w = Math.max(160f, Math.min(W, st.pipW));
            h = Math.max(90f, Math.min(H, st.pipH));
            x = Math.max(0f, Math.min(W - w, st.pipX));
            y = Math.max(0f, Math.min(H - h, st.pipY));
            cover = !st.pipHasCustomRegion && st.pipCoverScale;
            radius = 20f;
        } else {
            // Adaptive: fit the captured region's exact aspect inside the style safe zone (zero crop)
            float[] safe = style.pipSafeRect(layout);
            if (safe == null || safe.length < 4) safe = new float[]{ 380f, 114f, 520f, 344f };
            float safeAsp = safe[2] / safe[3];
            if (srcAsp > safeAsp) {
                w = safe[2];
                h = safe[2] / srcAsp;
            } else {
                h = safe[3];
                w = safe[3] * srcAsp;
            }
            x = safe[0] + (safe[2] - w) * 0.5f;
            y = safe[1] + (safe[3] - h) * 0.5f;
            cover = false;
            radius = 20f;
        }
        c.save();
        if (radius > 0f) c.clipRoundRect(x, y, x + w, y + h, radius, radius);
        c.drawRect(x, y, x + w, y + h, fill.fill(ClusterPalette.setAlpha(0xFF060B14, alpha)));
        drawImageFit(c, bm, x, y, w, h, cover, alpha);
        if (full) {
            ClusterShader topSh = ClusterShader.vertical(0f, 64f, 0xC003060D, 0x0003060D);
            c.drawRect(0f, 0f, W, 64f, fill.fillShader(topSh));
            ClusterShader botSh = ClusterShader.vertical(H - 74f, H, 0x0003060D, 0xC003060D);
            c.drawRect(0f, H - 74f, W, H, fill.fillShader(botSh));
        }
        c.restore();
        if (radius > 0f) {
            c.drawRoundRect(x + 1.2f, y + 1.2f, x + w - 1.2f, y + h - 1.2f, radius, radius,
                    stroke.stroke(ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.65f : 0.45f), 2.4f));
        }
    }

    // ------------------------------------------------------------ edit overlay
    private void drawEditOverlay(ClusterCanvas c, ClusterLayoutConfig layout,
                                 ClusterWidgetId selected, ClusterPalette pal) {
        for (ClusterWidgetId id : ClusterWidgetId.values()) {
            if (id == ClusterWidgetId.BG_PIP_LAYER) continue;
            WidgetRect r = layout.get(id);
            if (r == null) continue;
            boolean sel = id == selected;
            c.drawRoundRect(r.x, r.y, r.x + r.w, r.y + r.h, 12f, 12f,
                    stroke.stroke(sel ? 0xFFF59E0B : ClusterPalette.withAlpha(pal.accent, r.visible ? 0.55f : 0.25f),
                            sel ? 3f : 1.6f));
            if (sel) c.drawCircle(r.x + r.w, r.y + r.h, 10f, fill.fill(0xFFF59E0B));
        }
    }
}
