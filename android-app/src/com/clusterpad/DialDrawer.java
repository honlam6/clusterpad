package com.clusterpad;

import java.util.Locale;

/**
 * Precision 60-tick optical chronograph dials for Taycan Chrono (speed 0..140 km/h,
 * power -30..+90 kW with a clear zero tick and luminous laser pointer).
 * Line widths >= 1.8px and scale labels >= 15px keep dials crisp through YUV420 JPEG.
 */
public final class DialDrawer {
    private final CommonWidgetDrawers common;
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();

    public DialDrawer(CommonWidgetDrawers common) {
        this.common = common;
    }

    public void chronoSpeedDial(RenderCtx ctx, WidgetRect r) {
        ClusterSceneState st = ctx.st;
        VehicleSignals sig = st.signals;
        ClusterPalette pal = ctx.pal;
        boolean over = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        float cx = r.x + r.w * 0.5f, cy = r.y + r.h * 0.5f;
        float R = Math.min(r.w, r.h) * 0.43f;
        drawDial(ctx, cx, cy, R, 0f, 140f, sig.speedKmh, 0f,
                String.valueOf(sig.speedKmh), "km/h",
                st.navSpeedLimit > 0 ? ("LIMIT " + st.navSpeedLimit) : ("ODO " + sig.odoKm),
                20, over ? pal.danger : pal.accent, pal.regen, r.scale);
    }

    public void chronoPowerDial(RenderCtx ctx, WidgetRect r) {
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        float cx = r.x + r.w * 0.5f, cy = r.y + r.h * 0.5f;
        float R = Math.min(r.w, r.h) * 0.43f;
        drawDial(ctx, cx, cy, R, -30f, 90f, sig.powerKw, 0f,
                sig.powerValid ? String.format(Locale.US, "%+.0f", sig.powerKw) : "--", "kW",
                sig.charging ? "CHARGING" : (sig.powerKw < -0.2f ? "REGEN" : "POWER"),
                30, sig.driveMode == 0 ? pal.accent : sig.driveModeColor(pal), pal.regen, r.scale);
    }

    public void drawDial(RenderCtx ctx, float cx, float cy, float R,
                         float minVal, float maxVal, float value, float zeroVal,
                         String bigText, String unit, String subLabel, int majorStep,
                         int accentCol, int negCol, float scale) {
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;

        // Recessed optical dial backdrop
        ClusterShader bg = common.shaders().radial4(9500, cx, cy, R * 1.06f,
                pal.isNight ? 0xAA0C1628 : 0xE0FFFFFF,
                pal.isNight ? 0xD2060C18 : 0xDCECF2FA,
                pal.isNight ? 0x3078A5DC : 0x4094A3B8, 0x00000000);
        c.drawCircle(cx, cy, R * 1.06f, fill.fillShader(bg));

        // Metallic outer bezel (>= 2.2px)
        c.drawCircle(cx, cy, R, stroke.stroke(pal.isNight ? 0x557DD3FC : 0x6664748B, 2.2f));

        // 60 precision ticks
        float startDeg = 135f, sweepDeg = 270f;
        for (int i = 0; i <= 60; i++) {
            float frac = i / 60f;
            double rad = Math.toRadians(startDeg + frac * sweepDeg);
            boolean major = (i % 5 == 0);
            float rOut = R - 9f;
            float rIn = major ? (R - 23f) : (R - 16f);
            float tVal = minVal + frac * (maxVal - minVal);
            boolean lit = (value >= zeroVal) ? (tVal >= zeroVal && tVal <= value) : (tVal <= zeroVal && tVal >= value);
            float w = lit ? (major ? 3.0f : 2.0f) : (major ? 2.0f : 1.8f);
            int col = lit ? (value < zeroVal ? negCol : accentCol)
                    : (pal.isNight ? (major ? 0x70FFFFFF : 0x30FFFFFF) : (major ? 0x770F172A : 0x2C0F172A));
            c.drawLine(cx + (float) Math.cos(rad) * rIn, cy + (float) Math.sin(rad) * rIn,
                    cx + (float) Math.cos(rad) * rOut, cy + (float) Math.sin(rad) * rOut,
                    stroke.stroke(col, w));
        }

        // Radial scale numbers (>= 15px)
        ClusterPaint np = common.t(Math.max(15f, 15f * Math.max(0.8f, Math.min(1.2f, scale))), pal.textMuted,
                ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER);
        for (int v = Math.round(minVal); v <= Math.round(maxVal); v += majorStep) {
            float frac = (v - minVal) / (maxVal - minVal);
            double rad = Math.toRadians(startDeg + frac * sweepDeg);
            float rNum = R - 36f;
            c.drawText(String.valueOf(v), cx + (float) Math.cos(rad) * rNum,
                    cy + (float) Math.sin(rad) * rNum + 5.2f, np);
        }

        // Luminous sweep arc + laser pointer
        float clamped = Math.max(minVal, Math.min(maxVal, value));
        float zAng = startDeg + ((zeroVal - minVal) / (maxVal - minVal)) * sweepDeg;
        float vAng = startDeg + ((clamped - minVal) / (maxVal - minVal)) * sweepDeg;
        int swCol = value < zeroVal ? negCol : accentCol;
        float arcR = R - 16f;
        float arcL = cx - arcR, arcT = cy - arcR, arcB = cx + arcR, arcR2 = cy + arcR;
        if (Math.abs(vAng - zAng) > 0.3f) {
            c.drawArc(arcL, arcT, arcR2, arcB, zAng, vAng - zAng, false,
                    stroke.stroke(ClusterPalette.withAlpha(swCol, pal.isNight ? 0.24f : 0.15f), 12f));
            c.drawArc(arcL, arcT, arcR2, arcB, zAng, vAng - zAng, false, stroke.stroke(swCol, 5.2f));
        }
        double tipRad = Math.toRadians(vAng);
        float nx1 = cx + (float) Math.cos(tipRad) * (R - 28f);
        float ny1 = cy + (float) Math.sin(tipRad) * (R - 28f);
        float nx2 = cx + (float) Math.cos(tipRad) * (R - 4f);
        float ny2 = cy + (float) Math.sin(tipRad) * (R - 4f);
        c.drawLine(nx1, ny1, nx2, ny2, stroke.stroke(ClusterPalette.withAlpha(swCol, pal.isNight ? 0.50f : 0.32f), 9f));
        c.drawLine(nx1, ny1, nx2, ny2, stroke.stroke(0xFFFFFFFF, 3.2f));
        c.drawCircle(nx2, ny2, 2.8f, fill.fill(0xFFFFFFFF));

        // Inner optical ring
        c.drawCircle(cx, cy, R - 48f, stroke.stroke(pal.isNight ? 0x24FFFFFF : 0x1C0F172A, 1.8f));

        // Center readout
        float bigSp = (bigText != null && bigText.length() >= 4) ? 50f : 62f;
        ClusterPaint bp = common.t(bigSp * Math.max(0.75f, Math.min(1.25f, scale)), pal.textPrimary,
                ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER);
        c.drawText(bigText, cx, cy + 10f, bp);
        c.drawText(unit, cx, cy + 36f, common.t(16f, pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_CENTER));
        c.drawText(subLabel, cx, cy + Math.max(62f, R * 0.64f),
                common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_CENTER));
    }
}
