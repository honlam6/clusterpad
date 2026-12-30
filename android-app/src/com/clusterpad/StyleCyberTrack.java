package com.clusterpad;

import java.util.Locale;

/** Style 5: Cyber Track — 赛道竞速 (top RPM band, slanted 120px speed, 2x2 TPMS heat matrix). */
public final class StyleCyberTrack implements ClusterStyle {
    private static final float[] PIP_SAFE = { 424f, 330f, 436f, 130f };
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();
    private final ClusterPath path = new ClusterPath();
    private final String[] tpmsPos = { "左前", "右前", "左后", "右后" };

    @Override public String id() { return ClusterLayoutConfig.PRESET_CYBER_TRACK; }
    @Override public String displayName() { return "赛道竞速"; }
    @Override public String subtitle() { return "RPM 梯形光带 · 斜体巨幅车速 · 胎压热力方阵"; }
    @Override public String badge() { return "性能极客"; }
    @Override public int cardAccent(boolean night) { return night ? 0xFFFF6B2C : 0xFFEA580C; }
    @Override public ClusterLayoutConfig defaultLayout() { return ClusterLayoutConfig.forPreset(id()); }
    @Override public ClusterPalette palette(boolean night) { return ClusterPalette.forStyle(id(), night); }

    @Override public void drawDecor(RenderCtx ctx) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        boolean night = pal.isNight;
        // Top贯穿式 RPM / power dynamic trapezoid light band (x=48..1232, y=54..92)
        int segs = 40;
        float x0 = 48f, totalW = 1184f, segW = totalW / segs;
        float frac;
        int litCol;
        if (sig.powerKw < -1f) {
            frac = Math.min(1f, -sig.powerKw / 30f);
            litCol = pal.regen;
        } else {
            frac = Math.max(0f, Math.min(1f, sig.powerKw / 90f));
            litCol = sig.powerKw > 70f ? pal.danger : (sig.powerKw > 40f ? pal.warn : pal.accent);
        }
        int lit = Math.round(segs * frac);
        int unlit = night ? 0x22FFFFFF : 0x1A0F172A;
        for (int i = 0; i < segs; i++) {
            float bx = x0 + i * segW;
            path.reset();
            path.moveTo(bx + 9f, 54f);
            path.lineTo(bx + segW - 3f, 54f);
            path.lineTo(bx + segW - 12f, 92f);
            path.lineTo(bx, 92f);
            path.close();
            if (i < lit) {
                c.drawPath(path, fill.fill(ClusterPalette.withAlpha(litCol, 0.22f)));
                path.reset();
                path.moveTo(bx + 10f, 57f);
                path.lineTo(bx + segW - 5f, 57f);
                path.lineTo(bx + segW - 13f, 89f);
                path.lineTo(bx + 2f, 89f);
                path.close();
                c.drawPath(path, fill.fill(litCol));
            } else {
                c.drawPath(path, fill.fill(unlit));
            }
        }
        ctx.common.hairline(c, 28f, 1252f, 49f, night);
    }

    @Override public void drawWidget(RenderCtx ctx, ClusterWidgetId id, WidgetRect r) {
        switch (id) {
            case TELLTALE_BAR:   ctx.common.telltale(ctx, r); break;
            case STATUS_BAR:     ctx.common.statusBar(ctx, r); break;
            case POWER_GAUGE:    drawPowerMatrix(ctx, r); break;
            case BATTERY_RANGE:  drawBattleEnergy(ctx, r); break;
            case SPEED_CLUSTER:  drawSlantedSpeed(ctx, r); break;
            case GEAR_STRIP:     drawTacticalPill(ctx, r, ctx.layout.get(ClusterWidgetId.TRAFFIC_LIMIT)); break;
            case TRAFFIC_LIMIT: {
                WidgetRect g = ctx.layout.get(ClusterWidgetId.GEAR_STRIP);
                if (g == null || !g.visible) drawTacticalPill(ctx, null, r);
                break;
            }
            case TRIP_TPMS_CARD: drawTpmsHeatMatrix(ctx, r); break;
            case NAV_CARD:       ctx.common.navCard(ctx, r, false); break;
            case MEDIA_LYRIC:    ctx.common.media.miniLyric(ctx, r); break;
            case CAR_STAGE:      ctx.common.carStage.draw(ctx, r); break;
            default: break;
        }
    }

    private void drawPowerMatrix(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, 22f);
        c.drawText("实时功率", r.x + 16f, r.y + 27f, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        c.drawText(sig.powerValid ? String.format(Locale.US, "%+.1f", sig.powerKw) : "--",
                r.x + 16f, r.y + 78f, ctx.common.t(46f, pCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
        c.drawText("kW", r.x + 138f, r.y + 78f, ctx.common.t(17f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        c.drawText(String.format(Locale.US, "峰值 %.1f kW", ctx.st.trip.peakPowerKw),
                r.x + r.w - 16f, r.y + 27f, ctx.common.t(15f, pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT));
        // Three-electric matrix: voltage / current / motor rpm
        float yLbl = r.y + 120f, yVal = r.y + 148f;
        float[] xs = { r.x + 16f, r.x + 136f, r.x + 256f };
        String[] labs = { "电压", "电流", "电机转速" };
        String[] vals = { sig.voltageV + " V", sig.currentA + " A", sig.motorRpm + "" };
        for (int i = 0; i < 3; i++) {
            c.drawText(labs[i], xs[i], yLbl, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
            c.drawText(vals[i], xs[i], yVal, ctx.common.t(20f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
        }
    }

    private void drawBattleEnergy(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, 22f);
        c.drawText("战斗能量槽", r.x + 16f, r.y + 27f, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        int socCol = sig.charging ? pal.regen : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));
        c.drawText(sig.rangeKm + " km", r.x + 16f, r.y + 78f, ctx.common.t(34f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
        c.drawText(sig.socPct + "%", r.x + r.w - 16f, r.y + 76f, ctx.common.t(28f, socCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
        int segs = 20;
        float bx = r.x + 16f, bw = r.w - 32f, by = r.y + 94f, bh = 14f;
        float gap = 3f, sw = (bw - (segs - 1) * gap) / segs;
        int lit = Math.round(segs * Math.max(0f, Math.min(1f, sig.socPct / 100f)));
        for (int i = 0; i < segs; i++) {
            float sx = bx + i * (sw + gap);
            int col = i < lit ? ClusterPalette.mix(pal.regen, pal.accent, i / (float) segs) : pal.trackBg;
            c.drawRoundRect(sx, by, sx + sw, by + bh, 3f, 3f, fill.fill(col));
        }
        String info = sig.charging
                ? String.format(Locale.US, "快充 %.1f kW · 剩 %d 分", Math.abs(sig.powerKw), sig.chargeRemainMin)
                : (sig.voltageV + "V · " + sig.currentA + "A · ODO " + sig.odoKm + " km");
        c.drawText(info, bx, r.y + r.h - 12f, ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
    }

    private void drawSlantedSpeed(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        VehicleSignals sig = st.signals;
        ClusterPalette pal = ctx.pal;
        boolean over = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        int col = over ? pal.danger : pal.textPrimary;
        float cx = r.x + r.w * 0.5f, cy = r.y + r.h * 0.52f;
        ClusterShader glow = ctx.common.shaders().radial(9800, cx, cy, r.w * 0.52f,
                ClusterPalette.withAlpha(over ? pal.danger : pal.accent, pal.isNight ? 0.20f : 0.10f), 0x00000000);
        c.drawRect(r.x, r.y, r.x + r.w, r.y + r.h, fill.fillShader(glow));
        float size = ClusterTypography.speedSize(r, 0.88f);
        ClusterPaint p = ctx.common.t(size, col, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER);
        if (ctx.common.hasWallpaper(ctx)) p.shadow(12f, 0f, 3f, 0xCC000000);
        c.drawText(String.valueOf(sig.speedKmh), cx, cy + size * 0.34f, p);
        p.noShadow();
        c.drawText("km/h", r.x + r.w - 14f, r.y + r.h - 12f,
                ctx.common.t(18f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT));
        c.drawText("SPEED", r.x + 14f, r.y + 24f,
                ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
    }

    /** Unified centered tactical capsule: gear badge + drive mode (left), traffic light + limit (right). */
    private void drawTacticalPill(RenderCtx ctx, WidgetRect gearR, WidgetRect trafficR) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        float l, t, rr, bb;
        if (gearR != null && trafficR != null) {
            l = Math.min(gearR.x, trafficR.x);
            t = gearR.y;
            rr = Math.max(gearR.x + gearR.w, trafficR.x + trafficR.w);
            bb = gearR.y + gearR.h;
        } else {
            WidgetRect q = gearR != null ? gearR : trafficR;
            if (q == null) return;
            l = q.x; t = q.y; rr = q.x + q.w; bb = q.y + q.h;
        }
        ctx.common.glassBounds(ctx, l, t, rr - l, bb - t, (bb - t) * 0.5f, 1f);
        float cy = t + (bb - t) * 0.5f;
        if (gearR != null) {
            int gCol = sig.gear == 'R' ? pal.danger : sig.driveModeColor(pal);
            float gx = l + 16f;
            c.drawRoundRect(gx, cy - 16f, gx + 36f, cy + 16f, 9f, 9f, fill.fill(gCol));
            c.drawText(String.valueOf(sig.gear), gx + 18f, cy + 8f,
                    ctx.common.t(24f, 0xFFFFFFFF, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            c.drawText(sig.driveModeLabel(), gx + 46f, cy + 6f,
                    ctx.common.t(18f, sig.driveModeColor(pal), ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT));
        }
        if (trafficR != null) {
            float right = rr - 18f;
            if (ctx.st.navSpeedLimit > 0) {
                float sx = right - 15f, rad = 15f;
                c.drawCircle(sx, cy, rad, fill.fill(0xFFFFFFFF));
                c.drawCircle(sx, cy, rad - 1.5f, stroke.stroke(0xFFE11D48, 3.0f));
                c.drawText(String.valueOf(ctx.st.navSpeedLimit), sx, cy + 5.2f,
                        ctx.common.t(15f, sig.speedKmh > ctx.st.navSpeedLimit ? 0xFFE11D48 : 0xFF0F172A,
                                ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
                right -= 42f;
            }
            if (ctx.st.trafficLightActive) {
                int lc = ctx.st.trafficLightColor == 1 ? pal.danger : (ctx.st.trafficLightColor == 2 ? pal.regen : pal.warn);
                String txt = (ctx.st.trafficLightColor == 1 ? "红灯 " : (ctx.st.trafficLightColor == 2 ? "绿灯 " : "黄灯 ")) + ctx.st.trafficLightSec + "s";
                ClusterPaint tp = ctx.common.t(16f, lc, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_RIGHT);
                float tw = c.measureText(txt, tp);
                c.drawText(txt, right, cy + 5.5f, tp);
                c.drawCircle(right - tw - 10f, cy, 6.5f, fill.fill(lc));
            } else {
                c.drawText("路况畅通", right, cy + 5.2f,
                        ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT));
            }
        }
    }

    private void drawTpmsHeatMatrix(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        ctx.common.glass(ctx, r, 22f);
        c.drawText("四轮胎压 · 温度热力方阵", r.x + 16f, r.y + 27f,
                ctx.common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        float hw = (r.w - 44f) * 0.5f, ch = (r.h - 48f) * 0.5f;
        for (int i = 0; i < 4; i++) {
            VehicleSignals.TpmsWheel tw = sig.tpms[i];
            float cx = r.x + 16f + (i % 2) * (hw + 12f);
            float cy = r.y + 38f + (i / 2) * (ch + 8f);
            boolean tempValid = tw.tempC != Integer.MIN_VALUE;
            boolean alarm = tw.alarm || (tempValid && (tw.tempC >= 65 || tw.tempC <= -20));
            int heatTint;
            if (alarm) heatTint = ClusterPalette.withAlpha(pal.danger, 0.26f);
            else if (tempValid && tw.tempC >= 50) heatTint = ClusterPalette.withAlpha(pal.warn, 0.22f);
            else if (tempValid && tw.tempC >= 38) heatTint = ClusterPalette.withAlpha(pal.regen, 0.16f);
            else heatTint = pal.isNight ? 0x14FFFFFF : 0x120F172A;
            c.drawRoundRect(cx, cy, cx + hw, cy + ch, 12f, 12f, fill.fill(heatTint));
            c.drawText(tpmsPos[i], cx + 12f, cy + 22f,
                    ctx.common.t(15f, alarm ? pal.danger : pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
            String press = tw.pressureKpa > 0 ? String.format(Locale.US, "%.1f bar", tw.pressureKpa / 100f) : "--";
            c.drawText(press, cx + 12f, cy + ch - 12f,
                    ctx.common.t(20f, alarm ? pal.danger : pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
            if (tempValid) {
                int tCol = alarm ? pal.danger : (tw.tempC >= 50 ? pal.warn : pal.textSecondary);
                c.drawText(tw.tempC + "°C", cx + hw - 12f, cy + ch - 12f,
                        ctx.common.t(18f, tCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
            }
        }
    }

    @Override public float[] pipSafeRect(ClusterLayoutConfig layout) { return ClusterStyle.carStageOr(layout, PIP_SAFE); }
}
