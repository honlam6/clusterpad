package com.clusterpad;

import android.content.Context;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Read-only Android Automotive CarPropertyManager probe.
 * Discovers available VHAL property IDs and sample values purely via reflection
 * (never writes any property and never queries third-party apps).
 */
public final class VhalProbe {
    private VhalProbe() {}

    public static String runReadOnlyProbe(Context ctx) {
        if (ctx == null) return "VHAL 探测失败: Context 为空";
        StringBuilder sb = new StringBuilder();
        Object car = null;
        try {
            Class<?> carCls = Class.forName("android.car.Car");
            Method createCar = carCls.getMethod("createCar", Context.class);
            car = createCar.invoke(null, ctx.getApplicationContext());
            if (car == null) {
                return "VHAL 不可用: Car.createCar 返回 null";
            }
            try {
                Method connect = carCls.getMethod("connect");
                connect.invoke(car);
            } catch (Throwable ignored) {}
            Method getMgr = carCls.getMethod("getCarManager", String.class);
            Object mgr = getMgr.invoke(car, "property");
            if (mgr == null) {
                return "VHAL 不可用: getCarManager(\"property\") 返回 null";
            }
            Method getList = mgr.getClass().getMethod("getPropertyList");
            Object listObj = getList.invoke(mgr);
            if (!(listObj instanceof List)) {
                return "VHAL 不可用: getPropertyList 返回空";
            }
            List<?> props = (List<?>) listObj;
            Method getProp = null;
            for (Method m : mgr.getClass().getMethods()) {
                if ("getProperty".equals(m.getName()) && m.getParameterTypes().length == 2) {
                    getProp = m;
                    break;
                }
            }
            int limit = Math.min(props.size(), 80);
            sb.append("发现 ").append(props.size()).append(" 个只读属性 (采样前 ").append(limit).append(" 个):");
            int okCnt = 0;
            for (int i = 0; i < limit; i++) {
                Object cfg = props.get(i);
                if (cfg == null) continue;
                int pid = invokeInt(cfg, "getPropertyId", -1);
                int access = invokeInt(cfg, "getAccess", -1);
                int[] areas = null;
                try {
                    Object ar = cfg.getClass().getMethod("getAreaIds").invoke(cfg);
                    if (ar instanceof int[]) areas = (int[]) ar;
                } catch (Throwable ignored) {}
                int area = (areas != null && areas.length > 0) ? areas[0] : 0;
                String valStr = "N/A";
                if (getProp != null && pid != -1 && (access == 1 || access == 3)) {
                    try {
                        Object cv = getProp.invoke(mgr, pid, area);
                        if (cv != null) {
                            Object v = cv.getClass().getMethod("getValue").invoke(cv);
                            valStr = String.valueOf(v);
                            if (valStr.length() > 40) valStr = valStr.substring(0, 40) + "…";
                            okCnt++;
                        }
                    } catch (Throwable te) {
                        valStr = "ERR(" + te.getClass().getSimpleName() + ")";
                    }
                }
                sb.append("\n  id=0x").append(Integer.toHexString(pid))
                        .append(" access=").append(access)
                        .append(" area=").append(area)
                        .append(" val=").append(valStr);
            }
            sb.append("\n采样成功: ").append(okCnt).append("/").append(limit);
        } catch (Throwable t) {
            sb.append("VHAL 只读探测受限: ").append(t.getClass().getSimpleName())
                    .append(": ").append(t.getMessage());
        } finally {
            if (car != null) {
                try {
                    car.getClass().getMethod("disconnect").invoke(car);
                } catch (Throwable ignored) {}
            }
        }
        String out = sb.toString();
        AppLog.log(ctx, "VHAL_PROBE", out);
        return out;
    }

    private static int invokeInt(Object obj, String name, int def) {
        try {
            Object r = obj.getClass().getMethod(name).invoke(obj);
            return (r instanceof Integer) ? (Integer) r : def;
        } catch (Throwable ignored) {
            return def;
        }
    }
}
