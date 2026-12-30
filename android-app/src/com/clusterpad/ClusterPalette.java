package com.clusterpad;

/**
 * Pure-Java Day ("Porcelain Mist") & Night ("Obsidian Aurora") color palettes, plus per-style
 * accent derivations. Shared by Android Canvas engine and JVM offline preview renderer.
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
            0xCC0E1A30, 0x4C7DD3FC, 0x2EFFFFFF,
            0xFFFFFFFF, 0xFFE2EEFC, 0xFFA8C0DC,
            0xFF38BDF8, 0x3338BDF8, 0xFF34D399, 0xFFF59E0B, 0xFFF43F5E,
            0x3DFFFFFF, 0x3338BDF8, 0xFF152542
    );

    public static final ClusterPalette DAY = new ClusterPalette(
            false,
            0xFFE9F0F8, 0xFFDCE6F2, 0xFFECF2F9,
            0xF0FFFFFF, 0xFFC2D2E4, 0xFFFFFFFF,
            0xFF060D1A, 0xFF1A2940, 0xFF374C69,
            0xFF0284C7, 0x260284C7, 0xFF047857, 0xFFB45309, 0xFFBE123C,
            0x2E0F172A, 0x380284C7, 0xFFDCE6F2
    );

    public static ClusterPalette of(boolean isNight) {
        return isNight ? NIGHT : DAY;
    }

    /** Returns a copy of this palette with a style-specific accent color (and soft tint). */
    public ClusterPalette withAccent(int accentArgb, int regenArgb) {
        int soft = (0x33 << 24) | (accentArgb & 0x00FFFFFF);
        int pill = isNight ? ((0xFF << 24) | darken(accentArgb, 0.22f)) : ((0xFF << 24) | lighten(accentArgb, 0.86f));
        return new ClusterPalette(isNight, bgTop, bgMid, bgBot, cardFill, cardBorder, cardHighlight,
                textPrimary, textSecondary, textMuted, accentArgb, soft, regenArgb, warn, danger,
                trackBg, soft, pill);
    }

    public ClusterPalette withAccent(int accentArgb) {
        return withAccent(accentArgb, regen);
    }

    /** Style-aware palette used by ClusterStyle implementations. */
    public static ClusterPalette forStyle(String styleId, boolean night) {
        ClusterPalette base = of(night);
        if (styleId == null) return base;
        switch (styleId) {
            case ClusterLayoutConfig.PRESET_TAYCAN_CHRONO:
                return base.withAccent(night ? 0xFF7DD3FC : 0xFF0B5CAD, night ? 0xFF34D399 : 0xFF047857);
            case ClusterLayoutConfig.PRESET_AURORA_WING:
                return base.withAccent(night ? 0xFF2DD4BF : 0xFF0F766E, night ? 0xFFA78BFA : 0xFF6D28D9);
            case ClusterLayoutConfig.PRESET_VINYL_STAGE:
                return base.withAccent(night ? 0xFFC084FC : 0xFF7C3AED, night ? 0xFF38BDF8 : 0xFF0369A1);
            case ClusterLayoutConfig.PRESET_CYBER_TRACK:
                return base.withAccent(night ? 0xFFFF6B2C : 0xFFEA580C, night ? 0xFF34D399 : 0xFF047857);
            case ClusterLayoutConfig.PRESET_MINIMALIST_ZEN:
                return base.withAccent(night ? 0xFF60A5FA : 0xFF2563EB, night ? 0xFF34D399 : 0xFF047857);
            case ClusterLayoutConfig.PRESET_AERO_HUD:
                return base.withAccent(night ? 0xFF22D3EE : 0xFF0891B2, night ? 0xFF34D399 : 0xFF059669);
            case ClusterLayoutConfig.PRESET_RETRO_PIXEL:
                return base.withAccent(night ? 0xFFFF3EA5 : 0xFFDB2777, night ? 0xFF22D3EE : 0xFF0891B2);
            default:
                return base;
        }
    }

    public static int withAlpha(int argb, float alphaFactor) {
        int a = (argb >>> 24) & 0xFF;
        int na = Math.max(0, Math.min(255, Math.round(a * alphaFactor)));
        return (na << 24) | (argb & 0x00FFFFFF);
    }

    public static int setAlpha(int argb, int alpha) {
        int na = Math.max(0, Math.min(255, alpha));
        return (na << 24) | (argb & 0x00FFFFFF);
    }

    public static int darken(int argb, float factor) {
        int r = Math.round(((argb >> 16) & 0xFF) * (1f - factor));
        int g = Math.round(((argb >> 8) & 0xFF) * (1f - factor));
        int b = Math.round((argb & 0xFF) * (1f - factor));
        return (argb & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    public static int lighten(int argb, float factor) {
        int r = Math.round(((argb >> 16) & 0xFF) + (255 - ((argb >> 16) & 0xFF)) * factor);
        int g = Math.round(((argb >> 8) & 0xFF) + (255 - ((argb >> 8) & 0xFF)) * factor);
        int b = Math.round((argb & 0xFF) + (255 - (argb & 0xFF)) * factor);
        return (argb & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    /** Blends two ARGB colors (factor 0 = c1, 1 = c2). */
    public static int mix(int c1, int c2, float factor) {
        float f = Math.max(0f, Math.min(1f, factor));
        int a = Math.round(((c1 >>> 24) & 0xFF) * (1 - f) + ((c2 >>> 24) & 0xFF) * f);
        int r = Math.round(((c1 >> 16) & 0xFF) * (1 - f) + ((c2 >> 16) & 0xFF) * f);
        int g = Math.round(((c1 >> 8) & 0xFF) * (1 - f) + ((c2 >> 8) & 0xFF) * f);
        int b = Math.round((c1 & 0xFF) * (1 - f) + (c2 & 0xFF) * f);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
