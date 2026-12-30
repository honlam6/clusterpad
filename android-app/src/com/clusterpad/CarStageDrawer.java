package com.clusterpad;

/**
 * 30-layer car model stage with 3D perspective road carpet, ambient-occlusion ground shadow,
 * headlight cone and full door/light linkage. Car model upscale is clamped to 1.0x-1.25x and
 * drawn with filtered/dithered bitmap sampling for crisp edges.
 */
public final class CarStageDrawer {
    private final CommonWidgetDrawers common;
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();
    private final ClusterPath path = new ClusterPath();

    public CarStageDrawer(CommonWidgetDrawers common) {
        this.common = common;
    }

    public void draw(RenderCtx ctx, WidgetRect r) {
        draw(ctx, r, 0, false, true);
    }

    /** @param tacticalGrid if true, draws a HUD scan-grid floor (Aero HUD); gridColor=0 uses palette accent. */
    public void draw(RenderCtx ctx, WidgetRect r, int gridColor, boolean tacticalGrid) {
        draw(ctx, r, gridColor, tacticalGrid, true);
    }

    /** @param road if false, draws only the car + AO shadow + lights (styles with their own road/grid). */
    public void draw(RenderCtx ctx, WidgetRect r, int gridColor, boolean tacticalGrid, boolean road) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        VehicleSignals sig = st.signals;
        ClusterPalette pal = ctx.pal;
        float cx = r.x + r.w * 0.5f, topY = r.y + 6f, botY = r.y + r.h - 8f;
        int roadTint = sig.powerKw < -1f ? pal.regen : (sig.driveMode == 0 ? pal.accent : sig.driveModeColor(pal));

        if (road) {
            // 3D perspective road carpet
            path.reset();
            path.moveTo(cx - r.w * 0.15f, topY);
            path.lineTo(cx + r.w * 0.15f, topY);
            path.lineTo(cx + r.w * 0.47f, botY);
            path.lineTo(cx - r.w * 0.47f, botY);
            path.close();
            ClusterShader roadSh = common.shaders().linear(9300, cx, topY, cx, botY,
                    0x00000000, ClusterPalette.withAlpha(roadTint, pal.isNight ? 0.20f : 0.13f));
            c.drawPath(path, fill.fillShader(roadSh));

            if (tacticalGrid) {
                int gc = gridColor != 0 ? gridColor : ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.30f : 0.22f);
                ClusterPaint gp = stroke.stroke(gc, 1.8f);
                for (int i = 1; i <= 4; i++) {
                    float t = i / 5f;
                    float gy = topY + (botY - topY) * t * t;
                    float halfW = r.w * (0.15f + 0.32f * t * t);
                    c.drawLine(cx - halfW, gy, cx + halfW, gy, gp);
                }
                for (int i = -2; i <= 2; i++) {
                    float bx = cx + i * r.w * 0.14f;
                    c.drawLine(cx + i * r.w * 0.06f, topY, bx, botY, gp);
                }
            }

