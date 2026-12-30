package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java trip, energy consumption, and charging telemetry store driven strictly by
 * ClusterPad v4.0 cluster MCU snapshots (subtype 28). Zero external dependencies.
 */
public final class TripHistoryStore {
    public static final String KEY_ELEC_PRICE = "elec_price_yuan_kwh";
    public static final String KEY_TRIP_HISTORY = "trip_history_v1";
    public static final double DEFAULT_PRICE = 0.60;
    private static final int MAX_RECORDS = 50;

    public static final class TripSnapshot {
        public final int tripD10;       // 0.1 km
        public final int driveSec;      // seconds
        public final int disWhX10;      // 0.1 Wh discharged
        public final int regWhX10;      // 0.1 Wh regenerated
        public final int chrgWhX10;     // 0.1 Wh charged (current session)
        public final int avgKwh100X10;  // 0.1 kWh/100km
        public final int voltV;
        public final int currA;         // signed Amps
        public final int socPct;        // 0..100
        public final int chrgFlag;      // 3 = charging
        public final int spdKmh;
        public final int rangeKm;
        public final int peakPwrW;
        public final int rawPwr;
        public final int rawCurr;
        public final long updatedAtMs;

        public TripSnapshot(int tripD10, int driveSec, int disWhX10, int regWhX10, int chrgWhX10,
                            int avgKwh100X10, int voltV, int currA, int socPct, int chrgFlag,
                            int spdKmh, int rangeKm, long updatedAtMs) {
            this(tripD10, driveSec, disWhX10, regWhX10, chrgWhX10, avgKwh100X10, voltV, currA,
                    socPct, chrgFlag, spdKmh, rangeKm, 0, 0, 0, updatedAtMs);
        }

        public TripSnapshot(int tripD10, int driveSec, int disWhX10, int regWhX10, int chrgWhX10,
                            int avgKwh100X10, int voltV, int currA, int socPct, int chrgFlag,
                            int spdKmh, int rangeKm, int peakPwrW, int rawPwr, int rawCurr, long updatedAtMs) {
            this.tripD10 = tripD10;
            this.driveSec = driveSec;
            this.disWhX10 = disWhX10;
            this.regWhX10 = regWhX10;
            this.chrgWhX10 = chrgWhX10;
            this.avgKwh100X10 = avgKwh100X10;
            this.voltV = voltV;
            this.currA = currA;
            this.socPct = socPct;
            this.chrgFlag = chrgFlag;
            this.spdKmh = spdKmh;
            this.rangeKm = rangeKm;
            this.peakPwrW = peakPwrW;
            this.rawPwr = rawPwr;
            this.rawCurr = rawCurr;
            this.updatedAtMs = updatedAtMs;
        }

        public double tripKm() { return tripD10 / 10.0; }
        public double dischargedKwh() { return disWhX10 / 10000.0; }
        public double regenKwh() { return regWhX10 / 10000.0; }
        public double netKwh() { return Math.max(0, disWhX10 - regWhX10) / 10000.0; }
        public double chargedKwh() { return chrgWhX10 / 10000.0; }
        public double avgKwhPer100Km() { return avgKwh100X10 / 10.0; }
        public double estCostYuan(double pricePerKwh) { return netKwh() * Math.max(0.0, pricePerKwh); }
        public boolean isCharging() { return chrgFlag == 3; }

        public static TripSnapshot decode(byte[] data, int off, int len, long nowMs) {
            if (data == null || len < 32 || off < 0 || off + 32 > data.length) return null;
            int tripD10 = u32le(data, off);
            int driveSec = u32le(data, off + 4);
            int disWhX10 = u32le(data, off + 8);
            int regWhX10 = u32le(data, off + 12);
            int chrgWhX10 = u32le(data, off + 16);
            int avgX10 = u16le(data, off + 20);
            int volt = u16le(data, off + 22);
            int curr = s16le(data, off + 24);
            int soc = data[off + 26] & 0xFF;
            int chrg = data[off + 27] & 0xFF;
            int spd = u16le(data, off + 28);
            int rng = u16le(data, off + 30);
            int peak = len >= 40 ? u32le(data, off + 32) : 0;
            int rawPwr = len >= 40 ? u16le(data, off + 36) : 0;
            int rawCurr = len >= 40 ? u16le(data, off + 38) : 0;
            return new TripSnapshot(tripD10, driveSec, disWhX10, regWhX10, chrgWhX10,
                    avgX10, volt, curr, soc, chrg, spd, rng, peak, rawPwr, rawCurr, nowMs);
        }

