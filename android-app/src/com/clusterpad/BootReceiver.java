package com.clusterpad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Keeps the background bridge (nav/lrc/date sync) alive after reboot or APK update. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String act = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(act)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(act)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)
                && !Intent.ACTION_USER_UNLOCKED.equals(act)) {
            return;
        }
        try {
            ClusterBridgeService.ensureRunning(context);
        } catch (Throwable ignored) {
        }
    }
}
