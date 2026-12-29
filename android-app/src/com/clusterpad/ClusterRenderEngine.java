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
 * 100% original ClusterPad v5.0 modern luxury 1280x480 Android Canvas render engine.
 * Drives both live head-unit WYSIWYG preview and hardware-decoded TCP 10006 cluster output.
 */
public final class ClusterRenderEngine {
    public static final int W = 1280;
    public static final int H = 480;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final Rect srcR = new Rect();
    private final Path path = new Path();

    private final Typeface tfBold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private final Typeface tfNormal = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);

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
        ClusterPalette pal = ClusterPalette.of(st.effectiveNight());

        // 1. Background / Wallpaper / PiP layer
        drawBackground(c, st, sig, pal, layout.get(ClusterWidgetId.BG_PIP_LAYER));

        // 2. Top Tell-tale bar & Status bar
        WidgetRect rTell = layout.get(ClusterWidgetId.TELLTALE_BAR);
        if (rTell != null && rTell.visible) drawTelltaleBar(c, sig, pal, rTell);

        WidgetRect rStat = layout.get(ClusterWidgetId.STATUS_BAR);
        if (rStat != null && rStat.visible) drawStatusBar(c, st, sig, pal, rStat);

        // 3. Speed cluster & Power gauge (linear in Starlight Minimal, twin arcs in Aero Dual-Arc)
        WidgetRect rSpd = layout.get(ClusterWidgetId.SPEED_CLUSTER);
        if (rSpd != null && rSpd.visible) {
            if (layout.isDualArc()) drawSpeedArc(c, st, sig, pal, rSpd);
            else drawSpeedMinimal(c, st, sig, pal, rSpd);
        }

        WidgetRect rPwr = layout.get(ClusterWidgetId.POWER_GAUGE);
        if (rPwr != null && rPwr.visible) {
            if (layout.isDualArc()) drawPowerArc(c, sig, pal, rPwr);
            else drawPowerMinimal(c, sig, pal, rPwr);
        }

        // 4. Battery / Range / Charging
        WidgetRect rBat = layout.get(ClusterWidgetId.BATTERY_RANGE);
        if (rBat != null && rBat.visible) drawBatteryRange(c, st, sig, pal, rBat);

        // 5. Gear strip & Traffic light / speed limit
        WidgetRect rGear = layout.get(ClusterWidgetId.GEAR_STRIP);
        if (rGear != null && rGear.visible) drawGearStrip(c, sig, pal, rGear);

        WidgetRect rTraf = layout.get(ClusterWidgetId.TRAFFIC_LIMIT);
        if (rTraf != null && rTraf.visible) drawTrafficLimit(c, st, sig, pal, rTraf);

        // 6. Nav card
        WidgetRect rNav = layout.get(ClusterWidgetId.NAV_CARD);
        if (rNav != null && rNav.visible) drawNavCard(c, st, sig, pal, rNav);

        // 7. Car stage (ClusterPad custom car / NomCar + 13-channel doors & lights)
        WidgetRect rCar = layout.get(ClusterWidgetId.CAR_STAGE);
        if (rCar != null && rCar.visible) drawCarStage(c, st, sig, pal, rCar);

        // 8. Media & Lyrics
        WidgetRect rMed = layout.get(ClusterWidgetId.MEDIA_LYRIC);
        if (rMed != null && rMed.visible) drawMediaLyric(c, st, pal, rMed);

        // 9. Trip / TPMS / Electrical multi-page card
        WidgetRect rTrip = layout.get(ClusterWidgetId.TRIP_TPMS_CARD);
        if (rTrip != null && rTrip.visible) drawTripTpmsCard(c, st, sig, pal, rTrip);

        // 10. High-priority floating safety alert banner (doors, TPMS, critical faults)
        List<VehicleSignals.SafetyAlert> alerts = sig.activeAlerts();
        if (!alerts.isEmpty()) {
            drawSafetyBanner(c, alerts.get(0), pal, layout);
        }

        // 11. Interactive WYSIWYG edit-mode overlay
        if (st.editMode) {
            drawEditOverlay(c, layout, st.selectedWidget, pal);
        }
    }

    private void drawBackground(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        pFill.setShader(new LinearGradient(0, 0, 0, H,
                new int[] { pal.bgTop, pal.bgMid, pal.bgBot },
                new float[] { 0f, 0.55f, 1f }, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, pFill);
        pFill.setShader(null);

        // Ambient aurora halo behind center stage (adapts to drive mode / regen)
        int haloColor = sig.powerKw < -1.0f ? pal.regen
                : (sig.driveMode == 3 ? pal.warn : pal.accent);
        int haloCenter = ClusterPalette.withAlpha(haloColor, pal.isNight ? 0.18f : 0.10f);
        pFill.setShader(new RadialGradient(W * 0.5f, H * 0.62f, 440f,
                haloCenter, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, pFill);
        pFill.setShader(null);

        if (r != null && r.visible && st.wallpaperBitmap != null && !st.wallpaperBitmap.isRecycled()) {
            pFill.setAlpha(Math.round(r.alpha * 255));
            srcR.set(0, 0, st.wallpaperBitmap.getWidth(), st.wallpaperBitmap.getHeight());
            rf.set(r.x, r.y, r.x + r.w, r.y + r.h);
            c.drawBitmap(st.wallpaperBitmap, srcR, rf, pFill);
            pFill.setAlpha(255);
            // Soft readability scrim over custom wallpaper
            pFill.setColor(pal.isNight ? 0x55050A14 : 0x44FFFFFF);
            c.drawRect(0, 0, W, H, pFill);
        }

        if (r != null && r.visible && st.pipMapBitmap != null && !st.pipMapBitmap.isRecycled()) {
            srcR.set(0, 0, st.pipMapBitmap.getWidth(), st.pipMapBitmap.getHeight());
            rf.set(372, 240, 908, 462);
            c.save();
            path.reset();
            path.addRoundRect(rf, 20f, 20f, Path.Direction.CW);
            c.clipPath(path);
            c.drawBitmap(st.pipMapBitmap, srcR, rf, null);
            c.restore();
        }
    }

    private void drawGlassCard(Canvas c, WidgetRect r, ClusterPalette pal, float radius) {
        rf.set(r.x, r.y, r.x + r.w, r.y + r.h);
        pFill.setColor(ClusterPalette.withAlpha(pal.cardFill, r.alpha));
        c.drawRoundRect(rf, radius, radius, pFill);

        // Top subtle luminous edge highlight
        pStroke.setStrokeWidth(1.5f);
        pStroke.setColor(ClusterPalette.withAlpha(pal.cardBorder, r.alpha));
        c.drawRoundRect(rf, radius, radius, pStroke);

        pStroke.setStrokeWidth(1f);
        pStroke.setColor(ClusterPalette.withAlpha(pal.cardHighlight, r.alpha * 0.7f));
        c.drawLine(r.x + radius, r.y + 1.5f, r.x + r.w - radius, r.y + 1.5f, pStroke);
    }

    private void drawTelltaleBar(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float cy = r.y + r.h * 0.5f;
        // Left & Right Turn Arrows pinned to outer edges
        drawTurnChevron(c, r.x + 22, cy, true, sig.hasLamp(VehicleSignals.LAMP_TURN_LEFT), pal);
        drawTurnChevron(c, r.x + r.w - 22, cy, false, sig.hasLamp(VehicleSignals.LAMP_TURN_RIGHT), pal);

        // Dynamic centered cluster of active indicator pills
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
        pText.setTextSize(13f * r.scale);
        pText.setTextAlign(Paint.Align.CENTER);
        float gap = 8f;
        float totalW = 0f;
        float[] widths = new float[labels.size()];
        for (int i = 0; i < labels.size(); i++) {
            widths[i] = pText.measureText(labels.get(i)) + 20f;
            totalW += widths[i] + (i > 0 ? gap : 0f);
        }
        float cx = r.x + r.w * 0.5f - totalW * 0.5f;
        for (int i = 0; i < labels.size(); i++) {
            float pw = widths[i];
            if (cx + pw > r.x + r.w - 48) break;
            int col = colors.get(i);
            rf.set(cx, cy - 12, cx + pw, cy + 12);
            pFill.setColor(ClusterPalette.withAlpha(col, pal.isNight ? 0.22f : 0.16f));
            c.drawRoundRect(rf, 12f, 12f, pFill);
            pStroke.setStrokeWidth(1.2f);
            pStroke.setColor(ClusterPalette.withAlpha(col, 0.85f));
            c.drawRoundRect(rf, 12f, 12f, pStroke);
            pText.setColor(col);
            c.drawText(labels.get(i), cx + pw * 0.5f, cy + 4.5f, pText);
            cx += pw + gap;
        }
    }

    private void drawTurnChevron(Canvas c, float cx, float cy, boolean left, boolean on, ClusterPalette pal) {
        int col = on ? 0xFF22C55E : ClusterPalette.withAlpha(pal.textMuted, 0.25f);
        path.reset();
        float dir = left ? -1f : 1f;
        path.moveTo(cx + dir * 13f, cy);
        path.lineTo(cx - dir * 2f, cy - 11f);
        path.lineTo(cx - dir * 2f, cy - 5f);
        path.lineTo(cx - dir * 13f, cy - 5f);
        path.lineTo(cx - dir * 13f, cy + 5f);
        path.lineTo(cx - dir * 2f, cy + 5f);
        path.lineTo(cx - dir * 2f, cy + 11f);
        path.close();
        pFill.setColor(col);
        c.drawPath(path, pFill);
    }

    private void drawStatusBar(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float cy = r.y + r.h * 0.5f;
        pText.setTypeface(tfBold);
        pText.setTextSize(17f * r.scale);
        pText.setTextAlign(Paint.Align.RIGHT);
        pText.setColor(pal.textPrimary);
        String timeStr = sig.clockValid
                ? String.format(Locale.US, "%02d:%02d", sig.clockHour, sig.clockMin)
                : "--:--";
        c.drawText(timeStr, r.x + r.w - 4, cy + 6f, pText);

        pText.setTypeface(tfNormal);
        pText.setTextSize(15f * r.scale);
        pText.setColor(pal.textSecondary);
        String temp = (st.outsideTempText != null && !st.outsideTempText.isEmpty()) ? st.outsideTempText : "";
        c.drawText(temp, r.x + r.w - 72, cy + 5.5f, pText);

        // Live link indicator dot
        pFill.setColor(st.clusterConnected ? pal.regen : pal.textMuted);
        c.drawCircle(r.x + 14, cy, 4.5f, pFill);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(12f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText(st.liveFps > 0 ? (st.liveFps + "fps") : "CPv5", r.x + 24, cy + 4f, pText);
    }

    private void drawSpeedMinimal(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 22f);
        boolean overspeed = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        int numCol = overspeed ? pal.danger : pal.textPrimary;

        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTextSize(92f * r.scale);
        pText.setColor(numCol);
        c.drawText(String.valueOf(sig.speedKmh), r.x + r.w * 0.5f, r.y + r.h * 0.64f, pText);

        pText.setTypeface(tfNormal);
        pText.setTextSize(16f * r.scale);
        pText.setColor(pal.textSecondary);
        c.drawText("km/h", r.x + r.w * 0.5f, r.y + r.h * 0.85f, pText);

        // Subtle luminous accent underline
        float frac = Math.min(1f, sig.speedKmh / 150f);
        float barW = r.w - 48f;
        float bx = r.x + 24f;
        float by = r.y + r.h - 14f;
        rf.set(bx, by, bx + barW, by + 4f);
        pFill.setColor(pal.trackBg);
        c.drawRoundRect(rf, 2f, 2f, pFill);
        if (frac > 0.01f) {
            rf.set(bx, by, bx + barW * frac, by + 4f);
            pFill.setColor(overspeed ? pal.danger : pal.accent);
            c.drawRoundRect(rf, 2f, 2f, pFill);
        }
    }

    private void drawSpeedArc(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 24f);
        float cx = r.x + r.w * 0.5f;
        float cy = r.y + r.h * 0.53f;
        float rad = Math.min(r.w, r.h) * 0.40f;
        rf.set(cx - rad, cy - rad, cx + rad, cy + rad);

        // Background track arc (150 deg start, 240 deg sweep)
        pStroke.setStrokeWidth(14f);
        pStroke.setColor(pal.trackBg);
        c.drawArc(rf, 150f, 240f, false, pStroke);

        boolean overspeed = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        float sweep = Math.min(1f, sig.speedKmh / 150f) * 240f;
        if (sweep > 1f) {
            pStroke.setColor(overspeed ? pal.danger : pal.accent);
            c.drawArc(rf, 150f, sweep, false, pStroke);
        }

        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTextSize(80f * r.scale);
        pText.setColor(overspeed ? pal.danger : pal.textPrimary);
        c.drawText(String.valueOf(sig.speedKmh), cx, cy + 26f, pText);

        pText.setTypeface(tfNormal);
        pText.setTextSize(16f * r.scale);
        pText.setColor(pal.textSecondary);
        c.drawText("km/h", cx, cy + 54f, pText);

        pText.setTextSize(13f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText("ODO " + sig.odoKm + " km", cx, r.y + r.h - 18f, pText);
    }

    private void drawPowerMinimal(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 18f);
        pText.setTypeface(tfNormal);
        pText.setTextSize(13f * r.scale);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setColor(pal.textSecondary);
        String pLabel = sig.charging ? "充电功率" : (sig.powerKw < -0.2f ? "动能回收" : "实时功率");
        c.drawText(pLabel, r.x + 18, r.y + 26, pText);

        pText.setTypeface(tfBold);
        pText.setTextSize(22f * r.scale);
        pText.setTextAlign(Paint.Align.RIGHT);
        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        pText.setColor(pCol);
        String pStr = sig.powerValid ? String.format(Locale.US, "%+.1f kW", sig.powerKw) : "-- kW";
        c.drawText(pStr, r.x + r.w - 18, r.y + 28, pText);

        // Bidirectional bar (zero at 30% from left: left=regen -30..0, right=discharge 0..90)
        float bx = r.x + 18f;
        float bw = r.w - 36f;
        float by = r.y + 46f;
        float bh = 12f;
        float zeroX = bx + bw * 0.30f;
        rf.set(bx, by, bx + bw, by + bh);
        pFill.setColor(pal.trackBg);
        c.drawRoundRect(rf, 6f, 6f, pFill);

        if (sig.powerKw < -0.1f) {
            float frac = Math.min(1f, (-sig.powerKw) / 30f);
            rf.set(zeroX - bw * 0.30f * frac, by, zeroX, by + bh);
            pFill.setColor(pal.regen);
            c.drawRoundRect(rf, 6f, 6f, pFill);
        } else if (sig.powerKw > 0.1f) {
            float frac = Math.min(1f, sig.powerKw / 90f);
            rf.set(zeroX, by, zeroX + bw * 0.70f * frac, by + bh);
            pFill.setColor(sig.powerKw > 45f ? pal.warn : pal.accent);
            c.drawRoundRect(rf, 6f, 6f, pFill);
        }
        pFill.setColor(pal.textPrimary);
        c.drawRect(zeroX - 1f, by - 3f, zeroX + 1f, by + bh + 3f, pFill);

        pText.setTypeface(tfNormal);
        pText.setTextSize(11f);
        pText.setColor(pal.textMuted);
        pText.setTextAlign(Paint.Align.LEFT);
        c.drawText("CHG", bx, r.y + r.h - 10, pText);
        pText.setTextAlign(Paint.Align.RIGHT);
        c.drawText("PWR", bx + bw, r.y + r.h - 10, pText);
    }

    private void drawPowerArc(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 24f);
        float cx = r.x + r.w * 0.5f;
        float cy = r.y + r.h * 0.53f;
        float rad = Math.min(r.w, r.h) * 0.40f;
        rf.set(cx - rad, cy - rad, cx + rad, cy + rad);

        pStroke.setStrokeWidth(14f);
        pStroke.setColor(pal.trackBg);
        c.drawArc(rf, 150f, 240f, false, pStroke);

        // Zero point at 210 deg (60 deg regen below, 180 deg discharge above)
        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        if (sig.powerKw < -0.1f) {
            float sweep = Math.min(1f, (-sig.powerKw) / 30f) * 60f;
            pStroke.setColor(pal.regen);
            c.drawArc(rf, 210f - sweep, sweep, false, pStroke);
        } else if (sig.powerKw > 0.1f) {
            float sweep = Math.min(1f, sig.powerKw / 90f) * 180f;
            pStroke.setColor(pCol);
            c.drawArc(rf, 210f, sweep, false, pStroke);
        }

        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTextSize(54f * r.scale);
        pText.setColor(pCol);
        String pStr = sig.powerValid ? String.format(Locale.US, "%+.0f", sig.powerKw) : "--";
        c.drawText(pStr, cx, cy + 18f, pText);

        pText.setTypeface(tfNormal);
        pText.setTextSize(16f * r.scale);
        pText.setColor(pal.textSecondary);
        c.drawText("kW", cx, cy + 46f, pText);

        pText.setTextSize(13f * r.scale);
        pText.setColor(pal.textMuted);
        c.drawText(sig.powerKw < -0.2f ? "动能回收中" : "实时输出功率", cx, r.y + r.h - 18f, pText);
    }

    private void drawBatteryRange(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 18f);
        int socCol = sig.charging ? pal.regen
                : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));

        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(32f * r.scale);
        pText.setColor(pal.textPrimary);
        c.drawText(sig.rangeKm + " km", r.x + 18, r.y + 42, pText);

        pText.setTextAlign(Paint.Align.RIGHT);
        pText.setTextSize(26f * r.scale);
        pText.setColor(socCol);
        c.drawText(sig.socPct + "%", r.x + r.w - 18, r.y + 40, pText);

        float bx = r.x + 18f;
        float bw = r.w - 36f;
        float by = r.y + 56f;
        rf.set(bx, by, bx + bw, by + 12f);
        pFill.setColor(pal.trackBg);
        c.drawRoundRect(rf, 6f, 6f, pFill);

        float frac = Math.max(0f, Math.min(1f, sig.socPct / 100f));
        if (frac > 0.01f) {
            rf.set(bx, by, bx + bw * frac, by + 12f);
            pFill.setColor(socCol);
            c.drawRoundRect(rf, 6f, 6f, pFill);
        }

        pText.setTypeface(tfNormal);
        pText.setTextSize(13f * r.scale);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setColor(pal.textSecondary);
        if (sig.charging) {
            String chg = String.format(Locale.US, "直流快充 %.1f kW · 剩 %d 分", Math.abs(sig.powerKw), sig.chargeRemainMin);
            c.drawText(chg, bx, r.y + r.h - 14, pText);
        } else {
            c.drawText("ODO " + sig.odoKm + " km", bx, r.y + r.h - 14, pText);
            pText.setTextAlign(Paint.Align.RIGHT);
            c.drawText(sig.voltageV + "V · " + sig.currentA + "A", bx + bw, r.y + r.h - 14, pText);
        }
    }

    private void drawGearStrip(Canvas c, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 20f);
        char[] gears = { 'P', 'R', 'N', 'D' };
        float cy = r.y + r.h * 0.5f;
        float gx = r.x + 16f;
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < gears.length; i++) {
            boolean active = sig.gear == gears[i];
            float cx = gx + i * 34f + 14f;
            if (active) {
                rf.set(cx - 15f, cy - 13f, cx + 15f, cy + 13f);
                pFill.setColor(gears[i] == 'R' ? pal.danger : pal.accent);
                c.drawRoundRect(rf, 10f, 10f, pFill);
                pText.setColor(0xFFFFFFFF);
                pText.setTextSize(18f * r.scale);
            } else {
                pText.setColor(pal.textMuted);
                pText.setTextSize(15f * r.scale);
            }
            c.drawText(String.valueOf(gears[i]), cx, cy + 6f, pText);
        }

        // Drive mode badge on right
        String mode = sig.driveModeLabel();
        int mCol = sig.driveMode == 3 ? pal.warn : (sig.driveMode == 1 || sig.driveMode == 2 ? pal.regen : pal.accent);
        rf.set(r.x + r.w - 78f, cy - 12f, r.x + r.w - 12f, cy + 12f);
        pFill.setColor(ClusterPalette.withAlpha(mCol, 0.22f));
        c.drawRoundRect(rf, 12f, 12f, pFill);
        pText.setTextSize(12f * r.scale);
        pText.setColor(mCol);
        c.drawText(mode, rf.centerX(), cy + 4.5f, pText);
    }

    private void drawTrafficLimit(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 20f);
        float cy = r.y + r.h * 0.5f;
        if (st.trafficLightActive) {
            int lc = st.trafficLightColor == 1 ? pal.danger
                    : (st.trafficLightColor == 2 ? pal.regen : pal.warn);
            pFill.setColor(lc);
            c.drawCircle(r.x + 24f, cy, 8f, pFill);
            pText.setTypeface(tfBold);
            pText.setTextAlign(Paint.Align.LEFT);
            pText.setTextSize(17f * r.scale);
            pText.setColor(lc);
            String txt = (st.trafficLightColor == 1 ? "红灯 " : (st.trafficLightColor == 2 ? "绿灯 " : "黄灯 "))
                    + st.trafficLightSec + "s";
            c.drawText(txt, r.x + 40f, cy + 6f, pText);
        } else {
            pText.setTypeface(tfNormal);
            pText.setTextAlign(Paint.Align.LEFT);
            pText.setTextSize(13f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText("路况畅通", r.x + 18f, cy + 5f, pText);
        }

        // Circular speed limit sign on right
        if (st.navSpeedLimit > 0) {
            float sx = r.x + r.w - 24f;
            pFill.setColor(0xFFFFFFFF);
            c.drawCircle(sx, cy, 15f, pFill);
            pStroke.setStrokeWidth(3.2f);
            pStroke.setColor(0xFFE11D48);
            c.drawCircle(sx, cy, 14f, pStroke);
            pText.setTypeface(tfBold);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setTextSize(13f * r.scale);
            pText.setColor(sig.speedKmh > st.navSpeedLimit ? 0xFFE11D48 : 0xFF0F172A);
            c.drawText(String.valueOf(st.navSpeedLimit), sx, cy + 4.5f, pText);
        }
    }

    private void drawNavCard(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 20f);
        if (!st.navActive) {
            pText.setTypeface(tfNormal);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setTextSize(16f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText("等待高德 / 车机导航引导…", r.x + r.w * 0.5f, r.y + r.h * 0.56f, pText);
            return;
        }
        // Left turn arrow badge
        float bx = r.x + 16f;
        float by = r.y + (r.h - 68f) * 0.5f;
        rf.set(bx, by, bx + 68f, by + 68f);
        pFill.setColor(ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.24f : 0.16f));
        c.drawRoundRect(rf, 16f, 16f, pFill);
        drawNavTurnGlyph(c, rf.centerX(), rf.centerY(), st.navTurnCode, pal.accent);

        float tx = bx + 84f;
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(30f * r.scale);
        pText.setColor(pal.textPrimary);
        c.drawText(ellipsize(st.navTurnDist, 140f), tx, r.y + 44f, pText);

        float distW = pText.measureText(st.navTurnDist) + 14f;
        pText.setTextSize(22f * r.scale);
        pText.setColor(pal.textSecondary);
        float roadMaxW = Math.max(80f, (r.x + r.w - 16f) - (tx + distW));
        c.drawText(ellipsize(st.navNextRoad, roadMaxW), tx + distW, r.y + 42f, pText);

        pText.setTypeface(tfNormal);
        pText.setTextSize(16f * r.scale);
        pText.setColor(pal.textSecondary);
        c.drawText(ellipsize(st.navRemain, r.w * 0.5f), tx, r.y + r.h - 20f, pText);

        pText.setTextAlign(Paint.Align.RIGHT);
        pText.setColor(pal.accent);
        c.drawText(st.navEta, r.x + r.w - 18f, r.y + r.h - 20f, pText);
    }

    private void drawNavTurnGlyph(Canvas c, float cx, float cy, int code, int col) {
        pStroke.setStrokeWidth(5f);
        pStroke.setColor(col);
        if (code == 1) { // Left turn
            c.drawLine(cx + 8, cy + 16, cx + 8, cy - 4, pStroke);
            c.drawLine(cx + 8, cy - 4, cx - 12, cy - 4, pStroke);
            c.drawLine(cx - 12, cy - 4, cx - 4, cy - 12, pStroke);
            c.drawLine(cx - 12, cy - 4, cx - 4, cy + 4, pStroke);
        } else if (code == 2) { // Right turn
            c.drawLine(cx - 8, cy + 16, cx - 8, cy - 4, pStroke);
            c.drawLine(cx - 8, cy - 4, cx + 12, cy - 4, pStroke);
            c.drawLine(cx + 12, cy - 4, cx + 4, cy - 12, pStroke);
            c.drawLine(cx + 12, cy - 4, cx + 4, cy + 4, pStroke);
        } else { // Straight
            c.drawLine(cx, cy + 18, cx, cy - 16, pStroke);
            c.drawLine(cx, cy - 16, cx - 10, cy - 6, pStroke);
            c.drawLine(cx, cy - 16, cx + 10, cy - 6, pStroke);
        }
    }

    private void drawCarStage(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        // Perspective lane lines
        float cx = r.x + r.w * 0.5f;
        float topY = r.y + 12f;
        float botY = r.y + r.h - 10f;
        pStroke.setStrokeWidth(2.5f);
        pStroke.setColor(pal.roadLine);
        c.drawLine(cx - r.w * 0.16f, topY, cx - r.w * 0.42f, botY, pStroke);
        c.drawLine(cx + r.w * 0.16f, topY, cx + r.w * 0.42f, botY, pStroke);

        // Under-car soft ambient reflection
        int glow = sig.doorMask != 0 ? pal.warn : pal.accent;
        pFill.setShader(new RadialGradient(cx, r.y + r.h * 0.68f, r.w * 0.30f,
                ClusterPalette.withAlpha(glow, 0.28f), 0x00000000, Shader.TileMode.CLAMP));
        rf.set(cx - r.w * 0.35f, r.y + r.h * 0.45f, cx + r.w * 0.35f, botY);
        c.drawOval(rf, pFill);
        pFill.setShader(null);

        // Draw ClusterPad custom / NomCar bitmap layers if loaded
        if (st.carBaseBitmap != null && !st.carBaseBitmap.isRecycled()) {
            float bh = r.h * 0.84f;
            float bw = bh * ((float) st.carBaseBitmap.getWidth() / Math.max(1, st.carBaseBitmap.getHeight()));
            rf.set(cx - bw * 0.5f, r.y + (r.h - bh) * 0.5f, cx + bw * 0.5f, r.y + (r.h + bh) * 0.5f);
            drawBitmapFit(c, st.carBaseBitmap, rf);
            if ((sig.doorMask & VehicleSignals.DOOR_FL) != 0) drawBitmapFit(c, st.carDoorFlBitmap, rf);
            if ((sig.doorMask & VehicleSignals.DOOR_FR) != 0) drawBitmapFit(c, st.carDoorFrBitmap, rf);
            if ((sig.doorMask & VehicleSignals.DOOR_RL) != 0) drawBitmapFit(c, st.carDoorRlBitmap, rf);
            if ((sig.doorMask & VehicleSignals.DOOR_RR) != 0) drawBitmapFit(c, st.carDoorRrBitmap, rf);
            if ((sig.doorMask & VehicleSignals.DOOR_TAIL) != 0) drawBitmapFit(c, st.carDoorTailBitmap, rf);
            if ((sig.lightMask & VehicleSignals.LIGHT_LOW_BEAM) != 0) drawBitmapFit(c, st.carLowBeamBitmap, rf);
            if ((sig.lightMask & VehicleSignals.LIGHT_HIGH_BEAM) != 0) drawBitmapFit(c, st.carHighBeamBitmap, rf);
            if ((sig.lightMask & VehicleSignals.LIGHT_BRAKE) != 0) drawBitmapFit(c, st.carBrakeBitmap, rf);
            if ((sig.lightMask & VehicleSignals.LIGHT_TURN_L) != 0) drawBitmapFit(c, st.carTurnLeftBitmap, rf);
            if ((sig.lightMask & VehicleSignals.LIGHT_TURN_R) != 0) drawBitmapFit(c, st.carTurnRightBitmap, rf);
            return;
        }

        // Sleek vector SUV silhouette fallback (when custom bitmap not yet extracted)
        float cw = Math.min(r.w * 0.30f, 118f);
        float ch = Math.min(r.h * 0.72f, 148f);
        float cy = r.y + r.h * 0.54f;
        rf.set(cx - cw * 0.5f, cy - ch * 0.5f, cx + cw * 0.5f, cy + ch * 0.5f);
        pFill.setColor(pal.isNight ? 0xFF1E293B : 0xFFCBD5E1);
        c.drawRoundRect(rf, 24f, 24f, pFill);
        pStroke.setStrokeWidth(2f);
        pStroke.setColor(pal.accent);
        c.drawRoundRect(rf, 24f, 24f, pStroke);

        // Windshield
        rf.set(cx - cw * 0.36f, cy - ch * 0.28f, cx + cw * 0.36f, cy + ch * 0.22f);
        pFill.setColor(pal.isNight ? 0xFF0B1220 : 0xFF64748B);
        c.drawRoundRect(rf, 12f, 12f, pFill);

        // Headlight beams when active
        if ((sig.lightMask & (VehicleSignals.LIGHT_LOW_BEAM | VehicleSignals.LIGHT_HIGH_BEAM)) != 0) {
            pFill.setColor(ClusterPalette.withAlpha(pal.accent, 0.32f));
            c.drawCircle(cx - cw * 0.32f, cy - ch * 0.52f, 12f, pFill);
            c.drawCircle(cx + cw * 0.32f, cy - ch * 0.52f, 12f, pFill);
        }
        // Brake lights when active
        if ((sig.lightMask & VehicleSignals.LIGHT_BRAKE) != 0) {
            pFill.setColor(pal.danger);
            c.drawRoundRect(new RectF(cx - cw * 0.42f, cy + ch * 0.44f, cx + cw * 0.42f, cy + ch * 0.52f), 4f, 4f, pFill);
        }
        // Open door indicators
        pStroke.setStrokeWidth(4f);
        pStroke.setColor(pal.warn);
        if ((sig.doorMask & VehicleSignals.DOOR_FL) != 0) c.drawLine(cx - cw * 0.5f, cy - ch * 0.18f, cx - cw * 0.78f, cy + ch * 0.04f, pStroke);
        if ((sig.doorMask & VehicleSignals.DOOR_FR) != 0) c.drawLine(cx + cw * 0.5f, cy - ch * 0.18f, cx + cw * 0.78f, cy + ch * 0.04f, pStroke);
        if ((sig.doorMask & VehicleSignals.DOOR_RL) != 0) c.drawLine(cx - cw * 0.5f, cy + ch * 0.10f, cx - cw * 0.78f, cy + ch * 0.30f, pStroke);
        if ((sig.doorMask & VehicleSignals.DOOR_RR) != 0) c.drawLine(cx + cw * 0.5f, cy + ch * 0.10f, cx + cw * 0.78f, cy + ch * 0.30f, pStroke);
        if ((sig.doorMask & VehicleSignals.DOOR_TAIL) != 0) c.drawLine(cx - cw * 0.35f, cy + ch * 0.54f, cx + cw * 0.35f, cy + ch * 0.54f, pStroke);
    }

    private void drawBitmapFit(Canvas c, Bitmap bm, RectF dst) {
        if (bm == null || bm.isRecycled()) return;
        srcR.set(0, 0, bm.getWidth(), bm.getHeight());
        c.drawBitmap(bm, srcR, dst, null);
    }

    private void drawMediaLyric(Canvas c, ClusterSceneState st, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 20f);
        boolean compact = r.h < 120;
        float artSize = compact ? (r.h - 24f) : 60f;
        float ax = r.x + 16f;
        float ay = r.y + (compact ? 12f : 16f);
        rf.set(ax, ay, ax + artSize, ay + artSize);
        if (st.albumArt != null && !st.albumArt.isRecycled()) {
            c.save();
            path.reset();
            path.addRoundRect(rf, 12f, 12f, Path.Direction.CW);
            c.clipPath(path);
            drawBitmapFit(c, st.albumArt, rf);
            c.restore();
        } else {
            pFill.setColor(pal.pillFill);
            c.drawRoundRect(rf, 12f, 12f, pFill);
            pText.setTypeface(tfBold);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setTextSize(22f);
            pText.setColor(pal.accent);
            c.drawText("♪", rf.centerX(), rf.centerY() + 8f, pText);
        }

        float tx = ax + artSize + 14f;
        float maxW = Math.max(80f, (r.x + r.w - 16f) - tx);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTypeface(tfBold);
        pText.setTextSize((compact ? 16f : 18f) * r.scale);
        pText.setColor(pal.textPrimary);
        String title = (st.songTitle != null && !st.songTitle.isEmpty()) ? st.songTitle : "未在播放音乐";
        c.drawText(ellipsize(title, maxW), tx, ay + (compact ? 22f : 26f), pText);

        if (compact) {
            pText.setTypeface(tfNormal);
            pText.setTextSize(15f * r.scale);
            pText.setColor(pal.accent);
            String cur = (st.lyricCurr != null && !st.lyricCurr.isEmpty()) ? st.lyricCurr : st.songArtist;
            c.drawText(ellipsize(cur, maxW), tx, ay + 46f, pText);
        } else {
            pText.setTypeface(tfNormal);
            pText.setTextSize(13f * r.scale);
            pText.setColor(pal.textSecondary);
            c.drawText(ellipsize(st.songArtist, maxW), tx, ay + 48f, pText);

            // 3-line lyrics block
            float ly = ay + artSize + 24f;
            float fullW = r.w - 32f;
            pText.setTextSize(14f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText(ellipsize(st.lyricPrev, fullW), r.x + 16f, ly, pText);

            pText.setTypeface(tfBold);
            pText.setTextSize(18f * r.scale);
            pText.setColor(pal.textPrimary);
            c.drawText(ellipsize(st.lyricCurr, fullW), r.x + 16f, ly + 26f, pText);

            pText.setTypeface(tfNormal);
            pText.setTextSize(14f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText(ellipsize(st.lyricNext, fullW), r.x + 16f, ly + 50f, pText);

            // Progress bar
            float py = r.y + r.h - 20f;
            rf.set(r.x + 16f, py, r.x + r.w - 16f, py + 5f);
            pFill.setColor(pal.trackBg);
            c.drawRoundRect(rf, 2.5f, 2.5f, pFill);
            float pf = Math.max(0f, Math.min(1f, st.lyricProgressPermille / 1000f));
            if (pf > 0.01f) {
                rf.set(r.x + 16f, py, r.x + 16f + (r.w - 32f) * pf, py + 5f);
                pFill.setColor(pal.accent);
                c.drawRoundRect(rf, 2.5f, 2.5f, pFill);
            }
        }
    }

    private void drawTripTpmsCard(Canvas c, ClusterSceneState st, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(c, r, pal, 20f);
        int page = Math.abs(st.infoCardPage) % 3;
        String[] titles = { "本次行程 · 电耗", "四轮胎压监控", "三电实时参数" };
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(14f * r.scale);
        pText.setColor(pal.textSecondary);
        c.drawText(titles[page], r.x + 18f, r.y + 26f, pText);

        // 3 page indicator dots on top-right
        for (int i = 0; i < 3; i++) {
            pFill.setColor(i == page ? pal.accent : pal.trackBg);
            c.drawCircle(r.x + r.w - 42f + i * 12f, r.y + 21f, i == page ? 4f : 3f, pFill);
        }

        if (page == 0) {
            TripComputer.Snapshot tr = st.trip;
            pText.setTypeface(tfBold);
            pText.setTextSize((r.h < 130 ? 28f : 36f) * r.scale);
            pText.setColor(pal.textPrimary);
            c.drawText(String.format(Locale.US, "%.1f", tr.avgKwhPer100Km), r.x + 18f, r.y + (r.h < 130 ? 64f : 74f), pText);
            pText.setTypeface(tfNormal);
            pText.setTextSize(13f * r.scale);
            pText.setColor(pal.textMuted);
            c.drawText("kWh/100km", r.x + 108f, r.y + (r.h < 130 ? 62f : 72f), pText);

            float rowY = r.y + r.h - (r.h < 130 ? 18f : 56f);
            pText.setTextSize(14f * r.scale);
            pText.setColor(pal.textSecondary);
            c.drawText(String.format(Locale.US, "里程 %.1f km", tr.tripKm), r.x + 18f, rowY, pText);
            pText.setTextAlign(Paint.Align.RIGHT);
            pText.setColor(pal.regen);
            c.drawText(String.format(Locale.US, "回收 %.2f kWh", tr.regenKwh), r.x + r.w - 18f, rowY, pText);

            if (r.h >= 130) {
                pText.setTextAlign(Paint.Align.LEFT);
                pText.setColor(pal.textMuted);
                c.drawText(String.format(Locale.US, "净耗 %.2f kWh", tr.netKwh), r.x + 18f, r.y + r.h - 22f, pText);
                pText.setTextAlign(Paint.Align.RIGHT);
                c.drawText(String.format(Locale.US, "峰值 %.1f kW", tr.peakPowerKw), r.x + r.w - 18f, r.y + r.h - 22f, pText);
            }
        } else if (page == 1) {
            String[] pos = { "左前", "右前", "左后", "右后" };
            float halfW = (r.w - 44f) * 0.5f;
            float cellH = (r.h - 52f) * 0.5f;
            for (int i = 0; i < 4; i++) {
                VehicleSignals.TpmsWheel tw = sig.tpms[i];
                float cx = r.x + 16f + (i % 2) * (halfW + 12f);
                float cy = r.y + 38f + (i / 2) * (cellH + 8f);
                rf.set(cx, cy, cx + halfW, cy + cellH);
                pFill.setColor(tw.alarm ? ClusterPalette.withAlpha(pal.danger, 0.22f) : pal.pillFill);
                c.drawRoundRect(rf, 10f, 10f, pFill);
                pText.setTypeface(tfNormal);
                pText.setTextAlign(Paint.Align.LEFT);
                pText.setTextSize(12f);
                pText.setColor(tw.alarm ? pal.danger : pal.textMuted);
                c.drawText(pos[i], cx + 10f, cy + 18f, pText);
                pText.setTypeface(tfBold);
                pText.setTextAlign(Paint.Align.RIGHT);
                pText.setTextSize(16f);
                pText.setColor(tw.alarm ? pal.danger : pal.textPrimary);
                String pVal = tw.pressureKpa > 0 ? String.format(Locale.US, "%.1f bar", tw.pressureKpa / 100f) : "--";
                c.drawText(pVal, cx + halfW - 10f, cy + cellH - 10f, pText);
            }
        } else {
            pText.setTypeface(tfBold);
            pText.setTextSize(18f * r.scale);
            pText.setColor(pal.textPrimary);
            c.drawText(sig.voltageV + " V  ·  " + sig.currentA + " A", r.x + 18f, r.y + 68f, pText);
            pText.setTypeface(tfNormal);
            pText.setTextSize(14f * r.scale);
            pText.setColor(pal.textSecondary);
            c.drawText("电机转速 " + sig.motorRpm + " rpm", r.x + 18f, r.y + r.h - 22f, pText);
        }
    }

    private void drawSafetyBanner(Canvas c, VehicleSignals.SafetyAlert alert, ClusterPalette pal, ClusterLayoutConfig layout) {
        int bg = alert.severity >= 2 ? pal.danger : pal.warn;
        float bx = layout.isDualArc() ? 396f : 372f;
        float bw = layout.isDualArc() ? 488f : 536f;
        float by = layout.isDualArc() ? 60f : 62f;
        float bh = layout.isDualArc() ? 40f : 42f;
        rf.set(bx, by, bx + bw, by + bh);
        pFill.setColor(bg);
        c.drawRoundRect(rf, 20f, 20f, pFill);
        pText.setTypeface(tfBold);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTextSize(16f);
        pText.setColor(0xFFFFFFFF);
        c.drawText("! " + alert.title + " · " + alert.detail, rf.centerX(), rf.centerY() + 6f, pText);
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
                // Bottom-right resize handle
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
