package com.clusterpad;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import javax.imageio.ImageIO;

/** AWT ClusterBackend used by the JVM preview renderer and pure render tests. */
public final class AwtClusterBackend implements ClusterBackend {
    @Override public ClusterCanvas canvasFor(ClusterImage target) {
        if (target == null || !(target.impl instanceof BufferedImage)) return null;
        BufferedImage bi = (BufferedImage) target.impl;
        return new AwtClusterCanvas(bi.createGraphics(), bi);
    }

    @Override public ClusterImage createImage(int w, int h) {
        return new ClusterImage(new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB), w, h);
    }

    @Override public int[] readPixels(ClusterImage img) {
        if (img == null || !img.valid() || !(img.impl instanceof BufferedImage)) return null;
        BufferedImage bi = (BufferedImage) img.impl;
        int w = bi.getWidth(), h = bi.getHeight();
        return bi.getRGB(0, 0, w, h, null, 0, w);
    }

    @Override public ClusterImage fromPixels(int[] px, int w, int h) {
        BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        bi.setRGB(0, 0, w, h, px, 0, w);
        return new ClusterImage(bi, w, h);
    }

    public static ClusterImage loadPng(File f) {
        if (f == null || !f.isFile()) return null;
        try {
            BufferedImage bi = ImageIO.read(f);
            if (bi == null) return null;
            BufferedImage argb = new BufferedImage(bi.getWidth(), bi.getHeight(), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = argb.createGraphics();
            g.drawImage(bi, 0, 0, null);
            g.dispose();
            return new ClusterImage(argb, argb.getWidth(), argb.getHeight());
        } catch (IOException e) {
            return null;
        }
    }
}
