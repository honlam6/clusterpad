package com.clusterpad;

import android.app.Activity;
import android.Manifest;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Landscape dual-pane control center:
 *  left  = live 1280x480 cluster preview
 *  right = 4 tabs: wallpaper, icons/car model, live bridge, firmware safety
 */
public class MainActivity extends Activity {
    private static final int REQ_DAY = 2001, REQ_NIGHT = 2002, REQ_SINGLE = 2003,
            REQ_ICON_ECO = 2004, REQ_ICON_STD = 2005, REQ_ICON_SPT = 2006,
            REQ_BASE = 2007, REQ_BACKUP = 2008, REQ_NOMCAR_DIR = 2009, REQ_MIRROR = 2010;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private ClusterPreviewView preview;
    private TextView tvConn, tvRev, tvLog, tvDayName, tvNightName, tvDimVal, tvIconEco, tvIconStd, tvIconSpt,
            tvCarStatus, tvBase, tvBackupStatus, tvSafety, tvProgress, tvConfirm, tvLyricOffset;
    private SeekBar sbDim, sbLyricFont, sbNavFont, sbLyricOpacity;
    private TextView tvLyricFontVal, tvNavFontVal, tvLyricOpacityVal;
    private CheckBox cbLyricLines;
    private EditText etHost, etPort, etSrc;
    private CheckBox cbAmap, cbBt, cbDate, cbConfirm;
    private RadioButton rbAssets, rbFull;
    private Button btnFlash, btnRollback, btnBuild;
    private LinearLayout gateContainer;
    private ProgressBar pbUpgrade;
    private final Button[] themeChips = new Button[3], tabButtons = new Button[4];
    private Button chipNav, chipLyric, chipMode;
    private View[] panels = new View[4];
    private final ScrollView[] tabScrolls = new ScrollView[4];

    private Protocol.Sender sender;
    private SharedPreferences sp;
    private boolean loadingUi = false;
    private String previewTheme = "night";
    private boolean showNav = true, showLyric = true, showDate = true;
    private String previewMode = "ECO";
    private int nightDim = 35;
    private String expectedMode = "full";
    private boolean confirmReady = false;
    private int confirmCountdown = 0;
    private int confirmGen = 0;
    private final StringBuilder logBuf = new StringBuilder();
    private File lastZip;
    private SafetyGuard.Report lastReport;
    private boolean building = false;
    private static final int BUNDLE_BASE_VER = 18;

