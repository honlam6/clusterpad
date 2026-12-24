package com.clusterpad;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Traffic-light countdown parsing from navigation broadcasts (KEY_TYPE 60073 and
 * the lightsData field embedded in guide frames). The payload is one or more
 * embedded JSON objects with per-direction light state + countdown.
 */
public final class TrafficLights {
    private TrafficLights() {}

    /** 0=other, 1=straight, 2=left, 3=right, 4=uturn */
    public static final class DirLight {
        public final int dir, state, countdownS;

        public DirLight(int dir, int state, int countdownS) {
            this.dir = dir; this.state = state; this.countdownS = countdownS;
        }
    }

    private static final String[] DIR_TEXT = {"其他", "直行", "左转", "右转", "掉头"};
    private static final String[] STATE_TEXT = {"", "红灯", "绿灯", "黄灯"};

    private static final String[] KEYS_DIR = {"dir", "direction", "turnType", "laneType", "type"};
    private static final String[] KEYS_STATE = {"status", "state", "lightStatus", "lightState", "color", "lightColor"};
    private static final String[] KEYS_COUNT = {"countdown", "countDown", "remainTime", "remainingTime",
            "seconds", "duration", "waitTime", "time"};

    public static List<DirLight> parse(String text) {
        List<DirLight> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;
        int i = 0;
        LinkedHashSet<Integer> seen = new LinkedHashSet<>();
        while (i < text.length()) {
            int start = text.indexOf('{', i);
            if (start < 0) break;
            // take the first balanced top-level object; restart after it when nested
            int depth = 0, end = -1;
            for (int j = start; j < text.length(); j++) {
                char c = text.charAt(j);
                if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) { end = j; break; }
                }
            }
            if (end < 0) break;
            String obj = text.substring(start, end + 1);
            if (obj.indexOf('{', 1) >= 0) {
                i = start + 1; // nested: skip this brace, rescan inner objects
                continue;
            }
            i = end + 1;
            int dir = normDir(extract(obj, KEYS_DIR));
            int state = normState(extract(obj, KEYS_STATE));
            int count = toInt(extract(obj, KEYS_COUNT), -1);
            if (state >= 1 && state <= 3 && count >= 0 && seen.add(dir)) {
                out.add(new DirLight(dir, state, count));
                if (out.size() >= 6) break;
            }
        }
        return out;
    }

    public static String dirText(int dir) {
        return dir >= 0 && dir < DIR_TEXT.length ? DIR_TEXT[dir] : DIR_TEXT[0];
    }

    public static String stateText(int state) {
        return state >= 0 && state < STATE_TEXT.length ? STATE_TEXT[state] : "";
    }

    /** Compact one-line rendering, e.g. "直行 绿 45s · 左转 红 23s". */
    public static String format(List<DirLight> lights) {
        if (lights == null || lights.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (DirLight l : lights) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(dirText(l.dir)).append(' ')
              .append(stateText(l.state)).append(' ').append(l.countdownS).append('s');
        }
        return sb.toString();
    }

    private static int normDir(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        String s = raw.toLowerCase();
        if (s.contains("直") || "straight".equals(s)) return 1;
        if (s.contains("左") || "left".equals(s)) return 2;
        if (s.contains("右") || "right".equals(s)) return 3;
        if (s.contains("掉头") || s.contains("调头") || "uturn".equals(s) || "u_turn".equals(s)) return 4;
        Integer n = toInt(s, 0);
        return (n >= 1 && n <= 4) ? n : 0;
    }

    private static int normState(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        String s = raw.toLowerCase();
        if (s.contains("红") || "red".equals(s) || "1".equals(s)) return 1;
        if (s.contains("绿") || "green".equals(s) || "2".equals(s)) return 2;
        if (s.contains("黄") || "yellow".equals(s) || "3".equals(s)) return 3;
        return 0;
    }

    /** First key present as a quoted string or bare number inside the JSON object text. */
    private static String extract(String obj, String[] keys) {
        for (String k : keys) {
            Matcher m = Pattern.compile("\"" + k + "\"\\s*:\\s*\"([^\"]*)\"").matcher(obj);
            if (m.find()) return m.group(1);
            m = Pattern.compile("\"" + k + "\"\\s*:\\s*(-?\\d+)").matcher(obj);
            if (m.find()) return m.group(1);
        }
        return "";
    }

    private static int toInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }
}
