package com.clusterpad;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.LinkedHashMap;
import java.util.Locale;

/** Tab ① 仪表与投屏: permission banner, 8-style grid, casting modes, nav/lyric, live trip, stats. */
public final class TabLiveController {
    private final MainActivity host;
    private final LinkedHashMap<String, LinearLayout> styleCards = new LinkedHashMap<>();
    LinearLayout permBanner;
    TextView tvPermStatus;

    private Button btnTargetApp, btnCastEngine, btnCast, btnRegion;
    private LinearLayout segPipStyle;
    private UiComponents.SliderTile slOpacity, slFps, slJpegQuality, slLyricScale;
    private Button btnNav, btnLyr, btnAlb, btnLyricLines;
    private CheckBox cbDate;
    private TextView tvMapStatus, tvLyricOffset, tvTripSummary, tvStatsStatus, tvSongInfo;

    public TabLiveController(MainActivity host) {
        this.host = host;
    }

    public View build() {
        LinearLayout l = new LinearLayout(host);
        l.setOrientation(LinearLayout.VERTICAL);

        // 1. Permission readiness banner (auto collapses once all permissions are granted)
        permBanner = new LinearLayout(host);
        permBanner.setOrientation(LinearLayout.HORIZONTAL);
        permBanner.setGravity(Gravity.CENTER_VERTICAL);
        permBanner.setPadding(UiComponents.dp(host, 10), UiComponents.dp(host, 8), UiComponents.dp(host, 10), UiComponents.dp(host, 8));
        permBanner.setBackground(UiTokens.rr(UiTokens.WARN_BG, 12f, UiTokens.WARN, 1f, host));
        tvPermStatus = UiComponents.tv(host, "正在检查权限…", 13f, 0xFFFFD38C, false);
        permBanner.addView(tvPermStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button btnGrant = UiComponents.btn(host, "一键开启", true, false, () ->
                PermissionAutoGrant.ensureNow(host, (ok, msg) -> {
                    host.toast(msg);
                    host.setStatus(msg);
                    refresh();
                }));
        btnGrant.setMinHeight(UiComponents.dp(host, 36));
        btnGrant.setTextSize(13f);
        permBanner.addView(btnGrant, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiComponents.dp(host, 36)));
        UiComponents.addGap(l, permBanner, 8);

        // 2. 8-style visual grid
        LinearLayout cStyle = UiComponents.card(host, "8 套旗舰仪表风格", "实时切换");
        boolean night = host.currentEffectiveNight();
        for (int r = 0; r < 4; r++) {
            LinearLayout row = UiComponents.row(host);
            for (int c = 0; c < 2; c++) {
                ClusterStyle st = ClusterStyleRegistry.byIndex(r * 2 + c);
                LinearLayout card = UiComponents.styleGridCard(host, st, false, night, () -> host.selectStyle(st.id()));
                styleCards.put(st.id(), card);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(0, 0, c == 0 ? UiComponents.dp(host, 6) : 0, UiComponents.dp(host, 7));
                row.addView(card, lp);
            }
            cStyle.addView(row);
        }
        UiComponents.addGap(l, cStyle, 8);

        // 3. Screen casting card
        LinearLayout cCast = UiComponents.card(host, "车机投屏（零二次裁切）", "1280×720");
        LinearLayout rTop = UiComponents.row(host);
        btnTargetApp = UiComponents.chip(host, "投屏目标：" + StreamingController.targetAppLabel(host), host::showAppPickerDialog);
        UiComponents.addRow(rTop, btnTargetApp, 0.64f);
        btnCastEngine = UiComponents.chip(host, "引擎：" + StreamingController.engineLabel(StreamingController.castEngine(host)), host::showCastEnginePicker);
        UiComponents.addRow(rTop, btnCastEngine, 0.36f);
        cCast.addView(rTop);

        segPipStyle = UiComponents.segmented(host, new String[]{"自适应画中画", "自由画中画", "全屏沉浸"}, 0, idx -> {
            StreamingController.setPipStyle(host, idx);
            ClusterStateStore.get().notifyChanged("cast");
            host.setStatus("投屏形态：" + StreamingController.pipStyleLabel(host));
            refresh();
        });
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.setMargins(0, 0, 0, UiComponents.dp(host, 6));
        cCast.addView(segPipStyle, segLp);

        LinearLayout rCast = UiComponents.row(host);
        btnCast = UiComponents.btn(host, "开启投屏", true, false, host::toggleCast);
        UiComponents.addRow(rCast, btnCast, 0.55f);
        btnRegion = UiComponents.chip(host, "截屏区域：" + StreamingController.regionLabel(host), host::showCropRegionMenu);
        UiComponents.addRow(rCast, btnRegion, 0.45f);
        cCast.addView(rCast);

        LinearLayout rCrop = UiComponents.row(host);
        Button btnDesk = UiComponents.chip(host, "📐 去桌面框选（所见即所得）", host::startDesktopRegionPicker);
        UiComponents.addRow(rCrop, btnDesk, 0.66f);
        Button btnSwitch = UiComponents.chip(host, "切到目标 App", () -> {
            String pkg = StreamingController.targetAppPackage(host);
            if (pkg == null || pkg.isEmpty()) { host.toast("请先选择投屏目标 App"); return; }
            host.io.execute(() -> {
                boolean ok = StreamingController.launchTargetAppIfSelected(host);
                host.ui.post(() -> host.toast(ok ? "已尝试切到目标 App" : "拉起失败，请手动打开目标 App"));
            });
        });
        UiComponents.addRow(rCrop, btnSwitch, 0.34f);
        cCast.addView(rCrop);

        slOpacity = UiComponents.sliderTile(host, "不透明度", 30, 100, StreamingController.pipOpacity(host), "%", v -> {
            StreamingController.setPipOpacity(host, v);
            ClusterStateStore.get().notifyChanged("cast");
        });
        cCast.addView(slOpacity.root);
        slFps = UiComponents.sliderTile(host, "目标帧率", 10, 60, ClusterStateStore.get().targetFps(host), "fps", v -> {
            ClusterStateStore.get().setTargetFps(host, v);
            StreamingController.setFps(host, v);
        });
        cCast.addView(slFps.root);
        slJpegQuality = UiComponents.sliderTile(host, "JPEG 画质", 60, 95, ClusterStateStore.get().jpegQuality(host), "%", v -> {
            ClusterStateStore.get().setJpegQuality(host, v);
        });
        cCast.addView(slJpegQuality.root);

        tvMapStatus = UiComponents.hint(host, "实时投屏：未开启（推荐先用「去桌面框选」选好区域）");
        cCast.addView(tvMapStatus);
        UiComponents.addGap(l, cCast, 8);

        // 4. Nav & music card
        LinearLayout cMedia = UiComponents.card(host, "导航与音乐联动", null);
        LinearLayout rTog = UiComponents.row(host);
        btnNav = UiComponents.chip(host, "导航卡片", () -> {
            ClusterStateStore.get().setAmapNav(host, !ClusterStateStore.get().amapNav(host));
            refresh();
        });
        btnLyr = UiComponents.chip(host, "歌词同步", () -> {
            ClusterStateStore.get().setBtLyrics(host, !ClusterStateStore.get().btLyrics(host));
            refresh();
        });
        btnAlb = UiComponents.chip(host, "专辑封面", () -> {
            ClusterStateStore.get().setShowAlbum(host, !ClusterStateStore.get().showAlbum(host));
            refresh();
        });
        UiComponents.addRow(rTog, btnNav, 1f);
        UiComponents.addRow(rTog, btnLyr, 1f);
        UiComponents.addRow(rTog, btnAlb, 1f);
        cMedia.addView(rTog);

        cbDate = UiComponents.check(host, "状态栏显示日期", ClusterStateStore.get().showDate(host), (v, checked) -> {
            if (host.loadingUi) return;
            ClusterStateStore.get().setShowDate(host, checked);
        });
        cMedia.addView(cbDate);

        slLyricScale = UiComponents.sliderTile(host, "歌词字号", 70, 150, ClusterStateStore.get().lyricScale(host), "%", v -> {
            ClusterStateStore.get().setLyricScale(host, v);
        });
        cMedia.addView(slLyricScale.root);
        btnLyricLines = UiComponents.chip(host, "歌词行数：" + ClusterStateStore.get().lyricLines(host) + " 行", () -> {
            int cur = ClusterStateStore.get().lyricLines(host);
            int next = cur == 1 ? 3 : cur == 3 ? 5 : cur == 5 ? 7 : cur == 7 ? 9 : 1;
            ClusterStateStore.get().setLyricLines(host, next);
            refresh();
            host.setStatus("歌词显示行数：" + next + " 行（1/3/5/7/9 可循环切换）");
        });
        cMedia.addView(btnLyricLines);

        LinearLayout rLyr = UiComponents.row(host);
        UiComponents.addRow(rLyr, UiComponents.chip(host, "选歌词", host::searchLyricCandidates), 0.24f);
        UiComponents.addRow(rLyr, UiComponents.chip(host, "-0.5s", () -> host.adjustLyricOffset(-500)), 0.16f);
        tvLyricOffset = UiComponents.tv(host, "0.0s", 12f, UiTokens.TEXT_SECONDARY, false);
        tvLyricOffset.setGravity(Gravity.CENTER);
        UiComponents.addRow(rLyr, tvLyricOffset, 0.16f);
        UiComponents.addRow(rLyr, UiComponents.chip(host, "+0.5s", () -> host.adjustLyricOffset(500)), 0.16f);
        UiComponents.addRow(rLyr, UiComponents.chip(host, "测试歌词", () -> {
            NavNotificationService.sendTestLyric(host);
            host.setStatus("已发送测试歌词");
        }), 0.24f);
        cMedia.addView(rLyr);
        tvSongInfo = UiComponents.hint(host, "当前歌曲：无");
        cMedia.addView(tvSongInfo);
        UiComponents.addGap(l, cMedia, 8);

        // 5. Live trip / energy card
        LinearLayout cTrip = UiComponents.card(host, "实时行程与三电", "v5 直采");
        tvTripSummary = UiComponents.tv(host, "等待仪表遥测…", 12.5f, UiTokens.TEXT_PRIMARY, true);
        tvTripSummary.setLineSpacing(0, 1.3f);
        cTrip.addView(tvTripSummary);
        LinearLayout rTrip = UiComponents.row(host);
        UiComponents.addRow(rTrip, UiComponents.chip(host, "归档清零", () -> {
            host.io.execute(() -> {
                Cpv5Transport.get().resetAndArchiveTrip(host);
                host.ui.post(() -> {
                    host.toast("行程已归档并清零");
                    refresh();
                });
            });
        }), 0.34f);
        UiComponents.addRow(rTrip, UiComponents.chip(host, "行程账本", () ->
                host.showTextScrollDialog("历史行程与电费账本", TripHistoryStore.formatHistoryReport(host))), 0.34f);
        UiComponents.addRow(rTrip, UiComponents.chip(host, "电价设置", host::showElecPriceDialog), 0.32f);
        cTrip.addView(rTrip);
        UiComponents.addGap(l, cTrip, 6);

        refresh();
        return l;
    }

