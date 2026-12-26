package com.clusterpad;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reads navigation text nodes from map apps when broadcasts/AIDL are unavailable.
 *
 * Works in full-screen, split-screen and LingOS desktop-embedded map windows:
 *  - scans every visible window via getWindows() on a 2s timer regardless of which app is foreground;
 *  - never clears the nav source merely because another app came to foreground;
 *  - only clears after several consecutive scans find no navigation window at all.
 */
public class NavAccessibilityService extends AccessibilityService {
    private static final Set<String> NAV_PKGS = new HashSet<>(Arrays.asList(
            "com.autonavi.amapauto", "com.autonavi.amapautolite", "com.autonavi.amapauto.adapter",
            "com.autonavi.minimap", "com.baidu.BaiduMap", "com.baidu.naviauto",
            "com.tencent.map", "com.tencent.wecarnavi", "com.google.android.apps.maps",
            "com.sgmw.psmap", "com.zjinnosoft.carplay", "com.huawei.hicar", "com.ecarx.carplay"));

    private final Handler ui = new Handler(Looper.getMainLooper());
    private String foregroundNavPkg;
    private long lastScanAt = 0;
    private int failStreak = 0;
    private int noWindowStreak = 0;
    private boolean periodicRunning = false;
    private String lastTextLog = "";
    private long lastTextLogAt = 0;

    private static volatile boolean serviceConnected = false;
    private static volatile String lastPkg = "";
    private static volatile String lastTexts = "";
    private static volatile long lastScanWall = 0;

    public static boolean isServiceConnected() { return serviceConnected; }

    public static String statusLine() {
        StringBuilder sb = new StringBuilder();
        sb.append(serviceConnected ? "已连接" : "未连接");
        if (!lastPkg.isEmpty()) sb.append("·").append(lastPkg);
        long t = lastScanWall;
        if (t > 0) sb.append("·").append((SystemClock.elapsedRealtime() - t) / 1000L).append("秒前扫描");
        if (!lastTexts.isEmpty()) {
            String s = lastTexts.length() > 60 ? lastTexts.substring(0, 60) + "…" : lastTexts;
            sb.append("·").append(s);
        }
        return sb.toString();
    }

    private final Runnable periodic = new Runnable() {
        @Override public void run() {
            scan(false);
            if (periodicRunning) ui.postDelayed(this, 2000);
        }
    };

    private void logSafe(String msg) {
        try {
            AppLog.log(this, "A11Y", msg);
        } catch (Throwable ignored) {}
    }

