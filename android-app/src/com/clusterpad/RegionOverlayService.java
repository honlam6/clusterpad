package com.clusterpad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Floating live screen region selector (SYSTEM_ALERT_WINDOW / TYPE_APPLICATION_OVERLAY).
 *
 * Lets the user exit ClusterPad to the head-unit desktop / split-screen map (like LingOS split-screen
 * with map on the left and music/trip widget on the right) and visually drag a free-form bounding
 * box directly over the live map — zero blind cropping, zero screenshot delay, zero OOM.
 *
 * Stage 1: Compact draggable pill ("开始框选" / "打开目标" / "取消").
 * Stage 2: Full-screen transparent cutout overlay with 4-corner + 4-edge resize handles,
 *          aspect-lock toggle, LingOS split-map preset, and optional PiP aspect sync.
 */
public class RegionOverlayService extends Service {
    public static final String ACTION_START = "com.clusterpad.action.REGION_OVERLAY_START";
    public static final String ACTION_STOP = "com.clusterpad.action.REGION_OVERLAY_STOP";
    public static final String EXTRA_START_MODE = "start_mode"; // "pill" | "select"
    public static final String EXTRA_AUTO_CAST_AFTER = "com.clusterpad.extra.START_CAST_NO_LAUNCH";

    private static final String CHANNEL_ID = "clusterpad_overlay";
    private static final int NOTIF_ID = 1004;

    private static volatile boolean running = false;
    public static boolean isRunning() { return running; }

    private WindowManager wm;
    private View pillView;
    private WindowManager.LayoutParams pillLp;
    private View selectRoot;
    private WindowManager.LayoutParams selectLp;
    private int realW = 1280;
    private int realH = 720;

    public static boolean canDraw(Context ctx) {
        if (ctx == null) return false;
        try {
            return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void start(Context ctx, boolean openSelectorImmediately) {
        if (ctx == null) return;
        Intent i = new Intent(ctx, RegionOverlayService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_START_MODE, openSelectorImmediately ? "select" : "pill");
        try {
            ctx.startForegroundService(i);
        } catch (Throwable t) {
            AppLog.log(ctx, "OVERLAY", "启动悬浮框选失败: " + t.getMessage());
        }
    }

    public static void stop(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.stopService(new Intent(ctx, RegionOverlayService.class));
        } catch (Throwable ignored) {}
    }

    @Override public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        refreshRealSize();
        startForeground(NOTIF_ID, buildNotification());
        running = true;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!canDraw(this)) {
            Toast.makeText(this, "缺少悬浮窗权限，请先点击「一键开启」或去系统设置允许悬浮窗", Toast.LENGTH_LONG).show();
            stopSelf();
            return START_NOT_STICKY;
        }
        refreshRealSize();
        String mode = intent == null ? "pill" : intent.getStringExtra(EXTRA_START_MODE);
        if ("select".equals(mode)) {
            showSelectorStage();
        } else {
            showPillStage();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        removePill();
        removeSelector();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    private void refreshRealSize() {
        try {
            Display d = wm.getDefaultDisplay();
            DisplayMetrics dm = new DisplayMetrics();
            d.getRealMetrics(dm);
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                realW = dm.widthPixels;
                realH = dm.heightPixels;
            }
        } catch (Throwable ignored) {}
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rr(int fill, int radiusDp, int stroke, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) d.setStroke(dp(strokeDp), stroke);
        return d;
    }

