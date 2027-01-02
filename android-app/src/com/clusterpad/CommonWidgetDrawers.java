package com.clusterpad;

import java.util.Locale;

/**
 * High-quality shared widget drawers used by every ClusterStyle:
 *  - adaptive frosted glass panels (wallpaper-enhanced mode vs. borderless minimal)
 *  - top tell-tale bar with fixed turn arrows (x=34 / x=1246) and centered warning capsule
 *  - status bar, hero speed, power ribbon, battery/range, gear+traffic integrated capsule
 *  - floating nav card with all 8 turn glyphs, trip/TPMS/electrical detail card, safety banner
 * All cached paints/shaders/paths are reused; the per-frame path allocates no gradients or lists.
 */
public final class CommonWidgetDrawers {
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();
    private final ClusterPaint text = new ClusterPaint();
    private final ClusterPath path = new ClusterPath();
    private final ShaderCache shaders = new ShaderCache();

    public final CarStageDrawer carStage;
    public final MediaDrawer media;
    public final DialDrawer dial;

    private final String[] lblBuf = new String[16];
    private final int[] colBuf = new int[16];
    private final float[] wBuf = new float[16];
    private final String[] tpmsPos = { "左前", "右前", "左后", "右后" };
    private final String[] pageTitles = { "本次行程 · 平均电耗", "四轮胎压与温度", "三电实时参数", "导航与音乐详情" };

    public CommonWidgetDrawers() {
        this.carStage = new CarStageDrawer(this);
        this.media = new MediaDrawer(this);
        this.dial = new DialDrawer(this);
    }

    // ------------------------------------------------------------ paint helpers
    public ClusterPaint f(int color) { return fill.fill(color); }
    public ClusterPaint sh(ClusterShader shader) { return fill.fillShader(shader); }
    public ClusterPaint s(int color, float width) { return stroke.stroke(color, width); }
    public ClusterPaint sShader(ClusterShader shader, float width) { return stroke.strokeShader(shader, width); }
    public ClusterPaint t(float size, int color, int tf, int align) {
        return text.text(size, color, tf, align).noShadow();
    }
    public ShaderCache shaders() { return shaders; }
    public ClusterPath path() { return path; }

    public boolean hasWallpaper(RenderCtx ctx) {
        WidgetRect bg = ctx.layout.get(ClusterWidgetId.BG_PIP_LAYER);
        return bg != null && bg.visible && ctx.st.hasWallpaper();
    }

    /** Text with soft shadow when a custom wallpaper is active (crisp on any background). */
    public void textShadowed(RenderCtx ctx, String s, float size, int color, int tf, int align, float x, float y) {
        ClusterPaint p = t(size, color, tf, align);
        if (hasWallpaper(ctx)) p.shadow(12f, 0f, 3f, 0xCC000000);
        ctx.c.drawText(s, x, y, p);
        p.noShadow();
    }

    /** Adaptive frosted glass panel (5-layer wallpaper pipeline layer 5). */
    public void glass(RenderCtx ctx, WidgetRect r, float radius) {
        glassBounds(ctx, r.x, r.y, r.w, r.h, radius, r.alpha);
    }

    public void glassBounds(RenderCtx ctx, float x, float y, float w, float h, float radius, float alpha) {
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        ClusterSceneState st = ctx.st;
        boolean wp = hasWallpaper(ctx);
        float rad = Math.min(radius, Math.min(w, h) * 0.5f);
        if (wp) {
            float opPct = Math.max(40f, Math.min(95f, st.wpCardOpacity));
            float opFactor = opPct / 78f;
            if (pal.isNight) {
                int a = Math.min(255, Math.round(0xC8 * opFactor * alpha));
                // soft drop shadow
                c.drawRoundRect(x, y + 3f, x + w, y + h + 3f, rad, rad,
                        f(ClusterPalette.withAlpha(0xFF000000, 0.28f * alpha)));
                c.drawRoundRect(x, y, x + w, y + h, rad, rad, f(ClusterPalette.setAlpha(0xFF070E1A, a)));
                // 1.5px soft inner highlight stroke (multiplied alpha, never overwritten)
                c.drawRoundRect(x + 0.75f, y + 0.75f, x + w - 0.75f, y + h - 0.75f, rad, rad,
                        s(ClusterPalette.withAlpha(0xFFFFFFFF, 0.19f * alpha), 1.5f));
                // top inner gradient sheen fading out downwards
                float sheenBottom = y + Math.min(h - 1.5f, 56f);
                ClusterShader sheen = shaders.linear(9001, x, y, x, sheenBottom,
                        ClusterPalette.withAlpha(0xFFFFFF, 0.10f * alpha), 0x00FFFFFF);
                c.drawRoundRect(x + 1.5f, y + 1.5f, x + w - 1.5f, sheenBottom,
                        Math.max(0f, rad - 1f), Math.max(0f, rad - 1f), sh(sheen));
            } else {
                int a = Math.min(255, Math.round(0xDC * opFactor * alpha));
                c.drawRoundRect(x, y + 3f, x + w, y + h + 3f, rad, rad,
                        f(ClusterPalette.withAlpha(0xFF0F172A, 0.10f * alpha)));
                c.drawRoundRect(x, y, x + w, y + h, rad, rad, f(ClusterPalette.setAlpha(0xFFFFFFFF, a)));
                c.drawRoundRect(x + 0.75f, y + 0.75f, x + w - 0.75f, y + h - 0.75f, rad, rad,
                        s(ClusterPalette.withAlpha(0xFFFFFFFF, 0.78f * alpha), 1.2f));
            }
            return;
        }
        // Borderless minimal glass (no harsh outline)
        if (pal.isNight) {
            ClusterShader g = shaders.linear(9002, x, y, x, y + h,
                    ClusterPalette.withAlpha(0x5C0B1526, alpha),
                    ClusterPalette.withAlpha(0x260B1526, alpha));
            c.drawRoundRect(x, y, x + w, y + h, rad, rad, sh(g));
            int rim = ClusterPalette.withAlpha(0x26FFFFFF, alpha);
            ClusterShader rimSh = shaders.linear3(9003, x + rad, y + 0.5f, x + w - rad, y + 0.5f,
                    0x00FFFFFF, rim, 0x00FFFFFF);
            c.drawLine(x + rad, y + 0.5f, x + w - rad, y + 0.5f, sShader(rimSh, 1.2f));
        } else {
            ClusterShader g = shaders.linear(9004, x, y, x, y + h,
                    ClusterPalette.withAlpha(0xD8FFFFFF, alpha),
                    ClusterPalette.withAlpha(0xA6F8FAFC, alpha));
            c.drawRoundRect(x, y, x + w, y + h, rad, rad, sh(g));
            int rim = ClusterPalette.withAlpha(0xE6FFFFFF, alpha);
            ClusterShader rimSh = shaders.linear3(9005, x + rad, y + 0.5f, x + w - rad, y + 0.5f,
                    0x00FFFFFF, rim, 0x00FFFFFF);
            c.drawLine(x + rad, y + 0.5f, x + w - rad, y + 0.5f, sShader(rimSh, 1.2f));
        }
    }

    public void hairline(ClusterCanvas c, float x1, float x2, float y, boolean night) {
        int mid = night ? 0x3494C5FF : 0x220F172A;
        ClusterShader sh = shaders.linear(9010, x1, y, x2, y, 0x00FFFFFF, mid);
        c.drawLine(x1, y, x2, y, sShader(sh, 1.2f));
    }

