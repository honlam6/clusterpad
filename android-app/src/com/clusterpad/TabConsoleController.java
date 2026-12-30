package com.clusterpad;

import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/** Tab ④ 手机控台: QR card, OTA extractor, update/legal, anonymous stats status + manual test. */
public final class TabConsoleController {
    private final MainActivity host;
    ImageView ivPhoneQr;
    TextView tvPhoneUrl, tvPhoneStatus, tvOtaStatus, tvUpdateStatus, tvStatsStatus;
    Button btnPhoneToggle;
    CheckBox cbOtaRedact, cbStats;

    public TabConsoleController(MainActivity host) {
        this.host = host;
    }

    public View build() {
        LinearLayout l = new LinearLayout(host);
        l.setOrientation(LinearLayout.VERTICAL);

        // 1. QR card
        LinearLayout cQr = UiComponents.card(host, "📱 手机控台（同 Wi-Fi / 热点扫码即用）", null);
        LinearLayout qrWrap = new LinearLayout(host);
        qrWrap.setOrientation(LinearLayout.VERTICAL);
        qrWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        ivPhoneQr = new ImageView(host);
        ivPhoneQr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivPhoneQr.setPadding(UiComponents.dp(host, 8), UiComponents.dp(host, 8), UiComponents.dp(host, 8), UiComponents.dp(host, 8));
        ivPhoneQr.setBackground(UiTokens.rr(0xFFFFFFFF, 12f, 0xFF335C8F, 1f, host));
        qrWrap.addView(ivPhoneQr, new LinearLayout.LayoutParams(UiComponents.dp(host, 186), UiComponents.dp(host, 186)));
        tvPhoneUrl = UiComponents.tv(host, "正在启动局域网控台服务…", 12f, 0xFF7FC1FF, true);
        tvPhoneUrl.setGravity(Gravity.CENTER);
        tvPhoneUrl.setTextIsSelectable(true);
        tvPhoneUrl.setPadding(0, UiComponents.dp(host, 6), 0, UiComponents.dp(host, 2));
        qrWrap.addView(tvPhoneUrl);
        tvPhoneStatus = UiComponents.hint(host, "手机网页支持：实时遥控 · 8 套风格 · 壁纸裁切+安全区辅助线 · 光学微调 · 30 层车模 · 日志/OTA 下载");
        tvPhoneStatus.setGravity(Gravity.CENTER);
        qrWrap.addView(tvPhoneStatus);
        UiComponents.addGap(cQr, qrWrap, 6);
        LinearLayout rQrBtn = UiComponents.row(host);
        UiComponents.addRow(rQrBtn, UiComponents.chip(host, "复制地址", () -> {
            if (!LanLogServer.get().isRunning()) { host.toast("请先开启服务"); return; }
            host.copyText("clusterpad_lan_url", LanLogServer.get().primaryUrl());
            host.toast("已复制手机控台地址");
        }), 0.30f);
        UiComponents.addRow(rQrBtn, UiComponents.chip(host, "放大二维码", host::showLanQrLogDialog), 0.30f);
        btnPhoneToggle = UiComponents.chip(host, "停止服务", () -> {
            if (LanLogServer.get().isRunning()) {
                LanLogServer.get().stop();
                refresh();
                host.toast("已停止手机控台服务");
            } else {
                host.startPhoneStudioAsync(true);
            }
        });
        UiComponents.addRow(rQrBtn, btnPhoneToggle, 0.30f);
        UiComponents.addRow(rQrBtn, UiComponents.chip(host, "复制诊断", host::copyDiagnostics), 0.10f);
        cQr.addView(rQrBtn);
        UiComponents.addGap(l, cQr, 8);

        // 2. OTA extractor
        LinearLayout cOta = UiComponents.card(host, "📦 提取 OTA 仪表盘包 & 车型指纹", null);
        cOta.addView(UiComponents.hint(host, "扫描常见 OTA 缓存与 /data 目录并打包导出，可在手机网页直接下载。"));
        cbOtaRedact = UiComponents.check(host, "脱敏导出（隐藏 VIN / MAC / 序列号；发公开群/Issue 建议勾选）", false, null);
        cbOtaRedact.setTextSize(11f);
        UiComponents.addGap(cOta, cbOtaRedact, 4);
        LinearLayout rOta = UiComponents.row(host);
        UiComponents.addRow(rOta, UiComponents.btn(host, "扫描并提取 OTA 包", true, false, () -> host.runOtaExtract(true)), 0.56f);
        UiComponents.addRow(rOta, UiComponents.btn(host, "仅导车型指纹", false, false, () -> host.runOtaExtract(false)), 0.44f);
        UiComponents.addGap(cOta, rOta, 4);
        tvOtaStatus = UiComponents.hint(host, "尚未执行提取");
        cOta.addView(tvOtaStatus);
        UiComponents.addGap(l, cOta, 8);

        // 3. Anonymous usage stats
        LinearLayout cStats = UiComponents.card(host, "📊 匿名使用统计（Cloudflare D1）", null);
        cbStats = UiComponents.check(host, "启用匿名统计（仅随机安装 ID / 版本 / 风格 / 固件号，零隐私）",
                UsageStats.isEnabled(host), (v, checked) -> {
                    if (host.loadingUi) return;
                    UsageStats.setEnabled(host, checked);
                    refresh();
                });
        cStats.addView(cbStats);
        tvStatsStatus = UiComponents.hint(host, "读取中…");
        cStats.addView(tvStatsStatus);
        LinearLayout rStats = UiComponents.row(host);
        UiComponents.addRow(rStats, UiComponents.btn(host, "📡 立即测试上报", true, false, () -> {
            UsageStats.reportNow(host);
            host.toast("已立即发起测试上报（稍后查看结果）");
            host.ui.postDelayed(this::refresh, 3000);
        }), 0.50f);
        UiComponents.addRow(rStats, UiComponents.chip(host, "刷新状态", this::refresh), 0.50f);
        cStats.addView(rStats);
        UiComponents.addGap(l, cStats, 8);

        // 4. Update & legal
        LinearLayout cUpd = UiComponents.card(host, "版本更新 · 免责声明 · 救砖教程", null);
        tvUpdateStatus = UiComponents.hint(host, "当前版本：v" + AppConfig.APP_VERSION + "（仓库: " + AppConfig.githubRepo(host) + "）");
        UiComponents.addGap(cUpd, tvUpdateStatus, 6);
        LinearLayout rUpd = UiComponents.row(host);
        UiComponents.addRow(rUpd, UiComponents.btn(host, "🔄 检查更新", true, false, () -> host.checkForUpdates(false)), 0.38f);
        UiComponents.addRow(rUpd, UiComponents.chip(host, "免责声明", host::showAboutHelpDialog), 0.31f);
        UiComponents.addRow(rUpd, UiComponents.chip(host, "U盘救砖教程", host::showUsbRollbackDialog), 0.31f);
        cUpd.addView(rUpd);
        UiComponents.addGap(l, cUpd, 6);

        refresh();
        return l;
    }