    public void refresh() {
        boolean loading = host.loadingUi;
        host.loadingUi = true;
        // Permissions banner
        if (permBanner != null && tvPermStatus != null) {
            String nl = PermissionAutoGrant.notificationStatusLabel(host);
            String acc = PermissionAutoGrant.accessibilityStatusLabel(host);
            boolean ok = "已连接".equals(nl) && "已连接".equals(acc);
            if (ok) {
                permBanner.setBackground(UiTokens.rr(UiTokens.SUCCESS_BG, 12f, 0xFF25684C, 1f, host));
                tvPermStatus.setText("✓ 通知与导航权限已就绪");
                tvPermStatus.setTextColor(0xFF72EEA2);
                if (permBanner.getChildCount() > 1) permBanner.getChildAt(1).setVisibility(View.GONE);
            } else {
                permBanner.setBackground(UiTokens.rr(UiTokens.WARN_BG, 12f, UiTokens.WARN, 1f, host));
                tvPermStatus.setText("需开启权限（通知:" + nl + " / 导航:" + acc + "）");
                tvPermStatus.setTextColor(0xFFFFD38C);
                if (permBanner.getChildCount() > 1) permBanner.getChildAt(1).setVisibility(View.VISIBLE);
            }
        }
        // Style grid
        String curStyle = ClusterStyleRegistry.canonicalId(host.preview != null
                ? Cpv5Transport.get().getLayout().getPresetId() : ClusterStateStore.get().activeStyleId());
        boolean night = host.currentEffectiveNight();
        for (ClusterStyle st : ClusterStyleRegistry.all()) {
            LinearLayout card = styleCards.get(st.id());
            if (card != null) UiComponents.styleGridCardSelected(card, st.id().equals(curStyle), night, st);
        }
        // Cast
        if (btnTargetApp != null) btnTargetApp.setText("投屏目标：" + StreamingController.targetAppLabel(host));
        if (btnCastEngine != null) btnCastEngine.setText("引擎：" + StreamingController.engineLabel(StreamingController.castEngine(host)));
        UiComponents.setSegmented(segPipStyle, StreamingController.pipStyle(host));
        if (slOpacity != null) slOpacity.setValue(StreamingController.pipOpacity(host));
        if (slFps != null) slFps.setValue(ClusterStateStore.get().targetFps(host));
        boolean casting = StreamingController.isRunning();
        if (btnCast != null) {
            btnCast.setText(casting ? "停止投屏" : "开启投屏");
            btnCast.setBackground(UiTokens.stateful(casting ? UiTokens.DANGER_BG : 0xFF1D4ED8,
                    casting ? 0xFF52212C : 0xFF1740B0, UiTokens.BTN_RADIUS,
                    casting ? UiTokens.DANGER : UiTokens.ACCENT, host));
            btnCast.setTextColor(casting ? 0xFFFFB8C2 : 0xFFFFFFFF);
        }
        if (btnRegion != null) btnRegion.setText("截屏区域：" + StreamingController.regionLabel(host));
        if (tvMapStatus != null && !casting) {
            boolean hasCrop = StreamingController.hasCustomRegion(host);
            tvMapStatus.setText(hasCrop
                    ? ("实时投屏：未开启（已框选：" + StreamingController.regionLabel(host) + " · 开启后自动使用高速录屏）")
                    : "实时投屏：未开启（推荐点「📐 去桌面框选」选取分屏地图）");
        }
        // Media / nav
        UiComponents.styleToggle(btnNav, ClusterStateStore.get().amapNav(host));
        UiComponents.styleToggle(btnLyr, ClusterStateStore.get().btLyrics(host));
        UiComponents.styleToggle(btnAlb, ClusterStateStore.get().showAlbum(host));
        if (cbDate != null) cbDate.setChecked(ClusterStateStore.get().showDate(host));
        if (slLyricScale != null) slLyricScale.setValue(ClusterStateStore.get().lyricScale(host));
        if (slJpegQuality != null) slJpegQuality.setValue(ClusterStateStore.get().jpegQuality(host));
        if (btnLyricLines != null) btnLyricLines.setText("歌词行数：" + ClusterStateStore.get().lyricLines(host) + " 行");
        if (tvLyricOffset != null) {
            int ms = ClusterStateStore.get().lyricOffsetMs(host);
            tvLyricOffset.setText(ms == 0 ? "0.0s" : String.format(Locale.US, "%+.1fs", ms / 1000f));
        }
        if (tvSongInfo != null) {
            String song = NavNotificationService.lastSongTitle();
            String artist = NavNotificationService.lastSongArtist();
            tvSongInfo.setText("当前歌曲：" + (song == null || song.isEmpty() ? "无" : song)
                    + (artist == null || artist.isEmpty() ? "" : " - " + artist));
        }
        // Trip summary
        if (tvTripSummary != null) {
            Cpv5Transport v5 = Cpv5Transport.get();
            ClusterSceneState sc = v5.getScene();
            if (v5.isCtrlConnected() || v5.isVidConnected()) {
                TripComputer.Snapshot tr = sc.trip;
                double price = TripHistoryStore.getPricePerKwh(host);
                tvTripSummary.setText(String.format(Locale.US,
                        "本次 %.1f km · 净耗 %.2f kWh（回收 %.2f）· %.1f kWh/100km · 峰值 %.1f kW · SOC %d%% · 约 ¥%.2f",
                        tr.tripKm, tr.netKwh, tr.regenKwh, tr.avgKwhPer100Km, tr.peakPowerKw,
                        sc.signals.socPct, tr.netKwh * price));
            } else {
                TripHistoryStore.TripSnapshot ts = TripHistoryStore.getLatest();
                if (ts != null) {
                    tvTripSummary.setText(String.format(Locale.US,
                            "本次 %.1fkm · 净%.2fkWh · 回收%.2f · %.1f/百km · SOC %d%%",
                            ts.tripKm(), ts.netKwh(), ts.regenKwh(), ts.avgKwhPer100Km(), ts.socPct));
                } else {
                    tvTripSummary.setText("等待仪表遥测…");
                }
            }
        }
        host.loadingUi = loading;
    }

    public void onMirrorStats(double fps, long sent, long dropped, String note) {
        if (tvMapStatus == null) return;
        String head = fps > 0 ? String.format(Locale.US, "%.1f fps", fps)
                : (note == null || note.isEmpty() ? "启动中…" : note);
        tvMapStatus.setText(StreamingController.modeLabel() + " · " + head + " · 已发 " + sent);
    }
}