    // ------------------------------------------------------------ tell-tale + status bar
    public void telltale(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        float cy = r.y + r.h * 0.5f;
        // Fixed global turn arrow positions (left x=34, right x=1246) per v6 spec
        turnChevron(c, 34f, cy, true, sig.hasLamp(VehicleSignals.LAMP_TURN_LEFT), pal);
        turnChevron(c, 1246f, cy, false, sig.hasLamp(VehicleSignals.LAMP_TURN_RIGHT), pal);

        int n = 0;
        if (sig.hasLamp(VehicleSignals.LAMP_READY))            addLabel(n++, "READY", pal.regen);
        if (sig.hasLamp(VehicleSignals.LAMP_LOW_BEAM))         addLabel(n++, "近光", pal.regen);
        if (sig.hasLamp(VehicleSignals.LAMP_HIGH_BEAM))        addLabel(n++, "远光", pal.accent);
        if (sig.hasLamp(VehicleSignals.LAMP_FRONT_FOG) || sig.hasLamp(VehicleSignals.LAMP_REAR_FOG)) addLabel(n++, "雾灯", pal.warn);
        if (sig.hasLamp(VehicleSignals.LAMP_EPB_WORK))         addLabel(n++, "EPB", pal.danger);
        if (sig.hasLamp(VehicleSignals.LAMP_AVH_WORK))         addLabel(n++, "HOLD", pal.regen);
        if (sig.hasLamp(VehicleSignals.LAMP_SEATBELT_DRV) || sig.hasLamp(VehicleSignals.LAMP_SEATBELT_PSG)) addLabel(n++, "安全带", pal.danger);
        if (sig.hasLamp(VehicleSignals.LAMP_ABS))              addLabel(n++, "ABS", pal.warn);
        if (sig.hasLamp(VehicleSignals.LAMP_AIRBAG))           addLabel(n++, "SRS", pal.danger);
        if (sig.hasLamp(VehicleSignals.LAMP_TPMS))             addLabel(n++, "胎压", pal.warn);
        if (sig.hasLamp(VehicleSignals.LAMP_ESC_OFF))          addLabel(n++, "ESC关", pal.warn);
        if (sig.hasLamp(VehicleSignals.LAMP_POWER_LIMIT))      addLabel(n++, "限功率", pal.warn);
        if (sig.hasLamp(VehicleSignals.LAMP_CHRG_LINE))        addLabel(n++, "已插枪", pal.accent);
        if (sig.hasLamp(VehicleSignals.LAMP_BATT_HEAT))        addLabel(n++, "加热", pal.warn);
        if (sig.hasLamp(VehicleSignals.LAMP_BRAKE_RED) || sig.hasLamp(VehicleSignals.LAMP_BRAKE_EBD)) addLabel(n++, "制动故障", pal.danger);
        if (sig.hasLamp(VehicleSignals.LAMP_LAM_OFF))            addLabel(n++, "车道辅助关", pal.warn);
        if (n == 0 && (sig.assist == null || !sig.assist.hasAnyVisual())) return;

        float size = 14.5f;
        for (int i = 0; i < n; i++) {
            ClusterPaint p = t(size, colBuf[i], ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_CENTER);
            wBuf[i] = c.measureText(lblBuf[i], p) + 20f;
        }
        float gap = 8f, totalW = 0f;
        for (int i = 0; i < n; i++) totalW += wBuf[i] + (i > 0 ? gap : 0f);
        // Centered warning capsule cluster (bounded so it never touches the turn arrows)
        float maxTotal = 760f;
        float cx = 640f - Math.min(totalW, maxTotal) * 0.5f;
        // ADAS / cruise cluster anchored after the left turn arrow; warnings start after it.
        float adasEnd = drawDriverAssist(ctx, r, cx - 10f);
        if (adasEnd > 0f && n > 0 && adasEnd + 8f > cx) {
            cx = adasEnd + 8f;
        }
        if (n == 0) return;
        float endX = Math.min(1000f, cx + maxTotal);
        for (int i = 0; i < n; i++) {
            float pw = wBuf[i];
            if (cx + pw > endX) break;
            int col = colBuf[i];
            c.drawRoundRect(cx, cy - 13f, cx + pw, cy + 13f, 13f, 13f,
                    f(ClusterPalette.withAlpha(col, pal.isNight ? 0.20f : 0.14f)));
            ClusterPaint p = t(size, col, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_CENTER);
            if (hasWallpaper(ctx)) p.shadow(8f, 0f, 2f, 0xAA000000);
            c.drawText(lblBuf[i], cx + pw * 0.5f, cy + 5.2f, p);
            p.noShadow();
            cx += pw + gap;
        }
    }

    private void addLabel(int idx, String s, int col) {
        if (idx >= lblBuf.length) return;
        lblBuf[idx] = s;
        colBuf[idx] = col;
    }

