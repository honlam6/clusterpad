package com.clusterpad;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 1280x480 live cluster preview drawn with Canvas and scaled to fit the left pane.
 * Uses the exact same widget geometry / fonts / colors as the frames pushed to the cluster,
 * shows live nav + lyric content when available, and supports tap-to-select + swipe-to-move
 * (up/down/left/right) for every text/card widget.
 */
public class ClusterPreviewView extends View {
    private static final int W = 1280, H = 480;
    private static final String[] GEARS = {"P", "R", "N", "D"};
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint uiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // cached typefaces / scratch rects / shaders: no per-draw allocations
    private static final Typeface TF_BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    private static final Typeface TF_NORMAL = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL);
    private final RectF rect = new RectF();
    private final Rect rectI = new Rect();
    private final DashPathEffect dashBig = new DashPathEffect(new float[]{8, 4}, 0);
    private final DashPathEffect dashSmall = new DashPathEffect(new float[]{6, 4}, 0);
    private Shader bgGradDay, bgGradNight, bottomGradNight, bottomGradDay, nightBandGrad;

    private Bitmap bgDayDef, bgNightDef, carDef, iconEcoDef, iconStdDef, iconSptDef;
    private Bitmap navCardNight, navCardDay, laneNight, laneDay;
    private Bitmap albumDefault, albumFrameNight, albumFrameDay;
    private boolean legacyAssetsLoaded = false;
    private final Map<String, Bitmap> navIcons = new HashMap<>();
    private final Map<String, Bitmap> modeBadges = new HashMap<>();

    private Bitmap customDay, customNight, customCar, iconEco, iconStd, iconSpt;

    private String theme = "night";
    private String mode = "ECO";
    private int lyricFont = 32, navFont = 27, lyricLines = 3;
    private int nightDim = 35;
    private boolean showNav = true, showLyric = true, showDate = true;

    private String navIcon = "NavTurn_Left";
    private String navTurn = "250 米";
    private String navRoad = "前方示例道路";
    private String navRemain = "剩 6.8km · 12分";
    private String navEta = "10:15 到达";
    private String dateText = "12月26日 周六";
    private String timeText = "09:42";
    private String lyricCur = "当前播放歌词 · 清晰高亮";
    private String lyricNext = "下一句歌词 · 即将进入";
    private String tripText = "小计里程 0.0 km";
    private String odoText = "总计里程 0 km";
    private int speed = 0;
    private int battery = 78;
    private int range = 412;

    // selection / drag state (cluster coordinate space)
    public interface Listener {
        void onWidgetSelected(int id);
        /** x/y are absolute screen coordinates in the 1280x480 cluster space. */
        void onWidgetDrag(int id, int x, int y, boolean finished);
    }
    private Listener listener;
    private int selectedId = -1;
    private int dragId = -1;
    private float dragStartCx, dragStartCy;
    private int dragOrigX, dragOrigY, dragW, dragH, dragX, dragY;
    private boolean dragging, dragMoved;
    private float scale = 1f, offX = 0f, offY = 0f;
    private long lastTapTime = 0;
    private int lastTapId = -1;

    public interface DoubleTapListener {
        void onWidgetDoubleTap(int id);
    }
    public interface PipListener {
        void onPipRectChanged(int x, int y, int w, int h, boolean finished);
    }
    private DoubleTapListener doubleTapListener;
    private PipListener pipListener;
    private int dragPipMode = 0; // 0=none, 1=move, 2=resize bottom-right corner
    private int dragPipOrigX, dragPipOrigY, dragPipOrigW, dragPipOrigH;
    private int dragPipX, dragPipY, dragPipW, dragPipH;

    public void setDoubleTapListener(DoubleTapListener l) { doubleTapListener = l; }
    public void setPipListener(PipListener l) { pipListener = l; }

    public ClusterPreviewView(Context ctx) {
        super(ctx);
        // v6.0: v5 live rendering is the default — legacy v3/v4 preview bitmaps are loaded lazily
        // only if someone switches to legacy preview mode (saves ~15MB at cold start).
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    private void ensureLegacyAssets() {
        if (legacyAssetsLoaded) return;
        legacyAssetsLoaded = true;
        Context ctx = getContext();
        bgDayDef = load(ctx, "preview/bg_day.png");
        bgNightDef = load(ctx, "preview/bg_night.png");
        carDef = load(ctx, "preview/car_base.png");
        navCardNight = load(ctx, "preview/nav_card_night.png");
        navCardDay = load(ctx, "preview/nav_card_day.png");
        laneNight = load(ctx, "preview/lane_night.png");
        laneDay = load(ctx, "preview/lane_day.png");
        albumDefault = load(ctx, "preview/album_default.png");
        albumFrameNight = load(ctx, "preview/album_frame_night.png");
        albumFrameDay = load(ctx, "preview/album_frame_day.png");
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
    }

    private static Bitmap load(Context ctx, String path) {
        try (InputStream is = ctx.getAssets().open(path)) {
            return BitmapFactory.decodeStream(is);
        } catch (Exception e) {
            return null;
        }
    }

    public void setListener(Listener l) { listener = l; }
    public int getSelectedWidget() { return selectedId; }
    public void setSelectedWidget(int id) {
        if (selectedId != id) { selectedId = id; invalidate(); }
    }
    /** Re-read geometry from UiStyle and repaint (called after numeric edits / resets). */
    public void refreshGeometry() { invalidate(); }

    // ---------------- state setters (invalidate only when state actually changed) ----------------
    public void setTheme(String t) { if (t != null && !t.equals(theme)) { theme = t; invalidate(); } }
    public void setMode(String m) { if (m != null && !m.equals(mode)) { mode = m; invalidate(); } }
    public void setNightDim(int pct) {
        int v = Math.max(0, Math.min(70, pct));
        if (v != nightDim) { nightDim = v; invalidate(); }
    }
    public void setShowNav(boolean b) { if (showNav != b) { showNav = b; invalidate(); } }
    public void setShowLyric(boolean b) { if (showLyric != b) { showLyric = b; invalidate(); } }
    public void setShowDate(boolean b) { if (showDate != b) { showDate = b; invalidate(); } }
    private boolean showPipPreview = false;
    public void setShowPipPreview(boolean b) { if (showPipPreview != b) { showPipPreview = b; invalidate(); } }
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

    // ---------------- geometry helpers ----------------
    private int[] absGeom(int id) {
        if (id == dragId) return new int[]{dragX, dragY, dragW, dragH};
        return UiStyle.absoluteGeometry(getContext(), id);
    }

    private String[] liveNav() {
        if (NavController.isCardVisible()) {
            long at = NavController.lastNavShownAt();
            if (at > 0 && SystemClock.elapsedRealtime() - at < NavController.NAV_TIMEOUT_MS) {
                return NavController.lastNavState();
            }
        }
        return new String[]{navIcon, navTurn, navRoad, navRemain, navEta};
    }

    private String[] liveLyric() {
        long at = NavNotificationService.lastLyricAt();
        if (at > 0 && SystemClock.elapsedRealtime() - at < 10_000L) {
            String[] l = NavNotificationService.lastLyricLines();
            if ((l[2] != null && !l[2].isEmpty()) || (l[1] != null && !l[1].isEmpty())) return l;
        }
        return new String[]{"", "", lyricCur, lyricNext, ""};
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

    /** Draw text inside a widget rect, clipping exactly like the cluster label does. */
    private void drawWidgetText(Canvas c, String s, int[] g, float size, int color, boolean bold, Paint.Align align) {
        if (s == null || s.isEmpty() || g == null || g[2] <= 0 || g[3] <= 0) return;
        textPaint.setColor(color);
        textPaint.setTextSize(size);
        textPaint.setTextAlign(align);
        textPaint.setTypeface(bold ? TF_BOLD : TF_NORMAL);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = g[1] + g[3] / 2f - (fm.ascent + fm.descent) / 2f;
        float tx = g[0];
        if (align == Paint.Align.CENTER) tx = g[0] + g[2] / 2f;
        else if (align == Paint.Align.RIGHT) tx = g[0] + g[2];
        c.save();
        c.clipRect(g[0], g[1], g[0] + g[2], g[1] + g[3]);
        c.drawText(s, tx, baseline, textPaint);
        c.restore();
    }

    private void drawBitmapFit(Canvas c, Bitmap bmp, float x, float y, float w, float h) {
        if (bmp == null) return;
        rect.set(x, y, x + w, y + h);
        p.setFilterBitmap(true);
        p.setAntiAlias(true);
        c.drawBitmap(bmp, null, rect, p);
    }

    private void drawBitmapFit(Canvas c, Bitmap bmp, int[] g) {
        if (bmp == null || g == null) return;
        drawBitmapFit(c, bmp, g[0], g[1], g[2], g[3]);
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

    public interface V5EditListener {
        void onV5WidgetSelected(ClusterWidgetId id);
        void onV5LayoutChanged(ClusterLayoutConfig cfg);
    }

    private boolean v5LiveMode = true;
    private boolean v5EditMode = false;
    private ClusterWidgetId v5Selected = null;
    private int v5DragMode = 0; // 0=none, 1=move, 2=resize
    private WidgetRect v5OrigRect = null;
    private V5EditListener v5EditListener;

    public void setV5LiveMode(boolean on) { v5LiveMode = on; invalidate(); }
    public boolean isV5LiveMode() { return v5LiveMode; }
    public void setV5EditMode(boolean on) {
        v5EditMode = on;
        if (!on) v5Selected = null;
        Cpv5Transport.get().setEditMode(on, v5Selected);
        invalidate();
    }
    public boolean isV5EditMode() { return v5EditMode; }
    public ClusterWidgetId getV5Selected() { return v5Selected; }
    public void setV5Selected(ClusterWidgetId id) {
        v5Selected = id;
        Cpv5Transport.get().setEditMode(v5EditMode, id);
        invalidate();
    }
    public void setV5EditListener(V5EditListener l) { v5EditListener = l; }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(0xFF05080F);
        float s = Math.min(getWidth() / (float) W, getHeight() / (float) H);
        if (s <= 0) return;
        scale = s;
        offX = (getWidth() - W * s) / 2f;
        offY = (getHeight() - H * s) / 2f;
        canvas.save();
        canvas.translate(offX, offY);
        canvas.scale(s, s);
        canvas.clipRect(0, 0, W, H);

        if (v5LiveMode) {
            p.reset();
            p.setFilterBitmap(true);
            p.setAntiAlias(true);
            Cpv5Transport.get().drawDisplay(canvas);
            canvas.restore();
            return;
        }
        ensureLegacyAssets();

        ThemeState.Profile prof = ThemeState.forName(theme);

        // ---- wallpaper
        boolean day = "day".equals(theme);
        Bitmap bg = day ? (customDay != null ? customDay : bgDayDef)
                : (customNight != null ? customNight : bgNightDef);
        if (bg != null) drawCover(canvas, bg);
        else {
            p.reset();
            p.setShader(bgGradient(day));
            canvas.drawRect(0, 0, W, H, p);
        }
        // Match firmware night wallpaper treatment (dim + bottom band) for custom night art.
        if ("night".equals(theme) && customNight != null && nightDim > 0) {
            p.reset();
            p.setColor(Color.argb(Math.round(nightDim * 255f / 100f), 0, 0, 0));
            canvas.drawRect(0, 0, W, H, p);
            if (nightBandGrad == null) {
                nightBandGrad = new LinearGradient(0, 360, 0, 480,
                        Color.argb(0, 0, 0, 0), Color.argb(165, 0, 0, 0), Shader.TileMode.CLAMP);
            }
            p.reset();
            p.setShader(nightBandGrad);
            canvas.drawRect(0, 360, W, 480, p);
        }

        int mainText = day ? 0xFF0B1522 : 0xFFEAF2FF;
        int subText = day ? 0xFF3A4A5E : 0xFF9FB3D1;

        // ---- subtle car contact shadow + clean car (ZERO speedometer circle, ZERO lane clutter!)
        drawBitmapFit(canvas, day ? laneDay : laneNight, 460, 200, 360, 277);
        Bitmap car = customCar != null ? customCar : carDef;
        if (car != null) {
            drawBitmapFit(canvas, car, 586, 330, 109, 108);
        } else {
            p.reset(); p.setColor(0xFF3F9BFF);
            rect.set(600, 350, 680, 420);
            canvas.drawRoundRect(rect, 12, 12, p);
        }

        // ---- subtle bottom edge fade (ZERO horizontal line!)
        p.reset();
        if (day) {
            if (bottomGradDay == null) {
                bottomGradDay = new LinearGradient(0, 428, 0, 480,
                        Color.argb(0, 242, 247, 252), Color.argb(105, 242, 247, 252), Shader.TileMode.CLAMP);
            }
            p.setShader(bottomGradDay);
        } else {
            if (bottomGradNight == null) {
                bottomGradNight = new LinearGradient(0, 428, 0, 480,
                        Color.argb(0, 4, 8, 16), Color.argb(145, 4, 8, 16), Shader.TileMode.CLAMP);
            }
            p.setShader(bottomGradNight);
        }
        canvas.drawRect(0, 428, W, 480, p);

        // ---- clock + draggable bottom-center date (dark=#FFFFFF, day=#000000)
        drawText(canvas, timeText, 54, 14 + 26 * 0.82f, 26, mainText, true, Paint.Align.LEFT);
        if (showDate) {
            int[] dg = absGeom(Protocol.ID_DATE);
            drawWidgetText(canvas, dateText, dg, 28, prof.dateInt, false, Paint.Align.CENTER);
        }

        // ---- gear strip
        for (int i = 0; i < 4; i++) {
            int col = i == 3 ? (day ? 0xFF1F6FFF : 0xFF6FC3FF) : subText;
            drawText(canvas, GEARS[i], 572 + i * 44, 82, 22, col, i == 3, Paint.Align.CENTER);
        }

        // ---- clean bare big speed (NO circle!)
        drawText(canvas, String.valueOf(speed), 1030, 315, 134, mainText, true, Paint.Align.CENTER);
        drawText(canvas, "km/h", 1030, 358, 24, subText, false, Paint.Align.CENTER);

        // ---- OEM left-wing tire pressure + trip lines (preserved in default / lyric-cinema modes)
        String preset = UiStyle.currentPreset(getContext());
        if (!UiStyle.PRESET_FUSION_PRO.equals(preset)) {
            drawText(canvas, "胎压 240 kPa · 正常", 48, 204, 17, subText, false, Paint.Align.LEFT);
        }
        drawText(canvas, tripText, 48, 336 + 18, 18, mainText, false, Paint.Align.LEFT);
        drawText(canvas, odoText, 48, 368 + 18, 18, mainText, false, Paint.Align.LEFT);

        // ---- glassmorphic nav card (geometry-driven, switches instantly across 4 presets!)
        if (showNav) {
            int[] cg = absGeom(Protocol.ID_NAV_CARD);
            Bitmap ncBg = day ? navCardDay : navCardNight;
            if (ncBg != null) {
                drawBitmapFit(canvas, ncBg, cg);
            } else {
                rect.set(cg[0], cg[1], cg[0] + cg[2], cg[1] + cg[3]);
                p.reset(); p.setColor(prof.cardBgInt);
                canvas.drawRoundRect(rect, 18, 18, p);
                p.reset(); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(prof.cardBorderInt);
                canvas.drawRoundRect(rect, 18, 18, p);
            }

            String[] ns = liveNav();
            Bitmap ic = navIcons.get(ns[0]);
            drawBitmapFit(canvas, ic, absGeom(Protocol.ID_NAV_ICON));
            float nf = UiStyle.navFont(getContext());
            float nr = UiStyle.navRoadFont(getContext());
            float nsF = UiStyle.navSmallFont(getContext());
            drawWidgetText(canvas, ns[1], absGeom(Protocol.ID_NAV_TURN), nf, prof.turnInt, true, Paint.Align.LEFT);
            drawWidgetText(canvas, ns[2], absGeom(Protocol.ID_NAV_ROAD), nr, prof.roadInt, false, Paint.Align.LEFT);
            drawWidgetText(canvas, ns[3], absGeom(Protocol.ID_NAV_REMAIN), nsF, prof.remainInt, false, Paint.Align.LEFT);
            int[] etaG = absGeom(Protocol.ID_NAV_ETA);
            if (etaG[2] > 10 && etaG[3] > 10) {
                drawWidgetText(canvas, ns[4], etaG, nsF, prof.etaInt, false, Paint.Align.RIGHT);
            }
        }

        // ---- live optional album cover + song/artist + big readable lyrics (geometry-driven)
        if (showLyric) {
            boolean leftAlign = UiStyle.PRESET_FUSION_PRO.equals(preset);
            Paint.Align lyrAlign = leftAlign ? Paint.Align.LEFT : Paint.Align.CENTER;
            boolean showAlb = UiStyle.showAlbum(getContext());
            if (showAlb) {
                int[] ag = absGeom(Protocol.ID_ALBUM_ART);
                Bitmap art = NavNotificationService.lastAlbumArtBitmap();
                drawBitmapFit(canvas, art != null ? art : albumDefault, ag);
                drawBitmapFit(canvas, day ? albumFrameDay : albumFrameNight, absGeom(Protocol.ID_ALBUM_FRAME));
                String st = NavNotificationService.lastSongTitle();
                String sa = NavNotificationService.lastSongArtist();
                if (st == null || st.isEmpty()) st = "星晴 / Sunny Day";
                else st = NavNotificationService.formatDisplayTitle(st);
                if (sa == null || sa.isEmpty()) sa = "专辑封面 · 实时同步";
                else sa = NavNotificationService.formatDisplayArtist(sa);
                drawWidgetText(canvas, st, absGeom(Protocol.ID_SONG_TITLE), leftAlign ? 23 : 22, prof.lyricCurInt, true, Paint.Align.LEFT);
                drawWidgetText(canvas, sa, absGeom(Protocol.ID_SONG_ARTIST), leftAlign ? 17 : 16, prof.lyricOthInt, false, Paint.Align.LEFT);
            }
            String[] ls = liveLyric();
            float curF = UiStyle.lyricFont(getContext());
            float sideF = UiStyle.lyricSideFont(getContext());
            float farF = UiStyle.lyricFarFont(getContext());
            if (lyricLines >= 5) {
                drawWidgetText(canvas, ls[0], absGeom(Protocol.ID_LYRIC4), farF, prof.lyricOthInt, false, lyrAlign);
            }
            drawWidgetText(canvas, ls[1], absGeom(Protocol.ID_LYRIC1), sideF, prof.lyricOthInt, false, lyrAlign);
            drawWidgetText(canvas, ls[2], absGeom(Protocol.ID_LYRIC2), curF, prof.lyricCurInt, true, lyrAlign);
            drawWidgetText(canvas, ls[3], absGeom(Protocol.ID_LYRIC3), sideF, prof.lyricOthInt, false, lyrAlign);
            if (lyricLines >= 5) {
                drawWidgetText(canvas, ls[4], absGeom(Protocol.ID_LYRIC5), farF, prof.lyricOthInt, false, lyrAlign);
            }
        }

        // ---- live PiP casting box preview (reflects exact x, y, w, h, opacity; draggable & resizable!)
        if (isPipBoxActive()) {
            int[] pr = dragPipMode != 0
                    ? new int[]{dragPipX, dragPipY, dragPipW, dragPipH}
                    : StreamingController.pipRect(getContext());
            int op = StreamingController.pipOpacity(getContext());
            int alphaFill = Math.round(op * 140f / 100f);
            rect.set(pr[0], pr[1], pr[0] + pr[2], pr[1] + pr[3]);
            p.reset();
            p.setColor(Color.argb(alphaFill, 20, 42, 74));
            canvas.drawRect(rect, p);
            uiPaint.reset();
            uiPaint.setStyle(Paint.Style.STROKE);
            uiPaint.setStrokeWidth(dragPipMode != 0 ? 3.2f : 2.2f);
            uiPaint.setColor(dragPipMode != 0 ? 0xFF72EEA2 : 0xFF4DA3FF);
            uiPaint.setPathEffect(dragPipMode != 0 ? null : dashBig);
            canvas.drawRect(rect, uiPaint);
            uiPaint.setPathEffect(null);
            // Bottom-right corner resize handle grip
            float gx = pr[0] + pr[2], gy = pr[1] + pr[3];
            p.reset();
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF4DA3FF);
            rect.set(gx - 28, gy - 28, gx, gy);
            canvas.drawRoundRect(rect, 4, 4, p);
            drawTextBox(canvas, "↘", gx - 28, gy - 28, 28, 28, 18, 0xFFFFFFFF, true, Paint.Align.CENTER);
            String pipLabel = "投屏画中画 " + pr[2] + "×" + pr[3] + " @(" + pr[0] + "," + pr[1] + ") · " + op + "%";
            drawTextBox(canvas, pipLabel, pr[0], pr[1], pr[2], Math.max(24, pr[3] - 28), 16, 0xFFE6F2FF, true, Paint.Align.CENTER);
            drawTextBox(canvas, "拖动框体移动 · 拖右下角 ↘ 调大小", pr[0], pr[1] + pr[3] - 26, Math.max(100, pr[2] - 32), 22, 12, 0xCC9FCCFF, false, Paint.Align.CENTER);
        }

        // ---- dynamic spare slots: show a placeholder when customized or selected so they can be dragged
        for (int id = Protocol.ID_DYN1; id <= Protocol.ID_DYN8; id++) {
            if (id != selectedId && UiStyle.geometryIsDefault(getContext(), id)) continue;
            int[] g = absGeom(id);
            uiPaint.reset();
            uiPaint.setStyle(Paint.Style.STROKE);
            uiPaint.setStrokeWidth(1.5f);
            uiPaint.setColor(0xAA7FC1FF);
            uiPaint.setPathEffect(dashSmall);
            rect.set(g[0], g[1], g[0] + g[2], g[1] + g[3]);
            canvas.drawRoundRect(rect, 6, 6, uiPaint);
            drawWidgetText(canvas, UiStyle.widgetName(id), g, 14, 0xFFB9DAFF, false, Paint.Align.CENTER);
        }

        // ---- selection highlight (drawn above everything else in the preview)
        if (selectedId >= 0) {
            int[] g = absGeom(selectedId);
            if (g[2] > 0 && g[3] > 0) {
                uiPaint.reset();
                uiPaint.setStyle(Paint.Style.STROKE);
                uiPaint.setStrokeWidth(2f);
                uiPaint.setColor(0xFF4DA3FF);
                uiPaint.setPathEffect(dashBig);
                rect.set(g[0] - 2, g[1] - 2, g[0] + g[2] + 2, g[1] + g[3] + 2);
                canvas.drawRoundRect(rect, 6, 6, uiPaint);
                uiPaint.setPathEffect(null);
                String name = UiStyle.widgetName(selectedId) + "  " + g[0] + "," + g[1];
                uiPaint.setStyle(Paint.Style.FILL);
                uiPaint.setColor(0xE60B1A2E);
                float tw = uiPaint.measureText(name) + 14;
                float ty = Math.max(2, g[1] - 22);
                rect.set(g[0] - 2, ty, g[0] - 2 + tw, ty + 18);
                canvas.drawRoundRect(rect, 5, 5, uiPaint);
                drawText(canvas, name, g[0] + 5, ty + 13, 12, 0xFFB9DAFF, true, Paint.Align.LEFT);
            }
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
        int barText = mainText;
        drawText(canvas, battery + "%", 54, 462, 24, barText, true, Paint.Align.LEFT);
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

    // ---------------- touch: tap to select, swipe to move ----------------
    private float toClusterX(float vx) { return (vx - offX) / (scale <= 0 ? 1f : scale); }
    private float toClusterY(float vy) { return (vy - offY) / (scale <= 0 ? 1f : scale); }

    private boolean inRect(int[] g, float x, float y, int pad) {
        return g != null && g[2] > 0 && g[3] > 0
                && x >= g[0] - pad && x <= g[0] + g[2] + pad
                && y >= g[1] - pad && y <= g[1] + g[3] + pad;
    }

    private int hitTest(float x, float y) {
        // Intuitive consumer dragging: touch date -> drags date, nav card -> drags whole nav card,
        // lyric area -> drags whole lyric box.
        List<Integer> ids = new ArrayList<>();
        if (showDate) ids.add(Protocol.ID_DATE);
        if (showNav) ids.add(Protocol.ID_NAV_CARD);
        if (showLyric) ids.add(Protocol.ID_LYRIC_BOX);
        for (int id = Protocol.ID_DYN1; id <= Protocol.ID_DYN8; id++) {
            if (id == selectedId || !UiStyle.geometryIsDefault(getContext(), id)) ids.add(id);
        }
        for (int id : ids) {
            if (inRect(absGeom(id), x, y, 8)) return id;
        }
        return -1;
    }

    private boolean isPipBoxActive() {
        return showPipPreview || (StreamingController.isRunning() && StreamingController.pipModeEnabled(getContext()));
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        float cx = toClusterX(ev.getX());
        float cy = toClusterY(ev.getY());
        if (v5LiveMode) {
            if (!v5EditMode) return false;
            ClusterLayoutConfig cfg = Cpv5Transport.get().getLayout();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    int ix = Math.round(cx), iy = Math.round(cy);
                    if (v5Selected != null) {
                        WidgetRect sr = cfg.get(v5Selected);
                        if (sr != null && sr.inResizeHandle(ix, iy, 36)) {
                            v5DragMode = 2;
                            v5OrigRect = sr;
                            dragStartCx = cx; dragStartCy = cy;
                            getParent().requestDisallowInterceptTouchEvent(true);
                            return true;
                        }
                    }
                    ClusterWidgetId hit = cfg.hitTest(ix, iy);
                    v5Selected = hit;
                    Cpv5Transport.get().setEditMode(true, hit);
                    if (v5EditListener != null) v5EditListener.onV5WidgetSelected(hit);
                    if (hit != null) {
                        v5DragMode = 1;
                        v5OrigRect = cfg.get(hit);
                        dragStartCx = cx; dragStartCy = cy;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (v5DragMode != 0 && v5Selected != null && v5OrigRect != null) {
                        int dx = Math.round(cx - dragStartCx);
                        int dy = Math.round(cy - dragStartCy);
                        ClusterLayoutConfig next = cfg.copy();
                        next.set(v5Selected, v5DragMode == 2
                                ? v5OrigRect.resized(dx, dy, v5Selected)
                                : v5OrigRect.moved(dx, dy, v5Selected));
                        Cpv5Transport.get().setLayout(next);
                        if (v5EditListener != null) v5EditListener.onV5LayoutChanged(next);
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v5DragMode = 0;
                    v5OrigRect = null;
                    return true;
            }
            return true;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (isPipBoxActive()) {
                    int[] pr = StreamingController.pipRect(getContext());
                    boolean onGrip = cx >= pr[0] + pr[2] - 42 && cx <= pr[0] + pr[2] + 18
                            && cy >= pr[1] + pr[3] - 42 && cy <= pr[1] + pr[3] + 18;
                    boolean insidePip = cx >= pr[0] && cx <= pr[0] + pr[2]
                            && cy >= pr[1] && cy <= pr[1] + pr[3];
                    if (onGrip || insidePip) {
                        dragPipMode = onGrip ? 2 : 1;
                        dragStartCx = cx;
                        dragStartCy = cy;
                        dragPipOrigX = pr[0]; dragPipOrigY = pr[1];
                        dragPipOrigW = pr[2]; dragPipOrigH = pr[3];
                        dragPipX = pr[0]; dragPipY = pr[1];
                        dragPipW = pr[2]; dragPipH = pr[3];
                        selectedId = -1;
                        invalidate();
                        return true;
                    }
                }
                int id = hitTest(cx, cy);
                if (id < 0) return false;
                selectedId = id;
                dragId = id;
                dragStartCx = cx;
                dragStartCy = cy;
                int[] g = absGeom(id);
                dragOrigX = g[0]; dragOrigY = g[1]; dragW = g[2]; dragH = g[3];
                dragX = g[0]; dragY = g[1];
                dragging = true;
                dragMoved = false;
                if (listener != null) listener.onWidgetSelected(id);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragPipMode != 0) {
                    int dx = Math.round(cx - dragStartCx);
                    int dy = Math.round(cy - dragStartCy);
                    if (dragPipMode == 1) {
                        dragPipX = Math.max(0, Math.min(W - dragPipOrigW, dragPipOrigX + dx));
                        dragPipY = Math.max(0, Math.min(H - dragPipOrigH, dragPipOrigY + dy));
                    } else {
                        int maxW = Math.min(960, W - dragPipOrigX);
                        int maxH = Math.min(440, H - dragPipOrigY);
                        dragPipW = Math.max(220, Math.min(maxW, dragPipOrigW + dx));
                        dragPipH = Math.max(140, Math.min(maxH, dragPipOrigH + dy));
                    }
                    invalidate();
                    if (pipListener != null) {
                        pipListener.onPipRectChanged(dragPipX, dragPipY, dragPipW, dragPipH, false);
                    }
                    return true;
                }
                if (!dragging) return false;
                float dx = cx - dragStartCx;
                float dy = cy - dragStartCy;
                if (Math.abs(dx) > 3f || Math.abs(dy) > 3f) dragMoved = true;
                int nx = Math.round(dragOrigX + dx);
                int ny = Math.round(dragOrigY + dy);
                // keep at least 20px of the widget on screen
                nx = Math.max(-dragW + 20, Math.min(W - 20, nx));
                ny = Math.max(-dragH + 10, Math.min(H - 10, ny));
                if (nx != dragX || ny != dragY) {
                    dragX = nx;
                    dragY = ny;
                    invalidate();
                    if (listener != null) listener.onWidgetDrag(dragId, dragX, dragY, false);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragPipMode != 0) {
                    int fx = dragPipX, fy = dragPipY, fw = dragPipW, fh = dragPipH;
                    dragPipMode = 0;
                    if (pipListener != null) pipListener.onPipRectChanged(fx, fy, fw, fh, true);
                    invalidate();
                    return true;
                }
                if (!dragging) return false;
                boolean moved = dragMoved;
                int id = dragId, fx = dragX, fy = dragY;
                dragging = false;
                dragMoved = false;
                dragId = -1;
                if (moved && listener != null) {
                    listener.onWidgetDrag(id, fx, fy, true);
                } else if (!moved && ev.getActionMasked() == MotionEvent.ACTION_UP) {
                    long now = SystemClock.elapsedRealtime();
                    if (id == lastTapId && now - lastTapTime < 350) {
                        lastTapId = -1;
                        lastTapTime = 0;
                        if (doubleTapListener != null) doubleTapListener.onWidgetDoubleTap(id);
                    } else {
                        lastTapId = id;
                        lastTapTime = now;
                    }
                }
                invalidate();
                return true;
            }
        }
        return super.onTouchEvent(ev);
    }
}