    private final AmapNavReceiver activityAmapReceiver = new AmapNavReceiver();

    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            String today = ThemeState.todayLabel();
            Calendar cal = Calendar.getInstance();
            String hhmm = String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
            preview.setDateText(today);
            preview.setTimeText(hhmm);
            if (ThemeState.isFollowSystem(MainActivity.this)) {
                String eff = ThemeState.effectiveTheme(MainActivity.this);
                if (!eff.equals(previewTheme)) {
                    previewTheme = eff;
                    preview.setTheme(eff);
                    updateChips();
                }
            }
            if (sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) {
                sendDate(today);
            }
            refreshHealth();
            ui.postDelayed(this, 30000);
        }
    };

    private final UpgradeService.Listener upgradeListener = new UpgradeService.Listener() {
        @Override public void onServiceProgress(int percent, String msg) {
            ui.post(() -> {
                if (percent >= 0) {
                    pbUpgrade.setProgress(percent);
                    tvProgress.setText("刷写进度 " + percent + "%" + (msg == null ? "" : " — " + msg));
                }
                if (msg != null && !msg.isEmpty()) log(msg);
            });
        }
        @Override public void onServiceDone(boolean ok, String msg) {
            ui.post(() -> {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                pbUpgrade.setProgress(ok ? 100 : 0);
                tvProgress.setText((ok ? "完成: " : "失败: ") + msg);
                log((ok ? "升级完成: " : "升级失败: ") + msg);
                toast(msg);
                refreshBackupStatus();
            });
        }
    };

    private final ReverseChannel.Listener revListener = new ReverseChannel.Listener() {
        @Override public void onConnectionChanged(boolean connected, String endpoint) {
            ui.post(() -> {
                setRevPill(connected, endpoint);
                refreshHealth();
                // Full state replay is handled once by ClusterBridgeService.revListener
                log(connected ? "反向通道已连接: " + endpoint
                        : "反向通道连接断开" + (endpoint == null || endpoint.isEmpty() ? "" : ": " + endpoint));
            });
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        enterImmersiveMode();
        sp = getSharedPreferences(ThemeState.PREFS, MODE_PRIVATE);
        loadingUi = true;
        buildUi();
        loadingUi = false;
        ensureStoragePermission();
        ClusterBridgeService.ensureRunning(this);
        PermissionAutoGrant.ensure(this);
        loadStateFromDisk();
        renderPreviewState();
        refreshSafetyInfo(null);
    }

    private void enterImmersiveMode() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN);
        } catch (Throwable ignored) {}
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersiveMode();
    }

    private void ensureStoragePermission() {
        try {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 3001);
            }
        } catch (Throwable ignored) {}
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 3001) {
            boolean ok = grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            AppLog.log(this, "UI", "READ_EXTERNAL_STORAGE grant=" + ok);
        }
    }

    // ------------------------------------------------------------ layout
    private int dp(int v) { return Math.round(getResources().getDisplayMetrics().density * v); }

    private static GradientDrawable pill(int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(16f);
        g.setColor(fill);
        g.setStroke(2, stroke);
        return g;
    }

    private GradientDrawable rr(int fill, int radiusDp, int stroke, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(radiusDp));
        g.setColor(fill);
        if (strokeDp > 0) g.setStroke(dp(strokeDp), stroke);
        return g;
    }

    private StateListDrawable btnState(int normal, int pressed, int radiusDp, int stroke) {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_pressed}, rr(pressed, radiusDp, stroke, 1));
        sd.addState(new int[]{android.R.attr.state_enabled}, rr(normal, radiusDp, stroke, 1));
        sd.addState(new int[]{}, rr(0xFF101823, radiusDp, 0xFF2A3445, 1));
        return sd;
    }

    private void styleButton(Button b, boolean primary, boolean danger) {
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setMinHeight(dp(48));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        if (primary) {
            b.setBackground(btnState(0xFF2F7BFF, 0xFF1F5FD6, 12, 0xFF6FAEFF));
            b.setTextColor(0xFFFFFFFF);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        } else if (danger) {
            b.setBackground(btnState(0xFF3A1B20, 0xFF55222A, 12, 0xFF8A3B44));
            b.setTextColor(0xFFFFB4AE);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        } else {
            b.setBackground(btnState(0xFF17263A, 0xFF1F3350, 12, 0xFF334B6B));
            b.setTextColor(0xFFDCE9F8);
            b.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        }
    }

    private Button primaryButton(String text, Runnable r) {
        Button b = button(text, r);
        styleButton(b, true, false);
        return b;
    }

    private Button dangerButton(String text, Runnable r) {
        Button b = button(text, r);
        styleButton(b, false, true);
        return b;
    }

    private void styleInput(EditText e) {
        e.setTextSize(14);
        e.setTextColor(0xFFEAF2FF);
        e.setHintTextColor(0xFF71859E);
        e.setBackground(rr(0xFF09111D, 10, 0xFF2B405C, 1));
        e.setPadding(dp(10), dp(7), dp(10), dp(7));
        e.setSingleLine(true);
    }

    private void styleCheckBox(CompoundButton c) {
        c.setTextSize(14);
        c.setTextColor(0xFFD9E6F5);
        c.setButtonTintList(ColorStateList.valueOf(0xFF4DA3FF));
        c.setPadding(dp(2), dp(4), dp(2), dp(4));
        c.setLineSpacing(0, 1.1f);
    }

    private void setConnPill(boolean connected, String endpoint) {
        if (tvConn == null) return;
        tvConn.setText(connected ? "● 已连接" : "● 未连接");
        tvConn.setTextSize(13);
        tvConn.setTextColor(connected ? 0xFF6FF0A0 : 0xFFFF9A90);
        tvConn.setBackground(rr(connected ? 0xFF102B22 : 0xFF331A1D, 12,
                connected ? 0xFF2B7A58 : 0xFF7A3840, 1));
        tvConn.setPadding(dp(10), dp(4), dp(10), dp(4));
        tvConn.setContentDescription((connected ? "已连接 " : "未连接 ") + (endpoint == null ? "" : endpoint));
    }

    private void setRevPill(boolean connected, String endpoint) {
        if (tvRev == null) return;
        tvRev.setText(connected ? "● 反向已连接" : "● 反向未连接");
        tvRev.setTextSize(13);
        tvRev.setTextColor(connected ? 0xFF6FF0A0 : 0xFFFF9A90);
        tvRev.setBackground(rr(connected ? 0xFF102B22 : 0xFF331A1D, 12,
                connected ? 0xFF2B7A58 : 0xFF7A3840, 1));
        tvRev.setPadding(dp(10), dp(4), dp(10), dp(4));
        tvRev.setContentDescription((connected ? "反向通道已连接 " : "反向通道未连接 ") + (endpoint == null ? "" : endpoint));
    }

    private void buildUi() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable rootBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF060A12, 0xFF0B1524, 0xFF08101C});
        root.setBackground(rootBg);
        root.setPadding(dp(12), dp(10), dp(12), dp(10));

        // ---------------- left pane
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(rr(0xFF0B1420, 18, 0xFF1C2B40, 1));
        left.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -1, 0.57f);
        leftLp.setMargins(0, 0, dp(5), 0);
        root.addView(left, leftLp);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        TextView title = tv("ClusterPad", 25, 0xFFEAF2FF, true);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        TextView subtitle = tv("仪表盘定制中心 · 1280×480", 13, 0xFF8FA6C0, false);
        brand.addView(title);
        brand.addView(subtitle);
        titleRow.addView(brand, new LinearLayout.LayoutParams(0, -2, 1f));
        tvConn = tv("● 未连接", 13, 0xFFFF9A90, false);
        titleRow.addView(tvConn);
        setConnPill(false, "");
        tvRev = tv("● 反向未连接", 13, 0xFFFF9A90, false);
        LinearLayout.LayoutParams revLp = new LinearLayout.LayoutParams(-2, -2);
        revLp.setMargins(dp(6), 0, 0, 0);
        titleRow.addView(tvRev, revLp);
        setRevPill(false, "");
        left.addView(titleRow);

        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] tnames = {"白天", "黑夜", "紫夜"};
        final String[] tvals = {"day", "night", "purple"};
        for (int i = 0; i < 3; i++) {
            final String val = tvals[i];
            themeChips[i] = chip(tnames[i], () -> selectTheme(val, true));
            themeChips[i].setContentDescription("切换主题 " + tnames[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.setMargins(dp(2), dp(8), dp(2), dp(2));
            chipRow.addView(themeChips[i], lp);
        }
        left.addView(chipRow);

        LinearLayout chipRow2 = new LinearLayout(this);
        chipRow2.setOrientation(LinearLayout.HORIZONTAL);
        chipNav = chip("导航卡 ✓", () -> { showNav = !showNav; preview.setShowNav(showNav); updateChips(); });
        chipLyric = chip("歌词 ✓", () -> { showLyric = !showLyric; preview.setShowLyric(showLyric); updateChips(); });
        chipMode = chip("模式：经济", () -> {
            previewMode = "ECO".equals(previewMode) ? "STD" : ("STD".equals(previewMode) ? "SPT" : "ECO");
            preview.setMode(previewMode);
            updateChips();
        });
        chipNav.setContentDescription("切换导航卡预览");
        chipLyric.setContentDescription("切换歌词预览");
        chipMode.setContentDescription("切换驾驶模式预览");
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(34), 1f);
        lp2.setMargins(dp(2), dp(2), dp(2), dp(4));
        chipRow2.addView(chipNav, lp2);
        chipRow2.addView(chipLyric, new LinearLayout.LayoutParams(0, dp(30), 1f));
        chipRow2.addView(chipMode, new LinearLayout.LayoutParams(0, dp(30), 1f));
        left.addView(chipRow2);

        FrameLayout previewWrap = new FrameLayout(this);
        previewWrap.setBackground(rr(0xFF03060C, 14, 0xFF22324A, 1));
        previewWrap.setPadding(dp(4), dp(4), dp(4), dp(4));
        preview = new ClusterPreviewView(this);
        preview.setContentDescription("仪表盘实时预览");
        previewWrap.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, 0, 1f);
        plp.setMargins(0, dp(4), 0, 0);
        left.addView(previewWrap, plp);
        TextView pvCap = tv("预览为示例数据（导航卡/歌词）；实际内容由高德广播与蓝牙歌词实时填充。", 12, 0xFF8FA6C0, false);
        pvCap.setPadding(0, dp(5), 0, 0);
        left.addView(pvCap);

        // ---------------- right pane
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackground(rr(0xFF0C1624, 18, 0xFF1C2B40, 1));
        right.setPadding(dp(10), dp(10), dp(10), dp(8));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, -1, 0.43f);
        rlp.setMargins(dp(5), 0, 0, 0);
        root.addView(right, rlp);

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] tabs = {"① 壁纸", "② 图标车模", "③ 实时联动", "④ 刷写仪表"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            tabButtons[i] = chip(tabs[i], () -> showTab(idx));
            tabButtons[i].setContentDescription("页签 " + tabs[i]);
            tabButtons[i].setTextSize(14);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            tlp.setMargins(dp(2), 0, dp(2), dp(6));
            tabRow.addView(tabButtons[i], tlp);
        }
        right.addView(tabRow);

        FrameLayout content = new FrameLayout(this);
        right.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        panels[0] = buildWallpaperTab();
        panels[1] = buildIconCarTab();
        panels[2] = buildBridgeTab();
        panels[3] = buildFirmwareTab();
        for (int i = 0; i < 4; i++) {
            ScrollView sv = new ScrollView(this);
            tabScrolls[i] = sv;
            sv.setFillViewport(true);
            sv.addView((View) panels[i], new ViewGroup.LayoutParams(-1, -2));
            sv.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            content.addView(sv, new FrameLayout.LayoutParams(-1, -1));
            panels[i] = sv; // store the ScrollView for visibility toggling
        }

        tvLog = new TextView(this);
        tvLog.setTextSize(12);
        tvLog.setTextColor(0xFF9FB3D1);
        tvLog.setBackground(rr(0xFF070D16, 10, 0xFF1B2A3D, 1));
        tvLog.setPadding(dp(8), dp(5), dp(8), dp(5));
        tvLog.setMaxLines(4);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setContentDescription("最新运行日志");
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(-1, dp(66));
        logLp.setMargins(0, dp(6), 0, 0);
        right.addView(tvLog, logLp);

        setContentView(root);
        showTab(3);
    }

    private TextView tv(String s, float size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    private Button button(String text, Runnable r) {
        Button b = new Button(this);
        b.setText(text);
        styleButton(b, false, false);
        b.setOnClickListener(v -> r.run());
        b.setContentDescription(text);
        return b;
    }

    private Button chip(String text, Runnable r) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setGravity(Gravity.CENTER);
        styleChip(b, false);
        b.setOnClickListener(v -> r.run());
        return b;
    }

    private void styleChip(Button b, boolean active) {
        if (b == null) return;
        b.setBackground(btnState(active ? 0xFF2F7BFF : 0xFF152133,
                active ? 0xFF1F5FD6 : 0xFF1D3048, 12,
                active ? 0xFF7FBAFF : 0xFF2B3C52));
        b.setTextColor(active ? 0xFFFFFFFF : 0xFFC6D5E8);
        if (active) b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        else b.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
    }

    private void updateChips() {
        for (int i = 0; i < 3; i++) {
            String t = i == 0 ? "day" : (i == 1 ? "night" : "purple");
            styleChip(themeChips[i], t.equals(previewTheme));
        }
        chipNav.setText(showNav ? "导航卡 ✓" : "导航卡 ✗");
        chipLyric.setText(showLyric ? "歌词 ✓" : "歌词 ✗");
        chipMode.setText("模式：" + ("ECO".equals(previewMode) ? "经济" : ("STD".equals(previewMode) ? "标准" : "运动")));
        styleChip(chipNav, showNav);
        styleChip(chipLyric, showLyric);
        styleChip(chipMode, true);
        for (int i = 0; i < 4; i++) styleChip(tabButtons[i], tabsVisible == i);
    }

    private int tabsVisible = 0;
    private void showTab(int idx) {
        tabsVisible = idx;
        for (int i = 0; i < 4; i++) if (panels[i] != null) panels[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
        updateChips();
    }

    private LinearLayout panel(String title) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(rr(0xFF101A29, 16, 0xFF203149, 1));
        l.setPadding(dp(12), dp(10), dp(12), dp(14));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View bar = new View(this);
        bar.setBackground(rr(0xFF4DA3FF, 2, 0, 0));
        head.addView(bar, new LinearLayout.LayoutParams(dp(4), dp(16)));
        TextView h = tv(title, 18, 0xFFEAF2FF, true);
        h.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, -2, 1f);
        hlp.setMargins(dp(8), 0, 0, 0);
        head.addView(h, hlp);
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(-1, -2);
        headLp.setMargins(0, 0, 0, dp(8));
        l.addView(head, headLp);
        return l;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(2), 0, dp(2));
        r.setLayoutParams(lp);
        return r;
    }

    private void addRow(LinearLayout parent, View v, float weight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, weight);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        parent.addView(v, lp);
    }

    private void addFull(LinearLayout parent, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(2), 0, dp(2));
        parent.addView(v, lp);
    }

    private TextView note(String s) {
        TextView t = tv(s, 14, 0xFF8FA6C0, false);
        t.setPadding(dp(2), dp(3), dp(2), dp(5));
        t.setLineSpacing(0, 1.28f);
        return t;
    }

    // ---------------- tab 0 wallpaper
    private View buildWallpaperTab() {
        LinearLayout l = panel("壁纸工坊 · 1280×480");
        addFull(l, note("选择本地图片后自动裁切缩放为 1280×480。夜间壁纸会在固件内再叠加护眼暗层和底部渐暗蒙版。"));
        LinearLayout r1 = row();
        addRow(r1, button("选择白天壁纸", () -> pickImage(REQ_DAY)), 0.55f);
        tvDayName = tv("内置默认", 13, 0xFF9FB3D1, false);
        addRow(r1, tvDayName, 0.45f);
        addFull(l, r1);

        LinearLayout r2 = row();
        addRow(r2, button("选择夜间壁纸", () -> pickImage(REQ_NIGHT)), 0.55f);
        tvNightName = tv("内置默认", 13, 0xFF9FB3D1, false);
        addRow(r2, tvNightName, 0.45f);
        addFull(l, r2);

        LinearLayout r3 = row();
        addRow(r3, button("单图生成日/夜", () -> pickImage(REQ_SINGLE)), 0.55f);
        addRow(r3, button("恢复内置", () -> resetWallpapers()), 0.45f);
        addFull(l, r3);

        LinearLayout rd = row();
        addRow(rd, tv("夜间暗度", 13, 0xFFB9C7DA, false), 0.28f);
        sbDim = new SeekBar(this);
        sbDim.setProgressTintList(ColorStateList.valueOf(0xFF4DA3FF));
        sbDim.setThumbTintList(ColorStateList.valueOf(0xFF7FBAFF));
        sbDim.setMax(70);
        sbDim.setProgress(sp.getInt("night_dim", 35));
        nightDim = sbDim.getProgress();
        tvDimVal = tv(nightDim + "%", 13, 0xFFB9C7DA, false);
        sbDim.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                nightDim = progress;
                tvDimVal.setText(progress + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                sp.edit().putInt("night_dim", nightDim).apply();
            }
        });
        addRow(rd, sbDim, 0.57f);
        addRow(rd, tvDimVal, 0.15f);
        addFull(l, rd);
        addFull(l, note("提示：修改壁纸后可在「固件安全」页生成升级包。实时预览使用当前选择的壁纸。"));
        return l;
    }

    // ---------------- tab 1 icons & car
    private View buildIconCarTab() {
        LinearLayout l = panel("驾驶模式图标 & 30 件套车模");
        addFull(l, note("基础包已内置 16 张高精动漫模式图标（经济/标准/运动 × EV/HPEV × 日/夜，含 ECO1）。只有手动选择本地图标时，才覆盖对应模式的图标。"));
        LinearLayout r1 = row();
        addRow(r1, button("选择经济图标", () -> pickImage(REQ_ICON_ECO)), 0.55f);
        tvIconEco = tv("内置高精", 13, 0xFF9FB3D1, false);
        addRow(r1, tvIconEco, 0.45f);
        addFull(l, r1);
        LinearLayout r2 = row();
        addRow(r2, button("选择标准图标", () -> pickImage(REQ_ICON_STD)), 0.55f);
        tvIconStd = tv("内置高精", 13, 0xFF9FB3D1, false);
        addRow(r2, tvIconStd, 0.45f);
        addFull(l, r2);
        LinearLayout r3 = row();
        addRow(r3, button("选择运动图标", () -> pickImage(REQ_ICON_SPT)), 0.55f);
        tvIconSpt = tv("内置高精", 13, 0xFF9FB3D1, false);
        addRow(r3, tvIconSpt, 0.45f);
        addFull(l, r3);

        LinearLayout r4 = row();
        addRow(r4, button("选择车模文件夹(30张)", () -> pickNomCarFolder()), 0.55f);
        addRow(r4, button("载入内置示例", () -> loadBuiltinNomCar()), 0.45f);
        addFull(l, r4);
        tvCarStatus = tv("车模：未导入（保持原厂）", 13, 0xFF9FB3D1, false);
        addFull(l, tvCarStatus);
        addFull(l, note("车模由 30 张散图层组成（车门/尾门/转向灯/刹车灯/远光近光/雾灯/倒车灯等）。选择文件夹后按同名同尺寸覆盖，缺一张或尺寸不符会拒绝替换。"));
        return l;
    }

    // ---------------- tab 2 live bridge
    private View buildBridgeTab() {
        LinearLayout l = panel("实时联动 · 连接与自动化");
        LinearLayout rconn = row();
        addRow(rconn, tv("IP", 13, 0xFFB9C7DA, false), 0.12f);
        etHost = new EditText(this);
        etHost.setText(sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST));
        etHost.setTextSize(12); etHost.setTextColor(Color.WHITE);
        etHost.setInputType(InputType.TYPE_CLASS_TEXT);
        styleInput(etHost);
        etHost.setContentDescription("仪表 IP 地址");
        addRow(rconn, etHost, 0.62f);
        etPort = new EditText(this);
        etPort.setText(String.valueOf(sp.getInt(ThemeState.KEY_PORT, Protocol.DEFAULT_PORT)));
        etPort.setTextSize(12); etPort.setTextColor(Color.WHITE);
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        styleInput(etPort);
        etPort.setContentDescription("仪表端口");
        addRow(rconn, etPort, 0.26f);
        addFull(l, rconn);

        LinearLayout rsrc = row();
        addRow(rsrc, tv("源IP", 13, 0xFFB9C7DA, false), 0.15f);
        etSrc = new EditText(this);
        etSrc.setText(sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP));
        etSrc.setTextSize(12); etSrc.setTextColor(Color.WHITE);
        styleInput(etSrc);
        etSrc.setContentDescription("本地源 IP 地址");
        addRow(rsrc, etSrc, 0.53f);
        addRow(rsrc, button("保存并重连", () -> saveConnection()), 0.32f);
        addFull(l, rsrc);

        tvHealth = tv("链路统计：-", 12, 0xFF8FA6C0, false);
        addFull(l, tvHealth);
        refreshHealth();

        CheckBox cbPreferRev = new CheckBox(this);
        cbPreferRev.setText("优先使用反向通道 10004（实验；默认走稳定 10003）");
        styleCheckBox(cbPreferRev);
        cbPreferRev.setChecked(sp.getBoolean("prefer_reverse", false));
        cbPreferRev.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (loadingUi) return;
            sp.edit().putBoolean("prefer_reverse", isChecked).apply();
            ReverseChannel.get().setPreferReverse(isChecked);
            if (sender != null) sender.invalidateCache();
            log("主通道偏好已切换: " + (isChecked ? "优先 10004 (收到心跳后切换)" : "稳定 10003"));
            refreshHealth();
        });
        addFull(l, cbPreferRev);

        cbAmap = check("高德车机版广播导航联动", ThemeState.KEY_AMAP_NAV, true);
        cbBt = check("蓝牙 AVRCP / 媒体会话歌词联动", ThemeState.KEY_BT_LYRICS, true);
        cbDate = check("日期自动同步到仪表（含星期）", ThemeState.KEY_SYNC_DATE, true);
        addFull(l, cbAmap); addFull(l, cbBt); addFull(l, cbDate);
        addFull(l, buildDayNightPicker());

        LinearLayout rnotif = row();
        addRow(rnotif, button("ADB 一键暴力授权", () -> {
            PermissionAutoGrant.ensureNow(this, (ok, msg) -> {
                toast(msg);
                log("权限: " + msg);
                refreshHealth();
            });
        }), 0.50f);
        addRow(rnotif, button("复制 ADB 全权命令", () -> {
            String cmd = PermissionAutoGrant.adbGrantOneLiner();
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("clusterpad_adb", cmd));
                toast("已复制 ADB 全权命令（执行一次即可永久开启通知+无障碍+自愈权限）");
            } catch (Exception e) {
                toast("复制失败: " + e.getMessage());
            }
            log("ADB 全权命令已复制");
        }), 0.50f);
        addFull(l, rnotif);

        addFull(l, note("手动同步（只发送真实数据，不预设任何导航/歌词示例）："));
        LinearLayout rtest = row();
        addRow(rtest, button("同步当前日期", () -> sendDate(ThemeState.todayLabel())), 0.5f);
        addRow(rtest, button("应用当前主题配色", () -> { if (sender != null) ThemeState.applyCurrent(sender, this); }), 0.5f);
        addFull(l, rtest);
        LinearLayout rlyric = row();
        addRow(rlyric, button("搜索当前歌词候选", () -> searchLyricCandidates()), 0.52f);
        addRow(rlyric, button("打开无障碍设置", () -> {
            try { startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
            catch (Exception e) { toast("无法打开无障碍设置: " + e.getMessage()); }
        }), 0.48f);
        addFull(l, rlyric);
        LinearLayout roff = row();
        addRow(roff, button("歌词 -0.5s", () -> adjustLyricOffset(-500)), 0.30f);
        addRow(roff, button("歌词 +0.5s", () -> adjustLyricOffset(500)), 0.30f);
        tvLyricOffset = tv("偏移 0.0s", 13, 0xFFB9C7DA, false);
        addRow(roff, tvLyricOffset, 0.40f);
        addFull(l, roff);
        updateLyricOffsetLabel();

        LinearLayout rlf = row();
        addRow(rlf, tv("歌词字号", 13, 0xFFB9C7DA, false), 0.22f);
        sbLyricFont = new SeekBar(this);
        sbLyricFont.setProgressTintList(ColorStateList.valueOf(0xFF4DA3FF));
        sbLyricFont.setThumbTintList(ColorStateList.valueOf(0xFF7FBAFF));
        sbLyricFont.setMax(28);
        sbLyricFont.setProgress(UiStyle.lyricFont(this) - 16);
        tvLyricFontVal = tv(UiStyle.lyricFont(this) + "px", 13, 0xFFB9C7DA, false);
        sbLyricFont.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = 16 + progress;
                tvLyricFontVal.setText(v + "px");
                preview.setStyle(v, UiStyle.navFont(MainActivity.this), UiStyle.lyricLines(MainActivity.this));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                int v = 16 + seekBar.getProgress();
                sp.edit().putInt(UiStyle.KEY_LYRIC_FONT, v).apply();
                UiStyle.sendLyricStyleForce(MainActivity.this);
                log("歌词字号: " + v + "px");
            }
        });
        addRow(rlf, sbLyricFont, 0.58f);
        addRow(rlf, tvLyricFontVal, 0.20f);
        addFull(l, rlf);

        LinearLayout rnf = row();
        addRow(rnf, tv("导航字号", 13, 0xFFB9C7DA, false), 0.22f);
        sbNavFont = new SeekBar(this);
        sbNavFont.setProgressTintList(ColorStateList.valueOf(0xFF4DA3FF));
        sbNavFont.setThumbTintList(ColorStateList.valueOf(0xFF7FBAFF));
        sbNavFont.setMax(24);
        sbNavFont.setProgress(UiStyle.navFont(this) - 16);
        tvNavFontVal = tv(UiStyle.navFont(this) + "px", 13, 0xFFB9C7DA, false);
        sbNavFont.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = 16 + progress;
                tvNavFontVal.setText(v + "px");
                preview.setStyle(UiStyle.lyricFont(MainActivity.this), v, UiStyle.lyricLines(MainActivity.this));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                int v = 16 + seekBar.getProgress();
                sp.edit().putInt(UiStyle.KEY_NAV_FONT, v).apply();
                UiStyle.sendNavStyleForce(MainActivity.this);
                log("导航字号: " + v + "px");
            }
        });
        addRow(rnf, sbNavFont, 0.58f);
        addRow(rnf, tvNavFontVal, 0.20f);
        addFull(l, rnf);

        LinearLayout rop = row();
        addRow(rop, tv("歌词透明度", 13, 0xFFB9C7DA, false), 0.22f);
        sbLyricOpacity = new SeekBar(this);
        sbLyricOpacity.setProgressTintList(ColorStateList.valueOf(0xFF4DA3FF));
        sbLyricOpacity.setThumbTintList(ColorStateList.valueOf(0xFF7FBAFF));
        sbLyricOpacity.setMax(90);
        sbLyricOpacity.setProgress(UiStyle.lyricOpacity(this) - 10);
        tvLyricOpacityVal = tv(UiStyle.lyricOpacity(this) + "%", 13, 0xFFB9C7DA, false);
        sbLyricOpacity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = 10 + progress;
                tvLyricOpacityVal.setText(v + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                int v = 10 + sbLyricOpacity.getProgress();
                sp.edit().putInt(UiStyle.KEY_LYRIC_OPACITY, v).apply();
                if (sender != null) sender.sendAllForce(UiStyle.opacityFrames(MainActivity.this));
                log("歌词透明度: " + v + "%");
            }
        });
        addRow(rop, sbLyricOpacity, 0.58f);
        addRow(rop, tvLyricOpacityVal, 0.20f);
        addFull(l, rop);

        cbLyricLines = new CheckBox(this);
        cbLyricLines.setText("显示 5 行歌词（关闭为 3 行）");
        styleCheckBox(cbLyricLines);
        cbLyricLines.setChecked(UiStyle.lyricLines(this) == 5);
        cbLyricLines.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (loadingUi) return;
            sp.edit().putBoolean(UiStyle.KEY_LYRIC_FIVE, isChecked).apply();
            preview.setStyle(UiStyle.lyricFont(this), UiStyle.navFont(this), isChecked ? 5 : 3);
            UiStyle.sendLyricStyleForce(this);
            log("歌词行数: " + (isChecked ? 5 : 3) + "（已实时下发）");
        });
        addFull(l, cbLyricLines);

        addLayoutTuning(l);
        addDynWidgets(l);
        addStreamSection(l);

        addFull(l, note("导航联动优先级：内置地图 AIDL / 高德广播 / 其他地图广播 → 无障碍读屏 → 通用通知兜底；歌词支持网易云/QQ音乐/LRCLIB 多源匹配、手动候选选择、字号/行数实时下发与毫秒级偏移，本地缓存 7 天。"));
        return l;
    }

    // ---------------- screen mirror experiment (instrument = display, head unit = body) ----------------
    private void addStreamSection(LinearLayout l) {
        addFull(l, tv("投屏实验（中控 → 仪表镜像）", 14, 0xFF7FC1FF, true));
        LinearLayout rs = row();
        addRow(rs, button("开始推流", this::startMirror), 0.5f);
        addRow(rs, button("停止推流", () -> StreamingController.stop(this)), 0.5f);
        addFull(l, rs);
        tvStreamStats = tv("帧率 - · 已发 0 · 丢 0", 12, 0xFF9FB3D1, false);
        addFull(l, tvStreamStats);
        addFull(l, note("中控屏幕实时镜像到仪表全屏（RGB565 裸帧，仪表零解码、纯内存拷贝），用于实测传输帧率上限。推流时文字浮层自动隐藏、停止后恢复；触摸等操作都在中控屏完成。"));
    }

    private void startMirror() {
        if (!ReverseChannel.get().isActive()) {
            toast("需反向通道在线（仪表已连入 10004）");
            return;
        }
        mirrorPending = true;
        try {
            startActivityForResult(StreamingController.consentIntent(this), REQ_MIRROR);
        } catch (Exception e) {
            mirrorPending = false;
            toast("无法发起投屏授权: " + e.getMessage());
        }
    }

    private void onMirrorStats(double fps, long sent, long dropped, String note) {
        if (tvStreamStats == null) return;
        String head = fps > 0 ? String.format(Locale.US, "帧率 %.1f fps", fps) : (note.isEmpty() ? "推流中…" : note);
        tvStreamStats.setText(head + " · 已发 " + sent + " · 丢 " + dropped);
    }

    private void updateLyricOffsetLabel() {
        if (tvLyricOffset == null) return;
        int ms = sp.getInt("lyric_offset_ms", 0);
        String s = ms == 0 ? "偏移 0.0s" : String.format(Locale.US, "偏移 %+.1fs", ms / 1000f);
        tvLyricOffset.setText(s);
    }

    // ---------------- day/night mode (follow the head unit signal, or force) ----------------
    private RadioGroup rgDayNight;
    private RadioButton rbFollowCar, rbForceDay, rbForceNight;

    private View buildDayNightPicker() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView cap = tv("日夜模式（默认跟随车机大灯信号）", 14, 0xFF7FC1FF, true);
        box.addView(cap, new LinearLayout.LayoutParams(-1, -2));
        rgDayNight = new RadioGroup(this);
        rgDayNight.setOrientation(RadioGroup.HORIZONTAL);
        rbFollowCar = new RadioButton(this);
        rbFollowCar.setText("跟随车机");
        styleCheckBox(rbFollowCar);
        rbForceDay = new RadioButton(this);
        rbForceDay.setText("白天（深色文字）");
        styleCheckBox(rbForceDay);
        rbForceNight = new RadioButton(this);
        rbForceNight.setText("夜间（白色文字）");
        styleCheckBox(rbForceNight);
        rgDayNight.addView(rbFollowCar);
        rgDayNight.addView(rbForceDay);
        rgDayNight.addView(rbForceNight);
        String m = sp.getString(ThemeState.KEY_THEME_MODE, ThemeState.THEME_MODE_AUTO);
        if (ThemeState.THEME_MODE_DAY.equals(m)) rbForceDay.setChecked(true);
        else if (ThemeState.THEME_MODE_NIGHT.equals(m)) rbForceNight.setChecked(true);
        else if (ThemeState.THEME_MODE_PURPLE.equals(m)) rbFollowCar.setChecked(true);
        else rbFollowCar.setChecked(true);
        rgDayNight.setOnCheckedChangeListener((group, checkedId) -> {
            if (loadingUi) return;
            String mode = checkedId == rbForceDay.getId() ? ThemeState.THEME_MODE_DAY
                    : checkedId == rbForceNight.getId() ? ThemeState.THEME_MODE_NIGHT
                    : ThemeState.THEME_MODE_AUTO;
            sp.edit().putString(ThemeState.KEY_THEME_MODE, mode).apply();
            applyDayNightMode();
        });
        box.addView(rgDayNight, new LinearLayout.LayoutParams(-1, -2));
        box.addView(note("跟随车机 = 读取车机系统日夜信号自动切换（白天深色文字 / 夜间白色文字）；切换即时下发配色，无需刷机。"));
        return box;
    }

    private void refreshDayNightPicker() {
        if (rgDayNight == null || loadingUi) return;
        loadingUi = true;
        String m = sp.getString(ThemeState.KEY_THEME_MODE, ThemeState.THEME_MODE_AUTO);
        if (ThemeState.THEME_MODE_DAY.equals(m)) rbForceDay.setChecked(true);
        else if (ThemeState.THEME_MODE_NIGHT.equals(m)) rbForceNight.setChecked(true);
        else rbFollowCar.setChecked(true);
        loadingUi = false;
    }

    private void applyDayNightMode() {
        String t = ThemeState.effectiveTheme(this);
        previewTheme = t;
        preview.setTheme(t);
        if (sender != null) {
            ThemeState.applyCurrent(sender, this);
            sendDate(ThemeState.todayLabel());
        }
        updateChips();
        log("日夜模式: " + t + (ThemeState.isFollowSystem(this) ? "（跟随车机信号）" : "（手动指定）"));
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (ThemeState.isFollowSystem(this) && sender != null) {
            ui.post(() -> applyDayNightMode());
        }
    }

    // ---------------- live widget geometry tuning (subtype 8) ----------------
    private Spinner spGeoWidget, spDynType, spDynParent;
    private EditText etGeoX, etGeoY, etGeoW, etGeoH, etDynName;
    private TextView tvDynAck, tvHealth, tvStreamStats;
    private boolean mirrorPending;
    private int dynReqId = 0, dynSeq = 0;

    private void addLayoutTuning(LinearLayout l) {
        addFull(l, tv("布局微调（实时生效，无需刷机）", 14, 0xFF7FC1FF, true));
        LinearLayout rw = row();
        addRow(rw, tv("控件", 13, 0xFFB9C7DA, false), 0.14f);
        spGeoWidget = new Spinner(this);
        int[] ids = GeometryStore.ids();
        String[] names = new String[ids.length];
        for (int i = 0; i < ids.length; i++) names[i] = GeometryStore.name(ids[i]);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spGeoWidget.setAdapter(ad);
        spGeoWidget.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                fillGeoFields(GeometryStore.ids()[position]);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        addRow(rw, spGeoWidget, 0.40f);
        addRow(rw, button("恢复默认", () -> {
            int id = selGeoId();
            GeometryStore.clear(this, id);
            GeometryStore.sendDefault(this, sender, id);
            fillGeoFields(id);
            log("已恢复默认布局: " + GeometryStore.name(id));
        }), 0.23f);
        addRow(rw, button("全部默认", () -> {
            for (int id : GeometryStore.ids()) {
                GeometryStore.clear(this, id);
                GeometryStore.sendDefault(this, sender, id);
            }
            fillGeoFields(selGeoId());
            log("已全部恢复默认布局");
        }), 0.23f);
        addFull(l, rw);

        LinearLayout rg1 = row();
        etGeoX = numField();
        etGeoY = numField();
        etGeoW = numField();
        etGeoH = numField();
        addRow(rg1, labeledField("X", etGeoX), 0.25f);
        addRow(rg1, labeledField("Y", etGeoY), 0.25f);
        addRow(rg1, labeledField("宽", etGeoW), 0.25f);
        addRow(rg1, labeledField("高", etGeoH), 0.25f);
        addFull(l, rg1);
        addFull(l, button("应用几何（X/Y 为 -1 表示不改变位置）", this::applyGeometry));
        addFull(l, note("坐标为仪表屏像素；歌词行坐标相对于歌词容器。修改立即下发并记住，下次连接自动重放。"));
        fillGeoFields(GeometryStore.ids()[0]);
    }

    private EditText numField() {
        EditText e = new EditText(this);
        e.setTextSize(12);
        e.setTextColor(Color.WHITE);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        styleInput(e);
        return e;
    }

    private View labeledField(String label, EditText e) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = tv(label, 12, 0xFFB9C7DA, false);
        r.addView(t, new LinearLayout.LayoutParams(-2, -2));
        e.setTag(label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2, 1f);
        lp.setMargins(dp(2), 0, 0, 0);
        r.addView(e, lp);
        return r;
    }

    private int selGeoId() {
        return GeometryStore.ids()[Math.max(0, spGeoWidget.getSelectedItemPosition())];
    }

    private void fillGeoFields(int id) {
        int[] g = GeometryStore.get(this, id);
        if (g == null) g = UiStyle.defaultGeometry(id);
        if (g == null) return;
        etGeoX.setText(String.valueOf(g[0]));
        etGeoY.setText(String.valueOf(g[1]));
        etGeoW.setText(String.valueOf(g[2]));
        etGeoH.setText(String.valueOf(g[3]));
    }

    private int fieldVal(EditText e, int def) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Exception ex) {
            return def;
        }
    }

    private void applyGeometry() {
        if (sender == null) { toast("未连接仪表"); return; }
        int id = selGeoId();
        int x = fieldVal(etGeoX, -1), y = fieldVal(etGeoY, -1);
        int w = fieldVal(etGeoW, 0), h = fieldVal(etGeoH, 0);
        if (w <= 0 || h <= 0) { toast("宽高必须大于 0"); return; }
        sender.send(Protocol.setGeometry(id, x, y, w, h));
        GeometryStore.save(this, id, x, y, w, h);
        log("几何已下发: " + GeometryStore.name(id) + " → " + x + "," + y + " " + w + "x" + h);
    }

    // ---------------- dynamic widget activation (subtype 9, up to 8 live widgets) ----------------
    private void addDynWidgets(LinearLayout l) {
        addFull(l, tv("动态控件（最多 8 个 · 实时生效）", 14, 0xFF7FC1FF, true));
        LinearLayout rd = row();
        addRow(rd, tv("类型", 13, 0xFFB9C7DA, false), 0.12f);
        spDynType = new Spinner(this);
        ArrayAdapter<String> td = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new String[]{"文本 (label)", "容器 (view)", "图片 (image)"});
        td.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spDynType.setAdapter(td);
        addRow(rd, spDynType, 0.30f);
        addRow(rd, tv("父容器", 13, 0xFFB9C7DA, false), 0.14f);
        spDynParent = new Spinner(this);
        int[] ids = GeometryStore.ids();
        String[] pnames = new String[ids.length];
        for (int i = 0; i < ids.length; i++) pnames[i] = GeometryStore.name(ids[i]);
        ArrayAdapter<String> pd = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, pnames);
        pd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spDynParent.setAdapter(pd);
        addRow(rd, spDynParent, 0.30f);
        addFull(l, rd);
        LinearLayout rd2 = row();
        addRow(rd2, tv("名称", 13, 0xFFB9C7DA, false), 0.12f);
        etDynName = new EditText(this);
        etDynName.setTextSize(12);
        etDynName.setTextColor(Color.WHITE);
        etDynName.setInputType(InputType.TYPE_CLASS_TEXT);
        styleInput(etDynName);
        etDynName.setText("dyn1");
        addRow(rd2, etDynName, 0.42f);
        addRow(rd2, button("创建（用上方坐标）", this::createDynWidget), 0.30f);
        addRow(rd2, button("释放", this::releaseDynWidget), 0.16f);
        addFull(l, rd2);
        tvDynAck = tv("同名的重复创建会自动复用已分配的控件号", 12, 0xFF9FB3D1, false);
        addFull(l, tvDynAck);
        addFull(l, note("创建后即可在「布局微调」的控件列表里看到 动态1~动态8，文字/颜色/字号/几何全部实时下发；释放后槽位可复用。"));
    }

    private int lastDynId = -1;

    private void releaseDynWidget() {
        if (sender == null) { toast("未连接仪表"); return; }
        if (lastDynId < Protocol.ID_DYN1 || lastDynId > Protocol.ID_DYN8) {
            toast("当前没有可释放的动态控件");
            return;
        }
        sender.send(Protocol.releaseWidget(lastDynId));
        log("已释放动态控件 #" + lastDynId);
        tvDynAck.setText("已释放控件 #" + lastDynId);
        lastDynId = -1;
    }

    private void createDynWidget() {
        if (sender == null) { toast("未连接仪表"); return; }
        int type = Math.max(0, spDynType.getSelectedItemPosition()) + 1; // 1 label / 2 view / 3 image
        int parentId = GeometryStore.ids()[Math.max(0, spDynParent.getSelectedItemPosition())];
        int x = fieldVal(etGeoX, 40), y = fieldVal(etGeoY, 40);
        int w = fieldVal(etGeoW, 200), h = fieldVal(etGeoH, 40);
        String name = etDynName.getText().toString().trim();
        if (name.isEmpty()) name = "dyn" + (++dynSeq);
        int req = ++dynReqId;
        sender.send(Protocol.createWidget(req, parentId, type, x, y, w, h, name));
        tvDynAck.setText("已发送创建请求 #" + req + "，等待仪表确认…");
        pollCreateAck(req, 0);
        log("动态控件请求: " + name + " parent=" + GeometryStore.name(parentId));
    }

    private void pollCreateAck(final int req, final int n) {
        if (n >= 12) {
            tvDynAck.setText("未收到仪表确认（请确认仪表已升级到最新固件且反向通道在线）");
            return;
        }
        ui.postDelayed(() -> {
            String ack = ReverseChannel.get().lastCreateAck();
            if (ack.contains("reqId=" + req)) {
                lastDynId = parseAckWidgetId(ack);
                tvDynAck.setText("仪表确认: " + ack + "（可在「布局微调」中调整它）");
            } else {
                pollCreateAck(req, n + 1);
            }
        }, 250);
    }

    private static int parseAckWidgetId(String ack) {
        try {
            String[] p = ack.split("widgetId=");
            return Integer.parseInt(p[1].trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private void adjustLyricOffset(int deltaMs) {
        int cur = sp.getInt("lyric_offset_ms", 0);
        int nv = Math.max(-10000, Math.min(10000, cur + deltaMs));
        sp.edit().putInt("lyric_offset_ms", nv).apply();
        updateLyricOffsetLabel();
        log("歌词偏移: " + (nv >= 0 ? "+" : "") + (nv / 1000f) + "s");
    }

    private void searchLyricCandidates() {
        final String key = sp.getString("current_song_key", "");
        final String title = sp.getString("current_song_title", "");
        final String artist = sp.getString("current_song_artist", "");
        final long dur = sp.getLong("current_song_duration", 0L);
        if (key.isEmpty() || title.isEmpty()) { toast("当前没有正在播放的歌曲"); return; }
        log("搜索歌词候选: " + title + " - " + artist);
        toast("正在搜索歌词候选…");
        io.execute(() -> {
            final List<LyricProviders.Candidate> list;
            try {
                list = LyricProviders.searchAll(title, artist, dur);
            } catch (Exception e) {
                AppLog.log(this, "LYRIC", "搜索候选失败: " + e.getMessage());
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
        box.setPadding(dp(16), dp(12), dp(16), dp(8));
        box.addView(tv("歌词候选: " + title + (artist.isEmpty() ? "" : " - " + artist), 15, 0xFFEAF2FF, true));
        box.addView(tv("选择后会覆盖自动匹配；可随时恢复自动匹配。", 12, 0xFF8FA6C0, false));

        ScrollView sv = new ScrollView(this);
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);

        final AlertDialog[] holder = new AlertDialog[1];
        Button autoBtn = button("恢复自动匹配（清除手动选择）", () -> {
            sp.edit().remove(LyricProviders.prefKey(songKey))
                    .putLong("lyric_choice_ver", System.currentTimeMillis()).apply();
            log("已清除手动歌词，恢复自动匹配");
            toast("已恢复自动匹配");
            if (holder[0] != null) holder[0].dismiss();
        });
        listBox.addView(autoBtn);
        if (list.isEmpty()) {
            listBox.addView(tv("没有找到同步歌词候选。可切歌后重试，或检查网络连接。", 13, 0xFF9FB3D1, false));
        } else {
            for (final LyricProviders.Candidate c : list) {
                String label = c.source + " · " + c.title;
                if (c.artist != null && !c.artist.isEmpty()) label += " - " + c.artist;
                label += "  [" + c.lines + "行]";
                Button item = button(label, () -> {
                    sp.edit().putString(LyricProviders.prefKey(songKey), c.lyric)
                            .putLong("lyric_choice_ver", System.currentTimeMillis()).apply();
                    String msg = "已选择 " + c.source + " 歌词: " + c.title + " [" + c.lines + "行]";
                    AppLog.log(this, "LYRIC", msg);
                    log(msg);
                    toast("已应用所选歌词");
                    if (holder[0] != null) holder[0].dismiss();
                });
                listBox.addView(item);
            }
        }
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));
        AlertDialog dlg = new AlertDialog.Builder(this).setView(box)
                .setNegativeButton("关闭", null).create();
        holder[0] = dlg;
        dlg.show();
        try {
            dlg.getWindow().setBackgroundDrawable(rr(0xFF101A29, 16, 0xFF3B82F6, 1));
            if (dlg.getButton(AlertDialog.BUTTON_NEGATIVE) != null)
                dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(0xFF7FC1FF);
        } catch (Throwable ignored) {}
    }

    private CheckBox check(String text, String key, boolean def) {
        CheckBox c = new CheckBox(this);
        c.setText(text);
        styleCheckBox(c);
        c.setChecked(sp.getBoolean(key, def));
        c.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (loadingUi) return;
            sp.edit().putBoolean(key, isChecked).apply();
            if (ThemeState.KEY_THEME_AUTO.equals(key) && isChecked) {
                String t = ThemeState.effectiveTheme(this);
                previewTheme = t; preview.setTheme(t); updateChips();
            }
            if (ThemeState.KEY_SYNC_DATE.equals(key) && isChecked) sendDate(ThemeState.todayLabel());
        });
        return c;
    }

    // ---------------- tab 3 firmware safety
    private View buildFirmwareTab() {
        LinearLayout l = panel("刷写仪表 · 3 步完成");

        LinearLayout guide = new LinearLayout(this);
        guide.setOrientation(LinearLayout.VERTICAL);
        guide.setBackground(rr(0xFF102A4A, 14, 0xFF3B82F6, 1));
        guide.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView gTitle = tv("照下面 3 步操作即可", 17, 0xFFEAF2FF, true);
        TextView gBody = tv("① 点蓝色按钮「生成升级包并检查」\n② 勾选 P 档确认，等 5 秒倒计时\n③ 全部变绿后，点「开始刷写到仪表」", 15, 0xFFD6E6FF, false);
        gBody.setLineSpacing(0, 1.4f);
        gBody.setPadding(0, dp(6), 0, 0);
        guide.addView(gTitle); guide.addView(gBody);
        addFull(l, guide);

        LinearLayout rbase = row();
        addRow(rbase, button("纯资源包", () -> useBuiltinBase("assets")), 0.27f);
        addRow(rbase, button("动态包", () -> useBuiltinBase("full")), 0.27f);
        addRow(rbase, button("原厂包", () -> useBuiltinBase("stock")), 0.23f);
        addRow(rbase, button("外部…", () -> pickAny(REQ_BASE)), 0.23f);
        addFull(l, rbase);
        tvBase = tv("基础固件载入中…", 13, 0xFF9FB3D1, false);
        addFull(l, tvBase);

        RadioGroup rg = new RadioGroup(this);
        rg.setOrientation(RadioGroup.HORIZONTAL);
        rbAssets = new RadioButton(this);
        rbAssets.setText("纯资源安全包");
        styleCheckBox(rbAssets);
        rbFull = new RadioButton(this);
        rbFull.setText("完整动态包");
        styleCheckBox(rbFull);
        rg.addView(rbAssets); rg.addView(rbFull);
        rbFull.setChecked(true);
        rg.setOnCheckedChangeListener((group, checkedId) -> {
            if (loadingUi) return;
            final String target = checkedId == rbAssets.getId() ? "assets-only" : "full";
            expectedMode = target;
            renderPreviewState();
            File curBase = new File(getFilesDir(), "base_update.bin");
            boolean baseIsFull = curBase.isFile() && !BackupManager.isStockFirmware(curBase);
            boolean wantFull = "full".equals(target);
            if (curBase.isFile() && baseIsFull != wantFull) {
                log("模式切换为 " + target + "，正在切换匹配的内置底包…");
                useBuiltinBase(wantFull ? "full" : "assets");
            } else {
                lastZip = null;
                lastReport = null;
                if (btnFlash != null) btnFlash.setEnabled(false);
                if (pbUpgrade != null) pbUpgrade.setProgress(0);
                renderGateSummary(null);
                if (tvProgress != null) tvProgress.setText("已切换模式: " + target + "，请重新生成升级包并体检");
            }
        });
        addFull(l, rg);
        addFull(l, note("纯资源包 = 只换壁纸/车模/图标，不改代码；完整动态包 = 额外启用自定义导航卡、歌词、日期。选择模式会自动切换对应的内置底包。"));

        addFull(l, note("提示：已内置原厂备份，可随时点「恢复原厂」回退。"));
        LinearLayout rbuild = row();
        btnBuild = primaryButton("① 生成升级包并检查", () -> buildCustomPackage());
        btnBuild.setContentDescription("生成升级包并执行六项安全体检");
        addRow(rbuild, btnBuild, 1f);
        btnRollback = null;
        addFull(l, rbuild);

        gateContainer = new LinearLayout(this);
        gateContainer.setOrientation(LinearLayout.VERTICAL);
        addFull(l, gateContainer);
        renderGateSummary(null);

        cbConfirm = new CheckBox(this);
        cbConfirm.setText("② 已挂 P 档并拉紧手刹（无法读取车辆状态时必选，勾选后等 5 秒）");
        styleCheckBox(cbConfirm);
        cbConfirm.setContentDescription("安全状态确认复选框");
        cbConfirm.setOnCheckedChangeListener((buttonView, checked) -> {
            if (!checked) {
                confirmGen++;
                confirmReady = false;
                confirmCountdown = 0;
                tvConfirm.setText("");
                if (btnFlash != null) btnFlash.setEnabled(false);
                cbConfirm.setText("② 已挂 P 档并拉紧手刹（无法读取车辆状态时必选，勾选后等 5 秒）");
            } else {
                startConfirmCountdown();
            }
        });
        addFull(l, cbConfirm);
        tvConfirm = tv("", 14, 0xFF7FC1FF, false);
        addFull(l, tvConfirm);

        btnFlash = primaryButton("③ 开始刷写到仪表", () -> startUpgrade());
        styleButton(btnFlash, true, false);
        btnFlash.setBackground(btnState(0xFF2F7BFF, 0xFF1F5FD6, 12, 0xFF6FAEFF));
        btnFlash.setTextColor(0xFFFFFFFF);
        btnFlash.setContentDescription("开始刷写仪表固件");
        addFull(l, btnFlash);

        pbUpgrade = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pbUpgrade.setMax(100);
        pbUpgrade.setProgressTintList(ColorStateList.valueOf(0xFF4DA3FF));
        addFull(l, pbUpgrade);
        tvProgress = tv("", 13, 0xFFB9C7DA, false);
        addFull(l, tvProgress);

        LinearLayout rback = row();
        addRow(rback, button("导入原厂备份", () -> pickAny(REQ_BACKUP)), 0.55f);
        addRow(rback, dangerButton("恢复原厂", () -> startRollback()), 0.45f);
        addFull(l, rback);
        tvBackupStatus = tv("原厂备份：检查中…", 13, 0xFF9FB3D1, false);
        addFull(l, tvBackupStatus);

        addFull(l, note("详细体检报告（纯文本，可复制给 Agent 排查）："));
        tvSafety = new TextView(this);
        tvSafety.setTextSize(12);
        tvSafety.setTextColor(0xFFB9C7DA);
        tvSafety.setTypeface(Typeface.MONOSPACE);
        tvSafety.setBackground(rr(0xFF070D16, 10, 0xFF1B2A3D, 1));
        tvSafety.setPadding(dp(8), dp(6), dp(8), dp(6));
        tvSafety.setLineSpacing(0, 1.2f);
        tvSafety.setContentDescription("安全体检详细报告");
        tvSafety.setText("点击「① 生成升级包并检查」后，这里会显示详细体检报告。");
        addFull(l, tvSafety);
        LinearLayout rlog = row();
        addRow(rlog, button("查看日志", () -> showLogDialog()), 0.34f);
        addRow(rlog, button("复制诊断信息", () -> copyDiagnostics()), 0.36f);
        addRow(rlog, button("清空日志", () -> {
            AppLog.clear(this);
            logBuf.setLength(0);
            if (tvLog != null) tvLog.setText("");
            toast("日志已清空");
        }), 0.30f);
        addFull(l, rlog);
        refreshBackupStatus();
        String last = sp.getString(UpgradeService.KEY_LAST_RESULT, "");
        if (!last.isEmpty()) tvProgress.setText("上次： " + last);
        return l;
    }

    private void recheckLastPackage() {
        if (lastZip == null || !lastZip.isFile()) return;
        final String mode = rbAssets != null && rbAssets.isChecked() ? "assets-only" : "full";
        final File zip = lastZip;
        AppLog.log(this, "UI", "安全确认完成，重新执行 6 项体检: " + zip.getName());
        ui.post(() -> {
            tvProgress.setText("安全确认完成，正在重新体检…");
            if (btnFlash != null) btnFlash.setEnabled(false);
        });
        io.execute(() -> {
            try {
                SafetyGuard.Report report = SafetyGuard.inspect(this, zip, mode, true);
                String zipSha = BackupManager.sha256(zip);
                String updateSha = "";
                try {
                    File up = new File(zip.getParentFile(), "update.bin");
                    if (up.isFile()) updateSha = BackupManager.sha256(up);
                } catch (Exception ignored) {}
                report.lines.add("包 SHA-256: " + zipSha);
                report.lines.add("update.bin SHA-256: " + updateSha);
                for (String line : report.lines) AppLog.log(this, "SAFETY", line);
                writeSafetyReportJson(report, mode, zipSha, updateSha);
                ui.post(() -> {
                    lastReport = report;
                    renderGateSummary(report);
                    tvSafety.setText(report.summary());
                    btnFlash.setEnabled(report.ok);
                    tvProgress.setText(report.ok ? "体检全部通过，可以开始刷写" : "体检仍未通过，请查看上方项目");
                });
            } catch (Exception e) {
                AppLog.log(this, "SAFETY", "重新体检失败: " + e);
                ui.post(() -> tvProgress.setText("重新体检失败: " + e.getMessage()));
            }
        });
    }

    private void startConfirmCountdown() {
        confirmReady = false;
        confirmCountdown = 5;
        final int gen = ++confirmGen;
        tvConfirm.setText("安全确认倒计时 5 秒…");
        ui.post(new Runnable() {
            @Override public void run() {
                if (gen != confirmGen || !cbConfirm.isChecked()) return;
                if (confirmCountdown > 1) {
                    confirmCountdown--;
                    tvConfirm.setText("安全确认倒计时 " + confirmCountdown + " 秒…");
                    ui.postDelayed(this, 1000);
                } else {
                    confirmReady = true;
                    tvConfirm.setText("安全确认完成：已确认 P 档 + 手刹");
                    recheckLastPackage();
                }
            }
        });
    }

    // ------------------------------------------------------------ state loading
    private void selectTheme(String theme, boolean applyToCluster) {
        previewTheme = theme;
        preview.setTheme(theme);
        if (applyToCluster && sender != null) {
            sp.edit().putString(ThemeState.KEY_THEME_MODE, theme).apply();
            refreshDayNightPicker();
            ThemeState.apply(sender, theme);
            sendDate(ThemeState.todayLabel());
        }
        updateChips();
    }

    private void sendDate(String text) {
        if (sender == null) return;
        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(this));
        java.util.List<byte[]> f = new java.util.ArrayList<>(3);
        f.add(Protocol.setColor(Protocol.ID_DATE, p.date));
        f.add(Protocol.setText(Protocol.ID_DATE, text));
        f.add(Protocol.setVisible(Protocol.ID_DATE, true));
        sender.sendAllForce(f);
    }

    private void saveConnection() {
        String host = etHost.getText().toString().trim();
        int port;
        try { port = Integer.parseInt(etPort.getText().toString().trim()); } catch (Exception e) { port = 10003; }
        if (host.isEmpty()) host = Protocol.DEFAULT_HOST;
        String src = etSrc.getText().toString().trim();
        sp.edit().putString(ThemeState.KEY_HOST, host).putInt(ThemeState.KEY_PORT, port)
                .putString(ThemeState.KEY_SRC_IP, src).apply();
        ReverseChannel.get().updateAllowedHost(host);
        bindSender();
        ThemeState.applyCurrent(sender, this);
        sendDate(ThemeState.todayLabel());
        if (ReverseChannel.get().isActive() && !src.isEmpty()) {
            sender.send(Protocol.setReverseTarget(src, ReverseChannel.get().getPort()));
        }
        log("连接设置已保存: " + host + ":" + port + " 源=" + src);
    }

    private void refreshHealth() {
        if (tvHealth == null) return;
        ReverseChannel rev = ReverseChannel.get();
        String nl = PermissionAutoGrant.notificationStatusLabel(this);
        String acc = PermissionAutoGrant.accessibilityStatusLabel(this);
        String rej = rev.getLastRejectedPeer();
        String mode = rev.isPrimaryReady() ? "主:10004" : (rev.isPreferReverse() ? "主:10003(等10004心跳)" : "主:10003");
        if (sender == null) {
            tvHealth.setText("链路统计：未初始化 · " + mode + " · 通知:" + nl + " · 无障碍:" + acc);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(mode)
          .append(" · 已发 ").append(sender.getFramesSent())
          .append(" · 去重 ").append(sender.getFramesDeduped())
          .append(" · 丢弃 ").append(sender.getFramesDropped())
          .append(" · 反向:").append(rev.isActive()
                ? ("在线(b" + rev.getConnBeats() + " tx" + rev.getConnTxBytes() + " rx" + rev.getConnRxBytes() + ")")
                : "离线")
          .append(" · 通知:").append(nl)
          .append(" · 无障碍:").append(acc);
        if (!rej.isEmpty()) sb.append(" · 拒连:").append(rej);
        if (!rev.isPrimaryReady() && !sender.isConnected() && !sender.getLastError().isEmpty()) {
            sb.append(" · 10003:").append(sender.getLastError());
        }
        sb.append("\n").append(NavController.sourceSummary());
        tvHealth.setText(sb.toString());
    }

    private void bindSender() {
        if (sender != null) sender.setListener(null);
        sender = Protocol.fromPrefs(this);
        sender.setListener((connected, endpoint) -> ui.post(() -> {
            setConnPill(connected, endpoint);
            refreshHealth();
            // Full state replay is handled once by ClusterBridgeService.senderListener
            log(connected ? "仪表连接成功: " + endpoint : "仪表连接断开/失败: " + endpoint
                    + (sender.getLastError().isEmpty() ? "" : " (" + sender.getLastError() + ")"));
        }));
        setConnPill(sender.isConnected(), sender.endpoint());
        refreshHealth();
    }

    private void loadStateFromDisk() {
        previewTheme = ThemeState.effectiveTheme(this);
        preview.setTheme(previewTheme);
        preview.setDateText(ThemeState.todayLabel());
        Calendar cal = Calendar.getInstance();
        preview.setTimeText(String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE)));
        io.execute(() -> {
            // guaranteed factory recovery baseline: create from bundled stock image on first run
            boolean backupCreated = false;
            if (!BackupManager.hasValidBackup(this)) {
                File tmp = new File(getCacheDir(), "bundled_stock.tmp");
                try {
                    copyAssetToFile("base_stock_update.bin", tmp);
                    String err = SafetyGuard.validateStockUpdateFile(tmp);
                    if (err != null) throw new Exception(err);
                    BackupManager.saveBackupFromUpdateBin(this, tmp);
                    backupCreated = true;
                    AppLog.log(this, "BACKUP", "已用内置原厂基础包生成只读备份 SHA-256=" + BackupManager.sha256(BackupManager.backupFile(this)));
                } catch (Exception e) {
                    AppLog.log(this, "BACKUP", "生成内置原厂备份失败: " + e.getMessage());
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
            // default base = bundled full dynamic image so a single APK works end-to-end
            File base = new File(getFilesDir(), "base_update.bin");
            boolean baseCopied = false;
            // Refresh the bundled base after an APK upgrade or asset SHA mismatch (skipped for user-imported bases).
            boolean baseBundled = !sp.getBoolean("base_imported", false);
            boolean needRefresh = false;
            if (base.isFile()) {
                if (base.length() == 22444864L || (baseBundled && sp.getInt("bundled_base_ver", 0) < BUNDLE_BASE_VER)) {
                    needRefresh = true;
                } else if (baseBundled) {
                    File checkTmp = new File(getCacheDir(), "base_asset_check.tmp");
                    try {
                        copyAssetToFile("base_full_update.bin", checkTmp);
                        String curSha = BackupManager.sha256(base);
                        String assetSha = BackupManager.sha256(checkTmp);
                        if (!curSha.equals(assetSha)) {
                            needRefresh = true;
                            AppLog.log(this, "BASE", "内置动态包校验不一致 (本地=" + curSha.substring(0, 8) + " 新=" + assetSha.substring(0, 8) + ")，自动刷新");
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        //noinspection ResultOfMethodCallIgnored
                        checkTmp.delete();
                    }
                }
            }
            if (needRefresh) {
                //noinspection ResultOfMethodCallIgnored
                base.delete();
                AppLog.log(this, "BASE", "检测到旧版内置基础包，自动替换为最新内置动态包");
            }
            if (!base.isFile()) {
                File btmp = new File(getFilesDir(), "base_update.tmp");
                try {
                    copyAssetToFile("base_full_update.bin", btmp);
                    new FirmwarePacker(btmp);
                    if (base.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        base.delete();
                    }
                    if (!btmp.renameTo(base)) throw new Exception("base_update.bin 写入失败");
                    baseCopied = true;
                    sp.edit().putInt("bundled_base_ver", BUNDLE_BASE_VER).putBoolean("base_imported", false).apply();
                    AppLog.log(this, "BASE", "已载入内置完整动态基础包 (" + base.length() + " B) SHA-256=" + BackupManager.sha256(base));
                } catch (Exception e) {
                    //noinspection ResultOfMethodCallIgnored
                    btmp.delete();
                    AppLog.log(this, "BASE", "载入内置基础包失败: " + e.getMessage());
                }
            }
            final boolean fBackupCreated = backupCreated;

            File wd = new File(getFilesDir(), "wallpapers");
            File df = new File(wd, "day.png"), nf = new File(wd, "night.png");
            Bitmap d = df.isFile() ? decodeFile(df, 1920) : null;
            Bitmap n = nf.isFile() ? decodeFile(nf, 1920) : null;
            File icd = new File(getFilesDir(), "icons");
            Bitmap ie = loadFileOrNull(new File(icd, "eco.png"));
            Bitmap is = loadFileOrNull(new File(icd, "std.png"));
            Bitmap ip = loadFileOrNull(new File(icd, "spt.png"));
            int ncCount = countNomCar(new File(getFilesDir(), "nomcar"));
            Bitmap car = ncCount == 30 ? decodeFile(new File(getFilesDir(), "nomcar/NomCar.png"), 512) : null;
            boolean baseExists = base.isFile();
            boolean baseStock = baseExists && BackupManager.isStockFirmware(base);
            String baseSha = "";
            if (baseExists) {
                try { baseSha = BackupManager.sha256(base); } catch (Exception ignored) {}
            }
            final boolean fBaseExists = baseExists, fBaseStock = baseStock;
            final String fBaseSha = baseSha;
            ui.post(() -> {
                if (fBackupCreated) refreshBackupStatus();
                if (d != null || n != null) {
                    preview.setCustomWallpapers(d, n);
                    if (d != null) tvDayName.setText(df.getName() + " ✓");
                    if (n != null) tvNightName.setText(nf.getName() + " ✓");
                }
                if (ie != null || is != null || ip != null) {
                    preview.setCustomIcons(ie, is, ip);
                    if (ie != null) tvIconEco.setText("已选择 ✓");
                    if (is != null) tvIconStd.setText("已选择 ✓");
                    if (ip != null) tvIconSpt.setText("已选择 ✓");
                }
                if (ncCount == 30) {
                    tvCarStatus.setText("车模：已导入 30/30 张" + (car != null ? " ✓" : ""));
                    if (car != null) preview.setCustomCar(car);
                }
                if (fBaseExists) {
                    expectedMode = fBaseStock ? "assets-only" : "full";
                    loadingUi = true;
                    rbAssets.setChecked(fBaseStock); rbFull.setChecked(!fBaseStock);
                    loadingUi = false;
                    tvBase.setText("base_update.bin (" + (base.length() / 1024 / 1024) + "MB, "
                            + (fBaseStock ? "纯资源/原厂" : "完整动态") + ")");
                    AppLog.log(this, "BASE", "基础包就绪 mode=" + expectedMode + " sha256=" + fBaseSha);
                }
                refreshSafetyInfo(null);
                refreshBackupStatus();
            });
        });
    }

    private void copyAssetToFile(String asset, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream in = getAssets().open(asset);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** Load one of the bundled base images as the active base: "assets" | "full" | "stock". */
    private void useBuiltinBase(final String which) {
        final boolean stock = "stock".equals(which);
        final boolean full = "full".equals(which);
        final String asset = full ? "base_full_update.bin"
                : (stock ? "base_stock_update.bin" : "base_assets_update.bin");
        final String label = full ? "完整动态" : (stock ? "原厂" : "纯资源");
        ui.post(() -> log("正在载入内置" + label + "基础包…"));
        io.execute(() -> {
            try {
                File base = new File(getFilesDir(), "base_update.bin");
                File tmp = new File(getFilesDir(), "base_update.tmp");
                copyAssetToFile(asset, tmp);
                // full structural + CRC validation through the packer
                new FirmwarePacker(tmp);
                if (full) {
                    if (BackupManager.isStockFirmware(tmp)) throw new Exception("内置动态基础包缺少代码钩子");
                } else {
                    String err = SafetyGuard.validateStockUpdateFile(tmp);
                    if (err != null) throw new Exception(err);
                }
                if (base.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    base.delete();
                }
                if (!tmp.renameTo(base)) throw new Exception("无法写入 base_update.bin");
                sp.edit().putInt("bundled_base_ver", BUNDLE_BASE_VER).putBoolean("base_imported", false).apply();
                String sha = BackupManager.sha256(base);
                if (stock) BackupManager.autoBackupIfStock(this, base);
                final boolean fStock = stock;
                final boolean fFull = full;
                final String fSha = sha;
                AppLog.log(this, "BASE", "内置" + label + "基础包已载入 sha256=" + fSha + " size=" + base.length());
                ui.post(() -> {
                    expectedMode = fFull ? "full" : "assets-only";
                    loadingUi = true;
                    rbAssets.setChecked(!fFull); rbFull.setChecked(fFull);
                    loadingUi = false;
                    tvBase.setText("内置" + label + "包 (" + (base.length() / 1024 / 1024) + "MB)");
                    lastZip = null; lastReport = null;
                    btnFlash.setEnabled(false);
                    pbUpgrade.setProgress(0);
                    tvProgress.setText("已切换为" + label + "基础包，请重新生成升级包并体检");
                    renderGateSummary(null);
                    tvSafety.setText("基础固件已通过结构/CRC 校验，模式: " + expectedMode + "\n请点击「生成定制包并安全体检」。");
                    refreshBackupStatus();
                    log("已切换到内置" + label + "基础包");
                });
            } catch (Exception e) {
                ui.post(() -> log("载入内置基础包失败: " + e.getMessage()));
            }
        });
    }

    private void renderPreviewState() {
        if (preview == null) return;
        preview.setTheme(previewTheme);
        preview.setShowNav(showNav);
        preview.setShowLyric(showLyric);
        preview.setMode(previewMode);
        if (sbDim != null) nightDim = sbDim.getProgress();
        if (rbAssets != null) expectedMode = rbAssets.isChecked() ? "assets-only" : "full";
        updateChips();
    }

    // ------------------------------------------------------------ activity lifecycle
    private final BroadcastReceiver amapRx = activityAmapReceiver;

    @Override protected void onStart() {
        super.onStart();
        ThemeState.migrateThemeMode(this);
        bindSender();
        ReverseChannel.get().ensureStarted(this);
        ReverseChannel.get().setListener(revListener);
        setRevPill(ReverseChannel.get().isActive(), ReverseChannel.get().endpoint());
        try {
            preview.setStyle(UiStyle.lyricFont(this), UiStyle.navFont(this), UiStyle.lyricLines(this));
            UiStyle.sendAll(this);
            java.util.List<byte[]> customGeo = UiStyle.customGeometryFrames(this);
            if (!customGeo.isEmpty() && sender != null) sender.sendAll(customGeo);
            sendDate(ThemeState.todayLabel());
        } catch (Throwable ignored) {}
        UpgradeService.setListener(upgradeListener);
        ui.post(clockTick);
    }

    @Override protected void onStop() {
        ui.removeCallbacks(clockTick);
        UpgradeService.setListener(null);
        ReverseChannel.get().setListener(null);
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshBackupStatus();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MIRROR && mirrorPending) {
            mirrorPending = false;
            if (resultCode == Activity.RESULT_OK) {
                StreamingController.start(this, resultCode, data,
                        (fps, sent, dropped, note) -> ui.post(() -> onMirrorStats(fps, sent, dropped, note)));
            } else {
                toast("未授权投屏");
            }
        }
    }

    private void refreshBackupStatus() {
        if (tvBackupStatus == null) return;
        File b = BackupManager.backupFile(this);
        boolean ok = BackupManager.hasValidBackup(this);
        if (ok) tvBackupStatus.setText("原厂备份：OK · " + (b.length() / 1024 / 1024) + " MB · SHA-256 已锁定");
        else tvBackupStatus.setText("原厂备份：未就绪（请选择原厂 update.bin 或导入原厂升级包）");
        tvBackupStatus.setTextColor(ok ? 0xFF65E08A : 0xFFFFB454);
    }

    // ------------------------------------------------------------ pickers / results
    private interface FilePickCallback { void onPick(File f); }

    private File pickerStartDir() {
        File[] candidates = {
                new File("/sdcard/ClusterPad"),
                new File("/storage/emulated/0/ClusterPad"),
                getExternalFilesDir(null),
                new File(getFilesDir().getParentFile(), "files")
        };
        for (File c : candidates) {
            if (c == null) continue;
            try {
                if (c.isDirectory() && c.canRead() && c.listFiles() != null) return c;
            } catch (Throwable ignored) {}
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
                labels.add("⬆ 上一级  " + parent.getName());
            }
            File[] children = null;
            try { children = cur.listFiles(); } catch (Throwable ignored) {}
            if (children != null) {
                java.util.Arrays.sort(children, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });
                for (File f : children) {
                    if (f.getName().startsWith(".")) continue;
                    if (f.isDirectory()) {
                        items.add(f);
                        labels.add("📁 " + f.getName());
                    } else if (!dirsOnly && matchExt(f.getName(), exts)) {
                        items.add(f);
                        labels.add("📄 " + f.getName() + "   " + (f.length() / 1024) + " KB");
                    }
                }
            }
            LinearLayout titleBox = new LinearLayout(this);
            titleBox.setOrientation(LinearLayout.VERTICAL);
            titleBox.setPadding(dp(18), dp(14), dp(18), dp(4));
            titleBox.addView(tv(title, 17, 0xFFEAF2FF, true));
            titleBox.addView(tv(cur.getAbsolutePath(), 11, 0xFF8FA6C0, false));
            AlertDialog.Builder b = new AlertDialog.Builder(this)
                    .setCustomTitle(titleBox)
                    .setNegativeButton("取消", null);
            if (dirsOnly) {
                b.setPositiveButton("使用当前文件夹", (d, w) -> cb.onPick(cur));
            }
            if (labels.isEmpty()) {
                b.setMessage("此文件夹为空。\n可把素材放到 /sdcard/ClusterPad 后重试。");
            } else {
                b.setItems(labels.toArray(new String[0]), (d, which) -> {
                    File f = items.get(which);
                    if (f.isDirectory()) {
                        showFilePicker(title, f, exts, dirsOnly, cb);
                    } else {
                        cb.onPick(f);
                    }
                });
            }
            AlertDialog dlg = b.show();
            try {
                dlg.getWindow().setBackgroundDrawable(rr(0xFF101A29, 16, 0xFF3B82F6, 1));
                View mv = dlg.findViewById(android.R.id.message);
                if (mv instanceof TextView) ((TextView) mv).setTextColor(0xFFD6E6FF);
                if (dlg.getButton(AlertDialog.BUTTON_NEGATIVE) != null)
                    dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(0xFF7FC1FF);
                if (dlg.getButton(AlertDialog.BUTTON_POSITIVE) != null)
                    dlg.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xFF7FC1FF);
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            AppLog.log(this, "UI", "文件选择器异常: " + t);
            toast("无法打开文件选择器: " + t.getMessage());
        }
    }

    private void pickImage(int req) {
        showFilePicker("选择图片", pickerStartDir(), new String[]{".png", ".jpg", ".jpeg", ".webp"},
                false, f -> handleFilePicked(req, f));
    }

    private void pickAny(int req) {
        String[] exts = req == REQ_BACKUP ? new String[]{".zip", ".bin"} : new String[]{".bin", ".zip"};
        showFilePicker(req == REQ_BACKUP ? "选择原厂备份文件" : "选择基础固件 update.bin",
                pickerStartDir(), exts, false, f -> handleFilePicked(req, f));
    }

    private void pickNomCarFolder() {
        showFilePicker("选择车模文件夹（需含30张 NomCar*.png）", pickerStartDir(),
                null, true, f -> handleFilePicked(REQ_NOMCAR_DIR, f));
    }

    private void handleFilePicked(int req, File src) {
        if (src == null || !src.isFile() && req != REQ_NOMCAR_DIR) {
            toast("文件无效");
            return;
        }
        AppLog.log(this, "UI", "选择文件 req=" + req + " path=" + src.getAbsolutePath());
        switch (req) {
            case REQ_DAY:
            case REQ_NIGHT:
            case REQ_SINGLE:
                handleWallpaperFile(req, src);
                break;
            case REQ_ICON_ECO:
            case REQ_ICON_STD:
            case REQ_ICON_SPT:
                handleIconFile(req, src);
                break;
            case REQ_BASE:
                handleBaseFile(src);
                break;
            case REQ_BACKUP:
                handleBackupFile(src);
                break;
            case REQ_NOMCAR_DIR:
                handleNomCarFolderDir(src);
                break;
        }
    }

    private void handleWallpaperFile(int req, File src) {
        io.execute(() -> {
            try {
                File wd = new File(getFilesDir(), "wallpapers");
                if (!wd.exists()) wd.mkdirs();
                File dayF = new File(wd, "day.png");
                File nightF = new File(wd, "night.png");
                if (req == REQ_SINGLE) {
                    copyFile(src, dayF);
                    copyFile(src, nightF);
                } else {
                    copyFile(src, req == REQ_DAY ? dayF : nightF);
                }
                Bitmap d = decodeFile(dayF, 1920);
                Bitmap n = decodeFile(nightF, 1920);
                ui.post(() -> {
                    preview.setCustomWallpapers(d, n);
                    if (req == REQ_DAY || req == REQ_SINGLE) tvDayName.setText("已选择: " + src.getName());
                    if (req == REQ_NIGHT || req == REQ_SINGLE) tvNightName.setText("已选择: " + src.getName());
                    log("壁纸已更新并载入预览: " + src.getName());
                });
            } catch (Exception e) {
                ui.post(() -> log("壁纸读取失败: " + e.getMessage()));
            }
        });
    }

    private void handleIconFile(int req, File src) {
        io.execute(() -> {
            try {
                File d = new File(getFilesDir(), "icons");
                if (!d.exists()) d.mkdirs();
                String name = req == REQ_ICON_ECO ? "eco.png" : (req == REQ_ICON_STD ? "std.png" : "spt.png");
                File f = new File(d, name);
                copyFile(src, f);
                Bitmap e = decodeFile(new File(d, "eco.png"), 256);
                Bitmap s = decodeFile(new File(d, "std.png"), 256);
                Bitmap t = decodeFile(new File(d, "spt.png"), 256);
                ui.post(() -> {
                    preview.setCustomIcons(e, s, t);
                    if (req == REQ_ICON_ECO) tvIconEco.setText("已选择: " + src.getName());
                    if (req == REQ_ICON_STD) tvIconStd.setText("已选择: " + src.getName());
                    if (req == REQ_ICON_SPT) tvIconSpt.setText("已选择: " + src.getName());
                    log("模式图标已更新: " + src.getName());
                });
            } catch (Exception e) {
                ui.post(() -> log("图标读取失败: " + e.getMessage()));
            }
        });
    }

    private void handleBaseFile(File src) {
        ui.post(() -> log("正在复制基础固件…"));
        io.execute(() -> {
            try {
                File base = new File(getFilesDir(), "base_update.bin");
                if (!src.getAbsolutePath().equals(base.getAbsolutePath())) copyFile(src, base);
                ui.post(() -> log("正在校验基础固件 CRC 与结构…"));
                new FirmwarePacker(base);
                sp.edit().putBoolean("base_imported", true).apply();
                String baseSha = BackupManager.sha256(base);
                boolean stock = BackupManager.isStockFirmware(base);
                boolean backedUp = false;
                if (stock) {
                    String serr = SafetyGuard.validateStockUpdateFile(base);
                    if (serr == null) backedUp = BackupManager.autoBackupIfStock(this, base);
                    else AppLog.log(this, "BACKUP", "原厂基础包备份校验未通过: " + serr);
                }
                AppLog.log(this, "BASE", "外部基础包校验通过 size=" + base.length() + " mode="
                        + (stock ? "assets-only" : "full") + " sha256=" + baseSha);
                final boolean fStock = stock, fBackup = backedUp;
                ui.post(() -> {
                    expectedMode = fStock ? "assets-only" : "full";
                    loadingUi = true;
                    rbAssets.setChecked(fStock);
                    rbFull.setChecked(!fStock);
                    loadingUi = false;
                    tvBase.setText("base_update.bin (" + (base.length() / 1024 / 1024) + "MB, "
                            + (fStock ? "纯资源/原厂" : "完整动态") + ")");
                    refreshBackupStatus();
                    lastZip = null;
                    lastReport = null;
                    btnFlash.setEnabled(false);
                    renderGateSummary(null);
                    tvSafety.setText("基础固件已通过结构/CRC 校验，模式: " + (fStock ? "assets-only" : "full")
                            + "\n请点击「生成定制包并安全体检」。");
                    log("基础固件就绪: " + (fStock ? "纯资源/原厂包" : "完整动态包")
                            + (fBackup ? "，已自动生成原厂备份" : ""));
                });
            } catch (Exception e) {
                ui.post(() -> log("基础固件校验失败: " + e.getMessage()));
            }
        });
    }

    private void handleBackupFile(File src) {
        io.execute(() -> {
            try {
                byte[] magic = new byte[4];
                try (FileInputStream in = new FileInputStream(src)) {
                    //noinspection ResultOfMethodCallIgnored
                    in.read(magic);
                }
                String sha;
                if (magic[0] == 'P' && magic[1] == 'K') {
                    String verr = SafetyGuard.validateStockZip(this, src);
                    if (verr != null) throw new Exception("不是有效原厂备份: " + verr);
                    try (FileInputStream in = new FileInputStream(src)) {
                        sha = BackupManager.saveBackupFromStream(this, in);
                    }
                } else if (magic[0] == 'U' && magic[1] == 'P') {
                    String verr = SafetyGuard.validateStockUpdateFile(src);
                    if (verr != null) throw new Exception("不是有效原厂固件: " + verr);
                    sha = BackupManager.saveBackupFromUpdateBin(this, src);
                } else {
                    throw new Exception("无法识别备份文件格式（需 zip 或 update.bin）");
                }
                AppLog.log(this, "BACKUP", "导入原厂备份成功 sha256=" + sha);
                final String fsha = sha;
                ui.post(() -> {
                    refreshBackupStatus();
                    log("原厂备份已锁定 SHA-256: " + fsha.substring(0, Math.min(16, fsha.length())) + "…");
                });
            } catch (Exception e) {
                ui.post(() -> log("导入备份失败: " + e.getMessage()));
            }
        });
    }

    private void handleNomCarFolderDir(File srcDir) {
        ui.post(() -> log("正在读取车模文件夹: " + srcDir.getAbsolutePath()));
        io.execute(() -> {
            try {
                if (srcDir == null || !srcDir.isDirectory()) throw new Exception("不是有效文件夹");
                File[] files = srcDir.listFiles();
                File dst = new File(getFilesDir(), "nomcar");
                if (dst.exists()) {
                    File[] old = dst.listFiles();
                    if (old != null) for (File f : old) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
                dst.mkdirs();
                int copied = 0;
                if (files != null) {
                    for (File f : files) {
                        String name = f.getName();
                        if (!f.isFile() || !name.startsWith("NomCar") || !name.endsWith(".png")) continue;
                        copyFile(f, new File(dst, name));
                        copied++;
                    }
                }
                int total = countNomCar(dst);
                final int ft = total;
                if (total == 30) {
                    Bitmap car = decodeFile(new File(dst, "NomCar.png"), 512);
                    ui.post(() -> {
                        preview.setCustomCar(car);
                        tvCarStatus.setText("车模：已导入 30/30 张 ✓");
                        log("车模 30 张已导入");
                    });
                } else {
                    ui.post(() -> {
                        tvCarStatus.setText("车模：仅找到 " + ft + "/30 张 NomCar*.png");
                        log("车模图层不完整: " + ft + "/30");
                    });
                }
            } catch (Exception e) {
                ui.post(() -> log("读取车模文件夹失败: " + e.getMessage()));
            }
        });
    }

    private void resetWallpapers() {
        io.execute(() -> {
            File wd = new File(getFilesDir(), "wallpapers");
            File df = new File(wd, "day.png"), nf = new File(wd, "night.png");
            //noinspection ResultOfMethodCallIgnored
            df.delete();
            //noinspection ResultOfMethodCallIgnored
            nf.delete();
            ui.post(() -> {
                preview.setCustomWallpapers(null, null);
                tvDayName.setText("内置默认");
                tvNightName.setText("内置默认");
                log("已恢复内置壁纸");
            });
        });
    }

    private void loadBuiltinNomCar() {
        ui.post(() -> log("正在载入内置示例车模…"));
        io.execute(() -> {
            try {
                File dst = new File(getFilesDir(), "nomcar");
                if (dst.exists()) {
                    File[] old = dst.listFiles();
                    if (old != null) for (File f : old) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
                dst.mkdirs();
                String[] list = getAssets().list("nomcar_default");
                int n = 0;
                if (list != null) {
                    for (String name : list) {
                        if (!name.endsWith(".png")) continue;
                        try (InputStream in = getAssets().open("nomcar_default/" + name);
                             FileOutputStream out = new FileOutputStream(new File(dst, name))) {
                            byte[] buf = new byte[16384];
                            int r;
                            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                        }
                        n++;
                    }
                }
                Bitmap car = decodeFile(new File(dst, "NomCar.png"), 512);
                final int fn = n;
                ui.post(() -> {
                    tvCarStatus.setText("车模：内置示例 " + fn + "/30 张 ✓");
                    if (car != null) preview.setCustomCar(car);
                    log("已载入内置示例车模 " + fn + " 张");
                });
            } catch (Exception e) {
                ui.post(() -> log("载入内置车模失败: " + e.getMessage()));
            }
        });
    }

    // ------------------------------------------------------------ build & flash
    private void buildCustomPackage() {
        if (building) return;
        File base = new File(getFilesDir(), "base_update.bin");
        if (!base.isFile()) { toast("请先选择基础固件 update.bin"); return; }
        building = true;
        btnBuild.setEnabled(false);
        lastReport = null;
        btnFlash.setEnabled(false);
        ui.post(() -> {
            renderGateSummary(null);
            tvSafety.setText("正在构建定制升级包（替换资源并重算 CRC）…");
            log("开始构建定制包…");
        });
        final String mode = rbAssets.isChecked() ? "assets-only" : "full";
        final boolean confirmed = confirmReady;
        io.execute(() -> {
            Bitmap day = null, night = null, eco = null, std = null, spt = null;
            try {
                File wd = new File(getFilesDir(), "wallpapers");
                File df = new File(wd, "day.png"), nf = new File(wd, "night.png");
                boolean daySelected = df.isFile(), nightSelected = nf.isFile();

                File icd = new File(getFilesDir(), "icons");
                File ef = new File(icd, "eco.png"), sf = new File(icd, "std.png"), pf = new File(icd, "spt.png");
                boolean ecoSelected = ef.isFile(), stdSelected = sf.isFile(), sptSelected = pf.isFile();

                FirmwarePacker fp = new FirmwarePacker(base);
                // Only touch wallpapers/icons the user explicitly selected. Otherwise the
                // high-resolution production assets already baked into the base stay intact.
                if (daySelected) {
                    day = decodeFile(df, 1920);
                    if (day == null) throw new Exception("无法解码白天壁纸");
                    fp.replaceDayWallpaper(day);
                }
                if (nightSelected) {
                    night = decodeFile(nf, 1920);
                    if (night == null) throw new Exception("无法解码夜间壁纸");
                    fp.replaceNightWallpaper(night, nightDim / 100f);
                }
                if (ecoSelected) {
                    eco = decodeFile(ef, 256);
                    if (eco == null) throw new Exception("无法解码经济模式图标");
                    fp.replaceDriveModeIcon("ECO", eco);
                }
                if (stdSelected) {
                    std = decodeFile(sf, 256);
                    if (std == null) throw new Exception("无法解码标准模式图标");
                    fp.replaceDriveModeIcon("Std", std);
                }
                if (sptSelected) {
                    spt = decodeFile(pf, 256);
                    if (spt == null) throw new Exception("无法解码运动模式图标");
                    fp.replaceDriveModeIcon("Spt", spt);
                }
                File nc = new File(getFilesDir(), "nomcar");
                boolean carReplaced = false;
                if (countNomCar(nc) == 30) {
                    fp.replaceNomCarAssets(nc);
                    carReplaced = true;
                }
                AppLog.log(this, "BUILD", "资源替换: day=" + daySelected + " night=" + nightSelected
                        + " nightDim=" + (nightSelected ? nightDim : 0) + " eco=" + ecoSelected
                        + " std=" + stdSelected + " spt=" + sptSelected + " nomcar=" + carReplaced);
                byte[] out = fp.buildUpdateBin();
                File outDir = new File(getFilesDir(), "build");
                if (!outDir.exists()) outDir.mkdirs();
                File updateBin = new File(outDir, "update.bin");
                try (FileOutputStream fos = new FileOutputStream(updateBin)) {
                    fos.write(out);
                }
                out = null;
                File zip = new File(outDir, "cluster_ICsystem_custom.zip");
                FirmwarePacker.writeUpdateZip(updateBin, getAssets().open("mcuapp.bin"), zip);
                String updateSha = BackupManager.sha256(updateBin);
                String zipSha = BackupManager.sha256(zip);
                AppLog.log(this, "BUILD", "生成时间=" + new Date() + " mode=" + mode
                        + " baseSize=" + base.length() + " updateSize=" + updateBin.length()
                        + " updateSha256=" + updateSha + " zipSize=" + zip.length()
                        + " zipSha256=" + zipSha + " nightDim=" + nightDim + " carReplaced=" + carReplaced);

                SafetyGuard.Report report = SafetyGuard.inspect(this, zip, mode, confirmed);
                report.lines.add("包 SHA-256: " + zipSha);
                report.lines.add("update.bin SHA-256: " + updateSha);
                for (String line : report.lines) AppLog.log(this, "SAFETY", line);
                writeSafetyReportJson(report, mode, zipSha, updateSha);
                final boolean fCar = carReplaced;
                ui.post(() -> {
                    lastZip = zip;
                    lastReport = report;
                    renderGateSummary(report);
                    if (tabScrolls[3] != null && gateContainer != null) {
                        tabScrolls[3].post(() -> tabScrolls[3].smoothScrollTo(0, Math.max(0, gateContainer.getTop() - dp(8))));
                    }
                    tvSafety.setText(report.summary());
                    btnFlash.setEnabled(report.ok);
                    pbUpgrade.setProgress(0);
                    tvProgress.setText(report.ok
                            ? "定制包已生成: " + zip.getName() + " (" + (zip.length() / 1024 / 1024) + " MB)，可点击第③步开始刷写"
                            : "体检未通过，未开始刷写（进度 0%），请查看上方失败项");
                    if (fCar) log("已替换 30 张车模图层");
                    log(report.ok ? "定制包生成并通过 6 项安全门禁" : "定制包生成完成，但体检未通过");
                });
            } catch (Exception e) {
                ui.post(() -> {
                    tvSafety.setText("构建失败: " + e.getMessage());
                    tvProgress.setText("构建失败");
                    log("构建失败: " + e.getMessage());
                });
            } finally {
                if (day != null) day.recycle();
                if (night != null) night.recycle();
                if (eco != null) eco.recycle();
                if (std != null) std.recycle();
                if (spt != null) spt.recycle();
                building = false;
                ui.post(() -> btnBuild.setEnabled(true));
            }
        });
    }

    private void refreshSafetyInfo(SafetyGuard.Report report) {
        if (report == null) {
            if (tvSafety != null && tvSafety.getText().toString().isEmpty()) {
                tvSafety.setText("① 固件结构  ② 三重 CRC  ③ 代码边界  ④ 模式匹配  ⑤ 原厂备份  ⑥ P档/车速\n选择基础固件并生成定制包后显示体检结果。");
            }
        }
    }

    private void startUpgrade() {
        if (lastZip == null || !lastZip.isFile()) { toast("请先生成定制升级包"); return; }
        if (lastReport == null || !lastReport.ok) { toast("请先通过安全体检"); return; }
        if (lastReport.needVehicleConfirm && !confirmReady) {
            toast("无法读取档位/车速：请勾选 P 档确认并等待 5 秒倒计时");
            return;
        }
        Intent i = new Intent(this, UpgradeService.class);
        i.setAction(UpgradeService.ACTION_UPGRADE);
        i.putExtra(UpgradeService.EXTRA_ZIP, lastZip.getAbsolutePath());
        i.putExtra(UpgradeService.EXTRA_MODE, rbAssets.isChecked() ? "assets-only" : "full");
        i.putExtra(UpgradeService.EXTRA_CONFIRMED, confirmReady);
        startForegroundService(i);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tvProgress.setText("刷写任务已提交，后台服务正在再次校验…");
        log("提交刷写任务…");
    }

    private void startRollback() {
        if (!BackupManager.hasValidBackup(this)) { toast("原厂备份未就绪"); return; }
        if (!confirmReady) {
            toast("请先勾选 P 档+手刹安全确认并等待 5 秒倒计时");
            return;
        }
        Intent i = new Intent(this, UpgradeService.class);
        i.setAction(UpgradeService.ACTION_ROLLBACK);
        i.putExtra(UpgradeService.EXTRA_CONFIRMED, confirmReady);
        startForegroundService(i);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tvProgress.setText("恢复原厂任务已提交…");
        log("提交恢复原厂任务…");
    }

    // ------------------------------------------------------------ file helpers
    private void copyUri(Uri uri, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(dst)) {
            if (in == null) throw new Exception("无法打开输入流");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private Bitmap loadAssetBitmap(String path) {
        try (InputStream is = getAssets().open(path)) {
            return BitmapFactory.decodeStream(is);
        } catch (Exception e) {
            return null;
        }
    }

    private Bitmap loadFileOrNull(File f) {
        return f != null && f.isFile() ? decodeFile(f, 256) : null;
    }

    private static Bitmap decodeFile(File f, int maxDim) {
        if (f == null || !f.isFile()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        int sample = 1;
        if (maxDim > 0 && bounds.outWidth > 0 && bounds.outHeight > 0) {
            while (bounds.outWidth / (sample * 2) >= maxDim || bounds.outHeight / (sample * 2) >= maxDim) {
                sample *= 2;
            }
        }
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int countNomCar(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        int n = 0;
        for (String name : FirmwarePacker.NOMCAR_NAMES) {
            if (new File(dir, name).isFile()) n++;
        }
        return n;
    }

    private void renderGateSummary(SafetyGuard.Report r) {
        if (gateContainer == null) return;
        gateContainer.removeAllViews();
        String[] names = {"① 固件结构", "② 三重 CRC", "③ 代码边界", "④ 模式匹配", "⑤ 原厂备份", "⑥ 车辆状态"};
        if (r == null) {
            gateContainer.setVisibility(View.GONE);
            return;
        }
        gateContainer.setVisibility(View.VISIBLE);
        boolean[] ok = {r.structureOk, r.crcOk, r.boundaryOk, r.modeOk, r.backupOk, r.vehicleOk};
        for (int i = 0; i < 6; i++) {
            if (i == 5 && r.needVehicleConfirm && !r.vehicleOk) {
                addGateRow(names[i], "需手动确认", 0xFF7FC1FF, 0xFFFFB454);
            } else if (ok[i]) {
                addGateRow(names[i], "通过", 0xFF7FC1FF, 0xFF39D98A);
            } else {
                addGateRow(names[i], "未通过", 0xFF7FC1FF, 0xFFFF6B6B);
            }
        }
    }

    private void addGateRow(String name, String status, int nameColor, int statusColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(rr(0xFF0B1422, 10, 0xFF1E3048, 1));
        row.setPadding(dp(8), dp(5), dp(8), dp(5));
        TextView dot = tv("●", 14, statusColor, true);
        row.addView(dot);
        TextView label = tv(name, 14, nameColor, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(6), 0, dp(6), 0);
        row.addView(label, lp);
        TextView value = tv(status, 14, statusColor, true);
        row.addView(value);
        row.setContentDescription(name + " " + status);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.setMargins(0, dp(1), 0, dp(1));
        gateContainer.addView(row, rlp);
    }

    private static String jsonEsc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': b.append("\\\\"); break;
                case '"': b.append("\\\""); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    private void writeSafetyReportJson(SafetyGuard.Report r, String mode, String zipSha, String updateSha) {
        try {
            File dir = new File(getFilesDir(), "logs");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "last_safety_report.json");
            StringBuilder b = new StringBuilder();
            b.append("{\n");
            b.append("  \"time\": \"").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append("\",\n");
            b.append("  \"mode\": \"").append(jsonEsc(mode)).append("\",\n");
            b.append("  \"detectedMode\": \"").append(jsonEsc(r.detectedMode)).append("\",\n");
            b.append("  \"ok\": ").append(r.ok).append(",\n");
            b.append("  \"structureOk\": ").append(r.structureOk).append(",\n");
            b.append("  \"crcOk\": ").append(r.crcOk).append(",\n");
            b.append("  \"boundaryOk\": ").append(r.boundaryOk).append(",\n");
            b.append("  \"modeOk\": ").append(r.modeOk).append(",\n");
            b.append("  \"backupOk\": ").append(r.backupOk).append(",\n");
            b.append("  \"vehicleOk\": ").append(r.vehicleOk).append(",\n");
            b.append("  \"needVehicleConfirm\": ").append(r.needVehicleConfirm).append(",\n");
            b.append("  \"vehicleMessage\": \"").append(jsonEsc(r.vehicleMessage)).append("\",\n");
            b.append("  \"zipSha256\": \"").append(jsonEsc(zipSha)).append("\",\n");
            b.append("  \"updateSha256\": \"").append(jsonEsc(updateSha)).append("\",\n");
            b.append("  \"lines\": [\n");
            for (int i = 0; i < r.lines.size(); i++) {
                b.append("    \"").append(jsonEsc(r.lines.get(i))).append("\"");
                if (i + 1 < r.lines.size()) b.append(",");
                b.append("\n");
            }
            b.append("  ]\n}\n");
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(b.toString().getBytes(StandardCharsets.UTF_8));
            }
            AppLog.log(this, "REPORT", "结构化验检报告已写入 " + f.getAbsolutePath());
        } catch (Exception e) {
            AppLog.log(this, "REPORT", "写体检 JSON 失败: " + e.getMessage());
        }
    }

    private String buildDiagnosticsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== ClusterPad 诊断信息 ===\n");
        sb.append("time: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append("\n");
        sb.append("host: ").append(sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST))
                .append(":").append(sp.getInt(ThemeState.KEY_PORT, Protocol.DEFAULT_PORT))
                .append(" src=").append(sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP)).append("\n");
        ReverseChannel rev = ReverseChannel.get();
        sb.append("theme: ").append(previewTheme).append(" auto=").append(ThemeState.isFollowSystem(this))
                .append(" prefer_rev=").append(rev.isPreferReverse())
                .append(" amap=").append(sp.getBoolean(ThemeState.KEY_AMAP_NAV, true))
                .append(" bt=").append(sp.getBoolean(ThemeState.KEY_BT_LYRICS, true))
                .append(" date=").append(sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)).append("\n");
        sb.append("rev: active=").append(rev.isActive()).append(" ep=").append(rev.endpoint())
                .append(" beats=").append(rev.getConnBeats())
                .append(" totalBeats=").append(rev.getHeartbeatCount())
                .append(" tx=").append(rev.getConnTxBytes())
                .append(" rx=").append(rev.getConnRxBytes())
                .append(" rejected=").append(rev.getRejectedPeers())
                .append(" lastRej=").append(rev.getLastRejectedPeer()).append("\n");
        sb.append("backup: ").append(BackupManager.hasValidBackup(this) ? "OK " + BackupManager.backupFile(this).getAbsolutePath() : "MISSING").append("\n");
        if (lastReport != null) {
            sb.append("=== last safety report ===\n").append(lastReport.summary()).append("\n");
        } else {
            sb.append("=== last safety report ===\n(none)\n");
        }
        sb.append("log file: ").append(AppLog.logFile(this).getAbsolutePath()).append("\n");
        sb.append("=== log tail ===\n").append(AppLog.tail(this, 12000));
        return sb.toString();
    }

    private void copyDiagnostics() {
        String text = buildDiagnosticsText();
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("ClusterPad diagnostics", text));
            toast("诊断信息已复制（包含配置、安全报告与日志尾部）");
        } catch (Exception e) {
            toast("复制失败: " + e.getMessage());
        }
    }

    private void showLogDialog() {
        String text = AppLog.tail(this, 24000);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(9);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextColor(0xFFCFE0F2);
        tv.setPadding(dp(8), dp(8), dp(8), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("运行日志 · " + AppLog.logFile(this).getAbsolutePath())
                .setView(sv)
                .setPositiveButton("关闭", null)
                .setNeutralButton("复制到剪贴板", (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("ClusterPad log", text));
                    toast("日志已复制");
                });
        b.show();
    }

    private void log(String msg) {
        AppLog.log(this, "UI", msg);
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        logBuf.insert(0, ts + "  " + msg + "\n");
        if (logBuf.length() > 6000) logBuf.setLength(4000);
        if (tvLog != null) tvLog.setText(logBuf);
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
    }
}