    private static boolean isNavPackage(String pkg) {
        if (pkg == null || pkg.isEmpty() || "com.clusterpad".equals(pkg)) return false;
        if (NAV_PKGS.contains(pkg)) return true;
        String low = pkg.toLowerCase(Locale.ROOT);
        if (low.contains("autonavi") || low.contains("amap") || low.contains("carplay") || low.contains("hicar")) return true;
        for (String part : low.split("\\.")) {
            if ("navi".equals(part) || "navigation".equals(part) || "map".equals(part) || "maps".equals(part)) return true;
        }
        return false;
    }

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
                noWindowStreak = 0;
                logSafe("发现导航界面: " + pkg);
            }
            scan(event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        } else if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && foregroundNavPkg != null) {
            // Another app came to foreground (split-screen, notification shade, music app...).
            // Do NOT clear immediately; let the window scan decide whether the map is still visible.
            scan(true);
        }
    }

    private void scan(boolean force) {
        long now = SystemClock.elapsedRealtime();
        long minInterval = force ? 1200L : 700L;
        if (now - lastScanAt < minInterval) return;
        lastScanAt = now;
        SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return;

        List<String> texts = collectTexts();
        if (texts == null || texts.isEmpty()) {
            noWindowStreak++;
            if (foregroundNavPkg != null && noWindowStreak >= 3) {
                logSafe("连续 3 次未发现导航窗口，停止读屏");
                NavController.clearSource(this, NavController.SRC_A11Y, "导航窗口消失");
                foregroundNavPkg = null;
                failStreak = 0;
                noWindowStreak = 0;
            }
            return;
        }
        noWindowStreak = 0;
        if (foregroundNavPkg == null) foregroundNavPkg = lastPkg;

        StringBuilder tb = new StringBuilder();
        for (int i = 0; i < texts.size() && tb.length() < 400; i++) {
            if (tb.length() > 0) tb.append(" | ");
            tb.append(texts.get(i));
        }
        String tlog = tb.toString();
        lastTexts = tlog;
        lastScanWall = now;
        if (!tlog.equals(lastTextLog) || now - lastTextLogAt > 5000) {
            lastTextLog = tlog;
            lastTextLogAt = now;
            logSafe("texts(" + texts.size() + ")=" + tlog);
        }
        boolean ok = NavController.handleAccessibility(this, lastPkg, texts);
        if (ok) {
            failStreak = 0;
        } else if (++failStreak >= 3) {
            failStreak = 0;
            NavController.clearSource(this, NavController.SRC_A11Y, "连续 3 次读不到导航引导");
        }
    }

    /** Collect text from every visible navigation window (full-screen, split-screen or embedded). */
    private List<String> collectTexts() {
        ArrayList<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean foundAny = false;
        try {
            try {
                List<AccessibilityWindowInfo> wins = getWindows();
                if (wins != null) {
                    try {
                        if (foregroundNavPkg != null) {
                            foundAny = collectWindows(wins, foregroundNavPkg, out, seen);
                        }
                        if (!foundAny) {
                            foundAny = collectWindows(wins, null, out, seen);
                        }
                    } finally {
                        for (AccessibilityWindowInfo w : wins) {
                            if (w != null) try { w.recycle(); } catch (Throwable ignored) {}
                        }
                    }
                }
            } catch (Throwable ignored) {}
            if (!foundAny) {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) {
                    try {
                        CharSequence rp = root.getPackageName();
                        String p = rp == null ? "" : rp.toString();
                        if (isNavPackage(p)) {
                            foundAny = true;
                            lastPkg = p;
                            collectFromRoot(root, out, seen, 600);
                        }
                    } finally {
                        try { root.recycle(); } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable e) {
            logSafe("读取导航界面异常: " + e.getMessage());
            return null;
        }
        return foundAny ? out : null;
    }

    private boolean collectWindows(List<AccessibilityWindowInfo> wins, String exactPkg,
                                   List<String> out, Set<String> seen) {
        boolean found = false;
        for (AccessibilityWindowInfo w : wins) {
            if (w == null) continue;
            AccessibilityNodeInfo r = null;
            try {
                r = w.getRoot();
                if (r == null) continue;
                CharSequence rp = r.getPackageName();
                String p = rp == null ? "" : rp.toString();
                if (exactPkg != null ? !exactPkg.equals(p) : !isNavPackage(p)) continue;
                found = true;
                lastPkg = p;
                collectFromRoot(r, out, seen, 600);
            } catch (Throwable ignored) {
            } finally {
                if (r != null) {
                    try { r.recycle(); } catch (Throwable ignored) {}
                }
            }
        }
        return found;
    }

    private static void collectFromRoot(AccessibilityNodeInfo root, List<String> out,
                                        Set<String> seen, int maxNodes) {
        ArrayDeque<Object[]> stack = new ArrayDeque<>();
        stack.addLast(new Object[]{root, 0});
        int nodes = 0;
        try {
            while (!stack.isEmpty() && nodes < maxNodes) {
                Object[] pair = stack.removeLast();
                AccessibilityNodeInfo n = (AccessibilityNodeInfo) pair[0];
                int depth = (Integer) pair[1];
                nodes++;
                try {
                    addText(out, seen, n.getText());
                    addText(out, seen, n.getContentDescription());
                    if (depth < 16) {
                        int cc = n.getChildCount();
                        for (int i = cc - 1; i >= 0; i--) {
                            try {
                                AccessibilityNodeInfo c = n.getChild(i);
                                if (c != null) stack.addLast(new Object[]{c, depth + 1});
                            } catch (Throwable ignored) {}
                        }
                    }
                } finally {
                    if (n != root) {
                        try { n.recycle(); } catch (Throwable ignored) {}
                    }
                }
            }
        } finally {
            // Recycle any unvisited children still on the stack when maxNodes is hit!
            while (!stack.isEmpty()) {
                AccessibilityNodeInfo rem = (AccessibilityNodeInfo) stack.removeLast()[0];
                if (rem != null && rem != root) {
                    try { rem.recycle(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    private static void addText(List<String> out, Set<String> seen, CharSequence cs) {
        if (cs == null) return;
        String t = cs.toString().trim();
        if (t.isEmpty() || t.length() > 120) return;
        if (seen.add(t)) out.add(t);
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
