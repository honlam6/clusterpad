package com.clusterpad;

/**
 * Time-budgeted JPEG quality controller for the v5 HW-JPEG stream.
 *  - Effective quality starts at the user's target quality (clamped 60..95).
 *  - When a frame overflows the byte budget, the effective quality drops by 12 (min 60)
 *    and recovers slowly (+4 every 15 consecutive safe frames) to avoid oscillation.
 *  - Encoding failures are counted separately so callers can back off / fall back.
 * Pure Java (host-testable, no Android imports).
 */
public final class JpegBudget {
    public static final int MIN_QUALITY = 60;
    public static final int MAX_QUALITY = 95;
    public static final int DROP_STEP = 12;
    public static final int RECOVERY_STEP = 4;
    public static final int RECOVERY_STREAK = 15;
    public static final int SAFE_BYTES = 300 * 1024;

    private int baseQuality;
    private int effectiveQuality;
    private int safeStreak;
    private int consecutiveFailures;
    private int totalOverflows;
    private int totalEncodes;

    public JpegBudget(int targetQuality) {
        this.baseQuality = clamp(targetQuality);
        this.effectiveQuality = baseQuality;
    }

    public static int clamp(int q) {
        return Math.max(MIN_QUALITY, Math.min(MAX_QUALITY, q));
    }

    public synchronized int baseQuality() { return baseQuality; }
    public synchronized int effectiveQuality() { return effectiveQuality; }
    public synchronized int safeStreak() { return safeStreak; }
    public synchronized int consecutiveFailures() { return consecutiveFailures; }
    public synchronized int totalOverflows() { return totalOverflows; }
    public synchronized int totalEncodes() { return totalEncodes; }

    /** Syncs a changed user target: lowering applies immediately; raising lifts the recovery ceiling. */
    public synchronized void syncBaseQuality(int targetQuality) {
        int q = clamp(targetQuality);
        if (q == baseQuality) return;
        boolean trackingBase = effectiveQuality >= baseQuality;
        baseQuality = q;
        if (q < effectiveQuality || trackingBase) {
            effectiveQuality = q;
            safeStreak = 0;
        }
    }

    /** Called after a successful encode with the chosen quality and byte length. */
    public synchronized void onSuccess(int qualityUsed, int bytes) {
        totalEncodes++;
        if (bytes > 0 && bytes <= SAFE_BYTES) {
            safeStreak++;
            if (effectiveQuality < baseQuality && safeStreak >= RECOVERY_STREAK) {
                effectiveQuality = Math.min(baseQuality, effectiveQuality + RECOVERY_STEP);
                safeStreak = 0;
            }
        } else {
            safeStreak = 0;
        }
        consecutiveFailures = 0;
    }

    /** Called when a frame exceeded the byte budget at the effective quality. */
    public synchronized void onOverflow(int qualityUsed) {
        totalOverflows++;
        safeStreak = 0;
        int next = (qualityUsed > 0 ? qualityUsed : effectiveQuality) - DROP_STEP;
        effectiveQuality = clamp(Math.min(effectiveQuality, next));
    }

    public synchronized void onFailure() {
        consecutiveFailures++;
        safeStreak = 0;
    }

    public synchronized void reset() {
        effectiveQuality = baseQuality;
        safeStreak = 0;
        consecutiveFailures = 0;
    }

    /**
     * Candidate quality ladder starting at the current effective quality, descending to
     * MIN_QUALITY in steps. Always at least one entry.
     */
    public synchronized int[] qualityLadder(int steps) {
        int n = Math.max(1, Math.min(6, steps));
        int[] out = new int[n];
        out[0] = effectiveQuality;
        for (int i = 1; i < n; i++) {
            int q = Math.max(MIN_QUALITY, out[i - 1] - 6);
            out[i] = q;
        }
        return out;
    }
}
