package com.clusterpad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * v6.1 boot / package-replaced / wake entry point:
 *  - starts the foreground bridge service and the v5 render transport;
 *  - forces a fresh first frame so the cluster never stays on the OEM screen after sleep/wake;
 *  - kicks an anonymous stats report once connectivity is back.
 */
public class BootAndWakeReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String act = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(act)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(act)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)
                && !Intent.ACTION_USER_UNLOCKED.equals(act)) {
            return;
        }
        Context app = context.getApplicationContext();
        try {
            ClusterBridgeService.ensureRunning(app);
        } catch (Throwable ignored) {}
        try {
            Cpv5Transport.get().start(app);
            Cpv5Transport.get().forceRefresh();
        } catch (Throwable ignored) {}
        try {
            PermissionAutoGrant.ensure(app);
        } catch (Throwable ignored) {}
        try {
            UsageStats.reportAsync(app);
        } catch (Throwable ignored) {}
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)
                && UpdateChecker.consumePendingOtaRelaunch(app)) {
            try {
                Intent launch = new Intent(app, MainActivity.class);
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                app.startActivity(launch);
                AppLog.log(app, "UPDATE", "覆盖安装完成，已自动重新打开 MainActivity");
            } catch (Throwable t) {
                AppLog.log(app, "UPDATE", "自动拉起 MainActivity 失败: " + t.getMessage());
            }
        }
        AppLog.log(app, "BRIDGE", "开机/更新广播触发：" + act + " · 已拉起服务并请求刷新首帧");
    }
}
