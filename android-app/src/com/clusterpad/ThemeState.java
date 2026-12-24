package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** Theme profiles + preference keys shared by the UI, nav bridge and media service. */
public class ThemeState {
    public static final String PREFS = "cluster_prefs";
    public static final String KEY_THEME = "theme";              // legacy manual palette key (kept in sync)
    public static final String KEY_THEME_AUTO = "theme_auto";    // legacy clock-follow flag (migrated)
    public static final String KEY_THEME_MODE = "theme_mode";    // auto | day | night | purple
    public static final String THEME_MODE_AUTO = "auto";         // follow the head unit day/night signal
    public static final String THEME_MODE_DAY = "day";
    public static final String THEME_MODE_NIGHT = "night";
    public static final String THEME_MODE_PURPLE = "purple";
    public static final String KEY_AMAP_NAV = "amap_nav";        // amap broadcast receiver
    public static final String KEY_BT_LYRICS = "bt_lyrics";      // media session lyrics
    public static final String KEY_SYNC_DATE = "sync_date";      // auto date on cluster
    public static final String KEY_HOST = "host";
    public static final String KEY_PORT = "port";
    public static final String KEY_SRC_IP = "src_ip";

    public static class Profile {
        public final String name, bg;
        public final String cardBg, cardBorder, date, turn, road, remain, eta;
        public final String lyricCur, lyricOth;
        public final int cardBgInt, cardBorderInt, dateInt, turnInt, roadInt,
                remainInt, etaInt, lyricCurInt, lyricOthInt;

        Profile(String name, String bg, String cardBg, String cardBorder, String date,
                String turn, String road, String remain, String eta,
                String lyricCur, String lyricOth) {
            this.name = name; this.bg = bg;
            this.cardBg = cardBg; this.cardBorder = cardBorder; this.date = date;
            this.turn = turn; this.road = road; this.remain = remain; this.eta = eta;
            this.lyricCur = lyricCur; this.lyricOth = lyricOth;
            this.cardBgInt = Color.parseColor(cardBg);
            this.cardBorderInt = Color.parseColor(cardBorder);
            this.dateInt = Color.parseColor(date);
            this.turnInt = Color.parseColor(turn);
            this.roadInt = Color.parseColor(road);
            this.remainInt = Color.parseColor(remain);
            this.etaInt = Color.parseColor(eta);
            this.lyricCurInt = Color.parseColor(lyricCur);
            this.lyricOthInt = Color.parseColor(lyricOth);
        }
    }

    public static final Profile DAY = new Profile("day", "Bg_2",
            "#F5FAFF", "#3B82F6", "#080D11",
            "#0B1522", "#1F2D3D", "#4A5B70", "#4A5B70",
            "#0F1E33", "#4A607A");
    public static final Profile NIGHT = new Profile("night", "Bg_1",
            "#121E36", "#3B82F6", "#EAF2FF",
            "#EAF2FF", "#C7D5EA", "#9FB3D1", "#7F93B0",
            "#FFFFFF", "#FFFFFF");
    public static final Profile PURPLE = new Profile("purple", "CustomBg2",
            "#1B1230", "#8B5CF6", "#C9B3E6",
            "#F2E9FF", "#D9C7F5", "#B9A2DC", "#9A82C0",
            "#FFFFFF", "#E5B8F4");

    public static Profile forName(String name) {
        if ("day".equals(name)) return DAY;
        if ("purple".equals(name)) return PURPLE;
        return NIGHT;
    }

    public static String effectiveTheme(Context ctx) {
        String m = mode(ctx);
        if (THEME_MODE_DAY.equals(m)) return "day";
        if (THEME_MODE_PURPLE.equals(m)) return "purple";
        if (THEME_MODE_NIGHT.equals(m)) return "night";
        return systemNight(ctx) ? "night" : "day";
    }

    /**
     * One-time migration from the legacy keys: a previous clock-follow flag becomes the
     * new system-follow mode; an explicit palette choice becomes the forced mode.
     */
    public static void migrateThemeMode(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (sp.contains(KEY_THEME_MODE)) return;
        String m;
        if (sp.getBoolean(KEY_THEME_AUTO, false)) {
            m = THEME_MODE_AUTO;
        } else {
            String t = sp.getString(KEY_THEME, "");
            m = THEME_MODE_DAY.equals(t) ? THEME_MODE_DAY
                    : THEME_MODE_PURPLE.equals(t) ? THEME_MODE_PURPLE : THEME_MODE_NIGHT;
        }
        sp.edit().putString(KEY_THEME_MODE, m).apply();
    }

    /** true when the palette follows the head unit's day/night signal. */
    public static boolean isFollowSystem(Context ctx) {
        return THEME_MODE_AUTO.equals(mode(ctx));
    }

    private static String mode(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String m = sp.getString(KEY_THEME_MODE, THEME_MODE_AUTO);
        return THEME_MODE_DAY.equals(m) || THEME_MODE_NIGHT.equals(m) || THEME_MODE_PURPLE.equals(m)
                ? m : THEME_MODE_AUTO;
    }

    /** System-wide night flag as reported by the head unit (vehicle day/night signal). */
    public static boolean systemNight(Context ctx) {
        try {
            int ui = ctx.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return ui == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            return hour < 6 || hour >= 18;
        }
    }

    /** Send background + all color ids for the currently effective profile. */
    public static void applyCurrent(Protocol.Sender sender, Context ctx) {
        apply(sender, effectiveTheme(ctx));
    }

    /** Send background + all color ids for the selected profile. */
    public static void apply(Protocol.Sender sender, String themeName) {
        if (sender == null) return;
        Profile p = forName(themeName);
        List<byte[]> f = new ArrayList<>();
        f.add(Protocol.setImage(Protocol.ID_DRIVING_BG, p.bg));
        f.add(Protocol.setColor(Protocol.ID_DATE, p.date));
        f.add(Protocol.setColor(Protocol.ID_NAV_TURN, p.turn));
        f.add(Protocol.setColor(Protocol.ID_NAV_ROAD, p.road));
        f.add(Protocol.setColor(Protocol.ID_NAV_REMAIN, p.remain));
        f.add(Protocol.setColor(Protocol.ID_NAV_ETA, p.eta));
        f.add(Protocol.setBgColor(Protocol.ID_NAV_CARD, p.cardBg));
        f.add(Protocol.setBorderColor(Protocol.ID_NAV_CARD, p.cardBorder));
        f.add(Protocol.setColor(Protocol.ID_LYRIC1, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC2, p.lyricCur));
        f.add(Protocol.setColor(Protocol.ID_LYRIC2B, p.lyricCur));
        f.add(Protocol.setColor(Protocol.ID_LYRIC3, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC4, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC5, p.lyricOth));
        sender.sendAllForce(f);
    }

    public static String todayLabel() {
        Calendar c = Calendar.getInstance();
        String[] wd = {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};
        return (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 "
                + wd[c.get(Calendar.DAY_OF_WEEK) - 1];
    }
}
