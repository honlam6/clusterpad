package com.clusterpad;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java immutable vehicle signal snapshot decoded from E260S verified pkt10[112] + pkt11[56].
 * Every byte offset and bitmask matches docs/e260s_signal_map.md (verified from analysis/app.asm).
 */
public final class VehicleSignals {
    // 13-channel car model door & light bits (pkt10 + 0x10)
    public static final int DOOR_FL       = 1 << 0;
    public static final int DOOR_FR       = 1 << 1;
    public static final int DOOR_RL       = 1 << 2;
    public static final int DOOR_RR       = 1 << 3;
    public static final int DOOR_HOOD     = 1 << 4;
    public static final int DOOR_TAIL     = 1 << 5;
    public static final int DOOR_ALL_MASK = 0x3F;

    public static final int LIGHT_LOW_BEAM  = 1 << 0;
    public static final int LIGHT_HIGH_BEAM = 1 << 1;
    public static final int LIGHT_TURN_L    = 1 << 2;
    public static final int LIGHT_TURN_R    = 1 << 3;
    public static final int LIGHT_POSITION  = 1 << 4;
    public static final int LIGHT_REAR_FOG  = 1 << 5;
    public static final int LIGHT_BRAKE     = 1 << 6;
    public static final int LIGHT_REVERSE   = 1 << 7;

    // 64-bit unified tell-tale bitmask (low 32 = pkt10+0x08, high 32 = pkt10+0x0C)
    public static final long LAMP_READY            = 1L << 0;
    public static final long LAMP_SIDE_MARKER      = 1L << 1;
    public static final long LAMP_LOW_BEAM         = 1L << 2;
    public static final long LAMP_HIGH_BEAM        = 1L << 3;
    public static final long LAMP_REAR_FOG         = 1L << 4;
    public static final long LAMP_FRONT_FOG        = 1L << 5;
    public static final long LAMP_TURN_LEFT        = 1L << 6;
    public static final long LAMP_TURN_RIGHT       = 1L << 7;
    public static final long LAMP_DOOR_OPEN        = 1L << 8;
    public static final long LAMP_HOOD_OPEN        = 1L << 9;
    public static final long LAMP_TAIL_OPEN        = 1L << 10;
    public static final long LAMP_CHRG_LINE        = 1L << 11;
    public static final long LAMP_CHRG_STATUS      = 1L << 12;
    public static final long LAMP_BATT_12V_FAULT   = 1L << 14;
    public static final long LAMP_BATT_HEAT        = 1L << 15;
    public static final long LAMP_POWER_RECYCLE    = 1L << 16;
    public static final long LAMP_BRAKE_RED        = 1L << 18;
    public static final long LAMP_BRAKE_YELLOW     = 1L << 19;
    public static final long LAMP_EPB_WORK         = 1L << 20;
    public static final long LAMP_EPB_FAULT        = 1L << 21;
    public static final long LAMP_AVH_WORK         = 1L << 22;
    public static final long LAMP_AVH_FAULT        = 1L << 23;
    public static final long LAMP_POWER_LIMIT      = 1L << 24;
    public static final long LAMP_INSULATION_FAULT = 1L << 25;
    public static final long LAMP_EVP_FAULT        = 1L << 26;
    public static final long LAMP_EPS_FAULT        = 1L << 27;
    public static final long LAMP_TPMS             = 1L << 28;
    public static final long LAMP_ABS              = 1L << 29;
    public static final long LAMP_BRAKE_EBD        = 1L << 30;

