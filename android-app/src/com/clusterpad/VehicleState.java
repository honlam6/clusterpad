package com.clusterpad;

import android.content.Context;
import android.os.Handler;

import java.lang.reflect.Method;

/**
 * Best-effort reflection check of gear + vehicle speed through the head unit's
 * android.car service. If the app lacks permission we return UNKNOWN and the UI
 * falls back to an explicit 5-second P-gear confirmation.
 */
public class VehicleState {
    public enum State { SAFE, UNSAFE, UNKNOWN }
    public static class Result {
        public final State state;
        public final String message;
        Result(State s, String m) { state = s; message = m; }
    }

    private static final int PROP_SPEED = 0x11600207;      // PERF_VEHICLE_SPEED (m/s)
    private static final int PROP_GEAR = 0x11400400;       // GEAR (bit flags: PARK=0x4)
    private static final int GEAR_PARK = 0x0004;

    private static Object callGetProperty(Object pm, int propId) throws Exception {
        Method m = pm.getClass().getMethod("getProperty", int.class, int.class);
        Object pv = m.invoke(pm, propId, 0);
        if (pv == null) throw new IllegalStateException("null property " + propId);
        try {
            Method gv = pv.getClass().getMethod("getValue");
            return gv.invoke(pv);
        } catch (NoSuchMethodException e) {
            return pv.getClass().getField("value").get(pv);
        }
    }

    public static Result check(Context ctx) {
        Object car = null;
        Class<?> carCls = null;
        try {
            carCls = Class.forName("android.car.Car");
            try {
                Method create = carCls.getMethod("createCar", Context.class);
                car = create.invoke(null, ctx);
            } catch (NoSuchMethodException e) {
                Method create = carCls.getMethod("createCar", Context.class, Handler.class);
                car = create.invoke(null, ctx, null);
            }
            if (car == null) return new Result(State.UNKNOWN, "无法连接车辆服务，需手动确认");
            Method getMgr = carCls.getMethod("getCarManager", String.class);
            Object pm = null;
            for (String svc : new String[]{"vehicle_property", "android.car.VehiclePropertyService"}) {
                try {
                    pm = getMgr.invoke(car, svc);
                } catch (Throwable ignored) {
                }
                if (pm != null) break;
            }
            if (pm == null) return new Result(State.UNKNOWN, "无车辆属性服务，需手动确认");

            Object gearObj = callGetProperty(pm, PROP_GEAR);
            Object speedObj = callGetProperty(pm, PROP_SPEED);
            int gear = ((Number) gearObj).intValue();
            float speed = ((Number) speedObj).floatValue(); // m/s

            if ((gear & GEAR_PARK) == 0) {
                return new Result(State.UNSAFE, "当前不在 P 档 (gear=" + gear + ")，禁止刷写");
            }
            if (speed > 0.15f) {
                return new Result(State.UNSAFE, String.format(java.util.Locale.US,
                        "车速非零 (%.1f km/h)，禁止刷写", speed * 3.6f));
            }
            return new Result(State.SAFE, "P 档且车速为 0");
        } catch (Throwable t) {
            return new Result(State.UNKNOWN, "无法读取档位/车速，需手动确认");
        } finally {
            if (car != null && carCls != null) {
                try {
                    Method d = carCls.getMethod("disconnect");
                    d.invoke(car);
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
