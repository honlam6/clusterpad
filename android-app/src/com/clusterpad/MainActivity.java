package com.clusterpad;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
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
 * ClusterPad v3.8 Control Center:
 *  Left  = Live interactive 1280x480 cluster preview (drag date / nav / lyrics, double-tap to reset)
 *  Right = 4 clear tabs:
 *          1. 仪表联动 (default home: style presets, nav & live map, music/album/lyrics, date & theme)
 *          2. 壁纸车模 (day/night wallpaper crop, drive mode icons + reset, 30-piece car model, dirty banner)
 *          3. 刷写仪表 (per-asset stock/builtin/custom selector, model/112 check, disclaimer & force-flash, FAT32 rollback)
 *          4. 手机控台 (auto-started LAN Web Studio large QR, OTA package extractor, update check, disclaimer & guide)
 *  Header "⚙ 高级" button holds engineering / network / update repo / diagnostic options out of sight.
 */
public class MainActivity extends Activity {
    private static final int BUNDLE_BASE_VER = 39;

    private static volatile MainActivity activeInstance;
    public static void notifyExternalConfigChanged() {
        MainActivity a = activeInstance;
        if (a != null) a.ui.post(a::reloadFromExternalChange);
    }

    private static final int REQ_DAY = 2001, REQ_NIGHT = 2002, REQ_SINGLE = 2003,
            REQ_ICON_ECO = 2004, REQ_ICON_STD = 2005, REQ_ICON_SPT = 2006,
            REQ_BASE = 2007, REQ_BACKUP = 2008, REQ_NOMCAR_DIR = 2009,
            REQ_NOMCAR_ZIP = 2011, REQ_MEDIAPROJ = 2012;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    // Left pane
    private ClusterPreviewView preview;
    private TextView tvConnPill, tvStatusBar;
    private final Button[] themeChips = new Button[3]; // auto | day | night
    private Button chipMode;

    // Right pane tabs (4 tabs)
    private final Button[] tabButtons = new Button[4];
    private final View[] panels = new View[4];
    private final ScrollView[] tabScrolls = new ScrollView[4];
    private int currentTab = 0;

    // Tab 0: 仪表联动
    private LinearLayout permBanner, pipTunerBox;
    private TextView tvPermStatus, tvMapStatus, tvLyricFontVal, tvLyricOffset;
    private TextView tvPipWVal, tvPipHVal, tvPipXVal, tvPipYVal, tvPipOpVal;
    private TextView tvSubpageInfo, tvTripSummary;
    private Button btnMapToggle, btnMapShape, btnTargetApp, btnCastEngine, btnScaleMode, btnCropRegion, btnPipFold, btnLyricMode;
    private final Button[] presetButtons = new Button[3];
    private CheckBox cbAmap, cbBt, cbShowAlbum, cbDate, cbSubpageTrip;
    private SeekBar sbLyricFont, sbPipW, sbPipH, sbPipX, sbPipY, sbPipOp;
    private RadioGroup rgDayNight;
    private RadioButton rbFollowCar, rbForceDay, rbForceNight;
    private boolean pipExpanded = false;

    // Tab 1: 壁纸与车模
    private LinearLayout visualDirtyBanner;
    private TextView tvDayName, tvNightName, tvDimVal, tvIconEco, tvIconStd, tvIconSpt, tvCarStatus, tvLiveWpStatus;
    private Button btnRecropDay, btnRecropNight;
    private SeekBar sbDim;

    // Tab 2: 刷写仪表
    private LinearLayout flashDirtyBanner;
    private TextView tvBaseMode, tvBackupStatus, tvProgress, tvConfirm, tvVehicleInfo;
    private TextView tvFlashStage, tvFlashElapsed, tvFlashMeta;
    private final TextView[] flashStepViews = new TextView[5];
    private Button btnBuild, btnFlash, btnForceFlash;
    private Button[] srcWpBtns = new Button[3], srcIconBtns = new Button[3], srcCarBtns = new Button[3];
    private CheckBox cbConfirm;
    private LinearLayout gateContainer;
    private ProgressBar pbUpgrade;

    // Tab 3: 手机控台 & 工具
    private android.widget.ImageView ivPhoneQr;
    private TextView tvPhoneUrl, tvPhoneStatus, tvOtaStatus, tvUpdateStatus;
    private Button btnPhoneToggle;
    private CheckBox cbOtaRedact;

    // Runtime state
    private Protocol.Sender sender;
    private SharedPreferences sp;
    private boolean loadingUi = false;
    private String previewTheme = "night";
    private String previewMode = "ECO";
    private boolean showNav = true, showLyric = true, showDate = true;
    private int nightDim = 35;
    private String expectedMode = "full";
    private boolean confirmReady = false;
    private int confirmCountdown = 0;
    private int confirmGen = 0;
    private File lastZip;
    private int lastBuiltRev = -1;
    private SafetyGuard.Report lastReport;
    private boolean building = false;
    private boolean lastAutoLayoutSupported = false;
    private long previewNavSeenAt = -1, previewLyricSeenAt = -1;
    private boolean updateCheckedThisLaunch = false;

