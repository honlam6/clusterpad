package com.clusterpad;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 1280x480 live cluster preview drawn with Canvas and scaled to fit the left pane.
 * Uses the same coordinates and theme colors as the patched AWTK layout.
 */
public class ClusterPreviewView extends View {
    private static final int W = 1280, H = 480;
    private static final String[] GEARS = {"P", "R", "N", "D"};
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // cached typefaces / scratch rects / shaders: no per-draw allocations
    private static final Typeface TF_BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    private static final Typeface TF_NORMAL = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL);
    private final RectF rect = new RectF();
    private final Rect rectI = new Rect();
    private Shader bgGradDay, bgGradNight, bottomGrad;

    private final Bitmap bgDayDef, bgNightDef, bgPurpleDef, carDef, iconEcoDef, iconStdDef, iconSptDef;
    private final Map<String, Bitmap> navIcons = new HashMap<>();
    private final Map<String, Bitmap> modeBadges = new HashMap<>();

    private Bitmap customDay, customNight, customCar, iconEco, iconStd, iconSpt;

    private String theme = "night";
    private String mode = "ECO";
    private int lyricFont = 28, navFont = 26, lyricLines = 5;
    private boolean showNav = true, showLyric = true, showDate = true;

    private String navIcon = "NavTurn_Left";
    private String navTurn = "200米";
    private String navRoad = "示例道路";
    private String navRemain = "剩1.2km·3分";
    private String navEta = "10:30到达";
    private String dateText = "";
    private String timeText = "";
    private String lyricCur = "示例歌词 · 当前句";
    private String lyricNext = "示例歌词 · 下一句";
    private String tripText = "小计里程 0.0 km";
    private String odoText = "总计里程 0 km";
    private int speed = 0;
    private int battery = 78;
    private int range = 412;

    public ClusterPreviewView(Context ctx) {
        super(ctx);
        bgDayDef = load(ctx, "preview/bg_day.png");
        bgNightDef = load(ctx, "preview/bg_night.png");
        bgPurpleDef = load(ctx, "preview/bg_purple.png");
        carDef = load(ctx, "preview/car_base.png");
        iconEcoDef = load(ctx, "preview/icon_eco.png");
        iconStdDef = load(ctx, "preview/icon_std.png");
        iconSptDef = load(ctx, "preview/icon_spt.png");
        for (String n : new String[]{"Left", "Right", "Straight", "SlightLeft", "SlightRight", "Uturn", "Arrive"}) {
            navIcons.put("NavTurn_" + n, load(ctx, "preview/nav_" + n + ".png"));
        }
        for (String m : new String[]{"eco", "std", "spt"}) {
            modeBadges.put(m + "1", load(ctx, "preview/mode_" + m + "1.png"));
            modeBadges.put(m + "2", load(ctx, "preview/mode_" + m + "2.png"));
        }
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    private static Bitmap load(Context ctx, String path) {
        try (InputStream is = ctx.getAssets().open(path)) {
            return BitmapFactory.decodeStream(is);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- state setters (invalidate only when state actually changed) ----------------
    public void setTheme(String t) { if (t != null && !t.equals(theme)) { theme = t; invalidate(); } }
    public void setMode(String m) { if (m != null && !m.equals(mode)) { mode = m; invalidate(); } }
    public void setShowNav(boolean b) { if (showNav != b) { showNav = b; invalidate(); } }
    public void setShowLyric(boolean b) { if (showLyric != b) { showLyric = b; invalidate(); } }
    public void setShowDate(boolean b) { if (showDate != b) { showDate = b; invalidate(); } }
    public void setCustomWallpapers(Bitmap day, Bitmap night) {
        if (customDay != day || customNight != night) { customDay = day; customNight = night; invalidate(); }
    }
    public void setCustomCar(Bitmap b) { if (customCar != b) { customCar = b; invalidate(); } }
    public void setCustomIcons(Bitmap eco, Bitmap std, Bitmap spt) {
        if (iconEco != eco || iconStd != std || iconSpt != spt) {
            iconEco = eco; iconStd = std; iconSpt = spt; invalidate();
        }
    }
    public void setNavPreview(String icon, String turn, String road, String remain, String eta) {
        boolean changed = false;
        if (icon != null && !icon.equals(navIcon)) { navIcon = icon; changed = true; }
        if (turn != null && !turn.equals(navTurn)) { navTurn = turn; changed = true; }
        if (road != null && !road.equals(navRoad)) { navRoad = road; changed = true; }
        if (remain != null && !remain.equals(navRemain)) { navRemain = remain; changed = true; }
        if (eta != null && !eta.equals(navEta)) { navEta = eta; changed = true; }
        if (changed) invalidate();
    }
    public void setLyricPreview(String cur, String next) {
        if ((cur != null && !cur.equals(lyricCur)) || (next != null && !next.equals(lyricNext))) {
            lyricCur = cur == null ? "" : cur;
            lyricNext = next == null ? "" : next;
            invalidate();
        }
    }
    public void setDateText(String s) { if (s != null && !s.equals(dateText)) { dateText = s; invalidate(); } }
    public void setTimeText(String s) { if (s != null && !s.equals(timeText)) { timeText = s; invalidate(); } }
    public void setTripText(String trip, String odo) {
        if ((trip != null && !trip.equals(tripText)) || (odo != null && !odo.equals(odoText))) {
            tripText = trip == null ? "" : trip;
            odoText = odo == null ? "" : odo;
            invalidate();
        }
    }
    public void setStyle(int lyricFontPx, int navFontPx, int lines) {
        int lf = Math.max(16, Math.min(44, lyricFontPx));
        int nf = Math.max(16, Math.min(40, navFontPx));
        int ll = lines >= 5 ? 5 : 3;
        if (lf != lyricFont || nf != navFont || ll != lyricLines) {
            lyricFont = lf; navFont = nf; lyricLines = ll;
            invalidate();
        }
    }

    // ---------------- drawing helpers ----------------
    private void drawText(Canvas c, String s, float x, float y, float size, int color, boolean bold, Paint.Align align) {
        if (s == null || s.isEmpty()) return;
        textPaint.setColor(color);
        textPaint.setTextSize(size);
        textPaint.setTextAlign(align);
        textPaint.setTypeface(bold ? TF_BOLD : TF_NORMAL);
        c.drawText(s, x, y, textPaint);
    }

    private void drawTextBox(Canvas c, String s, float x, float y, float w, float h, float size, int color,
                             boolean bold, Paint.Align align) {
        if (s == null || s.isEmpty()) return;
        textPaint.setColor(color);
        textPaint.setTextSize(size);
        textPaint.setTextAlign(align);
        textPaint.setTypeface(bold ? TF_BOLD : TF_NORMAL);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = y + h / 2f - (fm.ascent + fm.descent) / 2f;
        float tx = x;
        if (align == Paint.Align.CENTER) tx = x + w / 2f;
        else if (align == Paint.Align.RIGHT) tx = x + w;
        c.drawText(s, tx, baseline, textPaint);
    }

    private void drawBitmapFit(Canvas c, Bitmap bmp, float x, float y, float w, float h) {
        if (bmp == null) return;
        rect.set(x, y, x + w, y + h);
        p.setFilterBitmap(true);
        p.setAntiAlias(true);
        c.drawBitmap(bmp, null, rect, p);
    }

    private void drawCover(Canvas c, Bitmap bmp) {
        if (bmp == null) return;
        float sw = bmp.getWidth(), sh = bmp.getHeight();
        float scale = Math.max(W / sw, H / sh);
        float cw = W / scale, ch = H / scale;
        float left = (sw - cw) / 2f, top = (sh - ch) / 2f;
        rectI.set((int) left, (int) top, (int) (left + cw), (int) (top + ch));
        rect.set(0, 0, W, H);
        p.setFilterBitmap(true);
        p.setAntiAlias(true);
        c.drawBitmap(bmp, rectI, rect, p);
    }

    private Shader bgGradient(boolean day) {
        if (day) {
            if (bgGradDay == null) bgGradDay = new LinearGradient(0, 0, 0, H,
                    0xFFF2F7FF, 0xFFC6DCF7, Shader.TileMode.CLAMP);
            return bgGradDay;
        }
        if (bgGradNight == null) bgGradNight = new LinearGradient(0, 0, 0, H,
                0xFF0B1626, 0xFF07101B, Shader.TileMode.CLAMP);
        return bgGradNight;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(0xFF05080F);
        float s = Math.min(getWidth() / (float) W, getHeight() / (float) H);
        if (s <= 0) return;
        float ox = (getWidth() - W * s) / 2f, oy = (getHeight() - H * s) / 2f;
        canvas.save();
        canvas.translate(ox, oy);
        canvas.scale(s, s);
        canvas.clipRect(0, 0, W, H);

        ThemeState.Profile prof = ThemeState.forName(theme);

        // ---- wallpaper
        boolean day = "day".equals(theme);
        Bitmap bg = day ? (customDay != null ? customDay : bgDayDef)
                : ("purple".equals(theme) ? bgPurpleDef : (customNight != null ? customNight : bgNightDef));
        if (bg != null) drawCover(canvas, bg);
        else {
            p.reset();
            p.setShader(bgGradient(day));
            canvas.drawRect(0, 0, W, H, p);
        }

        int mainText = day ? 0xFF0B1522 : 0xFFEAF2FF;
        int subText = day ? 0xFF3A4A5E : 0xFF9FB3D1;

        // ---- car (original NomCar position); no synthetic lane overlay
        Bitmap car = customCar != null ? customCar : carDef;
        if (car != null) {
            drawBitmapFit(canvas, car, 586, 330, 109, 108);
        } else {
            p.reset(); p.setColor(0xFF3F9BFF);
            rect.set(600, 350, 680, 420);
            canvas.drawRoundRect(rect, 12, 12, p);
        }

        // ---- clock + bottom-center date (matches patched AWTK layout)
        drawText(canvas, timeText, 54, 14 + 28 * 0.82f, 28, mainText, false, Paint.Align.LEFT);
        if (showDate) drawTextBox(canvas, dateText, 480, 440, 320, 34, 28, prof.dateInt, false, Paint.Align.CENTER);

        // ---- gear strip
        for (int i = 0; i < 4; i++) {
            int col = i == 0 ? (day ? 0xFF1F6FFF : 0xFF6FC3FF) : subText;
            drawText(canvas, GEARS[i], 600 + i * 36, 82, 22, col, i == 0, Paint.Align.CENTER);
        }

        // ---- big speed
        drawText(canvas, String.valueOf(speed), 982, 315, 150, mainText, false, Paint.Align.CENTER);
        drawText(canvas, "km/h", 1020, 366, 26, subText, false, Paint.Align.CENTER);

        // ---- power gauge area placeholder + trip lines (kept clear below the card)
        drawText(canvas, tripText, 38, 331 + 20, 20, mainText, false, Paint.Align.LEFT);
        drawText(canvas, odoText, 38, 366 + 20, 20, mainText, false, Paint.Align.LEFT);

        // ---- nav card
        if (showNav) {
            rect.set(450, 94, 450 + 380, 94 + 76);
            p.reset();
            p.setColor(prof.cardBgInt);
            canvas.drawRoundRect(rect, 18, 18, p);
            p.reset();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(prof.cardBorderInt);
            canvas.drawRoundRect(rect, 18, 18, p);

            Bitmap ic = navIcons.get(navIcon);
            if (ic != null) drawBitmapFit(canvas, ic, 450 + 14, 94 + 15, 46, 46);
            int nf = navFont, nr = Math.max(12, Math.round(navFont * 0.77f)), ns = Math.max(10, Math.round(navFont * 0.58f));
            drawTextBox(canvas, navTurn, 450 + 70, 94 + 10, 110, 36, nf, prof.turnInt, true, Paint.Align.LEFT);
            drawTextBox(canvas, navRoad, 450 + 182, 94 + 12, 186, 30, nr, prof.roadInt, false, Paint.Align.LEFT);
            drawTextBox(canvas, navRemain, 450 + 70, 94 + 46, 175, 24, ns, prof.remainInt, false, Paint.Align.LEFT);
            drawTextBox(canvas, navEta, 450 + 248, 94 + 46, 120, 24, ns, prof.etaInt, false, Paint.Align.RIGHT);
        }

        // ---- borderless 5-line centered lyric area (matches patched AWTK layout)
        if (showLyric) {
            int curF = lyricFont, sideF = Math.max(12, Math.round(lyricFont * 0.66f)), farF = Math.max(10, Math.round(lyricFont * 0.5f));
            if (lyricLines >= 5) drawTextBox(canvas, "", 400, 178, 440, 20, farF, prof.lyricOthInt, false, Paint.Align.CENTER);
            drawTextBox(canvas, "", 400, 196, 464, 26, sideF, prof.lyricOthInt, false, Paint.Align.CENTER);
            drawTextBox(canvas, lyricCur, 400, 220, 472, 40, curF, prof.lyricCurInt, true, Paint.Align.CENTER);
            drawTextBox(canvas, lyricNext, 400, 260, 464, 28, sideF, prof.lyricOthInt, false, Paint.Align.CENTER);
            if (lyricLines >= 5) drawTextBox(canvas, "", 400, 286, 440, 20, farF, prof.lyricOthInt, false, Paint.Align.CENTER);
        }

        // ---- drive mode badge bottom-right
        Bitmap customMi = "ECO".equals(mode) ? iconEco : ("SPT".equals(mode) ? iconSpt : iconStd);
        if (customMi != null) {
            String ml = "ECO".equals(mode) ? "经济模式" : ("SPT".equals(mode) ? "运动模式" : "标准模式");
            drawBitmapFit(canvas, customMi, 1006, 438, 28, 28);
            drawText(canvas, ml, 1040, 460, 20, mainText, true, Paint.Align.LEFT);
        } else {
            String mk = "ECO".equals(mode) ? "eco" : ("SPT".equals(mode) ? "spt" : "std");
            Bitmap badge = modeBadges.get(mk + (day ? "2" : "1"));
            if (badge != null) {
                drawBitmapFit(canvas, badge, 1004, 437, 158, 39);
            } else {
                Bitmap mi = "ECO".equals(mode) ? iconEcoDef : ("SPT".equals(mode) ? iconSptDef : iconStdDef);
                String ml = "ECO".equals(mode) ? "经济模式" : ("SPT".equals(mode) ? "运动模式" : "标准模式");
                drawBitmapFit(canvas, mi, 1006, 438, 28, 28);
                drawText(canvas, ml, 1040, 460, 20, mainText, true, Paint.Align.LEFT);
            }
        }

        // ---- bottom bar: battery + range
        p.reset();
        if (bottomGrad == null) {
            bottomGrad = new LinearGradient(0, 420, 0, 480,
                    Color.argb(0, 0, 0, 0), Color.argb(150, 0, 0, 0), Shader.TileMode.CLAMP);
        }
        p.setShader(bottomGrad);
        canvas.drawRect(0, 420, W, 480, p);
        int barText = 0xFFEAF2FF;
        drawText(canvas, battery + "%", 54, 462, 24, barText, true, Paint.Align.LEFT);
        // battery outline
        p.reset(); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2f); p.setColor(barText);
        rect.set(124, 444, 156, 464);
        canvas.drawRoundRect(rect, 4, 4, p);
        canvas.drawRect(156, 450, 160, 458, p);
        p.setStyle(Paint.Style.FILL);
        float fillW = 28f * Math.max(0, Math.min(100, battery)) / 100f;
        canvas.drawRect(127, 447, 127 + fillW, 461, p);
        drawText(canvas, range + " km", 187, 462, 24, barText, false, Paint.Align.LEFT);

        // 预览示例水印（仅 App 预览使用，固件默认不显示任何预设文字）
        p.reset();
        p.setColor(0xCC081321);
        rect.set(1102, 12, 1264, 40);
        canvas.drawRoundRect(rect, 14, 14, p);
        p.reset();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.2f);
        p.setColor(0xFF4DA3FF);
        canvas.drawRoundRect(rect, 14, 14, p);
        drawTextBox(canvas, "预览示例", 1102, 12, 162, 28, 14, 0xFFB9DAFF, true, Paint.Align.CENTER);

        canvas.restore();
    }
}