    public void refresh() {
        if (tvPhoneUrl == null) return;
        boolean run = LanLogServer.get().isRunning();
        if (btnPhoneToggle != null) btnPhoneToggle.setText(run ? "停止服务" : "开启服务");
        if (!run) {
            tvPhoneUrl.setText("手机控台未运行（点右侧「开启服务」）");
            if (ivPhoneQr != null) ivPhoneQr.setImageDrawable(null);
        } else {
            String url = LanLogServer.get().primaryUrl();
            tvPhoneUrl.setText(url);
            if (ivPhoneQr != null) {
                host.io.execute(() -> {
                    try {
                        final Bitmap qr = LanLogServer.renderQrBitmap(url, UiComponents.dp(host, 186));
                        host.ui.post(() -> {
                            if (ivPhoneQr != null && LanLogServer.get().isRunning()) ivPhoneQr.setImageBitmap(qr);
                        });
                    } catch (Throwable ignored) {}
                });
            }
        }
        File ota = OtaExtractor.latestExtractZip(host);
        if (tvOtaStatus != null && ota != null) {
            tvOtaStatus.setText("最新提取包：" + ota.getName() + " (" + (ota.length() / 1024) + " KB)，可在手机网页直接下载");
        }
        if (tvUpdateStatus != null) {
            tvUpdateStatus.setText("当前版本：v" + AppConfig.APP_VERSION + "（仓库: " + AppConfig.githubRepo(host) + "）");
        }
        if (cbStats != null) {
            boolean loading = host.loadingUi;
            host.loadingUi = true;
            cbStats.setChecked(UsageStats.isEnabled(host));
            host.loadingUi = loading;
        }
        if (tvStatsStatus != null) tvStatsStatus.setText(UsageStats.statusLabel(host));
    }
}
