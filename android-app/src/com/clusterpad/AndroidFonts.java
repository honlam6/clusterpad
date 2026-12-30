package com.clusterpad;

import android.content.Context;
import android.graphics.Typeface;

/** Loads the bundled open-source digit font (Barlow Semi Condensed SemiBold, OFL) on Android. */
public final class AndroidFonts {
    private static volatile Typeface digit;
    private static volatile Typeface normal;
    private static volatile Typeface bold;

    private AndroidFonts() {}

    public static void init(Context ctx) {
        if (ctx == null) return;
        if (digit == null) {
            try {
                digit = Typeface.createFromAsset(ctx.getAssets(), ClusterTypography.DIGIT_FONT_ASSET);
            } catch (Throwable t) {
                digit = Typeface.create("sans-serif-condensed", Typeface.BOLD);
            }
        }
        if (normal == null) normal = Typeface.create("sans-serif", Typeface.NORMAL);
        if (bold == null) bold = Typeface.create("sans-serif-medium", Typeface.BOLD);
    }

    public static Typeface digit() {
        Typeface t = digit;
        return t != null ? t : Typeface.create("sans-serif-condensed", Typeface.BOLD);
    }

    public static Typeface normal() {
        Typeface t = normal;
        return t != null ? t : Typeface.SANS_SERIF;
    }

    public static Typeface bold() {
        Typeface t = bold;
        return t != null ? t : Typeface.DEFAULT_BOLD;
    }

    public static Typeface forRole(int role) {
        if (role == ClusterPaint.TF_DIGIT) return digit();
        if (role == ClusterPaint.TF_BOLD) return bold();
        return normal();
    }
}
