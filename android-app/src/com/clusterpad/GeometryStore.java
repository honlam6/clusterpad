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

    /** Persisted/custom/auto geometry in absolute screen pixels (never null). */
    public static int[] get(Context ctx, int id) {
        return UiStyle.absoluteGeometry(ctx, id);
    }

    /** Save geometry expressed in absolute screen pixels (children converted to parent-relative). */
    public static void save(Context ctx, int id, int x, int y, int w, int h) {
        UiStyle.saveAbsoluteGeometry(ctx, id, x, y, w, h);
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
        sender.send(UiStyle.geometryFrame(ctx, id));
    }
}
