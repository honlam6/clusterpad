package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** Theme profiles + preference keys shared by the UI, nav bridge and media service (v3.8). */
public class ThemeState {
    public static final String PREFS = "cluster_prefs";
    public static final String KEY_THEME = "theme";
    public static final String KEY_THEME_AUTO = "theme_auto";
    public static final String KEY_THEME_MODE = "theme_mode";    // auto | day | night (placeholder for future downloadable theme packs)
    public static final String THEME_MODE_AUTO = "auto";
    public static final String THEME_MODE_DAY = "day";
    public static final String THEME_MODE_NIGHT = "night";
    public static final String KEY_AMAP_NAV = "amap_nav";
    public static final String KEY_BT_LYRICS = "bt_lyrics";
    public static final String KEY_SYNC_DATE = "sync_date";
    public static final String KEY_HOST = "host";
    public static final String KEY_PORT = "port";
    public static final String KEY_SRC_IP = "src_ip";

    public static class Profile {
        public final String name, bg, navBg, pillBg, mapMask, albumFrame;
        public final String cardBg, cardBorder, date, turn, road, remain, eta;
        public final String lyricCur, lyricOth, trafficOk, speedAccent;
        public final int cardBgInt, cardBorderInt, dateInt, turnInt, roadInt,
                remainInt, etaInt, lyricCurInt, lyricOthInt;

