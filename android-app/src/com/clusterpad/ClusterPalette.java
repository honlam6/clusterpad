package com.clusterpad;

/**
 * Pure-Java original ClusterPad v5.0 Day ("Porcelain Mist") & Night ("Obsidian Aurora")
 * color palette tokens. Shared by Android Canvas engine and JVM offline visual verifier.
 */
public final class ClusterPalette {
    public final boolean isNight;
    public final int bgTop;
    public final int bgMid;
    public final int bgBot;
    public final int cardFill;
    public final int cardBorder;
    public final int cardHighlight;
    public final int textPrimary;
    public final int textSecondary;
    public final int textMuted;
    public final int accent;
    public final int accentSoft;
    public final int regen;
    public final int warn;
    public final int danger;
    public final int trackBg;
    public final int roadLine;
    public final int pillFill;

    private ClusterPalette(boolean isNight, int bgTop, int bgMid, int bgBot,
                           int cardFill, int cardBorder, int cardHighlight,
                           int textPrimary, int textSecondary, int textMuted,
                           int accent, int accentSoft, int regen, int warn, int danger,
                           int trackBg, int roadLine, int pillFill) {
        this.isNight = isNight;
        this.bgTop = bgTop;
        this.bgMid = bgMid;
        this.bgBot = bgBot;
        this.cardFill = cardFill;
        this.cardBorder = cardBorder;
        this.cardHighlight = cardHighlight;
        this.textPrimary = textPrimary;
        this.textSecondary = textSecondary;
        this.textMuted = textMuted;
        this.accent = accent;
        this.accentSoft = accentSoft;
        this.regen = regen;
        this.warn = warn;
        this.danger = danger;
        this.trackBg = trackBg;
        this.roadLine = roadLine;
        this.pillFill = pillFill;
    }

    public static final ClusterPalette NIGHT = new ClusterPalette(
            true,
            0xFF050A14, 0xFF0B162A, 0xFF060D1A,
            0xCC0E1A30, 0x447DD3FC, 0x26FFFFFF,
            0xFFF8FAFC, 0xFFCBD5E1, 0xFF64748B,
            0xFF38BDF8, 0x3338BDF8, 0xFF34D399, 0xFFF59E0B, 0xFFF43F5E,
            0x33FFFFFF, 0x2838BDF8, 0xFF152542
    );

    public static final ClusterPalette DAY = new ClusterPalette(
            false,
            0xFFE9F0F8, 0xFFDCE6F2, 0xFFECF2F9,
            0xE6FFFFFF, 0xFFD0DCEB, 0xFFFFFFFF,
            0xFF0F172A, 0xFF334155, 0xFF64748B,
            0xFF0284C7, 0x220284C7, 0xFF059669, 0xFFD97706, 0xFFE11D48,
            0x220F172A, 0x330284C7, 0xFFE2EBF5
    );

    public static ClusterPalette of(boolean isNight) {
        return isNight ? NIGHT : DAY;
    }

    public static int withAlpha(int argb, float alphaFactor) {
        int a = (argb >>> 24) & 0xFF;
        int na = Math.max(0, Math.min(255, Math.round(a * alphaFactor)));
        return (na << 24) | (argb & 0x00FFFFFF);
    }
}
