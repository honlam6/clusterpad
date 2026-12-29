package com.clusterpad;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Offline 1280x480 PNG visual verifier using the EXACT same ClusterLayoutConfig,
 * ClusterPalette, VehicleSignals, and TripComputer as Android ClusterRenderEngine.
 * Renders 6 realistic scenarios so every pixel can be visually audited without a car.
 */
public final class RenderPreviewHost {
    private static final int W = 1280;
    private static final int H = 480;

    private static Color col(int argb) {
        return new Color((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF);
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off]     = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static Font pickFont(int style, float size) {
        String[] prefs = { "Noto Sans CJK SC", "WenQuanYi Micro Hei", "PingFang SC", "DejaVu Sans", "SansSerif" };
        for (String name : prefs) {
            Font f = new Font(name, style, Math.round(size));
            if (f.canDisplay('电')) return f.deriveFont(size);
        }
        return new Font(Font.SANS_SERIF, style, Math.round(size)).deriveFont(size);
    }

    private static void renderOne(File outFile, String presetId, boolean night, VehicleSignals sig,
                                  TripComputer.Snapshot trip, boolean navActive, int turnCode,
                                  String turnDist, String nextRoad, String remain, String eta,
                                  int speedLimit, boolean tlOn, int tlColor, int tlSec,
                                  String song, String artist, String lPrev, String lCur, String lNext,
                                  int infoPage, BufferedImage nomCar) throws Exception {
        ClusterLayoutConfig layout = ClusterLayoutConfig.forPreset(presetId);
        ClusterPalette pal = ClusterPalette.of(night);

        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        // 1. Background gradient + ambient aurora
        g.setPaint(new LinearGradientPaint(0, 0, 0, H,
                new float[] { 0f, 0.55f, 1f },
                new Color[] { col(pal.bgTop), col(pal.bgMid), col(pal.bgBot) }));
        g.fillRect(0, 0, W, H);

        int haloColor = sig.powerKw < -1.0f ? pal.regen : (sig.driveMode == 3 ? pal.warn : pal.accent);
        g.setPaint(new RadialGradientPaint(new Point2D.Float(W * 0.5f, H * 0.62f), 440f,
                new float[] { 0f, 1f },
                new Color[] { col(ClusterPalette.withAlpha(haloColor, night ? 0.22f : 0.12f)), new Color(0, 0, 0, 0) }));
        g.fillRect(0, 0, W, H);

        // 2. Tell-tale bar
        drawTelltaleBar(g, sig, pal, layout.get(ClusterWidgetId.TELLTALE_BAR));
        // 3. Status bar
        drawStatusBar(g, sig, pal, layout.get(ClusterWidgetId.STATUS_BAR));
        // 4. Speed & Power
        if (layout.isDualArc()) {
            drawSpeedArc(g, sig, speedLimit, pal, layout.get(ClusterWidgetId.SPEED_CLUSTER));
            drawPowerArc(g, sig, pal, layout.get(ClusterWidgetId.POWER_GAUGE));
        } else {
            drawSpeedMinimal(g, sig, speedLimit, pal, layout.get(ClusterWidgetId.SPEED_CLUSTER));
            drawPowerMinimal(g, sig, pal, layout.get(ClusterWidgetId.POWER_GAUGE));
        }
        // 5. Battery & Range
        drawBatteryRange(g, sig, pal, layout.get(ClusterWidgetId.BATTERY_RANGE));
        // 6. Gear & Traffic/Limit
        drawGearStrip(g, sig, pal, layout.get(ClusterWidgetId.GEAR_STRIP));
        drawTrafficLimit(g, sig, speedLimit, tlOn, tlColor, tlSec, pal, layout.get(ClusterWidgetId.TRAFFIC_LIMIT));
        // 7. Nav Card
        drawNavCard(g, navActive, turnCode, turnDist, nextRoad, remain, eta, pal, layout.get(ClusterWidgetId.NAV_CARD));
        // 8. Car Stage
        drawCarStage(g, sig, pal, layout.get(ClusterWidgetId.CAR_STAGE), nomCar);
        // 9. Media / Lyrics
        drawMediaLyric(g, song, artist, lPrev, lCur, lNext, pal, layout.get(ClusterWidgetId.MEDIA_LYRIC));
        // 10. Trip / TPMS / Electrical
        drawTripTpmsCard(g, sig, trip, infoPage, pal, layout.get(ClusterWidgetId.TRIP_TPMS_CARD));
        // 11. Safety Alert Banner
        List<VehicleSignals.SafetyAlert> alerts = sig.activeAlerts();
        if (!alerts.isEmpty()) drawSafetyBanner(g, alerts.get(0), pal);

        g.dispose();
        outFile.getParentFile().mkdirs();
        ImageIO.write(img, "PNG", outFile);
        System.out.println("Rendered " + outFile.getPath() + " (" + W + "x" + H + ")");
    }

    private static void drawGlassCard(Graphics2D g, WidgetRect r, ClusterPalette pal, float rad) {
        RoundRectangle2D rr = new RoundRectangle2D.Float(r.x, r.y, r.w, r.h, rad * 2, rad * 2);
        g.setColor(col(pal.cardFill));
        g.fill(rr);
        g.setStroke(new BasicStroke(1.5f));
        g.setColor(col(pal.cardBorder));
        g.draw(rr);
        g.setStroke(new BasicStroke(1f));
        g.setColor(col(ClusterPalette.withAlpha(pal.cardHighlight, 0.7f)));
        g.drawLine(Math.round(r.x + rad), r.y + 1, Math.round(r.x + r.w - rad), r.y + 1);
    }

    private static void drawCentered(Graphics2D g, String s, float cx, float baselineY) {
        FontMetrics fm = g.getFontMetrics();
        g.drawString(s, cx - fm.stringWidth(s) * 0.5f, baselineY);
    }

    private static void drawRight(Graphics2D g, String s, float rx, float baselineY) {
        FontMetrics fm = g.getFontMetrics();
        g.drawString(s, rx - fm.stringWidth(s), baselineY);
    }

    private static void drawTelltaleBar(Graphics2D g, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float cy = r.y + r.h * 0.5f;
        drawTurnChevron(g, r.x + 22, cy, true, sig.hasLamp(VehicleSignals.LAMP_TURN_LEFT), pal);
        drawTurnChevron(g, r.x + r.w - 22, cy, false, sig.hasLamp(VehicleSignals.LAMP_TURN_RIGHT), pal);

        List<String> labels = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        if (sig.hasLamp(VehicleSignals.LAMP_READY))      { labels.add("READY"); colors.add(pal.regen); }
        if (sig.hasLamp(VehicleSignals.LAMP_LOW_BEAM))   { labels.add("近光");   colors.add(pal.regen); }
        if (sig.hasLamp(VehicleSignals.LAMP_HIGH_BEAM))  { labels.add("远光");   colors.add(pal.accent); }
        if (sig.hasLamp(VehicleSignals.LAMP_EPB_WORK))   { labels.add("EPB");   colors.add(pal.danger); }
        if (sig.hasLamp(VehicleSignals.LAMP_AVH_WORK))   { labels.add("HOLD");  colors.add(pal.regen); }
        if (sig.hasLamp(VehicleSignals.LAMP_SEATBELT_DRV)) { labels.add("安全带"); colors.add(pal.danger); }
        if (sig.hasLamp(VehicleSignals.LAMP_ABS))        { labels.add("ABS");   colors.add(pal.warn); }
        if (sig.hasLamp(VehicleSignals.LAMP_TPMS))       { labels.add("胎压");   colors.add(pal.warn); }
        if (sig.hasLamp(VehicleSignals.LAMP_CHRG_LINE))  { labels.add("已插枪"); colors.add(pal.accent); }
        if (labels.isEmpty()) return;

        g.setFont(pickFont(Font.BOLD, 13f));
        FontMetrics fm = g.getFontMetrics();
        float gap = 8f, totalW = 0f;
        float[] ws = new float[labels.size()];
        for (int i = 0; i < labels.size(); i++) {
            ws[i] = fm.stringWidth(labels.get(i)) + 20f;
            totalW += ws[i] + (i > 0 ? gap : 0f);
        }
        float cx = r.x + r.w * 0.5f - totalW * 0.5f;
        for (int i = 0; i < labels.size(); i++) {
            int c = colors.get(i);
            RoundRectangle2D pill = new RoundRectangle2D.Float(cx, cy - 12, ws[i], 24, 24, 24);
            g.setColor(col(ClusterPalette.withAlpha(c, pal.isNight ? 0.22f : 0.16f)));
            g.fill(pill);
            g.setStroke(new BasicStroke(1.2f));
            g.setColor(col(ClusterPalette.withAlpha(c, 0.85f)));
            g.draw(pill);
            g.setColor(col(c));
            drawCentered(g, labels.get(i), cx + ws[i] * 0.5f, cy + 4.5f);
            cx += ws[i] + gap;
        }
    }

    private static void drawTurnChevron(Graphics2D g, float cx, float cy, boolean left, boolean on, ClusterPalette pal) {
        float dir = left ? -1f : 1f;
        Path2D p = new Path2D.Float();
        p.moveTo(cx + dir * 13, cy);
        p.lineTo(cx - dir * 2, cy - 11);
        p.lineTo(cx - dir * 2, cy - 5);
        p.lineTo(cx - dir * 13, cy - 5);
        p.lineTo(cx - dir * 13, cy + 5);
        p.lineTo(cx - dir * 2, cy + 5);
        p.lineTo(cx - dir * 2, cy + 11);
        p.closePath();
        g.setColor(col(on ? 0xFF22C55E : ClusterPalette.withAlpha(pal.textMuted, 0.25f)));
        g.fill(p);
    }

    private static void drawStatusBar(Graphics2D g, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        float cy = r.y + r.h * 0.5f;
        g.setColor(col(pal.regen));
        g.fill(new Ellipse2D.Float(r.x + 10, cy - 4.5f, 9, 9));
        g.setFont(pickFont(Font.PLAIN, 12f));
        g.setColor(col(pal.textMuted));
        g.drawString("30fps", r.x + 24, cy + 4f);

        g.setFont(pickFont(Font.PLAIN, 15f));
        g.setColor(col(pal.textSecondary));
        drawRight(g, "24°C", r.x + r.w - 72, cy + 5.5f);

        g.setFont(pickFont(Font.BOLD, 17f));
        g.setColor(col(pal.textPrimary));
        String t = sig.clockValid ? String.format(Locale.US, "%02d:%02d", sig.clockHour, sig.clockMin) : "14:28";
        drawRight(g, t, r.x + r.w - 4, cy + 6f);
    }

    private static void drawSpeedMinimal(Graphics2D g, VehicleSignals sig, int limit, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 22f);
        boolean over = limit > 0 && sig.speedKmh > limit;
        g.setFont(pickFont(Font.BOLD, 92f));
        g.setColor(col(over ? pal.danger : pal.textPrimary));
        drawCentered(g, String.valueOf(sig.speedKmh), r.x + r.w * 0.5f, r.y + r.h * 0.64f);
        g.setFont(pickFont(Font.PLAIN, 16f));
        g.setColor(col(pal.textSecondary));
        drawCentered(g, "km/h", r.x + r.w * 0.5f, r.y + r.h * 0.84f);

        float bx = r.x + 24, bw = r.w - 48, by = r.y + r.h - 15;
        g.setColor(col(pal.trackBg));
        g.fill(new RoundRectangle2D.Float(bx, by, bw, 4, 4, 4));
        g.setColor(col(over ? pal.danger : pal.accent));
        g.fill(new RoundRectangle2D.Float(bx, by, bw * Math.min(1f, sig.speedKmh / 150f), 4, 4, 4));
    }

