package com.clusterpad;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** Reusable pure-Java cockpit UI component factory (no AndroidX / Gradle dependencies). */
public final class UiComponents {
    public interface IntConsumer { void accept(int v); }

    private UiComponents() {}

    public static int dp(Context ctx, float v) { return UiTokens.dp(ctx, v); }

    public static LinearLayout row(Context ctx) {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    public static TextView tv(Context ctx, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return t;
    }

    public static TextView hint(Context ctx, String text) {
        TextView t = tv(ctx, text, UiTokens.SP_CAPTION, UiTokens.TEXT_MUTED, false);
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    public static Button btn(Context ctx, String text, boolean primary, boolean danger, Runnable onClick) {
        Button b = new Button(ctx);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(UiTokens.SP_BODY);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setMinHeight(dp(ctx, UiTokens.TOUCH_PRIMARY_DP));
        b.setMinimumHeight(dp(ctx, UiTokens.TOUCH_PRIMARY_DP));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));
        b.setStateListAnimator(null);
        if (danger) {
            b.setTextColor(0xFFFFB8C2);
            b.setBackground(UiTokens.stateful(UiTokens.DANGER_BG, 0xFF52212C, UiTokens.BTN_RADIUS, UiTokens.DANGER, ctx));
        } else if (primary) {
            b.setTextColor(0xFFFFFFFF);
            b.setBackground(UiTokens.stateful(0xFF1D4ED8, 0xFF1740B0, UiTokens.BTN_RADIUS, UiTokens.ACCENT, ctx));
        } else {
            b.setTextColor(UiTokens.TEXT_PRIMARY);
            b.setBackground(UiTokens.stateful(UiTokens.SURFACE_2, UiTokens.SURFACE_ELEVATED, UiTokens.BTN_RADIUS, UiTokens.BORDER_BRIGHT, ctx));
        }
        if (onClick != null) b.setOnClickListener(v -> onClick.run());
        return b;
    }

    public static Button chip(Context ctx, String text, Runnable onClick) {
        Button b = btn(ctx, text, false, false, onClick);
        b.setTextSize(13f);
        b.setMinHeight(dp(ctx, UiTokens.TOUCH_CHIP_DP));
        b.setMinimumHeight(dp(ctx, UiTokens.TOUCH_CHIP_DP));
        b.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        return b;
    }

    public static void styleToggle(Button b, boolean active) {
        Context ctx = b.getContext();
        if (active) {
            b.setTextColor(0xFFFFFFFF);
            b.setBackground(UiTokens.rr(UiTokens.ACCENT_BG, UiTokens.BTN_RADIUS, UiTokens.ACCENT, 1.2f, ctx));
        } else {
            b.setTextColor(UiTokens.TEXT_SECONDARY);
            b.setBackground(UiTokens.rr(UiTokens.SURFACE_2, UiTokens.BTN_RADIUS, UiTokens.BORDER, 1f, ctx));
        }
    }

