package com.clusterpad;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ClusterPad v6.0 head-unit shell (~4 focused tabs delegated to Tab*Controller).
 * Left pane: live 1280x480 preview + edit-layout toolbar. Right pane: 4 clean tabs.
 */
public class MainActivity extends Activity {
    static final int REQ_DAY = 2001, REQ_NIGHT = 2002, REQ_SINGLE = 2003,
            REQ_ICON_ECO = 2004, REQ_ICON_STD = 2005, REQ_ICON_SPT = 2006,
            REQ_NOMCAR_DIR = 2007, REQ_NOMCAR_ZIP = 2008,
            REQ_BACKUP = 2010, REQ_MEDIAPROJ = 2011, REQ_LOCAL_PKG = 2012;

    private static volatile MainActivity activeInstance;
    public static void notifyExternalConfigChanged() {
        final MainActivity a = activeInstance;
        if (a != null) a.runOnUiThread(a::reloadFromExternalChange);
    }

    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService io = Executors.newSingleThreadExecutor();
    SharedPreferences sp;
    boolean loadingUi = false;

    ClusterPreviewView preview;
    private TextView tvConnPill, tvStatusBar, tvStyleName, tvEditInfo;
    private Button btnEditToggle, btnOemToggle;
    private LinearLayout editBar, themeSeg;
    private final Button[] tabButtons = new Button[4];
    private final ScrollView[] tabScrolls = new ScrollView[4];
    private int currentTab = 0;
    private boolean editMode = false;
    private boolean pendingCastNoLaunch = false;
    private boolean updateCheckedThisLaunch = false;
    private Protocol.Sender sender;

