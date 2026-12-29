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
 * Flagship automotive-grade offline 1280x480 PNG visual verifier for ClusterPad v5.0.
 * Renders 4 distinct luxury styles (Horizon Pro, Taycan Chrono, Aurora Wing, Vinyl Stage)
 * with zero boxed-PPT clutter, 60-tick precision optical dials, 3D glowing road horizon,
 * closed-tailgate composite NomCar, and Day/Night cinema lighting.
 */
public final class RenderPreviewHost {
    private static final int W = 1280;
    private static final int H = 480;

    private static Color col(int argb) {
        return new Color((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF);
    }

    private static Color rgba(int r, int g, int b, int a) {
        return new Color(r, g, b, Math.max(0, Math.min(255, a)));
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

    private static Font pickNumFont(int style, float size) {
        String[] prefs = { "DejaVu Sans", "Liberation Sans", "Noto Sans CJK SC", "SansSerif" };
        for (String name : prefs) {
            Font f = new Font(name, style, Math.round(size));
            if (f.canDisplay('8')) return f.deriveFont(size);
        }
        return new Font(Font.SANS_SERIF, style, Math.round(size)).deriveFont(size);
    }

    private static void drawCentered(Graphics2D g, String s, float cx, float y) {
        g.drawString(s, cx - g.getFontMetrics().stringWidth(s) * 0.5f, y);
    }

    private static void drawRight(Graphics2D g, String s, float rx, float y) {
        g.drawString(s, rx - g.getFontMetrics().stringWidth(s), y);
    }

    private static void drawHairlineH(Graphics2D g, float x1, float x2, float y, boolean night) {
        Color edge = night ? rgba(255, 255, 255, 0) : rgba(15, 23, 42, 0);
        Color mid  = night ? rgba(148, 197, 255, 52) : rgba(15, 23, 42, 34);
        g.setPaint(new LinearGradientPaint(x1, y, x2, y, new float[] { 0f, 0.5f, 1f }, new Color[] { edge, mid, edge }));
        g.setStroke(new BasicStroke(1f));
        g.draw(new Line2D.Float(x1, y, x2, y));
    }

    /** Soft borderless floating frosted panel — NO harsh outline! */
    private static void drawSoftGlass(Graphics2D g, float x, float y, float w, float h, float rad, boolean night) {
        RoundRectangle2D rr = new RoundRectangle2D.Float(x, y, w, h, rad * 2, rad * 2);
        if (night) {
            g.setPaint(new LinearGradientPaint(x, y, x, y + h,
                    new float[] { 0f, 1f },
                    new Color[] { rgba(255, 255, 255, 18), rgba(255, 255, 255, 6) }));
        } else {
            g.setPaint(new LinearGradientPaint(x, y, x, y + h,
                    new float[] { 0f, 1f },
                    new Color[] { rgba(255, 255, 255, 215), rgba(248, 250, 252, 165) }));
        }
        g.fill(rr);
        // Ultra-subtle top specular rim only
        g.setPaint(new LinearGradientPaint(x + rad, y, x + w - rad, y,
                new float[] { 0f, 0.5f, 1f },
                new Color[] {
                        rgba(255, 255, 255, 0),
                        night ? rgba(255, 255, 255, 48) : rgba(255, 255, 255, 240),
                        rgba(255, 255, 255, 0)
                }));
        g.setStroke(new BasicStroke(1f));
        g.draw(new Line2D.Float(x + rad, y + 0.5f, x + w - rad, y + 0.5f));
    }

    /** Loads an asset PNG from bundled nomcar_default directory. */
    private static BufferedImage loadNomCarAsset(String name) {
        try {
            File f = new File("android-app/assets/nomcar_default/" + name);
            if (f.exists()) return ImageIO.read(f);
        } catch (Exception ignored) {}
        return null;
    }

    /** Composites built-in yellow Yep Plus NomCar + closed/open tailgate accurately. */
    private static BufferedImage loadCompositeCar(boolean tailOpen) {
        try {
            File baseF = new File("android-app/assets/nomcar_default/NomCar.png");
            if (!baseF.exists()) baseF = new File("firmware/img_NomCar.png");
            if (!baseF.exists()) return null;
            BufferedImage base = ImageIO.read(baseF);
            BufferedImage out = new BufferedImage(base.getWidth(), base.getHeight(), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            g.drawImage(base, 0, 0, null);
            File tailF = new File("android-app/assets/nomcar_default/"
                    + (tailOpen ? "NomCarDoorTailO.png" : "NomCarDoorTailC.png"));
            if (!tailF.exists()) {
                tailF = new File(tailOpen ? "firmware/view_NomCarDoorTailO.png" : "firmware/view_NomCarDoorTailC.png");
            }
            if (tailF.exists()) {
                BufferedImage tail = ImageIO.read(tailF);
                g.drawImage(tail, 26, 28, null);
            }
            g.dispose();
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** Cinema background: obsidian aurora / porcelain dawn + sweeping subtle light ribbons. */
    private static void drawCinemaBackdrop(Graphics2D g, String preset, boolean night, VehicleSignals sig) {
        if (night) {
            g.setPaint(new LinearGradientPaint(0, 0, 0, H,
                    new float[] { 0f, 0.45f, 1f },
                    new Color[] { rgba(3, 6, 13, 255), rgba(7, 14, 28, 255), rgba(3, 7, 15, 255) }));
        } else {
            g.setPaint(new LinearGradientPaint(0, 0, 0, H,
                    new float[] { 0f, 0.50f, 1f },
                    new Color[] { rgba(226, 234, 244, 255), rgba(238, 243, 250, 255), rgba(218, 228, 240, 255) }));
        }
        g.fillRect(0, 0, W, H);

        // Mood glow color based on drive mode / regen / style
        Color mood = sig.powerKw < -1f ? rgba(16, 185, 129, night ? 56 : 32)
                : (sig.driveMode == 3 ? rgba(245, 158, 11, night ? 58 : 30)
                : (ClusterLayoutConfig.PRESET_VINYL_STAGE.equals(preset) ? rgba(139, 92, 246, night ? 62 : 30)
                : rgba(56, 189, 248, night ? 54 : 30)));

        float gx = ClusterLayoutConfig.PRESET_VINYL_STAGE.equals(preset) ? 240f : W * 0.5f;
        float gy = ClusterLayoutConfig.PRESET_VINYL_STAGE.equals(preset) ? 210f : H * 0.58f;
        g.setPaint(new RadialGradientPaint(new Point2D.Float(gx, gy), 520f,
                new float[] { 0f, 0.6f, 1f },
                new Color[] { mood, rgba(mood.getRed(), mood.getGreen(), mood.getBlue(), night ? 14 : 6), rgba(0, 0, 0, 0) }));
        g.fillRect(0, 0, W, H);

        // Top subtle atmospheric dome line
        drawHairlineH(g, 80, W - 80, 50, night);
    }

    /** Crisp minimal top bar: turn chevrons + active lamp pills + time/temp. */
    private static void drawTopBar(Graphics2D g, VehicleSignals sig, boolean night) {
        ClusterPalette pal = ClusterPalette.of(night);
        float cy = 26f;

        // Turn signals
        drawTurnChevron(g, 42, cy, true, sig.hasLamp(VehicleSignals.LAMP_TURN_LEFT), night);
        drawTurnChevron(g, W - 42, cy, false, sig.hasLamp(VehicleSignals.LAMP_TURN_RIGHT), night);

        // Active tell-tale pills centered cleanly
        List<String> labels = new ArrayList<>();
        List<Color> cols = new ArrayList<>();
        if (sig.hasLamp(VehicleSignals.LAMP_READY))      { labels.add("READY"); cols.add(col(pal.regen)); }
        if (sig.hasLamp(VehicleSignals.LAMP_LOW_BEAM))   { labels.add("近光");   cols.add(col(pal.regen)); }
        if (sig.hasLamp(VehicleSignals.LAMP_HIGH_BEAM))  { labels.add("远光");   cols.add(col(pal.accent)); }
        if (sig.hasLamp(VehicleSignals.LAMP_AVH_WORK))   { labels.add("HOLD");  cols.add(col(pal.regen)); }
        if (sig.hasLamp(VehicleSignals.LAMP_EPB_WORK))   { labels.add("EPB");   cols.add(col(pal.danger)); }
        if (sig.hasLamp(VehicleSignals.LAMP_SEATBELT_DRV)) { labels.add("安全带"); cols.add(col(pal.danger)); }
        if (sig.hasLamp(VehicleSignals.LAMP_ABS))        { labels.add("ABS");   cols.add(col(pal.warn)); }
        if (sig.hasLamp(VehicleSignals.LAMP_TPMS))       { labels.add("胎压");   cols.add(col(pal.warn)); }
        if (sig.hasLamp(VehicleSignals.LAMP_CHRG_LINE))  { labels.add("已插枪"); cols.add(col(pal.accent)); }

        g.setFont(pickFont(Font.BOLD, 12.5f));
        FontMetrics fm = g.getFontMetrics();
        float gap = 8f, totalW = 0f;
        float[] ws = new float[labels.size()];
        for (int i = 0; i < labels.size(); i++) {
            ws[i] = fm.stringWidth(labels.get(i)) + 18f;
            totalW += ws[i] + (i > 0 ? gap : 0f);
        }
        float cx = W * 0.5f - totalW * 0.5f;
        for (int i = 0; i < labels.size(); i++) {
            Color c = cols.get(i);
            RoundRectangle2D pill = new RoundRectangle2D.Float(cx, cy - 11, ws[i], 22, 22, 22);
            g.setColor(rgba(c.getRed(), c.getGreen(), c.getBlue(), night ? 42 : 28));
            g.fill(pill);
            g.setColor(c);
            drawCentered(g, labels.get(i), cx + ws[i] * 0.5f, cy + 4.5f);
            cx += ws[i] + gap;
        }

        // Right-side time + temp (left of right turn arrow)
        g.setFont(pickNumFont(Font.BOLD, 17f));
        g.setColor(col(pal.textPrimary));
        String t = sig.clockValid ? String.format(Locale.US, "%02d:%02d", sig.clockHour, sig.clockMin) : "14:28";
        drawRight(g, t, W - 78, cy + 6f);
        g.setFont(pickFont(Font.PLAIN, 14f));
        g.setColor(col(pal.textSecondary));
        drawRight(g, "24°C", W - 140, cy + 5.5f);

        // Left-side subtle ODO + Gear badge (right of left turn arrow)
        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        g.drawString("ODO " + sig.odoKm + " km", 78, cy + 5f);
    }

    private static void drawTurnChevron(Graphics2D g, float cx, float cy, boolean left, boolean on, boolean night) {
        float dir = left ? -1f : 1f;
        Path2D p = new Path2D.Float();
        p.moveTo(cx + dir * 13, cy);
        p.lineTo(cx - dir * 1, cy - 10);
        p.lineTo(cx - dir * 1, cy - 4.5f);
        p.lineTo(cx - dir * 12, cy - 4.5f);
        p.lineTo(cx - dir * 12, cy + 4.5f);
        p.lineTo(cx - dir * 1, cy + 4.5f);
        p.lineTo(cx - dir * 1, cy + 10);
        p.closePath();
        if (on) {
            g.setColor(rgba(34, 197, 94, 70));
            g.fill(new Ellipse2D.Float(cx - 18, cy - 16, 36, 32));
            g.setColor(rgba(34, 197, 94, 255));
        } else {
            g.setColor(night ? rgba(255, 255, 255, 28) : rgba(15, 23, 42, 30));
        }
        g.fill(p);
    }

    /** 3D Luminous Perspective Road + Hero Car with realistic ground shadow & headlight glow. */
    private static void draw3DRoadAndCar(Graphics2D g, float cx, float topY, float botY, float width,
                                         VehicleSignals sig, boolean night, BufferedImage carImg) {
        Color roadTint = sig.powerKw < -1f ? rgba(52, 211, 153, night ? 45 : 32)
                : (sig.driveMode == 3 ? rgba(245, 158, 11, night ? 42 : 28)
                : rgba(56, 189, 248, night ? 42 : 30));

        // Perspective trapezoid road carpet
        Path2D carpet = new Path2D.Float();
        carpet.moveTo(cx - width * 0.16f, topY);
        carpet.lineTo(cx + width * 0.16f, topY);
        carpet.lineTo(cx + width * 0.48f, botY);
        carpet.lineTo(cx - width * 0.48f, botY);
        carpet.closePath();
        g.setPaint(new LinearGradientPaint(cx, topY, cx, botY,
                new float[] { 0f, 0.35f, 1f },
                new Color[] { rgba(roadTint.getRed(), roadTint.getGreen(), roadTint.getBlue(), 0),
                              roadTint,
                              rgba(roadTint.getRed(), roadTint.getGreen(), roadTint.getBlue(), night ? 12 : 8) }));
        g.fill(carpet);

        // Glowing outer lane rails
        g.setPaint(new LinearGradientPaint(cx, topY, cx, botY,
                new float[] { 0f, 0.4f, 1f },
                new Color[] { rgba(56, 189, 248, 0),
                              night ? rgba(125, 211, 252, 160) : rgba(2, 132, 199, 120),
                              rgba(56, 189, 248, 20) }));
        g.setStroke(new BasicStroke(2.2f));
        g.draw(new Line2D.Float(cx - width * 0.16f, topY, cx - width * 0.48f, botY));
        g.draw(new Line2D.Float(cx + width * 0.16f, topY, cx + width * 0.48f, botY));

        // Subtle outer side-lane rails for multi-lane depth
        g.setStroke(new BasicStroke(1.2f));
        g.setPaint(new LinearGradientPaint(cx, topY, cx, botY,
                new float[] { 0f, 0.5f, 1f },
                new Color[] { rgba(255, 255, 255, 0),
                              night ? rgba(255, 255, 255, 34) : rgba(15, 23, 42, 26),
                              rgba(255, 255, 255, 0) }));
        g.draw(new Line2D.Float(cx - width * 0.34f, topY + 20, cx - width * 0.85f, botY));
        g.draw(new Line2D.Float(cx + width * 0.34f, topY + 20, cx + width * 0.85f, botY));

        // Realistic ground shadow + subtle halo under car
        float carH = (botY - topY) * 0.72f;
        float carY = botY - carH - 12f;
        g.setPaint(new RadialGradientPaint(new Point2D.Float(cx, carY + carH * 0.82f), carH * 0.72f,
                new float[] { 0f, 0.6f, 1f },
                new Color[] { rgba(0, 0, 0, night ? 185 : 85), rgba(0, 0, 0, night ? 70 : 25), rgba(0, 0, 0, 0) }));
        g.fill(new Ellipse2D.Float(cx - carH * 0.68f, carY + carH * 0.64f, carH * 1.36f, carH * 0.38f));

        if (carImg != null) {
            float s = carH / 108f;
            float baseW = 109f * s;
            float baseX = cx - baseW * 0.5f;
            float baseY = carY;

            boolean lowOn = sig.hasLamp(VehicleSignals.LAMP_LOW_BEAM);
            boolean highOn = sig.hasLamp(VehicleSignals.LAMP_HIGH_BEAM);
            if (highOn) {
                BufferedImage hb = loadNomCarAsset("NomCarHighBeam.png");
                if (hb != null) {
                    g.drawImage(hb, Math.round(baseX + 0f * s), Math.round(baseY - 60f * s),
                            Math.round(110f * s), Math.round(67f * s), null);
                }
            } else if (lowOn) {
                BufferedImage lb = loadNomCarAsset("NomCarLowBeam.png");
                if (lb != null) {
                    g.drawImage(lb, Math.round(baseX + 1f * s), Math.round(baseY - 61f * s),
                            Math.round(106f * s), Math.round(75f * s), null);
                }
            }

            g.drawImage(carImg, Math.round(baseX), Math.round(baseY), Math.round(baseW), Math.round(carH), null);

            if (lowOn || highOn) {
                Composite oldC = g.getComposite();
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.65f));
                BufferedImage bl = loadNomCarAsset("NomCarBrakeL.png");
                BufferedImage br = loadNomCarAsset("NomCarBrakeR.png");
                if (bl != null) {
                    g.drawImage(bl, Math.round(baseX + 13f * s), Math.round(baseY + 63f * s),
                            Math.round(18f * s), Math.round(20f * s), null);
                }
                if (br != null) {
                    g.drawImage(br, Math.round(baseX + 79f * s), Math.round(baseY + 63f * s),
                            Math.round(16f * s), Math.round(20f * s), null);
                }
                g.setComposite(oldC);
            }
        }
    }

    /** Ultra-precision 60-tick Porsche Taycan / Luxury Optical Chronograph Dial (ZERO box around it!). */
    private static void drawPrecisionDial(Graphics2D g, float cx, float cy, float R,
                                          float minVal, float maxVal, float value, float zeroVal,
                                          String bigText, String unit, String subLabel,
                                          int majorStep, Color accentCol, Color negCol, boolean night) {
        ClusterPalette pal = ClusterPalette.of(night);

        // 1. Subtle recessed optical dial depth
        g.setPaint(new RadialGradientPaint(new Point2D.Float(cx, cy), R * 1.06f,
                new float[] { 0f, 0.78f, 0.94f, 1f },
                new Color[] {
                        night ? rgba(12, 22, 40, 170) : rgba(255, 255, 255, 225),
                        night ? rgba(6, 12, 24, 210) : rgba(236, 242, 250, 220),
                        night ? rgba(120, 165, 220, 48) : rgba(148, 163, 184, 65),
                        rgba(0, 0, 0, 0)
                }));
        g.fill(new Ellipse2D.Float(cx - R * 1.06f, cy - R * 1.06f, R * 2.12f, R * 2.12f));

        // 2. Brushed metallic hairline outer bezel
        g.setStroke(new BasicStroke(1.5f));
        g.setPaint(new LinearGradientPaint(cx, cy - R, cx, cy + R,
                new float[] { 0f, 0.5f, 1f },
                new Color[] {
                        night ? rgba(255, 255, 255, 90) : rgba(255, 255, 255, 250),
                        night ? rgba(125, 211, 252, 45) : rgba(100, 116, 139, 60),
                        night ? rgba(255, 255, 255, 20) : rgba(255, 255, 255, 160)
                }));
        g.draw(new Ellipse2D.Float(cx - R, cy - R, R * 2, R * 2));

        // 3. 60 precision radial tick marks (from 225 deg down to -45 deg = 270 deg sweep!)
        double startDeg = 225.0;
        double sweepDeg = 270.0;
        int totalTicks = 60;
        for (int i = 0; i <= totalTicks; i++) {
            double frac = i / (double) totalTicks;
            double deg = startDeg - frac * sweepDeg;
            double rad = Math.toRadians(deg);
            boolean major = (i % 5 == 0);
            float rOuter = R - 8f;
            float rInner = major ? (R - 21f) : (R - 14f);
            float x1 = cx + (float) (Math.cos(rad) * rInner);
            float y1 = cy - (float) (Math.sin(rad) * rInner);
            float x2 = cx + (float) (Math.cos(rad) * rOuter);
            float y2 = cy - (float) (Math.sin(rad) * rOuter);

            float tVal = minVal + (float) frac * (maxVal - minVal);
            boolean lit = (value >= zeroVal) ? (tVal >= zeroVal && tVal <= value) : (tVal <= zeroVal && tVal >= value);
            if (lit) {
                g.setColor(value < zeroVal ? negCol : accentCol);
                g.setStroke(new BasicStroke(major ? 2.4f : 1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            } else {
                g.setColor(night ? rgba(255, 255, 255, major ? 95 : 38) : rgba(15, 23, 42, major ? 105 : 36));
                g.setStroke(new BasicStroke(major ? 1.8f : 1.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            }
            g.draw(new Line2D.Float(x1, y1, x2, y2));
        }

        // 4. Radial scale numbers
        g.setFont(pickNumFont(Font.BOLD, 11.5f));
        for (int v = Math.round(minVal); v <= Math.round(maxVal); v += majorStep) {
            double frac = (v - minVal) / (double) (maxVal - minVal);
            double deg = startDeg - frac * sweepDeg;
            double rad = Math.toRadians(deg);
            float rNum = R - 34f;
            float nx = cx + (float) (Math.cos(rad) * rNum);
            float ny = cy - (float) (Math.sin(rad) * rNum) + 4f;
            g.setColor(col(pal.textMuted));
            drawCentered(g, String.valueOf(v), nx, ny);
        }

        // 5. Luminous glowing sweep arc
        float clamped = Math.max(minVal, Math.min(maxVal, value));
        double zeroFrac = (zeroVal - minVal) / (double) (maxVal - minVal);
        double valFrac  = (clamped - minVal) / (double) (maxVal - minVal);
        double zeroAngle = startDeg - zeroFrac * sweepDeg;
        double valAngle  = startDeg - valFrac * sweepDeg;
        Color sweepCol = value < zeroVal ? negCol : accentCol;
        float arcR = R - 14f;
        // Soft outer glow pass
        g.setStroke(new BasicStroke(12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(rgba(sweepCol.getRed(), sweepCol.getGreen(), sweepCol.getBlue(), night ? 52 : 34));
        g.draw(new Arc2D.Double(cx - arcR, cy - arcR, arcR * 2, arcR * 2, zeroAngle, valAngle - zeroAngle, Arc2D.OPEN));
        // Crisp inner laser pass
        g.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(sweepCol);
        g.draw(new Arc2D.Double(cx - arcR, cy - arcR, arcR * 2, arcR * 2, zeroAngle, valAngle - zeroAngle, Arc2D.OPEN));

        // 6. Glowing laser tip pointer on rim
        double tipRad = Math.toRadians(valAngle);
        float px1 = cx + (float) (Math.cos(tipRad) * (R - 26f));
        float py1 = cy - (float) (Math.sin(tipRad) * (R - 26f));
        float px2 = cx + (float) (Math.cos(tipRad) * (R - 4f));
        float py2 = cy - (float) (Math.sin(tipRad) * (R - 4f));
        g.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(Color.WHITE);
        g.draw(new Line2D.Float(px1, py1, px2, py2));

        // 7. Center sculptural readout
        g.setFont(pickNumFont(Font.BOLD, 66f));
        g.setColor(night ? Color.WHITE : col(pal.textPrimary));
        drawCentered(g, bigText, cx, cy + 20f);

        g.setFont(pickFont(Font.PLAIN, 15f));
        g.setColor(col(pal.textSecondary));
        drawCentered(g, unit, cx, cy + 46f);

        g.setFont(pickFont(Font.PLAIN, 12.5f));
        g.setColor(col(pal.textMuted));
        drawCentered(g, subLabel, cx, cy + R * 0.72f);
    }

    /** Sleek floating borderless gear + drive mode + traffic light + limit row. */
    private static void drawCenterHudStrip(Graphics2D g, float x, float y, float w, VehicleSignals sig,
                                           int limit, boolean tlOn, int tlColor, int tlSec, boolean night) {
        ClusterPalette pal = ClusterPalette.of(night);
        drawSoftGlass(g, x, y, w, 38, 19, night);
        float cy = y + 19f;

        // P R N D
        char[] gears = { 'P', 'R', 'N', 'D' };
        for (int i = 0; i < 4; i++) {
            boolean act = sig.gear == gears[i];
            float gx = x + 26 + i * 30;
            if (act) {
                g.setColor(col(gears[i] == 'R' ? pal.danger : pal.accent));
                g.fill(new RoundRectangle2D.Float(gx - 13, cy - 11, 26, 22, 14, 14));
                g.setFont(pickNumFont(Font.BOLD, 15f));
                g.setColor(Color.WHITE);
            } else {
                g.setFont(pickNumFont(Font.BOLD, 13.5f));
                g.setColor(col(pal.textMuted));
            }
            drawCentered(g, String.valueOf(gears[i]), gx, cy + 5.5f);
        }

        // Drive Mode pill
        String mode = sig.driveModeLabel();
        int mCol = sig.driveMode == 3 ? pal.warn : (sig.driveMode == 1 ? pal.regen : pal.accent);
        g.setFont(pickNumFont(Font.BOLD, 11.5f));
        g.setColor(col(mCol));
        g.drawString(mode, x + 150, cy + 4.5f);

        // Traffic light on right-center
        if (tlOn) {
            int lc = tlColor == 1 ? pal.danger : (tlColor == 2 ? pal.regen : pal.warn);
            float tx = x + w - (limit > 0 ? 132 : 84);
            g.setColor(col(lc));
            g.fill(new Ellipse2D.Float(tx, cy - 6, 12, 12));
            g.setFont(pickFont(Font.BOLD, 14.5f));
            g.drawString((tlColor == 1 ? "红灯 " : "绿灯 ") + tlSec + "s", tx + 18, cy + 5f);
        }

        // Speed limit sign pinned right
        if (limit > 0) {
            float sx = x + w - 22;
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Float(sx - 13, cy - 13, 26, 26));
            g.setStroke(new BasicStroke(2.8f));
            g.setColor(col(0xFFE11D48));
            g.draw(new Ellipse2D.Float(sx - 12, cy - 12, 24, 24));
            g.setFont(pickNumFont(Font.BOLD, 12f));
            g.setColor(col(sig.speedKmh > limit ? 0xFFE11D48 : 0xFF0F172A));
            drawCentered(g, String.valueOf(limit), sx, cy + 4.5f);
        }
    }

    /** Sleek borderless floating nav ribbon. */
    private static void drawFloatingNav(Graphics2D g, float x, float y, float w, float h,
                                        int turnCode, String dist, String road, String remain, String eta, boolean night) {
        ClusterPalette pal = ClusterPalette.of(night);
        drawSoftGlass(g, x, y, w, h, 20, night);
        float badgeS = Math.min(58f, h - 22f);
        float bx = x + 16, by = y + (h - badgeS) * 0.5f;
        g.setColor(rgba(56, 189, 248, night ? 48 : 34));
        g.fill(new RoundRectangle2D.Float(bx, by, badgeS, badgeS, 20, 20));
        float cx = bx + badgeS * 0.5f, cy = by + badgeS * 0.5f;
        g.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(col(pal.accent));
        if (turnCode == 2) {
            g.draw(new Line2D.Float(cx - 7, cy + 14, cx - 7, cy - 3));
            g.draw(new Line2D.Float(cx - 7, cy - 3, cx + 11, cy - 3));
            g.draw(new Line2D.Float(cx + 11, cy - 3, cx + 4, cy - 10));
            g.draw(new Line2D.Float(cx + 11, cy - 3, cx + 4, cy + 4));
        } else {
            g.draw(new Line2D.Float(cx, cy + 14, cx, cy - 13));
            g.draw(new Line2D.Float(cx, cy - 13, cx - 8, cy - 5));
            g.draw(new Line2D.Float(cx, cy - 13, cx + 8, cy - 5));
        }
        float tx = bx + badgeS + 16;
        g.setFont(pickFont(Font.BOLD, 26f));
        g.setColor(col(pal.textPrimary));
        g.drawString(dist, tx, y + h * 0.44f);
        float dw = g.getFontMetrics().stringWidth(dist) + 10;
        g.setFont(pickFont(Font.BOLD, 18.5f));
        g.setColor(col(pal.textSecondary));
        g.drawString(road, tx + dw, y + h * 0.42f);

        g.setFont(pickFont(Font.PLAIN, 14f));
        g.setColor(col(pal.textMuted));
        g.drawString(remain, tx, y + h - 18);
        g.setFont(pickFont(Font.BOLD, 14f));
        g.setColor(col(pal.accent));
        drawRight(g, eta, x + w - 18, y + h - 18);
    }

    /** STYLE 1: HORIZON PRO (NIO / Xiaomi SU7 / Li Auto open borderless wide-horizon EV cockpit) */
    private static void renderHorizonPro(File out, boolean night, VehicleSignals sig, TripComputer.Snapshot tr,
                                         int limit, boolean tlOn, int tlColor, int tlSec,
                                         int turnCode, String dist, String road, String remain, String eta,
                                         String song, String artist, String lPrev, String lCur, String lNext,
                                         BufferedImage car) throws Exception {
        ClusterPalette pal = ClusterPalette.of(night);
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        setupHQ(g);

        drawCinemaBackdrop(g, ClusterLayoutConfig.PRESET_HORIZON_PRO, night, sig);
        drawTopBar(g, sig, night);

        // Center: Open 3D perspective road & closed-tailgate Yep Plus hero car
        draw3DRoadAndCar(g, W * 0.5f, 204, 466, 540, sig, night, car);
        drawCenterHudStrip(g, 388, 62, 504, sig, limit, tlOn, tlColor, tlSec, night);
        drawFloatingNav(g, 388, 112, 504, 90, turnCode, dist, road, remain, eta, night);

        // Left: Borderless sculptural Speed + curved energy ribbon + clean range/SOC (NO ugly boxes!)
        boolean over = limit > 0 && sig.speedKmh > limit;
        if (night) {
            g.setPaint(new RadialGradientPaint(new Point2D.Float(175, 165), 140f,
                    new float[] { 0f, 1f },
                    new Color[] { over ? rgba(244, 63, 94, 45) : rgba(56, 189, 248, 36), rgba(0, 0, 0, 0) }));
            g.fillRect(20, 56, 330, 210);
        }
        g.setFont(pickNumFont(Font.BOLD, 122f));
        g.setColor(col(over ? pal.danger : pal.textPrimary));
        g.drawString(String.valueOf(sig.speedKmh), 42, 206);
        g.setFont(pickNumFont(Font.PLAIN, 18f));
        g.setColor(col(pal.textMuted));
        g.drawString("km/h", 48, 236);

        // Luminous bidirectional power ribbon (borderless)
        float px = 44, pw = 304, py = 272;
        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        g.drawString(sig.powerKw < -0.2f ? "动能回收" : "实时功率", px, py);
        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        g.setFont(pickNumFont(Font.BOLD, 20f));
        g.setColor(col(pCol));
        drawRight(g, String.format(Locale.US, "%+.1f kW", sig.powerKw), px + pw, py);

        float by = py + 12, zx = px + pw * 0.28f;
        g.setColor(night ? rgba(255, 255, 255, 26) : rgba(15, 23, 42, 22));
        g.fill(new RoundRectangle2D.Float(px, by, pw, 7, 7, 7));
        if (sig.powerKw < -0.1f) {
            float fw = pw * 0.28f * Math.min(1f, -sig.powerKw / 30f);
            g.setColor(col(pal.regen));
            g.fill(new RoundRectangle2D.Float(zx - fw, by, fw, 7, 7, 7));
        } else {
            float fw = pw * 0.72f * Math.min(1f, sig.powerKw / 90f);
            g.setColor(col(pCol));
            g.fill(new RoundRectangle2D.Float(zx, by, fw, 7, 7, 7));
        }
        g.setColor(col(pal.textPrimary));
        g.fillRect(Math.round(zx - 1), Math.round(by - 3), 2, 13);

        drawHairlineH(g, 44, 348, 322, night);

        // Borderless clean Range + SOC + Voltage
        g.setFont(pickNumFont(Font.BOLD, 38f));
        g.setColor(col(pal.textPrimary));
        g.drawString(sig.rangeKm + "", 44, 374);
        float rw = g.getFontMetrics().stringWidth(sig.rangeKm + "");
        g.setFont(pickFont(Font.PLAIN, 15f));
        g.setColor(col(pal.textMuted));
        g.drawString("km", 50 + rw, 372);

        g.setFont(pickNumFont(Font.BOLD, 28f));
        g.setColor(col(pal.regen));
        drawRight(g, sig.socPct + "%", 348, 372);

        g.setColor(night ? rgba(255, 255, 255, 24) : rgba(15, 23, 42, 20));
        g.fill(new RoundRectangle2D.Float(44, 392, 304, 8, 8, 8));
        g.setPaint(new LinearGradientPaint(44, 392, 348, 392,
                new float[] { 0f, 1f }, new Color[] { rgba(16, 185, 129, 255), rgba(56, 189, 248, 255) }));
        g.fill(new RoundRectangle2D.Float(44, 392, 304 * (sig.socPct / 100f), 8, 8, 8));

        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        g.drawString(sig.voltageV + " V  ·  " + sig.currentA + " A", 44, 426);
        drawRight(g, "CLTC 预估", 348, 426);

        // Right: Borderless atmospheric lyrics + Trip/Energy (soft glass, ZERO heavy borders!)
        drawSoftGlass(g, 924, 62, 326, 188, 22, night);
        // Album art glow disc
        g.setPaint(new LinearGradientPaint(942, 80, 996, 134,
                new float[] { 0f, 1f }, new Color[] { rgba(56, 189, 248, 190), rgba(99, 102, 241, 210) }));
        g.fill(new RoundRectangle2D.Float(942, 80, 54, 54, 16, 16));
        g.setFont(pickFont(Font.BOLD, 24f));
        g.setColor(Color.WHITE);
        drawCentered(g, "♪", 969, 115);

        g.setFont(pickFont(Font.BOLD, 17f));
        g.setColor(col(pal.textPrimary));
        g.drawString(song, 1010, 104);
        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        g.drawString(artist, 1010, 124);

        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        g.drawString(lPrev, 944, 162);
        g.setFont(pickFont(Font.BOLD, 17.5f));
        g.setColor(col(pal.textPrimary));
        g.drawString(lCur, 944, 188);
        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        g.drawString(lNext, 944, 212);

        g.setColor(night ? rgba(255, 255, 255, 24) : rgba(15, 23, 42, 20));
        g.fill(new RoundRectangle2D.Float(944, 230, 286, 4, 4, 4));
        g.setColor(col(pal.accent));
        g.fill(new RoundRectangle2D.Float(944, 230, 176, 4, 4, 4));

        // Right-bottom: Soft Trip/Energy summary
        drawSoftGlass(g, 924, 266, 326, 176, 22, night);
        g.setFont(pickFont(Font.PLAIN, 13f));
        g.setColor(col(pal.textMuted));
        g.drawString("本次行程 · 平均电耗", 944, 294);
        String avgStr = String.format(Locale.US, "%.1f", tr.avgKwhPer100Km);
        g.setFont(pickNumFont(Font.BOLD, 42f));
        g.setColor(col(pal.textPrimary));
        g.drawString(avgStr, 944, 348);
        float avgW = g.getFontMetrics().stringWidth(avgStr);
        g.setFont(pickNumFont(Font.PLAIN, 13.5f));
        g.setColor(col(pal.textMuted));
        g.drawString("kWh / 100km", 954 + avgW, 346);
        drawHairlineH(g, 944, 1230, 368, night);
        g.setFont(pickFont(Font.PLAIN, 14f));
        g.setColor(col(pal.textSecondary));
        g.drawString(String.format(Locale.US, "里程  %.1f km", tr.tripKm), 944, 396);
        g.setColor(col(pal.regen));
        drawRight(g, String.format(Locale.US, "回收  %.2f kWh", tr.regenKwh), 1230, 396);
        g.setColor(col(pal.textMuted));
        g.drawString(String.format(Locale.US, "净耗  %.2f kWh", tr.netKwh), 944, 424);
        drawRight(g, String.format(Locale.US, "峰值  %.1f kW", tr.peakPowerKw), 1230, 424);

        g.dispose();
        savePng(img, out);
    }

    /** STYLE 2: TAYCAN CHRONO (Precision 60-tick twin optical dials + carbon/aurora center stage) */
    private static void renderTaycanChrono(File out, boolean night, VehicleSignals sig, TripComputer.Snapshot tr,
                                           int limit, int turnCode, String dist, String road, String remain, String eta,
                                           String song, String lCur, BufferedImage car) throws Exception {
        ClusterPalette pal = ClusterPalette.of(night);
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        setupHQ(g);

        drawCinemaBackdrop(g, ClusterLayoutConfig.PRESET_TAYCAN_CHRONO, night, sig);
        drawTopBar(g, sig, night);

        // Left Precision Power/Regen Chrono Dial (R=154!)
        drawPrecisionDial(g, 206, 232, 154, -30, 90, sig.powerKw, 0,
                String.format(Locale.US, "%+.0f", sig.powerKw), "kW",
                sig.powerKw < -0.2f ? "REGEN" : "POWER", 30,
                sig.driveMode == 3 ? rgba(245, 158, 11, 255) : col(pal.accent),
                col(pal.regen), night);

        // Right Precision Speed Chrono Dial (R=154!)
        boolean over = limit > 0 && sig.speedKmh > limit;
        drawPrecisionDial(g, 1074, 232, 154, 0, 140, sig.speedKmh, 0,
                String.valueOf(sig.speedKmh), "km/h",
                "LIMIT " + (limit > 0 ? limit : "--"), 20,
                over ? col(pal.danger) : col(pal.accent), col(pal.regen), night);

        // Bottom sleek telemetry bars under each dial (borderless!)
        g.setFont(pickNumFont(Font.BOLD, 22f));
        g.setColor(col(pal.textPrimary));
        g.drawString(sig.rangeKm + " km", 64, 434);
        g.setColor(col(pal.regen));
        drawRight(g, sig.socPct + "%", 348, 434);
        g.setColor(night ? rgba(255, 255, 255, 24) : rgba(15, 23, 42, 20));
        g.fill(new RoundRectangle2D.Float(64, 446, 284, 6, 6, 6));
        g.setColor(col(pal.regen));
        g.fill(new RoundRectangle2D.Float(64, 446, 284 * (sig.socPct / 100f), 6, 6, 6));

        String avgS = String.format(Locale.US, "%.1f", tr.avgKwhPer100Km);
        g.setFont(pickNumFont(Font.BOLD, 22f));
        g.setColor(col(pal.textPrimary));
        g.drawString(avgS, 932, 434);
        float aw = g.getFontMetrics().stringWidth(avgS);
        g.setFont(pickFont(Font.PLAIN, 12.5f));
        g.setColor(col(pal.textMuted));
        g.drawString("kWh/100km", 940 + aw, 433);
        g.setColor(col(pal.regen));
        drawRight(g, String.format(Locale.US, "里程 %.1f km", tr.tripKm), 1216, 434);
        drawHairlineH(g, 932, 1216, 448, night);

        // Center stage: Gear/Limit + Floating Nav + 3D Road & Car + Sleek lyric footer
        drawCenterHudStrip(g, 412, 60, 456, sig, limit, false, 0, 0, night);
        drawFloatingNav(g, 412, 108, 456, 86, turnCode, dist, road, remain, eta, night);
        draw3DRoadAndCar(g, W * 0.5f, 202, 392, 420, sig, night, car);

        drawSoftGlass(g, 412, 404, 456, 52, 26, night);
        g.setFont(pickFont(Font.BOLD, 14.5f));
        g.setColor(col(pal.accent));
        g.drawString("♪  " + song, 436, 435);
        g.setFont(pickFont(Font.PLAIN, 14f));
        g.setColor(col(pal.textSecondary));
        drawRight(g, lCur, 848, 435);

        g.dispose();
        savePng(img, out);
    }

    /** STYLE 3: AURORA WING (Symmetric aerodynamic flying light-wings + giant centered hero speed) */
    private static void renderAuroraWing(File out, boolean night, VehicleSignals sig, TripComputer.Snapshot tr,
                                         int limit, boolean tlOn, int tlColor, int tlSec,
                                         int turnCode, String dist, String road, String remain, String eta,
                                         String song, String lCur, BufferedImage car) throws Exception {
        ClusterPalette pal = ClusterPalette.of(night);
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        setupHQ(g);

        drawCinemaBackdrop(g, ClusterLayoutConfig.PRESET_AURORA_WING, night, sig);
        drawTopBar(g, sig, night);

        // Symmetric glowing aerodynamic wing ribbons (left = power/regen, right = speed!)
        drawAeroWingBars(g, true, Math.min(1f, Math.abs(sig.powerKw) / 80f),
                sig.powerKw < -0.2f ? col(pal.regen) : col(pal.accent), night);
        drawAeroWingBars(g, false, Math.min(1f, sig.speedKmh / 140f),
                (limit > 0 && sig.speedKmh > limit) ? col(pal.danger) : col(pal.accent), night);

        // Giant Centered Hero Speed (sculptural centerpiece!)
        g.setFont(pickNumFont(Font.BOLD, 128f));
        g.setColor(night ? Color.WHITE : col(pal.textPrimary));
        drawCentered(g, String.valueOf(sig.speedKmh), W * 0.5f, 174);
        g.setFont(pickNumFont(Font.PLAIN, 16f));
        g.setColor(col(pal.textMuted));
        drawCentered(g, "km/h", W * 0.5f, 200);

        // Gear + Traffic/Limit directly under hero speed
        drawCenterHudStrip(g, 416, 214, 448, sig, limit, tlOn, tlColor, tlSec, night);

        // Hero car glowing on bottom center horizon
        draw3DRoadAndCar(g, W * 0.5f, 260, 466, 460, sig, night, car);

        // Left wing floating readouts (Power + SOC + Trip)
        g.setFont(pickNumFont(Font.BOLD, 34f));
        g.setColor(sig.powerKw < -0.2f ? col(pal.regen) : col(pal.accent));
        g.drawString(String.format(Locale.US, "%+.1f", sig.powerKw), 46, 240);
        g.setFont(pickFont(Font.PLAIN, 14f));
        g.setColor(col(pal.textMuted));
        g.drawString("kW  " + (sig.powerKw < -0.2f ? "动能回收" : "实时功率"), 46, 262);

        drawHairlineH(g, 46, 326, 290, night);
        g.setFont(pickNumFont(Font.BOLD, 32f));
        g.setColor(col(pal.textPrimary));
        g.drawString(sig.rangeKm + " km", 46, 336);
        g.setFont(pickNumFont(Font.BOLD, 24f));
        g.setColor(col(pal.regen));
        drawRight(g, sig.socPct + "%", 326, 334);
        g.setColor(night ? rgba(255, 255, 255, 24) : rgba(15, 23, 42, 20));
        g.fill(new RoundRectangle2D.Float(46, 352, 280, 7, 7, 7));
        g.setColor(col(pal.regen));
        g.fill(new RoundRectangle2D.Float(46, 352, 280 * (sig.socPct / 100f), 7, 7, 7));

        g.setFont(pickFont(Font.PLAIN, 14f));
        g.setColor(col(pal.textSecondary));
        g.drawString(String.format(Locale.US, "均耗 %.1f kWh/100km", tr.avgKwhPer100Km), 46, 404);
        g.setColor(col(pal.textMuted));
        g.drawString(String.format(Locale.US, "里程 %.1f km · 回收 %.2f kWh", tr.tripKm, tr.regenKwh), 46, 430);

        // Right wing floating Nav + Lyric
        drawFloatingNav(g, 916, 224, 328, 108, turnCode, dist, road, remain, eta, night);
        drawSoftGlass(g, 916, 348, 328, 96, 20, night);
        g.setFont(pickFont(Font.BOLD, 15.5f));
        g.setColor(col(pal.textPrimary));
        g.drawString("♪  " + song, 938, 382);
        g.setFont(pickFont(Font.PLAIN, 14.5f));
        g.setColor(col(pal.accent));
        g.drawString(lCur, 938, 414);

        g.dispose();
        savePng(img, out);
    }

    private static void drawAeroWingBars(Graphics2D g, boolean left, float frac, Color colActive, boolean night) {
        int segs = 18;
        int litCount = Math.round(segs * frac);
        for (int i = 0; i < segs; i++) {
            float t = i / (float) (segs - 1);
            float y = 188 - t * 116;
            float len = 18 + t * 52;
            float xStart = left ? (46 + t * 220) : (W - 46 - t * 220);
            float xEnd   = left ? (xStart + len) : (xStart - len);
            boolean lit = i < litCount;
            g.setStroke(new BasicStroke(lit ? 5.5f : 3.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            if (lit) {
                g.setColor(rgba(colActive.getRed(), colActive.getGreen(), colActive.getBlue(), 140 + Math.round(115 * t)));
            } else {
                g.setColor(night ? rgba(255, 255, 255, 24) : rgba(15, 23, 42, 22));
            }
            g.draw(new Line2D.Float(xStart, y, xEnd, y - 6));
        }
    }

    /** STYLE 4: VINYL STAGE (Immersive Vinyl Record + Cinema Lyrics + Clean Right Telemetry) */
    private static void renderVinylStage(File out, boolean night, VehicleSignals sig, TripComputer.Snapshot tr,
                                         int limit, int turnCode, String dist, String road, String remain, String eta,
                                         String song, String artist, String lPrev, String lCur, String lNext,
                                         BufferedImage car) throws Exception {
        ClusterPalette pal = ClusterPalette.of(night);
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        setupHQ(g);

        drawCinemaBackdrop(g, ClusterLayoutConfig.PRESET_VINYL_STAGE, night, sig);
        drawTopBar(g, sig, night);

        // Left: Large realistic spinning Vinyl Record (cx=178, cy=224, R=126)
        float vx = 178, vy = 224, vr = 124;
        // Ambient halo behind vinyl
        g.setPaint(new RadialGradientPaint(new Point2D.Float(vx, vy), vr * 1.45f,
                new float[] { 0f, 0.7f, 1f },
                new Color[] { rgba(139, 92, 246, night ? 95 : 42), rgba(56, 189, 248, night ? 32 : 16), rgba(0, 0, 0, 0) }));
        g.fill(new Ellipse2D.Float(vx - vr * 1.45f, vy - vr * 1.45f, vr * 2.9f, vr * 2.9f));

        // Vinyl disc body
        g.setPaint(new RadialGradientPaint(new Point2D.Float(vx, vy), vr,
                new float[] { 0f, 0.35f, 0.85f, 1f },
                new Color[] { rgba(24, 28, 38, 255), rgba(14, 17, 24, 255), rgba(28, 34, 48, 255), rgba(10, 12, 18, 255) }));
        g.fill(new Ellipse2D.Float(vx - vr, vy - vr, vr * 2, vr * 2));

        // Concentric vinyl grooves
        g.setStroke(new BasicStroke(0.9f));
        for (float r = 52; r < vr - 6; r += 5.5f) {
            g.setColor(rgba(255, 255, 255, (int) (14 + (r % 11))));
            g.draw(new Ellipse2D.Float(vx - r, vy - r, r * 2, r * 2));
        }
        // Center vibrant album art label
        g.setPaint(new LinearGradientPaint(vx - 44, vy - 44, vx + 44, vy + 44,
                new float[] { 0f, 1f }, new Color[] { rgba(168, 85, 247, 255), rgba(56, 189, 248, 255) }));
        g.fill(new Ellipse2D.Float(vx - 44, vy - 44, 88, 88));
        g.setColor(rgba(10, 14, 24, 255));
        g.fill(new Ellipse2D.Float(vx - 9, vy - 9, 18, 18));

        // Cinema Lyrics right beside vinyl
        float lx = 336;
        g.setFont(pickFont(Font.BOLD, 28f));
        g.setColor(col(pal.textPrimary));
        g.drawString(song, lx, 122);
        g.setFont(pickFont(Font.PLAIN, 15f));
        g.setColor(col(pal.textMuted));
        g.drawString(artist + "  ·  Hi-Res 音频", lx, 148);

        g.setFont(pickFont(Font.PLAIN, 16f));
        g.setColor(col(pal.textMuted));
        g.drawString(lPrev, lx, 200);
        g.setFont(pickFont(Font.BOLD, 24f));
        g.setColor(night ? Color.WHITE : col(pal.textPrimary));
        g.drawString(lCur, lx, 238);
        g.setFont(pickFont(Font.PLAIN, 16f));
        g.setColor(col(pal.textMuted));
        g.drawString(lNext, lx, 274);

        // Glowing slim progress bar
        g.setColor(night ? rgba(255, 255, 255, 28) : rgba(15, 23, 42, 22));
        g.fill(new RoundRectangle2D.Float(lx, 304, 480, 5, 5, 5));
        g.setPaint(new LinearGradientPaint(lx, 304, lx + 300, 304,
                new float[] { 0f, 1f }, new Color[] { rgba(168, 85, 247, 255), rgba(56, 189, 248, 255) }));
        g.fill(new RoundRectangle2D.Float(lx, 304, 300, 5, 5, 5));

        // Sleek bottom-left floating nav ribbon
        drawFloatingNav(g, 52, 368, 764, 82, turnCode, dist, road, remain, eta, night);

        // Right column: Clean vertical divider + Sculptural Speed + Gear + Power + SOC
        g.setPaint(new LinearGradientPaint(864, 72, 864, 444,
                new float[] { 0f, 0.5f, 1f },
                new Color[] { rgba(255, 255, 255, 0), night ? rgba(255, 255, 255, 42) : rgba(15, 23, 42, 30), rgba(255, 255, 255, 0) }));
        g.setStroke(new BasicStroke(1f));
        g.draw(new Line2D.Float(864, 72, 864, 444));

        g.setFont(pickNumFont(Font.BOLD, 120f));
        g.setColor(night ? Color.WHITE : col(pal.textPrimary));
        drawRight(g, String.valueOf(sig.speedKmh), 1228, 198);
        g.setFont(pickNumFont(Font.PLAIN, 18f));
        g.setColor(col(pal.textMuted));
        drawRight(g, "km/h", 1228, 228);

        drawCenterHudStrip(g, 896, 248, 336, sig, limit, false, 0, 0, night);

        // Power & Battery minimalist readouts
        g.setFont(pickNumFont(Font.BOLD, 20f));
        g.setColor(sig.powerKw < -0.2f ? col(pal.regen) : col(pal.accent));
        g.drawString(String.format(Locale.US, "%+.1f kW", sig.powerKw), 900, 332);
        g.setFont(pickNumFont(Font.BOLD, 20f));
        g.setColor(col(pal.regen));
        drawRight(g, sig.socPct + "% · " + sig.rangeKm + " km", 1230, 332);

        g.setColor(night ? rgba(255, 255, 255, 24) : rgba(15, 23, 42, 20));
        g.fill(new RoundRectangle2D.Float(900, 348, 330, 7, 7, 7));
        g.setPaint(new LinearGradientPaint(900, 348, 1230, 348,
                new float[] { 0f, 1f }, new Color[] { rgba(16, 185, 129, 255), rgba(56, 189, 248, 255) }));
        g.fill(new RoundRectangle2D.Float(900, 348, 330 * (sig.socPct / 100f), 7, 7, 7));

        g.setFont(pickFont(Font.PLAIN, 14f));
        g.setColor(col(pal.textMuted));
        g.drawString(String.format(Locale.US, "均耗 %.1f kWh/100km", tr.avgKwhPer100Km), 900, 396);
        drawRight(g, String.format(Locale.US, "里程 %.1f km", tr.tripKm), 1230, 396);
        g.drawString(sig.voltageV + "V · " + sig.currentA + "A", 900, 424);
        drawRight(g, "ClusterPad v5.0", 1230, 424);

        g.dispose();
        savePng(img, out);
    }

    private static void setupHQ(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    }

    private static void savePng(BufferedImage img, File out) throws Exception {
        out.getParentFile().mkdirs();
        ImageIO.write(img, "PNG", out);
        System.out.println("Rendered " + out.getPath() + " (" + W + "x" + H + ")");
    }

    private static VehicleSignals makeSample(int speed, char gear, int mode, float kw, int soc, int range,
                                             boolean night, int lamps08) {
        byte[] p10 = new byte[112], p11 = new byte[56];
        putLe32(p10, 0x08, lamps08);
        putLe32(p10, 0x14, 18420);
        putLe32(p10, 0x18, 124);
        putLe32(p10, 0x1C, speed | ((32768 + speed * 45) << 16));
        putLe32(p10, 0x20, Math.max(0, Math.round(kw * 10f) + 1020) | (412 << 16));
        putLe32(p10, 0x24, (1000 + Math.round(kw * 2.4f)) | (range << 16));
        putLe32(p10, 0x28, 28 | (soc << 16));
        putLe32(p10, 0x38, mode << 24);
        p10[0x3C] = (byte) gear;
        p10[0x68] = (byte) (night ? 1 : 2);
        p11[0x04] = 1; p11[0x08] = 14; p11[0x09] = 28;
        return VehicleSignals.parse(p10, p11, night ? 1 : 2, 0);
    }

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "docs/previews/v5");
        BufferedImage closedCar = loadCompositeCar(false);
        TripComputer.Snapshot trip = new TripComputer.Snapshot(12.4f, 1180, 1.56f, 0.34f, 12.6f, 38f, 82, 34.2f, 0f);

        renderHorizonPro(new File(outDir, "v5_horizon_night.png"), true,
                makeSample(68, 'D', 0, 14.5f, 78, 312, true, (1 << 0) | (1 << 2) | (1 << 6) | (1 << 22)),
                trip, 80, true, 1, 18, 2, "200米", "右转进入 里大线", "剩 3.2km · 6分", "14:34 到",
                "爱慢慢慢慢来", "林俊杰", "窗外的风轻轻吹过", "爱慢慢慢慢来 陪你去看海", "星河在夜空缓缓盛开", closedCar);

        renderHorizonPro(new File(outDir, "v5_horizon_day.png"), false,
                makeSample(52, 'D', 1, -6.4f, 84, 338, false, (1 << 0) | (1 << 22)),
                trip, 70, true, 2, 24, 0, "850米", "直行 滨海大道", "剩 8.6km · 14分", "14:42 到",
                "晴天", "周杰伦", "故事的小黄花", "从出生那年就飘着", "童年的荡秋千", closedCar);

        renderTaycanChrono(new File(outDir, "v5_taycan_night.png"), true,
                makeSample(96, 'D', 3, 52.0f, 65, 256, true, (1 << 0) | (1 << 2) | (1 << 3)),
                trip, 100, 2, "500米", "驶出 绕城高速出口", "剩 18km · 16分", "14:44 到",
                "夜曲", "为你弹奏萧邦的夜曲", closedCar);

        renderTaycanChrono(new File(outDir, "v5_taycan_day.png"), false,
                makeSample(48, 'D', 1, -12.0f, 91, 368, false, (1 << 0) | (1 << 7)),
                trip, 60, 0, "1.2公里", "沿 人民中路 直行", "剩 4.5km · 9分", "14:37 到",
                "稻香", "还记得你说家是唯一的城堡", closedCar);

        renderAuroraWing(new File(outDir, "v5_aurora_night.png"), true,
                makeSample(82, 'D', 0, 22.4f, 76, 304, true, (1 << 0) | (1 << 2) | (1 << 22)),
                trip, 90, true, 2, 15, 2, "350米", "前方右转 天府大道", "剩 5.1km · 8分", "14:36 到",
                "星辰大海", "我向你奔赴而来 你就是星辰大海", closedCar);

        renderVinylStage(new File(outDir, "v5_vinyl_night.png"), true,
                makeSample(62, 'D', 0, 11.8f, 80, 320, true, (1 << 0) | (1 << 2)),
                trip, 70, 0, "1.5公里", "沿 环海路 继续直行", "剩 12km · 18分", "14:46 到",
                "Mojito", "周杰伦", "麻烦给我的爱人来一杯 Mojito", "我喜欢阅读她微醺时的眼眸", "而我的咖啡 糖不用太多", closedCar);
    }
}
