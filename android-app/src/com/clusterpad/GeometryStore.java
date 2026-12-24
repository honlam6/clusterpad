package com.clusterpad;

import android.content.Context;

import java.util.List;

/**
 * Thin adapter over UiStyle's geometry tables kept for the tuning UI call sites.
 * Persistence lives in UiStyle (same "geo_<id>" pref keys).
 */
public final class GeometryStore {
    private GeometryStore() {}

    public static int[] ids() {
        return UiStyle.WIDGET_IDS;
    }

    public static String name(int id) {
        return UiStyle.widgetName(id);
    }

    /** Persisted geometry or firmware default (never null). */
    public static int[] get(Context ctx, int id) {
        return UiStyle.geometry(ctx, id);
    }

    public static void save(Context ctx, int id, int x, int y, int w, int h) {
        UiStyle.saveGeometry(ctx, id, x, y, w, h);
    }

    public static void clear(Context ctx, int id) {
        UiStyle.clearGeometry(ctx, id);
    }

    /** Re-send every persisted geometry (called on app start / cluster reconnect). */
    public static List<byte[]> replay(Context ctx) {
        return UiStyle.geometryFrames(ctx);
    }

    public static void sendAllReplay(Context ctx, Protocol.Sender sender) {
        if (sender == null) return;
        sender.sendAll(UiStyle.geometryFrames(ctx));
    }

    public static void sendDefault(Context ctx, Protocol.Sender sender, int id) {
        if (sender == null) return;
        int[] d = UiStyle.defaultGeometry(id);
        if (id == Protocol.ID_LYRIC2B) {
            int[] g2 = UiStyle.geometry(ctx, Protocol.ID_LYRIC2);
            sender.send(Protocol.setGeometry(id, g2[0] + 1, g2[1] + 1, g2[2], g2[3]));
            return;
        }
        sender.send(Protocol.setGeometry(id, d[0], d[1], d[2], d[3]));
    }
}