    public static final long LAMP_THERMAL_RUNAWAY  = 1L << (32 + 0);
    public static final long LAMP_MOTOR_OVERHEAT   = 1L << (32 + 1);
    public static final long LAMP_VEHICLE_FAULT    = 1L << (32 + 2);
    public static final long LAMP_AIRBAG           = 1L << (32 + 3);
    public static final long LAMP_SEATBELT_DRV     = 1L << (32 + 4);
    public static final long LAMP_SEATBELT_PSG     = 1L << (32 + 5);
    public static final long LAMP_ANTITHEFT        = 1L << (32 + 6);
    public static final long LAMP_LAM_OFF          = 1L << (32 + 8);
    public static final long LAMP_ESC_WORK         = 1L << (32 + 9);
    public static final long LAMP_ESC_OFF          = 1L << (32 + 10);
    public static final long LAMP_HV_READY         = 1L << (32 + 11);

    public static final class TpmsWheel {
        public final int status;       // 0=normal, 1=low, 2=high, 3=fault, 4=alarm
        public final int pressureKpa;  // -1 if invalid
        public final int tempC;        // Integer.MIN_VALUE if unknown
        public final boolean alarm;

        public TpmsWheel(int status, int pressureKpa, int tempC) {
            this.status = status;
            this.pressureKpa = pressureKpa;
            this.tempC = tempC;
            this.alarm = status != 0;
        }
    }

    public static final class SafetyAlert {
        public final int severity; // 2=critical red, 1=warning amber
        public final String title;
        public final String detail;

        public SafetyAlert(int severity, String title, String detail) {
            this.severity = severity;
            this.title = title;
            this.detail = detail;
        }
    }

    public final int speedKmh;
    public final int motorRpm;
    public final char gear;           // 'P', 'R', 'N', 'D', or '-'
    public final boolean ready;
    public final int driveMode;       // 0=Std, 1=ECO, 2=ECO+, 3=Sport
    public final float powerKw;
    public final boolean powerValid;
    public final int voltageV;
    public final int currentA;
    public final int socPct;
    public final int rangeKm;
    public final int odoKm;
    public final float tripKm;
    public final boolean charging;
    public final int chargeRemainMin;
    public final boolean isNight;
    public final int subpageSeq;
    public final boolean clockValid;
    public final int clockHour;
    public final int clockMin;
    public final int doorMask;
    public final int lightMask;
    public final long lampMask;
    public final TpmsWheel[] tpms; // [0]=LF, [1]=RF, [2]=LR, [3]=RR
    public final byte[] rawPkt10;
    /** ADAS / cruise state decoded from pkt10+0x60 (word60) and +0x64 (word64). */
    public final DriverAssistState assist;

    private VehicleSignals(int speedKmh, int motorRpm, char gear, boolean ready, int driveMode,
                           float powerKw, boolean powerValid, int voltageV, int currentA,
                           int socPct, int rangeKm, int odoKm, float tripKm,
                           boolean charging, int chargeRemainMin, boolean isNight, int subpageSeq,
                           boolean clockValid, int clockHour, int clockMin,
                           int doorMask, int lightMask, long lampMask, TpmsWheel[] tpms, byte[] rawPkt10,
                           DriverAssistState assist) {
        this.speedKmh = speedKmh;
        this.motorRpm = motorRpm;
        this.gear = gear;
        this.ready = ready;
        this.driveMode = driveMode;
        this.powerKw = powerKw;
        this.powerValid = powerValid;
        this.voltageV = voltageV;
        this.currentA = currentA;
        this.socPct = socPct;
        this.rangeKm = rangeKm;
        this.odoKm = odoKm;
        this.tripKm = tripKm;
        this.charging = charging;
        this.chargeRemainMin = chargeRemainMin;
        this.isNight = isNight;
        this.subpageSeq = subpageSeq;
        this.clockValid = clockValid;
        this.clockHour = clockHour;
        this.clockMin = clockMin;
        this.doorMask = doorMask;
        this.lightMask = lightMask;
        this.lampMask = lampMask;
        this.tpms = tpms;
        this.rawPkt10 = rawPkt10;
        this.assist = assist != null ? assist : DriverAssistState.EMPTY;
    }

    public boolean hasLamp(long bit) {
        return (lampMask & bit) != 0L;
    }