    // ---------------- periodic UI sync ----------------
    private final Runnable previewTick = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            boolean sup = ReverseChannel.get().supportsGeometryFix();
            if (sup != lastAutoLayoutSupported) {
                lastAutoLayoutSupported = sup;
                if (preview != null) {
                    preview.setStyle(UiStyle.lyricFont(MainActivity.this),
                            UiStyle.navFont(MainActivity.this),
                            UiStyle.lyricLines(MainActivity.this));
                    preview.invalidate();
                }
                UiStyle.sendAll(MainActivity.this);
                updateConnPill();
            }
            long na = NavController.lastNavShownAt();
            long la = NavNotificationService.lastLyricAt();
            if (preview != null && (na != previewNavSeenAt || la != previewLyricSeenAt)) {
                previewNavSeenAt = na;
                previewLyricSeenAt = la;
                preview.invalidate();
            }
            ui.postDelayed(this, 500);
        }
    };

    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            String today = ThemeState.todayLabel();
            Calendar cal = Calendar.getInstance();
            String hhmm = String.format(Locale.US, "%02d:%02d",
                    cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
            if (preview != null) {
                preview.setDateText(today);
                preview.setTimeText(hhmm);
            }
            if (ThemeState.isFollowSystem(MainActivity.this)) {
                String eff = ThemeState.effectiveTheme(MainActivity.this);
                if (!eff.equals(previewTheme)) {
                    previewTheme = eff;
                    if (preview != null) preview.setTheme(eff);
                    updateLeftChips();
                }
            }
            if (sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) {
                sendDate(today);
            }
            refreshPermBanner();
            updateConnPill();
            ui.postDelayed(this, 15000);
        }
    };

    private final UpgradeService.Listener upgradeListener = new UpgradeService.Listener() {
        @Override public void onServiceProgress(int percent, String msg) {
            ui.post(() -> {
                if (percent >= 0 && pbUpgrade != null) {
                    pbUpgrade.setProgress(percent);
                    tvProgress.setText("刷写进度 " + percent + "%" + (msg == null ? "" : " — " + msg));
                } else if (msg != null && !msg.isEmpty() && tvProgress != null) {
                    tvProgress.setText(msg);
                }
                if (msg != null && !msg.isEmpty()) setStatus(msg);
            });
        }

        @Override public void onServiceDone(boolean ok, String msg) {
            ui.post(() -> {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (pbUpgrade != null) pbUpgrade.setProgress(ok ? 100 : pbUpgrade.getProgress());
                if (tvProgress != null) tvProgress.setText((ok ? "✓ " : "✗ ") + msg);
                if (tvFlashStage != null) {
                    tvFlashStage.setText(ok ? "✓ 刷写已完成" : "✗ 刷写未完成");
                    tvFlashStage.setTextColor(ok ? 0xFF4ADE80 : 0xFFFF7A7A);
                }
                updateFlashStepper(ok ? 5 : -1, !ok, ok);
                setStatus((ok ? "刷写完成: " : "刷写失败: ") + msg);
                toast(msg);
                refreshBackupStatus();
                refreshDirtyBanners();
                refreshVehicleInfoUi();
            });
        }
    };

    private final UpgradeService.StageListener upgradeStageListener = (stage, percent, elapsedMs, detail) -> ui.post(() -> {
        if (tvFlashElapsed != null) {
            long s = Math.max(0L, elapsedMs / 1000L);
            tvFlashElapsed.setText(String.format(java.util.Locale.US, "耗时 %02d:%02d", s / 60, s % 60));
        }
        if (stage == UpgradeService.STAGE_FAIL) {
            updateFlashStepper(-1, true, false);
            if (tvFlashStage != null) {
                tvFlashStage.setText("✗ 刷写中断");
                tvFlashStage.setTextColor(0xFFFF7A7A);
            }
            return;
        }
        if (stage == UpgradeService.STAGE_DONE) {
            updateFlashStepper(5, false, true);
            if (pbUpgrade != null) pbUpgrade.setProgress(100);
            if (tvFlashStage != null) {
                tvFlashStage.setText("✓ 仪表确认成功");
                tvFlashStage.setTextColor(0xFF4ADE80);
            }
            return;
        }
        int stepIdx;
        String stageTitle;
        switch (stage) {
            case UpgradeService.STAGE_CHECK:   stepIdx = 1; stageTitle = "步骤 2/5 · 安全体检"; break;
            case UpgradeService.STAGE_UPLOAD:  stepIdx = 2; stageTitle = "步骤 3/5 · 上传升级包 " + percent + "%"; break;
            case UpgradeService.STAGE_VERIFY:  stepIdx = 3; stageTitle = "步骤 4/5 · 仪表校验"; break;
            case UpgradeService.STAGE_INSTALL: stepIdx = 4; stageTitle = "步骤 5/5 · 仪表写入重启"; break;
            default:                           stepIdx = 0; stageTitle = "准备就绪"; break;
        }
        updateFlashStepper(stepIdx, false, false);
        if (tvFlashStage != null) {
            tvFlashStage.setText(stageTitle);
            tvFlashStage.setTextColor(0xFF60A5FA);
        }
        if (detail != null && !detail.isEmpty() && tvProgress != null) {
            tvProgress.setText(detail);
        }
        if (percent >= 0 && pbUpgrade != null) {
            pbUpgrade.setProgress(percent);
        }
    });

    private int lastActiveFlashStep = 0;

    private void updateFlashStepper(int activeIdx, boolean failed, boolean allDone) {
        if (activeIdx >= 0 && !failed) lastActiveFlashStep = activeIdx;
        int failIdx = failed ? Math.max(0, Math.min(4, lastActiveFlashStep)) : -1;
        String[] labels = {"1 打包", "2 体检", "3 上传", "4 校验", "5 安装"};
        for (int i = 0; i < 5; i++) {
            TextView v = flashStepViews[i];
            if (v == null) continue;
            if (allDone || (activeIdx >= 0 && i < activeIdx)) {
                v.setText("✓ " + labels[i]);
                v.setTextColor(0xFF86EFAC);
                v.setBackground(rr(0xFF0E2B1E, 9, 0xFF22C55E, 1));
            } else if (i == failIdx) {
                v.setText("✗ " + labels[i]);
                v.setTextColor(0xFFFCA5A5);
                v.setBackground(rr(0xFF33151B, 9, 0xFFEF4444, 1));
            } else if (i == activeIdx) {
                v.setText("● " + labels[i]);
                v.setTextColor(0xFFFFFFFF);
                v.setBackground(rr(0xFF1D4ED8, 9, 0xFF60A5FA, 1));
            } else {
                v.setText(labels[i]);
                v.setTextColor(0xFF7B93B2);
                v.setBackground(rr(0xFF0B1422, 9, 0xFF1E3048, 1));
            }
        }
    }

    private final ReverseChannel.Listener revListener = new ReverseChannel.Listener() {
        @Override public void onConnectionChanged(boolean connected, String endpoint) {
            ui.post(() -> {
                updateConnPill();
                refreshVehicleInfoUi();
                setStatus(connected ? "仪表已连接（高速双向通道）" : "仪表通道已断开，等待自动重连");
                if (connected) {
                    LiveWallpaperPusher.pushCurrentThemeAsync(MainActivity.this, false);
                }
            });
        }

        @Override public void onOemThemeChanged(int oemTheme) {
            ui.post(() -> {
                if (ThemeState.isFollowSystem(MainActivity.this)) {
                    String t = ThemeState.effectiveTheme(MainActivity.this);
                    previewTheme = t;
                    if (preview != null) preview.setTheme(t);
                    updateLeftChips();
                    setStatus("已跟随车机日夜切换：" + ("day".equals(t) ? "白天（黑字）" : "夜间（白字）"));
                    LiveWallpaperPusher.pushCurrentThemeAsync(MainActivity.this, false);
                }
            });
        }

        @Override public void onLiveWpAck(int seq, int status) {
            ui.post(() -> {
                if (tvLiveWpStatus != null) tvLiveWpStatus.setText(LiveWallpaperPusher.statusSummary());
                if (status == 0) {
                    setStatus("壁纸已实时热推预览（建议满意后到「③ 刷写」固定）");
                }
            });
        }

        @Override public void onSubpageState(int virtPos, int total, int kind, int chrgFlag) {
            ui.post(MainActivity.this::refreshSubpageTripUi);
        }

        @Override public void onTripTelemetry(TripHistoryStore.TripSnapshot snap) {
            ui.post(MainActivity.this::refreshSubpageTripUi);
        }
    };

    // ---------------- lifecycle ----------------
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        activeInstance = this;
        enterImmersiveMode();
        sp = getSharedPreferences(ThemeState.PREFS, MODE_PRIVATE);
        ThemeState.migrateThemeMode(this);
        nightDim = sp.getInt("night_dim", 35);
        showDate = sp.getBoolean(ThemeState.KEY_SYNC_DATE, true);
        loadingUi = true;
        buildUi();
        loadingUi = false;
        ensureStoragePermission();
        ClusterBridgeService.ensureRunning(this);
        PermissionAutoGrant.ensure(this);
        loadStateFromDisk();
        renderPreviewState();
        startPhoneStudioAsync(false); // Auto-start LAN Phone Studio so Tab 4 QR is immediately ready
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
        updateConnPill();
        try {
            preview.setStyle(UiStyle.lyricFont(this), UiStyle.navFont(this), UiStyle.lyricLines(this));
            preview.setShowDate(sp.getBoolean(ThemeState.KEY_SYNC_DATE, true));
            UiStyle.sendAll(this);
            List<byte[]> customGeo = UiStyle.customGeometryFrames(this);
            if (!customGeo.isEmpty() && sender != null) sender.sendAll(customGeo);
            if (sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) sendDate(ThemeState.todayLabel());
        } catch (Throwable ignored) {}
        UpgradeService.setListener(upgradeListener);
        UpgradeService.setStageListener(upgradeStageListener);
        StreamingController.reloadOptions(this);
        updateMapUi();
        syncPipControls();
        refreshPermBanner();
        ui.post(clockTick);
        ui.post(previewTick);
    }

    @Override protected void onStop() {
        ui.removeCallbacks(clockTick);
        ui.removeCallbacks(previewTick);
        UpgradeService.setListener(null);
        UpgradeService.setStageListener(null);
        ReverseChannel.get().setListener(null);
        super.onStop();
    }

    @Override protected void onDestroy() {
        Cpv5Transport.get().setFrameListener(null);
        if (activeInstance == this) activeInstance = null;
        super.onDestroy();
    }

    private boolean pendingCastNoLaunch = false;

    private void requestMediaProjectionCast() {
        try {
            android.media.projection.MediaProjectionManager mpm =
                    (android.media.projection.MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIAPROJ);
            setStatus("请授权系统录屏（高速采集，分屏裁剪清晰不卡顿）…");
        } catch (Throwable t) {
            toast("系统录屏不可用，回退 ADB 截图");
            if (pendingCastNoLaunch) {
                StreamingController.startAdbNoLaunch(this,
                        (fps, sent, dropped, note) -> ui.post(() -> onMirrorStats(fps, sent, dropped, note)));
            } else {
                StreamingController.startAdb(this,
                        (fps, sent, dropped, note) -> ui.post(() -> onMirrorStats(fps, sent, dropped, note)));
            }
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        consumeAutoCastIntent(intent);
    }

    private void consumeAutoCastIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(RegionOverlayService.EXTRA_AUTO_CAST_AFTER, false)) return;
        intent.removeExtra(RegionOverlayService.EXTRA_AUTO_CAST_AFTER);
        if (UpgradeService.isRunning()) {
            toast("正在刷写固件，暂不可投屏");
            return;
        }
        String fwErr = StreamingController.checkFirmwareSafety();
        if (fwErr != null) {
            toast(fwErr);
            setStatus(fwErr);
            return;
        }
        pendingCastNoLaunch = true;
        ui.post(this::requestMediaProjectionCast);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIAPROJ) {
            boolean noLaunch = pendingCastNoLaunch;
            pendingCastNoLaunch = false;
            if (resultCode == RESULT_OK && data != null) {
                boolean hasCrop = StreamingController.hasCustomRegion(this);
                boolean shouldLaunch = !noLaunch && !hasCrop && !StreamingController.targetAppPackage(this).isEmpty();
                StreamingController.startMediaProjection(this, resultCode, data, shouldLaunch,
                        (fps, sent, dropped, note) -> ui.post(() -> onMirrorStats(fps, sent, dropped, note)));
                setStatus("已启动高速录屏" + (hasCrop ? "（局部高清裁剪：" + StreamingController.regionLabel(this) + "）" : "（640×352 硬件缩放）"));
                if (noLaunch || hasCrop) {
                    ui.postDelayed(() -> {
                        try { moveTaskToBack(true); } catch (Throwable ignored) {}
                    }, 180L);
                }
            } else {
                toast("已取消系统录屏授权（可再点「开启投屏」或切到「ADB截图」）");
            }
            updateMapUi();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        consumeAutoCastIntent(getIntent());
        refreshBackupStatus();
        refreshPermBanner();
        updateMapUi();
        syncPipControls();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersiveMode();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (ThemeState.isFollowSystem(this) && sender != null) {
            ui.post(this::applyDayNightMode);
        }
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

    private void ensureStoragePermission() {
        try {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 3001);
            }
        } catch (Throwable ignored) {}
    }

    // ---------------- UI primitives ----------------
    private int dp(int v) { return Math.round(getResources().getDisplayMetrics().density * v); }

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
        sd.addState(new int[]{}, rr(0xFF101823, radiusDp, 0xFF243244, 1));
        return sd;
    }

    private TextView tv(String s, int spSize, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(spSize);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return t;
    }

    private TextView hint(String s) {
        TextView t = tv(s, 12, 0xFF94ABC7, false);
        t.setLineSpacing(0, 1.30f);
        return t;
    }

    private Button makeBtn(String text, boolean primary, boolean danger, Runnable r) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(7), dp(12), dp(7));
        b.setMinHeight(dp(44));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        if (primary) {
            b.setBackground(btnState(0xFF2563EB, 0xFF1D4ED8, 12, 0xFF60A5FA));
            b.setTextColor(0xFFFFFFFF);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        } else if (danger) {
            b.setBackground(btnState(0xFF3A161D, 0xFF541F29, 12, 0xFF9F3A4A));
            b.setTextColor(0xFFFECACA);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        } else {
            b.setBackground(btnState(0xFF15243A, 0xFF1F3554, 12, 0xFF2C4568));
            b.setTextColor(0xFFE2ECF9);
        }
        if (r != null) b.setOnClickListener(v -> r.run());
        return b;
    }

    private Button chipBtn(String text, Runnable r) {
        Button b = makeBtn(text, false, false, r);
        b.setTextSize(12);
        b.setMinHeight(dp(36));
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        return b;
    }

    private CheckBox makeCheck(String text, boolean checked, CompoundButton.OnCheckedChangeListener l) {
        CheckBox c = new CheckBox(this);
        c.setText(text);
        c.setTextSize(13);
        c.setTextColor(0xFFE6EFFB);
        c.setButtonTintList(ColorStateList.valueOf(0xFF3B82F6));
        c.setPadding(dp(4), dp(6), dp(4), dp(6));
        c.setChecked(checked);
        c.setOnCheckedChangeListener(l);
        return c;
    }

    private LinearLayout card(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rr(0xFF101B2E, 16, 0xFF1E314D, 1));
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        if (title != null && !title.isEmpty()) {
            TextView t = tv(title, 14, 0xFFF1F6FF, true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, dp(9));
            c.addView(t, lp);
        }
        return c;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private void addRow(LinearLayout r, View v, float weight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, weight);
        lp.setMargins(dp(3), dp(2), dp(3), dp(2));
        r.addView(v, lp);
    }

    private void addGap(LinearLayout parent, View child, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(bottomDp));
        parent.addView(child, lp);
    }

    private void styleInput(EditText e) {
        e.setTextSize(14);
        e.setTextColor(0xFFEAF2FF);
        e.setHintTextColor(0xFF6B809B);
        e.setBackground(rr(0xFF09111D, 10, 0xFF2B405C, 1));
        e.setPadding(dp(10), dp(7), dp(10), dp(7));
        e.setSingleLine(true);
    }

    // ---------------- main UI layout ----------------
    private void buildUi() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF060B14, 0xFF0B1524, 0xFF070E1A}));
        root.setPadding(dp(10), dp(10), dp(10), dp(10));

        // ---- Left Pane: Live Preview ----
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(rr(0xFF0B1420, 16, 0xFF1C2B40, 1));
        left.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -1, 0.55f);
        leftLp.setMargins(0, 0, dp(6), 0);
        root.addView(left, leftLp);

        // Top header bar: Title + single clean Connection Pill + ℹ 关于/免责 + ⚙ 高级
        LinearLayout head = row();
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.addView(tv("ClusterPad", 22, 0xFFF2F7FF, true));
        brand.addView(tv("v" + AppConfig.APP_VERSION + " · 仪表控制中心（固件 v" + AppConfig.BUNDLED_FW_VERSION + "）",
                12, 0xFF839AB8, false));
        head.addView(brand, new LinearLayout.LayoutParams(0, -2, 1f));

        tvConnPill = tv("● 等待仪表连入", 12, 0xFFFFC069, true);
        tvConnPill.setPadding(dp(10), dp(5), dp(10), dp(5));
        tvConnPill.setBackground(rr(0xFF2B2111, 12, 0xFF7A5622, 1));
        head.addView(tvConnPill);

        Button btnAbout = chipBtn("ℹ 免责/帮助", this::showAboutHelpDialog);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(-2, dp(34));
        abLp.setMargins(dp(6), 0, 0, 0);
        head.addView(btnAbout, abLp);

        Button btnAdv = chipBtn("⚙ 高级", this::showAdvancedDialog);
        LinearLayout.LayoutParams advLp = new LinearLayout.LayoutParams(-2, dp(34));
        advLp.setMargins(dp(6), 0, 0, 0);
        head.addView(btnAdv, advLp);
        addGap(left, head, 8);

        // Quick preview switch bar (跟随车机 / 白天 / 黑夜 / 驾驶模式) — 紫夜 removed cleanly
        LinearLayout quick = row();
        String[] tnames = {"跟随车机", "白天", "黑夜"};
        final String[] tvals = {ThemeState.THEME_MODE_AUTO, ThemeState.THEME_MODE_DAY, ThemeState.THEME_MODE_NIGHT};
        for (int i = 0; i < 3; i++) {
            final String v = tvals[i];
            themeChips[i] = chipBtn(tnames[i], () -> {
                if (ThemeState.THEME_MODE_AUTO.equals(v)) {
                    sp.edit().putString(ThemeState.KEY_THEME_MODE, ThemeState.THEME_MODE_AUTO).apply();
                    refreshDayNightPicker();
                    applyDayNightMode();
                } else {
                    selectTheme(v, true);
                }
            });
            addRow(quick, themeChips[i], 1f);
        }
        chipMode = chipBtn("模式：经济", () -> {
            previewMode = "ECO".equals(previewMode) ? "STD" : ("STD".equals(previewMode) ? "SPT" : "ECO");
            preview.setMode(previewMode);
            updateLeftChips();
        });
        addRow(quick, chipMode, 1.05f);
        addGap(left, quick, 8);

        // Interactive 1280x480 Preview
        preview = new ClusterPreviewView(this);
        preview.setBackground(rr(0xFF04080F, 12, 0xFF1F324D, 1));
        preview.setListener(new ClusterPreviewView.Listener() {
            @Override public void onWidgetSelected(int id) {
                setStatus("已选中「" + UiStyle.widgetName(id) + "」，可拖动调整位置（双击复位）");
            }

            @Override public void onWidgetDrag(int id, int x, int y, boolean finished) {
                int[] cur = UiStyle.absoluteGeometry(MainActivity.this, id);
                UiStyle.saveAbsoluteGeometry(MainActivity.this, id, x, y, cur[2], cur[3]);
                if (sender != null) sender.send(UiStyle.geometryFrame(MainActivity.this, id));
                if (finished) {
                    setStatus("已调整「" + UiStyle.widgetName(id) + "」位置 (" + x + "," + y + ")");
                }
            }
        });
        preview.setDoubleTapListener(id -> {
            UiStyle.clearGeometry(MainActivity.this, id);
            preview.refreshGeometry();
            toast("已复位「" + UiStyle.widgetName(id) + "」默认位置");
            setStatus("已复位「" + UiStyle.widgetName(id) + "」默认位置");
        });
        preview.setPipListener((x, y, w, h, finished) -> {
            StreamingController.setPipRect(MainActivity.this, x, y, w, h);
            syncPipControls();
            if (finished) {
                setStatus("已调整画中画：" + w + "×" + h + " @(" + x + "," + y + ")");
            }
        });
        preview.setV5EditListener(new ClusterPreviewView.V5EditListener() {
            @Override public void onV5WidgetSelected(ClusterWidgetId id) {
                setStatus(id != null ? ("v5 已选中「" + id.label + "」，拖动移动 / 右下橙点缩放") : "v5 编辑模式：点选任意控件调整");
            }
            @Override public void onV5LayoutChanged(ClusterLayoutConfig cfg) {
                preview.invalidate();
            }
        });
        Cpv5Transport.get().setFrameListener(() -> runOnUiThread(() -> {
            if (preview != null) preview.invalidate();
        }));
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        pvLp.setMargins(0, 0, 0, dp(6));
        left.addView(preview, pvLp);

        // v5.0 Quick Style & WYSIWYG Edit Strip (4 flagship styles + edit + OEM toggle)
        LinearLayout v5Bar = row();
        String[][] v5Presets = {
                {"星际视界", ClusterLayoutConfig.PRESET_HORIZON_PRO},
                {"泰坎双环", ClusterLayoutConfig.PRESET_TAYCAN_CHRONO},
                {"极光翼境", ClusterLayoutConfig.PRESET_AURORA_WING},
                {"黑胶剧场", ClusterLayoutConfig.PRESET_VINYL_STAGE}
        };
        for (final String[] pr : v5Presets) {
            addRow(v5Bar, chipBtn(pr[0], () -> {
                Cpv5Transport.get().setPreset(pr[1]);
                preview.invalidate();
                setStatus("已切换 v5 风格：" + pr[0]);
            }), 1f);
        }
        addRow(v5Bar, chipBtn("✏ 调布局", () -> {
            boolean next = !preview.isV5EditMode();
            preview.setV5EditMode(next);
            setStatus(next ? "已进入 v5 拖拽编辑模式：点选控件拖动位置，拖橙点缩放" : "已退出编辑模式并保存布局");
        }), 1f);
        addRow(v5Bar, chipBtn("切原厂", () -> {
            boolean next = !Cpv5Transport.get().isDisplayEnabled();
            Cpv5Transport.get().setDisplayEnabled(next);
            setStatus(next ? "已开启 v5.0 硬件解码仪表显示" : "已一键切回原厂仪表显示");
        }), 0.9f);
        addGap(left, v5Bar, 4);

        left.addView(hint("v5.0 全渲染硬解引擎：4 套旗舰风格一键切换；点「✏ 调布局」自由拖放 12 个控件；换壁纸/车模秒生效无需重刷；断链 3 秒或方向盘连按 3 次自动秒回原厂。"));

        tvStatusBar = tv("就绪 · CPV5 实时渲染引擎已在后台运行", 12, 0xFF93AAC7, false);
        tvStatusBar.setSingleLine(true);
        tvStatusBar.setPadding(dp(8), dp(5), dp(8), dp(5));
        tvStatusBar.setBackground(rr(0xFF080F1B, 8, 0xFF17263A, 1));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-1, -2);
        sbLp.setMargins(0, dp(6), 0, 0);
        left.addView(tvStatusBar, sbLp);

        // ---- Right Pane: 4 Clear Tabs ----
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackground(rr(0xFF0A1220, 18, 0xFF1C2E47, 1));
        right.setPadding(dp(12), dp(12), dp(12), dp(12));
        root.addView(right, new LinearLayout.LayoutParams(0, -1, 0.45f));

        LinearLayout tabBar = row();
        tabBar.setBackground(rr(0xFF070D18, 13, 0xFF1A2B43, 1));
        tabBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        String[] tabNames = {"联动", "外观", "刷写", "控台"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            tabButtons[i] = makeBtn(tabNames[i], false, false, () -> switchTab(idx));
            tabButtons[i].setTextSize(13);
            tabButtons[i].setMinHeight(dp(38));
            addRow(tabBar, tabButtons[i], 1f);
        }
        addGap(right, tabBar, 10);

        panels[0] = buildLiveTab();
        panels[1] = buildVisualTab();
        panels[2] = buildFlashTab();
        panels[3] = buildPhoneStudioTab();

        for (int i = 0; i < 4; i++) {
            ScrollView sv = new ScrollView(this);
            sv.setFillViewport(true);
            sv.setVerticalScrollBarEnabled(true);
            sv.setScrollbarFadingEnabled(false);
            sv.addView(panels[i], new ViewGroup.LayoutParams(-1, -2));
            tabScrolls[i] = sv;
            sv.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            right.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        }

        switchTab(0);
        setContentView(root);
    }

    private void switchTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 4; i++) {
            if (tabScrolls[i] != null) tabScrolls[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            boolean active = (i == idx);
            tabButtons[i].setBackground(active
                    ? rr(0xFF2563EB, 10, 0xFF60A5FA, 1)
                    : rr(0x00000000, 10, 0x00000000, 0));
            tabButtons[i].setTextColor(active ? 0xFFFFFFFF : 0xFF8FA7C6);
            tabButtons[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
        }
        if (idx == 2) {
            refreshDirtyBanners();
            refreshVehicleInfoUi();
            refreshAssetSourceChips();
        } else if (idx == 3) {
            refreshPhoneStudioUi();
        }
    }

    // ---------------- Tab 0: 仪表联动 (Default Home) ----------------
    private View buildLiveTab() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);

        // 1. Smart Permission Banner
        permBanner = new LinearLayout(this);
        permBanner.setOrientation(LinearLayout.HORIZONTAL);
        permBanner.setGravity(Gravity.CENTER_VERTICAL);
        permBanner.setPadding(dp(10), dp(8), dp(10), dp(8));
        permBanner.setBackground(rr(0xFF2B2111, 12, 0xFF7A5622, 1));
        tvPermStatus = tv("正在检查权限…", 13, 0xFFFFD38C, false);
        permBanner.addView(tvPermStatus, new LinearLayout.LayoutParams(0, -2, 1f));
        Button btnGrant = makeBtn("一键开启", true, false, () -> {
            PermissionAutoGrant.ensureNow(this, (ok, msg) -> {
                toast(msg);
                setStatus(msg);
                refreshPermBanner();
            });
        });
        btnGrant.setMinHeight(dp(34));
        btnGrant.setTextSize(13);
        permBanner.addView(btnGrant, new LinearLayout.LayoutParams(-2, dp(34)));
        addGap(l, permBanner, 8);

        // 2. Cockpit Layout Style Presets (3 clean presets)
        LinearLayout cStyle = card("座舱风格（一点即切）");
        String[] shortTitles = {"极简全景", "全能融合", "歌词剧场"};
        String[] shortSubs = {"不挡胎压·默认", "封面+地图同屏", "超大居中歌词"};
        LinearLayout rPreset = row();
        for (int i = 0; i < 3; i++) {
            final String pid = UiStyle.PRESET_IDS[i];
            final String titleLabel = shortTitles[i];
            Button b = makeBtn(shortTitles[i] + "\n" + shortSubs[i], false, false, () -> {
                UiStyle.applyLayoutPreset(this, pid);
                syncStyleControls();
                setStatus("已切换风格：" + titleLabel);
            });
            b.setTextSize(12);
            b.setMinHeight(dp(50));
            b.setLineSpacing(0, 1.15f);
            presetButtons[i] = b;
            addRow(rPreset, b, 1f);
        }
        cStyle.addView(rPreset);
        addGap(l, cStyle, 8);

        // 3. Universal App / Screen Casting & Nav Card (v3.7)
        LinearLayout cNav = card("车机 App / 画面投屏到仪表");

        LinearLayout rApp = row();
        btnTargetApp = chipBtn("投屏目标：" + StreamingController.targetAppLabel(this), this::showAppPickerDialog);
        addRow(rApp, btnTargetApp, 0.66f);
        addRow(rApp, chipBtn("推荐最佳布局", () -> {
            StreamingController.applyBestPipLayout(this);
            syncPipControls();
            updateMapUi();
            if (preview != null) {
                preview.setShowPipPreview(true);
                preview.invalidate();
            }
            setStatus("已应用推荐最佳画中画布局（544×300 · 无黑边 · 95%不透明）");
            toast("已应用推荐最佳布局");
        }), 0.34f);
        addGap(cNav, rApp, 4);

        LinearLayout rMap = row();
        btnMapToggle = makeBtn("开启投屏", true, false, () -> {
            if (UpgradeService.isRunning()) {
                toast("正在刷写固件，请等待刷写完成后再开启投屏");
                return;
            }
            if (StreamingController.isRunning()) {
                StreamingController.stop(this);
                if (preview != null) preview.setShowPipPreview(false);
                setStatus("已停止投屏");
            } else {
                String fwErr = StreamingController.checkFirmwareSafety();
                if (fwErr != null) {
                    toast(fwErr);
                    setStatus(fwErr);
                    return;
                }
                String eng = StreamingController.castEngine(this);
                boolean hasCrop = StreamingController.hasCustomRegion(this);
                String targetPkg = StreamingController.targetAppPackage(this);
                boolean preferMp = StreamingController.ENGINE_MEDIAPROJ.equals(eng)
                        || (StreamingController.ENGINE_AUTO.equals(eng) && (hasCrop || targetPkg.isEmpty()));
                if (preferMp) {
                    pendingCastNoLaunch = hasCrop || targetPkg.isEmpty();
                    requestMediaProjectionCast();
                } else {
                    StreamingController.startAdb(this,
                            (fps, sent, dropped, note) -> ui.post(() -> onMirrorStats(fps, sent, dropped, note)));
                    setStatus("正在启动投屏（" + StreamingController.engineLabel(eng) + "）…");
                }
            }
            updateMapUi();
        });
        btnMapShape = makeBtn("样式：画中画", false, false, () -> {
            boolean nextPip = !StreamingController.pipModeEnabled(this);
            StreamingController.setPipMode(this, nextPip);
            updateMapUi();
            syncPipControls();
            if (preview != null) preview.setShowPipPreview(nextPip);
            setStatus("投屏样式：" + (nextPip ? "无黑边画中画（不挡胎压/时速）" : "全屏显示"));
        });
        addRow(rMap, btnMapToggle, 0.58f);
        addRow(rMap, btnMapShape, 0.42f);
        addGap(cNav, rMap, 4);

        LinearLayout rEngine = row();
        btnCastEngine = chipBtn("引擎：" + StreamingController.engineLabel(StreamingController.castEngine(this)),
                this::showCastEnginePicker);
        addRow(rEngine, btnCastEngine, 0.64f);
        addRow(rEngine, chipBtn("🧪 探测投屏", () -> {
            toast("正在探测高德离屏/虚拟副屏/截图速度…");
            io.execute(() -> {
                String rep = StreamingController.runCastDiagnosticProbe(this);
                ui.post(() -> showTextScrollDialog("投屏与壁纸热推实车探测报告（已写入日志）", rep));
            });
        }), 0.36f);
        addGap(cNav, rEngine, 4);

        LinearLayout rScreen = row();
        btnScaleMode = chipBtn("比例：居中裁满", () -> {
            boolean isCover = StreamingController.SCALE_COVER.equals(StreamingController.scaleMode(this));
            StreamingController.setScaleMode(this, isCover ? StreamingController.SCALE_CONTAIN : StreamingController.SCALE_COVER);
            updateMapUi();
            setStatus("画面比例：" + (isCover ? "完整画面（不变形）" : "居中裁满（不变形无黑边）"));
        });
        btnCropRegion = chipBtn("截屏区域：" + StreamingController.regionLabel(this), this::showCropRegionMenu);
        addRow(rScreen, btnScaleMode, 0.34f);
        addRow(rScreen, btnCropRegion, 0.38f);
        addRow(rScreen, chipBtn("📐 去桌面框选", this::startDesktopRegionPicker), 0.28f);
        addGap(cNav, rScreen, 4);

        LinearLayout rPipBar = row();
        btnPipFold = chipBtn("▾ 展开画中画微调 / 预览拖改大小", () -> {
            pipExpanded = !pipExpanded;
            if (pipTunerBox != null) pipTunerBox.setVisibility(pipExpanded ? View.VISIBLE : View.GONE);
            if (preview != null) preview.setShowPipPreview(pipExpanded || StreamingController.isRunning());
            btnPipFold.setText(pipExpanded ? "▴ 收起画中画微调" : "▾ 展开画中画微调 / 预览拖改大小");
        });
        addRow(rPipBar, btnPipFold, 0.66f);
        addRow(rPipBar, chipBtn("切到目标App", () -> {
            String pkg = StreamingController.targetAppPackage(this);
            if (pkg == null || pkg.isEmpty()) { toast("请先选择投屏目标 App"); return; }
            new Thread(() -> {
                boolean ok = StreamingController.launchTargetAppIfSelected(this);
                ui.post(() -> toast(ok ? "已尝试切到目标 App" : "拉起失败，请手动打开目标 App"));
            }, "manual-switch-cast").start();
        }), 0.34f);
        addGap(cNav, rPipBar, 4);

        // PiP custom size, position & opacity sliders (collapsed by default for cleaner UI)
        pipTunerBox = new LinearLayout(this);
        pipTunerBox.setOrientation(LinearLayout.VERTICAL);
        pipTunerBox.setPadding(dp(8), dp(6), dp(8), dp(4));
        pipTunerBox.setBackground(rr(0xFF0A1422, 10, 0xFF20344E, 1));
        pipTunerBox.setVisibility(pipExpanded ? View.VISIBLE : View.GONE);

        tvPipWVal = tv("", 12, 0xFFEAF2FF, true);
        sbPipW = makePipSlider(740, p -> { // 220..960
            int[] pr = StreamingController.pipRect(this);
            int nw = 220 + p;
            tvPipWVal.setText(nw + "px");
            StreamingController.setPipRect(this, pr[0], pr[1], nw, pr[3]);
            if (preview != null) { preview.setShowPipPreview(true); preview.invalidate(); }
        });
        addGap(pipTunerBox, makeSliderRow("画中画宽", sbPipW, tvPipWVal), 2);

        tvPipHVal = tv("", 12, 0xFFEAF2FF, true);
        sbPipH = makePipSlider(300, p -> { // 140..440
            int[] pr = StreamingController.pipRect(this);
            int nh = 140 + p;
            tvPipHVal.setText(nh + "px");
            StreamingController.setPipRect(this, pr[0], pr[1], pr[2], nh);
            if (preview != null) { preview.setShowPipPreview(true); preview.invalidate(); }
        });
        addGap(pipTunerBox, makeSliderRow("画中画高", sbPipH, tvPipHVal), 2);

        tvPipXVal = tv("", 12, 0xFFEAF2FF, true);
        sbPipX = makePipSlider(1060, p -> { // 0..1060
            int[] pr = StreamingController.pipRect(this);
            int nx = Math.min(p, Math.max(0, 1280 - pr[2]));
            tvPipXVal.setText(nx + "");
            StreamingController.setPipRect(this, nx, pr[1], pr[2], pr[3]);
            if (preview != null) { preview.setShowPipPreview(true); preview.invalidate(); }
        });
        addGap(pipTunerBox, makeSliderRow("左右位置", sbPipX, tvPipXVal), 2);

        tvPipYVal = tv("", 12, 0xFFEAF2FF, true);
        sbPipY = makePipSlider(340, p -> { // 0..340
            int[] pr = StreamingController.pipRect(this);
            int ny = Math.min(p, Math.max(0, 480 - pr[3]));
            tvPipYVal.setText(ny + "");
            StreamingController.setPipRect(this, pr[0], ny, pr[2], pr[3]);
            if (preview != null) { preview.setShowPipPreview(true); preview.invalidate(); }
        });
        addGap(pipTunerBox, makeSliderRow("上下位置", sbPipY, tvPipYVal), 2);

        tvPipOpVal = tv("", 12, 0xFFEAF2FF, true);
        sbPipOp = makePipSlider(70, p -> { // 30..100%
            int op = 30 + p;
            tvPipOpVal.setText(op + "%");
            StreamingController.setPipOpacity(this, op);
            if (preview != null) { preview.setShowPipPreview(true); preview.invalidate(); }
        });
        pipTunerBox.addView(makeSliderRow("透明度", sbPipOp, tvPipOpVal));
        addGap(cNav, pipTunerBox, 4);

        tvMapStatus = hint("实时投屏：未开启（注：投屏抓取当前前台屏幕；开启后自动拉起目标 App）");
        addGap(cNav, tvMapStatus, 4);

        LinearLayout rNavSub = row();
        cbAmap = makeCheck("同步导航转向文字卡片",
                sp.getBoolean(ThemeState.KEY_AMAP_NAV, true), (v, checked) -> {
                    if (loadingUi) return;
                    sp.edit().putBoolean(ThemeState.KEY_AMAP_NAV, checked).apply();
                    if (!checked) NavController.hideCard(this);
                });
        addRow(rNavSub, cbAmap, 0.76f);
        addRow(rNavSub, chipBtn("隐藏卡片", () -> {
            NavController.hideCard(this);
            preview.invalidate();
            setStatus("已隐藏导航卡片");
        }), 0.24f);
        cNav.addView(rNavSub);
        addGap(l, cNav, 8);

        // 4. Music, Album Cover & Lyrics Card
        LinearLayout cMusic = card("音乐、专辑封面与歌词");
        cbBt = makeCheck("同步蓝牙 / 音乐歌词到仪表",
                sp.getBoolean(ThemeState.KEY_BT_LYRICS, true), (v, checked) -> {
                    if (loadingUi) return;
                    sp.edit().putBoolean(ThemeState.KEY_BT_LYRICS, checked).apply();
                    showLyric = checked;
                    preview.setShowLyric(checked);
                });
        cMusic.addView(cbBt);

        cbShowAlbum = makeCheck("显示专辑封面与歌名/歌手（可按需关闭）",
                UiStyle.showAlbum(this), (v, checked) -> {
                    if (loadingUi) return;
                    UiStyle.setShowAlbum(this, checked);
                    preview.invalidate();
                    setStatus(checked ? "已开启专辑封面与歌名/歌手" : "已关闭专辑封面，仅显示大字歌词");
                });
        cMusic.addView(cbShowAlbum);

        LinearLayout rFont = row();
        addRow(rFont, tv("歌词字号", 13, 0xFFB8CCE4, false), 0.25f);
        sbLyricFont = new SeekBar(this);
        sbLyricFont.setProgressTintList(ColorStateList.valueOf(0xFF4DA3FF));
        sbLyricFont.setThumbTintList(ColorStateList.valueOf(0xFF7FC1FF));
        sbLyricFont.setMax(26); // 18..44px
        sbLyricFont.setProgress(Math.max(0, UiStyle.rawLyricFont(this) - 18));
        tvLyricFontVal = tv(UiStyle.lyricFont(this) + "px", 13, 0xFFEAF2FF, true);
        sbLyricFont.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = 18 + progress;
                tvLyricFontVal.setText(v + "px");
                if (preview != null) {
                    preview.setStyle(v, UiStyle.navFont(MainActivity.this), UiStyle.lyricLines(MainActivity.this));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                int v = 18 + seekBar.getProgress();
                sp.edit().putInt(UiStyle.KEY_LYRIC_FONT, v).apply();
                UiStyle.sendLyricStyleForce(MainActivity.this);
                setStatus("歌词字号已设为 " + v + "px");
            }
        });
        addRow(rFont, sbLyricFont, 0.57f);
        addRow(rFont, tvLyricFontVal, 0.18f);
        addGap(cMusic, rFont, 4);

        LinearLayout rLyrAct = row();
        addRow(rLyrAct, chipBtn("选歌词", this::searchLyricCandidates), 0.24f);
        addRow(rLyrAct, chipBtn("-0.5s", () -> adjustLyricOffset(-500)), 0.18f);
        tvLyricOffset = tv("0.0s", 12, 0xFFB8CCE4, false);
        tvLyricOffset.setGravity(Gravity.CENTER);
        addRow(rLyrAct, tvLyricOffset, 0.16f);
        addRow(rLyrAct, chipBtn("+0.5s", () -> adjustLyricOffset(500)), 0.18f);
        addRow(rLyrAct, chipBtn("测试歌词", () -> {
            showLyric = true;
            preview.setShowLyric(true);
            NavNotificationService.sendTestLyric(this);
            preview.invalidate();
            setStatus("已发送测试歌词");
        }), 0.24f);
        cMusic.addView(rLyrAct);
        LinearLayout rLyrMode = row();
        btnLyricMode = chipBtn(lyricModeLabel(), () -> {
            String cur = sp.getString(NavNotificationService.KEY_LYRIC_MODE, "both");
            String next = "both".equals(cur) ? "native" : ("native".equals(cur) ? "overlay" : "both");
            sp.edit().putString(NavNotificationService.KEY_LYRIC_MODE, next).apply();
            NavNotificationService.syncSubpageConfig(this);
            refreshSubpageTripUi();
            setStatus("歌词位置已设为：" + lyricModeLabel());
        });
        cbSubpageTrip = makeCheck("原生第5块：行程/实时电耗",
                sp.getBoolean(NavNotificationService.KEY_SUBPAGE_TRIP, true), (v, checked) -> {
                    if (loadingUi) return;
                    sp.edit().putBoolean(NavNotificationService.KEY_SUBPAGE_TRIP, checked).apply();
                    NavNotificationService.syncSubpageConfig(this);
                    refreshSubpageTripUi();
                });
        addRow(rLyrMode, btnLyricMode, 0.44f);
        addRow(rLyrMode, cbSubpageTrip, 0.56f);
        addGap(cMusic, rLyrMode, 4);
        updateLyricOffsetLabel();
        addGap(l, cMusic, 8);

        // 5. Native Subpage Ring & Real-Time Trip / Energy Card (v4.0+)
        LinearLayout cTrip = card("原生功能块与实时能耗（v4.0+ 方向盘左/右切换）");
        tvSubpageInfo = tv("当前功能块：等待 v4.0+ 仪表连接…", 12, 0xFF9AB4D1, false);
        cTrip.addView(tvSubpageInfo);
        tvTripSummary = tv("本次行程：暂无数据（需刷入 v4.0+ 固件后从仪表 MCU 实时采集）", 12, 0xFFEAF2FF, true);
        addGap(cTrip, tvTripSummary, 3);
        LinearLayout rTripAct = row();
        addRow(rTripAct, chipBtn("归档清零", () -> {
            TripHistoryStore.TripRecord rec = TripHistoryStore.archiveCurrent(this);
            Protocol.fromPrefs(this).send(Protocol.tripReset());
            refreshSubpageTripUi();
            setStatus(rec != null ? String.format(Locale.US, "已归档 %.1fkm / %.2fkWh 并清零",
                    rec.tripD10 / 10.0, rec.netWhX10 / 10000.0) : "已发送行程清零指令");
        }), 0.25f);
        addRow(rTripAct, chipBtn("行程账本", () ->
                showTextScrollDialog("历史行程与电费账本", TripHistoryStore.formatHistoryReport(this))), 0.25f);
        addRow(rTripAct, chipBtn("电价设置", this::showElecPriceDialog), 0.25f);
        addRow(rTripAct, chipBtn("探测车况", () -> {
            toast("正在只读探测车机 VHAL 属性…");
            io.execute(() -> {
                String rep = VhalProbe.runReadOnlyProbe(this);
                ui.post(() -> showTextScrollDialog("车机 VHAL 只读属性探测（已写入日志）", rep));
            });
        }), 0.25f);
        addGap(cTrip, rTripAct, 4);
        addGap(l, cTrip, 8);

        // 5. Date & Day/Night Theme Card
        LinearLayout cDate = card("日期与日夜配色");
        LinearLayout rDate = row();
        cbDate = makeCheck("底部正中显示日期（可拖动）",
                sp.getBoolean(ThemeState.KEY_SYNC_DATE, true), (v, checked) -> {
                    if (loadingUi) return;
                    sp.edit().putBoolean(ThemeState.KEY_SYNC_DATE, checked).apply();
                    showDate = checked;
                    preview.setShowDate(checked);
                    if (checked) {
                        sendDate(ThemeState.todayLabel());
                    } else if (sender != null) {
                        sender.send(Protocol.setVisible(Protocol.ID_DATE, false));
                    }
                });
        addRow(rDate, cbDate, 0.68f);
        addRow(rDate, chipBtn("复位正中", () -> {
            UiStyle.clearGeometry(this, Protocol.ID_DATE);
            preview.refreshGeometry();
            sendDate(ThemeState.todayLabel());
            toast("日期已复位到底部正中");
        }), 0.32f);
        addGap(cDate, rDate, 4);

        rgDayNight = new RadioGroup(this);
        rgDayNight.setOrientation(RadioGroup.HORIZONTAL);
        rbFollowCar = makeRadio("跟随车机");
        rbForceDay = makeRadio("白天(黑字)");
        rbForceNight = makeRadio("夜间(白字)");
        rgDayNight.addView(rbFollowCar);
        rgDayNight.addView(rbForceDay);
        rgDayNight.addView(rbForceNight);
        refreshDayNightPicker();
        rgDayNight.setOnCheckedChangeListener((group, checkedId) -> {
            if (loadingUi) return;
            String m = checkedId == rbForceDay.getId() ? ThemeState.THEME_MODE_DAY
                    : (checkedId == rbForceNight.getId() ? ThemeState.THEME_MODE_NIGHT
                    : ThemeState.THEME_MODE_AUTO);
            sp.edit().putString(ThemeState.KEY_THEME_MODE, m).apply();
            applyDayNightMode();
        });
        cDate.addView(rgDayNight);
        addGap(l, cDate, 6);

        syncStyleControls();
        return l;
    }

    private RadioButton makeRadio(String text) {
        RadioButton r = new RadioButton(this);
        r.setText(text);
        r.setTextSize(13);
        r.setTextColor(0xFFDCE9F8);
        r.setButtonTintList(ColorStateList.valueOf(0xFF4DA3FF));
        r.setPadding(dp(2), dp(2), dp(8), dp(2));
        return r;
    }

    // ---------------- Tab 1: 壁纸与车模 ----------------
    private View buildVisualTab() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);

        // Prominent amber dirty banner when assets changed since last flash
        visualDirtyBanner = new LinearLayout(this);
        visualDirtyBanner.setOrientation(LinearLayout.HORIZONTAL);
        visualDirtyBanner.setGravity(Gravity.CENTER_VERTICAL);
        visualDirtyBanner.setPadding(dp(10), dp(8), dp(10), dp(8));
        visualDirtyBanner.setBackground(rr(0xFF3A270C, 12, 0xFFB87C24, 1));
        TextView tvDirty = tv("⚠ 素材已修改，尚未刷入仪表！", 12, 0xFFFFD899, true);
        visualDirtyBanner.addView(tvDirty, new LinearLayout.LayoutParams(0, -2, 1f));
        Button btnGoFlash = makeBtn("去刷写 →", true, false, () -> switchTab(2));
        btnGoFlash.setMinHeight(dp(32));
        btnGoFlash.setTextSize(12);
        visualDirtyBanner.addView(btnGoFlash, new LinearLayout.LayoutParams(-2, dp(32)));
        visualDirtyBanner.setVisibility(View.GONE);
        addGap(l, visualDirtyBanner, 8);

        // 1. Wallpapers
        LinearLayout cWp = card("仪表壁纸（自动裁剪 1280×480 · 刷写后生效）");
        LinearLayout rDay = row();
        tvDayName = tv("白天：内置城堡", 13, 0xFFDCE9F8, false);
        addRow(rDay, tvDayName, 0.46f);
        addRow(rDay, chipBtn("选图", () -> pickImage(REQ_DAY)), 0.27f);
        btnRecropDay = chipBtn("重裁", () -> recropWallpaper("day"));
        addRow(rDay, btnRecropDay, 0.27f);
        addGap(cWp, rDay, 4);

        LinearLayout rNight = row();
        tvNightName = tv("夜间：内置星空", 13, 0xFFDCE9F8, false);
        addRow(rNight, tvNightName, 0.46f);
        addRow(rNight, chipBtn("选图", () -> pickImage(REQ_NIGHT)), 0.27f);
        btnRecropNight = chipBtn("重裁", () -> recropWallpaper("night"));
        addRow(rNight, btnRecropNight, 0.27f);
        addGap(cWp, rNight, 6);

        LinearLayout rDim = row();
        addRow(rDim, tv("夜间暗度", 13, 0xFFB8CCE4, false), 0.25f);
        sbDim = new SeekBar(this);
        sbDim.setMax(70);
        sbDim.setProgress(nightDim);
        sbDim.setProgressTintList(ColorStateList.valueOf(0xFF4DA3FF));
        sbDim.setThumbTintList(ColorStateList.valueOf(0xFF7FC1FF));
        tvDimVal = tv(nightDim + "%", 13, 0xFFEAF2FF, true);
        sbDim.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int p, boolean fromUser) {
                nightDim = p;
                tvDimVal.setText(p + "%");
                if (preview != null) preview.setNightDim(p);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                sp.edit().putInt("night_dim", nightDim).apply();
                invalidateBuiltPackage();
            }
        });
        addRow(rDim, sbDim, 0.57f);
        addRow(rDim, tvDimVal, 0.18f);
        addGap(cWp, rDim, 6);

        LinearLayout rWpAct = row();
        addRow(rWpAct, makeBtn("单图生成日/夜", false, false, () -> pickImage(REQ_SINGLE)), 0.52f);
        addRow(rWpAct, makeBtn("恢复内置壁纸", false, false, this::resetWallpapers), 0.48f);
        cWp.addView(rWpAct);
        addGap(l, cWp, 8);

        // 2. Drive Mode Icons (with reset buttons)
        LinearLayout cIcon = card("驾驶模式图标（256×256 · 刷写后生效）");
        addGap(cIcon, hint("可选替换经济 / 标准 / 运动图标；想保留原厂图标请到「③ 刷写」选择「原厂」。"), 6);
        LinearLayout rIc = row();
        tvIconEco = tv("内置", 11, 0xFF8CA4C2, false);
        tvIconStd = tv("内置", 11, 0xFF8CA4C2, false);
        tvIconSpt = tv("内置", 11, 0xFF8CA4C2, false);
        addRow(rIc, makeIconColumn("经济图标", tvIconEco, REQ_ICON_ECO, "eco"), 1f);
        addRow(rIc, makeIconColumn("标准图标", tvIconStd, REQ_ICON_STD, "std"), 1f);
        addRow(rIc, makeIconColumn("运动图标", tvIconSpt, REQ_ICON_SPT, "spt"), 1f);
        cIcon.addView(rIc);
        addGap(l, cIcon, 8);

        // 3. 30-piece Car Model
        LinearLayout cCar = card("30 层车模（转向灯已精准对齐）");
        tvCarStatus = tv("车模：已内置精准对齐版 30 图层", 13, 0xFFB8CCE4, false);
        addGap(cCar, tvCarStatus, 6);
        LinearLayout rCar = row();
        addRow(rCar, chipBtn("选文件夹", this::pickNomCarFolder), 0.34f);
        addRow(rCar, chipBtn("选 ZIP", this::pickNomCarZip), 0.33f);
        addRow(rCar, chipBtn("内置示例", this::loadBuiltinNomCar), 0.33f);
        cCar.addView(rCar);
        addGap(l, cCar, 8);

        // 4. Live Uploaded Wallpaper Hot-Push (firmware v3.9+ sub 26, RAM preview; flash to make permanent!)
        LinearLayout cLiveWp = card("⚡ 实时热推上传壁纸（免重刷预览 · 固件 v3.9+）");
        tvLiveWpStatus = hint(LiveWallpaperPusher.statusSummary());
        addGap(cLiveWp, tvLiveWpStatus, 4);
        LinearLayout rLive = row();
        addRow(rLive, makeBtn("立即热推当前壁纸", true, false, () -> {
            LiveWallpaperPusher.pushCurrentThemeAsync(this, true);
            ui.postDelayed(() -> {
                if (tvLiveWpStatus != null) tvLiveWpStatus.setText(LiveWallpaperPusher.statusSummary());
            }, 350);
            toast("已触发壁纸热推（仅内存生效，建议最终刷写固定）");
        }), 0.58f);
        addRow(rLive, makeBtn("恢复刷写底图", false, false, () -> {
            int th = ThemeState.isNight(this) ? 1 : 2;
            LiveWallpaperPusher.clearAsync(this, th);
            ui.postDelayed(() -> {
                if (tvLiveWpStatus != null) tvLiveWpStatus.setText(LiveWallpaperPusher.statusSummary());
            }, 350);
        }), 0.42f);
        addGap(cLiveWp, rLive, 4);
        cLiveWp.addView(hint("注：上传壁纸会自动热推到仪表 RAM（1280×480，堆不足自动降级 640×240）；断电重启需等待车机重连补推，建议满意后去「③ 刷写」固定。"));
        addGap(l, cLiveWp, 8);

        // 5. Complete Asset & Car-Light Coordinate Spec Sheet
        LinearLayout cSpec = card("📐 素材尺寸与 30 层车模灯位坐标参考");
        cSpec.addView(hint("壁纸 1280×480 | 图标收 256×256（打包为 158×39 / 67×25） | 车模需 30/30 PNG 尺寸严格一致。"));
        cSpec.addView(chipBtn("查看完整尺寸与 30 层车灯坐标偏移表", () ->
                showTextScrollDialog("素材尺寸与 30 层车模灯位参考（E260S）", AssetSpec.readableReport())));
        addGap(l, cSpec, 8);

        // 6. Future Online Theme Library Placeholder
        LinearLayout cLib = card("在线主题套装库（敬请期待）");
        cLib.addView(hint("后续将提供多套精选壁纸 / 图标 / 30 层车模一键下载切换。当前可去「④ 手机控台」上传裁剪或导入套装。"));
        addGap(l, cLib, 8);

        addGap(l, makeBtn("前往「③ 刷写」生成并刷入仪表 →", true, false, () -> switchTab(2)), 6);
        refreshWallpaperLabels();
        refreshDirtyBanners();
        return l;
    }

    private View makeIconColumn(String label, TextView statusTv, int req, final String slot) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        Button b = chipBtn(label, () -> pickImage(req));
        box.addView(b, new LinearLayout.LayoutParams(-1, dp(36)));
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, dp(3), 0, dp(2));
        box.addView(statusTv);
        Button rst = chipBtn("恢复默认", () -> resetSingleIcon(slot));
        rst.setTextSize(10);
        rst.setPadding(dp(4), dp(2), dp(4), dp(2));
        box.addView(rst, new LinearLayout.LayoutParams(-1, dp(26)));
        return box;
    }

    // ---------------- Tab 2: 刷写仪表（重做版） ----------------
    private void packV5AndVerify() {
        setStatus("正在打包 v5.0 硬解显示引擎固件并执行 SafetyGuard 体检…");
        final boolean confirmed = confirmReady && cbConfirm != null && cbConfirm.isChecked();
        new Thread(() -> {
            try {
                File outZip = new File(getFilesDir(), "cluster_ICsystem_v5.zip");
                FirmwarePacker.packV5FromAssets(MainActivity.this, outZip);
                SafetyGuard.Report rep = SafetyGuard.inspect(MainActivity.this, outZip, "v5", confirmed, false);
                runOnUiThread(() -> {
                    expectedMode = "v5";
                    lastZip = outZip;
                    lastReport = rep;
                    renderGateSummary(rep);
                    if (btnFlash != null) btnFlash.setEnabled(rep.ok);
                    if (btnForceFlash != null) btnForceFlash.setVisibility(rep.canForceOverride ? View.VISIBLE : View.GONE);
                    setStatus(rep.ok ? "v5.0 固件体检通过！挂 P 档后可点击刷写" : "v5.0 固件体检未通过，请查看详情");
                });
            } catch (Throwable t) {
                runOnUiThread(() -> setStatus("v5.0 打包失败: " + t.getMessage()));
            }
        }, "PackV5").start();
    }

    private View buildFlashTab() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);

        flashDirtyBanner = new LinearLayout(this);
        flashDirtyBanner.setOrientation(LinearLayout.HORIZONTAL);
        flashDirtyBanner.setGravity(Gravity.CENTER_VERTICAL);
        flashDirtyBanner.setPadding(dp(12), dp(8), dp(12), dp(8));
        flashDirtyBanner.setBackground(rr(0xFF3A2408, 12, 0xFFF59E0B, 1));
        flashDirtyBanner.addView(tv("⚠ 外观素材有未刷写变更，请重新点击「打包并体检」", 12, 0xFFFDE68A, true));
        flashDirtyBanner.setVisibility(View.GONE);
        addGap(l, flashDirtyBanner, 8);

        // 1. Hero Firmware Baseline Card
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0E2544, 0xFF0C1E35}));
        ((GradientDrawable) hero.getBackground()).setCornerRadius(dp(16));
        ((GradientDrawable) hero.getBackground()).setStroke(dp(1), 0xFF2D5EA3);
        hero.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout heroTop = row();
        TextView heroTitle = tv("固件刷写中心", 16, 0xFFFFFFFF, true);
        heroTop.addView(heroTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView pillStable = tv("● v" + AppConfig.BUNDLED_FW_VERSION + " 全功能版", 11, 0xFF86EFAC, true);
        pillStable.setPadding(dp(9), dp(4), dp(9), dp(4));
        pillStable.setBackground(rr(0xFF0E2B1E, 10, 0xFF22C55E, 1));
        heroTop.addView(pillStable);
        addGap(hero, heroTop, 6);

        tvBaseMode = tv("当前底包：v" + AppConfig.BUNDLED_FW_VERSION + " 硬解显示引擎（3.7KB 极简双钩 · 30fps 1280×480 硬件 JPEG + 全量警示灯透传）",
                12, 0xFFBFD7F5, false);
        addGap(hero, tvBaseMode, 6);
        hero.addView(tv("① 一键打包体检 v5.0  →  ② 挂 P 档拉手刹确认  →  ③ 一键刷写并自动监控（壁纸/车模今后秒生效无需重刷）",
                11, 0xFF8CB0DA, false));
        addGap(hero, makeBtn("🚀 打包并体检 v5.0 硬解引擎固件", true, false, this::packV5AndVerify), 0);
        addGap(l, hero, 8);

        // 2. Live 5-Step Progress Stepper + Progress Readout Card
        LinearLayout cProg = card("刷写进度与阶段监控");
        LinearLayout stepRow = row();
        String[] stepNames = {"1 打包", "2 体检", "3 上传", "4 校验", "5 安装"};
        for (int i = 0; i < 5; i++) {
            TextView sv = tv(stepNames[i], 10, 0xFF7B93B2, true);
            sv.setGravity(Gravity.CENTER);
            sv.setPadding(dp(2), dp(6), dp(2), dp(6));
            sv.setBackground(rr(0xFF0B1422, 9, 0xFF1E3048, 1));
            sv.setSingleLine(true);
            flashStepViews[i] = sv;
            addRow(stepRow, sv, 1f);
        }
        addGap(cProg, stepRow, 8);

        LinearLayout stageMeta = row();
        tvFlashStage = tv("准备就绪", 13, 0xFF93C5FD, true);
        stageMeta.addView(tvFlashStage, new LinearLayout.LayoutParams(0, -2, 1f));
        tvFlashElapsed = tv("耗时 00:00", 11, 0xFF8CA4C2, false);
        tvFlashElapsed.setTypeface(Typeface.MONOSPACE);
        stageMeta.addView(tvFlashElapsed);
        addGap(cProg, stageMeta, 6);

        pbUpgrade = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pbUpgrade.setMax(100);
        pbUpgrade.setProgressTintList(ColorStateList.valueOf(0xFF3B82F6));
        pbUpgrade.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF1A2940));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(-1, dp(8));
        pbLp.setMargins(0, 0, 0, dp(6));
        cProg.addView(pbUpgrade, pbLp);

        tvProgress = tv("等待打包，请先点击下方「① 生成升级包并体检」", 12, 0xFFC8DCF4, false);
        cProg.addView(tvProgress);

        tvFlashMeta = tv("", 11, 0xFF7E98B8, false);
        tvFlashMeta.setTypeface(Typeface.MONOSPACE);
        tvFlashMeta.setPadding(0, dp(4), 0, 0);
        cProg.addView(tvFlashMeta);
        addGap(l, cProg, 8);

        // 3. Asset Strategy Card
        LinearLayout cSrc = card("素材策略（可选保留原厂，仅更新功能）");
        addGap(cSrc, makeAssetSrcRow("壁纸", srcWpBtns, s -> { AssetOptions.setWpSource(this, s); onAssetSourceChanged(); }), 5);
        addGap(cSrc, makeAssetSrcRow("图标", srcIconBtns, s -> { AssetOptions.setIconSource(this, s); onAssetSourceChanged(); }), 5);
        cSrc.addView(makeAssetSrcRow("车模", srcCarBtns, s -> { AssetOptions.setCarSource(this, s); onAssetSourceChanged(); }));
        refreshAssetSourceChips();
        addGap(l, cSrc, 8);

        // 4. Primary Action & Safety Gate Card
        LinearLayout cAct = card("安全体检与刷写执行");
        btnBuild = makeBtn("① 生成升级包并体检", true, false, this::buildCustomPackage);
        btnBuild.setMinHeight(dp(44));
        addGap(cAct, btnBuild, 8);

        gateContainer = new LinearLayout(this);
        gateContainer.setOrientation(LinearLayout.VERTICAL);
        gateContainer.setVisibility(View.GONE);
        addGap(cAct, gateContainer, 8);

        LinearLayout confirmBox = new LinearLayout(this);
        confirmBox.setOrientation(LinearLayout.VERTICAL);
        confirmBox.setBackground(rr(0xFF0A1423, 12, 0xFF203452, 1));
        confirmBox.setPadding(dp(10), dp(6), dp(10), dp(6));
        cbConfirm = makeCheck("② 手动确认：已挂 P 档、拉紧手刹且供电稳定", false, (v, checked) -> {
            confirmGen++;
            confirmCountdown = 0;
            confirmReady = checked;
            if (!checked) {
                tvConfirm.setText("");
                if (btnFlash != null) btnFlash.setEnabled(false);
                if (btnForceFlash != null) btnForceFlash.setVisibility(View.GONE);
            } else {
                tvConfirm.setText("✓ 已手动确认 P 档 + 手刹");
                recheckLastPackage();
            }
        });
        confirmBox.addView(cbConfirm);
        tvConfirm = tv("", 11, 0xFF60A5FA, true);
        tvConfirm.setPadding(dp(30), 0, 0, dp(2));
        confirmBox.addView(tvConfirm);
        addGap(cAct, confirmBox, 8);

        btnFlash = makeBtn("③ 开始刷写到仪表", true, false, () -> confirmAndStartUpgrade(false));
        btnFlash.setMinHeight(dp(46));
        btnFlash.setEnabled(false);
        addGap(cAct, btnFlash, 6);

        btnForceFlash = makeBtn("⚠ 坚持刷入（跳过车型/哈希警告 · 高风险）", false, true, this::showForceFlashDialog);
        btnForceFlash.setMinHeight(dp(40));
        btnForceFlash.setVisibility(View.GONE);
        cAct.addView(btnForceFlash);
        addGap(l, cAct, 8);

        // 5. Vehicle Identity & Diagnostics Card
        LinearLayout cVeh = card("车型与仪表识别（cmd 112）");
        tvVehicleInfo = tv("读取中…", 12, 0xFFB8CCE4, false);
        addGap(cVeh, tvVehicleInfo, 6);
        LinearLayout rVeh = row();
        addRow(rVeh, chipBtn("探测仪表 112", this::probeCluster112), 0.52f);
        addRow(rVeh, chipBtn("导出车型指纹", () -> switchTab(3)), 0.48f);
        cVeh.addView(rVeh);
        addGap(l, cVeh, 8);

        // 6. Safe Factory Rollback card + FAT32 USB guide
        LinearLayout cBack = card("原厂安全兜底 & U 盘救砖");
        LinearLayout rBack = row();
        tvBackupStatus = tv("原厂备份检查中…", 12, 0xFF94ABC7, false);
        addRow(rBack, tvBackupStatus, 0.62f);
        addRow(rBack, makeBtn("恢复原厂", false, true, this::confirmAndStartRollback), 0.38f);
        addGap(cBack, rBack, 6);
        cBack.addView(chipBtn("查看 FAT32 U 盘官方回滚救砖教程", this::showUsbRollbackDialog));
        addGap(l, cBack, 6);

        String last = sp.getString(UpgradeService.KEY_LAST_RESULT, "");
        if (!last.isEmpty()) tvProgress.setText("上次结果：" + last);
        updateFlashStepper(0, false, false);
        refreshBackupStatus();
        refreshVehicleInfoUi();
        refreshDirtyBanners();
        return l;
    }

    private LinearLayout makeAssetSrcRow(String label, Button[] btnHolder, final java.util.function.Consumer<String> onPick) {
        LinearLayout r = row();
        addRow(r, tv(label, 12, 0xFFDCE9F8, true), 0.19f);
        String[] labels = {"原厂", "内置定制", "我的自选"};
        String[] vals = {AssetOptions.SRC_STOCK, AssetOptions.SRC_BUILTIN, AssetOptions.SRC_CUSTOM};
        for (int i = 0; i < 3; i++) {
            final String v = vals[i];
            Button b = chipBtn(labels[i], () -> onPick.accept(v));
            b.setTextSize(11);
            b.setPadding(dp(4), dp(4), dp(4), dp(4));
            btnHolder[i] = b;
            addRow(r, b, 0.27f);
        }
        return r;
    }

    // ---------------- Tab 3: 手机控台 & 工具 ----------------
    private View buildPhoneStudioTab() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);

        LinearLayout cQr = card("📱 手机控台（同 Wi-Fi / 热点扫码即用）");
        LinearLayout qrWrap = new LinearLayout(this);
        qrWrap.setOrientation(LinearLayout.VERTICAL);
        qrWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        ivPhoneQr = new android.widget.ImageView(this);
        ivPhoneQr.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        ivPhoneQr.setPadding(dp(8), dp(8), dp(8), dp(8));
        ivPhoneQr.setBackground(rr(0xFFFFFFFF, 12, 0xFF335C8F, 1));
        qrWrap.addView(ivPhoneQr, new LinearLayout.LayoutParams(dp(190), dp(190)));
        tvPhoneUrl = tv("正在启动局域网控台服务…", 12, 0xFF7FC1FF, true);
        tvPhoneUrl.setGravity(Gravity.CENTER);
        tvPhoneUrl.setTextIsSelectable(true);
        tvPhoneUrl.setPadding(0, dp(6), 0, dp(2));
        qrWrap.addView(tvPhoneUrl);
        tvPhoneStatus = hint("手机网页支持：遥控设置 · 裁切壁纸 (1280×480) · 模式图标 (256×256) · 30 层车模 · 主题套装 · 日志/OTA 下载");
        tvPhoneStatus.setGravity(Gravity.CENTER);
        qrWrap.addView(tvPhoneStatus);
        addGap(cQr, qrWrap, 6);

        LinearLayout rQrBtn = row();
        addRow(rQrBtn, chipBtn("复制地址", () -> {
            if (!LanLogServer.get().isRunning()) { toast("请先开启服务"); return; }
            copyText("clusterpad_lan_url", LanLogServer.get().primaryUrl());
            toast("已复制手机控台地址");
        }), 0.34f);
        addRow(rQrBtn, chipBtn("放大二维码", this::showLanQrLogDialog), 0.33f);
        btnPhoneToggle = chipBtn("停止服务", () -> {
            if (LanLogServer.get().isRunning()) {
                LanLogServer.get().stop();
                refreshPhoneStudioUi();
                toast("已停止手机控台服务");
            } else {
                startPhoneStudioAsync(true);
            }
        });
        addRow(rQrBtn, btnPhoneToggle, 0.33f);
        cQr.addView(rQrBtn);
        addGap(l, cQr, 8);

        // OTA Extractor card
        LinearLayout cOta = card("📦 提取 OTA 仪表盘包 & 车型指纹发给作者");
        cOta.addView(hint("用于协助适配其他年份/配置车型。扫描常见 OTA 缓存与 /data 目录并打包导出，可在上方手机网页直接下载。"));
        cbOtaRedact = makeCheck("脱敏导出（隐藏 VIN / MAC / 序列号；发公开群/Issue 建议勾选）", false, null);
        cbOtaRedact.setTextSize(11);
        addGap(cOta, cbOtaRedact, 4);
        LinearLayout rOta = row();
        addRow(rOta, makeBtn("扫描并提取 OTA 包", true, false, () -> runOtaExtract(true)), 0.56f);
        addRow(rOta, makeBtn("仅导车型指纹", false, false, () -> runOtaExtract(false)), 0.44f);
        addGap(cOta, rOta, 4);
        tvOtaStatus = hint("尚未执行提取");
        cOta.addView(tvOtaStatus);
        addGap(l, cOta, 8);

        // Update & Legal card
        LinearLayout cUpd = card("版本更新 · 免责声明 · 救砖教程");
        tvUpdateStatus = hint("当前版本：v" + AppConfig.APP_VERSION + "（仓库: " + AppConfig.githubRepo(this) + "）");
        addGap(cUpd, tvUpdateStatus, 6);
        LinearLayout rUpd = row();
        addRow(rUpd, makeBtn("🔄 检查更新", true, false, () -> checkForUpdates(false)), 0.38f);
        addRow(rUpd, chipBtn("免责声明", this::showAboutHelpDialog), 0.31f);
        addRow(rUpd, chipBtn("U盘救砖教程", this::showUsbRollbackDialog), 0.31f);
        cUpd.addView(rUpd);
        addGap(l, cUpd, 6);

        refreshPhoneStudioUi();
        return l;
    }

    // ---------------- Advanced Settings Modal (All Pro/Debug Controls Safely Tucked Here) ----------------
    private void showAdvancedDialog() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(12));
        sv.addView(box);

        // 1. Network / Connection
        box.addView(tv("连接设置（默认无需修改）", 14, 0xFF7FC1FF, true));
        LinearLayout rNet = row();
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
        addRow(rNet, etHost, 0.42f);
        addRow(rNet, etPort, 0.22f);
        addRow(rNet, etSrc, 0.36f);
        addGap(box, rNet, 6);

        CheckBox cbPrefRev = makeCheck("优先使用高速双向通道 (10004)",
                sp.getBoolean("prefer_reverse", true), (v, c) -> {
                    sp.edit().putBoolean("prefer_reverse", c).apply();
                    ReverseChannel.get().setPreferReverse(c);
                    if (sender != null) sender.invalidateCache();
                    updateConnPill();
                });
        box.addView(cbPrefRev);

        Button btnSaveNet = chipBtn("保存连接配置并重连", () -> {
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
            if (sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) sendDate(ThemeState.todayLabel());
            toast("连接配置已保存");
        });
        addGap(box, btnSaveNet, 12);

        // 2. Casting Advanced
        box.addView(tv("投屏进阶设置", 14, 0xFF7FC1FF, true));
        LinearLayout rMapAdv = row();
        addRow(rMapAdv, chipBtn("截屏区域选择", this::showCropRegionMenu), 0.50f);
        addRow(rMapAdv, chipBtn("复位整屏区域", () -> {
            StreamingController.resetRegion(this);
            updateMapUi();
            toast("已复位为整屏区域");
        }), 0.50f);
        addGap(box, rMapAdv, 4);

        LinearLayout rFps = row();
        TextView tvFps = tv("目标帧率 " + StreamingController.fps(this) + "fps", 13, 0xFFDCE9F8, false);
        SeekBar sbFps = new SeekBar(this);
        sbFps.setMax(23); // 2..25 fps
        sbFps.setProgress(Math.max(0, StreamingController.fps(this) - 2));
        sbFps.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) { tvFps.setText("目标帧率 " + (p + 2) + "fps"); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { StreamingController.setFps(MainActivity.this, s.getProgress() + 2); }
        });
        addRow(rFps, tvFps, 0.34f);
        addRow(rFps, sbFps, 0.66f);
        addGap(box, rFps, 2);

        box.addView(makeCheck("颜色红蓝通道修正（仅发蓝偏色时勾选）",
                StreamingController.swapRbEnabled(this),
                (v, c) -> StreamingController.setSwapRb(this, c)));

        // 3. Layout & Font Advanced
        box.addView(tv("排版与歌词进阶", 14, 0xFF7FC1FF, true));
        box.addView(makeCheck("显示 5 行歌词（默认 3 行更清爽）",
                UiStyle.lyricLines(this) == 5, (v, c) -> {
                    sp.edit().putBoolean(UiStyle.KEY_LYRIC_FIVE, c).apply();
                    UiStyle.sendLyricStyleForce(this);
                    preview.setStyle(UiStyle.lyricFont(this), UiStyle.navFont(this), UiStyle.lyricLines(this));
                }));
        LinearLayout rLay = row();
        addRow(rLay, chipBtn("全部布局复位默认", () -> {
            UiStyle.resetGeometryToDefaults(this);
            syncStyleControls();
            toast("所有文字和卡片位置已恢复默认");
        }), 0.52f);
        addRow(rLay, chipBtn("打开无障碍设置", () -> {
            try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
            catch (Exception e) { toast("无法打开无障碍设置"); }
        }), 0.48f);
        addGap(box, rLay, 12);

        // 4. Firmware Base Advanced
        box.addView(tv("固件底包与备份（进阶）", 14, 0xFF7FC1FF, true));
        LinearLayout rFw1 = row();
        addRow(rFw1, chipBtn("完整动态包(推荐)", () -> useBuiltinBase("full")), 0.36f);
        addRow(rFw1, chipBtn("纯资源安全包", () -> useBuiltinBase("assets")), 0.34f);
        addRow(rFw1, chipBtn("原厂基础包", () -> useBuiltinBase("stock")), 0.30f);
        addGap(box, rFw1, 4);
        LinearLayout rFw2 = row();
        addRow(rFw2, chipBtn("导入外部底包…", () -> pickAny(REQ_BASE)), 0.50f);
        addRow(rFw2, chipBtn("导入原厂备份…", () -> pickAny(REQ_BACKUP)), 0.50f);
        addGap(box, rFw2, 12);

        // 5. Built-in Auto-Update (zero configuration required)
        box.addView(tv("版本更新（已内置官方源）", 14, 0xFF7FC1FF, true));
        addGap(box, hint("已内置更新仓库与加速通道：" + AppConfig.DEFAULT_GITHUB_REPO + "（无需手动填写，开箱即用）。"), 4);
        CheckBox cbAutoUpd = makeCheck("启动时自动静默检查更新", AppConfig.isAutoCheckEnabled(this),
                (v, c) -> sp.edit().putBoolean(AppConfig.KEY_AUTO_CHECK_UPDATE, c).apply());
        box.addView(cbAutoUpd);
        addGap(box, chipBtn("立即检查更新", () -> checkForUpdates(false)), 12);

        // 6. Diagnostics & Logs
        box.addView(tv("排查与日志", 14, 0xFF7FC1FF, true));
        LinearLayout rDiag0 = row();
        addRow(rDiag0, makeBtn("📱 打开「④ 手机控台」二维码页", true, false, () -> switchTab(3)), 1f);
        addGap(box, rDiag0, 6);
        LinearLayout rDiag1 = row();
        addRow(rDiag1, chipBtn("导航诊断", this::showNavDiagnostics), 0.34f);
        addRow(rDiag1, chipBtn("查看日志", this::showLogDialog), 0.33f);
        addRow(rDiag1, chipBtn("复制诊断", this::copyDiagnostics), 0.33f);
        addGap(box, rDiag1, 4);
        LinearLayout rDiag2 = row();
        addRow(rDiag2, chipBtn("复制 ADB 授权命令", () -> {
            copyText("clusterpad_adb", PermissionAutoGrant.adbGrantOneLiner());
            toast("已复制 ADB 授权命令");
        }), 0.62f);
        addRow(rDiag2, chipBtn("清空日志", () -> {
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
            dlg.getWindow().setBackgroundDrawable(rr(0xFF101A29, 16, 0xFF335C8F, 1));
            if (dlg.getButton(AlertDialog.BUTTON_POSITIVE) != null)
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xFF7FC1FF);
        } catch (Throwable ignored) {}
    }

    // ---------------- UI state updaters ----------------
    private void setStatus(String msg) {
        AppLog.log(this, "UI", msg);
        if (tvStatusBar != null) tvStatusBar.setText(msg);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void copyText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
        } catch (Throwable ignored) {}
    }

    private void updateConnPill() {
        if (tvConnPill == null) return;
        ReverseChannel rev = ReverseChannel.get();
        boolean revOk = rev.isActive();
        boolean tcpOk = sender != null && sender.isConnected();
        boolean connected = revOk || tcpOk;
        String fw = revOk ? (" · " + rev.firmwareVersionLabel()) : "";
        tvConnPill.setText(connected ? ("● 已连接仪表" + fw) : "● 等待仪表连入");
        tvConnPill.setTextColor(connected ? 0xFF6FF0A0 : 0xFFFFC069);
        tvConnPill.setBackground(rr(connected ? 0xFF102B22 : 0xFF2B2111, 12,
                connected ? 0xFF2B7A58 : 0xFF7A5622, 1));
    }

    private void updateLeftChips() {
        String curMode = sp.getString(ThemeState.KEY_THEME_MODE, ThemeState.THEME_MODE_AUTO);
        String[] tvals = {ThemeState.THEME_MODE_AUTO, ThemeState.THEME_MODE_DAY, ThemeState.THEME_MODE_NIGHT};
        for (int i = 0; i < 3; i++) {
            if (themeChips[i] == null) continue;
            boolean active = tvals[i].equals(curMode);
            themeChips[i].setBackground(rr(active ? 0xFF2575FC : 0xFF142235, 10,
                    active ? 0xFF63A8FF : 0xFF283D58, 1));
            themeChips[i].setTextColor(active ? 0xFFFFFFFF : 0xFFAAC0DB);
        }
        if (chipMode != null) {
            String ml = "ECO".equals(previewMode) ? "经济" : ("SPT".equals(previewMode) ? "运动" : "标准");
            chipMode.setText("模式：" + ml);
        }
    }

    private void syncStyleControls() {
        String cur = UiStyle.currentPreset(this);
        for (int i = 0; i < 3; i++) {
            if (presetButtons[i] == null) continue;
            boolean active = UiStyle.PRESET_IDS[i].equals(cur);
            presetButtons[i].setBackground(rr(active ? 0xFF173D78 : 0xFF142235, 11,
                    active ? 0xFF5CA4FF : 0xFF293F5B, active ? 2 : 1));
            presetButtons[i].setTextColor(active ? 0xFFFFFFFF : 0xFFB8CCE4);
        }
        if (sbLyricFont != null) {
            sbLyricFont.setProgress(Math.max(0, UiStyle.rawLyricFont(this) - 18));
            tvLyricFontVal.setText(UiStyle.lyricFont(this) + "px");
        }
        if (cbShowAlbum != null) {
            loadingUi = true;
            cbShowAlbum.setChecked(UiStyle.showAlbum(this));
            loadingUi = false;
        }
        if (preview != null) {
            preview.setStyle(UiStyle.lyricFont(this), UiStyle.navFont(this), UiStyle.lyricLines(this));
            preview.refreshGeometry();
        }
    }

    private void refreshPermBanner() {
        if (permBanner == null || tvPermStatus == null) return;
        String nl = PermissionAutoGrant.notificationStatusLabel(this);
        String acc = PermissionAutoGrant.accessibilityStatusLabel(this);
        boolean ok = "已连接".equals(nl) && "已连接".equals(acc);
        if (ok) {
            permBanner.setBackground(rr(0xFF0E261E, 12, 0xFF25684C, 1));
            tvPermStatus.setText("✓ 通知与导航权限已就绪");
            tvPermStatus.setTextColor(0xFF72EEA2);
            if (permBanner.getChildCount() > 1) permBanner.getChildAt(1).setVisibility(View.GONE);
        } else {
            permBanner.setBackground(rr(0xFF2B2111, 12, 0xFF7A5622, 1));
            tvPermStatus.setText("需开启权限（通知:" + nl + " / 导航:" + acc + "）");
            tvPermStatus.setTextColor(0xFFFFD38C);
            if (permBanner.getChildCount() > 1) permBanner.getChildAt(1).setVisibility(View.VISIBLE);
        }
    }

    private interface IntConsumer { void accept(int v); }

    private SeekBar makePipSlider(int max, final IntConsumer onUserChange) {
        SeekBar sb = new SeekBar(this);
        sb.setProgressTintList(ColorStateList.valueOf(0xFF4DA3FF));
        sb.setThumbTintList(ColorStateList.valueOf(0xFF7FC1FF));
        sb.setMax(max);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && !loadingUi && onUserChange != null) onUserChange.accept(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        return sb;
    }

    private LinearLayout makeSliderRow(String label, SeekBar sb, TextView valTv) {
        LinearLayout r = row();
        addRow(r, tv(label, 12, 0xFFB8CCE4, false), 0.24f);
        addRow(r, sb, 0.56f);
        valTv.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        addRow(r, valTv, 0.20f);
        return r;
    }

    private void syncPipControls() {
        boolean pip = StreamingController.pipModeEnabled(this);
        if (pipTunerBox != null) pipTunerBox.setVisibility(pip ? View.VISIBLE : View.GONE);
        int[] pr = StreamingController.pipRect(this);
        int op = StreamingController.pipOpacity(this);
        boolean prevLoading = loadingUi;
        loadingUi = true;
        if (sbPipW != null) sbPipW.setProgress(Math.max(0, pr[2] - 220));
        if (tvPipWVal != null) tvPipWVal.setText(pr[2] + "px");
        if (sbPipH != null) sbPipH.setProgress(Math.max(0, pr[3] - 140));
        if (tvPipHVal != null) tvPipHVal.setText(pr[3] + "px");
        if (sbPipX != null) sbPipX.setProgress(Math.max(0, pr[0]));
        if (tvPipXVal != null) tvPipXVal.setText(pr[0] + "");
        if (sbPipY != null) sbPipY.setProgress(Math.max(0, pr[1]));
        if (tvPipYVal != null) tvPipYVal.setText(pr[1] + "");
        if (sbPipOp != null) sbPipOp.setProgress(Math.max(0, op - 30));
        if (tvPipOpVal != null) tvPipOpVal.setText(op + "%");
        loadingUi = prevLoading;
    }

    private void updateMapUi() {
        boolean on = StreamingController.isRunning();
        boolean pip = StreamingController.pipModeEnabled(this);
        if (btnMapToggle != null) {
            btnMapToggle.setText(on ? "停止投屏" : "开启投屏");
            btnMapToggle.setBackground(on
                    ? btnState(0xFF3A1B20, 0xFF55222A, 11, 0xFF8A3B44)
                    : btnState(0xFF2575FC, 0xFF1A5BD1, 11, 0xFF63A8FF));
            btnMapToggle.setTextColor(on ? 0xFFFFB4AE : 0xFFFFFFFF);
        }
        if (btnMapShape != null) {
            btnMapShape.setText(pip ? "样式：画中画" : "样式：全屏");
        }
        if (btnTargetApp != null) {
            btnTargetApp.setText("投屏目标：" + StreamingController.targetAppLabel(this));
        }
        if (btnCastEngine != null) {
            btnCastEngine.setText("引擎：" + StreamingController.engineLabel(StreamingController.castEngine(this)));
        }
        if (btnScaleMode != null) {
            boolean cover = StreamingController.SCALE_COVER.equals(StreamingController.scaleMode(this));
            btnScaleMode.setText(cover ? "比例：居中裁满" : "比例：完整不变形");
        }
        if (btnCropRegion != null) {
            btnCropRegion.setText("截屏区：" + StreamingController.regionLabel(this));
        }
        if (tvMapStatus != null && !on) {
            boolean hasCrop = StreamingController.hasCustomRegion(this);
            tvMapStatus.setText(hasCrop
                    ? ("实时投屏：未开启（已框选：" + StreamingController.regionLabel(this) + " · 开启后自动使用高速录屏）")
                    : "实时投屏：未开启（推荐点「📐 去桌面框选」选取分屏地图，或直接高速录屏）");
        }
    }

    private void onMirrorStats(double fps, long sent, long dropped, String note) {
        if (tvMapStatus == null) return;
        String head = fps > 0 ? String.format(Locale.US, "%.1f fps", fps)
                : (note == null || note.isEmpty() ? "启动中…" : note);
        tvMapStatus.setText(StreamingController.modeLabel() + " · " + head + " · 已发 " + sent);
        updateMapUi();
    }

    private void updateLyricOffsetLabel() {
        if (tvLyricOffset == null) return;
        int ms = sp.getInt("lyric_offset_ms", 0);
        tvLyricOffset.setText(ms == 0 ? "0.0s" : String.format(Locale.US, "%+.1fs", ms / 1000f));
    }

    private void adjustLyricOffset(int deltaMs) {
        int nv = Math.max(-10000, Math.min(10000, sp.getInt("lyric_offset_ms", 0) + deltaMs));
        sp.edit().putInt("lyric_offset_ms", nv).apply();
        updateLyricOffsetLabel();
        setStatus("歌词时间偏移：" + (nv >= 0 ? "+" : "") + (nv / 1000f) + "s");
    }

    private String lyricModeLabel() {
        String m = sp.getString(NavNotificationService.KEY_LYRIC_MODE, "both");
        if ("native".equals(m)) return "歌词：仅原生第4块";
        if ("overlay".equals(m)) return "歌词：仅全局浮层";
        return "歌词：双显(浮层+第4块)";
    }

    private void refreshSubpageTripUi() {
        if (btnLyricMode != null) btnLyricMode.setText(lyricModeLabel());
        if (cbSubpageTrip != null) {
            boolean prev = loadingUi;
            loadingUi = true;
            cbSubpageTrip.setChecked(sp.getBoolean(NavNotificationService.KEY_SUBPAGE_TRIP, true));
            loadingUi = prev;
        }
        if (tvSubpageInfo != null) {
            if (!ReverseChannel.get().supportsNativeSubpages()) {
                tvSubpageInfo.setText("当前固件：" + ReverseChannel.get().firmwareVersionLabel()
                        + "（刷入 v4.0+ 后解锁原生 4/5 功能块与实时能耗）");
            } else {
                tvSubpageInfo.setText("当前功能块：第 " + (TripHistoryStore.getSubpagePos() + 1)
                        + "/" + TripHistoryStore.getSubpageTotal() + " 块 · "
                        + TripHistoryStore.subpageKindLabel(
                                TripHistoryStore.getSubpageKind(), TripHistoryStore.getSubpageChrg()));
            }
        }
        if (tvTripSummary != null) {
            TripHistoryStore.TripSnapshot ts = TripHistoryStore.getLatest();
            if (ts == null) {
                tvTripSummary.setText("本次行程：暂无数据（需刷入 v4.0+ 固件后从仪表 MCU 实时采集）");
            } else if (ts.isCharging()) {
                tvTripSummary.setText(String.format(Locale.US,
                        "充电中 · 已充 %.2f kWh · SOC %d%% · %dV %dA",
                        ts.chargedKwh(), ts.socPct, ts.voltV, ts.currA));
            } else {
                double price = TripHistoryStore.getPricePerKwh(this);
                tvTripSummary.setText(String.format(Locale.US,
                        "本次 %.1fkm · 净%.2fkWh(回收%.2f) · %.1f/百km · 约¥%.2f · %dV %dA · SOC %d%%",
                        ts.tripKm(), ts.netKwh(), ts.regenKwh(), ts.avgKwhPer100Km(),
                        ts.estCostYuan(price), ts.voltV, ts.currA, ts.socPct));
            }
        }
    }

    private void showElecPriceDialog() {
        EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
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
                        refreshSubpageTripUi();
                        setStatus(String.format(Locale.US, "电价已设为 %.2f 元/度", TripHistoryStore.getPricePerKwh(this)));
                    } catch (Exception ignored) {
                        toast("请输入有效数字");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void selectTheme(String theme, boolean applyToCluster) {
        previewTheme = theme;
        if (preview != null) preview.setTheme(theme);
        if (applyToCluster && sender != null) {
            sp.edit().putString(ThemeState.KEY_THEME_MODE, theme).apply();
            refreshDayNightPicker();
            ThemeState.apply(sender, theme);
            if (sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) sendDate(ThemeState.todayLabel());
            NavNotificationService.onThemeChanged(this);
        }
        updateLeftChips();
    }

    private void refreshDayNightPicker() {
        if (rgDayNight == null) return;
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
        if (preview != null) preview.setTheme(t);
        if (sender != null) {
            ThemeState.applyCurrent(sender, this);
            if (sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) sendDate(ThemeState.todayLabel());
            NavNotificationService.onThemeChanged(this);
            LiveWallpaperPusher.pushCurrentThemeAsync(this, false);
        }
        updateLeftChips();
        String srcHint = ThemeState.isFollowSystem(this)
                ? ("跟随车机(" + ReverseChannel.get().oemThemeLabel() + ")")
                : ("day".equals(t) ? "白天（黑字）" : "夜间（白字）");
        setStatus("主题模式：" + srcHint);
    }

    private void reloadFromExternalChange() {
        if (isFinishing()) return;
        StreamingController.reloadOptions(this);
        refreshDayNightPicker();
        syncStyleControls();
        syncPipControls();
        updateMapUi();
        updateLyricOffsetLabel();
        previewTheme = ThemeState.effectiveTheme(this);
        if (preview != null) {
            preview.setTheme(previewTheme);
            preview.setShowDate(sp.getBoolean(ThemeState.KEY_SYNC_DATE, true));
            preview.setShowLyric(sp.getBoolean(ThemeState.KEY_BT_LYRICS, true));
        }
        updateLeftChips();
        refreshWallpaperLabels();
        refreshAssetSourceChips();
        refreshDirtyBanners();
        if (tvLiveWpStatus != null) tvLiveWpStatus.setText(LiveWallpaperPusher.statusSummary());
        if (AssetOptions.needsRebuild(this)) {
            invalidateBuiltPackageOnlyUi();
        }
        refreshPhoneStudioUi();
        // Reload custom wallpapers, icons, and car model thumbnails into live preview
        io.execute(() -> {
            try {
                File wd = new File(getFilesDir(), "wallpapers");
                Bitmap wdDay = ImagePipeline.decodeCanonical(new File(wd, "day.png"));
                Bitmap wdNight = ImagePipeline.decodeCanonical(new File(wd, "night.png"));
                File idir = new File(getFilesDir(), "icons");
                Bitmap ie = ImagePipeline.decodeCanonical(new File(idir, "eco.png"));
                Bitmap is = ImagePipeline.decodeCanonical(new File(idir, "std.png"));
                Bitmap it = ImagePipeline.decodeCanonical(new File(idir, "spt.png"));
                Bitmap nc = ImagePipeline.decodeCanonical(new File(new File(getFilesDir(), "nomcar"), "NomCar.png"));
                ui.post(() -> {
                    if (preview != null) {
                        preview.setCustomWallpapers(wdDay, wdNight);
                        preview.setCustomIcons(ie, is, it);
                        if (nc != null) preview.setCustomCar(nc);
                        preview.invalidate();
                    }
                    if (tvIconEco != null) tvIconEco.setText(ie != null ? "已自选 ✓" : "默认图标");
                    if (tvIconStd != null) tvIconStd.setText(is != null ? "已自选 ✓" : "默认图标");
                    if (tvIconSpt != null) tvIconSpt.setText(it != null ? "已自选 ✓" : "默认图标");
                    if (tvCarStatus != null && nc != null) tvCarStatus.setText("车模：已导入 30/30 图层 ✓");
                });
            } catch (Throwable ignored) {}
        });
    }

    private void showCastEnginePicker() {
        String cur = StreamingController.castEngine(this);
        int checked = 0;
        for (int i = 0; i < StreamingController.ENGINES.length; i++) {
            if (StreamingController.ENGINES[i].equals(cur)) { checked = i; break; }
        }
        String[] labels = {
                "自动优选（有裁剪/当前屏幕→高速录屏，其余后台优先）",
                "高德离屏(后台)：直连 AutoSimilarWidgetService（需高德已运行）",
                "虚拟副屏(后台)：实验 VirtualDisplay（部分车机ROM不支持）",
                "录屏高速(推荐分屏)：MediaProjection 局部清晰裁剪 / 640×352",
                "ADB 截图(兜底)：优化版 screencap（~2-3fps，无需录屏弹窗）"
        };
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("选择投屏引擎模式（便于实车对比测速）")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    StreamingController.setCastEngine(this, StreamingController.ENGINES[which]);
                    updateMapUi();
                    d.dismiss();
                    toast("已选择：" + StreamingController.ENGINE_LABELS[which]);
                })
                .setNegativeButton("取消", null)
                .show();
        try { dlg.getWindow().setBackgroundDrawable(rr(0xFF101A29, 16, 0xFF335C8F, 1)); } catch (Throwable ignored) {}
    }

    private void showTextScrollDialog(String title, String body) {
        ScrollView sv = new ScrollView(this);
        TextView tvBody = tv(body, 12, 0xFFDCE9F8, false);
        tvBody.setPadding(dp(16), dp(12), dp(16), dp(12));
        tvBody.setTextIsSelectable(true);
        sv.addView(tvBody);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("关闭", null)
                .setNeutralButton("复制", (d, w) -> copyText(title, body))
                .show();
        try { dlg.getWindow().setBackgroundDrawable(rr(0xFF101A29, 16, 0xFF335C8F, 1)); } catch (Throwable ignored) {}
    }

    private void showAppPickerDialog() {
        toast("正在读取车机已安装 App…");
        io.execute(() -> {
            List<String[]> items = queryLaunchableApps(this);
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                String[] labels = new String[items.size() + 1];
                labels[0] = "不自动跳转（直接投当前车机屏幕）";
                for (int i = 0; i < items.size(); i++) {
                    labels[i + 1] = items.get(i)[1] + "  (" + items.get(i)[0] + ")";
                }
                new AlertDialog.Builder(this)
                        .setTitle("选择要投屏到仪表的车机 App")
                        .setItems(labels, (d, which) -> {
                            if (which == 0) {
                                StreamingController.setTargetApp(this, "", "当前车机屏幕");
                                setStatus("投屏目标：当前车机屏幕");
                            } else {
                                String[] chosen = items.get(which - 1);
                                StreamingController.setTargetApp(this, chosen[0], chosen[1]);
                                setStatus("投屏目标已选：" + chosen[1] + "（开启投屏时自动拉起）");
                                if (StreamingController.isRunning()) {
                                    new Thread(() -> StreamingController.launchTargetAppIfSelected(this),
                                            "picker-switch-cast").start();
                                }
                            }
                            updateMapUi();
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    /** Returns sorted list of [packageName, appLabel] for launchable apps on the head unit. */
    public static List<String[]> queryLaunchableApps(android.content.Context ctx) {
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
            for (java.util.Map.Entry<String, String> e : map.entrySet()) {
                out.add(new String[]{e.getKey(), e.getValue()});
            }
            java.util.Collections.sort(out, (a, b) -> {
                int pa = appPriority(a[0]);
                int pb = appPriority(b[0]);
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

    private void showCropRegionMenu() {
        String[] opts = {
                "📐 去桌面/分屏地图实时框选（推荐 · 悬浮拖框）",
                "LingOS 分屏地图（去顶栏/底栏/右侧卡）",
                "⏱ 退回桌面 4 秒后自动截图框选（无悬浮窗兜底）",
                "整屏画面（配合居中裁满不变形）",
                "车机左侧主窗（左 67% 全高）",
                "车机右侧卡片区（右 33% 全高）"
        };
        new AlertDialog.Builder(this)
                .setTitle("选择截屏投屏区域")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        startDesktopRegionPicker();
                    } else if (which == 1) {
                        float[] pr = StreamingController.presetRegionForName("split_map");
                        StreamingController.setRegion(this, pr[0], pr[1], pr[2], pr[3]);
                        updateMapUi();
                        toast("已设为 LingOS 分屏地图区（建议再去桌面框选微调）");
                    } else if (which == 2) {
                        startDelayedDesktopCrop();
                    } else if (which == 3) {
                        StreamingController.resetRegion(this);
                        updateMapUi();
                        toast("已设为整屏画面");
                    } else if (which == 4) {
                        float[] pr = StreamingController.presetRegionForName("left67");
                        StreamingController.setRegion(this, pr[0], pr[1], pr[2], pr[3]);
                        updateMapUi();
                        toast("已设为左侧地图主窗 (67%)");
                    } else {
                        float[] pr = StreamingController.presetRegionForName("right33");
                        StreamingController.setRegion(this, pr[0], pr[1], pr[2], pr[3]);
                        updateMapUi();
                        toast("已设为右侧卡片区 (33%)");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void sendDate(String text) {
        if (sender == null) return;
        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(this));
        List<byte[]> f = new ArrayList<>(3);
        f.add(Protocol.setColor(Protocol.ID_DATE, p.date));
        f.add(Protocol.setText(Protocol.ID_DATE, text));
        f.add(Protocol.setVisible(Protocol.ID_DATE, true));
        sender.sendAllForce(f);
    }

    private void bindSender() {
        if (sender != null) sender.setListener(null);
        sender = Protocol.fromPrefs(this);
        sender.setListener((connected, endpoint) -> ui.post(this::updateConnPill));
        updateConnPill();
    }

    private void renderPreviewState() {
        if (preview == null) return;
        preview.setTheme(previewTheme);
        preview.setShowNav(showNav);
        preview.setShowLyric(showLyric);
        preview.setShowDate(showDate);
        preview.setMode(previewMode);
        preview.setNightDim(nightDim);
        updateLeftChips();
    }

    // ---------------- lyric picker & diagnostics ----------------
    private void searchLyricCandidates() {
        final String key = sp.getString("current_song_key", "");
        final String title = sp.getString("current_song_title", "");
        final String artist = sp.getString("current_song_artist", "");
        final long dur = sp.getLong("current_song_duration", 0L);
        if (key.isEmpty() || title.isEmpty()) {
            toast("当前没有正在播放的歌曲");
            return;
        }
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
        box.setPadding(dp(16), dp(12), dp(16), dp(8));
        box.addView(tv("选择歌词：" + title + (artist.isEmpty() ? "" : " - " + artist), 15, 0xFFEAF2FF, true));

        ScrollView sv = new ScrollView(this);
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);

        final AlertDialog[] holder = new AlertDialog[1];
        addGap(listBox, chipBtn("恢复自动匹配", () -> {
            sp.edit().remove(LyricProviders.prefKey(songKey))
                    .putLong("lyric_choice_ver", System.currentTimeMillis()).apply();
            toast("已恢复自动匹配");
            if (holder[0] != null) holder[0].dismiss();
        }), 4);
        if (list.isEmpty()) {
            listBox.addView(hint("未找到候选歌词，请检查网络或切歌后重试。"));
        } else {
            for (final LyricProviders.Candidate c : list) {
                String label = c.source + " · " + c.title
                        + (c.artist != null && !c.artist.isEmpty() ? " - " + c.artist : "")
                        + " [" + c.lines + "行]";
                addGap(listBox, chipBtn(label, () -> {
                    sp.edit().putString(LyricProviders.prefKey(songKey), c.lyric)
                            .putLong("lyric_choice_ver", System.currentTimeMillis()).apply();
                    toast("已切换歌词");
                    if (holder[0] != null) holder[0].dismiss();
                }), 4);
            }
        }
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(300)));
        AlertDialog dlg = new AlertDialog.Builder(this).setView(box).setNegativeButton("关闭", null).create();
        holder[0] = dlg;
        dlg.show();
        try { dlg.getWindow().setBackgroundDrawable(rr(0xFF101A29, 16, 0xFF335C8F, 1)); } catch (Throwable ignored) {}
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

    private void showLanQrLogDialog() {
        io.execute(() -> {
            try {
                String url = LanLogServer.get().start(this);
                List<String> all = LanLogServer.get().allUrls();
                Bitmap qrBmp = LanLogServer.renderQrBitmap(url, dp(230));
                ui.post(() -> {
                    LinearLayout box = new LinearLayout(this);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setGravity(Gravity.CENTER_HORIZONTAL);
                    box.setPadding(dp(16), dp(12), dp(16), dp(8));

                    android.widget.ImageView iv = new android.widget.ImageView(this);
                    iv.setImageBitmap(qrBmp);
                    iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                    iv.setPadding(dp(8), dp(8), dp(8), dp(8));
                    iv.setBackground(rr(0xFFFFFFFF, 12, 0xFF335C8F, 1));
                    LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(230), dp(230));
                    ivLp.setMargins(0, 0, 0, dp(10));
                    box.addView(iv, ivLp);

                    TextView tvUrl = tv(url, 13, 0xFF7FC1FF, true);
                    tvUrl.setGravity(Gravity.CENTER);
                    tvUrl.setTextIsSelectable(true);
                    box.addView(tvUrl);

                    StringBuilder sub = new StringBuilder("手机连接同一 Wi-Fi 或车机连接手机热点后，扫码即可在手机网页上：\n"
                            + "1. 远程控制全部功能（日夜配色、风格、歌词、App 投屏、画中画尺寸/透明度）\n"
                            + "2. 上传并交互裁剪仪表壁纸 (1280×480)、模式图标 (256×256)、30层车模\n"
                            + "3. 打包导出 / 一键导入完整主题套装 (.zip，严格校验尺寸与格式)\n"
                            + "4. 查看、一键复制日志，或下载 OTA 提取包与新版 APK");
                    if (all.size() > 1) {
                        sub.append("\n\n备用地址：");
                        for (int i = 1; i < all.size(); i++) sub.append("\n").append(all.get(i));
                    }
                    TextView tvTip = hint(sub.toString());
                    tvTip.setPadding(0, dp(8), 0, 0);
                    box.addView(tvTip);

                    AlertDialog dlg = new AlertDialog.Builder(this)
                            .setTitle("📱 手机控台（全功能设置 / 壁纸裁切 / OTA / 日志）")
                            .setView(box)
                            .setPositiveButton("复制地址", (d, w) -> {
                                copyText("clusterpad_lan_url", url);
                                toast("已复制局域网地址");
                            })
                            .setNeutralButton("后台保持开启", null)
                            .setNegativeButton("停止共享并关闭", (d, w) -> {
                                LanLogServer.get().stop();
                                refreshPhoneStudioUi();
                                toast("已停止手机控台服务");
                            })
                            .create();
                    dlg.show();
                    try {
                        dlg.getWindow().setBackgroundDrawable(rr(0xFF101A29, 16, 0xFF335C8F, 1));
                    } catch (Throwable ignored) {}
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
        t.setPadding(dp(10), dp(10), dp(10), dp(10));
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

    private void copyDiagnostics() {
        String text = LanLogServer.buildDiagnosticBundle(this, "");
        if (lastReport != null) text = lastReport.summary() + "\n\n" + text;
        copyText("clusterpad_diag", text);
        toast("完整诊断信息已复制");
    }

    // ---------------- disk loading & auto-refresh ----------------
    private void loadStateFromDisk() {
        previewTheme = ThemeState.effectiveTheme(this);
        if (preview != null) {
            preview.setTheme(previewTheme);
            preview.setDateText(ThemeState.todayLabel());
            Calendar cal = Calendar.getInstance();
            preview.setTimeText(String.format(Locale.US, "%02d:%02d",
                    cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE)));
        }
        io.execute(() -> {
            if (!BackupManager.hasValidBackup(this)) {
                File tmp = new File(getCacheDir(), "bundled_stock_" + System.nanoTime() + ".tmp");
                try {
                    copyAssetToFile("base_stock_update.bin", tmp);
                    if (SafetyGuard.validateStockUpdateFile(this, tmp) == null) {
                        BackupManager.saveBackupFromUpdateBin(this, tmp, BackupManager.ORIGIN_BUNDLED);
                    }
                } catch (Exception e) {
                    AppLog.log(this, "BACKUP", "内置参考原厂镜像初始化失败: " + e.getMessage());
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
            File base = new File(getFilesDir(), "base_update.bin");
            boolean baseBundled = !sp.getBoolean("base_imported", false);
            boolean needRefresh = !base.isFile()
                    || (baseBundled && sp.getInt("bundled_base_ver", 0) < BUNDLE_BASE_VER);
            if (!needRefresh && baseBundled && base.isFile()) {
                File chk = new File(getCacheDir(), "base_chk_" + System.nanoTime() + ".tmp");
                try {
                    copyAssetToFile("base_full_update.bin", chk);
                    if (!BackupManager.sha256(base).equals(BackupManager.sha256(chk))) needRefresh = true;
                } catch (Throwable ignored) {
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    chk.delete();
                }
            }
            if (needRefresh) {
                File btmp = null;
                try {
                    btmp = AtomicFiles.createSiblingTemp(base, "base_update");
                    copyAssetToFile("base_full_update.bin", btmp);
                    new FirmwarePacker(btmp);
                    AtomicFiles.moveReplace(btmp, base);
                    sp.edit().putInt("bundled_base_ver", BUNDLE_BASE_VER)
                            .putBoolean("base_imported", false).apply();
                } catch (Exception e) {
                    if (btmp != null) btmp.delete();
                    AppLog.log(this, "BASE", "载入内置底包失败: " + e.getMessage());
                }
            }

            File wd = new File(getFilesDir(), "wallpapers");
            Bitmap d = ImagePipeline.decodeCanonical(new File(wd, "day.png"));
            Bitmap n = ImagePipeline.decodeCanonical(new File(wd, "night.png"));
            File icd = new File(getFilesDir(), "icons");
            Bitmap ie = ImagePipeline.decodeCanonical(new File(icd, "eco.png"));
            Bitmap is = ImagePipeline.decodeCanonical(new File(icd, "std.png"));
            Bitmap ip = ImagePipeline.decodeCanonical(new File(icd, "spt.png"));
            int ncCount = countNomCar(new File(getFilesDir(), "nomcar"));
            Bitmap car = ncCount == 30 ? ImagePipeline.decodeCanonical(new File(getFilesDir(), "nomcar/NomCar.png")) : null;
            boolean baseStock = base.isFile() && BackupManager.isStockFirmware(this, base);
            ui.post(() -> {
                expectedMode = baseStock ? "assets-only" : "full";
                if (tvBaseMode != null) {
                    tvBaseMode.setText(baseStock
                            ? "当前底包：纯资源安全包（仅替换壁纸/图标/车模）"
                            : "当前底包：内置 v" + AppConfig.BUNDLED_FW_VERSION + " 完整动态包（硬件日夜·640×352高清投屏·歌词·导航）");
                }
                preview.setNightDim(nightDim);
                preview.setCustomWallpapers(d, n);
                refreshWallpaperLabels();
                if (ie != null || is != null || ip != null) preview.setCustomIcons(ie, is, ip);
                if (tvIconEco != null && ie != null) tvIconEco.setText("已自选 ✓");
                if (tvIconStd != null && is != null) tvIconStd.setText("已自选 ✓");
                if (tvIconSpt != null && ip != null) tvIconSpt.setText("已自选 ✓");
                if (ncCount == 30 && tvCarStatus != null) {
                    tvCarStatus.setText("车模：已自选 30/30 图层 ✓");
                    if (car != null) preview.setCustomCar(car);
                }
                refreshBackupStatus();
            });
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

    private void useBuiltinBase(final String which) {
        final boolean stock = "stock".equals(which);
        final boolean full = "full".equals(which);
        final String asset = full ? "base_full_update.bin"
                : (stock ? "base_stock_update.bin" : "base_assets_update.bin");
        final String label = full ? "完整动态包" : (stock ? "原厂基础包" : "纯资源安全包");
        toast("正在切换为内置" + label + "…");
        io.execute(() -> {
            File tmp = null;
            try {
                File base = new File(getFilesDir(), "base_update.bin");
                tmp = AtomicFiles.createSiblingTemp(base, "base_switch");
                copyAssetToFile(asset, tmp);
                new FirmwarePacker(tmp);
                if (full) {
                    if (BackupManager.isStockFirmware(this, tmp)) throw new Exception("缺少动态代码钩子");
                } else {
                    String err = SafetyGuard.validateStockUpdateFile(this, tmp);
                    if (err != null) throw new Exception(err);
                }
                AtomicFiles.moveReplace(tmp, base);
                sp.edit().putInt("bundled_base_ver", BUNDLE_BASE_VER)
                        .putBoolean("base_imported", false).apply();
                if (stock) BackupManager.autoBackupIfStock(this, base);
                ui.post(() -> {
                    expectedMode = full ? "full" : "assets-only";
                    if (tvBaseMode != null) tvBaseMode.setText("当前底包：内置 " + label);
                    invalidateBuiltPackage();
                    if (tvProgress != null) tvProgress.setText("已切换为" + label + "，请重新生成升级包");
                    refreshBackupStatus();
                    toast("已切换为内置" + label);
                });
            } catch (Exception e) {
                ui.post(() -> toast("切换失败: " + e.getMessage()));
            }
        });
    }

    // ---------------- file picker & media handlers ----------------
    private interface FilePickCallback { void onPick(File f); }

    private File pickerStartDir() {
        File[] candidates = {
                new File("/sdcard/ClusterPad"),
                new File("/storage/emulated/0/ClusterPad"),
                getExternalFilesDir(null)
        };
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
                    if (f.isDirectory()) {
                        items.add(f);
                        labels.add("📁 " + f.getName());
                    } else if (!dirsOnly && matchExt(f.getName(), exts)) {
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
            try { dlg.getWindow().setBackgroundDrawable(rr(0xFF101A29, 16, 0xFF335C8F, 1)); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            toast("无法打开文件列表: " + t.getMessage());
        }
    }

    private void pickImage(int req) {
        showFilePicker("选择图片", pickerStartDir(),
                new String[]{".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif"},
                false, f -> handleFilePicked(req, f));
    }

    private void pickAny(int req) {
        showFilePicker(req == REQ_BACKUP ? "选择原厂备份" : "选择底包 update.bin",
                pickerStartDir(), new String[]{".bin", ".zip"}, false, f -> handleFilePicked(req, f));
    }

    private void pickNomCarFolder() {
        showFilePicker("选择 30 件套车模文件夹", pickerStartDir(), null, true,
                f -> handleFilePicked(REQ_NOMCAR_DIR, f));
    }

    private void pickNomCarZip() {
        showFilePicker("选择 30 件套车模 ZIP", pickerStartDir(), new String[]{".zip"}, false,
                f -> handleFilePicked(REQ_NOMCAR_ZIP, f));
    }

    private void handleFilePicked(int req, File src) {
        if (src == null) return;
        switch (req) {
            case REQ_DAY: case REQ_NIGHT: case REQ_SINGLE: handleWallpaperFile(req, src); break;
            case REQ_ICON_ECO: case REQ_ICON_STD: case REQ_ICON_SPT: handleIconFile(req, src); break;
            case REQ_BASE: handleBaseFile(src); break;
            case REQ_BACKUP: handleBackupFile(src); break;
            case REQ_NOMCAR_DIR: case REQ_NOMCAR_ZIP: handleNomCarImport(src); break;
        }
    }

    private void handleWallpaperFile(final int req, final File src) {
        io.execute(() -> {
            try {
                if (ImagePipeline.detectFormat(src) == null) throw new Exception("不支持的图片格式");
                Bitmap bmp = ImagePipeline.decodeOriented(src, 2560);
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

    private void applyWallpaper(final int req, final File src, final ImagePipeline.CropSpec spec) {
        io.execute(() -> {
            try {
                ImagePipeline.ColorAdj adj = ImagePipeline.loadAdj(this);
                File wd = new File(getFilesDir(), "wallpapers");
                if (!wd.exists()) wd.mkdirs();
                Bitmap in = ImagePipeline.decodeOriented(src, 2560);
                Bitmap out;
                try { out = ImagePipeline.renderWallpaper(in, spec, adj); } finally { in.recycle(); }
                byte[] png;
                try { png = ImagePipeline.encodeRgbaPng(out); } finally { out.recycle(); }
                boolean day = req == REQ_DAY || req == REQ_SINGLE;
                boolean night = req == REQ_NIGHT || req == REQ_SINGLE;
                if (day) {
                    ImagePipeline.atomicCopy(src, new File(wd, "day_src"));
                    ImagePipeline.atomicWrite(new File(wd, "day.png"), png);
                    ImagePipeline.saveCropSpec(this, "day", spec);
                    sp.edit().putString("wp_day_name", src.getName()).apply();
                }
                if (night) {
                    ImagePipeline.atomicCopy(src, new File(wd, "night_src"));
                    ImagePipeline.atomicWrite(new File(wd, "night.png"), png);
                    ImagePipeline.saveCropSpec(this, "night", spec);
                    sp.edit().putString("wp_night_name", src.getName()).apply();
                }
                Bitmap db = ImagePipeline.decodeCanonical(new File(wd, "day.png"));
                Bitmap nb = ImagePipeline.decodeCanonical(new File(wd, "night.png"));
                AssetOptions.setWpSource(this, AssetOptions.SRC_CUSTOM);
                AssetOptions.markDirty(this);
                LiveWallpaperPusher.pushCurrentThemeAsync(this, true);
                ui.post(() -> {
                    preview.setCustomWallpapers(db, nb);
                    refreshWallpaperLabels();
                    invalidateBuiltPackage();
                    if (tvLiveWpStatus != null) tvLiveWpStatus.setText(LiveWallpaperPusher.statusSummary());
                    toast("壁纸已保存并尝试实时热推预览（建议满意后到「③ 刷写」固定！）");
                    setStatus("已裁剪壁纸：" + src.getName() + "（热推预览中 · 待刷写固定）");
                });
            } catch (Exception e) {
                ui.post(() -> toast("壁纸保存失败: " + e.getMessage()));
            }
        });
    }

    private void recropWallpaper(final String slot) {
        File src = new File(new File(getFilesDir(), "wallpapers"), slot + "_src");
        if (!src.isFile()) { toast("请先选择壁纸图片"); return; }
        boolean isDay = "day".equals(slot);
        ImagePipeline.CropSpec init = ImagePipeline.loadCropSpec(this, slot);
        io.execute(() -> {
            try {
                Bitmap bmp = ImagePipeline.decodeOriented(src, 2560);
                ui.post(() -> {
                    try {
                        WallpaperCropDialog.show(this, bmp, init,
                                "重新裁剪" + (isDay ? "白天" : "夜间") + "壁纸",
                                spec -> applyWallpaper(isDay ? REQ_DAY : REQ_NIGHT, src, spec));
                    } catch (Exception e) {
                        toast("打开裁剪窗口失败: " + e.getMessage());
                    }
                });
            } catch (Exception e) {
                ui.post(() -> toast("读取源图失败: " + e.getMessage()));
            }
        });
    }

    private void resetWallpapers() {
        io.execute(() -> {
            File wd = new File(getFilesDir(), "wallpapers");
            new File(wd, "day.png").delete();
            new File(wd, "night.png").delete();
            new File(wd, "day_src").delete();
            new File(wd, "night_src").delete();
            sp.edit().remove("wp_day_name").remove("wp_night_name").apply();
            AssetOptions.setWpSource(this, AssetOptions.SRC_BUILTIN);
            AssetOptions.markDirty(this);
            LiveWallpaperPusher.clearAsync(this, ThemeState.isNight(this) ? 1 : 2);
            ui.post(() -> {
                preview.setCustomWallpapers(null, null);
                refreshWallpaperLabels();
                invalidateBuiltPackage();
                if (tvLiveWpStatus != null) tvLiveWpStatus.setText(LiveWallpaperPusher.statusSummary());
                toast("已恢复内置壁纸（建议重新刷写固定）");
            });
        });
    }

    private void resetSingleIcon(final String slot) {
        io.execute(() -> {
            new File(new File(getFilesDir(), "icons"), slot + ".png").delete();
            File d = new File(getFilesDir(), "icons");
            Bitmap e = ImagePipeline.decodeCanonical(new File(d, "eco.png"));
            Bitmap s = ImagePipeline.decodeCanonical(new File(d, "std.png"));
            Bitmap t = ImagePipeline.decodeCanonical(new File(d, "spt.png"));
            if (e == null && s == null && t == null) {
                AssetOptions.setIconSource(this, AssetOptions.SRC_BUILTIN);
            }
            AssetOptions.markDirty(this);
            ui.post(() -> {
                preview.setCustomIcons(e, s, t);
                if ("eco".equals(slot) && tvIconEco != null) tvIconEco.setText("默认图标");
                if ("std".equals(slot) && tvIconStd != null) tvIconStd.setText("默认图标");
                if ("spt".equals(slot) && tvIconSpt != null) tvIconSpt.setText("默认图标");
                invalidateBuiltPackage();
                toast("已恢复 " + slot.toUpperCase(Locale.US) + " 默认图标（需重新刷写生效）");
            });
        });
    }

    private void refreshWallpaperLabels() {
        File wd = new File(getFilesDir(), "wallpapers");
        boolean day = new File(wd, "day.png").isFile();
        boolean night = new File(wd, "night.png").isFile();
        if (tvDayName != null) tvDayName.setText(day ? "白天：已自选 ✓" : "白天：内置城堡");
        if (tvNightName != null) tvNightName.setText(night ? "夜间：已自选 ✓" : "夜间：内置星空");
        if (btnRecropDay != null) btnRecropDay.setEnabled(new File(wd, "day_src").isFile());
        if (btnRecropNight != null) btnRecropNight.setEnabled(new File(wd, "night_src").isFile());
    }

    private void handleIconFile(final int req, final File src) {
        io.execute(() -> {
            try {
                String name = req == REQ_ICON_ECO ? "eco.png" : (req == REQ_ICON_STD ? "std.png" : "spt.png");
                File d = new File(getFilesDir(), "icons");
                if (!d.exists()) d.mkdirs();
                Bitmap icon = ImagePipeline.normalizeIcon(src, ImagePipeline.ICON_SIZE);
                byte[] png;
                try { png = ImagePipeline.encodeRgbaPng(icon); } finally { icon.recycle(); }
                ImagePipeline.atomicWrite(new File(d, name), png);
                Bitmap e = ImagePipeline.decodeCanonical(new File(d, "eco.png"));
                Bitmap s = ImagePipeline.decodeCanonical(new File(d, "std.png"));
                Bitmap t = ImagePipeline.decodeCanonical(new File(d, "spt.png"));
                AssetOptions.setIconSource(this, AssetOptions.SRC_CUSTOM);
                AssetOptions.markDirty(this);
                ui.post(() -> {
                    preview.setCustomIcons(e, s, t);
                    if (req == REQ_ICON_ECO) tvIconEco.setText("已自选 ✓");
                    if (req == REQ_ICON_STD) tvIconStd.setText("已自选 ✓");
                    if (req == REQ_ICON_SPT) tvIconSpt.setText("已自选 ✓");
                    invalidateBuiltPackage();
                    toast("模式图标已更新！请到「③ 刷写」重新打包刷入仪表");
                });
            } catch (Exception e) {
                ui.post(() -> toast("图标处理失败: " + e.getMessage()));
            }
        });
    }

    private void handleNomCarImport(final File src) {
        toast("正在校验并导入车模…");
        io.execute(() -> {
            File base = new File(getFilesDir(), "base_update.bin");
            File dst = new File(getFilesDir(), "nomcar");
            CarModelImporter.Result r = CarModelImporter.importFrom(base, src, dst,
                    msg -> AppLog.log(this, "NOMCAR", msg));
            if (r.ok) {
                AssetOptions.setCarSource(this, AssetOptions.SRC_CUSTOM);
                AssetOptions.markDirty(this);
                Bitmap car = ImagePipeline.decodeCanonical(new File(dst, "NomCar.png"));
                ui.post(() -> {
                    tvCarStatus.setText("车模：已导入 30/30 图层 ✓");
                    if (car != null) preview.setCustomCar(car);
                    invalidateBuiltPackage();
                    toast("车模导入成功！请到「③ 刷写」重新打包刷入仪表");
                });
            } else {
                ui.post(() -> toast("车模导入失败: " + r.message));
            }
        });
    }

    private void loadBuiltinNomCar() {
        toast("正在载入内置精准对齐车模…");
        io.execute(() -> {
            File tmp = null;
            try {
                File base = new File(getFilesDir(), "base_update.bin");
                tmp = new File(getCacheDir(), "nomcar_builtin_" + System.currentTimeMillis());
                tmp.mkdirs();
                String[] list = getAssets().list("nomcar_default");
                if (list == null || list.length < 30) throw new Exception("内置车模不完整");
                for (String name : list) {
                    if (!name.endsWith(".png")) continue;
                    copyAssetToFile("nomcar_default/" + name, new File(tmp, name));
                }
                File dst = new File(getFilesDir(), "nomcar");
                CarModelImporter.Result res = CarModelImporter.importFrom(base, tmp, dst,
                        msg -> AppLog.log(this, "NOMCAR", msg));
                if (!res.ok) throw new Exception(res.message);
                AssetOptions.setCarSource(this, AssetOptions.SRC_BUILTIN);
                AssetOptions.markDirty(this);
                Bitmap car = ImagePipeline.decodeCanonical(new File(dst, "NomCar.png"));
                ui.post(() -> {
                    tvCarStatus.setText("车模：内置精准对齐 30/30 ✓");
                    if (car != null) preview.setCustomCar(car);
                    invalidateBuiltPackage();
                    toast("已载入内置示例车模（需重新刷写生效）");
                });
            } catch (Exception e) {
                ui.post(() -> toast("载入失败: " + e.getMessage()));
            } finally {
                deleteRecursive(tmp);
            }
        });
    }

    private void startDesktopRegionPicker() {
        if (RegionOverlayService.canDraw(this)) {
            RegionOverlayService.start(this, false);
            toast("已开启悬浮框选胶囊：切到地图后点「📐 开始框选」");
            moveTaskToBack(true);
            return;
        }
        toast("正在检查/申请悬浮窗权限…");
        io.execute(() -> {
            try {
                LocalAdb.shell(this, "appops set com.clusterpad SYSTEM_ALERT_WINDOW allow 2>/dev/null");
            } catch (Throwable ignored) {}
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
                                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            android.net.Uri.parse("package:" + getPackageName())));
                                } catch (Throwable t) {
                                    toast("系统屏蔽了悬浮窗设置页，请改用「延时4秒截图」或「一键开启」");
                                }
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
                if (shot == null) {
                    toast("延时截图失败: " + LocalAdb.getLastDetail());
                    return;
                }
                openCropDialogWithShot(shot);
            });
        });
    }

    private void pickMirrorRegion() {
        toast("正在抓取车机屏幕…");
        io.execute(() -> {
            final Bitmap shot = StreamingController.grabScreenshot(this);
            if (shot == null) {
                ui.post(() -> toast("截图失败: " + LocalAdb.getLastDetail()));
                return;
            }
            ui.post(() -> openCropDialogWithShot(shot));
        });
    }

    private void openCropDialogWithShot(final Bitmap shot) {
        final int sw = Math.max(1, shot.getWidth()), sh = Math.max(1, shot.getHeight());
        final boolean pip = StreamingController.pipModeEnabled(this);
        final int[] pr = StreamingController.pipRect(this);
        final int tw = pip ? Math.max(64, pr[2]) : 1280;
        final int th = pip ? Math.max(64, pr[3]) : 480;
        float[] reg = StreamingController.currentRegion(this);
        final float[] cs = ScreenFrameConverter.cropSpecFromRegion(reg[0], reg[1], reg[2], reg[3],
                sw, sh, tw, th);
        if (isFinishing() || isDestroyed()) {
            if (!shot.isRecycled()) shot.recycle();
            return;
        }
        try {
            WallpaperCropDialog.show(this, shot, tw, th,
                    new ImagePipeline.CropSpec(cs[0], cs[1], cs[2]),
                    "框选截屏区域（按当前" + (pip ? "画中画" : "全屏") + "比例）",
                    "拖动画面选择要投屏的车机区域，滑块或双指缩放（1.0×–4.0×），确认后立即生效。",
                    spec -> {
                        float[] nr = ScreenFrameConverter.regionFromCropSpec(spec.cx, spec.cy, spec.zoom,
                                sw, sh, tw, th);
                        StreamingController.setRegion(this, nr[0], nr[1], nr[2], nr[3]);
                        updateMapUi();
                        toast("截屏区域已保存");
                    });
        } catch (Throwable e) {
            if (!shot.isRecycled()) shot.recycle();
            toast("打开区域框选失败: " + e.getMessage());
        }
    }

    private void handleBaseFile(File src) {
        toast("正在校验底包…");
        io.execute(() -> {
            File base = new File(getFilesDir(), "base_update.bin");
            File tmp = null;
            try {
                tmp = AtomicFiles.createSiblingTemp(base, "base_import");
                try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(tmp)) {
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) out.write(b, 0, n);
                }
                new FirmwarePacker(tmp);
                SafetyGuard.Report chk = new SafetyGuard.Report();
                SafetyGuard.inspectFirmwareFile(tmp, SafetyGuard.loadManifest(this), chk);
                if (!chk.structureOk || !chk.crcOk || !chk.boundaryOk) {
                    throw new Exception("底包代码段哈希校验未通过（禁止混入不配套/被篡改的底包）");
                }
                AtomicFiles.moveReplace(tmp, base);
                sp.edit().putBoolean("base_imported", true).apply();
                boolean stock = "assets-only".equals(chk.detectedMode);
                if (stock) {
                    BackupManager.autoBackupIfStock(this, base);
                }
                ui.post(() -> {
                    expectedMode = stock ? "assets-only" : "full";
                    if (tvBaseMode != null) tvBaseMode.setText("当前底包：外部导入 (" + (stock ? "纯资源" : "完整动态") + ")");
                    invalidateBuiltPackage();
                    refreshBackupStatus();
                    toast("外部底包已通过代码校验并导入");
                });
            } catch (Exception e) {
                if (tmp != null) tmp.delete();
                ui.post(() -> toast("底包校验失败: " + e.getMessage()));
            }
        });
    }

    private void handleBackupFile(File src) {
        io.execute(() -> {
            try {
                byte[] magic = new byte[4];
                try (FileInputStream in = new FileInputStream(src)) { in.read(magic); }
                if (magic[0] == 'P' && magic[1] == 'K') {
                    String err = SafetyGuard.validateStockZip(this, src);
                    if (err != null) throw new Exception(err);
                    try (FileInputStream in = new FileInputStream(src)) {
                        BackupManager.saveBackupFromStream(this, in, BackupManager.ORIGIN_USER_ZIP);
                    }
                } else if (magic[0] == 'U' && magic[1] == 'P') {
                    String err = SafetyGuard.validateStockUpdateFile(this, src);
                    if (err != null) throw new Exception(err);
                    BackupManager.saveBackupFromUpdateBin(this, src, BackupManager.ORIGIN_BUNDLED);
                } else {
                    throw new Exception("不是有效的原厂 zip 或 update.bin");
                }
                ui.post(() -> { refreshBackupStatus(); toast("原厂备份已通过代码校验并锁定"); });
            } catch (Exception e) {
                ui.post(() -> toast("导入备份失败: " + e.getMessage()));
            }
        });
    }

    // ---------------- firmware build, safety gates & flash ----------------
    private void buildCustomPackage() {
        if (building) return;
        File base = new File(getFilesDir(), "base_update.bin");
        if (!base.isFile()) { toast("内置底包未就绪，请稍候"); return; }
        building = true;
        btnBuild.setEnabled(false);
        btnFlash.setEnabled(false);
        if (btnForceFlash != null) btnForceFlash.setVisibility(View.GONE);
        lastReport = null;
        renderGateSummary(null);
        tvProgress.setText("正在按策略打包（" + AssetOptions.summary(this) + "）并执行安全体检…");
        final String mode = expectedMode;
        final boolean confirmed = confirmReady;
        final int revSnap = AssetOptions.currentRev(this);
        final String wpSrc = AssetOptions.wpSource(this);
        final String iconSrc = AssetOptions.iconSource(this);
        final String carSrc = AssetOptions.carSource(this);
        io.execute(() -> {
            Bitmap day = null, night = null, eco = null, std = null, spt = null;
            File stockTmp = null;
            try {
                FirmwarePacker fp = new FirmwarePacker(base);
                FirmwarePacker stockFp = null;
                if (AssetOptions.SRC_STOCK.equals(wpSrc)
                        || AssetOptions.SRC_STOCK.equals(iconSrc)
                        || AssetOptions.SRC_STOCK.equals(carSrc)) {
                    stockTmp = new File(getCacheDir(), "stock_ref_" + System.nanoTime() + ".bin");
                    copyAssetToFile("base_stock_update.bin", stockTmp);
                    stockFp = new FirmwarePacker(stockTmp);
                }

                // 1. Wallpaper category
                if (AssetOptions.SRC_STOCK.equals(wpSrc) && stockFp != null) {
                    fp.restoreStockWallpapers(stockFp);
                } else if (AssetOptions.SRC_CUSTOM.equals(wpSrc)) {
                    File wd = new File(getFilesDir(), "wallpapers");
                    File df = new File(wd, "day.png"), nf = new File(wd, "night.png");
                    if (df.isFile()) {
                        String err = ImagePipeline.validateCanonicalWallpaper(df);
                        if (err != null) throw new Exception("白天壁纸异常: " + err);
                        day = ImagePipeline.decodeCanonical(df);
                        fp.replaceDayWallpaper(day);
                    }
                    if (nf.isFile()) {
                        String err = ImagePipeline.validateCanonicalWallpaper(nf);
                        if (err != null) throw new Exception("夜间壁纸异常: " + err);
                        night = ImagePipeline.decodeCanonical(nf);
                        fp.replaceNightWallpaper(night, nightDim / 100f);
                    }
                }

                // 2. Drive mode icons category
                if (AssetOptions.SRC_STOCK.equals(iconSrc) && stockFp != null) {
                    fp.restoreStockDriveModeIcons(stockFp);
                } else if (AssetOptions.SRC_CUSTOM.equals(iconSrc)) {
                    File icd = new File(getFilesDir(), "icons");
                    File ef = new File(icd, "eco.png"), sf = new File(icd, "std.png"), pf = new File(icd, "spt.png");
                    if (ef.isFile()) { eco = ImagePipeline.decodeCanonical(ef); fp.replaceDriveModeIcon("ECO", eco); }
                    if (sf.isFile()) { std = ImagePipeline.decodeCanonical(sf); fp.replaceDriveModeIcon("Std", std); }
                    if (pf.isFile()) { spt = ImagePipeline.decodeCanonical(pf); fp.replaceDriveModeIcon("Spt", spt); }
                }

                // 3. 30-layer car model category
                if (AssetOptions.SRC_STOCK.equals(carSrc) && stockFp != null) {
                    fp.restoreStockNomCar(stockFp);
                } else if (AssetOptions.SRC_CUSTOM.equals(carSrc)) {
                    File nc = new File(getFilesDir(), "nomcar");
                    if (countNomCar(nc) == 30) fp.replaceNomCarAssets(nc);
                }

                byte[] out = fp.buildUpdateBin();
                File outDir = new File(getFilesDir(), "build");
                if (!outDir.exists()) outDir.mkdirs();
                File updateBin = new File(outDir, "update.bin");
                try (FileOutputStream fos = new FileOutputStream(updateBin)) { fos.write(out); }
                out = null;
                File zip = new File(outDir, "cluster_ICsystem_custom.zip");
                FirmwarePacker.writeUpdateZip(updateBin, getAssets().open("mcuapp.bin"), zip);
                String zipSha = BackupManager.sha256(zip);

                SafetyGuard.Report report = SafetyGuard.inspect(this, zip, mode, confirmed, false);
                report.lines.add("包 SHA-256: " + zipSha);
                for (String line : report.lines) AppLog.log(this, "SAFETY", line);
                AssetOptions.markBuilt(this, revSnap);
                ui.post(() -> {
                    lastZip = zip;
                    lastBuiltRev = revSnap;
                    lastReport = report;
                    renderGateSummary(report);
                    btnFlash.setEnabled(report.ok);
                    if (btnForceFlash != null) {
                        btnForceFlash.setVisibility(report.canForceOverride ? View.VISIBLE : View.GONE);
                    }
                    pbUpgrade.setProgress(0);
                    if (tvFlashElapsed != null) tvFlashElapsed.setText("耗时 00:00");
                    if (tvFlashMeta != null) {
                        String shortSha = zipSha.length() >= 12 ? zipSha.substring(0, 12) : zipSha;
                        tvFlashMeta.setText(String.format(java.util.Locale.US,
                                "v%s · %.2f MB · SHA256 %s…",
                                AppConfig.BUNDLED_FW_VERSION, zip.length() / (1024.0 * 1024.0), shortSha));
                    }
                    if (report.ok) {
                        updateFlashStepper(2, false, false);
                        if (tvFlashStage != null) {
                            tvFlashStage.setText("✓ 打包与体检通过 · 等待刷写");
                            tvFlashStage.setTextColor(0xFF4ADE80);
                        }
                    } else if (report.needVehicleConfirm && !confirmed) {
                        updateFlashStepper(1, false, false);
                        if (tvFlashStage != null) {
                            tvFlashStage.setText("步骤 2/5 · 请勾选 P 档确认");
                            tvFlashStage.setTextColor(0xFFFBBF24);
                        }
                    } else {
                        updateFlashStepper(1, true, false);
                        if (tvFlashStage != null) {
                            tvFlashStage.setText("⚠ 体检存在拦截项");
                            tvFlashStage.setTextColor(0xFFFF7A7A);
                        }
                    }
                    tvProgress.setText(report.ok
                            ? "✓ 体检全部通过！请点击第③步开始刷写（将弹窗确认免责）"
                            : (report.canForceOverride
                                    ? "⚠ 检测到车型/版本/哈希不匹配，默认阻止；如确认测试可点红色「坚持刷入」"
                                    : (report.needVehicleConfirm && !confirmed
                                            ? "体检基本通过，请勾选第②步手动确认 P 档+手刹"
                                            : "体检未通过，请查看上方提示")));
                    setStatus(report.ok ? "升级包已通过安全体检" : "等待确认或存在风险警告");
                    refreshDirtyBanners();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    updateFlashStepper(0, true, false);
                    if (tvFlashStage != null) {
                        tvFlashStage.setText("✗ 打包失败");
                        tvFlashStage.setTextColor(0xFFFF7A7A);
                    }
                    tvProgress.setText("打包失败: " + e.getMessage());
                    toast("打包失败: " + e.getMessage());
                });
            } finally {
                if (stockTmp != null) {
                    //noinspection ResultOfMethodCallIgnored
                    stockTmp.delete();
                }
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

    private void recheckLastPackage() {
        if (lastZip == null || !lastZip.isFile()) return;
        final File zip = lastZip;
        final String mode = expectedMode;
        final int genSnap = confirmGen;
        final boolean confirmedSnap = confirmReady && cbConfirm != null && cbConfirm.isChecked();
        io.execute(() -> {
            try {
                SafetyGuard.Report r = SafetyGuard.inspect(this, zip, mode, confirmedSnap, false);
                ui.post(() -> {
                    if (genSnap != confirmGen) return; // User unchecked/re-toggled while inspecting!
                    boolean stillConfirmed = confirmReady && cbConfirm != null && cbConfirm.isChecked();
                    lastReport = r;
                    renderGateSummary(r);
                    btnFlash.setEnabled(r.ok && stillConfirmed);
                    if (btnForceFlash != null) {
                        btnForceFlash.setVisibility(r.canForceOverride && stillConfirmed ? View.VISIBLE : View.GONE);
                    }
                    tvProgress.setText(r.ok && stillConfirmed
                            ? "✓ 全部绿灯！现在可点「③ 开始刷写到仪表」"
                            : (r.canForceOverride && stillConfirmed
                                    ? "⚠ 检测到车型/版本/哈希不匹配，默认阻止；如确认测试可点红色「坚持刷入」"
                                    : "体检未通过或等待确认，请查看上方状态"));
                });
            } catch (Exception e) {
                ui.post(() -> tvProgress.setText("重新体检失败: " + e.getMessage()));
            }
        });
    }

    private void confirmAndStartUpgrade(final boolean forceOverride) {
        if (lastZip == null || !lastZip.isFile()) { toast("请先点击第①步生成升级包"); return; }
        if (!confirmReady) { toast("请先勾选第②步手动确认 P 档+手刹"); return; }
        if (!forceOverride && (lastReport == null || !lastReport.ok)) {
            toast("请先通过全部安全体检");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(6));
        TextView msg = tv(AppConfig.FLASH_DISCLAIMER_TEXT, 13, 0xFFE6F0FF, false);
        msg.setLineSpacing(0, 1.3f);
        box.addView(msg);
        CheckBox cbAck = makeCheck("我已阅读并同意免责声明，确认车辆停稳挂 P 档且自担风险", false, null);
        addGap(box, cbAck, 6);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(forceOverride ? "⚠ 坚持刷入最终确认（高风险）" : "刷写前免责声明与安全确认")
                .setView(box)
                .setPositiveButton(forceOverride ? "确认坚持刷入" : "同意并开始刷写", null)
                .setNeutralButton("U盘救砖教程", (d, w) -> showUsbRollbackDialog())
                .setNegativeButton("取消", null)
                .create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!cbAck.isChecked()) {
                toast("请先勾选确认免责声明");
                return;
            }
            dlg.dismiss();
            startUpgrade(forceOverride);
        });
    }

    private void showForceFlashDialog() {
        if (lastReport == null || !lastReport.canForceOverride) {
            toast("当前存在硬性错误（如行驶中或 CRC/结构损坏），不可跳过");
            return;
        }
        StringBuilder reasons = new StringBuilder("检测到以下不匹配/风险项：\n\n");
        for (String rs : lastReport.mismatchReasons) {
            reasons.append("• ").append(rs).append('\n');
        }
        reasons.append("\n不同平台/年款若偏移不同，强行刷入可能导致黑屏、卡死或需 U 盘救砖（建议提前准备 FAT32 U 盘官方回滚包）。\n\n是否仍要继续进行二次免责确认并「坚持刷入」？");
        new AlertDialog.Builder(this)
                .setTitle("⚠ 警告：车型 / 版本 / 哈希不匹配")
                .setMessage(reasons.toString())
                .setPositiveButton("我了解风险，进入最终确认", (d, w) -> confirmAndStartUpgrade(true))
                .setNeutralButton("FAT32 U盘教程", (d, w) -> showUsbRollbackDialog())
                .setNegativeButton("取消（推荐）", null)
                .show();
    }

    private void startUpgrade(boolean forceOverride) {
        if (lastZip == null || !lastZip.isFile()) { toast("请先点击第①步生成升级包"); return; }
        Intent i = new Intent(this, UpgradeService.class);
        i.setAction(UpgradeService.ACTION_UPGRADE);
        i.putExtra(UpgradeService.EXTRA_ZIP, lastZip.getAbsolutePath());
        i.putExtra(UpgradeService.EXTRA_MODE, expectedMode);
        i.putExtra(UpgradeService.EXTRA_CONFIRMED, confirmReady);
        i.putExtra(UpgradeService.EXTRA_FORCE_OVERRIDE, forceOverride);
        i.putExtra(UpgradeService.EXTRA_ASSET_REV, lastBuiltRev);
        startForegroundService(i);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tvProgress.setText("正在刷写到仪表，请勿熄火或断电…");
        setStatus(forceOverride ? "⚠ 正在坚持刷入实验固件…" : "正在刷写仪表固件…");
    }

    private void confirmAndStartRollback() {
        if (!BackupManager.hasValidBackup(this)) { toast("原厂备份未就绪，请参考 FAT32 U 盘教程"); return; }
        if (!confirmReady) {
            toast("请先勾选第②步手动确认 P 档+手刹");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("恢复原厂固件确认")
                .setMessage("即将向仪表写入已校验的原厂备份镜像。\n\n" + AppConfig.FLASH_DISCLAIMER_TEXT)
                .setPositiveButton("确认恢复原厂", (d, w) -> startRollback())
                .setNeutralButton("U盘救砖教程", (d, w) -> showUsbRollbackDialog())
                .setNegativeButton("取消", null)
                .show();
    }

    private void startRollback() {
        Intent i = new Intent(this, UpgradeService.class);
        i.setAction(UpgradeService.ACTION_ROLLBACK);
        i.putExtra(UpgradeService.EXTRA_CONFIRMED, confirmReady);
        startForegroundService(i);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tvProgress.setText("正在恢复原厂固件，请勿熄火…");
        setStatus("正在恢复原厂固件…");
    }

    private void renderGateSummary(SafetyGuard.Report r) {
        if (gateContainer == null) return;
        gateContainer.removeAllViews();
        if (r == null) { gateContainer.setVisibility(View.GONE); return; }
        gateContainer.setVisibility(View.VISIBLE);
        String[] names = {"固件结构", "三重 CRC", "代码边界", "模式匹配", "原厂备份", "车辆安全", "车型匹配"};
        boolean[] ok = {r.structureOk, r.crcOk, r.boundaryOk, r.modeOk, r.backupOk, r.vehicleOk, r.modelOk};
        for (int i = 0; i < names.length; i += 2) {
            LinearLayout row = row();
            for (int j = i; j < i + 2 && j < names.length; j++) {
                boolean pass = ok[j];
                boolean warn = (j == 5 && r.needVehicleConfirm && !pass);
                int col = pass ? 0xFF5EE896 : (warn ? 0xFFFFC069 : 0xFFFF7A7A);
                String st = pass ? "✓ " : (warn ? "⏳ " : "✗ ");
                TextView cell = tv(st + names[j], 11, col, true);
                cell.setPadding(dp(8), dp(4), dp(8), dp(4));
                cell.setBackground(rr(0xFF0A1320, 8, 0xFF1E3048, 1));
                addRow(row, cell, 1f);
            }
            gateContainer.addView(row);
        }
        if (!r.ok) {
            for (String line : r.lines) {
                if (line.contains("FAIL") || line.contains("WARN") || line.contains("需勾选确认")) {
                    TextView err = tv(line, 11, line.contains("FAIL") ? 0xFFFF9A9A : 0xFFFFD38C, false);
                    err.setPadding(dp(6), dp(2), dp(6), dp(1));
                    gateContainer.addView(err);
                }
            }
        }
    }

    // ---------------- New v3.8 helpers: disclaimers, rollback guide, dirty banners, OTA, updates ----------------
    private void showFirstLaunchDisclaimer() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(6));
        ScrollView sv = new ScrollView(this);
        TextView txt = tv(AppConfig.DISCLAIMER_TEXT, 13, 0xFFE6F0FF, false);
        txt.setLineSpacing(0, 1.32f);
        sv.addView(txt);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(220)));
        CheckBox cb = makeCheck("我已阅读并同意以上免责声明，仅限个人学习研究且自行承担一切风险", false, null);
        addGap(box, cb, 6);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(AppConfig.DISCLAIMER_TITLE)
                .setView(box)
                .setCancelable(false)
                .setPositiveButton("同意并进入", null)
                .setNegativeButton("退出", (d, w) -> finish())
                .create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!cb.isChecked()) {
                toast("请先勾选同意免责声明");
                return;
            }
            AppConfig.setDisclaimerAccepted(this, true);
            dlg.dismiss();
            if (AppConfig.isAutoCheckEnabled(this) && !updateCheckedThisLaunch) {
                updateCheckedThisLaunch = true;
                checkForUpdates(true);
            }
        });
    }

    private void showAboutHelpDialog() {
        ScrollView sv = new ScrollView(this);
        TextView txt = tv("ClusterPad v" + AppConfig.APP_VERSION + "（内置固件 v" + AppConfig.BUNDLED_FW_VERSION + "）\n"
                + "更新仓库：" + AppConfig.githubRepo(this) + "\n\n"
                + "【免责声明】\n" + AppConfig.DISCLAIMER_TEXT + "\n\n"
                + "【" + AppConfig.USB_ROLLBACK_TITLE + "】\n" + AppConfig.USB_ROLLBACK_GUIDE,
                12, 0xFFE6F0FF, false);
        txt.setLineSpacing(0, 1.3f);
        txt.setPadding(dp(16), dp(12), dp(16), dp(12));
        sv.addView(txt);
        new AlertDialog.Builder(this)
                .setTitle("关于 · 免责声明 · 帮助")
                .setView(sv)
                .setPositiveButton("知道了", null)
                .setNeutralButton("检查更新", (d, w) -> checkForUpdates(false))
                .show();
    }

    private void showUsbRollbackDialog() {
        ScrollView sv = new ScrollView(this);
        TextView txt = tv(AppConfig.USB_ROLLBACK_GUIDE, 13, 0xFFE6F0FF, false);
        txt.setLineSpacing(0, 1.32f);
        txt.setPadding(dp(16), dp(12), dp(16), dp(12));
        sv.addView(txt);
        new AlertDialog.Builder(this)
                .setTitle(AppConfig.USB_ROLLBACK_TITLE)
                .setView(sv)
                .setPositiveButton("知道了", null)
                .show();
    }

    private void invalidateBuiltPackageOnlyUi() {
        lastZip = null;
        lastReport = null;
        if (btnFlash != null) btnFlash.setEnabled(false);
        if (btnForceFlash != null) btnForceFlash.setVisibility(View.GONE);
        renderGateSummary(null);
        if (tvProgress != null) tvProgress.setText("素材已变化，请重新点击第①步生成并体检");
    }

    private void invalidateBuiltPackage() {
        AssetOptions.markDirty(this);
        invalidateBuiltPackageOnlyUi();
        refreshDirtyBanners();
    }

    private void onAssetSourceChanged() {
        refreshAssetSourceChips();
        invalidateBuiltPackageOnlyUi();
        refreshDirtyBanners();
        setStatus("已切换打包策略：" + AssetOptions.summary(this) + "（请重新生成包）");
    }

    private void refreshAssetSourceChips() {
        refreshSrcGroup(srcWpBtns, AssetOptions.wpSource(this));
        refreshSrcGroup(srcIconBtns, AssetOptions.iconSource(this));
        refreshSrcGroup(srcCarBtns, AssetOptions.carSource(this));
    }

    private void refreshSrcGroup(Button[] btns, String activeVal) {
        if (btns == null) return;
        String[] vals = {AssetOptions.SRC_STOCK, AssetOptions.SRC_BUILTIN, AssetOptions.SRC_CUSTOM};
        for (int i = 0; i < 3 && i < btns.length; i++) {
            if (btns[i] == null) continue;
            boolean act = vals[i].equals(activeVal);
            btns[i].setBackground(rr(act ? 0xFF2575FC : 0xFF142235, 9,
                    act ? 0xFF63A8FF : 0xFF283D58, 1));
            btns[i].setTextColor(act ? 0xFFFFFFFF : 0xFFAAC0DB);
        }
    }

    private void refreshDirtyBanners() {
        boolean dirty = AssetOptions.isDirtySinceFlash(this) || AssetOptions.needsRebuild(this);
        if (visualDirtyBanner != null) visualDirtyBanner.setVisibility(dirty ? View.VISIBLE : View.GONE);
        if (flashDirtyBanner != null) flashDirtyBanner.setVisibility(dirty ? View.VISIBLE : View.GONE);
        if (tabButtons[2] != null) {
            tabButtons[2].setText(dirty ? "③ 刷写●" : "③ 刷写");
        }
    }

    private void refreshVehicleInfoUi() {
        if (tvVehicleInfo == null) return;
        VehicleIdentity.Snapshot s = VehicleIdentity.capture(this);
        tvVehicleInfo.setText(s.compactSummary());
    }

    private void probeCluster112() {
        if (UpgradeService.isRunning()) { toast("正在刷写固件，暂不可探测"); return; }
        toast("正在向仪表发送 cmd 112 只读查询…");
        io.execute(() -> {
            String host = sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST);
            int port = sp.getInt(ThemeState.KEY_PORT, Protocol.DEFAULT_PORT);
            String src = sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP);
            Protocol.Sender.beginExclusive();
            try {
                String[] res = FirmwareUpdater.queryVersion112(host, port, src);
                VehicleIdentity.save112Response(this, res[0], res[1]);
                AppLog.log(this, "MODEL", "cmd 112 ascii=" + res[1] + " hex=" + res[0]);
                ui.post(() -> {
                    refreshVehicleInfoUi();
                    toast("仪表 112 读取成功");
                });
            } catch (Exception e) {
                ui.post(() -> toast("探测失败: " + e.getMessage()));
            } finally {
                Protocol.Sender.endExclusive();
            }
        });
    }

    private void startPhoneStudioAsync(final boolean notify) {
        io.execute(() -> {
            try {
                LanLogServer.get().start(this);
                ui.post(this::refreshPhoneStudioUi);
                if (notify) ui.post(() -> toast("手机控台已开启"));
            } catch (Exception e) {
                ui.post(() -> {
                    if (tvPhoneUrl != null) tvPhoneUrl.setText("启动失败: " + e.getMessage());
                    if (notify) toast("启动手机控台失败: " + e.getMessage());
                });
            }
        });
    }

    private void refreshPhoneStudioUi() {
        if (tvPhoneUrl == null) return;
        boolean run = LanLogServer.get().isRunning();
        if (btnPhoneToggle != null) btnPhoneToggle.setText(run ? "停止服务" : "开启服务");
        if (!run) {
            tvPhoneUrl.setText("手机控台未运行（点右侧「开启服务」）");
            if (ivPhoneQr != null) ivPhoneQr.setImageDrawable(null);
            return;
        }
        String url = LanLogServer.get().primaryUrl();
        tvPhoneUrl.setText(url);
        if (ivPhoneQr != null) {
            io.execute(() -> {
                try {
                    Bitmap qr = LanLogServer.renderQrBitmap(url, dp(190));
                    ui.post(() -> {
                        if (ivPhoneQr != null && LanLogServer.get().isRunning()) ivPhoneQr.setImageBitmap(qr);
                    });
                } catch (Throwable ignored) {}
            });
        }
        File ota = OtaExtractor.latestExtractZip(this);
        if (tvOtaStatus != null && ota != null) {
            tvOtaStatus.setText("最新提取包：" + ota.getName() + " (" + (ota.length() / 1024) + " KB)，可在手机网页直接下载");
        }
        if (tvUpdateStatus != null) {
            tvUpdateStatus.setText("当前版本：v" + AppConfig.APP_VERSION + "（仓库: " + AppConfig.githubRepo(this) + "）");
        }
    }

    private void runOtaExtract(final boolean includeOta) {
        final boolean redact = cbOtaRedact != null && cbOtaRedact.isChecked();
        if (tvOtaStatus != null) tvOtaStatus.setText(includeOta ? "正在扫描 OTA 缓存目录，请稍候…" : "正在采集车型指纹…");
        io.execute(() -> {
            OtaExtractor.ExtractResult r = OtaExtractor.extract(this, includeOta, redact, "",
                    msg -> ui.post(() -> { if (tvOtaStatus != null) tvOtaStatus.setText(msg); }));
            ui.post(() -> {
                if (tvOtaStatus != null) tvOtaStatus.setText(r.message);
                toast(r.message);
                refreshPhoneStudioUi();
            });
        });
    }

    private void checkForUpdates(final boolean silent) {
        if (!silent) toast("正在检查更新（国内镜像 + GitHub）…");
        if (tvUpdateStatus != null && !silent) tvUpdateStatus.setText("正在检查更新…");
        io.execute(() -> {
            UpdateChecker.CheckResult res = UpdateChecker.checkLatest(this);
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!res.ok) {
                    if (tvUpdateStatus != null) tvUpdateStatus.setText(res.error);
                    if (!silent) toast(res.error);
                    return;
                }
                UpdateChecker.ReleaseInfo info = res.release;
                if (!info.hasUpdate) {
                    String m = "已是最新版本 (v" + AppConfig.APP_VERSION + ")";
                    if (tvUpdateStatus != null) tvUpdateStatus.setText(m);
                    if (!silent) toast(m);
                    return;
                }
                if (tvUpdateStatus != null) tvUpdateStatus.setText("发现新版 " + info.tag + "（点击检查更新下载）");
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
        TextView t = tv(body, 12, 0xFFE6F0FF, false);
        t.setPadding(dp(16), dp(12), dp(16), dp(12));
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
                            if (tvUpdateStatus != null) tvUpdateStatus.setText(pct + "% · " + msg);
                        }));
                String adbErr = UpdateChecker.installViaLocalAdb(this, apk);
                ui.post(() -> {
                    if (adbErr == null) {
                        toast("已触发 LocalAdb 自动覆盖安装，App 即将重启！");
                        setStatus("正在通过 ADB 覆盖安装 " + info.tag + "…");
                    } else {
                        AppLog.log(this, "UPDATE", adbErr + "，尝试回退系统安装器");
                        try {
                            UpdateChecker.launchSystemInstaller(this, apk);
                            toast("ADB 不可用，已调起系统安装器（也可在手机控台下载 APK）");
                        } catch (Exception ex) {
                            toast("安装调起失败，可在「④ 手机控台」网页下载 APK: " + ex.getMessage());
                        }
                    }
                    refreshPhoneStudioUi();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (tvUpdateStatus != null) tvUpdateStatus.setText("更新失败: " + e.getMessage());
                    toast("更新失败: " + e.getMessage());
                });
            }
        });
    }

    private void refreshBackupStatus() {
        if (tvBackupStatus == null) return;
        boolean ok = BackupManager.hasValidBackup(this);
        tvBackupStatus.setText(ok
                ? "✓ 回滚镜像已就绪（" + BackupManager.originLabel(this) + "）"
                : "⚠ 回滚镜像未就绪");
        tvBackupStatus.setTextColor(ok ? 0xFF6FF0A0 : 0xFFFFC069);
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
