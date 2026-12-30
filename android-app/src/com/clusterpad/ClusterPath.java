package com.clusterpad;

/**
 * Pure-Java retained path buffer (reused via reset()) consumed by both the Android and AWT
 * canvas backends. Supports move/line/quad/cubic/close plus round-rect, circle and oval primitives.
 */
public final class ClusterPath {
    public static final int OP_MOVE = 0;
    public static final int OP_LINE = 1;
    public static final int OP_QUAD = 2;
    public static final int OP_CUBIC = 3;
    public static final int OP_CLOSE = 4;
    public static final int OP_ROUND_RECT = 5;
    public static final int OP_CIRCLE = 6;
    public static final int OP_OVAL = 7;

    private byte[] ops = new byte[64];
    private int[] opStart = new int[64];
    private float[] pts = new float[128];
    private int opCount;
    private int ptCount;

    public ClusterPath reset() {
        opCount = 0;
        ptCount = 0;
        return this;
    }

    private void ensureOps(int need) {
        if (need <= ops.length) return;
        int cap = Math.max(need, ops.length * 2);
        byte[] no = new byte[cap];
        int[] ns = new int[cap];
        System.arraycopy(ops, 0, no, 0, opCount);
        System.arraycopy(opStart, 0, ns, 0, opCount);
        ops = no;
        opStart = ns;
    }

    private void ensurePts(int need) {
        if (need <= pts.length) return;
        int cap = Math.max(need, pts.length * 2);
        float[] np = new float[cap];
        System.arraycopy(pts, 0, np, 0, ptCount);
        pts = np;
    }

    private void addOp(int op) {
        ensureOps(opCount + 1);
        ops[opCount] = (byte) op;
        opStart[opCount] = ptCount;
        opCount++;
    }

    private void pt(float x, float y) {
        ensurePts(ptCount + 2);
        pts[ptCount++] = x;
        pts[ptCount++] = y;
    }

    public ClusterPath moveTo(float x, float y) { addOp(OP_MOVE); pt(x, y); return this; }
    public ClusterPath lineTo(float x, float y) { addOp(OP_LINE); pt(x, y); return this; }
    public ClusterPath quadTo(float cx, float cy, float x, float y) { addOp(OP_QUAD); pt(cx, cy); pt(x, y); return this; }
    public ClusterPath cubicTo(float c1x, float c1y, float c2x, float c2y, float x, float y) {
        addOp(OP_CUBIC); pt(c1x, c1y); pt(c2x, c2y); pt(x, y); return this;
    }
    public ClusterPath close() { addOp(OP_CLOSE); return this; }

    public ClusterPath addRoundRect(float l, float t, float r, float b, float rx, float ry) {
        addOp(OP_ROUND_RECT); pt(l, t); pt(r, b); pt(rx, ry); return this;
    }

    public ClusterPath addCircle(float cx, float cy, float r) {
        addOp(OP_CIRCLE); pt(cx, cy); pt(r, 0f); return this;
    }

    public ClusterPath addOval(float l, float t, float r, float b) {
        addOp(OP_OVAL); pt(l, t); pt(r, b); return this;
    }

    public int opCount() { return opCount; }
    public int op(int i) { return ops[i] & 0xFF; }
    public int pointStart(int i) { return opStart[i]; }
    public float[] points() { return pts; }
    public int pointCount() { return ptCount; }
}