    public String driveModeLabel() {
        switch (driveMode) {
            case 1: return "ECO";
            case 2: return "ECO+";
            case 3: return "SPORT";
            default: return "STD";
        }
    }

    /** Unified semantic color for drive modes: STD accent, ECO regen green, ECO+ emerald, SPORT amber. */
    public int driveModeColor(ClusterPalette pal) {
        if (pal == null) pal = ClusterPalette.NIGHT;
        switch (driveMode) {
            case 1: return pal.regen;
            case 2: return 0xFF10B981;
            case 3: return pal.warn;
            default: return pal.accent;
        }
    }

    public List<SafetyAlert> activeAlerts() {
        List<SafetyAlert> list = new ArrayList<>();
        if (hasLamp(LAMP_THERMAL_RUNAWAY)) {
            list.add(new SafetyAlert(2, "动力电池热失控警告", "请立即安全靠边停车并撤离！"));
        }
        if (hasLamp(LAMP_BRAKE_RED) || hasLamp(LAMP_BRAKE_EBD)) {
            list.add(new SafetyAlert(2, "制动系统故障", "请谨慎减速并检查制动系统"));
        }
        if (hasLamp(LAMP_INSULATION_FAULT)) {
            list.add(new SafetyAlert(2, "高压绝缘故障", "请尽快联系售后检修"));
        }
        if (hasLamp(LAMP_MOTOR_OVERHEAT)) {
            list.add(new SafetyAlert(2, "驱动电机过温", "请降低车速安全停靠散热"));
        }
        if (doorMask != 0 || hasLamp(LAMP_DOOR_OPEN) || hasLamp(LAMP_HOOD_OPEN) || hasLamp(LAMP_TAIL_OPEN)) {
            StringBuilder sb = new StringBuilder();
            if ((doorMask & DOOR_FL) != 0) sb.append("左前门 ");
            if ((doorMask & DOOR_FR) != 0) sb.append("右前门 ");
            if ((doorMask & DOOR_RL) != 0) sb.append("左后门 ");
            if ((doorMask & DOOR_RR) != 0) sb.append("右后门 ");
            if ((doorMask & DOOR_HOOD) != 0 || hasLamp(LAMP_HOOD_OPEN)) sb.append("前机盖 ");
            if ((doorMask & DOOR_TAIL) != 0 || hasLamp(LAMP_TAIL_OPEN)) sb.append("尾门 ");
            String detail = sb.length() > 0 ? sb.toString().trim() + "未关闭" : "车门未关闭";
            list.add(new SafetyAlert(speedKmh > 3 ? 2 : 1, "车门未关提醒", detail));
        }
        if (hasLamp(LAMP_TPMS) || tpms[0].alarm || tpms[1].alarm || tpms[2].alarm || tpms[3].alarm) {
            String[] names = { "左前", "右前", "左后", "右后" };
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                if (tpms[i].alarm) {
                    sb.append(names[i]);
                    if (tpms[i].pressureKpa > 0) sb.append(String.format(" %.1fbar ", tpms[i].pressureKpa / 100.0f));
                    else sb.append("异常 ");
                }
            }
            list.add(new SafetyAlert(1, "胎压异常警告", sb.length() > 0 ? sb.toString().trim() : "请检查轮胎气压"));
        }
        if (hasLamp(LAMP_ABS)) {
            list.add(new SafetyAlert(1, "ABS 系统故障", "防抱死功能受限，请谨慎驾驶"));
        }
        if (hasLamp(LAMP_AIRBAG)) {
            list.add(new SafetyAlert(1, "安全气囊故障", "请尽快前往服务站检修"));
        }
        if (hasLamp(LAMP_POWER_LIMIT)) {
            list.add(new SafetyAlert(1, "动力输出受限", "电量偏低或温度限制，已限功率"));
        }
        if ((hasLamp(LAMP_SEATBELT_DRV) || hasLamp(LAMP_SEATBELT_PSG)) && speedKmh > 5) {
            list.add(new SafetyAlert(1, "请系好安全带", hasLamp(LAMP_SEATBELT_DRV) ? "主驾安全带未系" : "副驾安全带未系"));
        }
        return Collections.unmodifiableList(list);
    }

    public static VehicleSignals parse(byte[] pkt10, byte[] pkt11, int dayNightHint, int subpageSeq) {
        byte[] p10 = (pkt10 != null && pkt10.length >= 112) ? pkt10 : new byte[112];
        byte[] p11 = (pkt11 != null && pkt11.length >= 56) ? pkt11 : new byte[56];

        long w08 = Cpv5Protocol.rdLe32(p10, 0x08) & 0xFFFFFFFFL;
        long w0c = Cpv5Protocol.rdLe32(p10, 0x0C) & 0xFFFFFFFFL;
        long lampMask = w08 | (w0c << 32);

        int w10 = Cpv5Protocol.rdLe32(p10, 0x10);
        int doorMask = (w10 & 0x3F);
        if ((lampMask & LAMP_HOOD_OPEN) != 0L) doorMask |= DOOR_HOOD;
        if ((lampMask & LAMP_TAIL_OPEN) != 0L) doorMask |= DOOR_TAIL;

        int lightMask = 0;
        if (((w10 >>> 6) & 1) != 0)  lightMask |= LIGHT_LOW_BEAM;
        if (((w10 >>> 7) & 1) != 0)  lightMask |= LIGHT_HIGH_BEAM;
        if (((w10 >>> 8) & 1) != 0)  lightMask |= LIGHT_TURN_L;
        if (((w10 >>> 9) & 1) != 0)  lightMask |= LIGHT_TURN_R;
        if (((w10 >>> 10) & 1) != 0) lightMask |= LIGHT_POSITION;
        if (((w10 >>> 12) & 1) != 0) lightMask |= LIGHT_REAR_FOG;
        if (((w10 >>> 13) & 1) != 0) lightMask |= LIGHT_BRAKE;
        if (((w10 >>> 15) & 1) != 0) lightMask |= LIGHT_REVERSE;

        int odoKm = Cpv5Protocol.rdLe32(p10, 0x14);
        int tripD10 = Cpv5Protocol.rdLe32(p10, 0x18);
        int w1c = Cpv5Protocol.rdLe32(p10, 0x1C);
        int speedKmh = w1c & 0xFFFF;
        if (speedKmh > 300) speedKmh = 0;
        int motorRpm = (w1c >>> 16) - 32768;

        int w20 = Cpv5Protocol.rdLe32(p10, 0x20);
        int pwrRaw = w20 & 0x7FFF;
        boolean pwrInvalid = ((w20 >>> 15) & 1) != 0;
        int voltageV = (w20 >>> 16) & 0xFFFF;

        int w24 = Cpv5Protocol.rdLe32(p10, 0x24);
        int currA = (w24 & 0xFFFF) - 1000;
        if (currA < -1000) currA = -1000;
        if (currA > 1000) currA = 1000;
        int rangeKm = (w24 >>> 16) & 0xFFFF;

        // Verified E260S +102.0 kW power offset (1020 == 0.0 kW)
        boolean powerValid = !pwrInvalid && pwrRaw <= 3000;
        float powerKw;
        if (powerValid) {
            powerKw = (pwrRaw - 1020) * 0.1f;
        } else if (voltageV >= 100 && voltageV <= 1000) {
            powerKw = (voltageV * currA) / 1000.0f;
            powerValid = false;
        } else {
            powerKw = 0f;
        }

        int w28 = Cpv5Protocol.rdLe32(p10, 0x28);
        int chargeRemainMin = w28 & 0xFFFF;
        int socPct = Math.min(100, (w28 >>> 16) & 0xFF);

        int w38 = Cpv5Protocol.rdLe32(p10, 0x38);
        // Drive mode is an ASCII byte on real E260S telemetry (verified in analysis/app.asm):
        // 'N'(0x4E)=Standard, 'E'(0x45)=ECO, 'e'(0x65)=ECO+, 'S'(0x53)=Sport.
        // Legacy numeric 0..3 simulation values remain accepted for backward compatibility.
        int rawMode = (w38 >>> 24) & 0xFF;
        int driveMode;
        switch (rawMode) {
            case 'N': case 0: driveMode = 0; break;
            case 'E': case 1: driveMode = 1; break;
            case 'e': case 2: driveMode = 2; break;
            case 'S': case 3: driveMode = 3; break;
            default:          driveMode = 0; break;
        }

        int gearByte = p10[0x3C] & 0xFF;
        char gear = (gearByte == 'P' || gearByte == 'R' || gearByte == 'N' || gearByte == 'D')
                ? (char) gearByte : '-';

        int chrgFlag = (Cpv5Protocol.rdLe32(p10, 0x44) >>> 8) & 0xFF;
        // Guard against false charging prompts while parked: require the charging status flag
        // together with a plugged-in cable (LAMP_CHRG_LINE) or negative power (< -0.5 kW).
        boolean charging = (chrgFlag == 3)
                || (((lampMask & LAMP_CHRG_STATUS) != 0L)
                    && (((lampMask & LAMP_CHRG_LINE) != 0L) || powerKw < -0.5f));

        int w48 = Cpv5Protocol.rdLe32(p10, 0x48);
        int w4c = Cpv5Protocol.rdLe32(p10, 0x4C);
        int[] st = {
                w48 & 0x7,
                (w48 >>> 3) & 0x7,
                (w48 >>> 8) & 0x7,
                (w48 >>> 11) & 0x7
        };
        int[] prRaw = {
                (w48 >>> 16) & 0xFF,
                (w48 >>> 24) & 0xFF,
                w4c & 0xFF,
                (w4c >>> 8) & 0xFF
        };
        int tempWheel = (w4c >>> 16) & 0x3; // 0=LF, 1=LR, 2=RF, 3=RR
        int tempRaw = (w4c >>> 24) & 0xFF;
        int tempVal = (tempRaw > 0 && tempRaw < 255) ? ((tempRaw * 65) / 100 - 40) : Integer.MIN_VALUE;
        int[] wheelMap = { 0, 2, 1, 3 }; // map OEM mux idx -> [LF, RF, LR, RR]
        int[] temps = { Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
        temps[wheelMap[tempWheel]] = tempVal;

        TpmsWheel[] tpms = new TpmsWheel[4];
        for (int i = 0; i < 4; i++) {
            int kpa = (prRaw[i] > 0 && prRaw[i] < 255) ? ((prRaw[i] * 138) / 100) : -1;
            tpms[i] = new TpmsWheel(st[i], kpa, temps[i]);
        }

        boolean isNight = dayNightHint == 1 || (dayNightHint == 0 && (p10[0x68] & 0x3F) == 1);
        boolean ready = (lampMask & LAMP_READY) != 0L;

        boolean clockValid = (p11[0x04] & 0xFF) != 0;
        int clockHour = p11[0x08] & 0xFF;
        int clockMin = p11[0x09] & 0xFF;
        if (clockHour > 23 || clockMin > 59) clockValid = false;

        byte[] rawCopy = new byte[112];
        System.arraycopy(p10, 0, rawCopy, 0, 112);

        DriverAssistState assist = DriverAssistState.parse(rawCopy);
        return new VehicleSignals(speedKmh, motorRpm, gear, ready, driveMode,
                powerKw, powerValid, voltageV, currA, socPct, rangeKm,
                odoKm, tripD10 * 0.1f, charging, chargeRemainMin, isNight, subpageSeq,
                clockValid, clockHour, clockMin, doorMask, lightMask, lampMask, tpms, rawCopy, assist);
    }

    public static VehicleSignals empty() {
        return parse(null, null, 1, 0);
    }
}
