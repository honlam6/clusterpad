package com.clusterpad;

/**
 * Decoded ADAS / cruise-control state from the E260S MCU struct pkt10+0x60 (word60) and
 * pkt10+0x64 (word64). Every bitfield below was verified against the E260S OEM firmware
 * (analysis/app.asm @ 0x2018d464, 0x20199288..0x2019b474):
 *
 *   word60: [0..2] front collision, [3] rear collision, [4] speed-limit flash,
 *           [5..6] ACC state, [7] level-1 speed, [8..15] set speed (km/h),
 *           [16..18] time gap, [19..21] working indicator, [22..23] takeover,
 *           [24..28] speed-limit code, [29..31] memory driving
 *   word64: [0..1] lane change, [2..4] left line type, [5..7] left line color,
 *           [8..10] right line type, [11..13] right line color, [14..15] traffic light,
 *           [16..19] target type, [20..22] target color, [28..29] lane departure
 *
 * The state is purely descriptive: a 0 field means "indicator not lit" and never infers
 * vehicle control state.
 */
public final class DriverAssistState {
    public static final DriverAssistState EMPTY = new DriverAssistState(0L, 0L);

    public final long word60;
    public final long word64;

    public final int frontCollision;      // bits 0..2
    public final boolean rearCollision;   // bit 3
    public final boolean speedLimitFlash; // bit 4
    public final int accState;            // bits 5..6
    public final boolean level1Speed;     // bit 7
    public final int rawSetSpeed;         // bits 8..15
    public final int timeGap;             // bits 16..18
    public final int workingIndicator;    // bits 19..21
    public final int takeover;            // bits 22..23
    public final int speedLimitCode;      // bits 24..28
    public final int memoryDriving;       // bits 29..31

    public final int laneChange;          // bits 0..1
    public final int leftLineType;        // bits 2..4
    public final int leftLineColor;       // bits 5..7
    public final int rightLineType;       // bits 8..10
    public final int rightLineColor;      // bits 11..13
    public final int trafficLight;        // bits 14..15
    public final int targetType;          // bits 16..19
    public final int targetColor;         // bits 20..22
    public final int laneDeparture;       // bits 28..29

    private DriverAssistState(long word60, long word64) {
        this.word60 = word60 & 0xFFFFFFFFL;
        this.word64 = word64 & 0xFFFFFFFFL;
        this.frontCollision = (int) (this.word60 & 0x7L);
        this.rearCollision = ((this.word60 >>> 3) & 0x1L) != 0L;
        this.speedLimitFlash = ((this.word60 >>> 4) & 0x1L) != 0L;
        this.accState = (int) ((this.word60 >>> 5) & 0x3L);
        this.level1Speed = ((this.word60 >>> 7) & 0x1L) != 0L;
        this.rawSetSpeed = (int) ((this.word60 >>> 8) & 0xFFL);
        this.timeGap = (int) ((this.word60 >>> 16) & 0x7L);
        this.workingIndicator = (int) ((this.word60 >>> 19) & 0x7L);
        this.takeover = (int) ((this.word60 >>> 22) & 0x3L);
        this.speedLimitCode = (int) ((this.word60 >>> 24) & 0x1FL);
        this.memoryDriving = (int) ((this.word60 >>> 29) & 0x7L);

        this.laneChange = (int) (this.word64 & 0x3L);
        this.leftLineType = (int) ((this.word64 >>> 2) & 0x7L);
        this.leftLineColor = (int) ((this.word64 >>> 5) & 0x7L);
        this.rightLineType = (int) ((this.word64 >>> 8) & 0x7L);
        this.rightLineColor = (int) ((this.word64 >>> 11) & 0x7L);
        this.trafficLight = (int) ((this.word64 >>> 14) & 0x3L);
        this.targetType = (int) ((this.word64 >>> 16) & 0xFL);
        this.targetColor = (int) ((this.word64 >>> 20) & 0x7L);
        this.laneDeparture = (int) ((this.word64 >>> 28) & 0x3L);
    }

    public static DriverAssistState parse(byte[] pkt10) {
        if (pkt10 == null || pkt10.length < 0x68) return EMPTY;
        long w60 = Cpv5Protocol.rdLe32(pkt10, 0x60) & 0xFFFFFFFFL;
        long w64 = Cpv5Protocol.rdLe32(pkt10, 0x64) & 0xFFFFFFFFL;
        return new DriverAssistState(w60, w64);
    }

    /** Raw factory values kept for host tests / diagnostics. */
    public static DriverAssistState ofWords(long word60, long word64) {
        return new DriverAssistState(word60, word64);
    }

    /** Set-speed colour style: 1=blue (ACC active), 2=gray (standby), 3=deep blue (Lv01), 0=hidden. */
    public int setSpeedStyle() {
        if (accState == 1 || accState == 2) return accState;
        return level1Speed ? 3 : 0;
    }

    /** Valid set speed in km/h, or 0 when hidden / out of range. */
    public int setSpeedKmh() {
        if (setSpeedStyle() == 0) return 0;
        return (rawSetSpeed >= 1 && rawSetSpeed <= 254) ? rawSetSpeed : 0;
    }

    /** Following gap bars (1..4) only while ACC is active, otherwise 0. */
    public int followingGap() {
        if (accState != 1 && accState != 2) return 0;
        return (timeGap >= 1 && timeGap <= 4) ? timeGap : 0;
    }

    /** Road speed limit decoded from the 5-bit code, or 0 when unknown. */
    public int speedLimitKmh() {
        if (speedLimitCode < 2) return 0;
        return (Math.min(30, speedLimitCode) - 1) * 5;
    }

    /** Working indicator visible (1..5). */
    public boolean hasWorkingIndicator() {
        return workingIndicator >= 1 && workingIndicator <= 5;
    }

    /** Indicator 1 blinks at 500 ms on/off; other states are steady. */
    public boolean indicatorOnAt(long elapsedMs) {
        if (workingIndicator == 1) return ((Math.max(0L, elapsedMs) / 500L) % 2L) == 0L;
        return workingIndicator >= 2 && workingIndicator <= 5;
    }

    /** True when any ADAS/cruise visual element should be drawn. */
    public boolean hasAnyVisual() {
        return hasWorkingIndicator() || setSpeedStyle() != 0 || followingGap() != 0
                || laneDeparture != 0 || speedLimitKmh() != 0;
    }

    /** True when any field differs from zero (used by fingerprint / diagnostics). */
    public boolean isNonEmpty() {
        return word60 != 0L || word64 != 0L;
    }

    @Override public String toString() {
        return "DriverAssist{acc=" + accState + " set=" + setSpeedKmh() + " gap=" + followingGap()
                + " ind=" + workingIndicator + " laneDep=" + laneDeparture
                + " limit=" + speedLimitKmh() + " w60=0x" + Long.toHexString(word60)
                + " w64=0x" + Long.toHexString(word64) + "}";
    }
}