    public static CheckBox check(Context ctx, String text, boolean checked, CompoundButton.OnCheckedChangeListener l) {
        CheckBox cb = new CheckBox(ctx);
        cb.setText(text);
        cb.setTextSize(13f);
        cb.setTextColor(UiTokens.TEXT_SECONDARY);
        cb.setChecked(checked);
        cb.setButtonTintList(android.content.res.ColorStateList.valueOf(UiTokens.ACCENT));
        cb.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 4), dp(ctx, 2));
        cb.setMinHeight(dp(ctx, 36));
        if (l != null) cb.setOnCheckedChangeListener(l);
        return cb;
    }

    /** Modern card with a 3dp accent bar, title and optional right-side badge. */
    public static LinearLayout card(Context ctx, String title, String badge) {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(UiTokens.rr(UiTokens.SURFACE_1, UiTokens.CARD_RADIUS, UiTokens.BORDER, 1f, ctx));
        c.setPadding(dp(ctx, UiTokens.CARD_PAD), dp(ctx, 12), dp(ctx, UiTokens.CARD_PAD), dp(ctx, 12));
        LinearLayout head = row(ctx);
        View bar = new View(ctx);
        bar.setBackground(UiTokens.rr(UiTokens.ACCENT, 2f, 0, 0, ctx));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(ctx, 3), dp(ctx, 16));
        blp.setMargins(0, 0, dp(ctx, 8), 0);
        head.addView(bar, blp);
        TextView t = tv(ctx, title, UiTokens.SP_CARD_TITLE, UiTokens.TEXT_PRIMARY, true);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (badge != null && !badge.isEmpty()) {
            TextView b = statusPill(ctx, UiTokens.ACCENT, badge);
            head.addView(b);
        }
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, 0, 0, dp(ctx, 8));
        c.addView(head, hlp);
        return c;
    }

    public static void addRow(LinearLayout parent, View child, float weight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.setMargins(0, 0, dp(parent.getContext(), 6), 0);
        parent.addView(child, lp);
    }

    public static void addGap(LinearLayout parent, View child, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(parent.getContext(), bottomDp));
        parent.addView(child, lp);
    }

    public static TextView statusPill(Context ctx, int dotColor, String text) {
        TextView t = tv(ctx, "● " + text, 12f, dotColor, true);
        t.setPadding(dp(ctx, 9), dp(ctx, 4), dp(ctx, 9), dp(ctx, 4));
        int bg = (0xFF << 24) | (dotColor & 0xFFFFFF);
        GradientDrawable g = new GradientDrawable();
        g.setColor(ClusterPalette.mix(UiTokens.SURFACE_2, bg, 0.22f));
        g.setCornerRadius(dp(ctx, 12));
        g.setStroke(dp(ctx, 1), ClusterPalette.withAlpha(dotColor, 0.55f));
        t.setBackground(g);
        return t;
    }

    /** Segmented control; returns container whose children are the segment buttons (tag = index). */
    public static LinearLayout segmented(Context ctx, String[] labels, int selected, IntConsumer onSelect) {
        LinearLayout seg = row(ctx);
        seg.setBackground(UiTokens.rr(0xFF070E1A, 12f, UiTokens.BORDER, 1f, ctx));
        seg.setPadding(dp(ctx, 3), dp(ctx, 3), dp(ctx, 3), dp(ctx, 3));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            Button b = new Button(ctx);
            b.setAllCaps(false);
            b.setText(labels[i]);
            b.setTextSize(12.5f);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            b.setMinHeight(dp(ctx, 38));
            b.setMinimumHeight(dp(ctx, 38));
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(dp(ctx, 6), dp(ctx, 4), dp(ctx, 6), dp(ctx, 4));
            b.setStateListAnimator(null);
            b.setTag(idx);
            b.setOnClickListener(v -> {
                setSegmented(seg, idx);
                if (onSelect != null) onSelect.accept(idx);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(ctx, 2), 0, dp(ctx, 2), 0);
            seg.addView(b, lp);
        }
        setSegmented(seg, selected);
        return seg;
    }

    public static void setSegmented(LinearLayout seg, int selected) {
        if (seg == null) return;
        Context ctx = seg.getContext();
        for (int i = 0; i < seg.getChildCount(); i++) {
            View v = seg.getChildAt(i);
            if (!(v instanceof Button)) continue;
            Button b = (Button) v;
            boolean act = v.getTag() instanceof Integer && ((Integer) v.getTag()) == selected;
            if (act) {
                b.setTextColor(0xFFFFFFFF);
                b.setBackground(UiTokens.rr(0xFF1D4ED8, 10f, UiTokens.ACCENT, 1f, ctx));
            } else {
                b.setTextColor(UiTokens.TEXT_MUTED);
                b.setBackground(UiTokens.rr(0x00000000, 10f, 0, 0, ctx));
            }
        }
    }

    /** Style picker card with accent swatch, name, subtitle and badge. */
    public static LinearLayout styleGridCard(Context ctx, ClusterStyle style, boolean selected, boolean night, Runnable onClick) {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setTag(style.id());
        c.setPadding(dp(ctx, 10), dp(ctx, 9), dp(ctx, 10), dp(ctx, 9));
        c.setClickable(true);
        c.setFocusable(true);
        View bar = new View(ctx);
        int acc = style.cardAccent(night);
        bar.setBackground(UiTokens.rr(acc, 2f, 0, 0, ctx));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 4));
        blp.setMargins(0, 0, 0, dp(ctx, 7));
        c.addView(bar, blp);
        LinearLayout top = row(ctx);
        top.addView(tv(ctx, style.displayName(), 14f, UiTokens.TEXT_PRIMARY, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView bd = tv(ctx, style.badge(), 10f, UiTokens.ACCENT, true);
        bd.setPadding(dp(ctx, 6), dp(ctx, 2), dp(ctx, 6), dp(ctx, 2));
        bd.setBackground(UiTokens.rr(0x3338BDF8, 9f, 0, 0, ctx));
        top.addView(bd);
        c.addView(top);
        TextView sub = hint(ctx, style.subtitle());
        sub.setTextSize(11f);
        c.addView(sub);
        styleGridCardSelected(c, selected, night, style);
        if (onClick != null) c.setOnClickListener(v -> onClick.run());
        return c;
    }

    public static void styleGridCardSelected(LinearLayout card, boolean selected, boolean night, ClusterStyle style) {
        Context ctx = card.getContext();
        int acc = style.cardAccent(night);
        card.setBackground(UiTokens.rr(selected ? ClusterPalette.mix(UiTokens.SURFACE_1, acc, 0.16f) : UiTokens.SURFACE_1,
                14f, selected ? acc : UiTokens.BORDER, selected ? 1.8f : 1f, ctx));
        if (card.getChildCount() > 0) {
            View bar = card.getChildAt(0);
            bar.setBackground(UiTokens.rr(acc, 2f, 0, 0, ctx));
        }
    }

    /** Unified slider row with real-time value pill and one-tap reset to default. */
    public static final class SliderTile {
        public final LinearLayout root;
        public final SeekBar bar;
        public final TextView value;
        private final String unit;
        private final int min;
        private final int def;
        private boolean loading = false;

        SliderTile(LinearLayout root, SeekBar bar, TextView value, String unit, int min, int def) {
            this.root = root;
            this.bar = bar;
            this.value = value;
            this.unit = unit;
            this.min = min;
            this.def = def;
        }

        public void setValue(int v) {
            int c = Math.max(min, Math.min(min + bar.getMax(), v));
            loading = true;
            bar.setProgress(c - min);
            value.setText(c + unit);
            loading = false;
        }

        boolean isLoading() { return loading; }
    }

    public static SliderTile sliderTile(Context ctx, String label, int min, int max, int init, String unit, IntConsumer onChange) {
        LinearLayout r = row(ctx);
        TextView lab = tv(ctx, label, 12.5f, UiTokens.TEXT_SECONDARY, false);
        r.addView(lab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.30f));
        SeekBar sb = new SeekBar(ctx);
        sb.setMax(Math.max(1, max - min));
        sb.setProgress(Math.max(0, Math.min(max - min, init - min)));
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(UiTokens.ACCENT));
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFF7DD3FC));
        r.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.46f));
        TextView val = tv(ctx, init + unit, 12.5f, UiTokens.TEXT_PRIMARY, true);
        val.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        r.addView(val, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.17f));
        final SliderTile[] holder = new SliderTile[1];
        Button reset = chip(ctx, "↺", () -> {
            holder[0].setValue(init);
            if (onChange != null) onChange.accept(init);
        });
        reset.setTextSize(13f);
        reset.setPadding(dp(ctx, 6), 0, dp(ctx, 6), 0);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(ctx, 34), dp(ctx, 34));
        r.addView(reset, rlp);
        SliderTile tile = new SliderTile(r, sb, val, unit, min, init);
        holder[0] = tile;
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = min + progress;
                val.setText(v + unit);
                if (fromUser && !tile.isLoading() && onChange != null) onChange.accept(v);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        return tile;
    }

    /** Collapsible advanced section (keeps default UI calm and breathable). */
    public static LinearLayout collapsible(Context ctx, String title, boolean expanded, View content) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        Button head = chip(ctx, (expanded ? "▾ " : "▸ ") + title, null);
        head.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        content.setVisibility(expanded ? View.VISIBLE : View.GONE);
        final boolean[] open = { expanded };
        head.setOnClickListener(v -> {
            open[0] = !open[0];
            content.setVisibility(open[0] ? View.VISIBLE : View.GONE);
            head.setText((open[0] ? "▾ " : "▸ ") + title);
        });
        box.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(ctx, 6), 0, 0);
        box.addView(content, clp);
        return box;
    }
}
