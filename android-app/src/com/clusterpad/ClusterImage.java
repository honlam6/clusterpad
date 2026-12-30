package com.clusterpad;

/**
 * Pure-Java image handle shared by the Android Canvas backend (wraps android.graphics.Bitmap)
 * and the JVM AWT preview backend (wraps java.awt.image.BufferedImage).
 * Render code never touches platform image types directly.
 */
public final class ClusterImage {
    public final Object impl;
    public final int width;
    public final int height;

    public ClusterImage(Object impl, int width, int height) {
        this.impl = impl;
        this.width = width;
        this.height = height;
    }

    public boolean valid() {
        return impl != null && width > 0 && height > 0;
    }
}
