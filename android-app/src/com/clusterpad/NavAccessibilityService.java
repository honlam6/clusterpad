package com.clusterpad;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Reads navigation text nodes from map apps when broadcasts/AIDL are unavailable. */
public class NavAccessibilityService extends AccessibilityService {
    private static final Set<String> NAV_PKGS = new HashSet<>(Arrays.asList(
            "com.autonavi.amapauto", "com.autonavi.amapautolite", "com.autonavi.amapauto.adapter",
            "com.autonavi.minimap", "com.baidu.BaiduMap", "com.baidu.naviauto",
            "com.tencent.map", "com.tencent.wecarnavi", "com.google.android.apps.maps",
            "com.sgmw.psmap"));

    private final Handler ui = new Handler(Looper.getMainLooper());
    private String foregroundNavPkg;
    private long lastScanAt = 0;
    private int failStreak = 0;
    private boolean periodicRunning = false;
    private String lastTextLog = "";
    private long lastTextLogAt = 0;

    private final Runnable periodic = new Runnable() {
        @Override public void run() {
            if (foregroundNavPkg != null) scan(false);
            if (periodicRunning) ui.postDelayed(this, 2000);
        }
    };

    private void logSafe(String msg) {
        try {
            FileLogger.log(this, "A11Y", msg);
        } catch (Throwable ignored) {}
    }

    /** Minimal local logger bridge so we don't depend on a static Context. */
    private static final class FileLogger {
        static void log(Context ctx, String tag, String msg) { AppLog.log(ctx, tag, msg); }
    }

    private static boolean isNavPackage(String pkg) {
        if (pkg == null || pkg.isEmpty() || "com.clusterpad".equals(pkg)) return false;
        if (NAV_PKGS.contains(pkg)) return true;
        String low = pkg.toLowerCase(Locale.ROOT);
        if (low.contains("autonavi") || low.contains("amap")) return true;
        for (String part : low.split("\\.")) {
            if ("navi".equals(part) || "navigation".equals(part) || "map".equals(part) || "maps".equals(part)) return true;
        }
        return false;
    }

    private static volatile boolean serviceConnected = false;
    public static boolean isServiceConnected() { return serviceConnected; }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        serviceConnected = true;
        logSafe("无障碍服务已连接");
        if (!periodicRunning) {
            periodicRunning = true;
            ui.postDelayed(periodic, 1500);
        }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence cs = event.getPackageName();
        if (cs == null) return;
        String pkg = cs.toString();
        if (isNavPackage(pkg)) {
            if (!pkg.equals(foregroundNavPkg)) {
                foregroundNavPkg = pkg;
                failStreak = 0;
                logSafe("开始读取导航界面: " + pkg);
            }
            scan(event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        } else if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && !"com.android.systemui".equals(pkg)
                && !pkg.contains("inputmethod") && !pkg.startsWith("com.android.inputmethod")
                && foregroundNavPkg != null) {
            logSafe("导航应用离开前台(" + pkg + ")");
            foregroundNavPkg = null;
            failStreak = 0;
            NavController.clearSource(this, NavController.SRC_A11Y, "导航应用离开前台");
        }
    }

    private void scan(boolean force) {
        final String pkg = foregroundNavPkg;
        if (pkg == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastScanAt < 700) return;
        lastScanAt = now;
        SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return;
        List<String> texts = collectTexts(pkg);
        if (texts == null) return;
        StringBuilder tb = new StringBuilder();
        for (int i = 0; i < texts.size() && tb.length() < 400; i++) {
            if (tb.length() > 0) tb.append(" | ");
            tb.append(texts.get(i));
        }
        String tlog = tb.toString();
        if (!tlog.equals(lastTextLog) || now - lastTextLogAt > 5000) {
            lastTextLog = tlog;
            lastTextLogAt = now;
            logSafe("texts(" + texts.size() + ")=" + tlog);
        }
        boolean ok = NavController.handleAccessibility(this, pkg, texts);
        if (ok) {
            failStreak = 0;
        } else if (++failStreak >= 3) {
            failStreak = 0;
            NavController.clearSource(this, NavController.SRC_A11Y, "连续 3 次读不到导航引导");
        }
    }

    private List<String> collectTexts(String pkg) {
        AccessibilityNodeInfo root = null;
        try {
            // Prefer getWindows() so split-screen / LingOS desktop-embedded map windows are found
            try {
                List<android.view.accessibility.AccessibilityWindowInfo> wins = getWindows();
                if (wins != null) {
                    for (android.view.accessibility.AccessibilityWindowInfo w : wins) {
                        if (w == null) continue;
                        AccessibilityNodeInfo r = w.getRoot();
                        if (r == null) continue;
                        CharSequence rp = r.getPackageName();
                        if (rp != null && (pkg.equals(rp.toString()) || isNavPackage(rp.toString()))) {
                            root = r;
                            break;
                        }
                        try { r.recycle(); } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable ignored) {}
            if (root == null) {
                root = getRootInActiveWindow();
                if (root == null) return null;
                CharSequence rp = root.getPackageName();
                if (rp == null || (!pkg.equals(rp.toString()) && !isNavPackage(rp.toString()))) return null;
            }
            ArrayList<String> out = new ArrayList<>();
            ArrayDeque<Object[]> stack = new ArrayDeque<>();
            stack.addLast(new Object[]{root, 0});
            int nodes = 0;
            while (!stack.isEmpty() && nodes < 400) {
                Object[] pair = stack.removeLast();
                AccessibilityNodeInfo n = (AccessibilityNodeInfo) pair[0];
                int depth = (Integer) pair[1];
                nodes++;
                CharSequence t = n.getText();
                if (t != null && t.toString().trim().length() > 0) out.add(t.toString().trim());
                CharSequence d = n.getContentDescription();
                if (d != null && d.toString().trim().length() > 0) out.add(d.toString().trim());
                if (depth < 14) {
                    int cc = n.getChildCount();
                    for (int i = cc - 1; i >= 0; i--) {
                        try {
                            AccessibilityNodeInfo c = n.getChild(i);
                            if (c != null) stack.addLast(new Object[]{c, depth + 1});
                        } catch (Throwable ignored) {}
                    }
                }
                if (n != root) {
                    try { n.recycle(); } catch (Throwable ignored) {}
                }
            }
            try { root.recycle(); } catch (Throwable ignored) {}
            root = null;
            return out;
        } catch (Throwable e) {
            logSafe("读取导航界面异常: " + e.getMessage());
            return null;
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    @Override public void onInterrupt() {
        logSafe("无障碍服务被中断");
    }

    @Override public void onDestroy() {
        serviceConnected = false;
        periodicRunning = false;
        ui.removeCallbacks(periodic);
        foregroundNavPkg = null;
        NavController.clearSource(this, NavController.SRC_A11Y, "无障碍服务销毁");
        logSafe("无障碍服务已销毁");
        super.onDestroy();
    }
}
