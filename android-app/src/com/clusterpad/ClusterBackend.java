package com.clusterpad;

/**
 * Platform image/canvas factory used by ClusterRenderEngine for cached backdrop compositing.
 * Implemented by the Android Canvas backend and by the JVM AWT preview backend.
 */
public interface ClusterBackend {
    /** Canvas drawing into the given offscreen image. */
    ClusterCanvas canvasFor(ClusterImage target);

    /** Allocates a new ARGB_8888 offscreen image (1280x480 backdrop cache). */
    ClusterImage createImage(int w, int h);

    /** Reads pixels as ARGB ints (row-major). */
    int[] readPixels(ClusterImage img);

    /** Creates an image from ARGB pixel ints. */
    ClusterImage fromPixels(int[] px, int w, int h);
}
