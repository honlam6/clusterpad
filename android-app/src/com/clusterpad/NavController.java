package com.clusterpad;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-source navigation bridge for the cluster nav card:
 *  1) Built-in map (com.sgmw.psmap) NavigationAidlService TBT callback;
 *  2) Amap Auto / OEM standard broadcasts (top-level extras or DATA_JSON);
 *  3) Other map broadcasts (Baidu, CarPlay/HiCar, generic JSON);
 *  4) Accessibility text reading fallback;
 *  5) Android navigation notifications fallback.
 * A priority/freshness arbiter prevents low-priority sources from overwriting a
 * fresher higher-priority navigation session, and auto-hides stale cards.
 */
public class NavController {
    public static final String AMAP_ACTION = "AUTONAVI_STANDARD_BROADCAST_SEND";
    public static final String BAIDU_ACTION = "com.baidu.naviauto.action.send";
    public static final String AUTONAVI_UPDATE_ACTION = "com.autonavi.navigation.NAVIGATION_UPDATES";
    public static final String CARPLAY_ACTION = "com.clusterpad.CARPLAY_NAVI";

    public static final String CARPLAY_ACTION_2 = "com.clusterpad.action.CARPLAY_NAVI";
    public static final String XIAOLING_CARPLAY_ACTION = "com.xiaoling.assistant.CARPLAY_NAVI";
    public static final String XIAOLING_CARPLAY_ACTION_2 = "com.xiaoling.assistant.action.CARPLAY_NAVI";

    public static IntentFilter navIntentFilter() {
        IntentFilter f = new IntentFilter();
        f.addAction(AMAP_ACTION);
        f.addAction(BAIDU_ACTION);
        f.addAction(AUTONAVI_UPDATE_ACTION);
        return f;
    }

    public static IntentFilter customCarPlayIntentFilter() {
        IntentFilter f = new IntentFilter();
        f.addAction(CARPLAY_ACTION);
        f.addAction(CARPLAY_ACTION_2);
        return f;
    }

    public static final long NAV_TIMEOUT_MS = 120_000L;
    /** A displayed source silent for this long yields to any other live source. */
    static final long STALE_SOURCE_MS = 4_000L;
    static final long LANE_TTL_MS = 12_000L;
    static final long CAMERA_TTL_MS = 10_000L;
    static final long TMC_TTL_MS = 15_000L;
    public static final int MAX_LANES = 8;

    /** Test seam: host JVM tests supply a virtual clock instead of android.os.SystemClock. */
    public interface Clock { long elapsedRealtime(); }
    private static volatile Clock testClock = null;
    static void setClockForTest(Clock c) { testClock = c; }
    private static long nowMs() {
        Clock c = testClock;
        return c != null ? c.elapsedRealtime() : SystemClock.elapsedRealtime();
    }
    private static volatile String lastBcastSig = "";
    private static volatile long lastBcastAt = 0;

    public static final String SRC_PSMAP = "psmap";
    public static final String SRC_AMAP = "amap";
    public static final String SRC_OTHER = "other";
    public static final String SRC_A11Y = "a11y";
    public static final String SRC_NOTIF = "notif";

    private static final Map<String, Integer> PRIORITY = new HashMap<>();
    static {
        PRIORITY.put(SRC_PSMAP, 5);
        PRIORITY.put(SRC_AMAP, 5);
        PRIORITY.put(SRC_OTHER, 3);
        PRIORITY.put(SRC_A11Y, 2);
        PRIORITY.put(SRC_NOTIF, 1);
    }
    private static final Map<String, Long> SOURCE_AT = new HashMap<>();
    private static volatile String displayedSource = "";
    private static volatile long lastStructuredNavAt = 0;
    private static volatile long lastAnyNavAt = 0;
    private static volatile boolean cardVisible = false;
    private static volatile long lastRawAt = 0;
    private static volatile String lastRawLog = "";
    private static volatile String lastNotification = "";
    private static volatile String lastLogKey = "";

    // Last card content actually pushed, for the live preview / diagnostics.
    private static volatile String lastIcon = "NavTurn_Straight", lastTurn = "", lastRoad = "", lastRemain = "", lastEta = "";
    private static volatile long lastNavShownAt = 0;

    // Lane guidance (psmap NavigationInfo/Widget callbacks or Amap 30424)
    private static volatile boolean laneActive = false;
    private static volatile int laneRecommended = -1;
    private static volatile int[] laneIcons = new int[0];
    private static volatile int[] laneTypes = new int[0];
    private static volatile long laneAt = 0;
    // Camera / interval-speed alert (Amap 80105 / guide camera fields)
    private static volatile boolean cameraActive = false;
    private static volatile String cameraText = "";
    private static volatile int cameraLimit = 0;
    private static volatile long cameraAt = 0;
    // Segmented traffic (TMC 30435/30436 or psmap traffic callback)
    private static volatile boolean tmcActive = false;
    private static volatile int[] tmcStatus = new int[0];
    private static volatile float[] tmcFrac = new float[0];
    private static volatile long tmcAt = 0;

    public static String[] lastNavState() {
        return new String[]{lastIcon, lastTurn, lastRoad, lastRemain, lastEta};
    }
    public static long lastNavShownAt() { return lastNavShownAt; }
    public static boolean isCardVisible() { return cardVisible; }
    public static boolean isLaneActive() { return laneActive && laneIcons.length > 0; }
    public static int lastLaneRecommended() { return laneRecommended; }
    public static int[] lastLaneIcons() { return laneIcons; }
    public static int[] lastLaneTypes() { return laneTypes; }
    public static boolean isCameraActive() { return cameraActive; }
    public static String lastCameraText() { return cameraText; }
    public static int lastCameraLimit() { return cameraLimit; }
    public static boolean isTmcActive() { return tmcActive && tmcStatus.length > 0; }
    public static int[] lastTmcStatus() { return tmcStatus; }
    public static float[] lastTmcFrac() { return tmcFrac; }