            // Lane edges (>= 2.5px to survive YUV420)
            ClusterPaint edge = stroke.stroke(ClusterPalette.withAlpha(roadTint, pal.isNight ? 0.60f : 0.46f), 2.6f);
            c.drawLine(cx - r.w * 0.15f, topY, cx - r.w * 0.47f, botY, edge);
            c.drawLine(cx + r.w * 0.15f, topY, cx + r.w * 0.47f, botY, edge);
        }

        // Car sizing: clamp upscale to 1.0x..1.25x of the 109x108 NomCar source
        float avail = botY - topY;
        float s = Math.max(1.0f, Math.min(1.25f, (avail * 0.62f) / 108f));
        if (108f * s > avail + 2f) s = Math.max(0.8f, (avail + 2f) / 108f);
        float baseW = 109f * s;
        float baseX = cx - baseW * 0.5f;
        float baseY = botY - 108f * s - 6f;

        // Ambient occlusion ground shadow
        ClusterShader ao = common.shaders().radial(9301, cx, baseY + 104f * s, 74f * s,
                pal.isNight ? 0xC0000000 : 0x66000000, 0x00000000);
        c.drawOval(cx - 78f * s, baseY + 84f * s, cx + 78f * s, baseY + 118f * s, fill.fillShader(ao));

        if (st.carBaseBitmap != null && st.carBaseBitmap.valid()) {
            boolean lowOn = (sig.lightMask & VehicleSignals.LIGHT_LOW_BEAM) != 0 || sig.hasLamp(VehicleSignals.LAMP_LOW_BEAM);
            boolean highOn = (sig.lightMask & VehicleSignals.LIGHT_HIGH_BEAM) != 0 || sig.hasLamp(VehicleSignals.LAMP_HIGH_BEAM);
            // 1. Front headlight cone (above car front)
            if (highOn && valid(st.carHighBeamBitmap)) {
                layer(c, st.carHighBeamBitmap, baseX, baseY, s, 0f, -60f, 110f, 67f, 255);
            } else if (lowOn && valid(st.carLowBeamBitmap)) {
                layer(c, st.carLowBeamBitmap, baseX, baseY, s, 1f, -61f, 106f, 75f, 255);
            } else if (pal.isNight && (lowOn || highOn)) {
                path.reset();
                path.moveTo(baseX + 20f * s, baseY + 6f * s);
                path.lineTo(baseX + 89f * s, baseY + 6f * s);
                path.lineTo(baseX + 125f * s, Math.max(topY, baseY - 62f * s));
                path.lineTo(baseX - 16f * s, Math.max(topY, baseY - 62f * s));
                path.close();
                ClusterShader beam = common.shaders().linear(9302, cx, baseY + 6f * s, cx, Math.max(topY, baseY - 62f * s),
                        0x38BAE6FD, 0x00BAE6FD);
                c.drawPath(path, fill.fillShader(beam));
            }
            // 2. Car body + tailgate
            layer(c, st.carBaseBitmap, baseX, baseY, s, 0f, 0f, 109f, 108f, 255);
            if ((sig.doorMask & VehicleSignals.DOOR_TAIL) != 0) {
                layer(c, st.carDoorTailBitmap, baseX, baseY, s, 26f, 28f, 59f, 77f, 255);
            } else if (valid(st.carDoorTailClosedBitmap)) {
                layer(c, st.carDoorTailClosedBitmap, baseX, baseY, s, 26f, 28f, 59f, 77f, 255);
            }
            // 3. Side doors
            if ((sig.doorMask & VehicleSignals.DOOR_FL) != 0) layer(c, st.carDoorFlBitmap, baseX, baseY, s, -4f, 2f, 33f, 37f, 255);
            if ((sig.doorMask & VehicleSignals.DOOR_FR) != 0) layer(c, st.carDoorFrBitmap, baseX, baseY, s, 81f, 2f, 33f, 37f, 255);
            if ((sig.doorMask & VehicleSignals.DOOR_RL) != 0) layer(c, st.carDoorRlBitmap, baseX, baseY, s, -10f, 11f, 37f, 43f, 255);
            if ((sig.doorMask & VehicleSignals.DOOR_RR) != 0) layer(c, st.carDoorRrBitmap, baseX, baseY, s, 83f, 11f, 37f, 43f, 255);
            // 4. Rear lights
            boolean brakeOn = (sig.lightMask & VehicleSignals.LIGHT_BRAKE) != 0;
            boolean posOn = (sig.lightMask & VehicleSignals.LIGHT_POSITION) != 0 || lowOn || highOn;
            if (brakeOn) {
                layer(c, st.carBrakeBitmap, baseX, baseY, s, 40f, 36f, 29f, 9f, 255);
                layer(c, st.carBrakeLeftBitmap, baseX, baseY, s, 13f, 63f, 18f, 20f, 255);
                layer(c, st.carBrakeRightBitmap, baseX, baseY, s, 79f, 63f, 16f, 20f, 255);
            } else if (posOn) {
                if (valid(st.carBrakeLeftBitmap) || valid(st.carBrakeRightBitmap)) {
                    layer(c, st.carBrakeLeftBitmap, baseX, baseY, s, 13f, 63f, 18f, 20f, 165);
                    layer(c, st.carBrakeRightBitmap, baseX, baseY, s, 79f, 63f, 16f, 20f, 165);
                } else {
                    layer(c, st.carPosLightBitmap, baseX, baseY, s, 21f, 68f, 68f, 16f, 255);
                }
            }
            if ((sig.lightMask & VehicleSignals.LIGHT_REVERSE) != 0 || sig.gear == 'R') {
                layer(c, st.carReverseBitmap, baseX, baseY, s, 41f, 78f, 26f, 12f, 255);
            }
            if ((sig.lightMask & VehicleSignals.LIGHT_REAR_FOG) != 0) {
                layer(c, st.carRearFogBitmap, baseX, baseY, s, 41f, 74f, 26f, 20f, 255);
            }
            if ((sig.lightMask & VehicleSignals.LIGHT_TURN_L) != 0 || sig.hasLamp(VehicleSignals.LAMP_TURN_LEFT)) {
                layer(c, st.carTurnLeftBitmap, baseX, baseY, s, 12f, 17f, 19f, 67f, 255);
            }
            if ((sig.lightMask & VehicleSignals.LIGHT_TURN_R) != 0 || sig.hasLamp(VehicleSignals.LAMP_TURN_RIGHT)) {
                layer(c, st.carTurnRightBitmap, baseX, baseY, s, 78f, 17f, 20f, 67f, 255);
            }
        } else {
            float cw = Math.min(r.w * 0.26f, 118f), ch = Math.min(avail * 0.6f, 136f);
            c.drawRoundRect(cx - cw * 0.5f, baseY + 108f * s - ch, cx + cw * 0.5f, baseY + 108f * s,
                    24f, 24f, fill.fill(pal.isNight ? 0xFF1E293B : 0xFFCBD5E1));
            c.drawRoundRect(cx - cw * 0.5f, baseY + 108f * s - ch, cx + cw * 0.5f, baseY + 108f * s,
                    24f, 24f, stroke.stroke(pal.accent, 2.2f));
        }
    }

    private static boolean valid(ClusterImage img) {
        return img != null && img.valid();
    }

    private void layer(ClusterCanvas c, ClusterImage img, float baseX, float baseY, float s,
                       float dx, float dy, float w, float h, int alpha) {
        if (!valid(img)) return;
        c.drawImage(img, 0f, 0f, img.width, img.height,
                baseX + dx * s, baseY + dy * s, w * s, h * s, alpha);
    }
}