    TabLiveController liveTab;
    TabVisualController visualTab;
    TabFlashController flashTab;
    TabConsoleController consoleTab;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            updateConnPill();
            refreshLeftToolbar();
            if (currentTab == 0 && liveTab != null) liveTab.refresh();
            else if (currentTab == 1 && visualTab != null) visualTab.refresh();
            else if (currentTab == 3 && consoleTab != null) consoleTab.refresh();
            ui.postDelayed(this, 2000);
        }
    };

    private final ClusterStateStore.Listener stateListener = what -> ui.post(this::reloadFromExternalChange);

    private final UpgradeService.Listener upgradeListener = new UpgradeService.Listener() {
        @Override public void onServiceProgress(int percent, String msg) {
            ui.post(() -> { if (flashTab != null) flashTab.onUpgradeProgress(percent, msg); });
        }
        @Override public void onServiceDone(boolean ok, String msg) {
            ui.post(() -> { if (flashTab != null) flashTab.onUpgradeDone(ok, msg); });
        }
    };

    private final UpgradeService.StageListener upgradeStageListener = (stage, percent, elapsedMs, detail) ->
            ui.post(() -> { if (flashTab != null) flashTab.onStage(stage, percent, elapsedMs, detail); });

    // ------------------------------------------------------------ lifecycle
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        activeInstance = this;
        enterImmersiveMode();
        sp = getSharedPreferences(ThemeState.PREFS, MODE_PRIVATE);
        ThemeState.migrateThemeMode(this);
        loadingUi = true;
        buildUi();
        loadingUi = false;
        ensureStoragePermission();
        ClusterBridgeService.ensureRunning(this);
        PermissionAutoGrant.ensure(this);
        loadStateFromDisk();
        startPhoneStudioAsync(false);
        if (!AppConfig.isDisclaimerAccepted(this)) {
            ui.post(this::showFirstLaunchDisclaimer);
        } else if (AppConfig.isAutoCheckEnabled(this) && !updateCheckedThisLaunch) {
            updateCheckedThisLaunch = true;
            checkForUpdates(true);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        activeInstance = this;
        ThemeState.migrateThemeMode(this);
        bindSender();
        Cpv5Transport.get().start(this);
        ClusterStateStore.get().init(this);
        ClusterStateStore.get().addListener(stateListener);
        Cpv5Transport.get().setFrameListener(() -> runOnUiThread(() -> { if (preview != null) preview.invalidate(); }));
        UpgradeService.setListener(upgradeListener);
        UpgradeService.setStageListener(upgradeStageListener);
        StreamingController.reloadOptions(this);
        refreshAll();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    @Override protected void onStop() {
        ui.removeCallbacks(ticker);
        UpgradeService.setListener(null);
        UpgradeService.setStageListener(null);
        ClusterStateStore.get().removeListener(stateListener);
        super.onStop();
    }

    @Override protected void onDestroy() {
        Cpv5Transport.get().setFrameListener(null);
        if (activeInstance == this) activeInstance = null;
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        consumeAutoCastIntent(getIntent());
        UsageStats.reportAsync(this);
        if (flashTab != null) flashTab.refreshBackupStatus();
        refreshAll();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersiveMode();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        consumeAutoCastIntent(intent);
    }

    private void consumeAutoCastIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(RegionOverlayService.EXTRA_AUTO_CAST_AFTER, false)) return;
        intent.removeExtra(RegionOverlayService.EXTRA_AUTO_CAST_AFTER);
        if (UpgradeService.isRunning()) { toast("正在刷写固件，暂不可投屏"); return; }
        String fwErr = StreamingController.checkFirmwareSafety();
        if (fwErr != null) { toast(fwErr); setStatus(fwErr); return; }
        pendingCastNoLaunch = true;
        ui.post(this::requestMediaProjectionCast);
    }

    private void requestMediaProjectionCast() {
        try {
            android.media.projection.MediaProjectionManager mpm =
                    (android.media.projection.MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIAPROJ);
            setStatus("请授权系统录屏（原生分辨率采集 + 单次高质量缩放）…");
        } catch (Throwable t) {
            toast("系统录屏不可用，回退 ADB 截图");
            StreamingController.startAdb(this, (fps, sent, dropped, note) ->
                    ui.post(() -> { if (liveTab != null) liveTab.onMirrorStats(fps, sent, dropped, note); }));
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_MEDIAPROJ) return;
        boolean noLaunch = pendingCastNoLaunch;
        pendingCastNoLaunch = false;
        if (resultCode == RESULT_OK && data != null) {
            boolean hasCrop = StreamingController.hasCustomRegion(this);
            boolean shouldLaunch = !noLaunch && !hasCrop && !StreamingController.targetAppPackage(this).isEmpty();
            StreamingController.startMediaProjection(this, resultCode, data, shouldLaunch,
                    (fps, sent, dropped, note) -> ui.post(() -> {
                        if (liveTab != null) liveTab.onMirrorStats(fps, sent, dropped, note);
                    }));
            setStatus("已启动高速录屏" + (hasCrop ? "（局部高清裁剪：" + StreamingController.regionLabel(this) + "）" : "（1280×720）"));
            if (noLaunch || hasCrop) {
                ui.postDelayed(() -> { try { moveTaskToBack(true); } catch (Throwable ignored) {} }, 180L);
            }
        } else {
            toast("已取消系统录屏授权（可再点「开启投屏」）");
        }
        if (liveTab != null) liveTab.refresh();
    }

    private void enterImmersiveMode() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN);
        } catch (Throwable ignored) {}
    }

    private void ensureStoragePermission() {
        try {
            List<String> need = new ArrayList<>();
            if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                need.add(android.Manifest.permission.READ_EXTERNAL_STORAGE);
            }
            if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                need.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
            if (!need.isEmpty()) {
                requestPermissions(need.toArray(new String[0]), 3001);
            }
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------ UI shell
    private void buildUi() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(UiTokens.BG_CANVAS);
        root.setPadding(UiTokens.dp(this, 10), UiTokens.dp(this, 10), UiTokens.dp(this, 10), UiTokens.dp(this, 10));

        // ---- Left pane (58%): live preview stage + toolbar ----
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(UiTokens.rr(UiTokens.SURFACE_1, 18f, UiTokens.BORDER, 1f, this));
        left.setPadding(UiTokens.dp(this, 12), UiTokens.dp(this, 10), UiTokens.dp(this, 12), UiTokens.dp(this, 10));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f);
        leftLp.setMargins(0, 0, UiTokens.dp(this, 6), 0);
        root.addView(left, leftLp);

        LinearLayout head = UiComponents.row(this);
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.addView(UiComponents.tv(this, "ClusterPad", 20f, UiTokens.TEXT_PRIMARY, true));
        tvStyleName = UiComponents.tv(this, "v" + AppConfig.APP_VERSION + " · 实时渲染引擎", 11.5f, UiTokens.TEXT_MUTED, false);
        brand.addView(tvStyleName);
        head.addView(brand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvConnPill = UiComponents.tv(this, "● 等待仪表连入", 12f, 0xFFFFC069, true);
        tvConnPill.setPadding(UiTokens.dp(this, 10), UiTokens.dp(this, 5), UiTokens.dp(this, 10), UiTokens.dp(this, 5));
        tvConnPill.setBackground(UiTokens.rr(UiTokens.WARN_BG, 12f, 0xFF7A5622, 1f, this));
        head.addView(tvConnPill);
        Button btnAbout = UiComponents.chip(this, "ℹ 免责/帮助", this::showAboutHelpDialog);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTokens.dp(this, 36));
        abLp.setMargins(UiTokens.dp(this, 6), 0, 0, 0);
        head.addView(btnAbout, abLp);
        Button btnAdv = UiComponents.chip(this, "⚙ 高级", this::showAdvancedDialog);
        LinearLayout.LayoutParams advLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiTokens.dp(this, 36));
        advLp.setMargins(UiTokens.dp(this, 6), 0, 0, 0);
        head.addView(btnAdv, advLp);
        UiComponents.addGap(left, head, 8);

        // Live preview stage
        preview = new ClusterPreviewView(this);
        preview.setBackground(UiTokens.rr(0xFF04080F, 14f, 0xFF1F324D, 1f, this));
        preview.setV5LiveMode(true);
        preview.setV5EditListener(new ClusterPreviewView.V5EditListener() {
            @Override public void onV5WidgetSelected(ClusterWidgetId id) {
                updateEditInfo();
                setStatus(id != null ? ("已选中「" + id.label + "」，拖动移动 / 右下橙点缩放") : "编辑模式：点选任意控件调整");
            }
            @Override public void onV5LayoutChanged(ClusterLayoutConfig cfg) {
                updateEditInfo();
                preview.invalidate();
            }
        });
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        pvLp.setMargins(0, 0, 0, UiTokens.dp(this, 8));
        left.addView(preview, pvLp);

        // Day/Night segmented
        themeSeg = UiComponents.segmented(this, new String[]{"跟随车机", "白天", "夜间"}, 0, idx -> {
            String m = idx == 1 ? ThemeState.THEME_MODE_DAY : (idx == 2 ? ThemeState.THEME_MODE_NIGHT : ThemeState.THEME_MODE_AUTO);
            ClusterStateStore.get().setThemeMode(this, m);
            refreshAll();
            setStatus("主题模式：" + (idx == 1 ? "白天" : (idx == 2 ? "夜间" : "跟随车机")));
        });
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.setMargins(0, 0, 0, UiTokens.dp(this, 6));
        left.addView(themeSeg, segLp);

        // Toolbar: edit / day-night / subpage / OEM toggle
        LinearLayout toolbar = UiComponents.row(this);
        btnEditToggle = UiComponents.chip(this, "✏ 编辑布局", this::toggleEditMode);
        Button btnDayNight = UiComponents.chip(this, "☀/☾ 昼夜", () -> {
            boolean nextNight = !currentEffectiveNight();
            ClusterStateStore.get().setThemeMode(this, nextNight ? ThemeState.THEME_MODE_NIGHT : ThemeState.THEME_MODE_DAY);
            refreshAll();
            setStatus(nextNight ? "已切换夜景配色" : "已切换昼景配色");
        });
        Button btnSub = UiComponents.chip(this, "🔁 切副卡", () -> {
            Cpv5Transport.get().cycleInfoCardPage();
            preview.invalidate();
            setStatus("已切换信息副卡（行程 / 胎压温度 / 三电 / 导航音乐）");
        });
        btnOemToggle = UiComponents.chip(this, "切回原厂屏", () -> {
            boolean next = !Cpv5Transport.get().isDisplayEnabled();
            ClusterStateStore.get().setDisplayEnabled(this, next);
            updateConnPill();
            refreshLeftToolbar();
            setStatus(next ? "已开启 v5.0 实时仪表显示" : "已一键切回原厂仪表显示");
        });
        UiComponents.addRow(toolbar, btnEditToggle, 1f);
        UiComponents.addRow(toolbar, btnDayNight, 1f);
        UiComponents.addRow(toolbar, btnSub, 1f);
        UiComponents.addRow(toolbar, btnOemToggle, 1f);
        UiComponents.addGap(left, toolbar, 6);

        // Edit-mode floating bar
        editBar = UiComponents.row(this);
        editBar.setBackground(UiTokens.rr(UiTokens.SURFACE_2, 12f, UiTokens.ACCENT, 1f, this));
        editBar.setPadding(UiTokens.dp(this, 8), UiTokens.dp(this, 4), UiTokens.dp(this, 8), UiTokens.dp(this, 4));
        tvEditInfo = UiComponents.tv(this, "编辑模式：点选控件后拖动移动", 12f, UiTokens.TEXT_SECONDARY, false);
        tvEditInfo.setSingleLine(true);
        editBar.addView(tvEditInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        editBar.addView(UiComponents.chip(this, "显隐", () -> editSelected(0)));
        editBar.addView(UiComponents.chip(this, "放大", () -> editSelected(1)));
        editBar.addView(UiComponents.chip(this, "缩小", () -> editSelected(2)));
        editBar.addView(UiComponents.chip(this, "重置", () -> editSelected(3)));
        editBar.setVisibility(View.GONE);
        UiComponents.addGap(left, editBar, 6);

        tvStatusBar = UiComponents.tv(this, "就绪 · ClusterPad v" + AppConfig.APP_VERSION + " 渲染引擎运行中", 12.5f, 0xFFB8D4F4, false);
        tvStatusBar.setSingleLine(true);
        tvStatusBar.setPadding(UiTokens.dp(this, 10), UiTokens.dp(this, 6), UiTokens.dp(this, 10), UiTokens.dp(this, 6));
        tvStatusBar.setBackground(UiTokens.rr(0xFF080F1B, 10f, 0xFF17263A, 1f, this));
        left.addView(tvStatusBar);

        // ---- Right pane (42%): 4 clean tabs ----
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackground(UiTokens.rr(UiTokens.SURFACE_1, 18f, UiTokens.BORDER, 1f, this));
        right.setPadding(UiTokens.dp(this, 12), UiTokens.dp(this, 12), UiTokens.dp(this, 12), UiTokens.dp(this, 12));
        root.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));

        LinearLayout tabBar = UiComponents.row(this);
        tabBar.setBackground(UiTokens.rr(0xFF070D18, 13f, UiTokens.BORDER, 1f, this));
        tabBar.setPadding(UiTokens.dp(this, 4), UiTokens.dp(this, 4), UiTokens.dp(this, 4), UiTokens.dp(this, 4));
        String[] tabNames = {"① 仪表与投屏", "② 壁纸与车模", "③ 固件刷写", "④ 手机控台"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = UiComponents.btn(this, tabNames[i], false, false, () -> switchTab(idx));
            b.setTextSize(12.5f);
            b.setMinHeight(UiTokens.dp(this, 40));
            b.setPadding(UiTokens.dp(this, 4), UiTokens.dp(this, 4), UiTokens.dp(this, 4), UiTokens.dp(this, 4));
            tabButtons[i] = b;
            UiComponents.addRow(tabBar, b, 1f);
        }
        UiComponents.addGap(right, tabBar, 10);

        liveTab = new TabLiveController(this);
        visualTab = new TabVisualController(this);
        flashTab = new TabFlashController(this);
        consoleTab = new TabConsoleController(this);
        View[] panels = { liveTab.build(), visualTab.build(), flashTab.build(), consoleTab.build() };
        for (int i = 0; i < 4; i++) {
            ScrollView sv = new ScrollView(this);
            sv.setFillViewport(true);
            sv.setVerticalScrollBarEnabled(true);
            sv.setScrollbarFadingEnabled(false);
            sv.addView(panels[i], new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            tabScrolls[i] = sv;
            sv.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            right.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        switchTab(0);
        setContentView(root);
    }

    void switchTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 4; i++) {
            if (tabScrolls[i] != null) tabScrolls[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            if (tabButtons[i] != null) {
                boolean active = i == idx;
                tabButtons[i].setTextColor(active ? 0xFFFFFFFF : UiTokens.TEXT_MUTED);
                tabButtons[i].setBackground(active
                        ? UiTokens.rr(0xFF1D4ED8, 10f, UiTokens.ACCENT, 1f, this)
                        : UiTokens.rr(0x00000000, 10f, 0, 0, this));
            }
        }
        if (idx == 0 && liveTab != null) liveTab.refresh();
        else if (idx == 1 && visualTab != null) visualTab.refresh();
        else if (idx == 2 && flashTab != null) { flashTab.refreshBaseMode(); flashTab.refreshBackupStatus(); flashTab.refreshVehicleInfoUi(); }
        else if (idx == 3 && consoleTab != null) consoleTab.refresh();
    }

    private void toggleEditMode() {
        editMode = !editMode;
        preview.setV5EditMode(editMode);
        editBar.setVisibility(editMode ? View.VISIBLE : View.GONE);
        btnEditToggle.setText(editMode ? "✓ 完成编辑" : "✏ 编辑布局");
        UiComponents.styleToggle(btnEditToggle, editMode);
        if (editMode) {
            preview.setV5Selected(ClusterWidgetId.SPEED_CLUSTER);
            updateEditInfo();
            setStatus("编辑模式：点选任意控件拖动位置，拖右下橙点缩放");
        } else {
            setStatus("已保存布局并退出编辑模式");
        }
        preview.invalidate();
    }

    private void updateEditInfo() {
        if (tvEditInfo == null) return;
        ClusterWidgetId sel = preview != null ? preview.getV5Selected() : null;
        if (sel == null) {
            tvEditInfo.setText("编辑模式：点选控件后拖动移动");
            return;
        }
        WidgetRect r = Cpv5Transport.get().getLayout().get(sel);
        if (r == null) { tvEditInfo.setText(sel.label); return; }
        tvEditInfo.setText(String.format(Locale.US, "%s · %d,%d %d×%d · %.2fx · %s",
                sel.label, r.x, r.y, r.w, r.h, r.scale, r.visible ? "显示" : "隐藏"));
    }

    private void editSelected(int action) {
        ClusterWidgetId sel = preview.getV5Selected();
        if (sel == null) { toast("请先点选一个控件"); return; }
        ClusterLayoutConfig cfg = Cpv5Transport.get().getLayout();
        WidgetRect r = cfg.get(sel);
        if (r == null) return;
        ClusterLayoutConfig next = cfg.copy();
        if (action == 0) next.set(sel, r.withVisible(!r.visible));
        else if (action == 1) next.set(sel, r.withScale(r.scale + 0.1f, sel));
        else if (action == 2) next.set(sel, r.withScale(r.scale - 0.1f, sel));
        else {
            WidgetRect def = ClusterLayoutConfig.forPreset(cfg.getPresetId()).get(sel);
            if (def != null) next.set(sel, def);
        }
        Cpv5Transport.get().setLayout(next);
        preview.setV5Selected(sel);
        updateEditInfo();
        preview.invalidate();
    }

    // ------------------------------------------------------------ host helpers for controllers
    void setStatus(String msg) {
        AppLog.log(this, "UI", msg);
        if (tvStatusBar != null) tvStatusBar.setText(msg);
    }

    void toast(String msg) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    void copyText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
        } catch (Throwable ignored) {}
    }

    boolean currentEffectiveNight() {
        ClusterSceneState sc = Cpv5Transport.get().getScene();
        if (sc != null && sc.forceTheme) return sc.forcedNight;
        return ThemeState.isNight(this);
    }

    void selectStyle(String id) {
        if (!ClusterStyleRegistry.exists(id)) { toast("未知风格"); return; }
        ClusterStateStore.get().setActiveStyle(this, id);
        ClusterStyle st = ClusterStyleRegistry.get(id);
        preview.invalidate();
        if (liveTab != null) liveTab.refresh();
        setStatus("已切换风格：" + st.displayName() + "（实时生效）");
    }

    void adjustLyricOffset(int deltaMs) {
        int nv = Math.max(-10000, Math.min(10000, ClusterStateStore.get().lyricOffsetMs(this) + deltaMs));
        ClusterStateStore.get().setLyricOffsetMs(this, nv);
        if (liveTab != null) liveTab.refresh();
        setStatus("歌词时间偏移：" + (nv >= 0 ? "+" : "") + (nv / 1000f) + "s");
    }

    void toggleCast() {
        if (UpgradeService.isRunning()) { toast("正在刷写固件，请等待刷写完成后再开启投屏"); return; }
        if (StreamingController.isRunning()) {
            StreamingController.stop(this);
            if (liveTab != null) liveTab.onMirrorStats(0, 0, 0, "已停止");
            setStatus("已停止投屏");
            return;
        }
        String fwErr = StreamingController.checkFirmwareSafety();
        if (fwErr != null) { toast(fwErr); setStatus(fwErr); return; }
        String eng = StreamingController.castEngine(this);
        boolean hasCrop = StreamingController.hasCustomRegion(this);
        String targetPkg = StreamingController.targetAppPackage(this);
        boolean preferMp = StreamingController.ENGINE_MEDIAPROJ.equals(eng)
                || StreamingController.ENGINE_AUTO.equals(eng);
        if (preferMp) {
            pendingCastNoLaunch = hasCrop || targetPkg.isEmpty();
            requestMediaProjectionCast();
        } else {
            StreamingController.startAdb(this, (fps, sent, dropped, note) -> ui.post(() -> {
                if (liveTab != null) liveTab.onMirrorStats(fps, sent, dropped, note);
            }));
            setStatus("正在启动投屏（" + StreamingController.engineLabel(eng) + "）…");
        }
    }

    private void updateConnPill() {
        if (tvConnPill == null) return;
        Cpv5Transport v5 = Cpv5Transport.get();
        Cpv5Transport.ConnState st = v5.getConnState();
        tvConnPill.setText("● " + v5.connStateLabel() + (v5.isDisplayEnabled() && st == Cpv5Transport.ConnState.STREAMING
                ? (" · " + v5.getScene().liveFps + "fps") : ""));
        if (st == Cpv5Transport.ConnState.STREAMING) {
            tvConnPill.setTextColor(0xFF6FF0A0);
            tvConnPill.setBackground(UiTokens.rr(UiTokens.SUCCESS_BG, 12f, 0xFF2B7A58, 1f, this));
        } else if (st == Cpv5Transport.ConnState.OEM_PAUSED || st == Cpv5Transport.ConnState.PARTIAL_CTRL) {
            tvConnPill.setTextColor(0xFF7DD3FC);
            tvConnPill.setBackground(UiTokens.rr(0xFF0E2238, 12f, 0xFF2B6CB0, 1f, this));
        } else if (st == Cpv5Transport.ConnState.LEGACY_V4 || st == Cpv5Transport.ConnState.FLASHING) {
            tvConnPill.setTextColor(0xFFFFB4AE);
            tvConnPill.setBackground(UiTokens.rr(UiTokens.DANGER_BG, 12f, 0xFF8A3B44, 1f, this));
        } else {
            tvConnPill.setTextColor(0xFFFFC069);
            tvConnPill.setBackground(UiTokens.rr(UiTokens.WARN_BG, 12f, 0xFF7A5622, 1f, this));
        }
    }

    private void refreshLeftToolbar() {
        if (tvStyleName != null) {
            ClusterStyle st = ClusterStyleRegistry.get(Cpv5Transport.get().getLayout().getPresetId());
            tvStyleName.setText("v" + AppConfig.APP_VERSION + " · " + st.displayName() + " · 实时渲染引擎");
        }
        if (btnOemToggle != null) {
            boolean on = Cpv5Transport.get().isDisplayEnabled();
            btnOemToggle.setText(on ? "切回原厂屏" : "切回 v5 仪表");
            UiComponents.styleToggle(btnOemToggle, on);
        }
        if (themeSeg != null) {
            String m = ClusterStateStore.get().themeMode(this);
            int idx = ThemeState.THEME_MODE_DAY.equals(m) ? 1 : (ThemeState.THEME_MODE_NIGHT.equals(m) ? 2 : 0);
            UiComponents.setSegmented(themeSeg, idx);
        }
    }

    private void refreshAll() {
        updateConnPill();
        refreshLeftToolbar();
        if (preview != null) preview.invalidate();
        if (liveTab != null) liveTab.refresh();
        if (visualTab != null) visualTab.refresh();
        if (flashTab != null) flashTab.refreshBaseMode();
        if (consoleTab != null) consoleTab.refresh();
    }

    private void reloadFromExternalChange() {
        if (isFinishing()) return;
        StreamingController.reloadOptions(this);
        refreshAll();
    }

    // ------------------------------------------------------------ dialogs & pickers (host)
    private void bindSender() {
        if (sender != null) sender.setListener(null);
        sender = Protocol.fromPrefs(this);
        sender.setListener((connected, endpoint) -> ui.post(this::updateConnPill));
        updateConnPill();
    }

    private void sendDate(String text) {
        if (sender == null) return;
        if (Cpv5Transport.get().isCtrlConnected() || Cpv5Transport.get().isVidConnected()) return;
        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(this));
        List<byte[]> f = new ArrayList<>(3);
        f.add(Protocol.setColor(Protocol.ID_DATE, p.date));
        f.add(Protocol.setText(Protocol.ID_DATE, text));
        f.add(Protocol.setVisible(Protocol.ID_DATE, true));
        sender.sendAllForce(f);
    }

    private void showFirstLaunchDisclaimer() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 12), UiTokens.dp(this, 16), UiTokens.dp(this, 6));
        ScrollView sv = new ScrollView(this);
        TextView txt = UiComponents.tv(this, AppConfig.DISCLAIMER_TEXT, 13f, 0xFFE6F0FF, false);
        txt.setLineSpacing(0, 1.32f);
        sv.addView(txt);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTokens.dp(this, 220)));
        CheckBox cb = UiComponents.check(this, "我已阅读并同意以上免责声明，仅限个人学习研究且自行承担一切风险", false, null);
        UiComponents.addGap(box, cb, 6);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(AppConfig.DISCLAIMER_TITLE)
                .setView(box)
                .setCancelable(false)
                .setPositiveButton("同意并进入", null)
                .setNegativeButton("退出", (d, w) -> finish())
                .create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!cb.isChecked()) { toast("请先勾选同意免责声明"); return; }
            AppConfig.setDisclaimerAccepted(this, true);
            dlg.dismiss();
            if (AppConfig.isAutoCheckEnabled(this) && !updateCheckedThisLaunch) {
                updateCheckedThisLaunch = true;
                checkForUpdates(true);
            }
        });
    }

    void showAboutHelpDialog() {
        ScrollView sv = new ScrollView(this);
        TextView txt = UiComponents.tv(this, "ClusterPad v" + AppConfig.APP_VERSION + "（内置固件 v" + AppConfig.BUNDLED_FW_VERSION + "）\n"
                + "更新仓库：" + AppConfig.githubRepo(this) + "\n\n"
                + "【免责声明】\n" + AppConfig.DISCLAIMER_TEXT + "\n\n"
                + "【" + AppConfig.USB_ROLLBACK_TITLE + "】\n" + AppConfig.USB_ROLLBACK_GUIDE,
                12f, 0xFFE6F0FF, false);
        txt.setLineSpacing(0, 1.3f);
        txt.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 12), UiTokens.dp(this, 16), UiTokens.dp(this, 12));
        sv.addView(txt);
        new AlertDialog.Builder(this)
                .setTitle("关于 · 免责声明 · 帮助")
                .setView(sv)
                .setPositiveButton("知道了", null)
                .setNeutralButton("检查更新", (d, w) -> checkForUpdates(false))
                .show();
    }

    void showUsbRollbackDialog() {
        ScrollView sv = new ScrollView(this);
        TextView txt = UiComponents.tv(this, AppConfig.USB_ROLLBACK_GUIDE, 13f, 0xFFE6F0FF, false);
        txt.setLineSpacing(0, 1.32f);
        txt.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 12), UiTokens.dp(this, 16), UiTokens.dp(this, 12));
        sv.addView(txt);
        new AlertDialog.Builder(this).setTitle(AppConfig.USB_ROLLBACK_TITLE).setView(sv)
                .setPositiveButton("知道了", null).show();
    }

    void showTextScrollDialog(String title, String body) {
        ScrollView sv = new ScrollView(this);
        TextView tvBody = UiComponents.tv(this, body, 12f, 0xFFDCE9F8, false);
        tvBody.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 12), UiTokens.dp(this, 16), UiTokens.dp(this, 12));
        tvBody.setTextIsSelectable(true);
        sv.addView(tvBody);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(title).setView(sv)
                .setPositiveButton("关闭", null)
                .setNeutralButton("复制", (d, w) -> copyText(title, body))
                .show();
        try { dlg.getWindow().setBackgroundDrawable(UiTokens.rr(UiTokens.SURFACE_2, 16f, 0xFF335C8F, 1f, this)); } catch (Throwable ignored) {}
    }

    void showAppPickerDialog() {
        toast("正在读取车机已安装 App…");
        io.execute(() -> {
            List<String[]> items = queryLaunchableApps(this);
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                String[] labels = new String[items.size() + 1];
                labels[0] = "不自动跳转（直接投当前车机屏幕）";
                for (int i = 0; i < items.size(); i++) labels[i + 1] = items.get(i)[1] + "  (" + items.get(i)[0] + ")";
                new AlertDialog.Builder(this)
                        .setTitle("选择要投屏到仪表的车机 App")
                        .setItems(labels, (d, which) -> {
                            if (which == 0) {
                                StreamingController.setTargetApp(this, "", "当前车机屏幕");
                                setStatus("投屏目标：当前车机屏幕");
                            } else {
                                String[] chosen = items.get(which - 1);
                                StreamingController.setTargetApp(this, chosen[0], chosen[1]);
                                setStatus("投屏目标已选：" + chosen[1]);
                                if (StreamingController.isRunning()) {
                                    io.execute(() -> StreamingController.launchTargetAppIfSelected(this));
                                }
                            }
                            if (liveTab != null) liveTab.refresh();
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    public static List<String[]> queryLaunchableApps(Context ctx) {
        List<String[]> out = new ArrayList<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN, null);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<android.content.pm.ResolveInfo> list = pm.queryIntentActivities(main, 0);
            String selfPkg = ctx.getPackageName();
            java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<>();
            for (android.content.pm.ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(selfPkg) || map.containsKey(pkg)) continue;
                CharSequence lbl = ri.loadLabel(pm);
                String name = (lbl == null || lbl.toString().trim().isEmpty()) ? pkg : lbl.toString().trim();
                map.put(pkg, name);
            }
            for (java.util.Map.Entry<String, String> e : map.entrySet()) out.add(new String[]{e.getKey(), e.getValue()});
            java.util.Collections.sort(out, (a, b) -> {
                int pa = appPriority(a[0]), pb = appPriority(b[0]);
                if (pa != pb) return Integer.compare(pa, pb);
                return a[1].compareToIgnoreCase(b[1]);
            });
        } catch (Throwable ignored) {}
        return out;
    }

    private static int appPriority(String pkg) {
        String p = pkg == null ? "" : pkg.toLowerCase(Locale.ROOT);
        if (p.contains("amap") || p.contains("autonavi") || p.contains("baidu.navi") || p.contains("psmap")) return 0;
        if (p.contains("music") || p.contains("netease") || p.contains("qqmusic") || p.contains("kugou") || p.contains("kuwo")) return 1;
        if (p.contains("video") || p.contains("bili") || p.contains("douyin") || p.contains("youku") || p.contains("iqiyi")) return 2;
        return 3;
    }

    void showCastEnginePicker() {
        String cur = StreamingController.castEngine(this);
        int checked = 0;
        for (int i = 0; i < StreamingController.ENGINES.length; i++) {
            if (StreamingController.ENGINES[i].equals(cur)) { checked = i; break; }
        }
        String[] labels = {
                "自动优选（有裁剪/当前屏幕→高速录屏，其余后台优先）",
                "高德离屏(后台)：直连 AutoSimilarWidgetService（需高德已运行）",
                "虚拟副屏(后台)：实验 VirtualDisplay（部分车机ROM不支持）",
                "录屏高速(推荐分屏)：MediaProjection 原生分辨率裁剪",
                "ADB 截图(兜底)：优化版 screencap（无需录屏弹窗）"
        };
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("选择投屏引擎模式")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    StreamingController.setCastEngine(this, StreamingController.ENGINES[which]);
                    if (liveTab != null) liveTab.refresh();
                    d.dismiss();
                    toast("已选择：" + StreamingController.ENGINE_LABELS[which]);
                })
                .setNegativeButton("取消", null)
                .show();
        try { dlg.getWindow().setBackgroundDrawable(UiTokens.rr(UiTokens.SURFACE_2, 16f, 0xFF335C8F, 1f, this)); } catch (Throwable ignored) {}
    }

    void showCropRegionMenu() {
        String[] opts = {
                "📐 去桌面/分屏地图实时框选（推荐 · 悬浮拖框）",
                "LingOS 分屏地图（去顶栏/底栏/右侧卡）",
                "⏱ 退回桌面 4 秒后自动截图框选（无悬浮窗兜底）",
                "整屏画面",
                "车机左侧主窗（左 67% 全高）",
                "车机右侧卡片区（右 33% 全高）"
        };
        new AlertDialog.Builder(this)
                .setTitle("选择截屏投屏区域")
                .setItems(opts, (d, which) -> {
                    if (which == 0) startDesktopRegionPicker();
                    else if (which == 1) setRegionPreset("split_map", "已设为 LingOS 分屏地图区");
                    else if (which == 2) startDelayedDesktopCrop();
                    else if (which == 3) { StreamingController.resetRegion(this); refreshRegion(); toast("已设为整屏画面"); }
                    else if (which == 4) setRegionPreset("left67", "已设为左侧地图主窗 (67%)");
                    else setRegionPreset("right33", "已设为右侧卡片区 (33%)");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void setRegionPreset(String name, String msg) {
        float[] pr = StreamingController.presetRegionForName(name);
        StreamingController.setRegion(this, pr[0], pr[1], pr[2], pr[3]);
        refreshRegion();
        toast(msg);
    }

    private void refreshRegion() {
        if (liveTab != null) liveTab.refresh();
    }

    void startDesktopRegionPicker() {
        if (RegionOverlayService.canDraw(this)) {
            RegionOverlayService.start(this, false);
            toast("已开启悬浮框选胶囊：切到地图后点「📐 开始框选」");
            moveTaskToBack(true);
            return;
        }
        toast("正在检查/申请悬浮窗权限…");
        io.execute(() -> {
            try { LocalAdb.shell(this, "appops set com.clusterpad SYSTEM_ALERT_WINDOW allow 2>/dev/null"); } catch (Throwable ignored) {}
            boolean ok = RegionOverlayService.canDraw(this);
            ui.post(() -> {
                if (ok) {
                    RegionOverlayService.start(this, false);
                    toast("已自动开启悬浮框选：切到地图后点「📐 开始框选」");
                    moveTaskToBack(true);
                } else {
                    new AlertDialog.Builder(this)
                            .setTitle("需要悬浮窗权限（或使用延时截图）")
                            .setMessage("要回到桌面/地图上直接拖框选区域，需要「悬浮窗」权限（也可点 Tab ① 顶部「一键开启」通过本地 ADB 自动授权）。\n\n如果不想授权，也可以点「延时4秒截图」：App 会先退回桌面，4 秒后自动抓图再回来让你裁剪。")
                            .setPositiveButton("延时4秒截图框选", (d, w) -> startDelayedDesktopCrop())
                            .setNeutralButton("去授权悬浮窗", (d, w) -> {
                                try {
                                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:" + getPackageName())));
                                } catch (Throwable t) { toast("系统屏蔽了悬浮窗设置页，请改用「延时4秒截图」或「一键开启」"); }
                            })
                            .setNegativeButton("取消", null)
                            .show();
                }
            });
        });
    }

    private void startDelayedDesktopCrop() {
        toast("4 秒后抓取屏幕：请现在保持在桌面/分屏地图页面！");
        moveTaskToBack(true);
        io.execute(() -> {
            try { Thread.sleep(4000L); } catch (InterruptedException ignored) {}
            final Bitmap shot = StreamingController.grabScreenshot(this);
            ui.post(() -> {
                try {
                    Intent i = new Intent(this, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(i);
                } catch (Throwable ignored) {}
                if (shot == null) { toast("延时截图失败: " + LocalAdb.getLastDetail()); return; }
                openCropDialogWithShot(shot);
            });
        });
    }

    private void openCropDialogWithShot(final Bitmap shot) {
        final int sw = Math.max(1, shot.getWidth()), sh = Math.max(1, shot.getHeight());
        final int[] pr = StreamingController.pipRect(this);
        final int tw = Math.max(64, pr[2]);
        final int th = Math.max(64, pr[3]);
        float[] reg = StreamingController.currentRegion(this);
        final float[] cs = ScreenFrameConverter.cropSpecFromRegion(reg[0], reg[1], reg[2], reg[3], sw, sh, tw, th);
        if (isFinishing() || isDestroyed()) {
            if (!shot.isRecycled()) shot.recycle();
            return;
        }
        try {
            WallpaperCropDialog.show(this, shot, tw, th,
                    new ImagePipeline.CropSpec(cs[0], cs[1], cs[2]),
                    "框选截屏区域（自适应比例）",
                    "拖动画面选择要投屏的车机区域，滑块或双指缩放（1.0×–4.0×），确认后立即生效。",
                    spec -> {
                        float[] nr = ScreenFrameConverter.regionFromCropSpec(spec.cx, spec.cy, spec.zoom, sw, sh, tw, th);
                        StreamingController.setRegion(this, nr[0], nr[1], nr[2], nr[3]);
                        StreamingController.setScaleMode(this, StreamingController.SCALE_CONTAIN);
                        refreshRegion();
                        toast("截屏区域已保存（零二次裁切）");
                    });
        } catch (Throwable e) {
            if (!shot.isRecycled()) shot.recycle();
            toast("打开区域框选失败: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ file picker & media
    private interface FilePickCallback { void onPick(File f); }

    private File pickerStartDir() {
        File[] candidates = { new File("/sdcard/ClusterPad"), new File("/storage/emulated/0/ClusterPad"), getExternalFilesDir(null) };
        for (File c : candidates) {
            if (c != null && c.isDirectory() && c.canRead() && c.listFiles() != null) return c;
        }
        return new File("/sdcard");
    }

    private static boolean matchExt(String name, String[] exts) {
        if (exts == null || exts.length == 0) return true;
        String lower = name.toLowerCase(Locale.US);
        for (String e : exts) if (lower.endsWith(e)) return true;
        return false;
    }

    private void showFilePicker(final String title, final File start, final String[] exts,
                                final boolean dirsOnly, final FilePickCallback cb) {
        try {
            final File cur = (start != null && start.isDirectory() && start.canRead()) ? start : pickerStartDir();
            final List<File> items = new ArrayList<>();
            final List<String> labels = new ArrayList<>();
            File parent = cur.getParentFile();
            if (parent != null && parent.canRead()) {
                items.add(parent);
                labels.add("⬆ 返回上一级 (" + parent.getName() + ")");
            }
            File[] children = cur.listFiles();
            if (children != null) {
                java.util.Arrays.sort(children, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });
                for (File f : children) {
                    if (f.getName().startsWith(".")) continue;
                    if (f.isDirectory()) { items.add(f); labels.add("📁 " + f.getName()); }
                    else if (!dirsOnly && matchExt(f.getName(), exts)) {
                        items.add(f);
                        labels.add("📄 " + f.getName() + " (" + (f.length() / 1024) + " KB)");
                    }
                }
            }
            AlertDialog.Builder b = new AlertDialog.Builder(this)
                    .setTitle(title + "\n" + cur.getAbsolutePath())
                    .setNegativeButton("取消", null);
            if (dirsOnly) b.setPositiveButton("使用此文件夹", (d, w) -> cb.onPick(cur));
            if (labels.isEmpty()) {
                b.setMessage("此文件夹为空，可将图片/车模放到 /sdcard/ClusterPad 后重试。");
            } else {
                b.setItems(labels.toArray(new String[0]), (d, which) -> {
                    File f = items.get(which);
                    if (f.isDirectory()) showFilePicker(title, f, exts, dirsOnly, cb);
                    else cb.onPick(f);
                });
            }
            AlertDialog dlg = b.show();
            try { dlg.getWindow().setBackgroundDrawable(UiTokens.rr(UiTokens.SURFACE_2, 16f, 0xFF335C8F, 1f, this)); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            toast("无法打开文件列表: " + t.getMessage());
        }
    }

    void pickImage(int req) {
        showFilePicker("选择图片", pickerStartDir(), new String[]{".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif"}, false,
                f -> handleFilePicked(req, f));
    }

    private void pickAny(int req) {
        showFilePicker("选择原厂备份 (.zip / .bin)", pickerStartDir(),
                new String[]{".bin", ".zip"}, false, f -> handleFilePicked(req, f));
    }

    void pickLocalPackage() {
        showFilePicker("选择本地升级包 (.zip / .bin)", pickerStartDir(),
                new String[]{".zip", ".bin"}, false, f -> {
                    if (flashTab != null) flashTab.handleLocalPackage(f);
                });
    }

    void pickNomCarFolder() {
        showFilePicker("选择 30 件套车模文件夹", pickerStartDir(), null, true, f -> handleFilePicked(REQ_NOMCAR_DIR, f));
    }

    void pickNomCarZip() {
        showFilePicker("选择 30 件套车模 ZIP", pickerStartDir(), new String[]{".zip"}, false, f -> handleFilePicked(REQ_NOMCAR_ZIP, f));
    }

    private void handleFilePicked(int req, File src) {
        if (src == null) return;
        switch (req) {
            case REQ_DAY: case REQ_NIGHT: case REQ_SINGLE: handleWallpaperFile(req, src); break;
            case REQ_BACKUP: handleBackupFile(src); break;
            case REQ_LOCAL_PKG: if (flashTab != null) flashTab.handleLocalPackage(src); break;
            case REQ_NOMCAR_DIR: case REQ_NOMCAR_ZIP: handleNomCarImport(src); break;
            default: break;
        }
    }

    private void handleWallpaperFile(final int req, final File src) {
        io.execute(() -> {
            try {
                if (ImagePipeline.detectFormat(src) == null) throw new Exception("不支持的图片格式");
                final Bitmap bmp = ImagePipeline.decodeOriented(src, 2560);
                String label = req == REQ_NIGHT ? "夜间" : (req == REQ_DAY ? "白天" : "日/夜");
                ui.post(() -> {
                    try {
                        WallpaperCropDialog.show(this, bmp, new ImagePipeline.CropSpec(),
                                "裁剪" + label + "壁纸 · 1280×480",
                                spec -> applyWallpaper(req, src, spec));
                    } catch (Exception e) {
                        toast("打开裁剪窗口失败: " + e.getMessage());
                    }
                });
            } catch (Exception e) {
                ui.post(() -> toast("读取图片失败: " + e.getMessage()));
            }
        });
    }

    private static byte[] readFileBytes(File f) throws Exception {
        if (f == null || !f.isFile() || f.length() > 32L * 1024 * 1024) return null;
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
        }
        return b;
    }

    private void applyWallpaper(final int req, final File src, final ImagePipeline.CropSpec spec) {
        io.execute(() -> {
            try {
                ImagePipeline.ColorAdj adj = ImagePipeline.loadAdj(this);
                Bitmap in = ImagePipeline.decodeOriented(src, 2560);
                Bitmap out;
                try { out = ImagePipeline.renderWallpaper(in, spec, adj); } finally { in.recycle(); }
                byte[] srcBytes = readFileBytes(src);
                boolean day = req == REQ_DAY || req == REQ_SINGLE;
                boolean night = req == REQ_NIGHT || req == REQ_SINGLE;
                try {
                    if (day) WallpaperManager.saveRendered(this, "day", out, srcBytes, spec, src.getName());
                    if (night) WallpaperManager.saveRendered(this, "night", out, srcBytes, spec, src.getName());
                } finally { out.recycle(); }
                ui.post(() -> {
                    visualTab.refresh();
                    preview.invalidate();
                    toast("壁纸已保存并实时生效 ✓");
                    setStatus("已裁剪壁纸：" + src.getName() + "（v6.0 实时生效，无需刷写）");
                });
            } catch (Exception e) {
                ui.post(() -> toast("壁纸保存失败: " + e.getMessage()));
            }
        });
    }

    void recropWallpaper(final String slot) {
        File src = new File(WallpaperManager.wpDir(this), slot + "_src");
        if (!src.isFile()) {
            File common = new File(WallpaperManager.wpDir(this), "common_src");
            if (common.isFile()) src = common;
        }
        if (!src.isFile()) { toast("请先选择壁纸图片"); return; }
        final File srcFile = src;
        boolean isDay = "day".equals(slot);
        ImagePipeline.CropSpec init = ImagePipeline.loadCropSpec(this, slot);
        io.execute(() -> {
            try {
                Bitmap bmp = ImagePipeline.decodeOriented(srcFile, 2560);
                ui.post(() -> {
                    try {
                        WallpaperCropDialog.show(this, bmp, init,
                                "重新裁剪" + (isDay ? "白天" : "夜间") + "壁纸",
                                spec -> applyWallpaper(isDay ? REQ_DAY : REQ_NIGHT, srcFile, spec));
                    } catch (Exception e) {
                        toast("打开裁剪窗口失败: " + e.getMessage());
                    }
                });
            } catch (Exception e) {
                ui.post(() -> toast("读取源图失败: " + e.getMessage()));
            }
        });
    }

    private void handleNomCarImport(final File src) {
        toast("正在校验并导入车模…");
        io.execute(() -> {
            File dst = new File(getFilesDir(), "nomcar");
            CarModelImporter.Result r = CarModelImporter.importFrom(src, dst,
                    msg -> AppLog.log(this, "NOMCAR", msg));
            if (r.ok) {
                Cpv5Transport.get().invalidateAssets();
                ClusterStateStore.get().notifyChanged("car");
                ui.post(() -> {
                    visualTab.refresh();
                    toast("车模导入成功并实时生效 ✓");
                    setStatus("车模已更新（实时生效）");
                });
            } else {
                ui.post(() -> toast("车模导入失败: " + r.message));
            }
        });
    }

    void loadBuiltinNomCar() {
        toast("正在载入内置精准对齐车模…");
        io.execute(() -> {
            File tmp = null;
            try {
                tmp = new File(getCacheDir(), "nomcar_builtin_" + System.currentTimeMillis());
                tmp.mkdirs();
                String[] list = getAssets().list("nomcar_default");
                if (list == null || list.length < 30) throw new Exception("内置车模不完整");
                for (String name : list) {
                    if (!name.endsWith(".png")) continue;
                    copyAssetToFile("nomcar_default/" + name, new File(tmp, name));
                }
                File dst = new File(getFilesDir(), "nomcar");
                CarModelImporter.Result res = CarModelImporter.importFrom(tmp, dst,
                        msg -> AppLog.log(this, "NOMCAR", msg));
                if (!res.ok) throw new Exception(res.message);
                Cpv5Transport.get().invalidateAssets();
                ui.post(() -> {
                    visualTab.refresh();
                    toast("已载入内置黄色悦也 Plus 车模");
                });
            } catch (Exception e) {
                ui.post(() -> toast("载入失败: " + e.getMessage()));
            } finally {
                deleteRecursive(tmp);
            }
        });
    }

    private void handleBackupFile(File src) {
        io.execute(() -> {
            try {
                byte[] magic = new byte[4];
                try (FileInputStream in = new FileInputStream(src)) { in.read(magic); }
                if (magic[0] == 'P' && magic[1] == 'K') {
                    if (FirmwareRepository.isRollbackPackage(src)) {
                        if (!FirmwareRepository.tryProvisionStockBackupFromFile(this, src, BackupManager.ORIGIN_USER_ZIP)) {
                            throw new Exception("回滚包内原厂镜像校验未通过");
                        }
                    } else {
                        String err = SafetyGuard.validateStockZip(this, src);
                        if (err != null) throw new Exception(err);
                        try (FileInputStream in = new FileInputStream(src)) {
                            BackupManager.saveBackupFromStream(this, in, BackupManager.ORIGIN_USER_ZIP);
                        }
                    }
                } else if (magic[0] == 'U' && magic[1] == 'P') {
                    String err = SafetyGuard.validateStockUpdateFile(this, src);
                    if (err != null) throw new Exception(err);
                    BackupManager.saveBackupFromUpdateBin(this, src, BackupManager.ORIGIN_USER_ZIP);
                } else {
                    throw new Exception("不是有效的原厂 zip 或 update.bin");
                }
                ui.post(() -> { flashTab.refreshBackupStatus(); toast("原厂备份已通过代码校验并锁定"); });
            } catch (Exception e) {
                ui.post(() -> toast("导入备份失败: " + e.getMessage()));
            }
        });
    }

    // ------------------------------------------------------------ advanced dialog
    private void showAdvancedDialog() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 12), UiTokens.dp(this, 16), UiTokens.dp(this, 12));
        sv.addView(box);

        box.addView(UiComponents.tv(this, "连接设置（默认无需修改）", 14f, 0xFF7FC1FF, true));
        LinearLayout rNet = UiComponents.row(this);
        EditText etHost = new EditText(this);
        etHost.setText(sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST));
        etHost.setHint("仪表 IP");
        styleInput(etHost);
        EditText etPort = new EditText(this);
        etPort.setText(String.valueOf(sp.getInt(ThemeState.KEY_PORT, Protocol.DEFAULT_PORT)));
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        styleInput(etPort);
        EditText etSrc = new EditText(this);
        etSrc.setText(sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP));
        etSrc.setHint("源 IP");
        styleInput(etSrc);
        UiComponents.addRow(rNet, etHost, 0.42f);
        UiComponents.addRow(rNet, etPort, 0.22f);
        UiComponents.addRow(rNet, etSrc, 0.36f);
        UiComponents.addGap(box, rNet, 6);
        box.addView(UiComponents.check(this, "优先使用高速双向通道 (10004)", sp.getBoolean("prefer_reverse", true), (v, c) -> {
            sp.edit().putBoolean("prefer_reverse", c).apply();
            ReverseChannel.get().setPreferReverse(c);
            if (sender != null) sender.invalidateCache();
        }));
        Button btnSaveNet = UiComponents.chip(this, "保存连接配置并重连", () -> {
            String hostIp = etHost.getText().toString().trim();
            int port;
            try { port = Integer.parseInt(etPort.getText().toString().trim()); } catch (Exception e) { port = 10003; }
            if (hostIp.isEmpty()) hostIp = Protocol.DEFAULT_HOST;
            sp.edit().putString(ThemeState.KEY_HOST, hostIp).putInt(ThemeState.KEY_PORT, port)
                    .putString(ThemeState.KEY_SRC_IP, etSrc.getText().toString().trim()).apply();
            ReverseChannel.get().updateAllowedHost(hostIp);
            bindSender();
            toast("连接配置已保存");
        });
        UiComponents.addGap(box, btnSaveNet, 12);

        box.addView(UiComponents.tv(this, "投屏进阶设置", 14f, 0xFF7FC1FF, true));
        LinearLayout rMapAdv = UiComponents.row(this);
        UiComponents.addRow(rMapAdv, UiComponents.chip(this, "截屏区域选择", this::showCropRegionMenu), 0.50f);
        UiComponents.addRow(rMapAdv, UiComponents.chip(this, "复位整屏区域", () -> {
            StreamingController.resetRegion(this);
            refreshRegion();
            toast("已复位为整屏区域");
        }), 0.50f);
        UiComponents.addGap(box, rMapAdv, 4);
        box.addView(UiComponents.check(this, "颜色红蓝通道修正（仅发蓝偏色时勾选）",
                StreamingController.swapRbEnabled(this), (v, c) -> StreamingController.setSwapRb(this, c)));
        UiComponents.addGap(box, UiComponents.tv(this, "固件缓存与原厂备份（进阶）", 14f, 0xFF7FC1FF, true), 8);
        LinearLayout rFw2 = UiComponents.row(this);
        UiComponents.addRow(rFw2, UiComponents.chip(this, "导入原厂备份 (.zip/.bin)…", () -> pickAny(REQ_BACKUP)), 0.50f);
        UiComponents.addRow(rFw2, UiComponents.chip(this, "清理固件缓存", () -> {
            FirmwareRepository.clearCache(this);
            if (flashTab != null) flashTab.refreshBackupStatus();
            toast("已清理 fw_cache，下次刷写将按需重新下载并校验");
        }), 0.50f);
        UiComponents.addGap(box, rFw2, 4);
        UiComponents.addGap(box, UiComponents.hint(this,
                "瘦身版 APK 不再内置 15~20MB 固件包：刷写 v5.0 / 恢复原厂时自动按需下载（Gitee 优先）并强制 SHA-256 + SafetyGuard 校验；离线可用「手动选择本地升级包」或「导入原厂备份」兜底。"), 12);

        box.addView(UiComponents.tv(this, "版本更新（已内置官方源）", 14f, 0xFF7FC1FF, true));
        box.addView(UiComponents.check(this, "启动时自动静默检查更新", AppConfig.isAutoCheckEnabled(this),
                (v, c) -> sp.edit().putBoolean(AppConfig.KEY_AUTO_CHECK_UPDATE, c).apply()));
        UiComponents.addGap(box, UiComponents.chip(this, "立即检查更新", () -> checkForUpdates(false)), 12);

        box.addView(UiComponents.tv(this, "排查与日志", 14f, 0xFF7FC1FF, true));
        LinearLayout rDiag1 = UiComponents.row(this);
        UiComponents.addRow(rDiag1, UiComponents.chip(this, "导航诊断", this::showNavDiagnostics), 0.34f);
        UiComponents.addRow(rDiag1, UiComponents.chip(this, "查看日志", this::showLogDialog), 0.33f);
        UiComponents.addRow(rDiag1, UiComponents.chip(this, "复制诊断", this::copyDiagnostics), 0.33f);
        UiComponents.addGap(box, rDiag1, 4);
        LinearLayout rDiag2 = UiComponents.row(this);
        UiComponents.addRow(rDiag2, UiComponents.chip(this, "复制 ADB 授权命令", () -> {
            copyText("clusterpad_adb", PermissionAutoGrant.adbGrantOneLiner());
            toast("已复制 ADB 授权命令");
        }), 0.62f);
        UiComponents.addRow(rDiag2, UiComponents.chip(this, "清空日志", () -> {
            AppLog.clear(this);
            toast("运行日志已清空");
        }), 0.38f);
        box.addView(rDiag2);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("高级设置与诊断")
                .setView(sv)
                .setPositiveButton("完成", null)
                .create();
        dlg.show();
        try {
            dlg.getWindow().setBackgroundDrawable(UiTokens.rr(UiTokens.SURFACE_2, 16f, 0xFF335C8F, 1f, this));
            if (dlg.getButton(AlertDialog.BUTTON_POSITIVE) != null)
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(UiTokens.ACCENT);
        } catch (Throwable ignored) {}
    }

    private void styleInput(EditText e) {
        e.setTextSize(13f);
        e.setTextColor(UiTokens.TEXT_PRIMARY);
        e.setBackground(UiTokens.rr(UiTokens.SURFACE_2, 10f, UiTokens.BORDER_BRIGHT, 1f, this));
        e.setPadding(UiTokens.dp(this, 8), UiTokens.dp(this, 8), UiTokens.dp(this, 8), UiTokens.dp(this, 8));
    }

    void showElecPriceDialog() {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(String.format(Locale.US, "%.2f", TripHistoryStore.getPricePerKwh(this)));
        et.setTextColor(0xFFFFFFFF);
        new AlertDialog.Builder(this)
                .setTitle("设置电价（元 / kWh）")
                .setMessage("用于估算本次行程及历史账本电费（默认 0.60 元/度）")
                .setView(et)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        double p = Double.parseDouble(et.getText().toString().trim());
                        TripHistoryStore.setPricePerKwh(this, p);
                        if (liveTab != null) liveTab.refresh();
                        setStatus(String.format(Locale.US, "电价已设为 %.2f 元/度", TripHistoryStore.getPricePerKwh(this)));
                    } catch (Exception ignored) { toast("请输入有效数字"); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void searchLyricCandidates() {
        final String key = sp.getString("current_song_key", "");
        final String title = sp.getString("current_song_title", "");
        final String artist = sp.getString("current_song_artist", "");
        final long dur = sp.getLong("current_song_duration", 0L);
        if (key.isEmpty() || title.isEmpty()) { toast("当前没有正在播放的歌曲"); return; }
        toast("正在搜索歌词候选…");
        io.execute(() -> {
            final List<LyricProviders.Candidate> list;
            try {
                list = LyricProviders.searchAll(title, artist, dur);
            } catch (Exception e) {
                ui.post(() -> toast("搜索失败: " + e.getMessage()));
                return;
            }
            ui.post(() -> showLyricCandidateDialog(key, title, artist, list));
        });
    }

    private void showLyricCandidateDialog(final String songKey, String title, String artist,
                                          final List<LyricProviders.Candidate> list) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 12), UiTokens.dp(this, 16), UiTokens.dp(this, 8));
        box.addView(UiComponents.tv(this, "选择歌词：" + title + (artist.isEmpty() ? "" : " - " + artist), 15f, 0xFFEAF2FF, true));
        ScrollView sv = new ScrollView(this);
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);
        final AlertDialog[] holder = new AlertDialog[1];
        UiComponents.addGap(listBox, UiComponents.chip(this, "恢复自动匹配", () -> {
            sp.edit().remove(LyricProviders.prefKey(songKey))
                    .putLong("lyric_choice_ver", System.currentTimeMillis()).apply();
            toast("已恢复自动匹配");
            if (holder[0] != null) holder[0].dismiss();
        }), 4);
        if (list.isEmpty()) {
            listBox.addView(UiComponents.hint(this, "未找到候选歌词，请检查网络或切歌后重试。"));
        } else {
            for (final LyricProviders.Candidate c : list) {
                String label = c.source + " · " + c.title
                        + (c.artist != null && !c.artist.isEmpty() ? " - " + c.artist : "")
                        + " [" + c.lines + "行]";
                UiComponents.addGap(listBox, UiComponents.chip(this, label, () -> {
                    sp.edit().putString(LyricProviders.prefKey(songKey), c.lyric)
                            .putLong("lyric_choice_ver", System.currentTimeMillis()).apply();
                    toast("已切换歌词");
                    if (holder[0] != null) holder[0].dismiss();
                }), 4);
            }
        }
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiTokens.dp(this, 300)));
        AlertDialog dlg = new AlertDialog.Builder(this).setView(box).setNegativeButton("关闭", null).create();
        holder[0] = dlg;
        dlg.show();
        try { dlg.getWindow().setBackgroundDrawable(UiTokens.rr(UiTokens.SURFACE_2, 16f, 0xFF335C8F, 1f, this)); } catch (Throwable ignored) {}
    }

    private void showNavDiagnostics() {
        String text = NavController.diagnostics(this);
        new AlertDialog.Builder(this)
                .setTitle("导航通道诊断")
                .setMessage(text)
                .setPositiveButton("复制", (d, w) -> { copyText("nav_diag", text); toast("已复制导航诊断"); })
                .setNegativeButton("关闭", null)
                .show();
    }

    void showLanQrLogDialog() {
        io.execute(() -> {
            try {
                String url = LanLogServer.get().start(this);
                List<String> all = LanLogServer.get().allUrls();
                Bitmap qrBmp = LanLogServer.renderQrBitmap(url, UiTokens.dp(this, 230));
                ui.post(() -> {
                    LinearLayout box = new LinearLayout(this);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setGravity(Gravity.CENTER_HORIZONTAL);
                    box.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 12), UiTokens.dp(this, 16), UiTokens.dp(this, 8));
                    android.widget.ImageView iv = new android.widget.ImageView(this);
                    iv.setImageBitmap(qrBmp);
                    iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                    iv.setPadding(UiTokens.dp(this, 8), UiTokens.dp(this, 8), UiTokens.dp(this, 8), UiTokens.dp(this, 8));
                    iv.setBackground(UiTokens.rr(0xFFFFFFFF, 12f, 0xFF335C8F, 1f, this));
                    LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(UiTokens.dp(this, 230), UiTokens.dp(this, 230));
                    ivLp.setMargins(0, 0, 0, UiTokens.dp(this, 10));
                    box.addView(iv, ivLp);
                    TextView tvUrl = UiComponents.tv(this, url, 13f, 0xFF7FC1FF, true);
                    tvUrl.setGravity(Gravity.CENTER);
                    tvUrl.setTextIsSelectable(true);
                    box.addView(tvUrl);
                    StringBuilder sub = new StringBuilder("手机连接同一 Wi-Fi / 热点后扫码即可：\n"
                            + "1. 实时遥控 8 套仪表风格、原厂/v5 切换、投屏 3 形态\n"
                            + "2. 上传并裁切壁纸（带仪表安全区辅助线）+ 压暗/虚化/卡片浓度实时微调\n"
                            + "3. 30 层车模、主题套装、日志/OTA/新版 APK 下载");
                    if (all.size() > 1) {
                        sub.append("\n\n备用地址：");
                        for (int i = 1; i < all.size(); i++) sub.append("\n").append(all.get(i));
                    }
                    TextView tvTip = UiComponents.hint(this, sub.toString());
                    tvTip.setPadding(0, UiTokens.dp(this, 8), 0, 0);
                    box.addView(tvTip);
                    AlertDialog dlg = new AlertDialog.Builder(this)
                            .setTitle("📱 手机控台")
                            .setView(box)
                            .setPositiveButton("复制地址", (d, w) -> {
                                copyText("clusterpad_lan_url", url);
                                toast("已复制局域网地址");
                            })
                            .setNeutralButton("后台保持开启", null)
                            .setNegativeButton("停止共享并关闭", (d, w) -> {
                                LanLogServer.get().stop();
                                if (consoleTab != null) consoleTab.refresh();
                                toast("已停止手机控台服务");
                            })
                            .create();
                    dlg.show();
                    try { dlg.getWindow().setBackgroundDrawable(UiTokens.rr(UiTokens.SURFACE_2, 16f, 0xFF335C8F, 1f, this)); } catch (Throwable ignored) {}
                });
            } catch (Exception e) {
                ui.post(() -> toast("启动扫码日志服务失败: " + e.getMessage()));
            }
        });
    }

    private void showLogDialog() {
        String text = AppLog.tail(this, 24000);
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(10);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextColor(0xFFCFE0F2);
        t.setPadding(UiTokens.dp(this, 10), UiTokens.dp(this, 10), UiTokens.dp(this, 10), UiTokens.dp(this, 10));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this)
                .setTitle("运行日志")
                .setView(sv)
                .setPositiveButton("复制", (d, w) -> { copyText("clusterpad_log", text); toast("日志已复制"); })
                .setNeutralButton("📱 手机扫码导出", (d, w) -> showLanQrLogDialog())
                .setNegativeButton("关闭", null)
                .show();
    }

    void copyDiagnostics() {
        String text = LanLogServer.buildDiagnosticBundle(this, "");
        copyText("clusterpad_diag", text);
        toast("完整诊断信息已复制");
    }

    // ------------------------------------------------------------ disk init, OTA & updates
    private void loadStateFromDisk() {
        ui.post(() -> {
            if (flashTab != null) {
                flashTab.refreshBaseMode();
                flashTab.refreshBackupStatus();
                flashTab.refreshVehicleInfoUi();
            }
            if (visualTab != null) visualTab.refresh();
            if (consoleTab != null) consoleTab.refresh();
        });
    }

    private void copyAssetToFile(String asset, File dst) throws Exception {
        File p = dst.getParentFile();
        if (p != null && !p.exists()) p.mkdirs();
        try (InputStream in = getAssets().open(asset); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    void startPhoneStudioAsync(final boolean notify) {
        io.execute(() -> {
            try {
                LanLogServer.get().start(this);
                ui.post(() -> { if (consoleTab != null) consoleTab.refresh(); });
                if (notify) ui.post(() -> toast("手机控台已开启"));
            } catch (Exception e) {
                ui.post(() -> {
                    if (notify) toast("启动手机控台失败: " + e.getMessage());
                    if (consoleTab != null) consoleTab.refresh();
                });
            }
        });
    }

    void runOtaExtract(final boolean includeOta) {
        final boolean redact = consoleTab != null && consoleTab.cbOtaRedact != null && consoleTab.cbOtaRedact.isChecked();
        if (consoleTab != null && consoleTab.tvOtaStatus != null) {
            consoleTab.tvOtaStatus.setText(includeOta ? "正在扫描 OTA 缓存目录，请稍候…" : "正在采集车型指纹…");
        }
        io.execute(() -> {
            OtaExtractor.ExtractResult r = OtaExtractor.extract(this, includeOta, redact, "",
                    msg -> ui.post(() -> {
                        if (consoleTab != null && consoleTab.tvOtaStatus != null) consoleTab.tvOtaStatus.setText(msg);
                    }));
            ui.post(() -> {
                if (consoleTab != null && consoleTab.tvOtaStatus != null) consoleTab.tvOtaStatus.setText(r.message);
                toast(r.message);
                if (consoleTab != null) consoleTab.refresh();
            });
        });
    }

    void checkForUpdates(final boolean silent) {
        if (!silent) toast("正在检查更新（国内镜像 + GitHub）…");
        if (consoleTab != null && consoleTab.tvUpdateStatus != null && !silent) consoleTab.tvUpdateStatus.setText("正在检查更新…");
        io.execute(() -> {
            UpdateChecker.CheckResult res = UpdateChecker.checkLatest(this);
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!res.ok) {
                    if (consoleTab != null && consoleTab.tvUpdateStatus != null) consoleTab.tvUpdateStatus.setText(res.error);
                    if (!silent) toast(res.error);
                    return;
                }
                UpdateChecker.ReleaseInfo info = res.release;
                if (!info.hasUpdate) {
                    String m = "已是最新版本 (v" + AppConfig.APP_VERSION + ")";
                    if (consoleTab != null && consoleTab.tvUpdateStatus != null) consoleTab.tvUpdateStatus.setText(m);
                    if (!silent) toast(m);
                    return;
                }
                if (consoleTab != null && consoleTab.tvUpdateStatus != null) consoleTab.tvUpdateStatus.setText("发现新版 " + info.tag + "（点击检查更新下载）");
                showUpdateAvailableDialog(info);
            });
        });
    }

    private void showUpdateAvailableDialog(final UpdateChecker.ReleaseInfo info) {
        String body = "发现新版本：" + info.tag + "（当前 v" + AppConfig.APP_VERSION + "）\n"
                + "来源：" + info.sourceUsed + "\n\n"
                + (info.notes == null || info.notes.isEmpty() ? "(无更新说明)" : info.notes)
                + "\n\n将自动校验 SHA-256 与签名一致，优先通过 LocalAdb 静默覆盖安装并重启（失败可回退系统安装器或手机网页下载）。";
        ScrollView sv = new ScrollView(this);
        TextView t = UiComponents.tv(this, body, 12f, 0xFFE6F0FF, false);
        t.setPadding(UiTokens.dp(this, 16), UiTokens.dp(this, 12), UiTokens.dp(this, 16), UiTokens.dp(this, 12));
        sv.addView(t);
        new AlertDialog.Builder(this)
                .setTitle("🎉 发现新版本 " + info.tag)
                .setView(sv)
                .setPositiveButton("下载并安装", (d, w) -> downloadAndInstallUpdate(info))
                .setNeutralButton("复制链接", (d, w) -> {
                    copyText("clusterpad_release", info.htmlUrl.isEmpty() ? info.apkUrl : info.htmlUrl);
                    toast("已复制更新链接");
                })
                .setNegativeButton("稍后", null)
                .show();
    }

    private void downloadAndInstallUpdate(final UpdateChecker.ReleaseInfo info) {
        toast("开始下载 " + info.apkName + "…");
        io.execute(() -> {
            try {
                File apk = UpdateChecker.downloadAndVerifyApk(this, info,
                        (pct, msg) -> ui.post(() -> {
                            if (consoleTab != null && consoleTab.tvUpdateStatus != null) consoleTab.tvUpdateStatus.setText(pct + "% · " + msg);
                        }));
                String adbErr = UpdateChecker.installViaLocalAdb(this, apk);
                ui.post(() -> {
                    if (adbErr == null) {
                        toast("已通过 LocalAdb 提交覆盖安装，App 即将自动重启！");
                        setStatus("正在通过 ADB 覆盖安装 " + info.tag + "…");
                    } else {
                        AppLog.log(this, "UPDATE", adbErr + "，尝试回退系统安装器");
                        if (consoleTab != null && consoleTab.tvUpdateStatus != null) {
                            consoleTab.tvUpdateStatus.setText("ADB 安装失败: " + adbErr);
                        }
                        try {
                            UpdateChecker.launchSystemInstaller(this, apk);
                            toast("ADB 安装失败(" + adbErr + ")，已调起系统安装器");
                        } catch (Exception ex) {
                            toast("ADB 失败(" + adbErr + ")，系统安装器也失败，可在「④ 手机控台」下载 APK: " + ex.getMessage());
                        }
                    }
                    if (consoleTab != null) consoleTab.refresh();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (consoleTab != null && consoleTab.tvUpdateStatus != null) consoleTab.tvUpdateStatus.setText("更新失败: " + e.getMessage());
                    toast("更新失败: " + e.getMessage());
                });
            }
        });
    }

    private static int countNomCar(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        int n = 0;
        for (String name : FirmwarePacker.NOMCAR_NAMES) {
            if (new File(dir, name).isFile()) n++;
        }
        return n;
    }

    private static void deleteRecursive(File f) {
        if (f == null) return;
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) deleteRecursive(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
