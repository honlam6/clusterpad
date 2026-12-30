package com.clusterpad;

import android.graphics.Bitmap;
import android.graphics.Canvas;

/** Android ClusterBackend + Bitmap <-> ClusterImage helpers. */
public final class AndroidClusterBackend implements ClusterBackend {
    public static final AndroidClusterBackend INSTANCE = new AndroidClusterBackend();

    private AndroidClusterBackend() {}

    @Override public ClusterCanvas canvasFor(ClusterImage target) {
        if (target == null || !(target.impl instanceof Bitmap)) return null;
        return new AndroidClusterCanvas(new Canvas((Bitmap) target.impl));
    }

    @Override public ClusterImage createImage(int w, int h) {
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        return new ClusterImage(bm, w, h);
    }

    @Override public int[] readPixels(ClusterImage img) {
        if (img == null || !img.valid() || !(img.impl instanceof Bitmap)) return null;
        Bitmap bm = (Bitmap) img.impl;
        if (bm.isRecycled()) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        return px;
    }

    @Override public ClusterImage fromPixels(int[] px, int w, int h) {
        Bitmap bm = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        return new ClusterImage(bm, w, h);
    }

    /** Wraps an Android Bitmap (returns null for null/recycled). */
    public static ClusterImage wrap(Bitmap bm) {
        if (bm == null || bm.isRecycled()) return null;
        return new ClusterImage(bm, bm.getWidth(), bm.getHeight());
    }

    /** Extracts the underlying Bitmap (may be null). */
    public static Bitmap bitmap(ClusterImage img) {
        if (img == null || !(img.impl instanceof Bitmap)) return null;
        Bitmap bm = (Bitmap) img.impl;
        return bm.isRecycled() ? null : bm;
    }
}
