package com.clusterpad;

import java.nio.charset.StandardCharsets;

/**
 * Self-contained pure-Java ISO/IEC 18004 QR Code encoder (Byte mode, EC Level M, Versions 1..6).
 * Zero external dependencies -> works offline on Android 9 and is 100% host-testable on JVM.
 */
public final class QrCode {
    public final int size;
    public final boolean[][] modules;

    private QrCode(int size, boolean[][] modules) {
        this.size = size;
        this.modules = modules;
    }

    public boolean get(int x, int y) {
        return x >= 0 && y >= 0 && x < size && y < size && modules[y][x];
    }

    // Version 1..6 EC Level M parameters: {dataCodewords, ecPerBlock, numBlocks, alignPos}
    private static final int[][] VER_M = {
            null,
            {16,  10, 1, 0},   // V1 (21x21): max 14 bytes
            {28,  16, 1, 18},  // V2 (25x25): max 26 bytes
            {44,  26, 1, 22},  // V3 (29x29): max 42 bytes
            {64,  18, 2, 26},  // V4 (33x33): max 62 bytes
            {86,  24, 2, 30},  // V5 (37x37): max 84 bytes
            {108, 16, 4, 34},  // V6 (41x41): max 106 bytes
    };

    public static QrCode encodeText(String text) {
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        int ver = -1;
        for (int v = 1; v < VER_M.length; v++) {
            int capBits = VER_M[v][0] * 8;
            int needBits = 4 + 8 + bytes.length * 8;
            if (needBits <= capBits) { ver = v; break; }
        }
        if (ver < 0) {
            throw new IllegalArgumentException("QR payload too long: " + bytes.length + " bytes (max 106)");
        }
        int dataCw = VER_M[ver][0];
        int ecPerBlock = VER_M[ver][1];
        int numBlocks = VER_M[ver][2];
        int alignPos = VER_M[ver][3];

        // 1. Build data bit stream: Mode 0100 (Byte) + 8-bit length + bytes + terminator + pad
        int[] bits = new int[dataCw * 8];
        int bp = 0;
        bp = appendBits(bits, bp, 0x4, 4);
        bp = appendBits(bits, bp, bytes.length, 8);
        for (byte b : bytes) bp = appendBits(bits, bp, b & 0xFF, 8);
        int term = Math.min(4, bits.length - bp);
        bp = appendBits(bits, bp, 0, term);
        while ((bp & 7) != 0) bp = appendBits(bits, bp, 0, 1);
        int[] padBytes = {0xEC, 0x11};
        int pi = 0;
        while (bp < bits.length) {
            bp = appendBits(bits, bp, padBytes[pi & 1], 8);
            pi++;
        }

        byte[] data = new byte[dataCw];
        for (int i = 0; i < dataCw; i++) {
            int v = 0;
            for (int k = 0; k < 8; k++) v = (v << 1) | bits[i * 8 + k];
            data[i] = (byte) v;
        }

        // 2. Split into RS blocks, compute EC, interleave
        int blockDataLen = dataCw / numBlocks;
        byte[][] dataBlocks = new byte[numBlocks][blockDataLen];
        byte[][] ecBlocks = new byte[numBlocks][];
        byte[] gen = rsGenerator(ecPerBlock);
        for (int b = 0; b < numBlocks; b++) {
            System.arraycopy(data, b * blockDataLen, dataBlocks[b], 0, blockDataLen);
            ecBlocks[b] = rsRemainder(dataBlocks[b], gen);
        }

        byte[] codewords = new byte[dataCw + numBlocks * ecPerBlock];
        int cp = 0;
        for (int i = 0; i < blockDataLen; i++) {
            for (int b = 0; b < numBlocks; b++) codewords[cp++] = dataBlocks[b][i];
        }
        for (int i = 0; i < ecPerBlock; i++) {
            for (int b = 0; b < numBlocks; b++) codewords[cp++] = ecBlocks[b][i];
        }

        // 3. Draw function patterns
        int sz = ver * 4 + 17;
        boolean[][] mod = new boolean[sz][sz];
        boolean[][] func = new boolean[sz][sz];
        drawFinder(mod, func, 3, 3);
        drawFinder(mod, func, sz - 4, 3);
        drawFinder(mod, func, 3, sz - 4);
        if (alignPos > 0) drawAlignment(mod, func, alignPos, alignPos);
        for (int i = 0; i < sz; i++) {
            setFunc(mod, func, 6, i, (i & 1) == 0);
            setFunc(mod, func, i, 6, (i & 1) == 0);
        }
        // Reserve format info areas + dark module
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                func[8][i] = true;
                func[i][8] = true;
            }
        }
        for (int i = sz - 8; i < sz; i++) {
            func[8][i] = true;
            func[i][8] = true;
        }
        setFunc(mod, func, 8, sz - 8, true);

        // 4. Place data + EC bits in standard zig-zag order
        int bitIdx = 0;
        int totalBits = codewords.length * 8;
        for (int right = sz - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            boolean upward = (((right + 1) & 2) == 0);
            for (int vert = 0; vert < sz; vert++) {
                int y = upward ? (sz - 1 - vert) : vert;
                for (int dx = 0; dx < 2; dx++) {
                    int x = right - dx;
                    if (!func[y][x]) {
                        boolean dark = false;
                        if (bitIdx < totalBits) {
                            dark = (((codewords[bitIdx >>> 3] & 0xFF) >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        mod[y][x] = dark;
                    }
                }
            }
        }

        // 5. Try all 8 masks and choose lowest penalty score
        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestMod = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = copy(mod);
            applyMask(cand, func, mask);
            drawFormatBits(cand, 0, mask); // EC Level M format indicator = 00
            int pen = penaltyScore(cand);
            if (pen < bestPenalty) {
                bestPenalty = pen;
                bestMask = mask;
                bestMod = cand;
            }
        }
        return new QrCode(sz, bestMod);
    }

    private static int appendBits(int[] dst, int pos, int val, int len) {
        for (int i = len - 1; i >= 0; i--) {
            dst[pos++] = (val >>> i) & 1;
        }
        return pos;
    }

    private static void setFunc(boolean[][] mod, boolean[][] func, int x, int y, boolean dark) {
        if (x < 0 || y < 0 || x >= mod.length || y >= mod.length) return;
        mod[y][x] = dark;
        func[y][x] = true;
    }

    private static void drawFinder(boolean[][] mod, boolean[][] func, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(mod, func, cx + dx, cy + dy, dist != 2 && dist != 4);
            }
        }
    }

    private static void drawAlignment(boolean[][] mod, boolean[][] func, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(mod, func, cx + dx, cy + dy, dist != 1);
            }
        }
    }

    private static void applyMask(boolean[][] mod, boolean[][] func, int mask) {
        int sz = mod.length;
        for (int y = 0; y < sz; y++) {
            for (int x = 0; x < sz; x++) {
                if (func[y][x]) continue;
                boolean inv;
                switch (mask) {
                    case 0: inv = ((x + y) % 2) == 0; break;
                    case 1: inv = (y % 2) == 0; break;
                    case 2: inv = (x % 3) == 0; break;
                    case 3: inv = ((x + y) % 3) == 0; break;
                    case 4: inv = (((x / 3) + (y / 2)) % 2) == 0; break;
                    case 5: inv = ((x * y) % 2 + (x * y) % 3) == 0; break;
                    case 6: inv = ((((x * y) % 2) + ((x * y) % 3)) % 2) == 0; break;
                    default: inv = ((((x + y) % 2) + ((x * y) % 3)) % 2) == 0; break;
                }
                if (inv) mod[y][x] = !mod[y][x];
            }
        }
    }

    private static void drawFormatBits(boolean[][] mod, int ecFormatBits, int mask) {
        int data = (ecFormatBits << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;
        int sz = mod.length;
        for (int i = 0; i <= 5; i++) mod[i][8] = ((bits >>> i) & 1) != 0;
        mod[7][8] = ((bits >>> 6) & 1) != 0;
        mod[8][8] = ((bits >>> 7) & 1) != 0;
        mod[8][7] = ((bits >>> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) mod[8][14 - i] = ((bits >>> i) & 1) != 0;
        for (int i = 0; i < 8; i++) mod[8][sz - 1 - i] = ((bits >>> i) & 1) != 0;
        for (int i = 8; i < 15; i++) mod[sz - 15 + i][8] = ((bits >>> i) & 1) != 0;
        mod[sz - 8][8] = true;
    }

    private static int penaltyScore(boolean[][] mod) {
        int sz = mod.length;
        int score = 0;
        // Rule 1: runs of 5+
        for (int y = 0; y < sz; y++) {
            int run = 1;
            for (int x = 1; x < sz; x++) {
                if (mod[y][x] == mod[y][x - 1]) run++;
                else { if (run >= 5) score += 3 + (run - 5); run = 1; }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        for (int x = 0; x < sz; x++) {
            int run = 1;
            for (int y = 1; y < sz; y++) {
                if (mod[y][x] == mod[y - 1][x]) run++;
                else { if (run >= 5) score += 3 + (run - 5); run = 1; }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        // Rule 2: 2x2 blocks
        for (int y = 0; y < sz - 1; y++) {
            for (int x = 0; x < sz - 1; x++) {
                boolean c = mod[y][x];
                if (c == mod[y][x + 1] && c == mod[y + 1][x] && c == mod[y + 1][x + 1]) score += 3;
            }
        }
        // Rule 4: dark ratio balance
        int dark = 0;
        for (int y = 0; y < sz; y++) for (int x = 0; x < sz; x++) if (mod[y][x]) dark++;
        int k = Math.abs(dark * 20 - sz * sz * 10) / (sz * sz);
        score += k * 10;
        return score;
    }

    private static boolean[][] copy(boolean[][] src) {
        boolean[][] dst = new boolean[src.length][src.length];
        for (int i = 0; i < src.length; i++) System.arraycopy(src[i], 0, dst[i], 0, src.length);
        return dst;
    }

    // GF(256) Reed-Solomon with primitive polynomial 0x11D
    private static int gfMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static byte[] rsGenerator(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = (byte) gfMul(result[j] & 0xFF, root);
                if (j + 1 < degree) result[j] ^= result[j + 1];
            }
            root = gfMul(root, 0x02);
        }
        return result;
    }

    private static byte[] rsRemainder(byte[] data, byte[] gen) {
        byte[] rem = new byte[gen.length];
        for (byte b : data) {
            int factor = (b ^ rem[0]) & 0xFF;
            System.arraycopy(rem, 1, rem, 0, rem.length - 1);
            rem[rem.length - 1] = 0;
            for (int i = 0; i < gen.length; i++) {
                rem[i] ^= (byte) gfMul(gen[i] & 0xFF, factor);
            }
        }
        return rem;
    }
}
