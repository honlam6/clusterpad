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
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 100% original ClusterPad v5.0 flagship 1280x480 Android Canvas render engine.
 * Supports 4 distinct borderless luxury automotive styles:
 *   1. Horizon Pro (星际视界 — Open 3D road horizon + sculptural speed)
 *   2. Taycan Chrono (泰坎双环 — 60-tick precision optical twin dials)
 *   3. Aurora Wing (极光翼境 — Symmetric aerodynamic wing bars + centered hero speed)
 *   4. Vinyl Stage (黑胶剧场 — Realistic spinning vinyl record + cinema lyrics)
 * All 12 widgets remain individually movable, resizable, scalable, and toggleable.
 */
public final class ClusterRenderEngine {
    public static final int W = 1280;
    public static final int H = 480;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final RectF rf2 = new RectF();
    private final Rect srcR = new Rect();
    private final Path path = new Path();

    private final Typeface tfBold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private final Typeface tfNormal = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);

    // Static 1280x480 backdrop cache (rebuilt only when theme, mood color, style, or wallpaper changes)
    private Bitmap bgCache;
    private Canvas bgCanvas;
    private boolean bgCacheValid = false;
    private boolean bgCacheNight = true;
    private int bgCacheMood = 0;
    private boolean bgCacheVinyl = false;
    private Bitmap bgCacheWallpaper = null;
    private int bgCacheWpAlpha = -1;

    public ClusterRenderEngine() {
        pFill.setStyle(Paint.Style.FILL);
        pStroke.setStyle(Paint.Style.STROKE);
        pStroke.setStrokeCap(Paint.Cap.ROUND);
        pStroke.setStrokeJoin(Paint.Join.ROUND);
        pText.setSubpixelText(true);
    }

    public void render(Canvas c, ClusterSceneState st, ClusterLayoutConfig layout) {
        if (c == null || st == null || layout == null) return;
        VehicleSignals sig = st.signals != null ? st.signals : VehicleSignals.empty();
        boolean night = st.effectiveNight();
        ClusterPalette pal = ClusterPalette.of(night);

        // 1. Cinema backdrop + custom wallpaper / PiP map
        drawCinemaBackdrop(c, st, sig, pal, layout);

        // 2. Aurora Wing symmetric wing bars (decorative ambient wings when in Aurora Wing style)
        if (layout.isAuroraWing()) {
            drawAeroWingBars(c, true, Math.min(1f, Math.abs(sig.powerKw) / 80f),
                    sig.powerKw < -0.2f ? pal.regen : pal.accent, night);
            drawAeroWingBars(c, false, Math.min(1f, sig.speedKmh / 140f),
                    (st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit) ? pal.danger : pal.accent, night);
        }

        // 3. Top Tell-tale & Status Bar
        WidgetRect rTell = layout.get(ClusterWidgetId.TELLTALE_BAR);
        if (rTell != null && rTell.visible) drawTelltaleBar(c, sig, pal, rTell);
        WidgetRect rStat = layout.get(ClusterWidgetId.STATUS_BAR);
        if (rStat != null && rStat.visible) drawStatusBar(c, st, sig, pal, rStat);

        // 4. Car Stage (automatically yields to live PiP screen cast when active)
        WidgetRect rCar = layout.get(ClusterWidgetId.CAR_STAGE);
        boolean pipActive = (st.pipMapBitmap != null && !st.pipMapBitmap.isRecycled());
        if (rCar != null && rCar.visible && !pipActive) drawCarStage(c, st, sig, pal, rCar);

        // 5. Speed & Power
        WidgetRect rSpd = layout.get(ClusterWidgetId.SPEED_CLUSTER);
        if (rSpd != null && rSpd.visible) {
            if (layout.isDualArc()) drawPrecisionSpeedDial(c, st, sig, pal, rSpd);
            else drawSculpturalSpeed(c, st, sig, pal, rSpd, layout.isAuroraWing());
        }

        WidgetRect rPwr = layout.get(ClusterWidgetId.POWER_GAUGE);
        if (rPwr != null && rPwr.visible) {
            if (layout.isDualArc()) drawPrecisionPowerDial(c, sig, pal, rPwr);
            else drawPowerRibbon(c, sig, pal, rPwr);
        }

        // 6. Battery / Range / Charging
        WidgetRect rBat = layout.get(ClusterWidgetId.BATTERY_RANGE);
        if (rBat != null && rBat.visible) drawBatteryRange(c, sig, pal, rBat);

        // 7. Gear & Traffic/Limit
        WidgetRect rGear = layout.get(ClusterWidgetId.GEAR_STRIP);
        if (rGear != null && rGear.visible) drawGearStrip(c, sig, pal, rGear);
        WidgetRect rTraf = layout.get(ClusterWidgetId.TRAFFIC_LIMIT);
        if (rTraf != null && rTraf.visible) drawTrafficLimit(c, st, sig, pal, rTraf);

        // 8. Nav Card
        WidgetRect rNav = layout.get(ClusterWidgetId.NAV_CARD);
        if (rNav != null && rNav.visible) drawFloatingNav(c, st, pal, rNav);

        // 9. Media & Lyrics (Vinyl disc stage when Vinyl preset, soft floating card otherwise)
        WidgetRect rMed = layout.get(ClusterWidgetId.MEDIA_LYRIC);
        if (rMed != null && rMed.visible) {
            if (layout.isVinylStage()) drawVinylMediaStage(c, st, pal, rMed);
            else drawMediaLyric(c, st, pal, rMed);
        }

        // 10. Trip / TPMS / Electrical card
        WidgetRect rTrip = layout.get(ClusterWidgetId.TRIP_TPMS_CARD);
        if (rTrip != null && rTrip.visible) drawTripTpmsCard(c, st, sig, pal, rTrip);

        // 11. High-priority safety alert banner
        List<VehicleSignals.SafetyAlert> alerts = sig.activeAlerts();
        if (!alerts.isEmpty()) drawSafetyBanner(c, alerts.get(0), pal, layout);

        // 12. Interactive WYSIWYG edit overlay
        if (st.editMode) drawEditOverlay(c, layout, st.selectedWidget, pal);
    }

    private void drawCinemaBackdrop(Canvas c, ClusterSceneState st, VehicleSignals sig,
                                    ClusterPalette pal, ClusterLayoutConfig layout) {
        int moodCol = sig.powerKw < -1f ? pal.regen
                : (sig.driveMode == 3 ? pal.warn : (layout.isVinylStage() ? 0xFF8B5CF6 : pal.accent));
        boolean vinyl = layout.isVinylStage();
        WidgetRect bgR = layout.get(ClusterWidgetId.BG_PIP_LAYER);
        Bitmap wp = (bgR != null && bgR.visible && st.wallpaperBitmap != null && !st.wallpaperBitmap.isRecycled())
                ? st.wallpaperBitmap : null;
        int wpAlpha = (bgR != null && wp != null) ? Math.round(bgR.alpha * 255) : -1;

        boolean needRebuild = !bgCacheValid || bgCache == null || bgCache.isRecycled()
                || bgCacheNight != pal.isNight || bgCacheMood != moodCol
                || bgCacheVinyl != vinyl || bgCacheWallpaper != wp || bgCacheWpAlpha != wpAlpha;

        if (needRebuild) {
            try {
                if (bgCache == null || bgCache.isRecycled()) {
                    bgCache = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
                    bgCanvas = new Canvas(bgCache);
                }
                renderBackdropInto(bgCanvas, pal, moodCol, vinyl, bgR, wp, wpAlpha);
                bgCacheNight = pal.isNight;
                bgCacheMood = moodCol;
                bgCacheVinyl = vinyl;
                bgCacheWallpaper = wp;
                bgCacheWpAlpha = wpAlpha;
                bgCacheValid = true;
            } catch (Throwable ignored) {
                bgCacheValid = false;
                renderBackdropInto(c, pal, moodCol, vinyl, bgR, wp, wpAlpha);
            }
        }
        if (bgCacheValid && bgCache != null && !bgCache.isRecycled()) {
            c.drawBitmap(bgCache, 0, 0, null);
        }

        if (bgR != null && bgR.visible && st.pipMapBitmap != null && !st.pipMapBitmap.isRecycled()) {
            pFill.setShader(null);
            pFill.setAlpha(255);
            pFill.setFilterBitmap(true);
            pFill.setDither(true);
            if (st.pipFullScreen) {
                rf.set(0f, 0f, W, H);
                drawAspectAdaptedBitmap(c, st.pipMapBitmap, rf, st.pipCoverScale);
                // Subtle top/bottom HUD readability scrims for full-screen casting
                pFill.setShader(new LinearGradient(0, 0, 0, 62f,
                        0xB803060D, 0x0003060D, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, W, 62f, pFill);
                pFill.setShader(new LinearGradient(0, H - 72f, 0, H,
                        0x0003060D, 0xB803060D, Shader.TileMode.CLAMP));
                c.drawRect(0, H - 72f, W, H, pFill);
                pFill.setShader(null);
            } else {
                WidgetRect carR = layout.get(ClusterWidgetId.CAR_STAGE);
                if (carR != null) {
                    rf.set(carR.x, carR.y, carR.x + carR.w, carR.y + carR.h);
                    c.save();
                    path.reset();
                    path.addRoundRect(rf, 20f, 20f, Path.Direction.CW);
                    c.clipPath(path);
                    pFill.setColor(0xFF060B14);
                    c.drawRect(rf, pFill);
                    drawAspectAdaptedBitmap(c, st.pipMapBitmap, rf, st.pipCoverScale);
                    c.restore();
                    pStroke.setShader(null);
                    pStroke.setStrokeWidth(2f);
                    pStroke.setColor(ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.55f : 0.40f));
                    c.drawRoundRect(rf, 20f, 20f, pStroke);
                }
            }
        }
    }

    /** Aspect-ratio-preserving high-quality bilinear draw (zero distortion for full-screen or cropped cast). */
    private void drawAspectAdaptedBitmap(Canvas c, Bitmap bm, RectF dst, boolean cover) {
        int bw = bm.getWidth(), bh = bm.getHeight();
        float dw = dst.width(), dh = dst.height();
        if (bw <= 0 || bh <= 0 || dw <= 1f || dh <= 1f) return;
        float srcAsp = bw / (float) bh;
        float dstAsp = dw / dh;
        pFill.setShader(null);
        pFill.setAlpha(255);
        pFill.setFilterBitmap(true);
        if (cover) {
            if (srcAsp > dstAsp) {
                int cropW = Math.max(1, Math.round(bh * dstAsp));
                int x0 = Math.max(0, (bw - cropW) / 2);
                srcR.set(x0, 0, Math.min(bw, x0 + cropW), bh);
            } else {
                int cropH = Math.max(1, Math.round(bw / dstAsp));
                int y0 = Math.max(0, (bh - cropH) / 2);
                srcR.set(0, y0, bw, Math.min(bh, y0 + cropH));
            }
            c.drawBitmap(bm, srcR, dst, pFill);
        } else {
            srcR.set(0, 0, bw, bh);
            float fw, fh;
            if (srcAsp > dstAsp) {
                fw = dw;
                fh = dw / srcAsp;
            } else {
                fh = dh;
                fw = dh * srcAsp;
            }
            float lx = dst.left + (dw - fw) * 0.5f;
            float ty = dst.top + (dh - fh) * 0.5f;
            rf2.set(lx, ty, lx + fw, ty + fh);
            c.drawBitmap(bm, srcR, rf2, pFill);
        }
    }

    private void renderBackdropInto(Canvas c, ClusterPalette pal, int moodCol, boolean vinyl,
                                    WidgetRect bgR, Bitmap wp, int wpAlpha) {
        int top = pal.isNight ? 0xFF03060D : 0xFFE2EAF4;
        int mid = pal.isNight ? 0xFF070E1C : 0xFFEEF3FA;
        int bot = pal.isNight ? 0xFF03070F : 0xFFDAE4F0;
        pFill.setShader(new LinearGradient(0, 0, 0, H, new int[] { top, mid, bot },
                new float[] { 0f, 0.48f, 1f }, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, pFill);
        pFill.setShader(null);

        float gx = vinyl ? 240f : W * 0.5f;
        float gy = vinyl ? 210f : H * 0.58f;
        pFill.setShader(new RadialGradient(gx, gy, 540f,
                ClusterPalette.withAlpha(moodCol, pal.isNight ? 0.24f : 0.13f),
                0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, pFill);
        pFill.setShader(null);

        if (wp != null && bgR != null) {
            pFill.setAlpha(wpAlpha);
            srcR.set(0, 0, wp.getWidth(), wp.getHeight());
            rf.set(bgR.x, bgR.y, bgR.x + bgR.w, bgR.y + bgR.h);
            c.drawBitmap(wp, srcR, rf, pFill);
            pFill.setAlpha(255);
            pFill.setColor(pal.isNight ? 0xAA040812 : 0xB8EEF3FA);
            c.drawRect(0, 0, W, H, pFill);
        }

        drawHairlineH(c, 80, W - 80, 50, pal.isNight);
    }

    private void drawHairlineH(Canvas c, float x1, float x2, float y, boolean night) {
        int mid = night ? 0x3494C5FF : 0x220F172A;
        pStroke.setStrokeWidth(1f);
        pStroke.setShader(new LinearGradient(x1, y, x2, y,
                new int[] { 0x00FFFFFF, mid, 0x00FFFFFF }, new float[] { 0f, 0.5f, 1f }, Shader.TileMode.CLAMP));
        c.drawLine(x1, y, x2, y, pStroke);
        pStroke.setShader(null);
    }

    /** Soft borderless floating frosted panel — zero harsh cyan outline! */
    private void drawSoftGlass(Canvas c, WidgetRect r, ClusterPalette pal, float rad) {
        rf.set(r.x, r.y, r.x + r.w, r.y + r.h);
        int topC = pal.isNight ? ClusterPalette.withAlpha(0x14FFFFFF, r.alpha) : ClusterPalette.withAlpha(0xD8FFFFFF, r.alpha);
        int botC = pal.isNight ? ClusterPalette.withAlpha(0x06FFFFFF, r.alpha) : ClusterPalette.withAlpha(0xA6F8FAFC, r.alpha);
        pFill.setShader(new LinearGradient(r.x, r.y, r.x, r.y + r.h, topC, botC, Shader.TileMode.CLAMP));
        c.drawRoundRect(rf, rad, rad, pFill);
        pFill.setShader(null);

        // Subtle top specular rim only
        int rim = pal.isNight ? 0x30FFFFFF : 0xE6FFFFFF;
        pStroke.setStrokeWidth(1f);
        pStroke.setShader(new LinearGradient(r.x + rad, r.y, r.x + r.w - rad, r.y,
                new int[] { 0x00FFFFFF, rim, 0x00FFFFFF }, new float[] { 0f, 0.5f, 1f }, Shader.TileMode.CLAMP));
        c.drawLine(r.x + rad, r.y + 0.5f, r.x + r.w - rad, r.y + 0.5f, pStroke);
        pStroke.setShader(null);
    }

    private void drawAeroWingBars(Canvas c, boolean left, float frac, int colActive, boolean night) {
        // Smooth swept cockpit aurora wing (22 non-overlapping perpendicular bars along a curved spine)
        int segs = 22;
        int litCount = Math.round(segs * Math.max(0f, Math.min(1f, frac)));
        float x0 = left ? 44f : (W - 44f);
        float x1 = left ? 336f : (W - 336f);
        float y0 = 178f;
        float y1 = 76f;
        float dir = left ? 1f : -1f;

        // Soft glowing spine track
        pStroke.setShader(null);
        pStroke.setStrokeWidth(2.5f);
        pStroke.setColor(night ? 0x22FFFFFF : 0x1E0F172A);
        c.drawLine(x0, y0, x1, y1, pStroke);

        if (litCount > 0) {
            float tf = Math.min(1f, litCount / (float) segs);
            float lx = x0 + (x1 - x0) * tf;
            float ly = y0 + (y1 - y0) * tf;
            pStroke.setStrokeWidth(12f);
            pStroke.setColor(ClusterPalette.withAlpha(colActive, night ? 0.22f : 0.14f));
            c.drawLine(x0, y0, lx, ly, pStroke);
            pStroke.setStrokeWidth(4.5f);
            pStroke.setColor(colActive);
            c.drawLine(x0, y0, lx, ly, pStroke);
        }

        // Crisp non-overlapping angled chevron ticks rising cleanly above the spine
        for (int i = 0; i < segs; i++) {
            float t = i / (float) (segs - 1);
            float bx = x0 + (x1 - x0) * t;
            float by = y0 + (y1 - y0) * t;
            float h = 8f + t * 14f;
            boolean lit = i < litCount;
            pStroke.setStrokeWidth(lit ? 4.2f : 2.6f);
            pStroke.setColor(lit ? ClusterPalette.withAlpha(colActive, 0.65f + 0.35f * t)
                    : (night ? 0x26FFFFFF : 0x220F172A));
            c.drawLine(bx, by - 4f, bx - dir * 5f, by - 4f - h, pStroke);
        }
    }

    private void drawTelltaleBar(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float cy = r.y + r.h * 0.5f;
        drawTurnChevron(c, r.x + 16, cy, true, sig.hasLamp(VehicleSignals.LAMP_TURN_LEFT), pal);
        drawTurnChevron(c, r.x + r.w - 16, cy, false, sig.hasLamp(VehicleSignals.LAMP_TURN_RIGHT), pal);

        List<String> labels = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        if (sig.hasLamp(VehicleSignals.LAMP_READY))            { labels.add("READY"); colors.add(pal.regen); }
        if (sig.hasLamp(VehicleSignals.LAMP_LOW_BEAM))         { labels.add("近光");   colors.add(pal.regen); }
        if (sig.hasLamp(VehicleSignals.LAMP_HIGH_BEAM))        { labels.add("远光");   colors.add(pal.accent); }
        if (sig.hasLamp(VehicleSignals.LAMP_FRONT_FOG) || sig.hasLamp(VehicleSignals.LAMP_REAR_FOG)) { labels.add("雾灯"); colors.add(pal.warn); }
        if (sig.hasLamp(VehicleSignals.LAMP_EPB_WORK))         { labels.add("EPB");   colors.add(pal.danger); }
        if (sig.hasLamp(VehicleSignals.LAMP_AVH_WORK))         { labels.add("HOLD");  colors.add(pal.regen); }
        if (sig.hasLamp(VehicleSignals.LAMP_SEATBELT_DRV) || sig.hasLamp(VehicleSignals.LAMP_SEATBELT_PSG)) { labels.add("安全带"); colors.add(pal.danger); }
        if (sig.hasLamp(VehicleSignals.LAMP_ABS))              { labels.add("ABS");   colors.add(pal.warn); }
        if (sig.hasLamp(VehicleSignals.LAMP_AIRBAG))           { labels.add("SRS");   colors.add(pal.danger); }
        if (sig.hasLamp(VehicleSignals.LAMP_TPMS))             { labels.add("胎压");   colors.add(pal.warn); }
        if (sig.hasLamp(VehicleSignals.LAMP_ESC_OFF))          { labels.add("ESC关"); colors.add(pal.warn); }
        if (sig.hasLamp(VehicleSignals.LAMP_POWER_LIMIT))      { labels.add("限功率"); colors.add(pal.warn); }
        if (sig.hasLamp(VehicleSignals.LAMP_CHRG_LINE))        { labels.add("已插枪"); colors.add(pal.accent); }
        if (sig.hasLamp(VehicleSignals.LAMP_BATT_HEAT))        { labels.add("加热");   colors.add(pal.warn); }
        if (sig.hasLamp(VehicleSignals.LAMP_BRAKE_RED) || sig.hasLamp(VehicleSignals.LAMP_BRAKE_EBD)) { labels.add("制动故障"); colors.add(pal.danger); }

        if (labels.isEmpty()) return;
        pText.setTypeface(tfBold);
        pText.setTextSize(12.5f * r.scale);
        pText.setTextAlign(Paint.Align.CENTER);
        float gap = 8f, totalW = 0f;
        float[] widths = new float[labels.size()];
        for (int i = 0; i < labels.size(); i++) {
            widths[i] = pText.measureText(labels.get(i)) + 18f;
            totalW += widths[i] + (i > 0 ? gap : 0f);
        }
        float cx = r.x + r.w * 0.5f - totalW * 0.5f;
        for (int i = 0; i < labels.size(); i++) {
            float pw = widths[i];
            if (cx + pw > r.x + r.w - 44) break;
            int col = colors.get(i);
            rf.set(cx, cy - 11f, cx + pw, cy + 11f);
            pFill.setColor(ClusterPalette.withAlpha(col, pal.isNight ? 0.18f : 0.12f));
            c.drawRoundRect(rf, 11f, 11f, pFill);
            pText.setColor(col);
            c.drawText(labels.get(i), cx + pw * 0.5f, cy + 4.5f, pText);
            cx += pw + gap;
        }
    }

    private void drawTurnChevron(Canvas c, float cx, float cy, boolean left, boolean on, ClusterPalette pal) {
        if (on) {
            pFill.setColor(0x4622C55E);
            c.drawCircle(cx, cy, 16f, pFill);
        }
        path.reset();
        float dir = left ? -1f : 1f;
        path.moveTo(cx + dir * 13f, cy);
        path.lineTo(cx - dir * 1f, cy - 10f);
        path.lineTo(cx - dir * 1f, cy - 4.5f);
        path.lineTo(cx - dir * 12f, cy - 4.5f);
        path.lineTo(cx - dir * 12f, cy + 4.5f);
        path.lineTo(cx - dir * 1f, cy + 4.5f);
        path.lineTo(cx - dir * 1f, cy + 10f);
        path.close();
        pFill.setColor(on ? 0xFF22C55E : ClusterPalette.withAlpha(pal.textMuted, 0.20f));
        c.drawPath(path, pFill);
    }

    private void drawStatusBar(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float cy = r.y + r.h * 0.5f;
        pFill.setColor(st.clusterConnected ? pal.regen : pal.textMuted);
        c.drawCircle(r.x + 12f, cy, 4f, pFill);
        pText.setTypeface(tfNormal);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(12f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText(st.liveFps > 0 ? (st.liveFps + "fps") : "CPv5", r.x + 22f, cy + 4f, pText);

        pText.setTextAlign(Paint.Align.RIGHT);
        pText.setTextSize(14f * r.scale);
        pText.setColor(pal.textSecondary);
        if (st.outsideTempText != null) c.drawText(st.outsideTempText, r.x + r.w - 68f, cy + 5.5f, pText);

        pText.setTypeface(tfBold);
        pText.setTextSize(17f * r.scale);
        pText.setColor(pal.textPrimary);
        String t = sig.clockValid ? String.format(Locale.US, "%02d:%02d", sig.clockHour, sig.clockMin) : "--:--";
        c.drawText(t, r.x + r.w - 4f, cy + 6f, pText);
    }

    /** Borderless sculptural giant speed readout (Horizon Pro / Aurora Wing / Vinyl Stage). */
    private void drawSculpturalSpeed(Canvas c, ClusterSceneState st, VehicleSignals sig,
                                     ClusterPalette pal, WidgetRect r, boolean centered) {
        boolean over = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        float cx = centered ? (r.x + r.w * 0.5f) : (r.x + 16f);
        if (pal.isNight) {
            pFill.setShader(new RadialGradient(r.x + r.w * 0.5f, r.y + r.h * 0.5f, r.w * 0.48f,
                    ClusterPalette.withAlpha(over ? pal.danger : pal.accent, 0.16f), 0x00000000, Shader.TileMode.CLAMP));
            c.drawRect(r.x, r.y, r.x + r.w, r.y + r.h, pFill);
            pFill.setShader(null);
        }
        pText.setTypeface(tfBold);
        pText.setTextAlign(centered ? Paint.Align.CENTER : Paint.Align.LEFT);
        pText.setTextSize(Math.min(118f, r.h * 0.70f) * r.scale);
        pText.setColor(over ? pal.danger : pal.textPrimary);
        c.drawText(String.valueOf(sig.speedKmh), cx, r.y + r.h * 0.72f, pText);

        pText.setTypeface(tfNormal);
        pText.setTextSize(17f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText("km/h", centered ? cx : (cx + 6f), r.y + r.h * 0.90f, pText);
    }

    /** 60-tick Precision Optical Chronograph Dial (Taycan Chrono). */
    private void drawPrecisionSpeedDial(Canvas c, ClusterSceneState st, VehicleSignals sig,
                                        ClusterPalette pal, WidgetRect r) {
        boolean over = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        drawPrecisionDial(c, r.x + r.w * 0.5f, r.y + r.h * 0.52f, Math.min(r.w, r.h) * 0.44f,
                0f, 140f, sig.speedKmh, 0f, String.valueOf(sig.speedKmh), "km/h",
                st.navSpeedLimit > 0 ? ("LIMIT " + st.navSpeedLimit) : ("ODO " + sig.odoKm),
                20, over ? pal.danger : pal.accent, pal.regen, pal, r.scale);
    }

    private void drawPrecisionPowerDial(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawPrecisionDial(c, r.x + r.w * 0.5f, r.y + r.h * 0.52f, Math.min(r.w, r.h) * 0.44f,
                -30f, 90f, sig.powerKw, 0f,
                sig.powerValid ? String.format(Locale.US, "%+.0f", sig.powerKw) : "--", "kW",
                sig.charging ? "CHARGING" : (sig.powerKw < -0.2f ? "REGEN" : "POWER"),
                30, sig.driveMode == 3 ? pal.warn : pal.accent, pal.regen, pal, r.scale);
    }

    private void drawPrecisionDial(Canvas c, float cx, float cy, float R,
                                   float minVal, float maxVal, float value, float zeroVal,
                                   String bigText, String unit, String subLabel, int majorStep,
                                   int accentCol, int negCol, ClusterPalette pal, float scale) {
        // Recessed optical dial backdrop
        pFill.setShader(new RadialGradient(cx, cy, R * 1.05f,
                new int[] {
                        pal.isNight ? 0xAA0C1628 : 0xE0FFFFFF,
                        pal.isNight ? 0xD2060C18 : 0xDCECF2FA,
                        pal.isNight ? 0x3078A5DC : 0x4094A3B8,
                        0x00000000
                }, new float[] { 0f, 0.78f, 0.94f, 1f }, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, R * 1.05f, pFill);
        pFill.setShader(null);

        // Metallic outer hairline bezel
        pStroke.setStrokeWidth(1.5f);
        pStroke.setColor(pal.isNight ? 0x447DD3FC : 0x5564748B);
        c.drawCircle(cx, cy, R, pStroke);

        // 60 precision ticks (Android Canvas: 0 deg = 3 o'clock, clockwise positive; 135 -> +270 deg)
        float startDeg = 135f, sweepDeg = 270f;
        for (int i = 0; i <= 60; i++) {
            float frac = i / 60f;
            double rad = Math.toRadians(startDeg + frac * sweepDeg);
            boolean major = (i % 5 == 0);
            float rOut = R - 8f;
            float rIn = major ? (R - 20f) : (R - 14f);
            float tVal = minVal + frac * (maxVal - minVal);
            boolean lit = (value >= zeroVal) ? (tVal >= zeroVal && tVal <= value) : (tVal <= zeroVal && tVal >= value);
            pStroke.setStrokeWidth(lit ? (major ? 2.4f : 1.4f) : (major ? 1.6f : 1.0f));
            pStroke.setColor(lit ? (value < zeroVal ? negCol : accentCol)
                    : (pal.isNight ? (major ? 0x60FFFFFF : 0x26FFFFFF) : (major ? 0x660F172A : 0x240F172A)));
            c.drawLine(cx + (float) Math.cos(rad) * rIn, cy + (float) Math.sin(rad) * rIn,
                       cx + (float) Math.cos(rad) * rOut, cy + (float) Math.sin(rad) * rOut, pStroke);
        }

        // Radial scale numbers
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTextSize(11f * scale);
        pText.setColor(pal.textMuted);
        for (int v = Math.round(minVal); v <= Math.round(maxVal); v += majorStep) {
            float frac = (v - minVal) / (maxVal - minVal);
            double rad = Math.toRadians(startDeg + frac * sweepDeg);
            float rNum = R - 32f;
            c.drawText(String.valueOf(v), cx + (float) Math.cos(rad) * rNum, cy + (float) Math.sin(rad) * rNum + 4f, pText);
        }

        // Luminous sweep arc + glowing laser pointer
        float clamped = Math.max(minVal, Math.min(maxVal, value));
        float zAng = startDeg + ((zeroVal - minVal) / (maxVal - minVal)) * sweepDeg;
        float vAng = startDeg + ((clamped - minVal) / (maxVal - minVal)) * sweepDeg;
        int swCol = value < zeroVal ? negCol : accentCol;
        float arcR = R - 14f;
        rf.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR);
        pStroke.setStrokeWidth(11f);
        pStroke.setColor(ClusterPalette.withAlpha(swCol, pal.isNight ? 0.22f : 0.14f));
        c.drawArc(rf, zAng, vAng - zAng, false, pStroke);
        pStroke.setStrokeWidth(4.5f);
        pStroke.setColor(swCol);
        c.drawArc(rf, zAng, vAng - zAng, false, pStroke);

        double tipRad = Math.toRadians(vAng);
        float nx1 = cx + (float) Math.cos(tipRad) * (R - 26f);
        float ny1 = cy + (float) Math.sin(tipRad) * (R - 26f);
        float nx2 = cx + (float) Math.cos(tipRad) * (R - 3f);
        float ny2 = cy + (float) Math.sin(tipRad) * (R - 3f);
        pStroke.setStrokeWidth(7.5f);
        pStroke.setColor(ClusterPalette.withAlpha(swCol, pal.isNight ? 0.50f : 0.32f));
        c.drawLine(nx1, ny1, nx2, ny2, pStroke);
        pStroke.setStrokeWidth(2.8f);
        pStroke.setColor(0xFFFFFFFF);
        c.drawLine(nx1, ny1, nx2, ny2, pStroke);
        pFill.setColor(0xFFFFFFFF);
        c.drawCircle(nx2, ny2, 2.2f, pFill);

        // Subtle inner optical ring
        pStroke.setStrokeWidth(1f);
        pStroke.setColor(pal.isNight ? 0x20FFFFFF : 0x180F172A);
        c.drawCircle(cx, cy, R - 44f, pStroke);

        // Center readout (clean vertical hierarchy with generous breathing room)
        pText.setTypeface(tfBold);
        float bigSp = (bigText != null && bigText.length() >= 4) ? 50f : 60f;
        pText.setTextSize(bigSp * scale);
        pText.setColor(pal.textPrimary);
        c.drawText(bigText, cx, cy + 8f, pText);
        pText.setTypeface(tfNormal);
        pText.setTextSize(14f * scale);
        pText.setColor(pal.textSecondary);
        c.drawText(unit, cx, cy + 32f, pText);
        pText.setTextSize(12f * scale);
        pText.setColor(pal.textMuted);
        c.drawText(subLabel, cx, cy + Math.max(58f, R * 0.64f), pText);
    }

    /** Borderless luminous power ribbon. */
    private void drawPowerRibbon(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float px = r.x + 16f, pw = r.w - 32f, py = r.y + 26f;
        pText.setTypeface(tfNormal);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(13f * r.scale);
        pText.setColor(pal.textMuted);
        String pLabel = sig.charging ? "充电功率" : (sig.powerKw < -0.2f ? "动能回收" : "实时功率");
        c.drawText(pLabel, px, py, pText);

        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.RIGHT);
        pText.setTextSize(20f * r.scale);
        pText.setColor(pCol);
        c.drawText(sig.powerValid ? String.format(Locale.US, "%+.1f kW", sig.powerKw) : "-- kW", px + pw, py, pText);

        float by = py + 14f, zx = px + pw * 0.28f;
        rf.set(px, by, px + pw, by + 7f);
        pFill.setColor(pal.trackBg);
        c.drawRoundRect(rf, 3.5f, 3.5f, pFill);
        if (sig.powerKw < -0.1f) {
            float fw = pw * 0.28f * Math.min(1f, -sig.powerKw / 30f);
            rf.set(zx - fw, by, zx, by + 7f);
            pFill.setColor(pal.regen);
            c.drawRoundRect(rf, 3.5f, 3.5f, pFill);
        } else if (sig.powerKw > 0.1f) {
            float fw = pw * 0.72f * Math.min(1f, sig.powerKw / 90f);
            rf.set(zx, by, zx + fw, by + 7f);
            pFill.setColor(pCol);
            c.drawRoundRect(rf, 3.5f, 3.5f, pFill);
        }
        pFill.setColor(pal.textPrimary);
        c.drawRect(zx - 1f, by - 3f, zx + 1f, by + 10f, pFill);
        drawHairlineH(c, px, px + pw, r.y + r.h - 4f, pal.isNight);
    }

    /** Borderless minimal battery & range readout. */
    private void drawBatteryRange(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float bx = r.x + 16f, bw = r.w - 32f;
        int socCol = sig.charging ? pal.regen : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(34f * r.scale);
        pText.setColor(pal.textPrimary);
        String rStr = sig.rangeKm + " km";
        c.drawText(rStr, bx, r.y + 38f, pText);

        pText.setTextAlign(Paint.Align.RIGHT);
        pText.setTextSize(26f * r.scale);
        pText.setColor(socCol);
        c.drawText(sig.socPct + "%", bx + bw, r.y + 36f, pText);

        float by = r.y + 52f;
        rf.set(bx, by, bx + bw, by + 8f);
        pFill.setColor(pal.trackBg);
        c.drawRoundRect(rf, 4f, 4f, pFill);
        float frac = Math.max(0f, Math.min(1f, sig.socPct / 100f));
        if (frac > 0.01f) {
            rf.set(bx, by, bx + bw * frac, by + 8f);
            pFill.setShader(new LinearGradient(bx, by, bx + bw, by, pal.regen, pal.accent, Shader.TileMode.CLAMP));
            c.drawRoundRect(rf, 4f, 4f, pFill);
            pFill.setShader(null);
        }

        pText.setTypeface(tfNormal);
        pText.setTextSize(13f * r.scale);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setColor(pal.textMuted);
        if (sig.charging) {
            c.drawText(String.format(Locale.US, "直流快充 %.1f kW · 剩 %d 分", Math.abs(sig.powerKw), sig.chargeRemainMin),
                    bx, r.y + r.h - 10f, pText);
        } else {
            c.drawText(sig.voltageV + "V · " + sig.currentA + "A", bx, r.y + r.h - 10f, pText);
            pText.setTextAlign(Paint.Align.RIGHT);
            c.drawText("ODO " + sig.odoKm + " km", bx + bw, r.y + r.h - 10f, pText);
        }
    }

    private void drawGearStrip(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawSoftGlass(c, r, pal, 19f);
        char[] gears = { 'P', 'R', 'N', 'D' };
        float cy = r.y + r.h * 0.5f;
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < 4; i++) {
            boolean act = sig.gear == gears[i];
            float cx = r.x + 26f + i * 32f;
            if (act) {
                rf.set(cx - 13f, cy - 11f, cx + 13f, cy + 11f);
                pFill.setColor(gears[i] == 'R' ? pal.danger : pal.accent);
                c.drawRoundRect(rf, 8f, 8f, pFill);
                pText.setColor(0xFFFFFFFF);
                pText.setTextSize(16f * r.scale);
            } else {
                pText.setColor(pal.textMuted);
                pText.setTextSize(14f * r.scale);
            }
            c.drawText(String.valueOf(gears[i]), cx, cy + 5.5f, pText);
        }
        String mode = sig.driveModeLabel();
        int mCol = sig.driveMode == 3 ? pal.warn : (sig.driveMode == 1 ? pal.regen : pal.accent);
        pText.setTextSize(12f * r.scale);
        pText.setColor(mCol);
        c.drawText(mode, r.x + r.w - 36f, cy + 4.5f, pText);
    }

    private void drawTrafficLimit(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawSoftGlass(c, r, pal, 19f);
        float cy = r.y + r.h * 0.5f;
        if (st.trafficLightActive) {
            int lc = st.trafficLightColor == 1 ? pal.danger : (st.trafficLightColor == 2 ? pal.regen : pal.warn);
            pFill.setColor(lc);
            c.drawCircle(r.x + 20f, cy, 6.5f, pFill);
            pText.setTypeface(tfBold);
            pText.setTextAlign(Paint.Align.LEFT);
            pText.setTextSize(15f * r.scale);
            pText.setColor(lc);
            c.drawText((st.trafficLightColor == 1 ? "红灯 " : "绿灯 ") + st.trafficLightSec + "s", r.x + 34f, cy + 5.5f, pText);
        } else {
            pText.setTypeface(tfNormal);
            pText.setTextAlign(Paint.Align.LEFT);
            pText.setTextSize(13f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText("路况畅通", r.x + 18f, cy + 4.5f, pText);
        }
        if (st.navSpeedLimit > 0) {
            float sx = r.x + r.w - 22f;
            pFill.setColor(0xFFFFFFFF);
            c.drawCircle(sx, cy, 13f, pFill);
            pStroke.setStrokeWidth(2.8f);
            pStroke.setColor(0xFFE11D48);
            c.drawCircle(sx, cy, 12f, pStroke);
            pText.setTypeface(tfBold);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setTextSize(12f * r.scale);
            pText.setColor(sig.speedKmh > st.navSpeedLimit ? 0xFFE11D48 : 0xFF0F172A);
            c.drawText(String.valueOf(st.navSpeedLimit), sx, cy + 4.5f, pText);
        }
    }

    private void drawFloatingNav(Canvas c, ClusterSceneState st, ClusterPalette pal, WidgetRect r) {
        drawSoftGlass(c, r, pal, 20f);
        if (!st.navActive) {
            pText.setTypeface(tfNormal);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setTextSize(15f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText("等待高德 / 车机导航引导…", r.x + r.w * 0.5f, r.y + r.h * 0.56f, pText);
            return;
        }
        float bs = Math.min(58f, r.h - 22f);
        float bx = r.x + 16f, by = r.y + (r.h - bs) * 0.5f;
        rf.set(bx, by, bx + bs, by + bs);
        pFill.setColor(ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.20f : 0.14f));
        c.drawRoundRect(rf, 16f, 16f, pFill);
        drawNavTurnGlyph(c, rf.centerX(), rf.centerY(), st.navTurnCode, pal.accent);

        float tx = bx + bs + 16f;
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(26f * r.scale);
        pText.setColor(pal.textPrimary);
        c.drawText(ellipsize(st.navTurnDist, 120f), tx, r.y + r.h * 0.44f, pText);

        float dw = pText.measureText(st.navTurnDist) + 10f;
        pText.setTextSize(18f * r.scale);
        pText.setColor(pal.textSecondary);
        float maxRoadW = Math.max(60f, (r.x + r.w - 26f) - (tx + dw));
        c.drawText(ellipsize(st.navNextRoad, maxRoadW), tx + dw, r.y + r.h * 0.42f, pText);

        pText.setTypeface(tfNormal);
        pText.setTextSize(14f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText(ellipsize(st.navRemain, r.w * 0.5f), tx, r.y + r.h - 18f, pText);

        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.RIGHT);
        pText.setColor(pal.accent);
        c.drawText(st.navEta, r.x + r.w - 18f, r.y + r.h - 18f, pText);
    }

    private void drawNavTurnGlyph(Canvas c, float cx, float cy, int code, int col) {
        pStroke.setStrokeWidth(4.5f);
        pStroke.setColor(col);
        if (code == 1) {
            c.drawLine(cx + 7, cy + 14, cx + 7, cy - 3, pStroke);
            c.drawLine(cx + 7, cy - 3, cx - 11, cy - 3, pStroke);
            c.drawLine(cx - 11, cy - 3, cx - 4, cy - 10, pStroke);
            c.drawLine(cx - 11, cy - 3, cx - 4, cy + 4, pStroke);
        } else if (code == 2) {
            c.drawLine(cx - 7, cy + 14, cx - 7, cy - 3, pStroke);
            c.drawLine(cx - 7, cy - 3, cx + 11, cy - 3, pStroke);
            c.drawLine(cx + 11, cy - 3, cx + 4, cy - 10, pStroke);
            c.drawLine(cx + 11, cy - 3, cx + 4, cy + 4, pStroke);
        } else {
            c.drawLine(cx, cy + 14, cx, cy - 13, pStroke);
            c.drawLine(cx, cy - 13, cx - 8, cy - 5, pStroke);
            c.drawLine(cx, cy - 13, cx + 8, cy - 5, pStroke);
        }
    }

    private void drawCarStage(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float cx = r.x + r.w * 0.5f, topY = r.y + 4f, botY = r.y + r.h - 6f;
        int roadTint = sig.powerKw < -1f ? pal.regen : (sig.driveMode == 3 ? pal.warn : pal.accent);

        // 3D perspective road carpet
        path.reset();
        path.moveTo(cx - r.w * 0.16f, topY);
        path.lineTo(cx + r.w * 0.16f, topY);
        path.lineTo(cx + r.w * 0.48f, botY);
        path.lineTo(cx - r.w * 0.48f, botY);
        path.close();
        pFill.setShader(new LinearGradient(cx, topY, cx, botY,
                new int[] { 0x00000000, ClusterPalette.withAlpha(roadTint, pal.isNight ? 0.18f : 0.12f), 0x0A000000 },
                new float[] { 0f, 0.38f, 1f }, Shader.TileMode.CLAMP));
        c.drawPath(path, pFill);
        pFill.setShader(null);

        pStroke.setStrokeWidth(2.2f);
        pStroke.setColor(ClusterPalette.withAlpha(roadTint, pal.isNight ? 0.55f : 0.42f));
        c.drawLine(cx - r.w * 0.16f, topY, cx - r.w * 0.48f, botY, pStroke);
        c.drawLine(cx + r.w * 0.16f, topY, cx + r.w * 0.48f, botY, pStroke);

        // Realistic ground shadow under car
        float carH = (botY - topY) * 0.66f;
        float carY = botY - carH - 12f;
        pFill.setShader(new RadialGradient(cx, carY + carH * 0.84f, carH * 0.68f,
                pal.isNight ? 0xB8000000 : 0x50000000, 0x00000000, Shader.TileMode.CLAMP));
        rf.set(cx - carH * 0.66f, carY + carH * 0.66f, cx + carH * 0.66f, carY + carH * 1.02f);
        c.drawOval(rf, pFill);
        pFill.setShader(null);

        if (st.carBaseBitmap != null && !st.carBaseBitmap.isRecycled()) {
            // Exact E260S AssetSpec.java coordinate space: NomCar.png is 109x108 @ (150, 216).
            float s = carH / 108f;
            float baseW = 109f * s;
            float baseX = cx - baseW * 0.5f;
            float baseY = carY;

            // 1. Front headlights (ABOVE car front, seamless with front hood)
            boolean lowOn = (sig.lightMask & VehicleSignals.LIGHT_LOW_BEAM) != 0 || sig.hasLamp(VehicleSignals.LAMP_LOW_BEAM);
            boolean highOn = (sig.lightMask & VehicleSignals.LIGHT_HIGH_BEAM) != 0 || sig.hasLamp(VehicleSignals.LAMP_HIGH_BEAM);
            if (highOn && st.carHighBeamBitmap != null && !st.carHighBeamBitmap.isRecycled()) {
                drawCarLayer(c, st.carHighBeamBitmap, baseX, baseY, s, 0f, -60f, 110f, 67f);
            } else if (lowOn && st.carLowBeamBitmap != null && !st.carLowBeamBitmap.isRecycled()) {
                drawCarLayer(c, st.carLowBeamBitmap, baseX, baseY, s, 1f, -61f, 106f, 75f);
            } else if (pal.isNight && (lowOn || highOn)) {
                // Soft fallback forward cone strictly in front of front bumper
                path.reset();
                path.moveTo(baseX + 20f * s, baseY + 6f * s);
                path.lineTo(baseX + 89f * s, baseY + 6f * s);
                path.lineTo(baseX + 125f * s, Math.max(topY, baseY - 62f * s));
                path.lineTo(baseX - 16f * s, Math.max(topY, baseY - 62f * s));
                path.close();
                pFill.setShader(new LinearGradient(cx, baseY + 6f * s, cx, Math.max(topY, baseY - 62f * s),
                        0x38BAE6FD, 0x00BAE6FD, Shader.TileMode.CLAMP));
                c.drawPath(path, pFill);
                pFill.setShader(null);
            }

            // 2. Car base body (109x108 @ 0,0) + closed/open tailgate (+26,+28 59x77)
            drawCarLayer(c, st.carBaseBitmap, baseX, baseY, s, 0f, 0f, 109f, 108f);
            if ((sig.doorMask & VehicleSignals.DOOR_TAIL) != 0) {
                drawCarLayer(c, st.carDoorTailBitmap, baseX, baseY, s, 26f, 28f, 59f, 77f);
            } else if (st.carDoorTailClosedBitmap != null && !st.carDoorTailClosedBitmap.isRecycled()) {
                drawCarLayer(c, st.carDoorTailClosedBitmap, baseX, baseY, s, 26f, 28f, 59f, 77f);
            }

            // 3. Side doors (exact AssetSpec offsets relative to (150,216))
            if ((sig.doorMask & VehicleSignals.DOOR_FL) != 0) drawCarLayer(c, st.carDoorFlBitmap, baseX, baseY, s, -4f, 2f, 33f, 37f);
            if ((sig.doorMask & VehicleSignals.DOOR_FR) != 0) drawCarLayer(c, st.carDoorFrBitmap, baseX, baseY, s, 81f, 2f, 33f, 37f);
            if ((sig.doorMask & VehicleSignals.DOOR_RL) != 0) drawCarLayer(c, st.carDoorRlBitmap, baseX, baseY, s, -10f, 11f, 37f, 43f);
            if ((sig.doorMask & VehicleSignals.DOOR_RR) != 0) drawCarLayer(c, st.carDoorRrBitmap, baseX, baseY, s, 83f, 11f, 37f, 43f);

            // 4. Rear position, brake, reverse, rear-fog & turn signals
            //    Position lights glow softly on the two round taillights (no horizontal bar across the spare tire!).
            boolean brakeOn = (sig.lightMask & VehicleSignals.LIGHT_BRAKE) != 0;
            boolean posOn = (sig.lightMask & VehicleSignals.LIGHT_POSITION) != 0 || lowOn || highOn;
            if (brakeOn) {
                drawCarLayer(c, st.carBrakeBitmap, baseX, baseY, s, 40f, 36f, 29f, 9f);
                drawCarLayer(c, st.carBrakeLeftBitmap, baseX, baseY, s, 13f, 63f, 18f, 20f);
                drawCarLayer(c, st.carBrakeRightBitmap, baseX, baseY, s, 79f, 63f, 16f, 20f);
            } else if (posOn) {
                if ((st.carBrakeLeftBitmap != null && !st.carBrakeLeftBitmap.isRecycled())
                        || (st.carBrakeRightBitmap != null && !st.carBrakeRightBitmap.isRecycled())) {
                    drawCarLayerAlpha(c, st.carBrakeLeftBitmap, baseX, baseY, s, 13f, 63f, 18f, 20f, 165);
                    drawCarLayerAlpha(c, st.carBrakeRightBitmap, baseX, baseY, s, 79f, 63f, 16f, 20f, 165);
                } else {
                    drawCarLayer(c, st.carPosLightBitmap, baseX, baseY, s, 21f, 68f, 68f, 16f);
                }
            }
            if ((sig.lightMask & VehicleSignals.LIGHT_REVERSE) != 0 || sig.gear == 'R') {
                drawCarLayer(c, st.carReverseBitmap, baseX, baseY, s, 41f, 78f, 26f, 12f);
            }
            if ((sig.lightMask & VehicleSignals.LIGHT_REAR_FOG) != 0) {
                drawCarLayer(c, st.carRearFogBitmap, baseX, baseY, s, 41f, 74f, 26f, 20f);
            }
            if ((sig.lightMask & VehicleSignals.LIGHT_TURN_L) != 0 || sig.hasLamp(VehicleSignals.LAMP_TURN_LEFT)) {
                drawCarLayer(c, st.carTurnLeftBitmap, baseX, baseY, s, 12f, 17f, 19f, 67f);
            }
            if ((sig.lightMask & VehicleSignals.LIGHT_TURN_R) != 0 || sig.hasLamp(VehicleSignals.LAMP_TURN_RIGHT)) {
                drawCarLayer(c, st.carTurnRightBitmap, baseX, baseY, s, 78f, 17f, 20f, 67f);
            }
        } else {
            // Sleek minimal SUV silhouette fallback
            float cw = Math.min(r.w * 0.28f, 110f), ch = Math.min(carH, 136f);
            rf.set(cx - cw * 0.5f, carY, cx + cw * 0.5f, carY + ch);
            pFill.setColor(pal.isNight ? 0xFF1E293B : 0xFFCBD5E1);
            c.drawRoundRect(rf, 24f, 24f, pFill);
            pStroke.setStrokeWidth(1.8f);
            pStroke.setColor(pal.accent);
            c.drawRoundRect(rf, 24f, 24f, pStroke);
        }
    }

    private void drawCarLayer(Canvas c, Bitmap bm, float baseX, float baseY, float s,
                              float dx, float dy, float w, float h) {
        drawCarLayerAlpha(c, bm, baseX, baseY, s, dx, dy, w, h, 255);
    }

    private void drawCarLayerAlpha(Canvas c, Bitmap bm, float baseX, float baseY, float s,
                                   float dx, float dy, float w, float h, int alpha) {
        if (bm == null || bm.isRecycled()) return;
        pFill.setShader(null);
        pFill.setAlpha(alpha);
        srcR.set(0, 0, bm.getWidth(), bm.getHeight());
        rf.set(baseX + dx * s, baseY + dy * s, baseX + (dx + w) * s, baseY + (dy + h) * s);
        c.drawBitmap(bm, srcR, rf, pFill);
        if (alpha != 255) pFill.setAlpha(255);
    }

    private void drawBitmapFit(Canvas c, Bitmap bm, RectF dst) {
        if (bm == null || bm.isRecycled()) return;
        pFill.setShader(null);
        pFill.setAlpha(255);
        srcR.set(0, 0, bm.getWidth(), bm.getHeight());
        c.drawBitmap(bm, srcR, dst, pFill);
    }

    /** Vinyl Stage: Realistic spinning vinyl disc + cinema lyrics! */
    private void drawVinylMediaStage(Canvas c, ClusterSceneState st, ClusterPalette pal, WidgetRect r) {
        float vr = Math.min(r.h * 0.43f, 118f);
        float vx = r.x + vr + 16f, vy = r.y + r.h * 0.5f;

        pFill.setShader(new RadialGradient(vx, vy, vr * 1.4f,
                ClusterPalette.withAlpha(0xFF8B5CF6, pal.isNight ? 0.35f : 0.16f), 0x00000000, Shader.TileMode.CLAMP));
        c.drawCircle(vx, vy, vr * 1.4f, pFill);
        pFill.setShader(null);

        pFill.setShader(new RadialGradient(vx, vy, vr,
                new int[] { 0xFF181C26, 0xFF0E1118, 0xFF1C2230, 0xFF0A0C12 },
                new float[] { 0f, 0.35f, 0.85f, 1f }, Shader.TileMode.CLAMP));
        c.drawCircle(vx, vy, vr, pFill);
        pFill.setShader(null);

        pStroke.setStrokeWidth(1f);
        pStroke.setColor(0x16FFFFFF);
        for (float gr = vr * 0.42f; gr < vr - 6f; gr += 6f) c.drawCircle(vx, vy, gr, pStroke);

        float cr = vr * 0.36f;
        if (st.albumArt != null && !st.albumArt.isRecycled()) {
            c.save();
            path.reset();
            path.addCircle(vx, vy, cr, Path.Direction.CW);
            c.clipPath(path);
            rf.set(vx - cr, vy - cr, vx + cr, vy + cr);
            drawBitmapFit(c, st.albumArt, rf);
            c.restore();
        } else {
            pFill.setShader(new LinearGradient(vx - cr, vy - cr, vx + cr, vy + cr, 0xFFA855F7, 0xFF38BDF8, Shader.TileMode.CLAMP));
            c.drawCircle(vx, vy, cr, pFill);
            pFill.setShader(null);
        }
        pFill.setColor(0xFF0A0E18);
        c.drawCircle(vx, vy, 9f, pFill);

        // Cinema lyrics beside vinyl
        float lx = vx + vr + 24f;
        float maxW = Math.max(100f, (r.x + r.w - 12f) - lx);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTypeface(tfBold);
        pText.setTextSize(26f * r.scale);
        pText.setColor(pal.textPrimary);
        c.drawText(ellipsize(st.songTitle != null && !st.songTitle.isEmpty() ? st.songTitle : "未在播放音乐", maxW), lx, r.y + 52f, pText);

        pText.setTypeface(tfNormal);
        pText.setTextSize(14f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText(ellipsize(st.songArtist, maxW), lx, r.y + 76f, pText);

        pText.setTextSize(15f * r.scale);
        c.drawText(ellipsize(st.lyricPrev, maxW), lx, r.y + 124f, pText);
        pText.setTypeface(tfBold);
        pText.setTextSize(22f * r.scale);
        pText.setColor(pal.textPrimary);
        c.drawText(ellipsize(st.lyricCurr, maxW), lx, r.y + 160f, pText);
        pText.setTypeface(tfNormal);
        pText.setTextSize(15f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText(ellipsize(st.lyricNext, maxW), lx, r.y + 194f, pText);

        float py = r.y + r.h - 24f;
        rf.set(lx, py, lx + maxW, py + 5f);
        pFill.setColor(pal.trackBg);
        c.drawRoundRect(rf, 2.5f, 2.5f, pFill);
        float pf = Math.max(0f, Math.min(1f, st.lyricProgressPermille / 1000f));
        if (pf > 0.01f) {
            rf.set(lx, py, lx + maxW * pf, py + 5f);
            pFill.setShader(new LinearGradient(lx, py, lx + maxW, py, 0xFFA855F7, 0xFF38BDF8, Shader.TileMode.CLAMP));
            c.drawRoundRect(rf, 2.5f, 2.5f, pFill);
            pFill.setShader(null);
        }
    }

    private void drawMediaLyric(Canvas c, ClusterSceneState st, ClusterPalette pal, WidgetRect r) {
        drawSoftGlass(c, r, pal, 22f);
        boolean compact = r.h < 120;
        float artSize = compact ? (r.h - 24f) : 54f;
        float ax = r.x + 16f, ay = r.y + (compact ? 12f : 16f);
        rf.set(ax, ay, ax + artSize, ay + artSize);
        if (st.albumArt != null && !st.albumArt.isRecycled()) {
            c.save();
            path.reset();
            path.addRoundRect(rf, 14f, 14f, Path.Direction.CW);
            c.clipPath(path);
            drawBitmapFit(c, st.albumArt, rf);
            c.restore();
        } else {
            pFill.setShader(new LinearGradient(ax, ay, ax + artSize, ay + artSize, 0xFF38BDF8, 0xFF6366F1, Shader.TileMode.CLAMP));
            c.drawRoundRect(rf, 14f, 14f, pFill);
            pFill.setShader(null);
            pText.setTypeface(tfBold);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setTextSize(22f);
            pText.setColor(0xFFFFFFFF);
            c.drawText("♪", rf.centerX(), rf.centerY() + 8f, pText);
        }

        float tx = ax + artSize + 14f;
        float maxW = Math.max(80f, (r.x + r.w - 16f) - tx);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTypeface(tfBold);
        pText.setTextSize((compact ? 15.5f : 17f) * r.scale);
        pText.setColor(pal.textPrimary);
        c.drawText(ellipsize(st.songTitle != null && !st.songTitle.isEmpty() ? st.songTitle : "未在播放音乐", maxW),
                tx, ay + (compact ? 22f : 24f), pText);

        if (compact) {
            pText.setTypeface(tfNormal);
            pText.setTextSize(14f * r.scale);
            pText.setColor(pal.accent);
            c.drawText(ellipsize(st.lyricCurr != null && !st.lyricCurr.isEmpty() ? st.lyricCurr : st.songArtist, maxW),
                    tx, ay + 46f, pText);
        } else {
            pText.setTypeface(tfNormal);
            pText.setTextSize(13f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText(ellipsize(st.songArtist, maxW), tx, ay + 44f, pText);

            float ly = ay + artSize + 24f, fullW = r.w - 32f;
            pText.setTextSize(13f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText(ellipsize(st.lyricPrev, fullW), r.x + 16f, ly, pText);
            pText.setTypeface(tfBold);
            pText.setTextSize(17.5f * r.scale);
            pText.setColor(pal.textPrimary);
            c.drawText(ellipsize(st.lyricCurr, fullW), r.x + 16f, ly + 26f, pText);
            pText.setTypeface(tfNormal);
            pText.setTextSize(13f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText(ellipsize(st.lyricNext, fullW), r.x + 16f, ly + 50f, pText);

            float py = r.y + r.h - 18f;
            rf.set(r.x + 16f, py, r.x + r.w - 16f, py + 4f);
            pFill.setColor(pal.trackBg);
            c.drawRoundRect(rf, 2f, 2f, pFill);
            float pf = Math.max(0f, Math.min(1f, st.lyricProgressPermille / 1000f));
            if (pf > 0.01f) {
                rf.set(r.x + 16f, py, r.x + 16f + (r.w - 32f) * pf, py + 4f);
                pFill.setColor(pal.accent);
                c.drawRoundRect(rf, 2f, 2f, pFill);
            }
        }
    }

    private void drawTripTpmsCard(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawSoftGlass(c, r, pal, 22f);
        int page = Math.abs(st.infoCardPage) % 3;
        String[] titles = { "本次行程 · 平均电耗", "四轮胎压监控", "三电实时参数" };
        pText.setTypeface(tfNormal);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(13f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText(titles[page], r.x + 18f, r.y + 26f, pText);

        for (int i = 0; i < 3; i++) {
            pFill.setColor(i == page ? pal.accent : pal.trackBg);
            c.drawCircle(r.x + r.w - 42f + i * 12f, r.y + 21f, i == page ? 3.5f : 2.5f, pFill);
        }

        if (page == 0) {
            TripComputer.Snapshot tr = st.trip;
            String avgS = String.format(Locale.US, "%.1f", tr.avgKwhPer100Km);
            pText.setTypeface(tfBold);
            pText.setTextSize((r.h < 130 ? 28f : 40f) * r.scale);
            pText.setColor(pal.textPrimary);
            float yNum = r.y + (r.h < 130 ? 60f : 76f);
            c.drawText(avgS, r.x + 18f, yNum, pText);
            float aw = pText.measureText(avgS);
            pText.setTypeface(tfNormal);
            pText.setTextSize(13f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText("kWh/100km", r.x + 26f + aw, yNum - 2f, pText);

            float rowY = r.y + r.h - (r.h < 130 ? 16f : 52f);
            pText.setTextSize(14f * r.scale);
            pText.setColor(pal.textSecondary);
            c.drawText(String.format(Locale.US, "里程 %.1f km", tr.tripKm), r.x + 18f, rowY, pText);
            pText.setTextAlign(Paint.Align.RIGHT);
            pText.setColor(pal.regen);
            c.drawText(String.format(Locale.US, "回收 %.2f kWh", tr.regenKwh), r.x + r.w - 18f, rowY, pText);
            if (r.h >= 130) {
                pText.setTextAlign(Paint.Align.LEFT);
                pText.setColor(pal.textMuted);
                c.drawText(String.format(Locale.US, "净耗 %.2f kWh", tr.netKwh), r.x + 18f, r.y + r.h - 20f, pText);
                pText.setTextAlign(Paint.Align.RIGHT);
                c.drawText(String.format(Locale.US, "峰值 %.1f kW", tr.peakPowerKw), r.x + r.w - 18f, r.y + r.h - 20f, pText);
            }
        } else if (page == 1) {
            String[] pos = { "左前", "右前", "左后", "右后" };
            float hw = (r.w - 44f) * 0.5f, ch = (r.h - 48f) * 0.5f;
            for (int i = 0; i < 4; i++) {
                VehicleSignals.TpmsWheel tw = sig.tpms[i];
                float cx = r.x + 16f + (i % 2) * (hw + 12f);
                float cy = r.y + 36f + (i / 2) * (ch + 6f);
                rf.set(cx, cy, cx + hw, cy + ch);
                pFill.setColor(tw.alarm ? ClusterPalette.withAlpha(pal.danger, 0.22f) : pal.pillFill);
                c.drawRoundRect(rf, 10f, 10f, pFill);
                pText.setTypeface(tfNormal);
                pText.setTextAlign(Paint.Align.LEFT);
                pText.setTextSize(12f);
                pText.setColor(tw.alarm ? pal.danger : pal.textMuted);
                c.drawText(pos[i], cx + 10f, cy + 16f, pText);
                pText.setTypeface(tfBold);
                pText.setTextAlign(Paint.Align.RIGHT);
                pText.setTextSize(15f);
                pText.setColor(tw.alarm ? pal.danger : pal.textPrimary);
                c.drawText(tw.pressureKpa > 0 ? String.format(Locale.US, "%.1f bar", tw.pressureKpa / 100f) : "--",
                        cx + hw - 10f, cy + ch - 8f, pText);
            }
        } else {
            pText.setTypeface(tfBold);
            pText.setTextSize(18f * r.scale);
            pText.setColor(pal.textPrimary);
            c.drawText(sig.voltageV + " V  ·  " + sig.currentA + " A", r.x + 18f, r.y + 66f, pText);
            pText.setTypeface(tfNormal);
            pText.setTextSize(14f * r.scale);
            pText.setColor(pal.textSecondary);
            c.drawText("电机转速 " + sig.motorRpm + " rpm", r.x + 18f, r.y + r.h - 20f, pText);
        }
    }

    private void drawSafetyBanner(Canvas c, VehicleSignals.SafetyAlert alert, ClusterPalette pal, ClusterLayoutConfig layout) {
        int bg = alert.severity >= 2 ? pal.danger : pal.warn;
        float bx = 388f, bw = 504f, by = 60f, bh = 40f;
        rf.set(bx, by, bx + bw, by + bh);
        pFill.setColor(bg);
        c.drawRoundRect(rf, 20f, 20f, pFill);
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTextSize(15.5f);
        pText.setColor(0xFFFFFFFF);
        c.drawText("! " + alert.title + " · " + alert.detail, rf.centerX(), rf.centerY() + 5.5f, pText);
    }

    private void drawEditOverlay(Canvas c, ClusterLayoutConfig layout, ClusterWidgetId selected, ClusterPalette pal) {
        for (ClusterWidgetId id : ClusterWidgetId.values()) {
            if (id == ClusterWidgetId.BG_PIP_LAYER) continue;
            WidgetRect r = layout.get(id);
            if (r == null) continue;
            boolean sel = id == selected;
            rf.set(r.x, r.y, r.x + r.w, r.y + r.h);
            pStroke.setStrokeWidth(sel ? 3f : 1.2f);
            pStroke.setColor(sel ? 0xFFF59E0B : ClusterPalette.withAlpha(pal.accent, 0.55f));
            c.drawRoundRect(rf, 12f, 12f, pStroke);
            if (sel) {
                pFill.setColor(0xFFF59E0B);
                c.drawCircle(r.x + r.w, r.y + r.h, 10f, pFill);
            }
        }
    }

    private String ellipsize(String s, float maxW) {
        if (s == null || s.isEmpty()) return "";
        if (pText.measureText(s) <= maxW) return s;
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (pText.measureText(s.substring(0, mid) + "…") <= maxW) lo = mid;
            else hi = mid - 1;
        }
        return lo > 0 ? s.substring(0, lo) + "…" : "…";
    }
}
