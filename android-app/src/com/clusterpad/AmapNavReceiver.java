package com.clusterpad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives Amap Auto's standard navigation broadcast and forwards it to the cluster. */
public class AmapNavReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        try {
            NavController.handleBroadcast(context, intent);
        } catch (Throwable ignored) {
        }
    }
}
