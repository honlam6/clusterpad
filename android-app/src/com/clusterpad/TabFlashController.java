package com.clusterpad;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;
import java.util.Locale;

/** Tab ③ 固件刷写: 5-step stepper, SafetyGuard gate summary, P-gear confirm, disclaimer, rollback. */
public final class TabFlashController {
    private final MainActivity host;
    TextView tvBaseMode, tvBackupStatus, tvProgress, tvConfirm, tvVehicleInfo;
    TextView tvFlashStage, tvFlashElapsed, tvFlashMeta;
    final TextView[] flashStepViews = new TextView[5];
    Button btnBuild, btnFlash, btnForceFlash;
    CheckBox cbConfirm;
    LinearLayout gateContainer;
    ProgressBar pbUpgrade;

    private String expectedMode = "v5";
    private boolean confirmReady = false;
    private int confirmCountdown = 0;
    private int confirmGen = 0;
    private File lastZip;
    private int lastBuiltRev = -1;
    private SafetyGuard.Report lastReport;
    private boolean building = false;
    private int lastActiveFlashStep = 0;

    public TabFlashController(MainActivity host) {
        this.host = host;
    }

    public boolean isConfirmReady() { return confirmReady; }
    public File getLastZip() { return lastZip; }
    public String getExpectedMode() { return expectedMode; }
    public boolean isBuilding() { return building; }

