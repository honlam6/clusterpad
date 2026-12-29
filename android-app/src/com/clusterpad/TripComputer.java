package com.clusterpad;

/**
 * Pure-Java 64-bit integer trapezoidal trip & energy integrator.
 * Preserves the v4.3 +102.0 kW power offset and positive-only peak power guard (<= 150 kW).
 */
public final class TripComputer {
    public static final class Snapshot {
        public final float tripKm;
        public final long driveSeconds;
        public final float netKwh;
        public final float regenKwh;
        public final float avgKwhPer100Km;
        public final float avgSpeedKmh;
        public final int maxSpeedKmh;
        public final float peakPowerKw;
        public final float chargedKwh;

        public Snapshot(float tripKm, long driveSeconds, float netKwh, float regenKwh,
                        float avgKwhPer100Km, float avgSpeedKmh, int maxSpeedKmh,
                        float peakPowerKw, float chargedKwh) {
            this.tripKm = tripKm;
            this.driveSeconds = driveSeconds;
            this.netKwh = netKwh;
            this.regenKwh = regenKwh;
            this.avgKwhPer100Km = avgKwhPer100Km;
            this.avgSpeedKmh = avgSpeedKmh;
            this.maxSpeedKmh = maxSpeedKmh;
            this.peakPowerKw = peakPowerKw;
            this.chargedKwh = chargedKwh;
        }
    }

    private boolean inited;
    private long lastMs;
    private float tripBaseKm;
    private float tripKm;
    private long driveMs;
    private long moveMs;
    private long speedMsSum;
    private int maxSpeedKmh;
    private long disMws;   // milliwatt-seconds (W * ms)
    private long regMws;
    private long chrgMws;
    private boolean inCharge;
    private int prevPowerW;
    private int peakPowerW;

    public synchronized void reset() {
        inited = false;
        tripKm = 0f;
        driveMs = 0L;
        moveMs = 0L;
        speedMsSum = 0L;
        maxSpeedKmh = 0;
        disMws = 0L;
        regMws = 0L;
        chrgMws = 0L;
        inCharge = false;
        prevPowerW = 0;
        peakPowerW = 0;
    }

    public synchronized void update(VehicleSignals s, long nowMs) {
        if (s == null) return;
        if (!inited) {
            inited = true;
            lastMs = nowMs;
            tripBaseKm = s.tripKm;
            prevPowerW = Math.round(s.powerKw * 1000f);
            return;
        }
        long dtMs = nowMs - lastMs;
        if (dtMs < 50L) return;
        lastMs = nowMs;
        if (dtMs > 5000L) return;

        int pWatts = Math.round(s.powerKw * 1000f);
        if (s.charging) {
            if (!inCharge) {
                inCharge = true;
                chrgMws = 0L;
            }
            int absW = Math.abs(pWatts);
            if (absW <= 150000) {
                chrgMws += (long) absW * dtMs;
            }
            prevPowerW = 0;
            return;
        }
        inCharge = false;
        if (s.tripKm < tripBaseKm) tripBaseKm = s.tripKm;
        tripKm = Math.max(0f, s.tripKm - tripBaseKm);

        if (s.speedKmh > 0 || Math.abs(pWatts) > 500) {
            driveMs += dtMs;
        }
        if (s.speedKmh > 0 && s.speedKmh < 300) {
            moveMs += dtMs;
            speedMsSum += (long) s.speedKmh * dtMs;
            if (s.speedKmh > maxSpeedKmh) maxSpeedKmh = s.speedKmh;
        }
        if (s.powerValid) {
            long avgP = ((long) pWatts + (long) prevPowerW) / 2L;
            if (avgP >= 0L) {
                disMws += avgP * dtMs;
            } else {
                regMws += (-avgP) * dtMs;
            }
            // Strictly positive discharge power <= 150 kW only (guards against regen underflow)
            if (pWatts > 0 && pWatts <= 150000 && pWatts > peakPowerW) {
                peakPowerW = pWatts;
            }
            prevPowerW = pWatts;
        }
    }

    public synchronized Snapshot snapshot() {
        float disKwh = disMws / 3_600_000_000f;
        float regKwh = regMws / 3_600_000_000f;
        float netKwh = Math.max(0f, disKwh - regKwh);
        float avgKwh100 = tripKm >= 0.1f ? Math.min(99.9f, (netKwh / tripKm) * 100f) : 0f;
        float avgSpd = moveMs > 0L ? (float) speedMsSum / (float) moveMs : 0f;
        float chrgKwh = chrgMws / 3_600_000_000f;
        return new Snapshot(tripKm, driveMs / 1000L, netKwh, regKwh,
                avgKwh100, avgSpd, maxSpeedKmh, peakPowerW / 1000f, chrgKwh);
    }
}
