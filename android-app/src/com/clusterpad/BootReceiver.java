package com.clusterpad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Keeps the background bridge (nav/lrc/date sync) alive after reboot or APK update. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        try {
            ClusterBridgeService.ensureRunning(context);
        } catch (Throwable ignored) {
        }
    }
}
