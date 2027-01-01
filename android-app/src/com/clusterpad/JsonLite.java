package com.clusterpad;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tiny dependency-free JSON reader used by the navigation lane/camera/TMC payloads.
 * Pure Java so the exact same parser runs on Android and in the host JVM test harness
 * (where android.jar's org.json classes are stubs).
 */
public final class JsonLite {
    private final String src;
    private int pos;

    private JsonLite(String src) {
        this.src = src == null ? "" : src;
    }

    public static Object parse(String text) {
        try {
            JsonLite p = new JsonLite(text);
            p.ws();
            Object v = p.value();
            return v;
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(String text) {
        Object o = parse(text);
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    public static Map<String, Object> asObject(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    public static List<Object> asArray(Object o) {
        return o instanceof List ? (List<Object>) o : null;
    }

    public static Map<String, Object> optObject(Map<String, Object> o, String... keys) {
        if (o == null) return null;
        for (String k : keys) {
            Object v = o.get(k);
            if (v instanceof Map) return asObject(v);
        }
        return null;
    }

    public static List<Object> optArray(Map<String, Object> o, String... keys) {
        if (o == null) return null;
        for (String k : keys) {
            Object v = o.get(k);
            if (v instanceof List) return asArray(v);
        }
        return null;
    }

    public static Object opt(Map<String, Object> o, String... keys) {
        if (o == null) return null;
        for (String k : keys) if (o.containsKey(k)) {
            Object v = o.get(k);
            if (v != null) return v;
        }
        return null;
    }

    public static boolean has(Map<String, Object> o, String... keys) {
        if (o == null) return false;
        for (String k : keys) if (o.containsKey(k) && o.get(k) != null) return true;
        return false;
    }

    public static int optInt(Map<String, Object> o, int def, String... keys) {
        Object v = opt(o, keys);
        return toInt(v, def);
    }

    public static int toInt(Object v, int def) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); } catch (Exception ignored) {}
            try { return (int) Double.parseDouble(((String) v).trim()); } catch (Exception ignored) {}
        }
        return def;
    }

    public static double toDouble(Object v, double def) {
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try { return Double.parseDouble(((String) v).trim()); } catch (Exception ignored) {}
        }
        return def;
    }

    public static String optString(Map<String, Object> o, String def, String... keys) {
        Object v = opt(o, keys);
        if (v == null) return def;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? def : s;
    }

    public static boolean optBoolean(Map<String, Object> o, boolean def, String... keys) {
        Object v = opt(o, keys);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).trim().toLowerCase();
            if ("true".equals(s) || "1".equals(s)) return true;
            if ("false".equals(s) || "0".equals(s)) return false;
        }
        return def;
    }

    public static List<Object> optIntList(Map<String, Object> o, String... keys) {
        return optArray(o, keys);
    }

    private void ws() {
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\uFEFF') pos++;
            else break;
        }
    }

    private Object value() {
        ws();
        if (pos >= src.length()) return null;
        char c = src.charAt(pos);
        if (c == '{') return obj();
        if (c == '[') return arr();
        if (c == '"') return str();
        if (c == 't') { if (src.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; } }
        if (c == 'f') { if (src.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; } }
        if (c == 'n') { if (src.startsWith("null", pos)) { pos += 4; return null; } }
        return num();
    }

    private Map<String, Object> obj() {
        Map<String, Object> map = new LinkedHashMap<>();
        pos++; // {
        ws();
        if (pos < src.length() && src.charAt(pos) == '}') { pos++; return map; }
        while (pos < src.length()) {
            ws();
            if (pos >= src.length() || src.charAt(pos) != '"') break;
            String key = str();
            ws();
            if (pos >= src.length() || src.charAt(pos) != ':') break;
            pos++;
            Object val = value();
            map.put(key, val);
            ws();
            if (pos < src.length() && src.charAt(pos) == ',') { pos++; continue; }
            if (pos < src.length() && src.charAt(pos) == '}') { pos++; break; }
            break;
        }
        return map;
    }

    private List<Object> arr() {
        List<Object> list = new ArrayList<>();
        pos++; // [
        ws();
        if (pos < src.length() && src.charAt(pos) == ']') { pos++; return list; }
        while (pos < src.length()) {
            list.add(value());
            ws();
            if (pos < src.length() && src.charAt(pos) == ',') { pos++; continue; }
            if (pos < src.length() && src.charAt(pos) == ']') { pos++; break; }
            break;
        }
        return list;
    }

    private String str() {
        StringBuilder sb = new StringBuilder();
        pos++; // opening quote
        while (pos < src.length()) {
            char c = src.charAt(pos++);
            if (c == '"') break;
            if (c == '\\' && pos < src.length()) {
                char e = src.charAt(pos++);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (pos + 4 <= src.length()) {
                            try {
                                sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                                pos += 4;
                            } catch (Exception ignored) {}
                        }
                        break;
                    default: sb.append(e); break;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private Number num() {
        int start = pos;
        boolean frac = false;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if ((c >= '0' && c <= '9') || c == '-' || c == '+') { pos++; continue; }
            if (c == '.' || c == 'e' || c == 'E') { frac = true; pos++; continue; }
            break;
        }
        String t = src.substring(start, pos);
        try {
            if (!frac) return Long.parseLong(t);
            return Double.parseDouble(t);
        } catch (Exception ignored) {
            try { return Double.parseDouble(t); } catch (Exception e) { return 0; }
        }
    }
}