    private static final Pattern DIST_PATTERN =
            Pattern.compile("(\\d+(?:\\.\\d+)?\\s*(?:公里|千米|米|km|m))", Pattern.CASE_INSENSITIVE);
    private static final Pattern ETA_PATTERN =
            Pattern.compile("(?:剩余|还剩|共)?\\s*(\\d+(?:\\.\\d+)?\\s*(?:公里|km))\\s*[·\\s,，]*(\\d+\\s*(?:小时\\d+分(?:钟)?|分(?:钟)?))", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_DIST = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(公里|千米|米|km|m)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM_TIME = Pattern.compile("(\\d+)\\s*(小时|分钟|分)");
    private static final Pattern CLOCK_PATTERN = Pattern.compile("(\\d{1,2}:\\d{2})");
    private static final Pattern ROAD_PATTERN = Pattern.compile("(?:进入|驶入|沿|走|前方)\\s*([^\\s,，。;；|]{2,18})");

    private static void dumpRaw(Context ctx, Intent intent, int type, long now) {
        try {
            StringBuilder sb = new StringBuilder("AMAP_RAW type=").append(type).append(" {");
            Bundle b = intent.getExtras();
            if (b != null) {
                List<String> keys = new ArrayList<>(b.keySet());
                Collections.sort(keys);
                for (String k : keys) {
                    Object v = b.get(k);
                    if (v == null) continue;
                    String sv = String.valueOf(v).replace('\n', ' ');
                    if (sv.length() > 90) sv = sv.substring(0, 90) + "…";
                    sb.append(k).append('=').append(sv).append("; ");
                }
            }
            sb.append('}');
            String s = sb.toString();
            if (s.equals(lastRawLog) && now - lastRawAt < 3000) return;
            lastRawLog = s;
            lastRawAt = now;
            AppLog.log(ctx, "NAVDATA", s);
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject parseDataJson(Intent i) {
        String raw = strExtra(i, null, "DATA_JSON", "KEY_DATA_JSON", "EXTRA_DATA", "DATA");
        if (raw.isEmpty() || !raw.startsWith("{")) return null;
        try { return new JSONObject(raw); } catch (Throwable ignored) { return null; }
    }

    private static Object extra(Intent i, String key) {
        Bundle b = i.getExtras();
        return b == null ? null : b.get(key);
    }

    private static int intExtra(Intent i, JSONObject dj, int def, String... keys) {
        for (String key : keys) {
            Object o = extra(i, key);
            if (o instanceof Number) return ((Number) o).intValue();
            if (o instanceof String) {
                try { return Integer.parseInt(((String) o).trim()); } catch (Exception ignored) {}
            }
            if (dj != null && dj.has(key) && !dj.isNull(key)) {
                try { return dj.getInt(key); } catch (Exception ignored) {
                    try { return Integer.parseInt(dj.optString(key, "").trim()); } catch (Exception ignored2) {}
                }
            }
        }
        return def;
    }

    private static String strExtra(Intent i, JSONObject dj, String... keys) {
        for (String key : keys) {
            Object o = extra(i, key);
            if (o != null) {
                String v = String.valueOf(o).trim();
                if (!v.isEmpty()) return v;
            }
            if (dj != null && dj.has(key) && !dj.isNull(key)) {
                String v = dj.optString(key, "").trim();
                if (!v.isEmpty()) return v;
            }
        }
        return "";
    }

    /** Leading integer of a localized distance/time string, e.g. "1.2公里" -> 1200, "25分钟" -> 25. */
    private static int leadingInt(String s) {
        if (s == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d+(?:\\.\\d+)?)\\s*(公里|千米|km|m|米|分钟|分|秒|小时|h)?").matcher(s.trim());
        if (!m.find()) return -1;
        double v;
        try {
            v = Double.parseDouble(m.group(1));
        } catch (Exception e) {
            return -1;
        }
        String unit = m.group(2);
        if (unit == null) return (int) v;
        switch (unit) {
            case "公里": case "千米": case "km": return (int) Math.round(v * 1000);
            default: return (int) v;
        }
    }

    /** Parse localized duration like "1小时15分" or "25分钟" or "40秒" into total seconds. */
    private static int leadingDurationSeconds(String s) {
        if (s == null || s.trim().isEmpty()) return -1;
        Matcher m = NUM_TIME.matcher(s);
        int total = 0;
        boolean found = false;
        while (m.find()) {
            try {
                int n = Integer.parseInt(m.group(1));
                String u = m.group(2);
                if (u.startsWith("小时")) total += n * 3600;
                else total += n * 60;
                found = true;
            } catch (Exception ignored) {}
        }
        if (found) return total;
        Matcher sm = Pattern.compile("(\\d+)\\s*(秒|s)", Pattern.CASE_INSENSITIVE).matcher(s);
        if (sm.find()) {
            try { return Integer.parseInt(sm.group(1)); } catch (Exception ignored) {}
        }
        return -1;
    }

    /** Merge intent extras and DATA_JSON into one map (extras win on conflict). */
    private static Map<String, Object> collect(Intent intent) {
        Map<String, Object> m = new HashMap<>();
        Bundle b = intent.getExtras();
        if (b != null) {
            Object dj = b.get("DATA_JSON");
            if (dj == null) dj = b.get("KEY_DATA_JSON");
            if (dj != null) {
                String raw = String.valueOf(dj).trim();
                if (raw.startsWith("{")) {
                    try {
                        JSONObject jo = new JSONObject(raw);
                        Iterator<String> it = jo.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            Object v = jo.opt(k);
                            if (v != null && v != JSONObject.NULL) m.put(k, v);
                        }
                    } catch (Throwable ignored) {}
                }
            }
            for (String k : b.keySet()) {
                Object v = b.get(k);
                if (v != null) m.put(k, v);
            }
        }
        return m;
    }

    private static int mapInt(Map<String, Object> m, int def, String... keys) {
        for (String key : keys) {
            Object o = m.get(key);
            if (o instanceof Number) return ((Number) o).intValue();
            if (o instanceof String) {
                try { return Integer.parseInt(((String) o).trim()); } catch (Exception ignored) {}
            }
        }
        return def;
    }

    private static String mapStr(Map<String, Object> m, String... keys) {
        for (String key : keys) {
            Object o = m.get(key);
            if (o == null) continue;
            String v = String.valueOf(o).trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
        }
        return "";
    }

    // ------------------------------------------------------------ source arbiter
    /** Friendly display name for a nav source id. */
    public static String sourceName(String source) {
        if (SRC_PSMAP.equals(source)) return "内置地图 AIDL";
        if (SRC_AMAP.equals(source)) return "高德广播";
        if (SRC_OTHER.equals(source)) return "其他地图广播";
        if (SRC_A11Y.equals(source)) return "无障碍读屏";
        if (SRC_NOTIF.equals(source)) return "通知兜底";
        return source == null || source.isEmpty() ? "无" : source;
    }

    /** One-line live status of which nav source is currently winning, for the UI. */
    public static String sourceSummary() {
        long now = nowMs();
        Map<String, Long> snap;
        String cur;
        synchronized (NavController.class) {
            snap = new HashMap<>(SOURCE_AT);
            cur = displayedSource;
        }
        StringBuilder sb = new StringBuilder();
        String win = cur;
        if (win == null || win.isEmpty() || !snap.containsKey(win) || now - snap.get(win) >= NAV_TIMEOUT_MS) {
            win = "";
            long best = Long.MAX_VALUE;
            for (Map.Entry<String, Long> e : snap.entrySet()) {
                long age = now - e.getValue();
                if (age < NAV_TIMEOUT_MS && age < best) { best = age; win = e.getKey(); }
            }
        }
        if (win.isEmpty()) {
            sb.append("当前源：无活跃导航（").append(NAV_TIMEOUT_MS / 1000L).append(" 秒无更新自动隐藏导航卡）");
        } else {
            long age = (now - snap.get(win)) / 1000L;
            sb.append("当前源：").append(sourceName(win)).append("（").append(age).append(" 秒前更新）");
            for (Map.Entry<String, Long> e : snap.entrySet()) {
                if (e.getKey().equals(win) || now - e.getValue() >= NAV_TIMEOUT_MS) continue;
                sb.append(" · 备选:").append(sourceName(e.getKey()));
            }
        }
        return sb.toString();
    }

    /**
     * Package/test-visible arbiter: higher priority wins; an expired or stale (silent > 4s)
     * current source yields to any live source; equal-priority fresh sources keep the current
     * one to avoid flapping between dual navigation apps.
     */
    static synchronized boolean acceptSource(String source, long now) {
        SOURCE_AT.put(source, now);
        String cur = displayedSource;
        boolean curActive = false, curFresh = false;
        if (cur != null && !cur.isEmpty()) {
            Long ct = SOURCE_AT.get(cur);
            curActive = ct != null && now - ct < NAV_TIMEOUT_MS;
            curFresh = ct != null && now - ct < STALE_SOURCE_MS;
        }
        int ps = PRIORITY.containsKey(source) ? PRIORITY.get(source) : 0;
        int pc = cur != null && PRIORITY.containsKey(cur) ? PRIORITY.get(cur) : -1;
        if (cur == null || cur.isEmpty() || cur.equals(source) || !curActive
                || (ps > pc) || (!curFresh && ps >= pc)) {
            displayedSource = source;
            lastAnyNavAt = now;
            return true;
        }
        return false;
    }

    private static synchronized String pickBestActiveSource(long now) {
        String best = "";
        int bestPrio = -1;
        long bestAt = -1;
        for (Map.Entry<String, Long> e : SOURCE_AT.entrySet()) {
            long age = now - e.getValue();
            if (age >= NAV_TIMEOUT_MS || age >= STALE_SOURCE_MS) continue;
            int p = PRIORITY.containsKey(e.getKey()) ? PRIORITY.get(e.getKey()) : 0;
            if (p > bestPrio || (p == bestPrio && e.getValue() > bestAt)) {
                best = e.getKey();
                bestPrio = p;
                bestAt = e.getValue();
            }
        }
        return best;
    }

    static synchronized void resetArbiterForTest() {
        SOURCE_AT.clear();
        displayedSource = "";
        lastAnyNavAt = 0;
        cardVisible = false;
        clearLanes();
        clearCamera();
        clearTmc();
    }

    static synchronized String currentDisplayedSource() {
        return displayedSource;
    }

    public static synchronized void clearSource(Context ctx, String source, String reason) {
        if (source == null) return;
        SOURCE_AT.remove(source);
        if (source.equals(displayedSource)) {
            long now = nowMs();
            String fallback = pickBestActiveSource(now);
            if (!fallback.isEmpty()) {
                displayedSource = fallback;
                lastAnyNavAt = now;
                AppLog.log(ctx, "NAV", "导航源结束(" + source + "): " + reason + " -> 切换到备选源 " + fallback);
                return;
            }
            displayedSource = "";
            AppLog.log(ctx, "NAV", "导航源结束(" + source + "): " + reason + " -> 隐藏导航卡");
            hideCard(ctx);
        }
    }

    // ------------------------------------------------------------ tier 1: psmap AIDL
    public static void handlePsmapTbt(Context ctx, int distNext, String nextRoad,
                                      int remainDist, int remainTime) {
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return;
        if (distNext < 0 && remainDist <= 0 && (nextRoad == null || nextRoad.isEmpty())) return;

        long now = nowMs();
        boolean show = acceptSource(SRC_PSMAP, now);
        lastStructuredNavAt = now;
        if (!show) return;

        String road = nextRoad == null ? "" : nextRoad.trim();
        String icon = inferIconFromText(road);
        String turn = distNext >= 0 ? fmtDist(distNext) : "";
        String remain = "";
        if (remainDist > 0) remain = "剩" + compactDist(remainDist);
        if (remainTime > 0) remain += (remain.isEmpty() ? "" : "·") + compactDuration(remainTime);
        String eta = "";
        if (remainTime > 0) {
            Calendar c = Calendar.getInstance();
            c.add(Calendar.SECOND, remainTime);
            eta = String.format(Locale.US, "%02d:%02d到达", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
        }

        pushNavCard(ctx, icon, turn, road, remain, eta);
        cardVisible = true;

        String logKey = "PSMAP|" + distNext + "|" + road + "|" + remain + "|" + eta;
        if (!logKey.equals(lastLogKey)) {
            lastLogKey = logKey;
            AppLog.log(ctx, "NAV", "PSMAP AIDL turn=" + turn + " road=" + road
                    + " remain=" + remain + " eta=" + eta);
        }
    }

    private static String broadcastSig(Intent intent) {
        Bundle b = intent.getExtras();
        if (b == null) return String.valueOf(intent.getAction());
        StringBuilder sb = new StringBuilder(String.valueOf(intent.getAction()));
        String[] keys = {"KEY_TYPE", "TYPE", "ICON", "NEW_ICON", "KEY_ICON", "EXTRA_ICON",
                "SEG_REMAIN_DIS", "KEY_SEG_REMAIN_DIS", "EXTRA_SEG_REMAIN_DIS",
                "NEXT_ROAD_NAME", "CUR_ROAD_NAME", "ROUTE_REMAIN_DIS", "ROUTE_REMAIN_TIME",
                "EXTRA_STATE", "STATE", "NAVI_STATE", "DATA_JSON", "KEY_DATA_JSON"};
        for (String k : keys) {
            Object v = b.get(k);
            if (v != null) sb.append('|').append(k).append('=').append(v);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ tier 2/3: broadcasts
    public static void handleBroadcast(Context ctx, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        long now = nowMs();
        String sig = broadcastSig(intent);
        synchronized (NavController.class) {
            if (sig.equals(lastBcastSig) && now - lastBcastAt < 80L) return;
            lastBcastSig = sig;
            lastBcastAt = now;
        }
        if (AMAP_ACTION.equals(action)) {
            handleAmap(ctx, intent);
        } else if (action != null && action.contains("CARPLAY_NAVI")) {
            // CarPlay bridge feed (head-unit CarPlay host app or companion bridge);
            // accepted for our own action and for widely-used bridge action names.
            handleCarPlayNavi(ctx, intent);
        } else {
            handleGenericBroadcast(ctx, intent);
        }
    }

    private static void handleCarPlayNavi(Context ctx, Intent intent) {
        handleGenericBroadcast(ctx, intent);
        Map<String, Object> m = collect(intent);
        List<TrafficLights.DirLight> lights = TrafficLights.parse(mapStr(m, "lightsData", "LIGHTS_DATA"));
        if (!lights.isEmpty()) DynInfo.updateTraffic(ctx, lights);
        int limit = mapInt(m, 0, "LIMITED_SPEED", "limitSpeed", "speedLimit");
        int speed = mapInt(m, -1, "CUR_SPEED", "currentSpeed", "speed");
        DynInfo.updateSpeed(ctx, limit, speed);
    }

    public static void handleAmap(Context ctx, Intent intent) {
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return;
        if (intent == null) return;

        JSONObject dj = parseDataJson(intent);
        int type = intExtra(intent, dj, -1, "KEY_TYPE", "TYPE");
        long now = nowMs();
        dumpRaw(ctx, intent, type, now);

        if (type == 10019) {
            // Map state: 3 foreground, 4 background, 8 navigating, 9 navigation ended,
            // 25 cruise ended, 50/51 window front/background.
            int state = intExtra(intent, dj, -1, "EXTRA_STATE", "KEY_STATE", "STATE", "NAVI_STATE");
            String endFlag = strExtra(intent, dj, "END_NAVI", "NAVI_END", "END");
            boolean ended = state == 9 || state == 25 || state == 0
                    || "true".equalsIgnoreCase(endFlag) || "1".equals(endFlag);
            if (ended) {
                AppLog.log(ctx, "NAV", "AMAP 10019 导航结束 state=" + state + " -> 隐藏导航卡");
                clearSource(ctx, SRC_AMAP, "navigation ended state=" + state);
            }
            return;
        }
        if (type == 60073) {
            // Traffic-light countdown broadcast: per-direction JSON objects.
            List<TrafficLights.DirLight> lights = TrafficLights.parse(
                    strExtra(intent, dj, "lightsData", "LIGHTS_DATA", "lights", "trafficLights"));
            if (!lights.isEmpty()) {
                DynInfo.updateTraffic(ctx, lights);
                AppLog.log(ctx, "NAV", "AMAP 60073 红绿灯 " + TrafficLights.format(lights));
            }
            return;
        }
        String[] roadNextKeys = {"NEXT_ROAD_NAME", "KEY_NEXT_ROAD_NAME", "EXTRA_NEXT_ROAD_NAME", "NEXT_ROAD", "NEXTROADNAME"};
        String[] roadCurKeys = {"CUR_ROAD_NAME", "KEY_CUR_ROAD_NAME", "EXTRA_CUR_ROAD_NAME", "CUR_ROAD", "CURROADNAME"};
        String[] iconKeys = {"ICON", "NEW_ICON", "KEY_ICON", "EXTRA_ICON", "NEWICON", "ICON_ID"};
        String[] segKeys = {"SEG_REMAIN_DIS", "KEY_SEG_REMAIN_DIS", "EXTRA_SEG_REMAIN_DIS", "NEXT_SEG_REMAIN_DIS", "SEG_REMAIN_DISTANCE"};
        String[] routeDisKeys = {"ROUTE_REMAIN_DIS", "KEY_ROUTE_REMAIN_DIS", "EXTRA_ROUTE_REMAIN_DIS", "ROUTE_REMAIN_DISTANCE"};
        String[] routeTimeKeys = {"ROUTE_REMAIN_TIME", "KEY_ROUTE_REMAIN_TIME", "EXTRA_ROUTE_REMAIN_TIME", "ROUTE_REMAIN_TIME_SEC"};
        boolean hasGuideFields = strExtra(intent, dj, roadNextKeys).length() > 0
                || strExtra(intent, dj, roadCurKeys).length() > 0
                || intExtra(intent, dj, -1, iconKeys) >= 0
                || intExtra(intent, dj, -1, segKeys) >= 0
                || intExtra(intent, dj, -1, routeDisKeys) >= 0;
        if (type != 10001 && type != -1 && !hasGuideFields) return;

        String nextRoad = strExtra(intent, dj, roadNextKeys);
        if (nextRoad.isEmpty()) nextRoad = strExtra(intent, dj, "EXIT_NAME_INFO", "KEY_EXIT_NAME_INFO");
        String curRoad = strExtra(intent, dj, roadCurKeys);
        int icon = intExtra(intent, dj, -1, iconKeys);
        int segDis = intExtra(intent, dj, -1, segKeys);
        if (segDis < 0) segDis = leadingInt(strExtra(intent, dj, "SEG_REMAIN_DIS_AUTO", "KEY_SEG_REMAIN_DIS_AUTO", "EXTRA_SEG_REMAIN_DIS_AUTO"));
        int routeDis = intExtra(intent, dj, -1, routeDisKeys);
        if (routeDis < 0) routeDis = leadingInt(strExtra(intent, dj, "ROUTE_REMAIN_DIS_AUTO", "KEY_ROUTE_REMAIN_DIS_AUTO", "EXTRA_ROUTE_REMAIN_DIS_AUTO"));
        int routeTime = intExtra(intent, dj, -1, routeTimeKeys);
        if (routeTime < 0) routeTime = leadingDurationSeconds(strExtra(intent, dj, "ROUTE_REMAIN_TIME_AUTO", "KEY_ROUTE_REMAIN_TIME_AUTO", "EXTRA_ROUTE_REMAIN_TIME_AUTO"));
        String etaText = strExtra(intent, dj, "ETA_TEXT", "KEY_ETA_TEXT", "EXTRA_ETA_TEXT", "ETA");
        int limit = intExtra(intent, dj, 0, "LIMITED_SPEED", "KEY_LIMITED_SPEED", "LIMIT_SPEED", "EXTRA_LIMITED_SPEED");
        int curSpeed = intExtra(intent, dj, -1, "CUR_SPEED", "KEY_CUR_SPEED", "EXTRA_CUR_SPEED");
        if (limit > 0 || curSpeed > 0) DynInfo.updateSpeed(ctx, limit, curSpeed);
        List<TrafficLights.DirLight> guideLights = TrafficLights.parse(
                strExtra(intent, dj, "lightsData", "LIGHTS_DATA", "EXTRA_LIGHTS_DATA"));
        if (!guideLights.isEmpty()) DynInfo.updateTraffic(ctx, guideLights);

        String road = !nextRoad.isEmpty() ? nextRoad : curRoad;
        if (segDis < 0 && routeDis < 0 && road.isEmpty() && icon < 0) return;

        boolean show = acceptSource(SRC_AMAP, now);
        lastStructuredNavAt = now;
        if (!show) return;

        String iconRes = iconName(icon, segDis, road);
        String turn = segDis >= 0 ? fmtDist(segDis) : "";
        String remain = "";
        if (routeDis >= 0) remain = "剩" + compactDist(routeDis);
        if (routeTime >= 0) remain += (remain.isEmpty() ? "" : "·") + compactDuration(routeTime);
        String eta = etaText;
        if (eta.isEmpty() && routeTime >= 0) {
            Calendar c = Calendar.getInstance();
            c.add(Calendar.SECOND, routeTime);
            eta = String.format(Locale.US, "%02d:%02d到达", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
        }

        pushNavCard(ctx, iconRes, turn, road, remain, eta);
        cardVisible = true;

        String logKey = "AMAP|" + icon + "|" + segDis + "|" + road + "|" + remain + "|" + eta;
        if (!logKey.equals(lastLogKey)) {
            lastLogKey = logKey;
            AppLog.log(ctx, "NAV", "AMAP icon=" + iconRes + " turn=" + turn
                    + " road=" + road + " remain=" + remain + " eta=" + eta);
        }
    }

    private static void handleGenericBroadcast(Context ctx, Intent intent) {
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return;
        String action = intent.getAction() == null ? "" : intent.getAction();
        Map<String, Object> m = collect(intent);
        long now = nowMs();
        dumpRaw(ctx, intent, -2, now);

        Object active = m.get("active");
        if (active instanceof Boolean && !((Boolean) active)) {
            clearSource(ctx, SRC_OTHER, "broadcast active=false (" + action + ")");
            return;
        }
        String activeStr = mapStr(m, "active");
        if ("false".equalsIgnoreCase(activeStr) || "0".equals(activeStr)) {
            clearSource(ctx, SRC_OTHER, "broadcast active=false (" + action + ")");
            return;
        }

        String nextRoad = mapStr(m, "NEXT_ROAD_NAME", "road", "roadName", "nextRoad", "nextRoadName", "road_name", "road_name_next");
        String curRoad = mapStr(m, "CUR_ROAD_NAME", "curRoad", "currentRoad", "road_name_cur");
        int rawIcon = mapInt(m, -1, "ICON", "NEW_ICON", "icon", "maneuver", "turnIcon");
        String arrow = mapStr(m, "arrow", "direction", "guideText");
        int segDis = mapInt(m, -1, "SEG_REMAIN_DIS", "seg_dist_m", "segDistM", "distance_m", "turnDistance");
        int routeDis = mapInt(m, -1, "ROUTE_REMAIN_DIS", "route_dist_m", "routeDistM", "remaining_m", "remainingDistance");
        int routeTime = mapInt(m, -1, "ROUTE_REMAIN_TIME", "route_time_s", "routeTimeS", "remaining_s", "etaSeconds");
        String etaRaw = mapStr(m, "eta", "etaText", "arrivalTime");

        String road = !nextRoad.isEmpty() ? nextRoad : curRoad;
        String iconRes;
        if (rawIcon >= 0) iconRes = iconName(rawIcon, segDis, road);
        else if (!arrow.isEmpty()) iconRes = inferIconFromText(arrow);
        else iconRes = inferIconFromText(road);
        if (segDis < 0 && routeDis < 0 && road.isEmpty() && rawIcon < 0 && arrow.isEmpty()) return;

        boolean show = acceptSource(SRC_OTHER, now);
        lastStructuredNavAt = now;
        if (!show) return;

        String turn = segDis >= 0 ? fmtDist(segDis) : "";
        String remain = "";
        if (routeDis >= 0) remain = "剩" + compactDist(routeDis);
        if (routeTime >= 0) remain += (remain.isEmpty() ? "" : "·") + compactDuration(routeTime);
        String eta = formatEta(etaRaw, routeTime);
        pushNavCard(ctx, iconRes, turn, road, remain, eta);
        cardVisible = true;
        AppLog.log(ctx, "NAV", "广播导航(" + action + ") icon=" + iconRes + " turn=" + turn
                + " road=" + road + " remain=" + remain + " eta=" + eta);
    }

    // ------------------------------------------------------------ tier 4: accessibility
    /** Result of parsing accessibility window text into cluster nav-card fields. */
    public static final class A11yParse {
        public String icon = "NavTurn_Straight";
        public int segDis = -1;
        public int routeDis = -1;
        public int routeTime = -1;
        public String road = "";
        public String eta = "";
    }

    private static final Pattern A11Y_DIST_FULL = Pattern.compile("\\d+(?:\\.\\d+)?\\s*(?:公里|千米|米|km|m)", Pattern.CASE_INSENSITIVE);
    private static final Pattern A11Y_TIME_FULL = Pattern.compile("[0-9]+\\s*(?:分钟|小时.*)");
    private static final Pattern A11Y_CLOCK_FULL = Pattern.compile("[0-9]{1,2}:[0-9]{2}");

    private static final String[] A11Y_UNITS = {"米后", "公里", "千米", "分钟", "小时", "米", "km", "m", "分"};
    private static final String[] A11Y_PREFIXES = {"预计", "剩余", "还剩", "还需", "进入", "驶入", "转入", "前方", "距离", "距目的地", "距终点"};
    private static final String[] A11Y_ROAD_WORDS = {"道路", "大道", "快速路", "公路", "高速", "国道", "省道", "路", "街", "桥", "隧道", "立交", "高架", "匝道"};
    private static final String[] A11Y_TURN_STARTS = {"进入", "驶入", "转入", "后", "左转", "右转", "掉头", "调头", "直行", "靠左", "靠右", "环岛"};
    private static final String[] A11Y_PLAN_WORDS = {"开始导航", "路线规划", "选择路线", "开始行程", "附近", "评分", "搜索结果", "加油站", "停车场", "回家", "去公司", "搜索"};
    private static final String[][] TURN_WORD_ICONS = {
            {"掉头", "NavTurn_Uturn"}, {"调头", "NavTurn_Uturn"},
            {"到达目的地", "NavTurn_Arrive"}, {"已到达", "NavTurn_Arrive"}, {"目的地在", "NavTurn_Arrive"}, {"终点", "NavTurn_Arrive"},
            {"左前方", "NavTurn_SlightLeft"}, {"左前", "NavTurn_SlightLeft"}, {"keep left", "NavTurn_SlightLeft"}, {"slight left", "NavTurn_SlightLeft"},
            {"右前方", "NavTurn_SlightRight"}, {"右前", "NavTurn_SlightRight"}, {"keep right", "NavTurn_SlightRight"}, {"slight right", "NavTurn_SlightRight"},
            {"左后方", "NavTurn_Uturn"}, {"左后", "NavTurn_Uturn"}, {"右后方", "NavTurn_Uturn"}, {"右后", "NavTurn_Uturn"},
            {"靠左", "NavTurn_SlightLeft"}, {"左侧行驶", "NavTurn_SlightLeft"},
            {"靠右", "NavTurn_SlightRight"}, {"右侧行驶", "NavTurn_SlightRight"},
            {"左转", "NavTurn_Left"}, {"向左", "NavTurn_Left"},
            {"右转", "NavTurn_Right"}, {"向右", "NavTurn_Right"},
            {"环岛", "NavTurn_Roundabout"},
            {"直行", "NavTurn_Straight"}, {"继续前行", "NavTurn_Straight"}, {"继续行驶", "NavTurn_Straight"},
            {"进入", "NavTurn_Straight"}, {"驶入", "NavTurn_Straight"}, {"转入", "NavTurn_Straight"}
    };

    private static boolean containsAny(String s, String[] words) {
        if (s == null) return false;
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    private static boolean isA11yUnit(String s) {
        for (String u : A11Y_UNITS) if (u.equals(s)) return true;
        return false;
    }

    private static boolean isA11yRoadWord(String s) {
        for (String w : A11Y_ROAD_WORDS) if (w.equals(s)) return true;
        return false;
    }

    /**
     * Merge fragmented accessibility nodes the way map apps actually split them
     * (e.g. "100" + "米", "988米" + "·4分钟", "18:29" + "到", "进入" + "无名道路").
     */
    public static List<String> mergeAccessibilityFragments(List<String> raw) {
        ArrayList<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String r : raw) {
            if (r == null) continue;
            String s = r.replace('\n', ' ').trim();
            if (s.isEmpty() || s.length() > 120) continue;
            if (!out.isEmpty() && shouldMergeA11y(out.get(out.size() - 1), s)) {
                String prev = out.get(out.size() - 1);
                String sep = (A11Y_DIST_FULL.matcher(prev).matches() && A11Y_TIME_FULL.matcher(s).matches()) ? "·" : "";
                out.set(out.size() - 1, prev + sep + s);
            } else {
                out.add(s);
            }
        }
        ArrayList<String> uniq = new ArrayList<>();
        for (String s : out) if (!uniq.contains(s)) uniq.add(s);
        return uniq;
    }

    private static boolean shouldMergeA11y(String prev, String next) {
        if (prev.isEmpty() || next.isEmpty()) return false;
        if (next.equals("·") || next.equals("•") || next.equals("|") || next.equals("／") || next.equals("/")
                || next.startsWith("·") || next.startsWith("•") || next.startsWith("|")
                || prev.endsWith("·") || prev.endsWith("•") || prev.endsWith("|")) return true;
        char last = prev.charAt(prev.length() - 1);
        if (isA11yUnit(next) && Character.isDigit(last)) return true;
        if (prev.matches("[0-9]+") && next.equals(".")) return true;
        if (prev.endsWith(".") && prev.length() >= 2 && Character.isDigit(prev.charAt(prev.length() - 2))
                && (Character.isDigit(next.charAt(0)) || isA11yUnit(next))) return true;
        for (String p : A11Y_PREFIXES) if (prev.equals(p)) return true;
        for (String p : new String[]{"进入", "驶入", "转入", "预计", "剩余", "还剩"}) if (prev.endsWith(p)) return true;
        if (A11Y_CLOCK_FULL.matcher(prev).matches() && (next.equals("到") || next.equals("到达"))) return true;
        boolean prevDist = A11Y_DIST_FULL.matcher(prev).matches();
        if (prevDist) {
            if (next.equals("米后")) return true;
            for (String st : A11Y_TURN_STARTS) if (next.startsWith(st)) return true;
            if (A11Y_TIME_FULL.matcher(next).matches()) return true;
        }
        if (prev.endsWith("小时") && Pattern.compile("[0-9]+\\s*分.*").matcher(next).matches()) return true;
        if (isA11yRoadWord(next) && prev.length() >= 1 && prev.length() < 21 && !prev.matches(".*\\d.*")) {
            if (!containsAny(prev, new String[]{"进入", "驶入", "转入"}) || !containsAny(prev, new String[]{"左转","右转","掉头","调头","直行","靠左","靠右","环岛","进入","驶入","转入"})) {
                return true;
            }
        }
        return false;
    }

    private static String iconWordAtStart(String text) {
        if (text == null) return null;
        String low = text.toLowerCase(Locale.ROOT);
        String best = null; int bestLen = -1;
        for (String[] pair : TURN_WORD_ICONS) {
            if (low.startsWith(pair[0]) && pair[0].length() > bestLen) { best = pair[1]; bestLen = pair[0].length(); }
        }
        return best;
    }

    private static String iconWordAtEnd(String text) {
        if (text == null) return null;
        String low = text.toLowerCase(Locale.ROOT);
        String best = null; int bestLen = -1;
        for (String[] pair : TURN_WORD_ICONS) {
            if (low.endsWith(pair[0]) && pair[0].length() > bestLen) { best = pair[1]; bestLen = pair[0].length(); }
        }
        return best;
    }

    /** Prefer the turn word adjacent to a distance ("200米右转" / "右转 200米") over an unrelated earlier word. */
    private static String iconNearDistance(String joined, String fallback) {
        if (joined == null) return fallback;
        Matcher dm = NUM_DIST.matcher(joined);
        while (dm.find()) {
            int end = dm.end();
            String after = joined.substring(end, Math.min(joined.length(), end + 12)).replaceFirst("^[\\s,，、后]+", "");
            String icon = iconWordAtStart(after);
            if (icon != null) return icon;
            int start = dm.start();
            String before = joined.substring(Math.max(0, start - 8), start).replaceAll("[\\s,，、]+$", "");
            icon = iconWordAtEnd(before);
            if (icon != null) return icon;
        }
        return fallback;
    }

    private static boolean looksLikePlanningPage(String all, String iconRes, int segDis, boolean hasTurn) {
        if (!containsAny(all, A11Y_PLAN_WORDS)) return false;
        // Strong guidance cues mean it's the real navigation HUD, not a search/plan page.
        if (segDis > 0 && hasTurn) return false;
        if (containsAny(all, new String[]{"剩余", "还剩", "共", "全程"}) && A11Y_DIST_FULL.matcher(all).find()) return false;
        if (containsAny(all, new String[]{"进入", "驶入", "转入"}) && containsAny(all, A11Y_ROAD_WORDS)) return false;
        if (containsAny(all, new String[]{"到达目的地", "已到达", "沿", "前方"})) return false;
        return true;
    }

    /**
     * Pure-Java parser for accessibility window texts (host-testable). Returns null when
     * the texts do not look like a live navigation HUD.
     */
    public static A11yParse parseAccessibilityTexts(List<String> texts) {
        if (texts == null || texts.isEmpty()) return null;
        List<String> merged = mergeAccessibilityFragments(texts);
        if (merged.isEmpty()) return null;
        StringBuilder jb = new StringBuilder();
        for (String s : merged) {
            if (jb.length() > 0) jb.append(" | ");
            jb.append(s);
        }
        String all = jb.toString();
        if (all.length() < 3) return null;

        String fallbackIcon = inferIconFromText(all);
        boolean hasDirWord = !"NavTurn_Straight".equals(fallbackIcon)
                || all.contains("直行") || all.contains("继续") || all.contains("进入") || all.contains("驶入") || all.contains("转入");
        String iconRes = iconNearDistance(all, fallbackIcon);
        boolean hasTurn = !"NavTurn_Straight".equals(iconRes) || hasDirWord;

        // Distances
        int segDis = -1, routeDis = -1, routeTime = -1;
        List<int[]> dists = new ArrayList<>();
        Matcher dm = NUM_DIST.matcher(all);
        while (dm.find()) {
            String num = dm.group(1), unit = dm.group(2);
            double v;
            try { v = Double.parseDouble(num); } catch (Exception e) { continue; }
            if (unit.contains("公里") || unit.contains("千米") || unit.equalsIgnoreCase("km")) v *= 1000;
            int meters = (int) Math.round(v);
            if (meters <= 0) continue;
            dists.add(new int[]{meters, dm.start(), dm.end()});
        }
        Matcher tm = NUM_TIME.matcher(all);
        int totalSec = 0;
        int bestTimeStart = -1;
        while (tm.find()) {
            try {
                int n = Integer.parseInt(tm.group(1));
                String u = tm.group(2);
                if (u.startsWith("小时")) totalSec += n * 3600;
                else totalSec += n * 60;
                bestTimeStart = tm.start();
            } catch (Exception ignored) {}
        }
        if (totalSec > 0) routeTime = totalSec;

        if (!dists.isEmpty()) {
            int mainIdx = 0;
            for (int i = 0; i < dists.size(); i++) {
                int[] d = dists.get(i);
                String pre = all.substring(Math.max(0, d[1] - 4), d[1]);
                if (pre.contains("随后")) continue;
                String around = all.substring(Math.max(0, d[1] - 6), Math.min(all.length(), d[2] + 14));
                if (iconNearDistance(all.substring(d[1], Math.min(all.length(), d[2] + 12)), null) != null
                        || around.contains("后") || around.contains("转") || around.contains("进入")) {
                    mainIdx = i;
                    break;
                }
            }
            int[] mainDist = dists.get(mainIdx);
            int[] rdist = null;
            for (int i = 0; i < dists.size(); i++) {
                if (i == mainIdx) continue;
                int[] d = dists.get(i);
                String around = all.substring(Math.max(0, d[1] - 6), Math.min(all.length(), d[2] + 14));
                if (around.contains("剩余") || around.contains("·") || around.contains("共") || around.contains("全程")
                        || (bestTimeStart >= 0 && Math.abs(bestTimeStart - d[2]) <= 16)) {
                    rdist = d;
                    break;
                }
            }
            if (rdist == null && dists.size() >= 2) {
                for (int i = dists.size() - 1; i >= 0; i--) if (i != mainIdx) { rdist = dists.get(i); break; }
            }
            segDis = mainDist[0];
            if (rdist != null) routeDis = rdist[0];
        }

        if (looksLikePlanningPage(all, iconRes, segDis, hasTurn)) return null;
        if (routeDis < 0 && routeTime < 0 && !hasTurn && segDis < 0) return null;

        String road = "";
        Matcher rm = ROAD_PATTERN.matcher(all);
        if (rm.find()) road = rm.group(1).trim();
        if (road.isEmpty()) {
            for (String t : merged) {
                if (t == null) continue;
                String v = t.trim();
                if (v.length() < 2 || v.length() > 24) continue;
                if (containsAny(v, A11Y_PLAN_WORDS)) continue;
                if (v.matches(".*\\d.*")) continue;
                if (DIST_PATTERN.matcher(v).find() || ETA_PATTERN.matcher(v).find()) continue;
                if (containsAny(v, A11Y_ROAD_WORDS)) { road = v; break; }
            }
        }
        // ETA from screen clock text if present
        String eta = "";
        Matcher cm = CLOCK_PATTERN.matcher(all);
        while (cm.find()) {
            String pre = all.substring(Math.max(0, cm.start() - 4), cm.start());
            String post = all.substring(cm.end(), Math.min(all.length(), cm.end() + 4));
            if (pre.contains("到") || post.contains("到")) {
                eta = cm.group(1) + "到达";
                break;
            }
        }
        if (eta.isEmpty() && routeTime > 0) eta = formatEta("", routeTime);

        A11yParse p = new A11yParse();
        p.icon = iconRes;
        p.segDis = segDis;
        p.routeDis = routeDis;
        p.routeTime = routeTime;
        p.road = road;
        p.eta = eta;
        return p;
    }

    /** Parse navigation text nodes read from an accessibility service. */
    public static boolean handleAccessibility(Context ctx, String pkg, List<String> texts) {
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return false;
        A11yParse p = parseAccessibilityTexts(texts);
        if (p == null) return false;
        long now = nowMs();
        boolean show = acceptSource(SRC_A11Y, now);
        lastStructuredNavAt = now;
        if (!show) return true;
        pushNavCard(ctx, p.icon, p.segDis >= 0 ? fmtDist(p.segDis) : "",
                p.road, p.routeDis > 0 ? "剩" + compactDist(p.routeDis) : "", p.eta);
        cardVisible = true;
        String logKey = "A11Y|" + pkg + "|" + p.icon + "|" + p.segDis + "|" + p.road + "|" + p.routeDis + "|" + p.routeTime;
        if (!logKey.equals(lastLogKey)) {
            lastLogKey = logKey;
            AppLog.log(ctx, "NAV", "无障碍导航(" + pkg + ") icon=" + p.icon
                    + " seg=" + p.segDis + " road=" + p.road + " route=" + p.routeDis + " time=" + p.routeTime);
        }
        return true;
    }

    private static String formatEta(String etaRaw, int routeTimeSec) {
        String s = etaRaw == null ? "" : etaRaw.trim();
        if (!s.isEmpty()) {
            if (s.contains("到达")) return s.startsWith("预计") ? s : "预计" + s;
            if (s.startsWith("预计")) return s + " 到达";
            Matcher m = CLOCK_PATTERN.matcher(s);
            if (m.find()) return "预计 " + m.group(1) + " 到达";
            return s;
        }
        if (routeTimeSec > 0) {
            Calendar c = Calendar.getInstance();
            c.add(Calendar.SECOND, routeTimeSec);
            return String.format(Locale.US, "%02d:%02d到达", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
        }
        return "";
    }

    // ------------------------------------------------------------ tier 5: notification
    public static boolean isIgnoredStatusNotification(String msg) {
        if (msg == null) return true;
        String s = msg.trim();
        if (s.length() < 2) return true;
        if (s.contains("正在运行") || s.contains("点按即可了解详情") || s.contains("停止应用")
                || s.contains("后台运行") || s.contains("正在后台") || s.contains("定位服务")
                || s.contains("轻触即可") || s.contains("点击查看") || s.contains("已暂停")
                || s.contains("正在定位") || s.contains("正在加载")) {
            return true;
        }
        return false;
    }

    public static void applyNotification(Context ctx, String msg) {
        if (msg == null) return;
        msg = msg.replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (isIgnoredStatusNotification(msg)) return;
        String turnDist = "";
        Matcher dm = DIST_PATTERN.matcher(msg);
        if (dm.find()) turnDist = dm.group(1).replaceAll("\\s+", "");
        String remain = "";
        Matcher em = ETA_PATTERN.matcher(msg);
        if (em.find()) remain = "剩" + em.group(1).replaceAll("\\s+", "") + "·" + em.group(2).replaceAll("\\s+", "");
        boolean hasManeuverWord = msg.contains("左转") || msg.contains("右转") || msg.contains("掉头")
                || msg.contains("直行") || msg.contains("前方") || msg.contains("靠左") || msg.contains("靠右")
                || msg.contains("进入") || msg.contains("出口") || msg.contains("环岛") || msg.contains("到达")
                || msg.contains("高架") || msg.contains("辅路") || msg.contains("目的地");
        if (turnDist.isEmpty() && remain.isEmpty() && !hasManeuverWord) return;

        long now = nowMs();
        if (now - lastStructuredNavAt < 5000) return;
        if (msg.equals(lastNotification) && cardVisible) {
            if (SRC_NOTIF.equals(displayedSource)) lastAnyNavAt = now;
            return;
        }
        lastNotification = msg;

        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return;

        boolean show = acceptSource(SRC_NOTIF, now);
        if (!show) return;

        String icon = inferIconFromText(msg);
        String road = msg;
        if (!turnDist.isEmpty()) {
            road = road.replaceFirst("(?:前方)?\\s*" + Pattern.quote(turnDist) + "\\s*(?:后)?", "").trim();
        }
        if (road.isEmpty()) road = msg;

        pushNavCard(ctx, icon, turnDist, road, remain, "");
        cardVisible = true;
        AppLog.log(ctx, "NAV", "通用通知导航: icon=" + icon + " dist=" + turnDist + " road=" + road);
    }

    private static volatile long lastNavForceAt = 0;

    private static void pushNavCard(Context ctx, String iconRes, String turn,
                                    String road, String remain, String eta) {
        Cpv5Transport.get().markDirty();
        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(ctx));
        List<byte[]> f = new ArrayList<>();
        f.addAll(UiStyle.navStyleFrames(ctx));
        if (ReverseChannel.get().supportsV3()) {
            // v3.2+ uses a single clean rounded glass card (view bg + round_radius), hiding the old PNG layer.
            f.add(Protocol.setVisible(Protocol.ID_NAV_BG, false));
            f.add(Protocol.setBgColor(Protocol.ID_NAV_CARD, p.cardBg));
            f.add(Protocol.setBorderColor(Protocol.ID_NAV_CARD, p.cardBorder));
            f.add(Protocol.setStyle(Protocol.ID_NAV_CARD, "round_radius", "22"));
        } else {
            f.add(Protocol.setBgColor(Protocol.ID_NAV_CARD, p.cardBg));
            f.add(Protocol.setBorderColor(Protocol.ID_NAV_CARD, p.cardBorder));
        }
        f.add(Protocol.setColor(Protocol.ID_NAV_TURN, p.turn));
        f.add(Protocol.setColor(Protocol.ID_NAV_ROAD, p.road));
        f.add(Protocol.setColor(Protocol.ID_NAV_REMAIN, p.remain));
        f.add(Protocol.setColor(Protocol.ID_NAV_ETA, p.eta));
        f.add(Protocol.setImage(Protocol.ID_NAV_ICON, iconRes));
        f.add(Protocol.setText(Protocol.ID_NAV_TURN, turn));
        f.add(Protocol.setText(Protocol.ID_NAV_ROAD, road));
        f.add(Protocol.setText(Protocol.ID_NAV_REMAIN, remain));
        f.add(Protocol.setText(Protocol.ID_NAV_ETA, eta));
        f.add(Protocol.setVisible(Protocol.ID_NAV_CARD, true));
        lastIcon = iconRes; lastTurn = turn; lastRoad = road; lastRemain = remain; lastEta = eta;
        lastNavShownAt = nowMs();
        long now = nowMs();
        boolean force = !cardVisible || (now - lastNavForceAt >= 15_000L);
        if (force) {
            lastNavForceAt = now;
            Protocol.fromPrefs(ctx).sendAllForce(f);
        } else {
            Protocol.fromPrefs(ctx).sendAll(f);
        }
    }

    /** Parse Amap Auto 9.x JsonProtocolService AIDL payloads (bypasses Wuling protected-broadcast!). */
    public static void handleAmapJson(Context ctx, String rawJson) {
        if (ctx == null || rawJson == null || rawJson.trim().isEmpty()) return;
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return;
        try {
            JSONObject root = new JSONObject(rawJson);
            int pid = root.optInt("protocolId", root.optInt("KEY_TYPE", -1));
            JSONObject data = null;
            Object dataObj = root.opt("data");
            if (dataObj instanceof JSONObject) {
                data = (JSONObject) dataObj;
            } else if (dataObj instanceof String && ((String) dataObj).trim().startsWith("{")) {
                try { data = new JSONObject(((String) dataObj).trim()); } catch (Throwable ignored) {}
            }
            if (data == null) data = root;

            if (pid == 30400 || pid == 10019) {
                int st = data.optInt("state", data.optInt("EXTRA_STATE", data.optInt("naviState", -1)));
                if (st == 9 || st == 25 || st == 0) {
                    clearSource(ctx, SRC_AMAP, "AIDL navi ended state=" + st);
                }
                return;
            }
            if (pid == 80189) {
                // RspTrafficLightsCountdownInfoModel: Amap 9.5 raw statuses
                // 1=red, 4=green (countdown in redLightCountDownSeconds), -1=yellow/transition.
                List<TrafficLights.DirLight> lights = parseTrafficLightPayload(data);
                if (!lights.isEmpty()) DynInfo.updateTraffic(ctx, lights);
                return;
            }
            if (pid == 30424) {
                applyAmapLanes(data);
                return;
            }
            if (pid == 30435 || pid == 30436) {
                applyAmapTmc(data);
                return;
            }
            if (pid == 80105) {
                applyAmapCamera(data, true);
                return;
            }
            if (pid == 30200 || pid == 30425 || pid == 30426 || pid == 30005) {
                // state/maneuver-vector/overview packets: handled by dedicated fields if present
                applyAmapCamera(data, false);
                applyAmapLanes(data);
                return;
            }
            // Only accept known guide/TBT/traffic protocolIds (or legacy payloads without protocolId)
            boolean allowedPid = (pid == -1 || pid == 10001 || pid == 10029 || pid == 10054
                    || pid == 80001 || pid == 80189 || pid == 80105 || pid == 30424
                    || pid == 30435 || pid == 30436 || (pid >= 30400 && pid <= 30440));
            if (!allowedPid) return;
            String lightsRaw = data.optString("lightsData", data.optString("trafficLightInfos", ""));
            if (!lightsRaw.isEmpty()) {
                List<TrafficLights.DirLight> lights = TrafficLights.parse(lightsRaw);
                if (!lights.isEmpty()) DynInfo.updateTraffic(ctx, lights);
            } else if (data.has("trafficLightInfos") || data.has("lights")) {
                List<TrafficLights.DirLight> lights = parseTrafficLightPayload(data);
                if (!lights.isEmpty()) DynInfo.updateTraffic(ctx, lights);
            }
            applyAmapLanes(data);
            applyAmapCamera(data, false);
            applyAmapTmc(data);
            int limit = data.optInt("limitedSpeed", data.optInt("LIMITED_SPEED", data.optInt("cameraSpeed", 0)));
            int curSpd = data.optInt("curSpeed", data.optInt("CUR_SPEED", -1));
            if (limit > 0 || curSpd > 0) DynInfo.updateSpeed(ctx, limit, curSpd);

            String nextRoad = firstNonEmpty(data, "nextRoadName", "NEXT_ROAD_NAME", "nextRouteName");
            String curRoad = firstNonEmpty(data, "curRoadName", "CUR_ROAD_NAME");
            if (nextRoad.isEmpty() || nextRoad.contains("无名道路") || nextRoad.contains("无名路")) {
                if (!curRoad.isEmpty() && !curRoad.contains("无名道路") && !curRoad.contains("无名路")) {
                    nextRoad = curRoad;
                } else if (nextRoad.isEmpty()) {
                    nextRoad = firstNonEmpty(data, "exitNameInfo", "nextNextRoadName");
                }
            }
            int icon = firstInt(data, -1, "icon", "ICON", "maneuverIcon", "newIcon", "NEW_ICON");
            int segDis = firstInt(data, -1, "segRemainDis", "SEG_REMAIN_DIS", "distanceNextRoad", "nextDis");
            int routeDis = firstInt(data, -1, "routeRemainDis", "ROUTE_REMAIN_DIS", "remainDist");
            int routeTime = firstInt(data, -1, "routeRemainTime", "ROUTE_REMAIN_TIME", "remainTime");
            String etaText = firstNonEmpty(data, "etaText", "ETA_TEXT", "eta");
            if (segDis < 0 && routeDis < 0 && nextRoad.isEmpty() && icon < 0) return;

            long now = nowMs();
            boolean show = acceptSource(SRC_AMAP, now);
            lastStructuredNavAt = now;
            if (!show) return;

            String iconRes = iconName(icon, segDis, nextRoad);
            String turn = segDis >= 0 ? fmtDist(segDis) : "";
            String remain = "";
            if (routeDis >= 0) remain = "剩" + compactDist(routeDis);
            if (routeTime >= 0) remain += (remain.isEmpty() ? "" : "·") + compactDuration(routeTime);
            String eta = formatEta(etaText, routeTime);
            pushNavCard(ctx, iconRes, turn, nextRoad, remain, eta);
            cardVisible = true;
            String logKey = "AMAP_AIDL|" + icon + "|" + segDis + "|" + nextRoad + "|" + remain + "|" + eta;
            if (!logKey.equals(lastLogKey)) {
                lastLogKey = logKey;
                AppLog.log(ctx, "NAV", "高德AIDL icon=" + iconRes + " turn=" + turn + " road=" + nextRoad
                        + " remain=" + remain + " eta=" + eta);
            }
        } catch (Throwable ignored) {}
    }

    private static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            if (!o.has(k) || o.isNull(k)) continue;
            String v = o.optString(k, "").trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
        }
        return "";
    }

    private static int firstInt(JSONObject o, int def, String... keys) {
        for (String k : keys) {
            if (!o.has(k) || o.isNull(k)) continue;
            Object v = o.opt(k);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                try { return Integer.parseInt(((String) v).trim()); } catch (Exception ignored) {}
            }
        }
        return def;
    }

    private static String inferIconFromText(String s) {
        if (s == null) return "NavTurn_Straight";
        String t = s.toLowerCase(Locale.ROOT);
        String[][] words = {
                {"掉头", "NavTurn_Uturn"}, {"调头", "NavTurn_Uturn"},
                {"到达目的地", "NavTurn_Arrive"}, {"目的地在", "NavTurn_Arrive"}, {"终点", "NavTurn_Arrive"},
                {"左前方", "NavTurn_SlightLeft"}, {"左前", "NavTurn_SlightLeft"},
                {"右前方", "NavTurn_SlightRight"}, {"右前", "NavTurn_SlightRight"},
                {"左后方", "NavTurn_Uturn"}, {"左后", "NavTurn_Uturn"},
                {"右后方", "NavTurn_Uturn"}, {"右后", "NavTurn_Uturn"},
                {"靠左", "NavTurn_SlightLeft"}, {"左侧行驶", "NavTurn_SlightLeft"},
                {"靠右", "NavTurn_SlightRight"}, {"右侧行驶", "NavTurn_SlightRight"},
                {"左转", "NavTurn_Left"}, {"向左", "NavTurn_Left"},
                {"右转", "NavTurn_Right"}, {"向右", "NavTurn_Right"},
                {"环岛", "NavTurn_Roundabout"},
                {"直行", "NavTurn_Straight"}, {"继续前行", "NavTurn_Straight"}, {"继续行驶", "NavTurn_Straight"}
        };
        int bestPos = Integer.MAX_VALUE;
        String best = null;
        for (String[] pair : words) {
            int from = 0;
            while (true) {
                int idx = t.indexOf(pair[0], from);
                if (idx < 0) break;
                String pre = idx >= 2 ? t.substring(idx - 2, idx) : t.substring(0, idx);
                if (pre.contains("禁止") || pre.contains("不许")) { from = idx + pair[0].length(); continue; }
                if (idx < bestPos) { bestPos = idx; best = pair[1]; }
                break;
            }
        }
        return best == null ? "NavTurn_Straight" : best;
    }

    /** Disabled: never send wake-up broadcasts or BIND_AUTO_CREATE probes to Amap Auto. */
    public static void probeAmapAuto(Context ctx) {
        // Intentionally passive: listen to broadcasts / psmap / accessibility / notifications only.
    }

    /** Push a sample nav card through the real broadcast parser to verify display & layout. */
    public static void pushTestNav(Context ctx) {
        if (ctx == null) return;
        Intent i = new Intent(AMAP_ACTION);
        i.putExtra("KEY_TYPE", 10001);
        i.putExtra("ICON", 2);
        i.putExtra("SEG_REMAIN_DIS", 200);
        i.putExtra("NEXT_ROAD_NAME", "深南大道");
        i.putExtra("ROUTE_REMAIN_DIS", 1200);
        i.putExtra("ROUTE_REMAIN_TIME", 180);
        handleAmap(ctx, i);
    }

    // ------------------------------------------------------------ lane / camera / TMC parsing
    /** Parse Amap 80189 traffic-light JSON (single object or trafficLightInfos/lights array). */
    private static List<TrafficLights.DirLight> parseTrafficLightPayload(JSONObject data) {
        List<TrafficLights.DirLight> out = new ArrayList<>();
        if (data == null) return out;
        org.json.JSONArray arr = data.optJSONArray("trafficLightInfos");
        if (arr == null) arr = data.optJSONArray("lights");
        if (arr != null) {
            for (int i = 0; i < arr.length() && out.size() < 8; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                addTrafficLightItem(out, o);
            }
            return out;
        }
        addTrafficLightItem(out, data);
        return out;
    }

    private static void addTrafficLightItem(List<TrafficLights.DirLight> out, JSONObject o) {
        int dir = o.optInt("dir", o.optInt("direction", 0));
        if (dir < 0 || dir > 4) dir = 0;
        int rawStatus = o.optInt("trafficLightStatus", o.optInt("status", 0));
        int red = o.optInt("redLightCountDownSeconds", o.optInt("redCountDownSec", 0));
        int green = o.optInt("greenLightLastSecond", o.optInt("greenLastSec", 0));
        int[] dec = TrafficLights.decodeRawStatus(rawStatus, red, green);
        if (dec[0] >= 1 && dec[0] <= 3) {
            out.add(new TrafficLights.DirLight(dir, dec[0], Math.max(0, dec[1])));
        }
    }

    /** psmap NavigationInfo callback code 5: integer lane codes (0..89 / 255). */
    public static void handlePsmapLaneCodes(Context ctx, int[] codes) {
        if (codes == null || codes.length == 0) { clearLanes(); markDirtySafe(); return; }
        if (codes.length > MAX_LANES) return;
        int n = codes.length;
        int[] icons = new int[n];
        int[] types = new int[n];
        int recommended = -1;
        boolean any = false;
        for (int i = 0; i < n; i++) {
            int raw = codes[i];
            int icon = normalizeLaneIcon(raw);
            boolean advised = (raw >= 15 && raw <= 29) || (raw >= 56 && raw <= 62)
                    || (raw >= 30 && raw <= 48) || (raw >= 63 && raw <= 70) || (raw >= 71 && raw <= 83);
            icons[i] = icon;
            types[i] = defaultLaneType(icon);
            if (advised && recommended < 0) recommended = i;
            if (icon != 255) any = true;
        }
        if (!any) { clearLanes(); markDirtySafe(); return; }
        synchronized (NavController.class) {
            laneIcons = icons; laneTypes = types; laneRecommended = recommended;
            laneActive = true; laneAt = nowMs();
        }
        markDirtySafe();
    }

    /** psmap NaviWidgetInfoCallback code 3: LaneModelWrapper JSON. */
    public static void handlePsmapLane(Context ctx, String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) return;
        Map<String, Object> obj = JsonLite.object(rawJson);
        if (obj == null) return;
        Object enabled = JsonLite.opt(obj, "trafficLaneEnabled");
        if (enabled != null && !JsonLite.optBoolean(obj, true, "trafficLaneEnabled")) {
            clearLanes(); markDirtySafe(); return;
        }
        List<Object> back = JsonLite.optArray(obj, "amapBackLane", "backLane");
        List<Object> front = JsonLite.optArray(obj, "amapFrontLane", "frontLane");
        List<Object> types = JsonLite.optArray(obj, "frontLaneType");
        List<Object> primary = back != null ? back : front;
        if (primary == null) return;
        int size = primary.size();
        if (size <= 0 || size > MAX_LANES) return;
        if (front != null && front.size() != size) return;
        int[] icons = new int[size];
        int[] outTypes = new int[size];
        int recommended = -1;
        boolean any = false;
        for (int i = 0; i < size; i++) {
            int rawIcon = JsonLite.toInt(primary.get(i), 255);
            if (rawIcon < 0 || (rawIcon > 89 && rawIcon != 255)) return;
            // psmap LaneModelWrapper amapBackLane is already in the 0..25 normalized icon space
            // (e.g. 21=straight, 22=u-turn, 23=right, 24=straight+right, 25=left); only normalize >25.
            int icon = (rawIcon > 25 && rawIcon != 255) ? normalizeLaneIcon(rawIcon) : rawIcon;
            int rawF = front != null ? JsonLite.toInt(front.get(i), 255) : 255;
            if (rawF < 0 || (rawF > 89 && rawF != 255)) return;
            boolean advised = rawF != 255 && rawF != 15 && rawF != 22;
            // Always derive arrow direction from the normalized icon; `frontLaneType` is a lane
            // attribute (e.g. 1 = normal lane, bus, tidal), NOT a direction enum.
            int type = defaultLaneType(icon);
            icons[i] = icon;
            outTypes[i] = type;
            if (advised && recommended < 0) recommended = i;
            if (icon != 255) any = true;
        }
        if (!any) { clearLanes(); markDirtySafe(); return; }
        synchronized (NavController.class) {
            laneIcons = icons; laneTypes = outTypes; laneRecommended = recommended;
            laneActive = true; laneAt = nowMs();
        }
        markDirtySafe();
    }

    static void applyAmapLanes(JSONObject data) {
        if (data != null) applyAmapLanes(data.toString());
    }

    /** Amap 30424 / guide lane payload (JSON string, host-testable). */
    static void applyAmapLanes(String rawJson) {
        Map<String, Object> data = JsonLite.object(rawJson);
        if (data == null) return;
        List<Object> arr = JsonLite.optArray(data, "trafficLaneInfos", "laneInfos", "lanes");
        boolean enabled = true;
        if (JsonLite.has(data, "trafficLaneEnabled", "enabled", "drive_way_enabled")) {
            enabled = JsonLite.optBoolean(data, true, "trafficLaneEnabled", "enabled", "drive_way_enabled");
        }
        if (!enabled) { clearLanes(); markDirtySafe(); return; }
        if (arr == null) return;
        if (arr.isEmpty()) { clearLanes(); markDirtySafe(); return; }
        int n = Math.min(arr.size(), MAX_LANES);
        int[] icons = new int[n];
        int[] types = new int[n];
        int recommended = -1;
        boolean any = false;
        for (int i = 0; i < n; i++) {
            Map<String, Object> o = JsonLite.asObject(arr.get(i));
            if (o == null) { icons[i] = 255; continue; }
            int raw = JsonLite.optInt(o, 255, "trafficLaneIcon", "laneIcon", "trafficLaneBackIcon", "icon", "backIcon", "frontIcon");
            int icon = normalizeLaneIcon(raw);
            boolean explicit = JsonLite.has(o, "trafficLaneAdvised", "advised", "isAdvised", "recommend");
            boolean advised = explicit
                    ? JsonLite.optBoolean(o, false, "trafficLaneAdvised", "advised", "isAdvised", "recommend")
                    : ((raw >= 15 && raw <= 29) || (raw >= 30 && raw <= 48) || (raw >= 56 && raw <= 62) || (raw >= 63 && raw <= 70) || (raw >= 71 && raw <= 83));
            // Always derive arrow shape from the normalized icon (trafficLaneType is lane attribute, not direction).
            int type = defaultLaneType(icon);
            icons[i] = icon;
            types[i] = type;
            if (advised && recommended < 0) recommended = i;
            if (icon != 255) any = true;
        }
        if (!any) { clearLanes(); markDirtySafe(); return; }
        synchronized (NavController.class) {
            laneIcons = icons; laneTypes = types; laneRecommended = recommended;
            laneActive = true; laneAt = nowMs();
        }
        markDirtySafe();
    }

    /** Simplified 0..89 Amap lane-icon normalisation (matches the Amap 9.5 icon table). */
    static int normalizeLaneIcon(int raw) {
        if (raw < 0) return 255;
        if (raw <= 14) return raw;
        if (raw <= 29) return raw - 15;
        if (raw <= 48) {
            switch (raw) {
                case 30: case 31: return 2;
                case 32: case 33: return 4;
                case 34: case 35: return 6;
                case 36: case 37: case 38: return 7;
                case 39: case 40: return 9;
                case 41: case 42: return 10;
                case 43: case 44: return 11;
                case 45: case 46: return 12;
                default: return 14;
            }
        }
        if (raw <= 53) return raw - 33;
        if (raw == 54 || raw == 61) return 21;
        if (raw == 55 || raw == 62) return 23;
        if (raw <= 60) return raw - 40;
        if (raw <= 70) {
            switch (raw) {
                case 63: return 0;
                case 64: return 1;
                case 65: return 3;
                case 66: return 5;
                case 67: return 8;
                case 68: return 13;
                case 69: return 21;
                default: return 23;
            }
        }
        if (raw <= 83) {
            if (raw <= 73) return 16;
            if (raw <= 75) return 17;
            if (raw <= 78) return 18;
            if (raw <= 81) return 19;
            return 20;
        }
        if (raw == 85) return 25;
        if (raw == 88) return 24;
        if (raw == 89) return 22;
        if (raw == 84 || raw == 86 || raw == 87) return 255;
        return raw;
    }

    static int defaultLaneType(int icon) {
        return CommonWidgetDrawers.laneTypeForIcon(icon);
    }

    static void applyAmapCamera(JSONObject data, boolean dedicated) {
        if (data != null) applyAmapCamera(data.toString(), dedicated);
    }

    /** Amap 80105 / guide cameraInfo: speed camera & interval-speed remaining distance. */
    static void applyAmapCamera(String rawJson, boolean dedicated) {
        Map<String, Object> data = JsonLite.object(rawJson);
        if (data == null) return;
        Map<String, Object> nested = JsonLite.optObject(data, "cameraInfo", "camera");
        Map<String, Object> src = nested != null ? nested : data;
        boolean hasAny = JsonLite.has(src, "cameraType", "cameraDist", "cameraDistance",
                "intervalDistance", "intervalDis", "cameraShow", "isCameraShow", "cameraActive");
        if (!hasAny && !dedicated) return;
        int type = JsonLite.optInt(src, -1, "cameraType", "type");
        int dist = JsonLite.optInt(src, -1, "cameraDist", "cameraDistance", "distance", "dist");
        int limit = JsonLite.optInt(src, 0, "cameraSpeed", "limitSpeed", "speed");
        int interval = JsonLite.optInt(src, 0, "intervalDistance", "intervalDis", "intervalCameraDis");
        boolean hidden = false;
        if (JsonLite.has(src, "cameraShow", "isCameraShow", "cameraActive", "active")) {
            hidden = !JsonLite.optBoolean(src, true, "cameraShow", "isCameraShow", "cameraActive", "active");
        }
        if (hidden) { clearCamera(); markDirtySafe(); return; }
        boolean intervalMode = interval > 0 || (type >= 7 && type <= 9);
        boolean active = dedicated ? (intervalMode || dist > 0 || type >= 0) : (intervalMode || dist > 0);
        if (!active) { clearCamera(); markDirtySafe(); return; }
        // intervalDistance is the total interval length; remaining distance prefers cameraDist.
        int remain = dist > 0 ? dist : 0;
        String name = JsonLite.optString(src, "", "breakRuleSubTypeName", "cameraSubTypeName", "cameraName",
                "cameraTypeName", "breakRuleName");
        StringBuilder sb = new StringBuilder();
        if (intervalMode) {
            sb.append("区间测速");
            if (remain > 0) sb.append(" 剩").append(fmtDist(remain));
        } else {
            if (name.isEmpty()) name = (type == 1 ? "闯红灯拍照" : "测速拍照");
            sb.append(name);
            if (dist >= 0) sb.append(" ").append(fmtDist(dist));
        }
        if (limit > 0) sb.append(" 限速").append(limit);
        synchronized (NavController.class) {
            cameraActive = true;
            cameraText = sb.toString();
            cameraLimit = Math.max(0, limit);
            cameraAt = nowMs();
        }
        markDirtySafe();
    }

    static void applyAmapTmc(JSONObject data) {
        if (data != null) applyAmapTmc(data.toString());
    }

    /** Amap 30435/30436 TMC segmented traffic. */
    static void applyAmapTmc(String rawJson) {
        Map<String, Object> data = JsonLite.object(rawJson);
        if (data == null) return;
        List<Object> arr = JsonLite.optArray(data, "tmcInfoList", "tmcInfo", "items", "segments", "lightBarItems");
        boolean enabled = true;
        if (JsonLite.has(data, "tmcEnabled", "enabled")) {
            enabled = JsonLite.optBoolean(data, true, "tmcEnabled", "enabled");
        }
        if (!enabled) { clearTmc(); markDirtySafe(); return; }
        if (arr == null) return;
        if (arr.isEmpty()) { clearTmc(); markDirtySafe(); return; }
        int cap = Math.min(arr.size(), 16);
        int[] status = new int[cap];
        double[] weight = new double[cap];
        double sum = 0;
        int m = 0;
        for (int i = 0; i < cap; i++) {
            Map<String, Object> o = JsonLite.asObject(arr.get(i));
            if (o == null) continue;
            int st = JsonLite.optInt(o, -1, "status", "tmcStatus");
            if (st < 0 || st > 5) continue;
            int dist = JsonLite.optInt(o, 0, "length", "distance", "tmcDistance");
            double pct = JsonLite.toDouble(JsonLite.opt(o, "percent"), 0);
            double w = pct > 0 ? pct : dist;
            if (w <= 0) continue;
            status[m] = st;
            weight[m] = w;
            sum += w;
            m++;
        }
        if (m == 0) { clearTmc(); markDirtySafe(); return; }
        int[] outSt = new int[m];
        float[] outFr = new float[m];
        for (int i = 0; i < m; i++) {
            outSt[i] = status[i];
            outFr[i] = (float) (weight[i] / sum);
        }
        synchronized (NavController.class) {
            tmcStatus = outSt;
            tmcFrac = outFr;
            tmcActive = true;
            tmcAt = nowMs();
        }
        markDirtySafe();
    }

    /** psmap NavigationInfo callback code 13: traffic JSON + remaining distance. */
    public static void handlePsmapTraffic(Context ctx, String rawJson, long remaining) {
        if (rawJson == null || rawJson.trim().isEmpty()) return;
        Map<String, Object> obj = JsonLite.object(rawJson);
        if (obj != null && JsonLite.has(obj, "tmcEnabled", "enabled")) applyAmapTmc(rawJson);
        else applyAmapTmc("{\"tmcInfoList\":" + rawJson + "}");
    }

    private static int optIntFlex(JSONObject o, int def, String... keys) {
        for (String k : keys) {
            if (!o.has(k) || o.isNull(k)) continue;
            Object v = o.opt(k);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                try { return Integer.parseInt(((String) v).trim()); } catch (Exception ignored) {}
            }
        }
        return def;
    }

    /** psmap start-navigation callback: make the nav card visible before the first TBT update. */
    public static synchronized void handlePsmapStart(Context ctx) {
        long now = nowMs();
        if (acceptSource(SRC_PSMAP, now)) {
            lastAnyNavAt = now;
            cardVisible = true;
            markDirtySafe();
            AppLog.log(ctx, "NAV", "psmap 开始导航");
        }
    }

    private static void markDirtySafe() {
        try { Cpv5Transport.get().markDirty(); } catch (Throwable ignored) {}
    }

    /** Multi-line navigation diagnostics for the in-app "导航诊断" dialog. */
    public static String diagnostics(Context ctx) {
        long now = nowMs();
        StringBuilder sb = new StringBuilder();
        sb.append("导航卡: ").append(cardVisible ? "显示" : "隐藏")
          .append(" · ").append(sourceSummary()).append('\n');
        sb.append("车道/电子眼/路况: ").append(isLaneActive() ? ("车道" + laneIcons.length + "条" + (laneRecommended >= 0 ? " 推荐" + (laneRecommended + 1) : "")) : "无车道")
          .append(" · ").append(cameraActive ? cameraText : "无电子眼")
          .append(" · ").append(isTmcActive() ? ("路况" + tmcStatus.length + "段") : "无路况").append('\n');
        synchronized (NavController.class) {
            if (SOURCE_AT.isEmpty()) sb.append("各源最近更新: (无)\n");
            for (Map.Entry<String, Long> e : SOURCE_AT.entrySet()) {
                sb.append("  - ").append(sourceName(e.getKey()))
                  .append(": ").append((now - e.getValue()) / 1000L).append(" 秒前\n");
            }
        }
        sb.append("最近广播: ").append(lastRawLog.isEmpty() ? "(无)" : lastRawLog).append('\n');
        sb.append("最近通知: ").append(lastNotification.isEmpty() ? "(无)" : lastNotification).append('\n');
        sb.append("最近解析: ").append(lastLogKey.isEmpty() ? "(无)" : lastLogKey).append('\n');
        sb.append("psmap AIDL: ").append(PsmapAidlBridge.statusLine()).append('\n');
        sb.append("高德 AIDL: ").append(AmapJsonAidlBridge.get().statusLine()).append('\n');
        sb.append("提示: 内置地图→psmap AIDL；高德车机版→JsonProtocol AIDL（ROM 拦截其广播，仅被动绑定不拉起高德）\n");
        sb.append("无障碍: ").append(NavAccessibilityService.statusLine()).append('\n');
        sb.append("通知监听: ").append(NavNotificationService.isListenerConnected() ? "已连接" : "未连接").append('\n');
        ReverseChannel rev = ReverseChannel.get();
        sb.append("反向通道: ").append(rev.isActive() ? "在线" : "离线")
          .append(" · 仪表固件: ").append(rev.firmwareVersionLabel())
          .append(rev.supportsGeometryFix() ? " (支持拖动/自动排版)" : " (旧固件: 字号自动限幅, 请升级内置 v" + AppConfig.BUNDLED_FW_VERSION + ")")
          .append('\n');
        return sb.toString();
    }

    public static void checkTimeout(Context ctx) {
        long now = nowMs();
        synchronized (NavController.class) {
            List<String> stale = new ArrayList<>();
            for (Map.Entry<String, Long> e : SOURCE_AT.entrySet()) {
                if (now - e.getValue() > NAV_TIMEOUT_MS) stale.add(e.getKey());
            }
            for (String k : stale) SOURCE_AT.remove(k);
            if (!displayedSource.isEmpty() && !SOURCE_AT.containsKey(displayedSource)) displayedSource = "";
        }
        if (cardVisible && now - lastAnyNavAt > NAV_TIMEOUT_MS) {
            AppLog.log(ctx, "NAV", "导航超时无更新，自动隐藏导航卡");
            hideCard(ctx);
        }
        boolean dirty = false;
        synchronized (NavController.class) {
            if (laneAt > 0 && now - laneAt > LANE_TTL_MS) { clearLanes(); dirty = true; }
            if (cameraAt > 0 && now - cameraAt > CAMERA_TTL_MS) { clearCamera(); dirty = true; }
            if (tmcAt > 0 && now - tmcAt > TMC_TTL_MS) { clearTmc(); dirty = true; }
        }
        if (dirty) { try { Cpv5Transport.get().markDirty(); } catch (Throwable ignored) {} }
    }

    public static synchronized void hideCard(Context ctx) {
        cardVisible = false;
        displayedSource = "";
        lastNotification = "";
        lastLogKey = "";
        lastIcon = "NavTurn_Straight"; lastTurn = ""; lastRoad = ""; lastRemain = ""; lastEta = "";
        lastNavShownAt = 0;
        clearLanes();
        clearCamera();
        clearTmc();
        Protocol.fromPrefs(ctx).send(Protocol.setVisible(Protocol.ID_NAV_CARD, false));
        try { Cpv5Transport.get().markDirty(); } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------ lane / camera / TMC helpers
    static synchronized void clearLanes() {
        laneActive = false; laneRecommended = -1; laneIcons = new int[0]; laneTypes = new int[0]; laneAt = 0;
    }
    static synchronized void clearCamera() {
        cameraActive = false; cameraText = ""; cameraLimit = 0; cameraAt = 0;
    }
    static synchronized void clearTmc() {
        tmcActive = false; tmcStatus = new int[0]; tmcFrac = new float[0]; tmcAt = 0;
    }

    public static String iconName(int icon, int segDis, String road) {
        if (icon >= 11121 && icon <= 11130) return "NavTurn_Uturn";
        if (icon >= 11171 && icon <= 11180) return "NavTurn_Straight";
        switch (icon) {
            case 2: return "NavTurn_Left";
            case 3: return "NavTurn_Right";
            case 4: return "NavTurn_SlightLeft";
            case 5: return "NavTurn_SlightRight";
            case 6:
            case 7: return "NavTurn_Uturn";
            case 8: return "NavTurn_SlightRight";
            case 9: return "NavTurn_Straight";
            case 10: return "NavTurn_Uturn";
            case 11:
            case 12:
            case 15: return "NavTurn_Arrive";
            case 13:
            case 14:
            case 16: return "NavTurn_Roundabout";
            case 21:
            case 22:
            case 24: return "NavTurn_Uturn";
            default: return icon < 0 ? inferIconFromText(road) : "NavTurn_Straight";
        }
    }

    public static String fmtDist(int meters) {
        if (meters < 1000) return Math.max(0, meters) + "米";
        double km = meters / 1000.0;
        if (Math.abs(km - Math.rint(km)) < 0.05) return Math.round(km) + "公里";
        return String.format(Locale.US, "%.1f公里", km);
    }

    public static String compactDist(int meters) {
        if (meters < 1000) return Math.max(0, meters) + "米";
        double km = meters / 1000.0;
        if (Math.abs(km - Math.rint(km)) < 0.05) return Math.round(km) + "公里";
        return String.format(Locale.US, "%.1fkm", km);
    }

    public static String compactDuration(int seconds) {
        if (seconds < 60) return Math.max(1, seconds) + "秒";
        int min = Math.round(seconds / 60.0f);
        if (min < 60) return min + "分";
        return (min / 60) + "h" + (min % 60) + "分";
    }

    public static String fmtDuration(int seconds) {
        if (seconds < 60) return Math.max(1, seconds) + "秒";
        int min = Math.round(seconds / 60.0f);
        if (min < 60) return min + "分钟";
        return (min / 60) + "小时" + (min % 60) + "分钟";
    }
}