        Profile(String name, String bg, String navBg, String pillBg, String mapMask, String albumFrame,
                String cardBg, String cardBorder, String date,
                String turn, String road, String remain, String eta,
                String lyricCur, String lyricOth, String trafficOk, String speedAccent) {
            this.name = name; this.bg = bg;
            this.navBg = navBg; this.pillBg = pillBg; this.mapMask = mapMask; this.albumFrame = albumFrame;
            this.cardBg = cardBg; this.cardBorder = cardBorder; this.date = date;
            this.turn = turn; this.road = road; this.remain = remain; this.eta = eta;
            this.lyricCur = lyricCur; this.lyricOth = lyricOth;
            this.trafficOk = trafficOk; this.speedAccent = speedAccent;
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

    public static final Profile DAY = new Profile(
            "day", "Bg_2", "NavCardBg_Day", "PillBg_Day", "MapMask_Day", "AlbumFrame_Day",
            "#F5FAFF", "#B8C8DC", "#000000",
            "#000000", "#0B1522", "#1F2F45", "#2E4058",
            "#000000", "#2E4058", "#0E9F6E", "#1D68D8");

    public static final Profile NIGHT = new Profile(
            "night", "Bg_1", "NavCardBg_Night", "PillBg_Night", "MapMask_Night", "AlbumFrame_Night",
            "#0D182E", "#2A3E57", "#FFFFFF",
            "#FFFFFF", "#FFFFFF", "#E2EEFF", "#D0E0F5",
            "#FFFFFF", "#D6E4F5", "#4CFFB0", "#8FD8FF");

    // Placeholder extension point: future downloadable theme packs can register extra Profile entries here.

    public static Profile forName(String name) {
        if ("day".equals(name)) return DAY;
        return NIGHT;
    }

    public static String effectiveTheme(Context ctx) {
        String m = mode(ctx);
        if (THEME_MODE_DAY.equals(m)) return "day";
        if (THEME_MODE_NIGHT.equals(m)) return "night";
        return systemNight(ctx) ? "night" : "day";
    }

    public static void migrateThemeMode(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (sp.contains(KEY_THEME_MODE)) {
            String cur = sp.getString(KEY_THEME_MODE, THEME_MODE_AUTO);
            if ("purple".equals(cur)) {
                sp.edit().putString(KEY_THEME_MODE, THEME_MODE_AUTO).apply();
            }
            return;
        }
        String m;
        if (sp.getBoolean(KEY_THEME_AUTO, false)) {
            m = THEME_MODE_AUTO;
        } else {
            String t = sp.getString(KEY_THEME, "");
            m = THEME_MODE_DAY.equals(t) ? THEME_MODE_DAY
                    : THEME_MODE_NIGHT.equals(t) ? THEME_MODE_NIGHT : THEME_MODE_AUTO;
        }
        sp.edit().putString(KEY_THEME_MODE, m).apply();
    }

    public static boolean isFollowSystem(Context ctx) {
        return THEME_MODE_AUTO.equals(mode(ctx));
    }

    public static boolean isNight(Context ctx) {
        return !THEME_MODE_DAY.equals(effectiveTheme(ctx));
    }

    private static String mode(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String m = sp.getString(KEY_THEME_MODE, THEME_MODE_AUTO);
        return THEME_MODE_DAY.equals(m) || THEME_MODE_NIGHT.equals(m) ? m : THEME_MODE_AUTO;
    }

    public static boolean systemNight(Context ctx) {
        // 1. Authoritative source: live OEM cluster hardware Day/Night state (v3.7+ subtype 25)!
        //    Matches the exact byte (0x2207dfe0 & 0x3F) that drives OEM Bg_1/Bg_2 and OEM text color!
        int oem = ReverseChannel.get().getOemTheme();
        if (oem == 1) return true;  // Night (Bg_1 / white text)
        if (oem == 2) return false; // Day   (Bg_2 / black text)

        // 2. Fallback when cluster is offline or < v3.7: check car head-unit settings / UiMode
        try {
            android.content.ContentResolver cr = ctx.getContentResolver();
            String[] keys = {"night_mode", "day_night_mode", "sgmw_day_night", "car_day_night_mode",
                    "ui_night_mode", "sgmw_theme_mode"};
            for (String k : keys) {
                int v = android.provider.Settings.System.getInt(cr, k, -1);
                if (v == 1) return true;
                if (v == 0) return false;
                int vg = android.provider.Settings.Global.getInt(cr, k, -1);
                if (vg == 1) return true;
                if (vg == 0) return false;
            }
        } catch (Throwable ignored) {}
        try {
            android.app.UiModeManager umm = (android.app.UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE);
            if (umm != null) {
                int nm = umm.getNightMode();
                if (nm == android.app.UiModeManager.MODE_NIGHT_YES) return true;
                if (nm == android.app.UiModeManager.MODE_NIGHT_NO) return false;
            }
        } catch (Throwable ignored) {}
        try {
            int ui = ctx.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            if (ui == android.content.res.Configuration.UI_MODE_NIGHT_YES) return true;
        } catch (Throwable ignored) {}
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour < 6 || hour >= 18;
    }

    public static void applyCurrent(Protocol.Sender sender, Context ctx) {
        apply(sender, effectiveTheme(ctx));
    }

    /** Send background + glassmorphic surface assets + all color tokens for the selected profile. */
    public static void apply(Protocol.Sender sender, String themeName) {
        if (sender == null) return;
        Profile p = forName(themeName);
        List<byte[]> f = new ArrayList<>();
        f.add(Protocol.setImage(Protocol.ID_DRIVING_BG, p.bg));
        if (ReverseChannel.get().supportsV3()) {
            // Single clean rounded glass card drawn by the card view itself (no PNG-in-box layering).
            f.add(Protocol.setVisible(Protocol.ID_NAV_BG, false));
            f.add(Protocol.setBgColor(Protocol.ID_NAV_CARD, p.cardBg));
            f.add(Protocol.setBorderColor(Protocol.ID_NAV_CARD, p.cardBorder));
            f.add(Protocol.setStyle(Protocol.ID_NAV_CARD, "round_radius", "22"));
            f.add(Protocol.setVisible(Protocol.ID_PILL_BG, false));
            f.add(Protocol.setVisible(Protocol.ID_DYN7, false));
            f.add(Protocol.setImage(Protocol.ID_MAP_MASK, p.mapMask));
            f.add(Protocol.setImage(Protocol.ID_ALBUM_FRAME, p.albumFrame));
            f.add(Protocol.setColor(Protocol.ID_SONG_TITLE, p.lyricCur));
            f.add(Protocol.setColor(Protocol.ID_SONG_ARTIST, p.lyricOth));
        } else {
            f.add(Protocol.setBgColor(Protocol.ID_NAV_CARD, p.cardBg));
            f.add(Protocol.setBorderColor(Protocol.ID_NAV_CARD, p.cardBorder));
        }
        f.add(Protocol.setColor(Protocol.ID_DATE, p.date));
        f.add(Protocol.setColor(Protocol.ID_NAV_TURN, p.turn));
        f.add(Protocol.setColor(Protocol.ID_NAV_ROAD, p.road));
        f.add(Protocol.setColor(Protocol.ID_NAV_REMAIN, p.remain));
        f.add(Protocol.setColor(Protocol.ID_NAV_ETA, p.eta));
        f.add(Protocol.setColor(Protocol.ID_LYRIC1, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC2, p.lyricCur));
        f.add(Protocol.setColor(Protocol.ID_LYRIC3, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC4, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC5, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC2B, p.lyricCur));
        f.add(Protocol.setVisible(Protocol.ID_LYRIC2B, true));
        sender.sendAllForce(f);
    }

    public static String todayLabel() {
        Calendar c = Calendar.getInstance();
        String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        return (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 "
                + wd[c.get(Calendar.DAY_OF_WEEK) - 1];
    }
}