    public View build() {
        LinearLayout l = new LinearLayout(host);
        l.setOrientation(LinearLayout.VERTICAL);

        // 1. Hero baseline card
        LinearLayout hero = new LinearLayout(host);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(UiTokens.rr(0xFF0C1F38, 16f, 0xFF2D5EA3, 1f, host));
        hero.setPadding(UiComponents.dp(host, 14), UiComponents.dp(host, 12), UiComponents.dp(host, 14), UiComponents.dp(host, 12));
        LinearLayout heroTop = UiComponents.row(host);
        heroTop.addView(UiComponents.tv(host, "固件刷写中心", 16f, UiTokens.TEXT_PRIMARY, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heroTop.addView(UiComponents.statusPill(host, UiTokens.SUCCESS, "v" + AppConfig.BUNDLED_FW_VERSION + " 全功能版"));
        UiComponents.addGap(hero, heroTop, 6);
        tvBaseMode = UiComponents.tv(host, "当前底包：v" + AppConfig.BUNDLED_FW_VERSION + " 硬解显示引擎", 12f, 0xFFBFD7F5, false);
        UiComponents.addGap(hero, tvBaseMode, 6);
        hero.addView(UiComponents.tv(host, "① 打包体检 v5.0 → ② 挂 P 档拉手刹确认 → ③ 刷写（风格/壁纸/车模今后实时生效）",
                11f, 0xFF8CB0DA, false));
        UiComponents.addGap(l, hero, 8);

        // 2. 5-step progress card
        LinearLayout cProg = UiComponents.card(host, "刷写进度与阶段监控", null);
        LinearLayout stepRow = UiComponents.row(host);
        String[] stepNames = {"1 打包", "2 体检", "3 上传", "4 校验", "5 安装"};
        for (int i = 0; i < 5; i++) {
            TextView sv = UiComponents.tv(host, stepNames[i], 11f, UiTokens.TEXT_MUTED, true);
            sv.setGravity(Gravity.CENTER);
            sv.setPadding(UiComponents.dp(host, 2), UiComponents.dp(host, 6), UiComponents.dp(host, 2), UiComponents.dp(host, 6));
            sv.setBackground(UiTokens.rr(0xFF0B1422, 9f, 0xFF1E3048, 1f, host));
            sv.setSingleLine(true);
            flashStepViews[i] = sv;
            UiComponents.addRow(stepRow, sv, 1f);
        }
        UiComponents.addGap(cProg, stepRow, 8);
        LinearLayout stageMeta = UiComponents.row(host);
        tvFlashStage = UiComponents.tv(host, "准备就绪", 13f, 0xFF93C5FD, true);
        stageMeta.addView(tvFlashStage, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvFlashElapsed = UiComponents.tv(host, "耗时 00:00", 11f, UiTokens.TEXT_MUTED, false);
        stageMeta.addView(tvFlashElapsed);
        UiComponents.addGap(cProg, stageMeta, 6);
        pbUpgrade = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        pbUpgrade.setMax(100);
        pbUpgrade.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFF3B82F6));
        pbUpgrade.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF1A2940));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiComponents.dp(host, 8));
        pbLp.setMargins(0, 0, 0, UiComponents.dp(host, 6));
        cProg.addView(pbUpgrade, pbLp);
        tvProgress = UiComponents.tv(host, "等待打包，请点击下方「① 打包并体检 v5.0 硬解引擎固件」", 12f, 0xFFC8DCF4, false);
        cProg.addView(tvProgress);
        tvFlashMeta = UiComponents.tv(host, "", 11f, UiTokens.TEXT_MUTED, false);
        tvFlashMeta.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvFlashMeta.setPadding(0, UiComponents.dp(host, 4), 0, 0);
        cProg.addView(tvFlashMeta);
        UiComponents.addGap(l, cProg, 8);

        // 3. Safety gate & action card
        LinearLayout cAct = UiComponents.card(host, "安全体检与刷写执行", "SafetyGuard");
        btnBuild = UiComponents.btn(host, "① 打包并体检 v5.0 硬解引擎固件", true, false, this::packV5AndVerify);
        btnBuild.setMinHeight(UiComponents.dp(host, 48));
        UiComponents.addGap(cAct, btnBuild, 8);
        gateContainer = new LinearLayout(host);
        gateContainer.setOrientation(LinearLayout.VERTICAL);
        gateContainer.setVisibility(View.GONE);
        UiComponents.addGap(cAct, gateContainer, 8);
        LinearLayout confirmBox = new LinearLayout(host);
        confirmBox.setOrientation(LinearLayout.VERTICAL);
        confirmBox.setBackground(UiTokens.rr(0xFF0A1423, 12f, 0xFF203452, 1f, host));
        confirmBox.setPadding(UiComponents.dp(host, 10), UiComponents.dp(host, 6), UiComponents.dp(host, 10), UiComponents.dp(host, 6));
        cbConfirm = UiComponents.check(host, "② 手动确认：已挂 P 档、拉紧手刹且供电稳定", false, (v, checked) -> {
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
        tvConfirm = UiComponents.tv(host, "", 11f, 0xFF60A5FA, true);
        tvConfirm.setPadding(UiComponents.dp(host, 30), 0, 0, UiComponents.dp(host, 2));
        confirmBox.addView(tvConfirm);
        UiComponents.addGap(cAct, confirmBox, 8);
        btnFlash = UiComponents.btn(host, "③ 开始刷写到仪表", true, false, () -> confirmAndStartUpgrade(false));
        btnFlash.setMinHeight(UiComponents.dp(host, 48));
        btnFlash.setEnabled(false);
        UiComponents.addGap(cAct, btnFlash, 6);
        btnForceFlash = UiComponents.btn(host, "⚠ 坚持刷入（跳过车型/哈希警告 · 高风险）", false, true, this::showForceFlashDialog);
        btnForceFlash.setVisibility(View.GONE);
        cAct.addView(btnForceFlash);
        UiComponents.addGap(cAct, UiComponents.chip(host, "📦 手动选择本地升级包 (.zip / .bin) 刷写", host::pickLocalPackage), 6);
        UiComponents.addGap(l, cAct, 8);

        // 4. Vehicle identity card
        LinearLayout cVeh = UiComponents.card(host, "车型与仪表识别（cmd 112）", null);
        tvVehicleInfo = UiComponents.tv(host, "读取中…", 12f, UiTokens.TEXT_SECONDARY, false);
        UiComponents.addGap(cVeh, tvVehicleInfo, 6);
        LinearLayout rVeh = UiComponents.row(host);
        UiComponents.addRow(rVeh, UiComponents.chip(host, "探测仪表 112", this::probeCluster112), 0.52f);
        UiComponents.addRow(rVeh, UiComponents.chip(host, "导出车型指纹", () -> host.switchTab(3)), 0.48f);
        cVeh.addView(rVeh);
        UiComponents.addGap(l, cVeh, 8);

        // 5. Rollback card
        LinearLayout cBack = UiComponents.card(host, "原厂安全兜底 & U 盘救砖", null);
        LinearLayout rBack = UiComponents.row(host);
        tvBackupStatus = UiComponents.tv(host, "原厂备份检查中…", 12f, UiTokens.TEXT_MUTED, false);
        UiComponents.addRow(rBack, tvBackupStatus, 0.62f);
        UiComponents.addRow(rBack, UiComponents.btn(host, "恢复原厂", false, true, this::confirmAndStartRollback), 0.38f);
        UiComponents.addGap(cBack, rBack, 6);
        cBack.addView(UiComponents.chip(host, "查看 FAT32 U 盘官方回滚救砖教程", host::showUsbRollbackDialog));
        UiComponents.addGap(l, cBack, 6);

        String last = host.sp.getString(UpgradeService.KEY_LAST_RESULT, "");
        if (!last.isEmpty()) tvProgress.setText("上次结果：" + last);
        updateFlashStepper(0, false, false);
        refreshBaseMode();
        refreshBackupStatus();
        refreshVehicleInfoUi();
        return l;
    }

    public void refreshBaseMode() {
        if (tvBaseMode == null) return;
        if (Cpv5Transport.get().isLegacyV4Detected()) {
            tvBaseMode.setText("检测到旧版 v4.x 固件 · 请打包并刷入 v5.0 硬解显示引擎");
        } else {
            tvBaseMode.setText("当前固件策略：v" + AppConfig.BUNDLED_FW_VERSION + " 硬解显示引擎（按需下载 / 本地缓存 fw_cache，SHA-256 + SafetyGuard 体检）");
        }
    }

    public void refreshBackupStatus() {
        if (tvBackupStatus == null) return;
        boolean ok = BackupManager.hasValidBackup(host);
        tvBackupStatus.setText(ok
                ? "✓ 回滚镜像已就绪（" + BackupManager.originLabel(host) + "）"
                : "⚠ 回滚镜像未就绪（恢复原厂时自动复用 /otadata 或云端按需下载）");
        tvBackupStatus.setTextColor(ok ? 0xFF6FF0A0 : 0xFFFFC069);
    }

    public void refreshVehicleInfoUi() {
        if (tvVehicleInfo == null) return;
        VehicleIdentity.Snapshot s = VehicleIdentity.capture(host);
        tvVehicleInfo.setText(s.compactSummary());
    }

    public void packV5AndVerify() {
        if (building) return;
        building = true;
        if (btnBuild != null) btnBuild.setEnabled(false);
        if (btnFlash != null) btnFlash.setEnabled(false);
        if (btnForceFlash != null) btnForceFlash.setVisibility(View.GONE);
        final boolean confirmed = confirmReady && cbConfirm != null && cbConfirm.isChecked();
        host.setStatus("正在检查 v5.0 固件缓存 / 云端按需下载并执行 SafetyGuard 体检…");
        if (pbUpgrade != null) pbUpgrade.setProgress(0);
        updateFlashStepper(0, false, false);
        if (tvFlashStage != null) {
            tvFlashStage.setText("步骤 1/5 · 获取 v5.0 固件");
            tvFlashStage.setTextColor(0xFF60A5FA);
        }
        new Thread(() -> {
            try {
                // 1. Local fw_cache hit, or on-demand download (Gitee -> Worker -> GitHub) + SHA-256 + SafetyGuard
                File outZip = FirmwareRepository.ensureV5Zip(host, (pct, msg) -> host.ui.post(() -> {
                    if (pbUpgrade != null) pbUpgrade.setProgress(Math.min(45, pct * 45 / 100));
                    if (tvProgress != null) tvProgress.setText(msg);
                    if (tvFlashStage != null) tvFlashStage.setText("步骤 1/5 · " + msg);
                }));
                // 2. Ensure a verified stock rollback backup (local /otadata first, else on-demand rollback zip)
                if (!BackupManager.hasValidBackup(host)) {
                    host.ui.post(() -> {
                        if (tvProgress != null) tvProgress.setText("正在准备原厂回滚备份（/otadata 优先，否则云端按需下载）…");
                    });
                    try {
                        FirmwareRepository.ensureStockBackup(host, (pct, msg) -> host.ui.post(() -> {
                            if (pbUpgrade != null) pbUpgrade.setProgress(45 + Math.min(35, pct * 35 / 100));
                            if (tvProgress != null) tvProgress.setText(msg);
                        }));
                    } catch (Exception be) {
                        host.ui.post(() -> {
                            if (tvProgress != null) {
                                tvProgress.setText("原厂回滚备份未就绪: " + be.getMessage()
                                        + "（可到「高级 → 导入原厂备份」手动导入）");
                            }
                        });
                    }
                }
                host.ui.post(() -> { if (pbUpgrade != null) pbUpgrade.setProgress(85); });
                SafetyGuard.Report rep = SafetyGuard.inspect(host, outZip, "v5", confirmed, false);
                host.ui.post(() -> {
                    expectedMode = "v5";
                    lastZip = outZip;
                    lastReport = rep;
                    renderGateSummary(rep);
                    if (btnFlash != null) btnFlash.setEnabled(rep.ok);
                    if (btnForceFlash != null) btnForceFlash.setVisibility(rep.canForceOverride ? View.VISIBLE : View.GONE);
                    host.setStatus(rep.ok ? "v5.0 固件体检通过！挂 P 档后可点击刷写" : "v5.0 固件体检未通过，请查看详情");
                    if (pbUpgrade != null) pbUpgrade.setProgress(100);
                    if (rep.ok) {
                        updateFlashStepper(2, false, false);
                        if (tvFlashStage != null) {
                            tvFlashStage.setText("✓ 打包与体检通过 · 等待刷写");
                            tvFlashStage.setTextColor(0xFF4ADE80);
                        }
                        if (tvProgress != null) tvProgress.setText("✓ 体检全部通过！请点击第③步开始刷写（将弹窗确认免责）");
                    } else {
                        updateFlashStepper(1, true, false);
                        if (tvFlashStage != null) {
                            tvFlashStage.setText("⚠ 体检存在拦截项");
                            tvFlashStage.setTextColor(0xFFFF7A7A);
                        }
                        if (tvProgress != null) {
                            tvProgress.setText(rep.canForceOverride
                                    ? "⚠ 检测到不匹配项，默认阻止；如确认测试可点红色「坚持刷入」"
                                    : "体检未通过，请查看上方提示");
                        }
                    }
                    refreshBackupStatus();
                    refreshVehicleInfoUi();
                });
            } catch (Throwable t) {
                host.ui.post(() -> {
                    updateFlashStepper(0, true, false);
                    if (tvFlashStage != null) {
                        tvFlashStage.setText("✗ 固件获取失败");
                        tvFlashStage.setTextColor(0xFFFF7A7A);
                    }
                    if (tvProgress != null) tvProgress.setText("固件获取失败: " + t.getMessage());
                    host.setStatus("v5.0 固件获取失败: " + t.getMessage());
                    host.toast("固件获取失败: " + t.getMessage());
                });
            } finally {
                building = false;
                host.ui.post(() -> { if (btnBuild != null) btnBuild.setEnabled(true); });
            }
        }, "FetchV5Firmware").start();
    }

    /** Offline manual fallback: inspect a user-picked local .zip (or .bin paired with bundled mcuapp). */
    public void handleLocalPackage(File src) {
        if (src == null || !src.isFile()) { host.toast("升级包不存在"); return; }
        host.setStatus("正在校验本地升级包: " + src.getName());
        final boolean confirmed = confirmReady && cbConfirm != null && cbConfirm.isChecked();
        host.io.execute(() -> {
            try {
                File zip = src;
                if (src.getName().toLowerCase(Locale.ROOT).endsWith(".bin")) {
                    File tmp = new File(host.getFilesDir(), "local_update_" + System.nanoTime() + ".zip");
                    try (InputStream mc = host.getAssets().open("mcuapp.bin")) {
                        FirmwarePacker.writeUpdateZip(src, mc, tmp);
                    }
                    zip = tmp;
                } else if (FirmwareRepository.isRollbackPackage(src)) {
                    File extracted = FirmwareRepository.extractInstrumentZipFromRollback(src, host.getFilesDir());
                    if (extracted == null) throw new Exception("无法从 U 盘包中解压 update/instrument.zip");
                    File stable = new File(host.getFilesDir(), "local_picked_instrument.zip");
                    AtomicFiles.moveReplace(extracted, stable);
                    zip = stable;
                    AppLog.log(host, "FW", "已自动识别并解压 U 盘包内 instrument.zip: " + src.getName());
                }
                SafetyGuard.Report rep = SafetyGuard.inspect(host, zip, "auto", confirmed, false);
                final File fzip = zip;
                host.ui.post(() -> {
                    expectedMode = "auto";
                    lastZip = fzip;
                    lastReport = rep;
                    renderGateSummary(rep);
                    if (btnFlash != null) btnFlash.setEnabled(rep.ok);
                    if (btnForceFlash != null) btnForceFlash.setVisibility(rep.canForceOverride ? View.VISIBLE : View.GONE);
                    if (rep.ok) updateFlashStepper(2, false, false);
                    if (tvProgress != null) {
                        tvProgress.setText(rep.ok ? "✓ 本地升级包体检通过，可点击第③步刷写"
                                : "本地升级包体检未通过: " + FirmwareRepository.integrityFailSummary(rep));
                    }
                    host.setStatus(rep.ok ? "本地升级包体检通过" : "本地升级包体检未通过");
                });
            } catch (Exception e) {
                host.ui.post(() -> {
                    host.toast("本地升级包处理失败: " + e.getMessage());
                    host.setStatus("本地升级包失败: " + e.getMessage());
                });
            }
        });
    }

    private void recheckLastPackage() {
        if (lastZip == null || !lastZip.isFile()) return;
        final File zip = lastZip;
        final String mode = expectedMode;
        final int genSnap = confirmGen;
        final boolean confirmedSnap = confirmReady && cbConfirm != null && cbConfirm.isChecked();
        host.io.execute(() -> {
            try {
                SafetyGuard.Report r = SafetyGuard.inspect(host, zip, mode, confirmedSnap, false);
                host.ui.post(() -> {
                    if (genSnap != confirmGen) return;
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
                host.ui.post(() -> tvProgress.setText("重新体检失败: " + e.getMessage()));
            }
        });
    }

    private void confirmAndStartUpgrade(final boolean forceOverride) {
        if (lastZip == null || !lastZip.isFile()) { host.toast("请先点击第①步生成升级包"); return; }
        if (!confirmReady) { host.toast("请先勾选第②步手动确认 P 档+手刹"); return; }
        if (!forceOverride && (lastReport == null || !lastReport.ok)) {
            host.toast("请先通过全部安全体检");
            return;
        }
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiComponents.dp(host, 16), UiComponents.dp(host, 12), UiComponents.dp(host, 16), UiComponents.dp(host, 6));
        TextView msg = UiComponents.tv(host, AppConfig.FLASH_DISCLAIMER_TEXT, 13f, 0xFFE6F0FF, false);
        msg.setLineSpacing(0, 1.3f);
        box.addView(msg);
        CheckBox cbAck = UiComponents.check(host, "我已阅读并同意免责声明，确认车辆停稳挂 P 档且自担风险", false, null);
        UiComponents.addGap(box, cbAck, 6);
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(host)
                .setTitle(forceOverride ? "⚠ 坚持刷入最终确认（高风险）" : "刷写前免责声明与安全确认")
                .setView(box)
                .setPositiveButton(forceOverride ? "确认坚持刷入" : "同意并开始刷写", null)
                .setNeutralButton("U盘救砖教程", (d, w) -> host.showUsbRollbackDialog())
                .setNegativeButton("取消", null)
                .create();
        dlg.show();
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!cbAck.isChecked()) {
                host.toast("请先勾选确认免责声明");
                return;
            }
            dlg.dismiss();
            startUpgrade(forceOverride);
        });
    }

    private void showForceFlashDialog() {
        if (lastReport == null || !lastReport.canForceOverride) {
            host.toast("当前存在硬性错误（如行驶中或 CRC/结构损坏），不可跳过");
            return;
        }
        StringBuilder reasons = new StringBuilder("检测到以下不匹配/风险项：\n\n");
        for (String rs : lastReport.mismatchReasons) {
            reasons.append("• ").append(rs).append('\n');
        }
        reasons.append("\n不同平台/年款若偏移不同，强行刷入可能导致黑屏、卡死或需 U 盘救砖。\n\n是否仍要继续进行二次免责确认并「坚持刷入」？");
        new android.app.AlertDialog.Builder(host)
                .setTitle("⚠ 警告：车型 / 版本 / 哈希不匹配")
                .setMessage(reasons.toString())
                .setPositiveButton("我了解风险，进入最终确认", (d, w) -> confirmAndStartUpgrade(true))
                .setNeutralButton("FAT32 U盘教程", (d, w) -> host.showUsbRollbackDialog())
                .setNegativeButton("取消（推荐）", null)
                .show();
    }

    private void startUpgrade(boolean forceOverride) {
        if (lastZip == null || !lastZip.isFile()) { host.toast("请先点击第①步生成升级包"); return; }
        android.content.Intent i = new android.content.Intent(host, UpgradeService.class);
        i.setAction(UpgradeService.ACTION_UPGRADE);
        i.putExtra(UpgradeService.EXTRA_ZIP, lastZip.getAbsolutePath());
        i.putExtra(UpgradeService.EXTRA_MODE, expectedMode);
        i.putExtra(UpgradeService.EXTRA_CONFIRMED, confirmReady);
        i.putExtra(UpgradeService.EXTRA_FORCE_OVERRIDE, forceOverride);
        i.putExtra(UpgradeService.EXTRA_ASSET_REV, lastBuiltRev);
        host.startForegroundService(i);
        host.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tvProgress.setText("正在刷写到仪表，请勿熄火或断电…");
        host.setStatus(forceOverride ? "⚠ 正在坚持刷入实验固件…" : "正在刷写仪表固件…");
    }

    private void confirmAndStartRollback() {
        if (!confirmReady) {
            host.toast("请先勾选第②步手动确认 P 档+手刹");
            return;
        }
        boolean backupOk = BackupManager.hasValidBackup(host);
        String msg = backupOk
                ? "即将向仪表写入已校验的原厂备份镜像。\n\n" + AppConfig.FLASH_DISCLAIMER_TEXT
                : "本地尚未建立原厂回滚备份：将优先复用本车 /otadata 原厂包，否则从 Gitee 云端按需下载 "
                + FirmwareRepository.ROLLBACK_ZIP + "（约 11MB，强制 SHA-256 + SafetyGuard 校验）。\n\n"
                + AppConfig.FLASH_DISCLAIMER_TEXT;
        new android.app.AlertDialog.Builder(host)
                .setTitle("恢复原厂固件确认")
                .setMessage(msg)
                .setPositiveButton(backupOk ? "确认恢复原厂" : "下载/校验并恢复原厂", (d, w) -> {
                    if (backupOk) startRollback();
                    else ensureBackupThenRollback();
                })
                .setNeutralButton("U盘救砖教程", (d, w) -> host.showUsbRollbackDialog())
                .setNegativeButton("取消", null)
                .show();
    }

    private void ensureBackupThenRollback() {
        host.setStatus("正在准备原厂回滚备份（/otadata 优先，否则云端按需下载）…");
        if (pbUpgrade != null) pbUpgrade.setProgress(0);
        if (tvFlashStage != null) {
            tvFlashStage.setText("步骤 1/5 · 准备原厂回滚包");
            tvFlashStage.setTextColor(0xFF60A5FA);
        }
        new Thread(() -> {
            try {
                FirmwareRepository.ensureStockBackup(host, (pct, msg) -> host.ui.post(() -> {
                    if (pbUpgrade != null) pbUpgrade.setProgress(pct);
                    if (tvProgress != null) tvProgress.setText(msg);
                    if (tvFlashStage != null) tvFlashStage.setText("步骤 1/5 · " + msg);
                }));
                host.ui.post(() -> {
                    refreshBackupStatus();
                    host.toast("原厂回滚包已校验，开始恢复原厂…");
                    startRollback();
                });
            } catch (Throwable t) {
                host.ui.post(() -> {
                    if (tvProgress != null) tvProgress.setText("原厂回滚包获取失败: " + t.getMessage());
                    host.toast("原厂回滚包获取失败: " + t.getMessage());
                    host.setStatus("原厂回滚包获取失败: " + t.getMessage());
                });
            }
        }, "FetchRollback").start();
    }

    private void startRollback() {
        android.content.Intent i = new android.content.Intent(host, UpgradeService.class);
        i.setAction(UpgradeService.ACTION_ROLLBACK);
        i.putExtra(UpgradeService.EXTRA_CONFIRMED, confirmReady);
        host.startForegroundService(i);
        host.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tvProgress.setText("正在恢复原厂固件，请勿熄火…");
        host.setStatus("正在恢复原厂固件…");
    }

    private void probeCluster112() {
        if (UpgradeService.isRunning()) { host.toast("正在刷写固件，暂不可探测"); return; }
        host.toast("正在向仪表发送 cmd 112 只读查询…");
        host.io.execute(() -> {
            String hostIp = host.sp.getString(ThemeState.KEY_HOST, Protocol.DEFAULT_HOST);
            int port = host.sp.getInt(ThemeState.KEY_PORT, Protocol.DEFAULT_PORT);
            String src = host.sp.getString(ThemeState.KEY_SRC_IP, Protocol.DEFAULT_SRC_IP);
            Protocol.Sender.beginExclusive();
            try {
                String[] res = FirmwareUpdater.queryVersion112(hostIp, port, src);
                VehicleIdentity.save112Response(host, res[0], res[1]);
                AppLog.log(host, "MODEL", "cmd 112 ascii=" + res[1] + " hex=" + res[0]);
                host.ui.post(() -> {
                    refreshVehicleInfoUi();
                    host.toast("仪表 112 读取成功");
                });
            } catch (Exception e) {
                host.ui.post(() -> host.toast("探测失败: " + e.getMessage()));
            } finally {
                Protocol.Sender.endExclusive();
            }
        });
    }

    public void renderGateSummary(SafetyGuard.Report r) {
        if (gateContainer == null) return;
        gateContainer.removeAllViews();
        if (r == null) { gateContainer.setVisibility(View.GONE); return; }
        gateContainer.setVisibility(View.VISIBLE);
        String[] names = {"固件结构", "三重 CRC", "代码边界", "模式匹配", "原厂备份", "车辆安全", "车型匹配"};
        boolean[] ok = {r.structureOk, r.crcOk, r.boundaryOk, r.modeOk, r.backupOk, r.vehicleOk, r.modelOk};
        for (int i = 0; i < names.length; i += 2) {
            LinearLayout row = UiComponents.row(host);
            for (int j = i; j < i + 2 && j < names.length; j++) {
                boolean pass = ok[j];
                boolean warn = (j == 5 && r.needVehicleConfirm && !pass);
                int col = pass ? 0xFF5EE896 : (warn ? 0xFFFFC069 : 0xFFFF7A7A);
                String st = pass ? "✓ " : (warn ? "⏳ " : "✗ ");
                TextView cell = UiComponents.tv(host, st + names[j], 11f, col, true);
                cell.setPadding(UiComponents.dp(host, 8), UiComponents.dp(host, 4), UiComponents.dp(host, 8), UiComponents.dp(host, 4));
                cell.setBackground(UiTokens.rr(0xFF0A1320, 8f, 0xFF1E3048, 1f, host));
                UiComponents.addRow(row, cell, 1f);
            }
            gateContainer.addView(row);
        }
        if (!r.ok) {
            for (String line : r.lines) {
                if (line.contains("FAIL") || line.contains("WARN") || line.contains("需勾选确认")) {
                    TextView err = UiComponents.tv(host, line, 11f, line.contains("FAIL") ? 0xFFFF9A9A : 0xFFFFD38C, false);
                    err.setPadding(UiComponents.dp(host, 6), UiComponents.dp(host, 2), UiComponents.dp(host, 6), UiComponents.dp(host, 1));
                    gateContainer.addView(err);
                }
            }
        }
    }

    public void updateFlashStepper(int activeIdx, boolean failed, boolean allDone) {
        if (activeIdx >= 0 && !failed) lastActiveFlashStep = activeIdx;
        int failIdx = failed ? Math.max(0, Math.min(4, lastActiveFlashStep)) : -1;
        String[] labels = {"1 打包", "2 体检", "3 上传", "4 校验", "5 安装"};
        for (int i = 0; i < 5; i++) {
            TextView v = flashStepViews[i];
            if (v == null) continue;
            if (allDone || (activeIdx >= 0 && i < activeIdx)) {
                v.setText("✓ " + labels[i]);
                v.setTextColor(0xFF86EFAC);
                v.setBackground(UiTokens.rr(0xFF0E2B1E, 9f, 0xFF22C55E, 1f, host));
            } else if (i == failIdx) {
                v.setText("✗ " + labels[i]);
                v.setTextColor(0xFFFCA5A5);
                v.setBackground(UiTokens.rr(0xFF33151B, 9f, 0xFFEF4444, 1f, host));
            } else if (i == activeIdx) {
                v.setText("● " + labels[i]);
                v.setTextColor(0xFFFFFFFF);
                v.setBackground(UiTokens.rr(0xFF1D4ED8, 9f, 0xFF60A5FA, 1f, host));
            } else {
                v.setText(labels[i]);
                v.setTextColor(0xFF7B93B2);
                v.setBackground(UiTokens.rr(0xFF0B1422, 9f, 0xFF1E3048, 1f, host));
            }
        }
    }

    // ---- UpgradeService callbacks (invoked on UI thread) ----
    public void onUpgradeProgress(int percent, String msg) {
        if (percent >= 0 && pbUpgrade != null) {
            pbUpgrade.setProgress(percent);
            if (tvProgress != null) tvProgress.setText("刷写进度 " + percent + "%" + (msg == null ? "" : " — " + msg));
        } else if (msg != null && !msg.isEmpty() && tvProgress != null) {
            tvProgress.setText(msg);
        }
        if (msg != null && !msg.isEmpty()) host.setStatus(msg);
    }

    public void onUpgradeDone(boolean ok, String msg) {
        host.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (pbUpgrade != null) pbUpgrade.setProgress(ok ? 100 : pbUpgrade.getProgress());
        if (tvProgress != null) tvProgress.setText((ok ? "✓ " : "✗ ") + msg);
        if (tvFlashStage != null) {
            tvFlashStage.setText(ok ? "✓ 刷写已完成" : "✗ 刷写未完成");
            tvFlashStage.setTextColor(ok ? 0xFF4ADE80 : 0xFFFF7A7A);
        }
        updateFlashStepper(ok ? 5 : -1, !ok, ok);
        host.setStatus((ok ? "刷写完成: " : "刷写失败: ") + msg);
        host.toast(msg);
        refreshBackupStatus();
        refreshVehicleInfoUi();
    }

    public void onStage(int stage, int percent, long elapsedMs, String detail) {
        if (tvFlashElapsed != null) {
            long s = Math.max(0L, elapsedMs / 1000L);
            tvFlashElapsed.setText(String.format(Locale.US, "耗时 %02d:%02d", s / 60, s % 60));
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
        if (detail != null && !detail.isEmpty() && tvProgress != null) tvProgress.setText(detail);
        if (percent >= 0 && pbUpgrade != null) pbUpgrade.setProgress(percent);
    }
}
