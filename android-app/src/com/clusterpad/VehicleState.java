package com.clusterpad;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Vehicle safety check via android.car.Car (verified against target ROM android.car.jar):
 *  - Uses Car.createCar(Context, ServiceConnection) + CountDownLatch to wait for async bind
 *  - Queries Car.PROPERTY_SERVICE ("property")
 *  - Checks CURRENT_GEAR (0x21405021, fallback GEAR_SELECTION 0x11400400),
 *    PARKING_BRAKE_ON (0x11200402), and PERF_VEHICLE_SPEED (0x11600207)
 *  - Rejects reverse/negative speeds and NaN; requires handbrake ON for SAFE
 */
public class VehicleState {
    public enum State { SAFE, UNSAFE, UNKNOWN }

    public static class Result {
        public final State state;
        public final String message;
        public Result(State s, String m) { state = s; message = m; }
    }

    public static final int PROP_CURRENT_GEAR = 557862945;     // 0x21405021 (OEM FOTA OTACarManager)
    public static final int PROP_GEAR_SELECTION = 0x11400400;  // VHAL standard fallback
    public static final int PROP_PARKING_BRAKE = 287310850;    // 0x11200402 PARKING_BRAKE_ON
    public static final int PROP_SPEED = 0x11600207;           // PERF_VEHICLE_SPEED (m/s)
    public static final int GEAR_PARK = 0x0004;

    /**
     * Pure-Java safety policy (host-testable, zero Android dependencies).
     * Never returns SAFE unless gear is P, handbrake is ON, AND |speed| <= 0.15 m/s (finite).
     */
    public static Result evaluate(Integer gear, Boolean parkingBrakeOn, Float speedMs) {
        if (speedMs != null) {
            if (Float.isNaN(speedMs) || Float.isInfinite(speedMs)) {
                return new Result(State.UNKNOWN, "车速读数无效(NaN)，需人工确认");
            }
            if (Math.abs(speedMs) > 0.15f) {
                return new Result(State.UNSAFE, String.format(Locale.US,
                        "车速非零 (%.1f km/h)，禁止刷写", Math.abs(speedMs) * 3.6f));
            }
        }
        if (gear != null) {
            boolean isPark = (gear == GEAR_PARK) || ((gear & GEAR_PARK) != 0);
            if (!isPark) {
                return new Result(State.UNSAFE, "当前不在 P 档 (gear=" + gear + ")，禁止刷写");
            }
        }
        if (parkingBrakeOn != null && !parkingBrakeOn) {
            return new Result(State.UNSAFE, "手刹未拉起，请拉紧手刹后再刷写");
        }
        if (gear == null || parkingBrakeOn == null || speedMs == null) {
            StringBuilder miss = new StringBuilder();
            if (gear == null) miss.append("档位");
            if (parkingBrakeOn == null) {
                if (miss.length() > 0) miss.append("/");
                miss.append("手刹");
            }
            if (speedMs == null) {
                if (miss.length() > 0) miss.append("/");
                miss.append("车速");
            }
            return new Result(State.UNKNOWN, "无法读取" + miss + "，需人工确认 P 档+手刹");
        }
        return new Result(State.SAFE, "P 档 · 手刹已拉 · 车速为 0");
    }

    private static Object callGetProperty(Object pm, int propId) {
        try {
            Method m = pm.getClass().getMethod("getProperty", int.class, int.class);
            Object pv = m.invoke(pm, propId, 0);
            if (pv == null) return null;
            try {
                Method gv = pv.getClass().getMethod("getValue");
                return gv.invoke(pv);
            } catch (NoSuchMethodException e) {
                return pv.getClass().getField("value").get(pv);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Integer readIntProp(Object pm, int propId) {
        try {
            Method m = pm.getClass().getMethod("getIntProperty", int.class, int.class);
            Object v = m.invoke(pm, propId, 0);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {}
        Object v = callGetProperty(pm, propId);
        return (v instanceof Number) ? ((Number) v).intValue() : null;
    }

    private static Boolean readBoolProp(Object pm, int propId) {
        try {
            Method m = pm.getClass().getMethod("getBooleanProperty", int.class, int.class);
            Object v = m.invoke(pm, propId, 0);
            if (v instanceof Boolean) return (Boolean) v;
        } catch (Throwable ignored) {}
        Object v = callGetProperty(pm, propId);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        return null;
    }

    private static Float readFloatProp(Object pm, int propId) {
        try {
            Method m = pm.getClass().getMethod("getFloatProperty", int.class, int.class);
            Object v = m.invoke(pm, propId, 0);
            if (v instanceof Number) return ((Number) v).floatValue();
        } catch (Throwable ignored) {}
        Object v = callGetProperty(pm, propId);
        return (v instanceof Number) ? ((Number) v).floatValue() : null;
    }

    public static Result check(Context ctx) {
        if (ctx == null) return new Result(State.UNKNOWN, "无上下文，需人工确认");
        Object car = null;
        Class<?> carCls = null;
        try {
            carCls = Class.forName("android.car.Car");
            final CountDownLatch connected = new CountDownLatch(1);
            ServiceConnection sc = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder service) {
                    connected.countDown();
                }
                @Override public void onServiceDisconnected(ComponentName name) {}
            };

            try {
                Method create = carCls.getMethod("createCar", Context.class, ServiceConnection.class);
                car = create.invoke(null, ctx.getApplicationContext(), sc);
                if (car != null) {
                    try {
                        Method conn = carCls.getMethod("connect");
                        conn.invoke(car);
                    } catch (Throwable ignored) {}
                    // Wait up to 2.5s for async bind (only if not on main thread)
                    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                        connected.await(2500, TimeUnit.MILLISECONDS);
                    }
                }
            } catch (NoSuchMethodException e) {
                Method create = carCls.getMethod("createCar", Context.class);
                car = create.invoke(null, ctx.getApplicationContext());
            }
            if (car == null) return new Result(State.UNKNOWN, "无法连接车辆服务，需人工确认");

            Method getMgr = carCls.getMethod("getCarManager", String.class);
            Object pm = null;
            for (String svc : new String[]{"property", "vehicle_property", "android.car.VehiclePropertyService"}) {
                try {
                    pm = getMgr.invoke(car, svc);
                } catch (Throwable ignored) {}
                if (pm != null) break;
            }
            if (pm == null) return new Result(State.UNKNOWN, "无车辆属性服务，需人工确认");

            Integer gear = readIntProp(pm, PROP_CURRENT_GEAR);
            if (gear == null) gear = readIntProp(pm, PROP_GEAR_SELECTION);
            Boolean brake = readBoolProp(pm, PROP_PARKING_BRAKE);
            Float speed = readFloatProp(pm, PROP_SPEED);
            return evaluate(gear, brake, speed);
        } catch (Throwable t) {
            return new Result(State.UNKNOWN, "无法读取车辆状态(" + t.getClass().getSimpleName() + ")，需人工确认");
        } finally {
            if (car != null && carCls != null) {
                try {
                    Method d = carCls.getMethod("disconnect");
                    d.invoke(car);
                } catch (Throwable ignored) {}
            }
        }
    }
}