    private Button barBtn(String text, int bg, int fg, int stroke, Runnable onClick) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(13);
        b.setTextColor(fg);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setBackground(rr(bg, 10, stroke, 1));
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    // ------------------------------------------------------------ Stage 1: Floating Pill
    private void showPillStage() {
        removeSelector();
        if (pillView != null) return;

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(rr(0xE80C1828, 14, 0xFF4DA3FF, 2));
        bar.setPadding(dp(10), dp(7), dp(8), dp(7));

        TextView handle = new TextView(this);
        handle.setText("⠿ 切到地图后点：");
        handle.setTextSize(13);
        handle.setTextColor(0xFFD6E7FF);
        handle.setPadding(dp(4), 0, dp(8), 0);
        bar.addView(handle);

        Button btnPick = barBtn("📐 开始框选", 0xFF2575FC, 0xFFFFFFFF, 0xFF63A8FF, this::showSelectorStage);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(-2, dp(38));
        lp1.setMargins(0, 0, dp(6), 0);
        bar.addView(btnPick, lp1);

        String targetPkg = StreamingController.targetAppPackage(this);
        if (targetPkg != null && !targetPkg.isEmpty() && !targetPkg.equals(getPackageName())) {
            Button btnOpen = barBtn("🗺 打开目标", 0xFF172840, 0xFFD9EAFF, 0xFF33557A, () -> {
                new Thread(() -> StreamingController.launchTargetAppIfSelected(getApplicationContext()),
                        "overlay-open-target").start();
            });
            LinearLayout.LayoutParams lpOpen = new LinearLayout.LayoutParams(-2, dp(38));
            lpOpen.setMargins(0, 0, dp(6), 0);
            bar.addView(btnOpen, lpOpen);
        }

        Button btnClose = barBtn("✕ 取消", 0xFF3A1B20, 0xFFFFB8B2, 0xFF8A3B44, () -> {
            returnToClusterPad(false);
            stopSelf();
        });
        bar.addView(btnClose, new LinearLayout.LayoutParams(-2, dp(38)));

        pillLp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        pillLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        pillLp.x = 0;
        pillLp.y = dp(18);

        handle.setOnTouchListener(new View.OnTouchListener() {
            int initX, initY;
            float downX, downY;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = pillLp.x;
                        initY = pillLp.y;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        pillLp.x = initX + Math.round(e.getRawX() - downX);
                        pillLp.y = Math.max(0, initY + Math.round(e.getRawY() - downY));
                        try { wm.updateViewLayout(pillView, pillLp); } catch (Throwable ignored) {}
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            wm.addView(bar, pillLp);
            pillView = bar;
            AppLog.log(this, "OVERLAY", "已显示悬浮框选胶囊（用户可自由切到桌面/分屏地图）");
        } catch (Throwable t) {
            AppLog.log(this, "OVERLAY", "添加悬浮胶囊失败: " + t.getMessage());
            Toast.makeText(this, "无法显示悬浮窗: " + t.getMessage(), Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }

    private void removePill() {
        if (pillView != null) {
            try { wm.removeView(pillView); } catch (Throwable ignored) {}
            pillView = null;
        }
    }

    // ------------------------------------------------------------ Stage 2: Full-Screen Free Box Selector
    private void showSelectorStage() {
        removePill();
        removeSelector();
        refreshRealSize();

        final FrameLayout root = new FrameLayout(this);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);

        final float[] initialReg = StreamingController.currentRegion(this);
        final int[] pipRect = StreamingController.pipRect(this);
        final float pipAspect = instrumentWindowAspect(pipRect);

        final BoxSelectView boxView = new BoxSelectView(this, initialReg, realW, realH, pipAspect);
        root.addView(boxView, new FrameLayout.LayoutParams(-1, -1));

        final LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackground(rr(0xEC0C1726, 14, 0xFF3E6BA3, 2));
        toolbar.setPadding(dp(8), dp(6), dp(8), dp(6));

        final boolean[] lockAspect = {false};
        final boolean[] syncPip = {true};

        final Button[] btnLockRef = new Button[1];
        btnLockRef[0] = barBtn("自由框选", 0xFF172840, 0xFFD9EAFF, 0xFF3E6BA3, () -> {
            lockAspect[0] = !lockAspect[0];
            boxView.setLockAspect(lockAspect[0]);
            btnLockRef[0].setText(lockAspect[0] ? "锁当前仪表窗比例" : "自由框选");
            btnLockRef[0].setBackground(rr(lockAspect[0] ? 0xFF1D4ED8 : 0xFF172840, 10, 0xFF63A8FF, 1));
        });

        final Button[] btnSyncRef = new Button[1];
        btnSyncRef[0] = barBtn("✓自适应比例", 0xFF10372A, 0xFF8EF5BE, 0xFF2B8C68, () -> {
            syncPip[0] = !syncPip[0];
            btnSyncRef[0].setText(syncPip[0] ? "✓自适应比例" : "保持原框");
            btnSyncRef[0].setBackground(rr(syncPip[0] ? 0xFF10372A : 0xFF172840, 10,
                    syncPip[0] ? 0xFF2B8C68 : 0xFF3E6BA3, 1));
            btnSyncRef[0].setTextColor(syncPip[0] ? 0xFF8EF5BE : 0xFFD9EAFF);
        });

        Button btnSplit = barBtn("左分屏", 0xFF172840, 0xFFD9EAFF, 0xFF33557A,
                () -> boxView.setNormalizedRegion(StreamingController.presetRegionForName("split_map")));
        Button btnFull = barBtn("整屏", 0xFF172840, 0xFFD9EAFF, 0xFF33557A,
                () -> boxView.setNormalizedRegion(new float[]{0f, 0f, 1f, 1f}));
        Button btnSave = barBtn("✓ 保存", 0xFF1E4C8A, 0xFFFFFFFF, 0xFF63A8FF, () -> {
            saveBoxRegion(boxView, syncPip[0]);
            Toast.makeText(this, "截屏区域已保存：" + StreamingController.regionLabel(this), Toast.LENGTH_SHORT).show();
            stopSelf();
        });
        Button btnCast = barBtn("✓ 保存并投屏", 0xFF2575FC, 0xFFFFFFFF, 0xFF7CB7FF, () -> {
            saveBoxRegion(boxView, syncPip[0]);
            stopSelf();
            returnToClusterPad(true);
        });
        Button btnBack = barBtn("重选", 0xFF252E3D, 0xFFC5D5E8, 0xFF465973, this::showPillStage);
        Button btnCancel = barBtn("✕", 0xFF3A1B20, 0xFFFFB8B2, 0xFF8A3B44, this::stopSelf);

        View[] buttons = {btnLockRef[0], btnSplit, btnFull, btnSyncRef[0], btnSave, btnCast, btnBack, btnCancel};
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, dp(40));
            blp.setMargins(i == 0 ? 0 : dp(5), 0, 0, 0);
            toolbar.addView(buttons[i], blp);
        }

        final FrameLayout.LayoutParams tbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tbLp.bottomMargin = dp(16);
        tbLp.topMargin = dp(16);
        root.addView(toolbar, tbLp);

        // Keep toolbar out of the user's selected region (dock top when box approaches bottom)
        boxView.setOnRegionChangedListener(r -> {
            int wantGravity = (r[1] + r[3] > 0.80f && r[1] > 0.16f)
                    ? (Gravity.TOP | Gravity.CENTER_HORIZONTAL)
                    : (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            if (tbLp.gravity != wantGravity) {
                tbLp.gravity = wantGravity;
                toolbar.setLayoutParams(tbLp);
            }
        });

        selectLp = new WindowManager.LayoutParams(
                realW,
                realH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.TRANSLUCENT);
        selectLp.x = 0;
        selectLp.y = 0;
        selectLp.gravity = Gravity.TOP | Gravity.LEFT;
        if (Build.VERSION.SDK_INT >= 28) {
            selectLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        try {
            wm.addView(root, selectLp);
            selectRoot = root;
            AppLog.log(this, "OVERLAY", "已进入全屏实时框选模式 " + realW + "x" + realH);
        } catch (Throwable t) {
            AppLog.log(this, "OVERLAY", "进入框选模式失败: " + t.getMessage());
            Toast.makeText(this, "框选浮层创建失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }

    private void saveBoxRegion(BoxSelectView boxView, boolean syncPipAspect) {
        float[] r = boxView.getNormalizedRegion();
        StreamingController.setRegion(this, r[0], r[1], r[2], r[3]);
        // v6.0: never double-crop a user-selected region — use CONTAIN (fit) and adapt the window
        StreamingController.setScaleMode(this, StreamingController.SCALE_CONTAIN);
        if (syncPipAspect && !StreamingController.isFullRegion(r[0], r[1], r[2], r[3])) {
            float srcAspect = (r[2] * realW) / Math.max(1f, r[3] * realH);
            if (StreamingController.pipStyle(this) == 1) {
                int[] pr = StreamingController.pipRect(this);
                int[] fitted = StreamingController.pipRectMatchingAspect(pr[0], pr[1], pr[2], pr[3], srcAspect);
                StreamingController.setPipRect(this, fitted[0], fitted[1], fitted[2], fitted[3]);
            }
            AppLog.log(this, "OVERLAY", "已保存框选区域并自适应仪表窗比例: "
                    + StreamingController.regionLabel(this) + String.format(Locale.US, " (%.2f:1)", srcAspect));
        } else {
            AppLog.log(this, "OVERLAY", "已保存框选区域: " + StreamingController.regionLabel(this));
        }
    }

    /** Aspect of the actual instrument casting window (adaptive safe zone / free rect / fullscreen). */
    private float instrumentWindowAspect(int[] pipRect) {
        int style = StreamingController.pipStyle(this);
        if (style == 2) return 1280f / 480f;
        if (style == 1) return Math.max(0.5f, pipRect[2] / (float) Math.max(1, pipRect[3]));
        try {
            ClusterLayoutConfig cfg = Cpv5Transport.get().getLayout();
            ClusterStyle st = ClusterStyleRegistry.get(cfg.getPresetId());
            float[] safe = st.pipSafeRect(cfg);
            if (safe != null && safe.length >= 4 && safe[3] > 0) return safe[2] / safe[3];
        } catch (Throwable ignored) {}
        return 1280f / 480f;
    }

    private void returnToClusterPad(boolean startCastNoLaunch) {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (startCastNoLaunch) i.putExtra(EXTRA_AUTO_CAST_AFTER, true);
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void removeSelector() {
        if (selectRoot != null) {
            try { wm.removeView(selectRoot); } catch (Throwable ignored) {}
            selectRoot = null;
        }
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "屏幕框选悬浮窗", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_crop)
                .setContentTitle("ClusterPad 屏幕框选运行中")
                .setContentText("切到分屏地图后点击「开始框选」即可所见即所得选取区域")
                .setOngoing(true)
                .build();
    }

    // ------------------------------------------------------------ Interactive Free-Form Cutout View
    private static final class BoxSelectView extends View {
        interface OnRegionChanged { void onChanged(float[] normRegion); }

        private static final int MODE_NONE = 0;
        private static final int MODE_MOVE = 1;
        private static final int MODE_TL = 2;
        private static final int MODE_TR = 3;
        private static final int MODE_BL = 4;
        private static final int MODE_BR = 5;
        private static final int MODE_L = 6;
        private static final int MODE_R = 7;
        private static final int MODE_T = 8;
        private static final int MODE_B = 9;
        private static final int MODE_DRAW = 10;

        private final int physW, physH;
        private final float targetAspect;
        private final float density;
        private final RectF box = new RectF();
        private final Paint maskPaint = new Paint();
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] screenLoc = new int[2];

        private float[] pendingInit;
        private boolean lockAspect = false;
        private int dragMode = MODE_NONE;
        private float downX, downY;
        private final RectF startBox = new RectF();
        private OnRegionChanged listener;

        BoxSelectView(Context ctx, float[] initNorm, int physW, int physH, float targetAspect) {
            super(ctx);
            this.physW = Math.max(1, physW);
            this.physH = Math.max(1, physH);
            this.targetAspect = Math.max(0.5f, targetAspect);
            this.density = ctx.getResources().getDisplayMetrics().density;
            this.pendingInit = initNorm == null ? new float[]{0f, 0.09f, 0.68f, 0.72f} : initNorm.clone();
            // If currently full screen, seed with a friendly split-screen box so the handles are immediately visible!
            if (StreamingController.isFullRegion(pendingInit[0], pendingInit[1], pendingInit[2], pendingInit[3])) {
                this.pendingInit = StreamingController.presetRegionForName("split_map");
            }

            maskPaint.setColor(0x92000000);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(Math.max(2f, 2.5f * density));
            borderPaint.setColor(0xFF4DA3FF);
            gridPaint.setStyle(Paint.Style.STROKE);
            gridPaint.setStrokeWidth(Math.max(1f, density));
            gridPaint.setColor(0x66FFFFFF);
            handlePaint.setStyle(Paint.Style.STROKE);
            handlePaint.setStrokeCap(Paint.Cap.ROUND);
            handlePaint.setStrokeWidth(Math.max(4f, 5.5f * density));
            handlePaint.setColor(0xFFFFFFFF);
            labelBgPaint.setColor(0xCC0A1626);
            labelPaint.setColor(0xFFEAF3FF);
            labelPaint.setTextSize(13f * density);
            labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        }

        void setOnRegionChangedListener(OnRegionChanged l) { this.listener = l; }

        void setLockAspect(boolean on) {
            this.lockAspect = on;
            if (on && getWidth() > 0 && getHeight() > 0) {
                enforceAspectAroundCenter();
                invalidate();
                emitChanged();
            }
        }

        void setNormalizedRegion(float[] r) {
            if (r == null || r.length != 4) return;
            if (getWidth() <= 0 || getHeight() <= 0) {
                pendingInit = r.clone();
                return;
            }
            // box is kept in physical screen pixel coordinates (rawX/rawY space)
            float left = r[0] * physW;
            float top = r[1] * physH;
            float right = (r[0] + r[2]) * physW;
            float bottom = (r[1] + r[3]) * physH;
            box.set(left, top, right, bottom);
            clampBox();
            invalidate();
            emitChanged();
        }

        float[] getNormalizedRegion() {
            if (getWidth() <= 0 || getHeight() <= 0) {
                return pendingInit == null ? new float[]{0f, 0f, 1f, 1f} : pendingInit.clone();
            }
            float rx = PixelOps.clampf(box.left / physW, 0f, 0.95f);
            float ry = PixelOps.clampf(box.top / physH, 0f, 0.95f);
            float rw = PixelOps.clampf(box.width() / physW, 0.05f, 1f - rx);
            float rh = PixelOps.clampf(box.height() / physH, 0.05f, 1f - ry);
            return new float[]{rx, ry, rw, rh};
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (pendingInit != null && w > 0 && h > 0) {
                float[] init = pendingInit;
                pendingInit = null;
                setNormalizedRegion(init);
            }
        }

        private void emitChanged() {
            if (listener != null) listener.onChanged(getNormalizedRegion());
        }

        private void clampBox() {
            float vw = Math.max(1f, physW), vh = Math.max(1f, physH);
            float minW = Math.max(80f, physW * 0.08f);
            float minH = Math.max(60f, physH * 0.08f);
            float w = PixelOps.clampf(box.width(), minW, vw);
            float h = PixelOps.clampf(box.height(), minH, vh);
            float l = PixelOps.clampf(box.left, 0f, vw - w);
            float t = PixelOps.clampf(box.top, 0f, vh - h);
            box.set(l, t, l + w, t + h);
        }

        private void enforceAspectAroundCenter() {
            float cx = box.centerX(), cy = box.centerY();
            float vw = Math.max(1f, physW), vh = Math.max(1f, physH);
            float w = box.width();
            float h = w / targetAspect;
            if (h > vh) { h = vh; w = h * targetAspect; }
            if (w > vw) { w = vw; h = w / targetAspect; }
            box.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
            clampBox();
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            int vw = getWidth(), vh = getHeight();
            if (vw <= 0 || vh <= 0) return;
            getLocationOnScreen(screenLoc);
            c.save();
            c.translate(-screenLoc[0], -screenLoc[1]);

            // 4 dim strips around a 100% transparent live window
            c.drawRect(0, 0, physW, box.top, maskPaint);
            c.drawRect(0, box.bottom, physW, physH, maskPaint);
            c.drawRect(0, box.top, box.left, box.bottom, maskPaint);
            c.drawRect(box.right, box.top, physW, box.bottom, maskPaint);

            // Border (inset by stroke/2 so the inner edge is exactly 1px aligned) + thirds grid
            float inset = borderPaint.getStrokeWidth() * 0.5f;
            c.drawRect(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset, borderPaint);
            for (int i = 1; i <= 2; i++) {
                float gx = box.left + box.width() * i / 3f;
                float gy = box.top + box.height() * i / 3f;
                c.drawLine(gx, box.top, gx, box.bottom, gridPaint);
                c.drawLine(box.left, gy, box.right, gy, gridPaint);
            }

            // Bold L-shaped corner handles + edge pills for easy finger dragging on car screens
            float arm = Math.min(26f * density, Math.min(box.width(), box.height()) * 0.25f);
            c.drawLine(box.left, box.top, box.left + arm, box.top, handlePaint);
            c.drawLine(box.left, box.top, box.left, box.top + arm, handlePaint);
            c.drawLine(box.right - arm, box.top, box.right, box.top, handlePaint);
            c.drawLine(box.right, box.top, box.right, box.top + arm, handlePaint);
            c.drawLine(box.left, box.bottom, box.left + arm, box.bottom, handlePaint);
            c.drawLine(box.left, box.bottom - arm, box.left, box.bottom, handlePaint);
            c.drawLine(box.right - arm, box.bottom, box.right, box.bottom, handlePaint);
            c.drawLine(box.right, box.bottom - arm, box.right, box.bottom, handlePaint);

            float pill = Math.min(22f * density, Math.min(box.width(), box.height()) * 0.2f);
            float cx = box.centerX(), cy = box.centerY();
            c.drawLine(cx - pill, box.top, cx + pill, box.top, handlePaint);
            c.drawLine(cx - pill, box.bottom, cx + pill, box.bottom, handlePaint);
            c.drawLine(box.left, cy - pill, box.left, cy + pill, handlePaint);
            c.drawLine(box.right, cy - pill, box.right, cy + pill, handlePaint);

            // Live physical pixel coords + mapped instrument window size pill inside box top
            float[] r = getNormalizedRegion();
            int x0 = Math.round(box.left), y0 = Math.round(box.top);
            int pxW = Math.max(1, Math.round(box.width())), pxH = Math.max(1, Math.round(box.height()));
            float srcAspect = pxW / (float) Math.max(1, pxH);
            int[] mapped = mappedInstrumentSize(pxW, pxH);
            String txt = String.format(Locale.US, "物理 (%d,%d)-(%d,%d)  %d×%d  →  投屏后 %d×%d (%.2f:1)",
                    x0, y0, Math.round(box.right), Math.round(box.bottom), pxW, pxH,
                    mapped[0], mapped[1], srcAspect);
            float tw = labelPaint.measureText(txt);
            float padX = 10f * density, padY = 6f * density;
            float lx = Math.max(8f * density, Math.min(physW - tw - padX * 2 - 8f * density, box.left + 10f * density));
            float ly = box.top + 10f * density;
            if (ly + 28f * density > box.bottom) ly = Math.max(8f * density, box.top - 34f * density);
            RectF badge = new RectF(lx, ly, lx + tw + padX * 2, ly + 22f * density + padY);
            c.drawRoundRect(badge, 8f * density, 8f * density, labelBgPaint);
            c.drawText(txt, lx + padX, ly + 17f * density, labelPaint);
            c.restore();
        }

        /** Instrument window size the selected physical box will map to (1:1, zero double crop). */
        private int[] mappedInstrumentSize(int pxW, int pxH) {
            int style = StreamingController.pipStyle(getContext());
            float aspect = pxW / (float) Math.max(1, pxH);
            if (style == 2) return new int[]{1280, 480};
            if (style == 1) {
                int[] pr = StreamingController.pipRect(getContext());
                return new int[]{pr[2], pr[3]};
            }
            try {
                ClusterLayoutConfig cfg = Cpv5Transport.get().getLayout();
                ClusterStyle st = ClusterStyleRegistry.get(cfg.getPresetId());
                float[] safe = st.pipSafeRect(cfg);
                if (safe != null && safe.length >= 4 && safe[2] > 0 && safe[3] > 0) {
                    float safeAsp = safe[2] / safe[3];
                    if (aspect > safeAsp) return new int[]{Math.round(safe[2]), Math.round(safe[2] / aspect)};
                    return new int[]{Math.round(safe[3] * aspect), Math.round(safe[3])};
                }
            } catch (Throwable ignored) {}
            return new int[]{pxW, pxH};
        }

        private int hitTest(float x, float y) {
            float cr = 36f * density;
            if (near(x, box.left, cr) && near(y, box.top, cr)) return MODE_TL;
            if (near(x, box.right, cr) && near(y, box.top, cr)) return MODE_TR;
            if (near(x, box.left, cr) && near(y, box.bottom, cr)) return MODE_BL;
            if (near(x, box.right, cr) && near(y, box.bottom, cr)) return MODE_BR;
            float er = 26f * density;
            if (y >= box.top && y <= box.bottom) {
                if (near(x, box.left, er)) return MODE_L;
                if (near(x, box.right, er)) return MODE_R;
            }
            if (x >= box.left && x <= box.right) {
                if (near(y, box.top, er)) return MODE_T;
                if (near(y, box.bottom, er)) return MODE_B;
            }
            if (box.contains(x, y)) return MODE_MOVE;
            return MODE_DRAW;
        }

        private static boolean near(float a, float b, float tol) {
            return Math.abs(a - b) <= tol;
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            float x = ev.getRawX(), y = ev.getRawY();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = x;
                    downY = y;
                    startBox.set(box);
                    dragMode = hitTest(x, y);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (dragMode == MODE_NONE) return false;
                    float vw = Math.max(1f, physW), vh = Math.max(1f, physH);
                    float minW = Math.max(80f, physW * 0.08f);
                    float minH = Math.max(60f, physH * 0.08f);
                    float dx = x - downX, dy = y - downY;
                    if (dragMode == MODE_MOVE) {
                        box.set(startBox.left + dx, startBox.top + dy,
                                startBox.right + dx, startBox.bottom + dy);
                        clampBox();
                    } else if (dragMode == MODE_DRAW) {
                        float l = Math.min(downX, x), rr = Math.max(downX, x);
                        float t = Math.min(downY, y), bb = Math.max(downY, y);
                        if (rr - l >= minW && bb - t >= minH) {
                            box.set(l, t, rr, bb);
                            if (lockAspect) enforceAspectAroundCenter();
                            else clampBox();
                        }
                    } else {
                        float l = startBox.left, t = startBox.top, rr = startBox.right, bb = startBox.bottom;
                        if (dragMode == MODE_TL || dragMode == MODE_BL || dragMode == MODE_L)
                            l = PixelOps.clampf(startBox.left + dx, 0f, rr - minW);
                        if (dragMode == MODE_TR || dragMode == MODE_BR || dragMode == MODE_R)
                            rr = PixelOps.clampf(startBox.right + dx, l + minW, vw);
                        if (dragMode == MODE_TL || dragMode == MODE_TR || dragMode == MODE_T)
                            t = PixelOps.clampf(startBox.top + dy, 0f, bb - minH);
                        if (dragMode == MODE_BL || dragMode == MODE_BR || dragMode == MODE_B)
                            bb = PixelOps.clampf(startBox.bottom + dy, t + minH, vh);
                        if (lockAspect) {
                            float w = rr - l;
                            float h = w / targetAspect;
                            if (dragMode == MODE_TL || dragMode == MODE_TR) {
                                t = PixelOps.clampf(bb - h, 0f, bb - minH);
                                w = (bb - t) * targetAspect;
                                if (dragMode == MODE_TL) l = PixelOps.clampf(rr - w, 0f, rr - minW);
                                else rr = PixelOps.clampf(l + w, l + minW, vw);
                            } else if (dragMode == MODE_BL || dragMode == MODE_BR) {
                                bb = PixelOps.clampf(t + h, t + minH, vh);
                                w = (bb - t) * targetAspect;
                                if (dragMode == MODE_BL) l = PixelOps.clampf(rr - w, 0f, rr - minW);
                                else rr = PixelOps.clampf(l + w, l + minW, vw);
                            } else if (dragMode == MODE_L || dragMode == MODE_R) {
                                float cy = (t + bb) / 2f;
                                if (h > vh) { h = vh; w = h * targetAspect; }
                                t = cy - h / 2f; bb = cy + h / 2f;
                                if (dragMode == MODE_L) l = rr - w; else rr = l + w;
                            } else {
                                float nh = bb - t;
                                float nw = nh * targetAspect;
                                float cx = (l + rr) / 2f;
                                if (nw > vw) { nw = vw; nh = nw / targetAspect; }
                                l = cx - nw / 2f; rr = cx + nw / 2f;
                                if (dragMode == MODE_T) t = bb - nh; else bb = t + nh;
                            }
                        }
                        box.set(l, t, rr, bb);
                        clampBox();
                    }
                    invalidate();
                    emitChanged();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragMode = MODE_NONE;
                    emitChanged();
                    return true;
                default:
                    return false;
            }
        }
    }
}