    /**
     * Cruise / ADAS indicator cluster decoded from pkt10+0x60/+0x64 (DriverAssistState):
     * working indicator (blinking/solid cruise or steering-wheel states), set speed,
     * following-gap bars, lane-departure warning and road speed-limit code.
     * Returns the right edge x used (0 when nothing is drawn).
     */
    private float drawDriverAssist(RenderCtx ctx, WidgetRect r, float limitRight) {
        VehicleSignals sig = ctx.st.signals;
        DriverAssistState da = sig != null ? sig.assist : null;
        if (da == null || !da.hasAnyVisual()) return 0f;
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        float cy = r.y + r.h * 0.5f;
        float x = 58f;
        float maxRight = Math.min(limitRight, 420f);
        // Working indicator glyph (22px)
        if (da.hasWorkingIndicator()) {
            int col;
            switch (da.workingIndicator) {
                case 1: case 2: col = pal.isNight ? 0xFF7DD3FC : 0xFF0369A1; break;
                case 3: col = pal.isNight ? 0xFF94A3B8 : 0xFF64748B; break;
                case 4: col = pal.isNight ? 0xFF60A5FA : 0xFF2563EB; break;
                default: col = pal.isNight ? 0xFF34D399 : 0xFF059669; break;
            }
            boolean on = da.indicatorOnAt(ctx.timeMs);
            if (on) {
                c.drawCircle(x + 12f, cy, 14f, f(ClusterPalette.withAlpha(col, pal.isNight ? 0.22f : 0.16f)));
                if (da.workingIndicator == 1 || da.workingIndicator == 2) {
                    // Cruise control: gauge arc + needle
                    c.drawArc(x + 3f, cy - 9f, x + 21f, cy + 9f, 200f, 140f, false, s(col, 2.2f));
                    c.drawLine(x + 12f, cy + 2f, x + 17f, cy - 4f, s(col, 2.0f));
                    c.drawCircle(x + 12f, cy + 2f, 2.0f, f(col));
                } else {
                    // Steering wheel / pilot states (P gray, B blue, G green)
                    c.drawCircle(x + 12f, cy, 8.5f, s(col, 2.0f));
                    c.drawLine(x + 3.5f, cy - 1f, x + 20.5f, cy - 1f, s(col, 2.0f));
                    c.drawLine(x + 12f, cy - 1f, x + 12f, cy + 8f, s(col, 2.0f));
                }
            }
            x += 30f;
        }
        // Set speed + gap bars
        int setKmh = da.setSpeedKmh();
        if (setKmh > 0) {
            int style = da.setSpeedStyle();
            int col = style == 2 ? (pal.isNight ? 0xFF94A3B8 : 0xFF64748B)
                    : (style == 3 ? (pal.isNight ? 0xFF60A5FA : 0xFF1D4ED8) : (pal.isNight ? 0xFF7DD3FC : 0xFF0369A1));
            String num = String.valueOf(setKmh);
            ClusterPaint np = t(16f, col, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT);
            float nw = c.measureText(num, np);
            if (x + nw + 30f > maxRight) return x;
            c.drawText(num, x, cy + 5.5f, np);
            ClusterPaint up = t(10f, col, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
            c.drawText("km/h", x + nw + 3f, cy + 4.5f, up);
            x += nw + 34f;
            int gapN = da.followingGap();
            if (gapN > 0) {
                for (int i = 0; i < 4; i++) {
                    int bc = i < gapN ? col : ClusterPalette.withAlpha(col, 0.28f);
                    c.drawRoundRect(x + i * 5.5f, cy + 4f - (i + 1) * 2.2f, x + i * 5.5f + 3.5f,
                            cy + 5f, 1.4f, 1.4f, f(bc));
                }
                x += 26f;
            }
        }
        // Road speed-limit code (ADAS sign recognition)
        int limit = da.speedLimitKmh();
        if (limit > 0 && x + 30f <= maxRight) {
            c.drawCircle(x + 11f, cy, 11f, f(0xFFFFFFFF));
            c.drawCircle(x + 11f, cy, 10f, s(0xFFE11D48, 2.2f));
            c.drawText(String.valueOf(limit), x + 11f, cy + 4.2f,
                    t(11.5f, 0xFF0F172A, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            x += 28f;
        }
        // Lane departure warning
        if (da.laneDeparture != 0 && x + 70f <= maxRight) {
            int col = da.laneDeparture == 1 ? pal.danger : pal.warn;
            String txt = "车道偏离";
            ClusterPaint lp = t(13f, col, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_CENTER);
            float tw = c.measureText(txt, lp) + 16f;
            if (x + tw <= maxRight) {
                c.drawRoundRect(x, cy - 11f, x + tw, cy + 11f, 11f, 11f,
                        f(ClusterPalette.withAlpha(col, pal.isNight ? 0.22f : 0.14f)));
                c.drawText(txt, x + tw * 0.5f, cy + 4.5f, lp);
                x += tw + 6f;
            }
        }
        return x;
    }

    public void turnChevron(ClusterCanvas c, float cx, float cy, boolean left, boolean on, ClusterPalette pal) {
        if (on) c.drawCircle(cx, cy, 16f, f(0x4622C55E));
        ClusterPath p = path.reset();
        float dir = left ? -1f : 1f;
        p.moveTo(cx + dir * 13f, cy);
        p.lineTo(cx - dir * 1f, cy - 10f);
        p.lineTo(cx - dir * 1f, cy - 4.5f);
        p.lineTo(cx - dir * 12f, cy - 4.5f);
        p.lineTo(cx - dir * 12f, cy + 4.5f);
        p.lineTo(cx - dir * 1f, cy + 4.5f);
        p.lineTo(cx - dir * 1f, cy + 10f);
        p.close();
        c.drawPath(p, f(on ? 0xFF22C55E : (pal.isNight ? 0x38FFFFFF : 0x320F172A)));
    }

    public void statusBar(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        ClusterPalette pal = ctx.pal;
        VehicleSignals sig = st.signals;
        float cy = r.y + r.h * 0.5f;
        c.drawCircle(r.x + 10f, cy, 4.5f, f(st.clusterConnected ? pal.regen : pal.textMuted));
        ClusterPaint p = t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
        c.drawText(st.liveFps > 0 ? (st.liveFps + "fps") : "CPv5", r.x + 20f, cy + 5f, p);

        float right = r.x + r.w - 2f;
        ClusterPaint tp = t(18f, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT);
        if (hasWallpaper(ctx)) tp.shadow(10f, 0f, 2f, 0xCC000000);
        String clock = sig.clockValid ? String.format(Locale.US, "%02d:%02d", sig.clockHour, sig.clockMin) : "--:--";
        c.drawText(clock, right, cy + 6.5f, tp);
        tp.noShadow();
        float clockW = c.measureText(clock, tp);
        right -= clockW + 12f;

        if (st.showDate) {
            ClusterPaint dp = t(15f, pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT);
            java.util.Calendar cal = java.util.Calendar.getInstance();
            String date = String.format(Locale.US, "%02d-%02d",
                    cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH));
            c.drawText(date, right, cy + 5.2f, dp);
            right -= c.measureText(date, dp) + 10f;
        }
        if (st.outsideTempText != null && !st.outsideTempText.isEmpty()) {
            ClusterPaint tp2 = t(15f, pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT);
            c.drawText(st.outsideTempText, right, cy + 5.2f, tp2);
        }
    }

    // ------------------------------------------------------------ speed / power / battery
    public void speedHero(RenderCtx ctx, WidgetRect r, boolean centered, float fillFrac, boolean glow) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        VehicleSignals sig = st.signals;
        ClusterPalette pal = ctx.pal;
        boolean over = st.navSpeedLimit > 0 && sig.speedKmh > st.navSpeedLimit;
        if (glow && pal.isNight) {
            int gcol = ClusterPalette.withAlpha(over ? pal.danger : pal.accent, 0.17f);
            ClusterShader rg = shaders.radial(9100 + (over ? 1 : 0), r.x + r.w * 0.5f, r.y + r.h * 0.5f, r.w * 0.55f, gcol, 0x00000000);
            c.drawRect(r.x, r.y, r.x + r.w, r.y + r.h, sh(rg));
        }
        float size = ClusterTypography.speedSize(r, fillFrac);
        float cx = centered ? (r.x + r.w * 0.5f) : (r.x + 8f);
        ClusterPaint p = t(size, over ? pal.danger : pal.textPrimary, ClusterPaint.TF_DIGIT,
                centered ? ClusterPaint.ALIGN_CENTER : ClusterPaint.ALIGN_LEFT);
        if (hasWallpaper(ctx)) p.shadow(12f, 0f, 3f, 0xCC000000);
        float baseY = centered ? (r.y + r.h * 0.78f) : (r.y + r.h - 26f);
        c.drawText(String.valueOf(sig.speedKmh), cx, baseY, p);
        p.noShadow();
        ClusterPaint u = t(17f, pal.textMuted, ClusterPaint.TF_NORMAL,
                centered ? ClusterPaint.ALIGN_CENTER : ClusterPaint.ALIGN_LEFT);
        c.drawText("km/h", centered ? cx : (r.x + 12f), r.y + r.h - 8f, u);
        if (!centered && st.navSpeedLimit > 0) {
            ClusterPaint lp = t(15f, over ? pal.danger : pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT);
            c.drawText("限速 " + st.navSpeedLimit, r.x + r.w - 10f, r.y + r.h - 10f, lp);
        }
    }

    public void powerRibbon(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        float px = r.x + 14f, pw = r.w - 28f, py = r.y + 24f;
        ClusterPaint lp = t(ClusterTypography.labelSize(15f, r.scale), pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
        String pLabel = sig.charging ? "充电功率" : (sig.powerKw < -0.2f ? "动能回收" : "实时功率");
        c.drawText(pLabel, px, py, lp);

        int pCol = sig.powerKw < -0.2f ? pal.regen : (sig.powerKw > 45f ? pal.warn : pal.accent);
        ClusterPaint vp = t(ClusterTypography.primarySize(24f, r.scale), pCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT);
        c.drawText(sig.powerValid ? String.format(Locale.US, "%+.1f kW", sig.powerKw) : "-- kW", px + pw, py, vp);

        float by = py + 14f, bh = 10f, zx = px + pw * 0.28f;
        c.drawRoundRect(px, by, px + pw, by + bh, 5f, 5f, f(pal.trackBg));
        if (sig.powerKw < -0.1f) {
            float fw = pw * 0.28f * Math.min(1f, -sig.powerKw / 30f);
            c.drawRoundRect(zx - fw, by, zx, by + bh, 5f, 5f, f(pal.regen));
        } else if (sig.powerKw > 0.1f) {
            float fw = pw * 0.72f * Math.min(1f, sig.powerKw / 90f);
            c.drawRoundRect(zx, by, zx + fw, by + bh, 5f, 5f, f(pCol));
        }
        c.drawRect(zx - 1.2f, by - 4f, zx + 1.2f, by + bh + 4f, f(pal.textPrimary));
        hairline(c, px, px + pw, r.y + r.h - 6f, pal.isNight);
    }

    public void batteryRange(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        float bx = r.x + 14f, bw = r.w - 28f;
        int socCol = sig.charging ? pal.regen : (sig.socPct <= 15 ? pal.danger : (sig.socPct <= 30 ? pal.warn : pal.regen));
        float rangeSize = ClusterTypography.primarySize(r.h < 100 ? 28f : 34f, r.scale);
        ClusterPaint rp = t(rangeSize, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT);
        if (hasWallpaper(ctx)) rp.shadow(10f, 0f, 2f, 0xCC000000);
        c.drawText(sig.rangeKm + " km", bx, r.y + Math.min(r.h - 36f, 40f), rp);
        rp.noShadow();
        ClusterPaint sp = t(Math.max(22f, rangeSize * 0.78f), socCol, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT);
        c.drawText(sig.socPct + "%", bx + bw, r.y + Math.min(r.h - 36f, 38f), sp);

        float by = r.y + Math.min(r.h - 28f, 52f), bh = 10f;
        c.drawRoundRect(bx, by, bx + bw, by + bh, 5f, 5f, f(pal.trackBg));
        float frac = Math.max(0f, Math.min(1f, sig.socPct / 100f));
        if (frac > 0.01f) {
            ClusterShader g = shaders.linear(9200, bx, by, bx + bw, by, pal.regen, pal.accent);
            c.drawRoundRect(bx, by, bx + bw * frac, by + bh, 5f, 5f, sh(g));
        }
        ClusterPaint lp = t(ClusterTypography.labelSize(15f, r.scale), pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
        if (sig.charging) {
            c.drawText(String.format(Locale.US, "直流快充 %.1f kW · 剩 %d 分", Math.abs(sig.powerKw), sig.chargeRemainMin),
                    bx, r.y + r.h - 9f, lp);
        } else {
            String leftTxt = sig.voltageV + "V · " + sig.currentA + "A";
            c.drawText(leftTxt, bx, r.y + r.h - 9f, lp);
            String odoTxt = "ODO " + sig.odoKm + " km";
            ClusterPaint rp2 = t(lp.textSize, lp.color, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT);
            if (c.measureText(leftTxt, lp) + c.measureText(odoTxt, rp2) + 14f <= bw) {
                c.drawText(odoTxt, bx + bw, r.y + r.h - 9f, rp2);
            }
        }
    }

    // ------------------------------------------------------------ gear + traffic/limit
    /** Returns the union rect (r + sibling) when two adjacent pills should share one capsule, else null. */
    public float[] unionCapsule(RenderCtx ctx, WidgetRect r, ClusterWidgetId sibling) {
        WidgetRect sr = ctx.layout.get(sibling);
        if (sr == null || !sr.visible) return null;
        if (Math.abs(sr.y - r.y) > 4 || Math.abs(sr.h - r.h) > 8) return null;
        float l = Math.min(r.x, sr.x), rr = Math.max(r.x + r.w, sr.x + sr.w);
        float gap = rr - l - r.w - sr.w;
        if (gap > 28f || gap < -2f) return null;
        float[] out = unionTmp;
        out[0] = l; out[1] = r.y; out[2] = rr - l; out[3] = r.h;
        return out;
    }

    private final float[] unionTmp = new float[4];

    public void gearStrip(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        VehicleSignals sig = ctx.st.signals;
        ClusterPalette pal = ctx.pal;
        float[] u = unionCapsule(ctx, r, ClusterWidgetId.TRAFFIC_LIMIT);
        if (u != null) glassBounds(ctx, u[0], u[1], u[2], u[3], u[3] * 0.5f, r.alpha);
        else glass(ctx, r, r.h * 0.5f);

        float gearW = u != null ? (u[0] + u[2] - r.x) * 0.44f : r.w;
        gearW = Math.min(gearW, 190f);
        char[] gears = { 'P', 'R', 'N', 'D' };
        float cy = r.y + r.h * 0.5f;
        float step = Math.min(30f, (gearW - 30f) / 4f);
        float startX = r.x + 26f;
        for (int i = 0; i < 4; i++) {
            boolean act = sig.gear == gears[i];
            float cx = startX + i * step;
            if (act) {
                int col = gears[i] == 'R' ? pal.danger : pal.accent;
                c.drawRoundRect(cx - 12f, cy - 11.5f, cx + 12f, cy + 11.5f, 8f, 8f, f(col));
                c.drawText(String.valueOf(gears[i]), cx, cy + 5.5f, t(16f, 0xFFFFFFFF, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            } else {
                c.drawText(String.valueOf(gears[i]), cx, cy + 5.2f, t(15f, pal.textMuted, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            }
        }
        String mode = sig.driveModeLabel();
        int mCol = sig.driveModeColor(pal);
        float modeRight = r.x + gearW - 8f;
        ClusterPaint mp = t(15f, mCol, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_RIGHT);
        c.drawText(ClusterTypography.ellipsize(c, mp, mode, Math.max(24f, modeRight - (startX + 3 * step + 16f))),
                modeRight, cy + 5.2f, mp);
    }

    public void trafficLimit(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        VehicleSignals sig = st.signals;
        ClusterPalette pal = ctx.pal;
        float[] u = unionCapsule(ctx, r, ClusterWidgetId.GEAR_STRIP);
        if (u == null) glass(ctx, r, r.h * 0.5f);
        float cy = r.y + r.h * 0.5f;

        if (r.h >= 90f) {
            // Tall vertical card (Minimalist Zen): 64px speed-limit circle on top + one horizontal
            // traffic row below (dot left of text, never overlapping the characters).
            float sx = r.x + r.w * 0.5f;
            if (st.navSpeedLimit > 0) {
                float sy = r.y + 46f, rad = 32f;
                c.drawCircle(sx, sy, rad + 2f, f(0xFFFFFFFF));
                c.drawCircle(sx, sy, rad, s(0xFFE11D48, 4.5f));
                c.drawText(String.valueOf(st.navSpeedLimit), sx, sy + 10.5f,
                        t(28f, sig.speedKmh > st.navSpeedLimit ? 0xFFE11D48 : 0xFF0F172A, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            } else {
                c.drawText("--", sx, r.y + 54f, t(28f, pal.textMuted, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
            }
            float rowY = r.y + r.h - 34f;
            if (st.trafficLightActive) {
                int lc = st.trafficLightColor == 1 ? pal.danger : (st.trafficLightColor == 2 ? pal.regen : pal.warn);
                String txt = (st.trafficLightColor == 1 ? "红灯 " : (st.trafficLightColor == 2 ? "绿灯 " : "黄灯 ")) + st.trafficLightSec + "s";
                ClusterPaint tp = t(16f, lc, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT);
                float tw = c.measureText(txt, tp);
                float totalW = 12f + 8f + tw;
                float startX = sx - totalW * 0.5f;
                c.drawCircle(startX + 6f, rowY - 5f, 6f, f(lc));
                c.drawText(txt, startX + 20f, rowY, tp);
            } else {
                c.drawText("路况畅通", sx, rowY, t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_CENTER));
            }
            return;
        }

        if (st.trafficLightActive) {
            int lc = st.trafficLightColor == 1 ? pal.danger : (st.trafficLightColor == 2 ? pal.regen : pal.warn);
            c.drawCircle(r.x + 22f, cy, 7f, f(lc));
            c.drawText((st.trafficLightColor == 1 ? "红灯 " : (st.trafficLightColor == 2 ? "绿灯 " : "黄灯 ")) + st.trafficLightSec + "s",
                    r.x + 36f, cy + 5.5f, t(16f, lc, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT));
        } else {
            c.drawText("路况畅通", r.x + 20f, cy + 5f, t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
        }
        if (st.navSpeedLimit > 0) {
            float sx = r.x + r.w - 24f, rad = 15f;
            c.drawCircle(sx, cy, rad, f(0xFFFFFFFF));
            c.drawCircle(sx, cy, rad - 1.5f, s(0xFFE11D48, 3.0f));
            c.drawText(String.valueOf(st.navSpeedLimit), sx, cy + 5.2f,
                    t(15f, sig.speedKmh > st.navSpeedLimit ? 0xFFE11D48 : 0xFF0F172A, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_CENTER));
        }
    }

    // ------------------------------------------------------------ navigation
    public void navCard(RenderCtx ctx, WidgetRect r, boolean large) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        ClusterPalette pal = ctx.pal;
        if (!st.navActive) {
            // Idle minimal mode: show a calm "cruising" capsule only when there is useful info
            // (current road / speed limit); otherwise stay completely transparent for the stage.
            String road = st.navNextRoad != null ? st.navNextRoad.trim() : "";
            boolean hasLimit = st.navSpeedLimit > 0;
            if (road.isEmpty() && !hasLimit) return;
            glass(ctx, r, 20f);
            StringBuilder sb = new StringBuilder("巡航中");
            if (!road.isEmpty()) sb.append(" · ").append(road);
            if (hasLimit) sb.append(" · 限速 ").append(st.navSpeedLimit);
            ClusterPaint cp = t(16f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_CENTER);
            String txt = ClusterTypography.ellipsize(c, cp, sb.toString(), r.w - 28f);
            c.drawCircle(r.x + 22f, r.y + r.h * 0.5f, 4f, f(ClusterPalette.withAlpha(pal.accent, 0.75f)));
            c.drawText(txt, r.x + r.w * 0.5f + 4f, r.y + r.h * 0.5f + 5f, cp);
            return;
        }
        glass(ctx, r, 20f);
        float bs = large ? Math.min(92f, r.h - 70f) : Math.min(62f, r.h - 22f);
        float bx = r.x + 16f, by = r.y + (large ? 16f : (r.h - bs) * 0.5f);
        c.drawRoundRect(bx, by, bx + bs, by + bs, 16f, 16f,
                f(ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.20f : 0.14f)));
        navGlyph(c, bx + bs * 0.5f, by + bs * 0.5f, bs * 0.52f, st.navTurnCode, pal.accent);

        float tx = bx + bs + (large ? 18f : 14f);
        float maxW = Math.max(60f, r.x + r.w - 16f - tx);
        float distSize = large ? 34f : ClusterTypography.navMainSize(24f, r.scale);
        ClusterPaint dp = t(distSize, pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT);
        String dist = ClusterTypography.ellipsize(c, dp, st.navTurnDist, maxW * 0.62f);
        float baseDist = r.y + (large ? 58f : r.h * 0.45f);
        c.drawText(dist, tx, baseDist, dp);
        float dw = c.measureText(dist, dp) + 12f;

        float roadSize = large ? 26f : 18f;
        ClusterPaint rp = t(roadSize, pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
        float roadX = tx + (large ? 0f : Math.min(dw, maxW * 0.55f));
        float roadY = large ? (baseDist + 40f) : (baseDist - 2f);
        float roadMax = large ? maxW : Math.max(50f, maxW - Math.min(dw, maxW * 0.55f));
        c.drawText(ClusterTypography.ellipsize(c, rp, st.navNextRoad, roadMax), roadX, roadY, rp);

        boolean hasLanes = st.laneActive && st.laneIcons != null && st.laneIcons.length > 0;
        float lanesH = hasLanes ? (large ? 36f : 26f) : 0f;
        float bottomY = r.y + r.h - (large ? 22f : 16f) - lanesH;
        ClusterPaint rp2 = t(large ? 19f : 15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
        c.drawText(ClusterTypography.ellipsize(c, rp2, st.navRemain, r.w * 0.52f), tx, bottomY, rp2);
        ClusterPaint ep = t(large ? 20f : 16f, pal.accent, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_RIGHT);
        c.drawText(st.navEta, r.x + r.w - 18f, bottomY, ep);
        drawLaneStrip(ctx, r, lanesH, large);
        drawCameraPill(ctx, r, large);
        drawTmcBar(ctx, r);
    }

    /** Lane guidance row rendered at the bottom of the nav card. */
    private void drawLaneStrip(RenderCtx ctx, WidgetRect r, float lanesH, boolean large) {
        ClusterSceneState st = ctx.st;
        if (!st.laneActive || st.laneIcons == null || st.laneIcons.length == 0) return;
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        int n = Math.min(st.laneIcons.length, 8);
        float boxW = large ? 32f : 25f;
        float totalW = n * boxW;
        float startX = r.x + (r.w - totalW) * 0.5f;
        float top = r.y + r.h - lanesH - (large ? 12f : 10f);
        float h = lanesH;
        for (int i = 0; i < n; i++) {
            int icon = st.laneIcons[i];
            if (icon == 255) continue;
            boolean advised = i == st.laneRecommended;
            // Derive arrow direction strictly from the normalized lane icon (0..25) rather than
            // Amap's lane attribute field (which is often 1 = normal lane and used to force straight).
            int type = laneTypeForIcon(icon);
            if (type <= 0) continue;
            float cx = startX + i * boxW + boxW * 0.5f;
            if (advised) {
                c.drawRoundRect(cx - boxW * 0.5f + 2f, top - 2f, cx + boxW * 0.5f - 2f, top + h - 2f,
                        7f, 7f, f(ClusterPalette.withAlpha(pal.accent, pal.isNight ? 0.22f : 0.14f)));
            }
            int col = advised ? pal.accent : (pal.isNight ? 0x99CBD5E1 : 0xAA475569);
            drawLaneArrow(c, cx, top + h * 0.5f, Math.min(boxW - 6f, h - 6f), type, col, advised);
        }
    }

    /**
     * Single source of truth mapping normalized Amap/psmap lane icons (0..25) to arrow shapes:
     * 1 straight, 2 left, 3 right, 4 straight+left, 5 straight+right, 6 left U-turn,
     * 7 left+right, 8 straight+left+right, 9 right U-turn, 10 straight+left U-turn,
     * 11 straight+right U-turn, 12 left+left U-turn, 13 right+right U-turn,
     * 14 straight+left+left U-turn. Returns 0 for invalid/empty icons (e.g. 255).
     */
    public static int laneTypeForIcon(int icon) {
        switch (icon) {
            case 0: case 13: case 16: case 21: return 1; // straight
            case 1: case 17: case 25:          return 2; // left
            case 3: case 18: case 23:          return 3; // right
            case 2: case 19:                   return 4; // straight + left
            case 4: case 20: case 24:          return 5; // straight + right
            case 5: case 22:                   return 6; // left u-turn
            case 6:                            return 7; // left + right
            case 7:                            return 8; // straight + left + right
            case 8:                            return 9; // right u-turn
            case 9:                            return 10; // straight + left u-turn
            case 10:                           return 11; // straight + right u-turn
            case 11:                           return 12; // left + left u-turn
            case 12:                           return 13; // right + right u-turn
            case 14:                           return 14; // straight + left + left u-turn
            case 255:                          return 0;
            default:                           return 1;
        }
    }

    private void drawArrowHeadUp(ClusterCanvas c, float x, float y, float k, ClusterPaint p) {
        c.drawLine(x, y, x - 3.5f * k, y + 3.5f * k, p);
        c.drawLine(x, y, x + 3.5f * k, y + 3.5f * k, p);
    }

    private void drawLeftBranch(ClusterCanvas c, float sx, float sy, float tx, float k, ClusterPaint p) {
        c.drawLine(sx, sy, tx, sy, p);
        c.drawLine(tx, sy, tx + 2.8f * k, sy - 2.8f * k, p);
        c.drawLine(tx, sy, tx + 2.8f * k, sy + 2.8f * k, p);
    }

    private void drawRightBranch(ClusterCanvas c, float sx, float sy, float tx, float k, ClusterPaint p) {
        c.drawLine(sx, sy, tx, sy, p);
        c.drawLine(tx, sy, tx - 2.8f * k, sy - 2.8f * k, p);
        c.drawLine(tx, sy, tx - 2.8f * k, sy + 2.8f * k, p);
    }

    private void drawLeftUTurnShape(ClusterCanvas c, float rx, float cy, float botY, float k, ClusterPaint p) {
        float lx = rx - 6.5f * k;
        c.drawLine(rx, botY, rx, cy - 2.5f * k, p);
        c.drawArc(lx, cy - 7.5f * k, rx, cy + 2.5f * k, 180f, 180f, false, p);
        c.drawLine(lx, cy - 2.5f * k, lx, cy + 2.5f * k, p);
        c.drawLine(lx, cy + 2.5f * k, lx - 2.6f * k, cy - 0.3f * k, p);
        c.drawLine(lx, cy + 2.5f * k, lx + 2.6f * k, cy - 0.3f * k, p);
    }

    private void drawRightUTurnShape(ClusterCanvas c, float lx, float cy, float botY, float k, ClusterPaint p) {
        float rx = lx + 6.5f * k;
        c.drawLine(lx, botY, lx, cy - 2.5f * k, p);
        c.drawArc(lx, cy - 7.5f * k, rx, cy + 2.5f * k, 180f, 180f, false, p);
        c.drawLine(rx, cy - 2.5f * k, rx, cy + 2.5f * k, p);
        c.drawLine(rx, cy + 2.5f * k, rx - 2.6f * k, cy - 0.3f * k, p);
        c.drawLine(rx, cy + 2.5f * k, rx + 2.6f * k, cy - 0.3f * k, p);
    }

    /** Crisp vector lane-direction arrow for shapes 1..14. */
    private void drawLaneArrow(ClusterCanvas c, float cx, float cy, float size, int type, int col, boolean advised) {
        float k = size / 16f;
        ClusterPaint p = s(col, advised ? 2.2f : 1.7f);
        float topY = cy - 7.5f * k, botY = cy + 7.5f * k;
        switch (type) {
            case 2: // left
                c.drawLine(cx + 3f * k, botY, cx + 3f * k, cy - 1.5f * k, p);
                drawLeftBranch(c, cx + 3f * k, cy - 1.5f * k, cx - 4.5f * k, k, p);
                break;
            case 3: // right
                c.drawLine(cx - 3f * k, botY, cx - 3f * k, cy - 1.5f * k, p);
                drawRightBranch(c, cx - 3f * k, cy - 1.5f * k, cx + 4.5f * k, k, p);
                break;
            case 4: // straight + left
                c.drawLine(cx + 1.5f * k, botY, cx + 1.5f * k, topY, p);
                drawArrowHeadUp(c, cx + 1.5f * k, topY, k, p);
                drawLeftBranch(c, cx + 1.5f * k, cy + 1.5f * k, cx - 5.5f * k, k, p);
                break;
            case 5: // straight + right
                c.drawLine(cx - 1.5f * k, botY, cx - 1.5f * k, topY, p);
                drawArrowHeadUp(c, cx - 1.5f * k, topY, k, p);
                drawRightBranch(c, cx - 1.5f * k, cy + 1.5f * k, cx + 5.5f * k, k, p);
                break;
            case 6: // left u-turn
                drawLeftUTurnShape(c, cx + 3.2f * k, cy, botY, k, p);
                break;
            case 7: // left + right
                c.drawLine(cx, botY, cx, cy - 1.5f * k, p);
                drawLeftBranch(c, cx, cy - 1.5f * k, cx - 6f * k, k, p);
                drawRightBranch(c, cx, cy - 1.5f * k, cx + 6f * k, k, p);
                break;
            case 8: // straight + left + right
                c.drawLine(cx, botY, cx, topY, p);
                drawArrowHeadUp(c, cx, topY, k, p);
                drawLeftBranch(c, cx, cy + 1.5f * k, cx - 6.2f * k, k, p);
                drawRightBranch(c, cx, cy + 1.5f * k, cx + 6.2f * k, k, p);
                break;
            case 9: // right u-turn
                drawRightUTurnShape(c, cx - 3.2f * k, cy, botY, k, p);
                break;
            case 10: // straight + left u-turn
                c.drawLine(cx + 3f * k, botY, cx + 3f * k, topY, p);
                drawArrowHeadUp(c, cx + 3f * k, topY, k, p);
                c.drawArc(cx - 3.5f * k, cy - 3.5f * k, cx + 3f * k, cy + 4.5f * k, 180f, 180f, false, p);
                c.drawLine(cx - 3.5f * k, cy + 0.5f * k, cx - 3.5f * k, cy + 4.5f * k, p);
                c.drawLine(cx - 3.5f * k, cy + 4.5f * k, cx - 6f * k, cy + 1.8f * k, p);
                break;
            case 11: // straight + right u-turn
                c.drawLine(cx - 3f * k, botY, cx - 3f * k, topY, p);
                drawArrowHeadUp(c, cx - 3f * k, topY, k, p);
                c.drawArc(cx - 3f * k, cy - 3.5f * k, cx + 3.5f * k, cy + 4.5f * k, 180f, 180f, false, p);
                c.drawLine(cx + 3.5f * k, cy + 0.5f * k, cx + 3.5f * k, cy + 4.5f * k, p);
                c.drawLine(cx + 3.5f * k, cy + 4.5f * k, cx + 6f * k, cy + 1.8f * k, p);
                break;
            case 12: // left + left u-turn
                drawLeftUTurnShape(c, cx + 3.8f * k, cy, botY, k, p);
                drawLeftBranch(c, cx + 3.8f * k, cy + 2.5f * k, cx - 6f * k, k * 0.85f, p);
                break;
            case 13: // right + right u-turn
                drawRightUTurnShape(c, cx - 3.8f * k, cy, botY, k, p);
                drawRightBranch(c, cx - 3.8f * k, cy + 2.5f * k, cx + 6f * k, k * 0.85f, p);
                break;
            case 14: // straight + left + left u-turn
                c.drawLine(cx + 3f * k, botY, cx + 3f * k, topY, p);
                drawArrowHeadUp(c, cx + 3f * k, topY, k, p);
                drawLeftBranch(c, cx + 3f * k, cy - 0.5f * k, cx - 6f * k, k * 0.85f, p);
                c.drawArc(cx - 3.2f * k, cy + 0.5f * k, cx + 3f * k, cy + 6.5f * k, 180f, 180f, false, p);
                c.drawLine(cx - 3.2f * k, cy + 3.5f * k, cx - 3.2f * k, cy + 6.5f * k, p);
                break;
            default: // straight
                c.drawLine(cx, botY, cx, topY, p);
                drawArrowHeadUp(c, cx, topY, k, p);
                break;
        }
    }

    /** Camera / interval-speed alert pill at the top-right of the nav card. */
    private void drawCameraPill(RenderCtx ctx, WidgetRect r, boolean large) {
        ClusterSceneState st = ctx.st;
        if (!st.cameraActive || st.cameraText == null || st.cameraText.isEmpty()) return;
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        ClusterPaint cp = t(large ? 15f : 12.5f, pal.warn, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_RIGHT);
        String txt = ClusterTypography.ellipsize(c, cp, st.cameraText, r.w * 0.48f);
        float tw = c.measureText(txt, cp);
        float px = r.x + r.w - 14f;
        float py = r.y + (large ? 14f : 10f);
        float ph = large ? 24f : 20f;
        c.drawRoundRect(px - tw - 12f, py, px + 2f, py + ph, 10f, 10f,
                f(ClusterPalette.withAlpha(pal.warn, pal.isNight ? 0.20f : 0.14f)));
        c.drawText(txt, px - 5f, py + (large ? 17f : 14.5f), cp);
    }

    /** Segmented TMC traffic bar along the bottom edge of the nav card. */
    private void drawTmcBar(RenderCtx ctx, WidgetRect r) {
        ClusterSceneState st = ctx.st;
        if (!st.tmcActive || st.tmcStatus == null || st.tmcStatus.length == 0) return;
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        float sum = 0f;
        for (int i = 0; i < st.tmcFrac.length; i++) sum += Math.max(0f, st.tmcFrac[i]);
        if (sum <= 0f) return;
        float x = r.x + 16f, w = r.w - 32f, y = r.y + r.h - 7f, h = 4f;
        float cur = x;
        for (int i = 0; i < st.tmcStatus.length && i < st.tmcFrac.length; i++) {
            float frac = Math.max(0f, st.tmcFrac[i]) / sum;
            float seg = Math.max(1f, w * frac);
            int col;
            switch (st.tmcStatus[i]) {
                case 0: case 1: col = pal.regen; break;
                case 2: col = pal.warn; break;
                case 3: col = 0xFFF97316; break;
                case 4: case 5: col = pal.danger; break;
                default: col = pal.textMuted; break;
            }
            c.drawRoundRect(cur, y, Math.min(x + w, cur + seg - 1f), y + h, 2f, 2f, f(col));
            cur += seg;
        }
    }

    /** Full 8-code navigation turn vector glyphs: 0 straight,1 left,2 right,3 slightL,4 slightR,5 u-turn,6 roundabout,7 arrive. */
    public void navGlyph(ClusterCanvas c, float cx, float cy, float size, int code, int color) {
        float k = size / 40f;
        float sw = Math.max(2.8f, size * 0.10f);
        ClusterPaint p = s(color, sw);
        p.cap = ClusterPaint.CAP_ROUND;
        switch (code) {
            case 1: // left
                c.drawLine(cx + 7 * k, cy + 15 * k, cx + 7 * k, cy - 3 * k, p);
                c.drawLine(cx + 7 * k, cy - 3 * k, cx - 12 * k, cy - 3 * k, p);
                c.drawLine(cx - 12 * k, cy - 3 * k, cx - 4 * k, cy - 11 * k, p);
                c.drawLine(cx - 12 * k, cy - 3 * k, cx - 4 * k, cy + 5 * k, p);
                break;
            case 2: // right
                c.drawLine(cx - 7 * k, cy + 15 * k, cx - 7 * k, cy - 3 * k, p);
                c.drawLine(cx - 7 * k, cy - 3 * k, cx + 12 * k, cy - 3 * k, p);
                c.drawLine(cx + 12 * k, cy - 3 * k, cx + 4 * k, cy - 11 * k, p);
                c.drawLine(cx + 12 * k, cy - 3 * k, cx + 4 * k, cy + 5 * k, p);
                break;
            case 3: { // slight left (left-front)
                c.drawLine(cx + 4 * k, cy + 15 * k, cx + 4 * k, cy + 2 * k, p);
                c.drawLine(cx + 4 * k, cy + 2 * k, cx - 11 * k, cy - 10 * k, p);
                c.drawLine(cx - 11 * k, cy - 10 * k, cx - 11 * k, cy - 1 * k, p);
                c.drawLine(cx - 11 * k, cy - 10 * k, cx - 2 * k, cy - 10 * k, p);
                break;
            }
            case 4: { // slight right
                c.drawLine(cx - 4 * k, cy + 15 * k, cx - 4 * k, cy + 2 * k, p);
                c.drawLine(cx - 4 * k, cy + 2 * k, cx + 11 * k, cy - 10 * k, p);
                c.drawLine(cx + 11 * k, cy - 10 * k, cx + 11 * k, cy - 1 * k, p);
                c.drawLine(cx + 11 * k, cy - 10 * k, cx + 2 * k, cy - 10 * k, p);
                break;
            }
            case 5: { // u-turn
                c.drawLine(cx + 10 * k, cy + 15 * k, cx + 10 * k, cy - 4 * k, p);
                c.drawArc(cx - 9 * k, cy - 14 * k, cx + 10 * k, cy + 5 * k, 0f, 180f, false, p);
                c.drawLine(cx - 9 * k, cy - 4 * k, cx - 9 * k, cy + 8 * k, p);
                c.drawLine(cx - 9 * k, cy + 8 * k, cx - 15 * k, cy + 1 * k, p);
                c.drawLine(cx - 9 * k, cy + 8 * k, cx - 3 * k, cy + 1 * k, p);
                break;
            }
            case 6: { // roundabout
                c.drawCircle(cx, cy - 2 * k, 9 * k, p);
                c.drawLine(cx, cy + 7 * k, cx, cy + 16 * k, p);
                c.drawLine(cx, cy - 11 * k, cx, cy - 17 * k, p);
                c.drawLine(cx, cy - 17 * k, cx - 6 * k, cy - 11 * k, p);
                c.drawLine(cx, cy - 17 * k, cx + 6 * k, cy - 11 * k, p);
                break;
            }
            case 7: { // arrive destination pin + flag
                c.drawCircle(cx, cy - 3 * k, 9 * k, p);
                c.drawCircle(cx, cy - 3 * k, 3 * k, f(color));
                c.drawLine(cx, cy + 6 * k, cx, cy + 16 * k, p);
                c.drawLine(cx - 6 * k, cy + 16 * k, cx + 6 * k, cy + 16 * k, p);
                break;
            }
            default: // 0 straight
                c.drawLine(cx, cy + 15 * k, cx, cy - 14 * k, p);
                c.drawLine(cx, cy - 14 * k, cx - 8 * k, cy - 5 * k, p);
                c.drawLine(cx, cy - 14 * k, cx + 8 * k, cy - 5 * k, p);
                break;
        }
    }

    // ------------------------------------------------------------ trip / TPMS / electrical
    public void tripTpmsCard(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        VehicleSignals sig = st.signals;
        ClusterPalette pal = ctx.pal;
        glass(ctx, r, 22f);
        int page = Math.abs(st.infoCardPage) % 4;
        boolean flash = st.subpageFlashPage == page && st.animMs < st.subpageFlashUntilMs;
        float titleY = r.y + 27f;
        ClusterPaint tp = t(15f, flash ? pal.accent : pal.textMuted, flash ? ClusterPaint.TF_BOLD : ClusterPaint.TF_NORMAL,
                ClusterPaint.ALIGN_LEFT);
        if (flash) {
            String title = pageTitles[page];
            float tw = c.measureText(title, tp);
            c.drawRoundRect(r.x + 12f, r.y + 9f, r.x + 24f + tw, r.y + 35f, 13f, 13f,
                    f(ClusterPalette.withAlpha(pal.accent, 0.22f)));
        }
        c.drawText(pageTitles[page], r.x + 18f, titleY, tp);
        for (int i = 0; i < 4; i++) {
            float dotR = i == page ? (flash ? 4.5f : 3.5f) : 2.5f;
            c.drawCircle(r.x + r.w - 50f + i * 11f, r.y + 22f, dotR, f(i == page ? pal.accent : pal.trackBg));
        }

        if (page == 0) {
            TripComputer.Snapshot tr = st.trip;
            boolean compact = r.h < 130;
            String avgS = String.format(Locale.US, "%.1f", tr.avgKwhPer100Km);
            float numSize = compact ? 28f : 40f;
            ClusterPaint np = t(numSize, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT);
            float yNum = r.y + (compact ? 62f : 82f);
            c.drawText(avgS, r.x + 18f, yNum, np);
            float aw = c.measureText(avgS, np);
            c.drawText("kWh/100km", r.x + 26f + aw, yNum - 2f, t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
            float rowY = r.y + r.h - (compact ? 16f : 52f);
            ClusterPaint rp = t(16f, pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
            c.drawText(String.format(Locale.US, "里程 %.1f km", tr.tripKm), r.x + 18f, rowY, rp);
            ClusterPaint rgp = t(16f, pal.regen, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT);
            c.drawText(String.format(Locale.US, "回收 %.2f kWh", tr.regenKwh), r.x + r.w - 18f, rowY, rgp);
            if (!compact) {
                ClusterPaint mp = t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
                c.drawText(String.format(Locale.US, "净耗 %.2f kWh", tr.netKwh), r.x + 18f, r.y + r.h - 18f, mp);
                mp.align = ClusterPaint.ALIGN_RIGHT;
                c.drawText(String.format(Locale.US, "峰值 %.1f kW", tr.peakPowerKw), r.x + r.w - 18f, r.y + r.h - 18f, mp);
            }
        } else if (page == 1) {
            boolean compact = r.h < 130;
            float hw = (r.w - 44f) * 0.5f, ch = (r.h - 46f) * 0.5f;
            if (r.h >= 150f && r.w >= 280f) {
                // subtle car outline between cells
                float cx = r.x + r.w * 0.5f, cy = r.y + r.h * 0.5f + 8f;
                c.drawRoundRect(cx - 18f, cy - 28f, cx + 18f, cy + 28f, 10f, 10f,
                        s(ClusterPalette.withAlpha(pal.accent, 0.35f), 1.8f));
                c.drawRect(cx - 14f, cy - 14f, cx + 14f, cy + 6f, s(ClusterPalette.withAlpha(pal.accent, 0.25f), 1.5f));
            }
            for (int i = 0; i < 4; i++) {
                VehicleSignals.TpmsWheel tw = sig.tpms[i];
                float cx = r.x + 16f + (i % 2) * (hw + 12f);
                float cy = r.y + 38f + (i / 2) * (ch + 6f);
                boolean tempValid = tw.tempC != Integer.MIN_VALUE;
                boolean tempAlarm = tempValid && (tw.tempC >= 65 || tw.tempC <= -20);
                boolean alarm = tw.alarm || tempAlarm;
                c.drawRoundRect(cx, cy, cx + hw, cy + ch, 10f, 10f,
                        f(alarm ? ClusterPalette.withAlpha(pal.danger, 0.22f) : pal.pillFill));
                c.drawText(tpmsPos[i], cx + 10f, cy + 20f,
                        t(15f, alarm ? pal.danger : pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
                String press = tw.pressureKpa > 0 ? String.format(Locale.US, "%.1f bar", tw.pressureKpa / 100f) : "--";
                ClusterPaint pp = t(compact ? 15f : 17f, alarm ? pal.danger : pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_RIGHT);
                c.drawText(press, cx + hw - 10f, cy + ch - 8f, pp);
                if (tempValid) {
                    String temp = tw.tempC + "°C";
                    c.drawText(temp, cx + 10f, cy + ch - 8f,
                            t(15f, tempAlarm ? pal.danger : pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
                }
            }
        } else if (page == 2) {
            boolean compact = r.h < 130;
            float sz = compact ? 19f : 24f;
            c.drawText(sig.voltageV + " V  ·  " + sig.currentA + " A", r.x + 18f, r.y + (compact ? 60f : 78f),
                    t(sz, pal.textPrimary, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
            c.drawText("电机转速 " + sig.motorRpm + " rpm", r.x + 18f, r.y + r.h - 18f,
                    t(15f, pal.textSecondary, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT));
            if (!compact) {
                c.drawText(sig.powerValid ? String.format(Locale.US, "实时功率 %+.1f kW", sig.powerKw) : "实时功率 --",
                        r.x + r.w - 18f, r.y + r.h - 18f, t(15f, pal.accent, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_RIGHT));
            }
        } else {
            boolean compact = r.h < 130;
            String title = st.songTitle != null && !st.songTitle.isEmpty() ? st.songTitle : "未在播放音乐";
            c.drawText(ClusterTypography.ellipsize(c, t(18f, pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT), title, r.w - 36f),
                    r.x + 18f, r.y + (compact ? 56f : 66f), t(18f, pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT));
            String line2 = st.lyricCurr != null && !st.lyricCurr.isEmpty() ? st.lyricCurr
                    : (st.songArtist != null && !st.songArtist.isEmpty() ? st.songArtist : st.navNextRoad);
            ClusterPaint lp = t(16f, pal.accent, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
            c.drawText(ClusterTypography.ellipsize(c, lp, line2, r.w - 36f), r.x + 18f, r.y + (compact ? 80f : 94f), lp);
            if (!compact) {
                ClusterPaint np = t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
                c.drawText(ClusterTypography.ellipsize(c, np, st.navNextRoad, r.w - 36f), r.x + 18f, r.y + r.h - 18f, np);
            }
        }
    }

    // ------------------------------------------------------------ safety alert banner
    public void safetyBanner(RenderCtx ctx, VehicleSignals.SafetyAlert alert) {
        ClusterCanvas c = ctx.c;
        ClusterPalette pal = ctx.pal;
        String msg = "! " + alert.title + " · " + alert.detail;
        boolean critical = alert.severity >= 2;
        int bg = critical ? 0xFFD92D20 : 0xFFF59E0B;
        int fg = critical ? 0xFFFFFFFF : 0xFF0F172A;
        int border = critical ? 0x88FFFFFF : 0xAAFEF3C7;
        float size = 17f;
        ClusterPaint p = t(size, fg, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_CENTER);
        float bw = Math.min(660f, c.measureText(msg, p) + 56f);
        float bh = 42f;
        float bx = 640f - bw * 0.5f;
        float by = 50f;
        // Avoid the main speed widget: try top-center, bottom-center, below speed, above speed.
        WidgetRect spd = ctx.layout.get(ClusterWidgetId.SPEED_CLUSTER);
        float[] cand = { 50f, ClusterRenderEngine.H - bh - 10f, 0f, 0f };
        if (spd != null && spd.visible) {
            cand[2] = Math.min(ClusterRenderEngine.H - bh - 6f, spd.y + spd.h + 6f);
            cand[3] = Math.max(50f, spd.y - bh - 6f);
        }
        for (float cy : cand) {
            if (cy < 48f || cy + bh > ClusterRenderEngine.H - 2f) continue;
            boolean hit = spd != null && spd.visible
                    && bx < spd.x + spd.w && bx + bw > spd.x && cy < spd.y + spd.h && cy + bh > spd.y;
            if (!hit) { by = cy; break; }
        }
        c.drawRoundRect(bx, by + 3f, bx + bw, by + bh + 3f, 21f, 21f, f(0x99000000));
        c.drawRoundRect(bx, by, bx + bw, by + bh, 21f, 21f, f(bg));
        c.drawRoundRect(bx + 1f, by + 1f, bx + bw - 1f, by + bh - 1f, 20f, 20f, s(border, 1.8f));
        c.drawText(ClusterTypography.ellipsize(c, p, msg, bw - 40f), 640f, by + 27f, p);
    }
}
