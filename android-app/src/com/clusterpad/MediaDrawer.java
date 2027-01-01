package com.clusterpad;

import java.util.Locale;

/**
 * Media & lyric widgets: floating lyric card, compact one-line lyric capsule and the
 * Vinyl Stage turntable (real 18 deg/s rotation while playing, tonearm drop/lift, cinema lyrics).
 */
public final class MediaDrawer {
    private final CommonWidgetDrawers common;
    private final ClusterPaint fill = new ClusterPaint();
    private final ClusterPaint stroke = new ClusterPaint();
    private final ClusterPath path = new ClusterPath();

    public MediaDrawer(CommonWidgetDrawers common) {
        this.common = common;
    }

    private float lyricFactor(ClusterSceneState st) {
        return Math.max(0.7f, Math.min(1.5f, st.lyricScale / 100f));
    }

    public void lyricCard(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        ClusterPalette pal = ctx.pal;
        common.glass(ctx, r, 22f);
        boolean compact = r.h < 120;
        boolean multi = !compact && st.lyricLineCount >= 5;
        boolean showArt = st.showAlbum && !multi;
        float artSize = compact ? Math.min(54f, r.h - 24f) : Math.min(56f, Math.min(r.w * 0.20f, r.h * 0.30f));
        float ax = r.x + 16f, ay = r.y + (compact ? (r.h - artSize) * 0.5f : 16f);
        float tx;
        if (showArt) {
            float[] ar = { ax, ay, ax + artSize, ay + artSize };
            drawAlbumArt(ctx, ar, 14f);
            tx = ax + artSize + 14f;
        } else {
            tx = r.x + 16f;
        }
        float maxW = Math.max(80f, (r.x + r.w - 16f) - tx);
        float lf = lyricFactor(st);
        String title = st.songTitle != null && !st.songTitle.isEmpty() ? st.songTitle : "未在播放音乐";

        if (compact) {
            ClusterPaint tp = common.t(17f, pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT);
            c.drawText(ClusterTypography.ellipsize(c, tp, title, maxW), tx, ay + Math.min(24f, artSize * 0.55f), tp);
            String line = st.lyricCurr != null && !st.lyricCurr.isEmpty() ? st.lyricCurr
                    : (st.songArtist != null && !st.songArtist.isEmpty() ? st.songArtist : "");
            ClusterPaint lp = common.t(ClusterTypography.navMainSize(16f * lf, 1f), pal.accent, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
            c.drawText(ClusterTypography.ellipsize(c, lp, line, maxW), tx, ay + Math.min(48f, artSize * 0.9f), lp);
        } else {
            float ty = multi ? (r.y + 24f) : (ay + 22f);
            float tyArtist = multi ? (r.y + 42f) : (ay + 44f);
            ClusterPaint tp = common.t(19f, pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT);
            c.drawText(ClusterTypography.ellipsize(c, tp, title, maxW), tx, ty, tp);
            ClusterPaint ap = common.t(15f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
            c.drawText(ClusterTypography.ellipsize(c, ap, st.songArtist, maxW), tx, tyArtist, ap);

            float fullW = r.w - 32f;
            float ly = showArt ? (ay + artSize + 18f) : (multi ? (r.y + 58f) : (r.y + 64f));
            float areaH = Math.max(40f, (r.y + r.h - 30f) - ly);
            drawLyricStack(ctx, r.x + 16f, ly, fullW, areaH,
                    ClusterTypography.navMainSize(20f * lf, 1f), 15f, 13f, ClusterPaint.ALIGN_LEFT);

            float py = r.y + r.h - 16f;
            drawProgress(c, pal, r.x + 16f, py, fullW, 6f, st.lyricProgressPermille / 1000f);
        }
    }

    /** Single-row compact lyric capsule (Taycan Chrono bottom, Cyber Track). */
    public void miniLyric(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        ClusterPalette pal = ctx.pal;
        common.glass(ctx, r, r.h * 0.5f);
        float lf = lyricFactor(st);
        float artSize = Math.min(46f, r.h - 20f);
        float ax = r.x + 14f, ay = r.y + (r.h - artSize) * 0.5f;
        float tx;
        if (st.showAlbum) {
            float[] ar = { ax, ay, ax + artSize, ay + artSize };
            drawAlbumArt(ctx, ar, 10f);
            tx = ax + artSize + 12f;
        } else {
            tx = r.x + 16f;
        }
        float maxW = Math.max(80f, r.x + r.w - 14f - tx);
        String title = st.songTitle != null && !st.songTitle.isEmpty() ? st.songTitle : "未在播放音乐";
        String line = st.lyricCurr != null && !st.lyricCurr.isEmpty() ? st.lyricCurr : st.songArtist;
        boolean twoLine = r.h >= 76f;
        if (twoLine && st.lyricLineCount >= 5) {
            // User asked for 5/7/9 lines: compact styles show a 3-line stack instead of title+line.
            float areaH = Math.max(30f, r.h - 16f);
            drawLyricStack(ctx, tx, r.y + 6f, maxW, areaH,
                    ClusterTypography.navMainSize(15.5f * lf, 1f), 12.5f, 11.5f, ClusterPaint.ALIGN_LEFT);
            float py = r.y + r.h - 7f;
            drawProgress(c, pal, tx, py, maxW, 4f, st.lyricProgressPermille / 1000f);
            return;
        }
        if (twoLine) {
            ClusterPaint tp = common.t(16f, pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT);
            c.drawText(ClusterTypography.ellipsize(c, tp, title, maxW), tx, r.y + r.h * 0.40f, tp);
            ClusterPaint lp = common.t(ClusterTypography.navMainSize(15.5f * lf, 1f), pal.accent, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
            c.drawText(ClusterTypography.ellipsize(c, lp, line, maxW), tx, r.y + r.h * 0.72f, lp);
        } else {
            ClusterPaint tp = common.t(16f, pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT);
            String head = title;
            float hw = c.measureText(head, tp);
            c.drawText(ClusterTypography.ellipsize(c, tp, head, maxW * 0.42f), tx, r.y + r.h * 0.5f + 5f, tp);
            ClusterPaint lp = common.t(ClusterTypography.navMainSize(15.5f * lf, 1f), pal.accent, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
            float lx = tx + Math.min(hw, maxW * 0.42f) + 12f;
            c.drawText(ClusterTypography.ellipsize(c, lp, line, Math.max(40f, r.x + r.w - 14f - lx)), lx, r.y + r.h * 0.5f + 5f, lp);
        }
        float py = r.y + r.h - 7f;
        drawProgress(c, pal, tx, py, maxW, 4f, st.lyricProgressPermille / 1000f);
    }

    /** Vinyl Stage: spinning vinyl record, tonearm, cinema lyrics and neon progress bar. */
    public void vinylStage(RenderCtx ctx, WidgetRect r) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        ClusterPalette pal = ctx.pal;
        common.glass(ctx, r, 26f);

        boolean playing = st.songTitle != null && !st.songTitle.isEmpty();
        float vr = Math.min(r.h * 0.42f, 124f);
        float vx = r.x + vr + 30f, vy = r.y + r.h * 0.5f;
        float angle = playing ? ((st.animMs % 20000L) * 0.018f) % 360f : 0f;

        // Ambient purple halo
        ClusterShader glow = common.shaders().radial(9400, vx, vy, vr * 1.45f,
                ClusterPalette.withAlpha(0xFFA855F7, pal.isNight ? 0.34f : 0.16f), 0x00000000);
        c.drawCircle(vx, vy, vr * 1.45f, fill.fillShader(glow));

        // Turntable platter + metal rim
        c.drawCircle(vx, vy, vr * 1.07f, fill.fill(pal.isNight ? 0xFF0C1018 : 0xFFE2E8F0));
        c.drawCircle(vx, vy, vr * 1.07f, stroke.stroke(pal.isNight ? 0x55C4B5FD : 0x557C3AED, 2.6f));

        // Vinyl disc
        ClusterShader disc = common.shaders().radial4(9401, vx, vy, vr,
                pal.isNight ? 0xFF181C26 : 0xFF232733, pal.isNight ? 0xFF0E1118 : 0xFF151821,
                pal.isNight ? 0xFF1C2230 : 0xFF2B3040, pal.isNight ? 0xFF0A0C12 : 0xFF10131B);
        c.drawCircle(vx, vy, vr, fill.fillShader(disc));

        // Groove rings (>=1.8px to avoid chroma smear)
        ClusterPaint groove = stroke.stroke(0x1CFFFFFF, 1.8f);
        for (float gr = vr * 0.42f; gr < vr - 8f; gr += 8f) {
            c.drawCircle(vx, vy, gr, groove);
        }
        // Specular highlight arc
        ClusterPaint spec = stroke.stroke(pal.isNight ? 0x38FFFFFF : 0x44FFFFFF, 2.5f);
        c.drawArc(vx - vr + 6f, vy - vr + 6f, vx + vr - 6f, vy + vr - 6f, -150f, 55f, false, spec);

        // Rotating album label
        float cr = vr * 0.36f;
        c.save();
        c.rotate(angle, vx, vy);
        if (st.albumArt != null && st.albumArt.valid()) {
            c.clipCircle(vx, vy, cr);
            c.drawImage(st.albumArt, 0f, 0f, st.albumArt.width, st.albumArt.height,
                    vx - cr, vy - cr, cr * 2f, cr * 2f, 255);
        } else {
            ClusterShader art = common.shaders().linear(9402, vx - cr, vy - cr, vx + cr, vy + cr,
                    pal.isNight ? 0xFFA855F7 : 0xFF8B5CF6, pal.isNight ? 0xFF38BDF8 : 0xFF2563EB);
            c.drawCircle(vx, vy, cr, fill.fillShader(art));
            c.drawText("♪", vx, vy + 9f, common.t(26f, 0xFFFFFFFF, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_CENTER));
        }
        c.restore();
        c.drawCircle(vx, vy, 9f, fill.fill(0xFF0A0E18));
        c.drawCircle(vx, vy, 3.2f, fill.fill(0xFFCBD5E1));

        // Tonearm: drops onto the record while playing, lifts when paused
        float px = vx + vr * 0.86f, py = vy - vr * 0.88f;
        float ex = playing ? (vx + vr * 0.58f) : (vx + vr * 0.78f);
        float ey = playing ? (vy - vr * 0.30f) : (vy - vr * 0.48f);
        c.drawCircle(px, py, 11f, fill.fill(pal.isNight ? 0xFF1E293B : 0xFFCBD5E1));
        c.drawCircle(px, py, 11f, stroke.stroke(pal.isNight ? 0x66E2E8F0 : 0x6664748B, 2.2f));
        ClusterPaint arm = stroke.stroke(pal.isNight ? 0xFFDCE6F2 : 0xFF475569, 5f);
        c.drawLine(px, py, ex, ey, arm);
        c.drawLine(ex, ey, ex - 8f, ey + 14f, stroke.stroke(pal.isNight ? 0xFFDCE6F2 : 0xFF475569, 4f));
        c.drawRoundRect(ex - 15f, ey + 8f, ex - 1f, ey + 20f, 4f, 4f, fill.fill(pal.accent));

        // Cinema lyrics column
        float lx = vx + vr + 34f;
        float maxW = Math.max(120f, (r.x + r.w - 18f) - lx);
        float lf = lyricFactor(st);
        String title = st.songTitle != null && !st.songTitle.isEmpty() ? st.songTitle : "未在播放音乐";
        ClusterPaint tp = common.t(30f, pal.textPrimary, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_LEFT);
        c.drawText(ClusterTypography.ellipsize(c, tp, title, maxW), lx, r.y + 62f, tp);
        ClusterPaint ap = common.t(17f, pal.textMuted, ClusterPaint.TF_NORMAL, ClusterPaint.ALIGN_LEFT);
        c.drawText(ClusterTypography.ellipsize(c, ap, st.songArtist, maxW), lx, r.y + 90f, ap);

        float py2 = r.y + r.h - 30f;
        float lyTop = r.y + 118f;
        float lyArea = Math.max(50f, py2 - 16f - lyTop);
        drawLyricStack(ctx, lx, lyTop, maxW, lyArea,
                ClusterTypography.navMainSize(27f * lf, 1f), 17f, 14f, ClusterPaint.ALIGN_LEFT);
        drawProgress(c, pal, lx, py2, maxW, 6f, st.lyricProgressPermille / 1000f);
        if (st.lyricTimeElapsed != null && !st.lyricTimeElapsed.isEmpty()) {
            c.drawText(st.lyricTimeElapsed, lx, py2 + 22f, common.t(15f, pal.textMuted, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_LEFT));
            if (st.lyricTimeTotal != null && !st.lyricTimeTotal.isEmpty()) {
                c.drawText(st.lyricTimeTotal, lx + maxW, py2 + 22f, common.t(15f, pal.textMuted, ClusterPaint.TF_DIGIT, ClusterPaint.ALIGN_RIGHT));
            }
        }
    }

    /**
     * Draw a configurable stack of synced lyric lines around the current line:
     * 1 / 3 / 5 / 7 / 9 lines (ClusterSceneState.lyricLineCount). The current line is bold
     * and primary-coloured, neighbouring lines are muted, outer lines fade further.
     */
    private void drawLyricStack(RenderCtx ctx, float x, float y, float w, float h,
                                float curSize, float sideSize, float farSize, int align) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        ClusterPalette pal = ctx.pal;
        int count = ClusterSceneState.normalizeLyricLines(st.lyricLineCount);
        int half = (count - 1) / 2;
        boolean centered = align == ClusterPaint.ALIGN_CENTER;
        float tx = centered ? x + w * 0.5f : x;
        // Fit the requested line count inside the available height: scale fonts down to
        // ~62% when needed, then drop outer lines only if the card is still too short.
        float cur = curSize, side = sideSize, far = farSize;
        float gap = (h - cur) / Math.max(1, count - 1);
        if (gap < side * 0.95f) {
            float scale = Math.max(0.62f, gap / Math.max(1f, side));
            cur = Math.max(12f, cur * scale);
            side = Math.max(9.5f, side * scale);
            far = Math.max(8.5f, far * scale);
            gap = (h - cur) / Math.max(1, count - 1);
        }
        gap = Math.min(gap, side * 1.7f);
        while (half > 0 && (gap * (half * 2) + cur > h + 1f || gap < 10f)) {
            half--;
            gap = Math.min(side * 1.7f, (h - cur) / Math.max(1, half * 2));
        }
        int lines = half * 2 + 1;
        float blockH = gap * (lines - 1) + cur;
        // Baseline of the CURRENT line (offset 0) sits at the vertical centre of the block.
        float curBaseline = y + Math.max(0f, (h - blockH) * 0.5f) + half * gap + cur * 0.82f;
        for (int off = -half; off <= half; off++) {
            String text = st.lyricAtOffset(off);
            if (text == null || text.isEmpty()) continue;
            float size; int col; int tf; float alpha;
            if (off == 0) {
                size = cur; col = pal.textPrimary; tf = ClusterPaint.TF_BOLD; alpha = 1f;
            } else if (Math.abs(off) == 1) {
                size = side; col = pal.textMuted; tf = ClusterPaint.TF_NORMAL; alpha = 1f;
            } else {
                size = far; col = pal.textMuted; tf = ClusterPaint.TF_NORMAL;
                alpha = Math.abs(off) == 2 ? 0.66f : 0.44f;
            }
            ClusterPaint p = common.t(size, ClusterPalette.withAlpha(col, alpha), tf, align);
            String disp = ClusterTypography.ellipsize(c, p, text, w);
            if (off == 0 && common.hasWallpaper(ctx)) p.shadow(10f, 0f, 2f, 0xAA000000);
            float by = curBaseline + off * gap;
            c.drawText(disp, tx, by, p);
            if (off == 0) p.noShadow();
        }
    }

    private void drawAlbumArt(RenderCtx ctx, float[] rc, float radius) {
        ClusterCanvas c = ctx.c;
        ClusterSceneState st = ctx.st;
        ClusterPalette pal = ctx.pal;
        c.save();
        c.clipRoundRect(rc[0], rc[1], rc[2], rc[3], radius, radius);
        if (st.albumArt != null && st.albumArt.valid()) {
            c.drawImage(st.albumArt, 0f, 0f, st.albumArt.width, st.albumArt.height,
                    rc[0], rc[1], rc[2] - rc[0], rc[3] - rc[1], 255);
        } else {
            ClusterShader g = common.shaders().linear(9410, rc[0], rc[1], rc[2], rc[3],
                    pal.isNight ? 0xFF38BDF8 : 0xFF0EA5E9, pal.isNight ? 0xFF6366F1 : 0xFF4F46E5);
            c.drawRect(rc[0], rc[1], rc[2], rc[3], fill.fillShader(g));
            c.drawText("♪", (rc[0] + rc[2]) * 0.5f, (rc[1] + rc[3]) * 0.5f + 8f,
                    common.t(24f, 0xFFFFFFFF, ClusterPaint.TF_BOLD, ClusterPaint.ALIGN_CENTER));
        }
        c.restore();
    }

    private void drawProgress(ClusterCanvas c, ClusterPalette pal, float x, float y, float w, float h, float frac) {
        c.drawRoundRect(x, y, x + w, y + h, h * 0.5f, h * 0.5f, fill.fill(pal.trackBg));
        float f = Math.max(0f, Math.min(1f, frac));
        if (f > 0.01f) {
            ClusterShader g = common.shaders().linear(9420, x, y, x + w, y,
                    pal.isNight ? 0xFFA855F7 : 0xFF7C3AED, pal.isNight ? 0xFF38BDF8 : 0xFF2563EB);
            c.drawRoundRect(x, y, x + w * f, y + h, h * 0.5f, h * 0.5f, fill.fillShader(g));
        }
    }

    /** Unused helper kept for format consistency. */
    static String pct(int v) {
        return String.format(Locale.US, "%d%%", v);
    }
}
