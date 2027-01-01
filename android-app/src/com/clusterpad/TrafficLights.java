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
    private static final String[] KEYS_STATE = {"trafficLightStatus", "status", "state", "lightStatus", "lightState", "color", "lightColor"};
    private static final String[] KEYS_COUNT = {"redLightCountDownSeconds", "redCountDownSec", "redLightCountDown",
            "countdown", "countDown", "remainTime", "remainingTime", "seconds", "duration", "waitTime", "time"};
    private static final String[] KEYS_GREEN = {"greenLightLastSecond", "greenLastSec", "greenLightCountDown"};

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
            String rawState = extract(obj, KEYS_STATE);
            int rawCount = toInt(extract(obj, KEYS_COUNT), -1);
            int rawGreen = toInt(extract(obj, KEYS_GREEN), -1);
            boolean modern = obj.contains("\"trafficLightStatus\"") || obj.contains("\"redLightCountDownSeconds\"")
                    || obj.contains("\"greenLightLastSecond\"") || obj.contains("\"redCountDownSec\"");
            int[] decoded = decode(rawState, rawCount, rawGreen, modern);
            int state = decoded[0];
            int count = decoded[1];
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

    /**
     * Canonical Amap 9.5 light status decoding (verified from real-car captures):
     * 1=red (redLightCountDownSeconds), 4=green (countdown in redLightCountDownSeconds;
     * greenLightLastSecond is a constant tail value 1..3), -1/2/3/5/6=yellow family,
     * 0 with positive seconds=yellow, 0 with zeros=off. Returns {canonical 0..3, seconds}.
     */
    public static int[] decodeRawStatus(int rawStatus, int rawRed, int rawGreen) {
        int r = Math.max(0, rawRed), g = Math.max(0, rawGreen);
        switch (rawStatus) {
            case 1: return new int[]{1, r};
            case 4:
                if (r <= 0 && g >= 1 && g <= 3) return new int[]{3, 0};
                return new int[]{2, r > 0 ? r : g};
            case -1: case 2: case 3: case 5: case 6: return new int[]{3, 0};
            case 0: return (r > 0 || g > 0) ? new int[]{3, 0} : new int[]{0, 0};
            default:
                if (r > 0 && g <= 0) return new int[]{1, r};
                if (g > 0 && r <= 0) return new int[]{2, g};
                return new int[]{0, 0};
        }
    }

    private static int[] decode(String rawState, int rawCount, int rawGreen, boolean modern) {
        if (rawState == null || rawState.isEmpty()) return new int[]{0, -1};
        String s = rawState.toLowerCase();
        boolean numeric = s.matches("-?\\d+");
        if (numeric) {
            int raw = toInt(s, 0);
            if (modern) {
                // Amap 9.5 enum: 1=red, 4=green (countdown in red field), -1/2/3/5/6=yellow.
                return decodeRawStatus(raw, Math.max(0, rawCount), Math.max(0, rawGreen));
            }
            // Legacy broadcast payloads: 1=red, 2=green, 3=yellow.
            if (raw == 1) return new int[]{1, Math.max(0, rawCount)};
            if (raw == 2) return new int[]{2, Math.max(0, rawCount)};
            if (raw == 3) return new int[]{3, 0};
            return decodeRawStatus(raw, Math.max(0, rawCount), Math.max(0, rawGreen));
        }
        int st = normState(rawState);
        if (st == 0) return new int[]{0, -1};
        return new int[]{st, Math.max(0, rawCount)};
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
