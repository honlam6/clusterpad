package com.clusterpad;

/**
 * Tiny fixed-capacity cache for ClusterShader instances keyed by tag + geometry + colors.
 * Prevents per-frame gradient allocations in the render hot path while keeping the API simple.
 */
public final class ShaderCache {
    private static final int CAP = 96;
    private final int[] tag = new int[CAP];
    private final float[] a = new float[CAP], b = new float[CAP], c = new float[CAP], d = new float[CAP], e = new float[CAP];
    private final int[] k0 = new int[CAP], k1 = new int[CAP], k2 = new int[CAP], k3 = new int[CAP];
    private final int[] kind = new int[CAP]; // 1=linear,2=radial2,3=radial4
    private final ClusterShader[] vals = new ClusterShader[CAP];
    private int next;

    public ClusterShader linear(int tagV, float x0, float y0, float x1, float y1, int c0, int c1) {
        for (int i = 0; i < CAP; i++) {
            if (kind[i] == 1 && tag[i] == tagV && a[i] == x0 && b[i] == y0 && c[i] == x1 && d[i] == y1
                    && k0[i] == c0 && k1[i] == c1) {
                return vals[i];
            }
        }
        ClusterShader sh = ClusterShader.linear(x0, y0, x1, y1, c0, c1);
        store(1, tagV, x0, y0, x1, y1, c0, c1, 0, 0, sh);
        return sh;
    }

    /** 3-stop symmetric linear gradient (stops 0 / 0.5 / 1). */
    public ClusterShader linear3(int tagV, float x0, float y0, float x1, float y1, int c0, int c1, int c2) {
        for (int i = 0; i < CAP; i++) {
            if (kind[i] == 4 && tag[i] == tagV && a[i] == x0 && b[i] == y0 && c[i] == x1 && d[i] == y1
                    && k0[i] == c0 && k1[i] == c1 && k2[i] == c2) {
                return vals[i];
            }
        }
        ClusterShader sh = ClusterShader.linear(x0, y0, x1, y1,
                new int[]{ c0, c1, c2 }, new float[]{ 0f, 0.5f, 1f });
        store(4, tagV, x0, y0, x1, y1, c0, c1, c2, 0, sh);
        return sh;
    }

    public ClusterShader radial(int tagV, float cx, float cy, float r, int c0, int c1) {
        for (int i = 0; i < CAP; i++) {
            if (kind[i] == 2 && tag[i] == tagV && a[i] == cx && b[i] == cy && c[i] == r
                    && k0[i] == c0 && k1[i] == c1) {
                return vals[i];
            }
        }
        ClusterShader sh = ClusterShader.radial(cx, cy, r, c0, c1);
        store(2, tagV, cx, cy, r, 0f, c0, c1, 0, 0, sh);
        return sh;
    }

    public ClusterShader radial4(int tagV, float cx, float cy, float r, int c0, int c1, int c2, int c3) {
        for (int i = 0; i < CAP; i++) {
            if (kind[i] == 3 && tag[i] == tagV && a[i] == cx && b[i] == cy && c[i] == r
                    && k0[i] == c0 && k1[i] == c1 && k2[i] == c2 && k3[i] == c3) {
                return vals[i];
            }
        }
        ClusterShader sh = ClusterShader.radial(cx, cy, r,
                new int[]{c0, c1, c2, c3}, new float[]{0f, 0.78f, 0.94f, 1f});
        store(3, tagV, cx, cy, r, 0f, c0, c1, c2, c3, sh);
        return sh;
    }

    private void store(int kindV, int tagV, float av, float bv, float cv, float dv,
                       int k0v, int k1v, int k2v, int k3v, ClusterShader sh) {
        int i = next;
        next = (next + 1) % CAP;
        kind[i] = kindV;
        tag[i] = tagV;
        a[i] = av; b[i] = bv; c[i] = cv; d[i] = dv;
        k0[i] = k0v; k1[i] = k1v; k2[i] = k2v; k3[i] = k3v;
        vals[i] = sh;
    }
}