        private static int u16le(byte[] b, int p) {
            return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8);
        }

        private static int s16le(byte[] b, int p) {
            return (short) u16le(b, p);
        }

        private static int u32le(byte[] b, int p) {
            return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8)
                    | ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 24);
        }
    }

    public static final class TripRecord {
        public final long timestampMs;
        public final int tripD10;
        public final int driveSec;
        public final int netWhX10;
        public final int regWhX10;
        public final int avgKwh100X10;

        public TripRecord(long timestampMs, int tripD10, int driveSec, int netWhX10, int regWhX10, int avgKwh100X10) {
            this.timestampMs = timestampMs;
            this.tripD10 = tripD10;
            this.driveSec = driveSec;
            this.netWhX10 = netWhX10;
            this.regWhX10 = regWhX10;
            this.avgKwh100X10 = avgKwh100X10;
        }

        public String serialize() {
            return timestampMs + "," + tripD10 + "," + driveSec + "," + netWhX10 + "," + regWhX10 + "," + avgKwh100X10;
        }

        public static TripRecord parse(String line) {
            if (line == null || line.trim().isEmpty()) return null;
            String[] p = line.trim().split(",");
            if (p.length != 6) return null;
            try {
                return new TripRecord(
                        Long.parseLong(p[0]),
                        Integer.parseInt(p[1]),
                        Integer.parseInt(p[2]),
                        Integer.parseInt(p[3]),
                        Integer.parseInt(p[4]),
                        Integer.parseInt(p[5]));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
    }

    private static volatile TripSnapshot latest;
    private static volatile int spVirtPos = 0;
    private static volatile int spTotal = 3;
    private static volatile int spKind = 0;
    private static volatile int spChrg = 0;

    private TripHistoryStore() {}

    public static TripSnapshot getLatest() { return latest; }
    public static int getSubpagePos() { return spVirtPos; }
    public static int getSubpageTotal() { return spTotal; }
    public static int getSubpageKind() { return spKind; }
    public static int getSubpageChrg() { return spChrg; }

    public static void updateSubpageState(int pos, int total, int kind, int chrg) {
        spVirtPos = pos;
        spTotal = total;
        spKind = kind;
        spChrg = chrg;
    }

    public static String subpageKindLabel(int kind, int chrg) {
        if (chrg == 3) return "充电监控";
        switch (kind) {
            case 0: return "功率/里程";
            case 1: return "胎压胎温";
            case 2: return "电压/电流/转速";
            case 3: return "歌词/封面";
            case 4: return "行程/实时电耗";
            default: return "未知";
        }
    }

    public static TripRecord onSnapshot(Context ctx, TripSnapshot snap) {
        if (snap == null) return null;
        TripSnapshot prev = latest;
        latest = snap;
        // Auto-archive completed trip when OEM/cluster trip counter drops significantly after >= 0.5 km
        if (prev != null && prev.tripD10 >= 5 && snap.tripD10 + 2 < prev.tripD10) {
            TripRecord rec = toRecord(prev, System.currentTimeMillis());
            if (ctx != null) appendRecord(ctx, rec);
            return rec;
        }
        return null;
    }

    /** Updates the in-memory latest snapshot from v5 telemetry (Cpv5Transport). */
    public static void onV5Snapshot(VehicleSignals sig, TripComputer.Snapshot snap, long nowMs) {
        if (sig == null || snap == null) return;
        TripSnapshot ts = new TripSnapshot(
                Math.round(snap.tripKm * 10f),
                (int) Math.max(0, Math.min(Integer.MAX_VALUE, snap.driveSeconds)),
                Math.round((snap.netKwh + snap.regenKwh) * 10000f),
                Math.round(snap.regenKwh * 10000f),
                Math.round(snap.chargedKwh * 10000f),
                Math.round(snap.avgKwhPer100Km * 10f),
                sig.voltageV, sig.currentA, sig.socPct, sig.charging ? 3 : 0,
                sig.speedKmh, sig.rangeKm,
                Math.round(snap.peakPowerKw * 1000f), 0, 0, nowMs);
        latest = ts;
    }

    /** Archives a v5 TripComputer snapshot into the persistent trip ledger. */
    public static TripRecord archiveV5Snapshot(Context ctx, TripComputer.Snapshot snap) {
        if (snap == null || snap.tripKm < 0.1f) return null;
        TripRecord rec = new TripRecord(System.currentTimeMillis(),
                Math.round(snap.tripKm * 10f),
                (int) Math.max(0, Math.min(Integer.MAX_VALUE, snap.driveSeconds)),
                Math.round(snap.netKwh * 10000f),
                Math.round(snap.regenKwh * 10000f),
                Math.round(snap.avgKwhPer100Km * 10f));
        if (ctx != null) appendRecord(ctx, rec);
        return rec;
    }

    public static TripRecord archiveCurrent(Context ctx) {
        TripSnapshot cur = latest;
        if (cur == null || cur.tripD10 < 1) return null;
        TripRecord rec = toRecord(cur, System.currentTimeMillis());
        if (ctx != null) appendRecord(ctx, rec);
        return rec;
    }

    private static TripRecord toRecord(TripSnapshot s, long ts) {
        int netWhX10 = Math.max(0, s.disWhX10 - s.regWhX10);
        return new TripRecord(ts, s.tripD10, s.driveSec, netWhX10, s.regWhX10, s.avgKwh100X10);
    }

    public static double getPricePerKwh(Context ctx) {
        if (ctx == null) return DEFAULT_PRICE;
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        try {
            double v = Double.parseDouble(sp.getString(KEY_ELEC_PRICE, String.valueOf(DEFAULT_PRICE)));
            return (v >= 0.0 && v <= 20.0) ? v : DEFAULT_PRICE;
        } catch (Exception ignored) {
            return DEFAULT_PRICE;
        }
    }

    public static void setPricePerKwh(Context ctx, double price) {
        if (ctx == null) return;
        double safe = Math.max(0.0, Math.min(20.0, price));
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_ELEC_PRICE, String.format(Locale.US, "%.2f", safe)).apply();
    }

    public static List<TripRecord> loadRecords(Context ctx) {
        if (ctx == null) return new ArrayList<>();
        String raw = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getString(KEY_TRIP_HISTORY, "");
        return parseHistory(raw);
    }

    public static List<TripRecord> parseHistory(String raw) {
        List<TripRecord> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            TripRecord r = TripRecord.parse(line);
            if (r != null) out.add(r);
        }
        return out;
    }

    public static String serializeHistory(List<TripRecord> list) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(list.size(), MAX_RECORDS);
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i).serialize());
        }
        return sb.toString();
    }

    private static synchronized void appendRecord(Context ctx, TripRecord rec) {
        List<TripRecord> list = loadRecords(ctx);
        list.add(0, rec);
        if (list.size() > MAX_RECORDS) list = new ArrayList<>(list.subList(0, MAX_RECORDS));
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_TRIP_HISTORY, serializeHistory(list)).apply();
    }

    public static String formatHistoryReport(Context ctx) {
        List<TripRecord> list = loadRecords(ctx);
        double price = getPricePerKwh(ctx);
        if (list.isEmpty()) {
            return "暂无已归档行程记录。\n当仪表连接 v4.0+ 固件并清零/归档行程后，会自动保存在这里。";
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
        StringBuilder sb = new StringBuilder();
        double sumKm = 0, sumNet = 0;
        for (int i = 0; i < list.size(); i++) {
            TripRecord r = list.get(i);
            double km = r.tripD10 / 10.0;
            double net = r.netWhX10 / 10000.0;
            double reg = r.regWhX10 / 10000.0;
            double avg = r.avgKwh100X10 / 10.0;
            sumKm += km;
            sumNet += net;
            sb.append(fmt.format(new Date(r.timestampMs)))
                    .append(String.format(Locale.US, " · %.1fkm · 净%.2fkWh(回收%.2f) · %.1f/百km · ¥%.2f\n",
                            km, net, reg, avg, net * price));
        }
        sb.insert(0, String.format(Locale.US, "共 %d 条 · 累计 %.1fkm · %.2fkWh · 约 ¥%.2f (电价 %.2f/度)\n\n",
                list.size(), sumKm, sumNet, sumNet * price, price));
        return sb.toString().trim();
    }
}
