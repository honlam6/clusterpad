package com.clusterpad;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;

/** ClusterPad v6.0 pure-Java cockpit design tokens (colors, radii, typography, touch sizes). */
public final class UiTokens {
    // 4-level deep-space surface hierarchy
    public static final int BG_CANVAS = 0xFF050A14;
    public static final int SURFACE_1 = 0xFF0B1424;
    public static final int SURFACE_2 = 0xFF111E33;
    public static final int SURFACE_ELEVATED = 0xFF172844;
    public static final int BORDER = 0xFF1A2B45;
    public static final int BORDER_BRIGHT = 0xFF2A4466;

    // Semantic colors
    public static final int ACCENT = 0xFF38BDF8;
    public static final int ACCENT_DEEP = 0xFF2563EB;
    public static final int ACCENT_BG = 0xFF173A6B;
    public static final int SUCCESS = 0xFF22C55E;
    public static final int SUCCESS_BG = 0xFF103426;
    public static final int WARN = 0xFFF59E0B;
    public static final int WARN_BG = 0xFF33260E;
    public static final int DANGER = 0xFFF43F5E;
    public static final int DANGER_BG = 0xFF3A1620;

    // Text (WCAG AA+ for bright car interiors)
    public static final int TEXT_PRIMARY = 0xFFF1F5F9;
    public static final int TEXT_SECONDARY = 0xFFB8CCE4;
    public static final int TEXT_MUTED = 0xFF7B93B2;

    // Spacing / radii / touch targets (dp)
    public static final float CARD_RADIUS = 16f;
    public static final float BTN_RADIUS = 12f;
    public static final float CARD_PAD = 14f;
    public static final int TOUCH_PRIMARY_DP = 48;
    public static final int TOUCH_CHIP_DP = 40;
    public static final int GAP_DP = 10;

    // Typography (sp)
    public static final float SP_TITLE = 18f;
    public static final float SP_CARD_TITLE = 15f;
    public static final float SP_BODY = 13.5f;
    public static final float SP_CAPTION = 12f;

    private UiTokens() {}

    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable rr(int fill, float radiusDp, int strokeColor, float strokeDp, Context ctx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0) g.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        return g;
    }

    public static StateListDrawable stateful(int normal, int pressed, float radiusDp, int strokeColor, Context ctx) {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_pressed}, rr(pressed, radiusDp, strokeColor, 1, ctx));
        sd.addState(new int[]{}, rr(normal, radiusDp, strokeColor, 1, ctx));
        return sd;
    }
}