    private static void drawSpeedArc(Graphics2D g, VehicleSignals sig, int limit, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 24f);
        float cx = r.x + r.w * 0.5f, cy = r.y + r.h * 0.53f, rad = Math.min(r.w, r.h) * 0.40f;
        g.setStroke(new BasicStroke(14f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(col(pal.trackBg));
        g.draw(new Arc2D.Float(cx - rad, cy - rad, rad * 2, rad * 2, 210f, -240f, Arc2D.OPEN));

        boolean over = limit > 0 && sig.speedKmh > limit;
        float sweep = Math.min(1f, sig.speedKmh / 150f) * 240f;
        g.setColor(col(over ? pal.danger : pal.accent));
        g.draw(new Arc2D.Float(cx - rad, cy - rad, rad * 2, rad * 2, 210f, -sweep, Arc2D.OPEN));

        g.setFont(pickFont(Font.BOLD, 80f));
        g.setColor(col(over ? pal.danger : pal.textPrimary));
        drawCentered(g, String.valueOf(sig.speedKmh), cx, cy + 26f);
        g.setFont(pickFont(Font.PLAIN, 16f));
        g.setColor(col(pal.textSecondary));
        drawCentered(g, "km/h", cx, cy + 54f);
        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        drawCentered(g, "ODO " + sig.odoKm + " km", cx, r.y + r.h - 18f);
    }

    private static void drawPowerMinimal(Graphics2D g, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 18f);
        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textSecondary));
        String pLabel = sig.charging ? "充电功率" : (sig.powerKw < -0.2f ? "动能回收" : "实时功率");
        g.drawString(pLabel, r.x + 18, r.y + 26);

        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        g.setFont(pickFont(Font.BOLD, 22f));
        g.setColor(col(pCol));
        drawRight(g, String.format(Locale.US, "%+.1f kW", sig.powerKw), r.x + r.w - 18, r.y + 28);

        float bx = r.x + 18, bw = r.w - 36, by = r.y + 46, bh = 12, zx = bx + bw * 0.30f;
        g.setColor(col(pal.trackBg));
        g.fill(new RoundRectangle2D.Float(bx, by, bw, bh, 12, 12));
        if (sig.powerKw < -0.1f) {
            float fw = bw * 0.30f * Math.min(1f, (-sig.powerKw) / 30f);
            g.setColor(col(pal.regen));
            g.fill(new RoundRectangle2D.Float(zx - fw, by, fw, bh, 12, 12));
        } else if (sig.powerKw > 0.1f) {
            float fw = bw * 0.70f * Math.min(1f, sig.powerKw / 90f);
            g.setColor(col(pCol));
            g.fill(new RoundRectangle2D.Float(zx, by, fw, bh, 12, 12));
        }
        g.setColor(col(pal.textPrimary));
        g.fillRect(Math.round(zx - 1), Math.round(by - 3), 2, Math.round(bh + 6));
        g.setFont(pickFont(Font.PLAIN, 11f));
        g.setColor(col(pal.textMuted));
        g.drawString("CHG", bx, r.y + r.h - 10);
        drawRight(g, "PWR", bx + bw, r.y + r.h - 10);
    }

    private static void drawPowerArc(Graphics2D g, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 24f);
        float cx = r.x + r.w * 0.5f, cy = r.y + r.h * 0.53f, rad = Math.min(r.w, r.h) * 0.40f;
        g.setStroke(new BasicStroke(14f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(col(pal.trackBg));
        g.draw(new Arc2D.Float(cx - rad, cy - rad, rad * 2, rad * 2, 210f, -240f, Arc2D.OPEN));

        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        g.setColor(col(pCol));
        if (sig.powerKw < -0.1f) {
            float sw = Math.min(1f, (-sig.powerKw) / 30f) * 60f;
            g.draw(new Arc2D.Float(cx - rad, cy - rad, rad * 2, rad * 2, 150f, sw, Arc2D.OPEN));
        } else if (sig.powerKw > 0.1f) {
            float sw = Math.min(1f, sig.powerKw / 90f) * 180f;
            g.draw(new Arc2D.Float(cx - rad, cy - rad, rad * 2, rad * 2, 150f, -sw, Arc2D.OPEN));
        }
        g.setFont(pickFont(Font.BOLD, 54f));
        drawCentered(g, String.format(Locale.US, "%+.0f", sig.powerKw), cx, cy + 18f);
        g.setFont(pickFont(Font.PLAIN, 16f));
        g.setColor(col(pal.textSecondary));
        drawCentered(g, "kW", cx, cy + 46f);
        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        drawCentered(g, sig.powerKw < -0.2f ? "动能回收中" : "实时输出功率", cx, r.y + r.h - 18f);
    }

    private static void drawBatteryRange(Graphics2D g, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 18f);
        int socCol = sig.charging ? pal.regen : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));
        g.setFont(pickFont(Font.BOLD, 30f));
        g.setColor(col(pal.textPrimary));
        g.drawString(sig.rangeKm + " km", r.x + 18, r.y + 42);
        g.setFont(pickFont(Font.BOLD, 25f));
        g.setColor(col(socCol));
        drawRight(g, sig.socPct + "%", r.x + r.w - 18, r.y + 40);

        float bx = r.x + 18, bw = r.w - 36, by = r.y + 56;
        g.setColor(col(pal.trackBg));
        g.fill(new RoundRectangle2D.Float(bx, by, bw, 12, 12, 12));
        g.setColor(col(socCol));
        g.fill(new RoundRectangle2D.Float(bx, by, bw * (sig.socPct / 100f), 12, 12, 12));

        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textSecondary));
        if (sig.charging) {
            g.drawString(String.format(Locale.US, "直流快充 %.1f kW · 剩 %d 分", Math.abs(sig.powerKw), sig.chargeRemainMin), bx, r.y + r.h - 14);
        } else {
            g.drawString("ODO " + sig.odoKm + " km", bx, r.y + r.h - 14);
            drawRight(g, sig.voltageV + "V · " + sig.currentA + "A", bx + bw, r.y + r.h - 14);
        }
    }

    private static void drawGearStrip(Graphics2D g, VehicleSignals sig, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 20f);
        char[] gears = { 'P', 'R', 'N', 'D' };
        float cy = r.y + r.h * 0.5f;
        for (int i = 0; i < 4; i++) {
            boolean act = sig.gear == gears[i];
            float cx = r.x + 30f + i * 34f;
            if (act) {
                g.setColor(col(gears[i] == 'R' ? pal.danger : pal.accent));
                g.fill(new RoundRectangle2D.Float(cx - 15, cy - 13, 30, 26, 16, 16));
                g.setFont(pickFont(Font.BOLD, 17f));
                g.setColor(Color.WHITE);
            } else {
                g.setFont(pickFont(Font.BOLD, 14f));
                g.setColor(col(pal.textMuted));
            }
            drawCentered(g, String.valueOf(gears[i]), cx, cy + 6f);
        }
        String mode = sig.driveModeLabel();
        int mCol = sig.driveMode == 3 ? pal.warn : (sig.driveMode == 1 ? pal.regen : pal.accent);
        RoundRectangle2D mb = new RoundRectangle2D.Float(r.x + r.w - 76, cy - 12, 64, 24, 24, 24);
        g.setColor(col(ClusterPalette.withAlpha(mCol, 0.22f)));
        g.fill(mb);
        g.setFont(pickFont(Font.BOLD, 12f));
        g.setColor(col(mCol));
        drawCentered(g, mode, r.x + r.w - 44, cy + 4.5f);
    }

    private static void drawTrafficLimit(Graphics2D g, VehicleSignals sig, int limit,
                                         boolean tlOn, int tlColor, int tlSec, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 20f);
        float cy = r.y + r.h * 0.5f;
        if (tlOn) {
            int lc = tlColor == 1 ? pal.danger : (tlColor == 2 ? pal.regen : pal.warn);
            g.setColor(col(lc));
            g.fill(new Ellipse2D.Float(r.x + 16, cy - 7, 14, 14));
            g.setFont(pickFont(Font.BOLD, 16f));
            g.drawString((tlColor == 1 ? "红灯 " : "绿灯 ") + tlSec + "s", r.x + 38, cy + 6f);
        } else {
            g.setFont(pickFont(Font.PLAIN, 13f));
            g.setColor(col(pal.textMuted));
            g.drawString("路况畅通", r.x + 18, cy + 5f);
        }
        if (limit > 0) {
            float sx = r.x + r.w - 24;
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Float(sx - 15, cy - 15, 30, 30));
            g.setStroke(new BasicStroke(3f));
            g.setColor(col(0xFFE11D48));
            g.draw(new Ellipse2D.Float(sx - 14, cy - 14, 28, 28));
            g.setFont(pickFont(Font.BOLD, 13f));
            g.setColor(col(sig.speedKmh > limit ? 0xFFE11D48 : 0xFF0F172A));
            drawCentered(g, String.valueOf(limit), sx, cy + 4.5f);
        }
    }

    private static void drawNavCard(Graphics2D g, boolean active, int turnCode, String dist, String road,
                                    String remain, String eta, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 20f);
        if (!active) {
            g.setFont(pickFont(Font.PLAIN, 16f));
            g.setColor(col(pal.textMuted));
            drawCentered(g, "等待高德 / 车机导航引导…", r.x + r.w * 0.5f, r.y + r.h * 0.56f);
            return;
        }
        float bx = r.x + 16, by = r.y + (r.h - 66) * 0.5f;
        g.setColor(col(ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.24f : 0.16f)));
        g.fill(new RoundRectangle2D.Float(bx, by, 66, 66, 24, 24));
        float cx = bx + 33, cy = by + 33;
        g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(col(pal.accent));
        if (turnCode == 2) {
            g.draw(new Line2D.Float(cx - 8, cy + 16, cx - 8, cy - 4));
            g.draw(new Line2D.Float(cx - 8, cy - 4, cx + 12, cy - 4));
            g.draw(new Line2D.Float(cx + 12, cy - 4, cx + 4, cy - 12));
            g.draw(new Line2D.Float(cx + 12, cy - 4, cx + 4, cy + 4));
        } else {
            g.draw(new Line2D.Float(cx, cy + 16, cx, cy - 14));
            g.draw(new Line2D.Float(cx, cy - 14, cx - 9, cy - 5));
            g.draw(new Line2D.Float(cx, cy - 14, cx + 9, cy - 5));
        }

        float tx = bx + 82;
        g.setFont(pickFont(Font.BOLD, 28f));
        g.setColor(col(pal.textPrimary));
        g.drawString(dist, tx, r.y + 42);
        float dw = g.getFontMetrics().stringWidth(dist) + 12;
        g.setFont(pickFont(Font.BOLD, 20f));
        g.setColor(col(pal.textSecondary));
        g.drawString(road, tx + dw, r.y + 40);

        g.setFont(pickFont(Font.PLAIN, 15f));
        g.setColor(col(pal.textSecondary));
        g.drawString(remain, tx, r.y + r.h - 20);
        g.setColor(col(pal.accent));
        drawRight(g, eta, r.x + r.w - 18, r.y + r.h - 20);
    }

    private static void drawCarStage(Graphics2D g, VehicleSignals sig, ClusterPalette pal, WidgetRect r, BufferedImage nomCar) {
        float cx = r.x + r.w * 0.5f, topY = r.y + 10, botY = r.y + r.h - 8;
        g.setStroke(new BasicStroke(2.2f));
        g.setColor(col(pal.roadLine));
        g.draw(new Line2D.Float(cx - r.w * 0.16f, topY, cx - r.w * 0.42f, botY));
        g.draw(new Line2D.Float(cx + r.w * 0.16f, topY, cx + r.w * 0.42f, botY));

        int glow = sig.doorMask != 0 ? pal.warn : pal.accent;
        g.setPaint(new RadialGradientPaint(new Point2D.Float(cx, r.y + r.h * 0.70f), r.w * 0.28f,
                new float[] { 0f, 1f },
                new Color[] { col(ClusterPalette.withAlpha(glow, 0.30f)), new Color(0, 0, 0, 0) }));
        g.fill(new Ellipse2D.Float(cx - r.w * 0.32f, r.y + r.h * 0.42f, r.w * 0.64f, r.h * 0.52f));

        if (nomCar != null) {
            float bh = r.h * 0.88f;
            float bw = bh * ((float) nomCar.getWidth() / Math.max(1, nomCar.getHeight()));
            g.drawImage(nomCar, Math.round(cx - bw * 0.5f), Math.round(r.y + (r.h - bh) * 0.5f),
                    Math.round(bw), Math.round(bh), null);
        }
        if (sig.doorMask != 0) {
            g.setFont(pickFont(Font.BOLD, 13f));
            g.setColor(col(pal.warn));
            drawCentered(g, "车门 / 尾门已开启", cx, r.y + r.h - 10);
        }
    }

    private static void drawMediaLyric(Graphics2D g, String song, String artist, String lPrev,
                                       String lCur, String lNext, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 20f);
        boolean compact = r.h < 120;
        float art = compact ? (r.h - 24f) : 58f;
        float ax = r.x + 16, ay = r.y + (compact ? 12 : 16);
        g.setColor(col(pal.pillFill));
        g.fill(new RoundRectangle2D.Float(ax, ay, art, art, 16, 16));
        g.setFont(pickFont(Font.BOLD, 24f));
        g.setColor(col(pal.accent));
        drawCentered(g, "♪", ax + art * 0.5f, ay + art * 0.5f + 8);

        float tx = ax + art + 14;
        g.setFont(pickFont(Font.BOLD, compact ? 16f : 17f));
        g.setColor(col(pal.textPrimary));
        g.drawString(song, tx, ay + (compact ? 22 : 24));
        if (compact) {
            g.setFont(pickFont(Font.PLAIN, 14f));
            g.setColor(col(pal.accent));
            g.drawString(lCur, tx, ay + 46);
        } else {
            g.setFont(pickFont(Font.PLAIN, 13f));
            g.setColor(col(pal.textSecondary));
            g.drawString(artist, tx, ay + 46);
            float ly = ay + art + 22;
            g.setFont(pickFont(Font.PLAIN, 13f));
            g.setColor(col(pal.textMuted));
            g.drawString(lPrev, r.x + 16, ly);
            g.setFont(pickFont(Font.BOLD, 17f));
            g.setColor(col(pal.textPrimary));
            g.drawString(lCur, r.x + 16, ly + 25);
            g.setFont(pickFont(Font.PLAIN, 13f));
            g.setColor(col(pal.textMuted));
            g.drawString(lNext, r.x + 16, ly + 48);

            float py = r.y + r.h - 20;
            g.setColor(col(pal.trackBg));
            g.fill(new RoundRectangle2D.Float(r.x + 16, py, r.w - 32, 5, 5, 5));
            g.setColor(col(pal.accent));
            g.fill(new RoundRectangle2D.Float(r.x + 16, py, (r.w - 32) * 0.62f, 5, 5, 5));
        }
    }

    private static void drawTripTpmsCard(Graphics2D g, VehicleSignals sig, TripComputer.Snapshot tr,
                                         int page, ClusterPalette pal, WidgetRect r) {
        drawGlassCard(g, r, pal, 20f);
        String[] titles = { "本次行程 · 电耗", "四轮胎压监控", "三电实时参数" };
        g.setFont(pickFont(Font.BOLD, 14f));
        g.setColor(col(pal.textSecondary));
        g.drawString(titles[page % 3], r.x + 18, r.y + 26);
        for (int i = 0; i < 3; i++) {
            g.setColor(col(i == page ? pal.accent : pal.trackBg));
            float d = i == page ? 8 : 6;
            g.fill(new Ellipse2D.Float(r.x + r.w - 44 + i * 12, r.y + 21 - d * 0.5f, d, d));
        }
        if (page == 0) {
            g.setFont(pickFont(Font.BOLD, r.h < 130 ? 28f : 36f));
            g.setColor(col(pal.textPrimary));
            g.drawString(String.format(Locale.US, "%.1f", tr.avgKwhPer100Km), r.x + 18, r.y + (r.h < 130 ? 64 : 74));
            g.setFont(pickFont(Font.PLAIN, 13f));
            g.setColor(col(pal.textMuted));
            g.drawString("kWh/100km", r.x + 106, r.y + (r.h < 130 ? 62 : 72));
            float rowY = r.y + r.h - (r.h < 130 ? 18 : 54);
            g.setFont(pickFont(Font.PLAIN, 14f));
            g.setColor(col(pal.textSecondary));
            g.drawString(String.format(Locale.US, "里程 %.1f km", tr.tripKm), r.x + 18, rowY);
            g.setColor(col(pal.regen));
            drawRight(g, String.format(Locale.US, "回收 %.2f kWh", tr.regenKwh), r.x + r.w - 18, rowY);
            if (r.h >= 130) {
                g.setColor(col(pal.textMuted));
                g.drawString(String.format(Locale.US, "净耗 %.2f kWh", tr.netKwh), r.x + 18, r.y + r.h - 22);
                drawRight(g, String.format(Locale.US, "峰值 %.1f kW", tr.peakPowerKw), r.x + r.w - 18, r.y + r.h - 22);
            }
        } else {
            String[] pos = { "左前", "右前", "左后", "右后" };
            float hw = (r.w - 44f) * 0.5f, ch = (r.h - 52f) * 0.5f;
            for (int i = 0; i < 4; i++) {
                VehicleSignals.TpmsWheel tw = sig.tpms[i];
                float cx = r.x + 16 + (i % 2) * (hw + 12), cy = r.y + 38 + (i / 2) * (ch + 8);
                g.setColor(col(tw.alarm ? ClusterPalette.withAlpha(pal.danger, 0.22f) : pal.pillFill));
                g.fill(new RoundRectangle2D.Float(cx, cy, hw, ch, 14, 14));
                g.setFont(pickFont(Font.PLAIN, 12f));
                g.setColor(col(tw.alarm ? pal.danger : pal.textMuted));
                g.drawString(pos[i], cx + 10, cy + 17);
                g.setFont(pickFont(Font.BOLD, 15f));
                g.setColor(col(tw.alarm ? pal.danger : pal.textPrimary));
                drawRight(g, tw.pressureKpa > 0 ? String.format(Locale.US, "%.1f bar", tw.pressureKpa / 100f) : "--",
                        cx + hw - 10, cy + ch - 10);
            }
        }
    }

    private static void drawSafetyBanner(Graphics2D g, VehicleSignals.SafetyAlert alert, ClusterPalette pal) {
        g.setColor(col(alert.severity >= 2 ? pal.danger : pal.warn));
        g.fill(new RoundRectangle2D.Float(372, 62, 536, 42, 40, 40));
        g.setFont(pickFont(Font.BOLD, 16f));
        g.setColor(Color.WHITE);
        drawCentered(g, "! " + alert.title + " · " + alert.detail, 640, 89);
    }

    private static VehicleSignals makeSample(int speed, char gear, int mode, float kw, int soc, int range,
                                             boolean charging, boolean night, int doors, int lamps08, int lamps0c,
                                             int lfStatus, int lfP) {
        byte[] p10 = new byte[112], p11 = new byte[56];
        putLe32(p10, 0x08, lamps08);
        putLe32(p10, 0x0C, lamps0c);
        putLe32(p10, 0x10, doors);
        putLe32(p10, 0x14, 18420);
        putLe32(p10, 0x18, 124);
        putLe32(p10, 0x1C, speed | ((32768 + speed * 45) << 16));
        int pwrRaw = Math.max(0, Math.round(kw * 10f) + 1020);
        putLe32(p10, 0x20, pwrRaw | (412 << 16));
        putLe32(p10, 0x24, (1000 + Math.round(kw * 2.4f)) | (range << 16));
        putLe32(p10, 0x28, 28 | (soc << 16));
        putLe32(p10, 0x38, mode << 24);
        p10[0x3C] = (byte) gear;
        if (charging) putLe32(p10, 0x44, 3 << 8);
        putLe32(p10, 0x48, lfStatus | (lfP << 16) | (175 << 24));
        putLe32(p10, 0x4C, 174 | (174 << 8) | (0 << 16) | (100 << 24));
        p10[0x68] = (byte) (night ? 1 : 2);
        p11[0x04] = 1; p11[0x08] = 14; p11[0x09] = 28;
        return VehicleSignals.parse(p10, p11, night ? 1 : 2, 0);
    }

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "docs/previews/v5");
        BufferedImage nomCar = null;
        File carFile = new File("firmware/img_NomCar.png");
        if (carFile.exists()) nomCar = ImageIO.read(carFile);

        TripComputer.Snapshot trip = new TripComputer.Snapshot(12.4f, 1180, 1.56f, 0.34f, 12.6f, 38f, 82, 34.2f, 0f);
        int baseLamps = (1 << 0) | (1 << 2) | (1 << 6) | (1 << 22); // READY, LowBeam, TurnL, AVH

        renderOne(new File(outDir, "v5_starlight_night_driving.png"), ClusterLayoutConfig.PRESET_STARLIGHT_MINIMAL, true,
                makeSample(68, 'D', 0, 14.5f, 78, 312, false, true, 0, baseLamps, 0, 0, 174),
                trip, true, 2, "200米", "右转进入 里大线", "剩 3.2km · 6分", "14:34 到", 60,
                true, 1, 18, "爱慢慢慢慢来", "林俊杰", "窗外的风轻轻吹过", "爱慢慢慢慢来 陪你去看海", "星河在夜空缓缓盛开", 0, nomCar);

        renderOne(new File(outDir, "v5_starlight_day_driving.png"), ClusterLayoutConfig.PRESET_STARLIGHT_MINIMAL, false,
                makeSample(52, 'D', 1, -6.4f, 84, 338, false, false, 0, (1 << 0) | (1 << 22), 0, 0, 175),
                trip, true, 0, "850米", "直行 滨海大道", "剩 8.6km · 14分", "14:42 到", 70,
                true, 2, 24, "晴天", "周杰伦", "故事的小黄花", "从出生那年就飘着", "童年的荡秋千", 1, nomCar);

        renderOne(new File(outDir, "v5_dualarc_night_driving.png"), ClusterLayoutConfig.PRESET_AERO_DUAL_ARC, true,
                makeSample(96, 'D', 3, 52.0f, 65, 256, false, true, 0, (1 << 0) | (1 << 2) | (1 << 3), 0, 0, 175),
                trip, true, 2, "500米", "驶出 绕城高速出口", "剩 18km · 16分", "14:44 到", 100,
                false, 0, 0, "夜曲", "周杰伦", "", "为你弹奏萧邦的夜曲", "", 0, nomCar);

        renderOne(new File(outDir, "v5_dualarc_day_driving.png"), ClusterLayoutConfig.PRESET_AERO_DUAL_ARC, false,
                makeSample(45, 'D', 1, -11.2f, 91, 368, false, false, 0, (1 << 0) | (1 << 7), 0, 0, 174),
                trip, true, 0, "1.2公里", "沿 人民中路 直行", "剩 4.5km · 9分", "14:37 到", 60,
                true, 2, 12, "稻香", "周杰伦", "", "还记得你说家是唯一的城堡", "", 1, nomCar);

        renderOne(new File(outDir, "v5_alert_doors_tpms_night.png"), ClusterLayoutConfig.PRESET_STARLIGHT_MINIMAL, true,
                makeSample(18, 'D', 0, 4.2f, 46, 182, false, true, (1 << 0) | (1 << 5),
                        (1 << 0) | (1 << 8) | (1 << 28) | (1 << 29), (1 << 4), 1, 130),
                trip, false, 0, "", "", "", "", 60,
                false, 0, 0, "未在播放音乐", "", "", "", "", 1, nomCar);

        renderOne(new File(outDir, "v5_charging_night.png"), ClusterLayoutConfig.PRESET_STARLIGHT_MINIMAL, true,
                makeSample(0, 'P', 0, -42.5f, 74, 296, true, true, 0, (1 << 11) | (1 << 12) | (1 << 20), 0, 0, 175),
                trip, false, 0, "", "", "", "", 0,
                false, 0, 0, "充电小憩 · 轻音乐", "ClusterPad Radio", "", "直流快充中 · 电池温度正常", "", 0, nomCar);
    }
}
