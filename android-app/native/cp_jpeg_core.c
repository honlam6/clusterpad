/*
 * ClusterPad WP7 native baseline JPEG encoder core (4:2:2 / 4:4:4 chroma).
 * Pure C, zero dependencies beyond libm. Standard Annex-K Huffman & quantization tables,
 * separable float 8x8 DCT, baseline sequential scan.
 */
#include "cp_jpeg_core.h"
#include <stddef.h>

/* Freestanding: precomputed cos((2x+1)u*pi/16) table (no libm dependency) */
static const float COS_TAB[8][8] = {
    { 1.000000000f, 1.000000000f, 1.000000000f, 1.000000000f, 1.000000000f, 1.000000000f, 1.000000000f, 1.000000000f },
    { 0.980785280f, 0.831469612f, 0.555570233f, 0.195090322f, -0.195090322f, -0.555570233f, -0.831469612f, -0.980785280f },
    { 0.923879533f, 0.382683432f, -0.382683432f, -0.923879533f, -0.923879533f, -0.382683432f, 0.382683432f, 0.923879533f },
    { 0.831469612f, -0.195090322f, -0.980785280f, -0.555570233f, 0.555570233f, 0.980785280f, 0.195090322f, -0.831469612f },
    { 0.707106781f, -0.707106781f, -0.707106781f, 0.707106781f, 0.707106781f, -0.707106781f, -0.707106781f, 0.707106781f },
    { 0.555570233f, -0.980785280f, 0.195090322f, 0.831469612f, -0.831469612f, -0.195090322f, 0.980785280f, -0.555570233f },
    { 0.382683432f, -0.923879533f, 0.923879533f, -0.382683432f, -0.382683432f, 0.923879533f, -0.923879533f, 0.382683432f },
    { 0.195090322f, -0.555570233f, 0.831469612f, -0.980785280f, 0.980785280f, -0.831469612f, 0.555570233f, -0.195090322f }
};

static const uint8_t ZZ[64] = {
    0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5,
    12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
    35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
    58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63
};

static const uint8_t STD_LUM_QT[64] = {
    16, 11, 10, 16, 24, 40, 51, 61,
    12, 12, 14, 19, 26, 58, 60, 55,
    14, 13, 16, 24, 40, 57, 69, 56,
    14, 17, 22, 29, 51, 87, 80, 62,
    18, 22, 37, 56, 68, 109, 103, 77,
    24, 35, 55, 64, 81, 104, 113, 92,
    49, 64, 78, 87, 103, 121, 120, 101,
    72, 92, 95, 98, 112, 100, 103, 99
};

static const uint8_t STD_CHR_QT[64] = {
    17, 18, 24, 47, 99, 99, 99, 99,
    18, 21, 26, 66, 99, 99, 99, 99,
    24, 26, 56, 99, 99, 99, 99, 99,
    47, 66, 99, 99, 99, 99, 99, 99,
    99, 99, 99, 99, 99, 99, 99, 99,
    99, 99, 99, 99, 99, 99, 99, 99,
    99, 99, 99, 99, 99, 99, 99, 99,
    99, 99, 99, 99, 99, 99, 99, 99
};

static const uint8_t DC_LUM_BITS[17] = { 0, 0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0 };
static const uint8_t DC_LUM_VALS[12] = { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11 };
static const uint8_t DC_CHR_BITS[17] = { 0, 0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0 };
static const uint8_t DC_CHR_VALS[12] = { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11 };

static const uint8_t AC_LUM_BITS[17] = { 0, 0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7D };
static const uint8_t AC_LUM_VALS[162] = {
    0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12,
    0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
    0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08,
    0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0,
    0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16,
    0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28,
    0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39,
    0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
    0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59,
    0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
    0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79,
    0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
    0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98,
    0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
    0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6,
    0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5,
    0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4,
    0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2,
    0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea,
    0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
    0xf9, 0xfa
};

static const uint8_t AC_CHR_BITS[17] = { 0, 0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77 };
static const uint8_t AC_CHR_VALS[162] = {
    0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21,
    0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
    0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91,
    0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0,
    0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34,
    0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26,
    0x27, 0x28, 0x29, 0x2a, 0x35, 0x36, 0x37, 0x38,
    0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
    0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58,
    0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
    0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78,
    0x79, 0x7a, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
    0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96,
    0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5,
    0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4,
    0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3,
    0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2,
    0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda,
    0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9,
    0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
    0xf9, 0xfa
};

typedef struct {
    uint16_t code[256];
    uint8_t size[256];
} Huff;

static int g_inited = 0;
static float g_dct[8][8];
static uint8_t g_qt_lum[64];  /* zigzag order */
static uint8_t g_qt_chr[64];
static Huff g_dc_lum, g_ac_lum, g_dc_chr, g_ac_chr;

static void build_huff(Huff *h, const uint8_t bits[17], const uint8_t *vals) {
    for (int i = 0; i < 256; i++) { h->code[i] = 0; h->size[i] = 0; }
    int code = 0, k = 0;
    for (int len = 1; len <= 16; len++) {
        for (int i = 0; i < bits[len]; i++) {
            int sym = vals[k++];
            h->code[sym] = (uint16_t)code;
            h->size[sym] = (uint8_t)len;
            code++;
        }
        code <<= 1;
    }
}

static uint8_t scale_quant(int base, int quality) {
    int scale = quality < 50 ? (5000 / quality) : (200 - quality * 2);
    int v = (base * scale + 50) / 100;
    if (v < 1) v = 1;
    if (v > 255) v = 255;
    return (uint8_t)v;
}

static void cpj_init(int quality) {
    if (quality < 1) quality = 1;
    if (quality > 100) quality = 100;
    for (int u = 0; u < 8; u++) {
        float cu = (u == 0) ? 0.70710678f : 1.0f;
        for (int x = 0; x < 8; x++) {
            g_dct[u][x] = 0.5f * cu * COS_TAB[u][x];
        }
    }
    for (int k = 0; k < 64; k++) {
        g_qt_lum[k] = scale_quant(STD_LUM_QT[ZZ[k]], quality);
        g_qt_chr[k] = scale_quant(STD_CHR_QT[ZZ[k]], quality);
    }
    build_huff(&g_dc_lum, DC_LUM_BITS, DC_LUM_VALS);
    build_huff(&g_ac_lum, AC_LUM_BITS, AC_LUM_VALS);
    build_huff(&g_dc_chr, DC_CHR_BITS, DC_CHR_VALS);
    build_huff(&g_ac_chr, AC_CHR_BITS, AC_CHR_VALS);
    g_inited = 1;
}

typedef struct {
    uint8_t *buf;
    int cap;
    int pos;
    uint32_t bitbuf;
    int bitcnt;
    int overflow;
} BitWriter;

static inline void bw_byte(BitWriter *bw, uint8_t b) {
    if (bw->pos < bw->cap) bw->buf[bw->pos] = b;
    else bw->overflow = 1;
    bw->pos++;
    if (b == 0xFF) {
        if (bw->pos < bw->cap) bw->buf[bw->pos] = 0x00;
        else bw->overflow = 1;
        bw->pos++;
    }
}

static inline void bw_bits(BitWriter *bw, int nbits, int val) {
    if (nbits <= 0) return;
    bw->bitbuf = (bw->bitbuf << nbits) | ((uint32_t)val & ((1u << nbits) - 1u));
    bw->bitcnt += nbits;
    while (bw->bitcnt >= 8) {
        bw->bitcnt -= 8;
        bw_byte(bw, (uint8_t)((bw->bitbuf >> bw->bitcnt) & 0xFF));
    }
}

static inline void bw_flush(BitWriter *bw) {
    if (bw->bitcnt > 0) {
        int pad = 8 - bw->bitcnt;
        bw->bitbuf <<= pad;
        bw_byte(bw, (uint8_t)((bw->bitbuf | ((1u << pad) - 1u)) & 0xFF));
        bw->bitcnt = 0;
    }
}

static inline void bw_huff(BitWriter *bw, const Huff *h, int sym) {
    bw_bits(bw, h->size[sym], h->code[sym]);
}

static inline int bit_category(int v) {
    int a = v < 0 ? -v : v;
    int c = 0;
    while (a > 0) { c++; a >>= 1; }
    return c;
}

static void fdct_8x8(float *b) {
    float tmp[64];
    for (int y = 0; y < 8; y++) {
        for (int u = 0; u < 8; u++) {
            float s = 0.0f;
            for (int x = 0; x < 8; x++) s += b[y * 8 + x] * g_dct[u][x];
            tmp[y * 8 + u] = s;
        }
    }
    for (int u = 0; u < 8; u++) {
        for (int v = 0; v < 8; v++) {
            float s = 0.0f;
            for (int y = 0; y < 8; y++) s += tmp[y * 8 + u] * g_dct[v][y];
            b[v * 8 + u] = s;
        }
    }
}

static void encode_block(BitWriter *bw, float *block, const uint8_t *qt_zz,
                         const Huff *dc, const Huff *ac, int *prev_dc) {
    fdct_8x8(block);
    int zz[64];
    for (int k = 0; k < 64; k++) {
        float v = block[ZZ[k]] / (float)qt_zz[k];
        zz[k] = (int)(v >= 0.0f ? v + 0.5f : v - 0.5f);
    }
    int diff = zz[0] - *prev_dc;
    *prev_dc = zz[0];
    if (diff > 2047) diff = 2047;
    if (diff < -2047) diff = -2047;
    int cat = bit_category(diff);
    if (cat > 11) cat = 11;
    bw_huff(bw, dc, cat);
    if (cat > 0) {
        int v = diff < 0 ? diff + (1 << cat) - 1 : diff;
        bw_bits(bw, cat, v);
    }
    int run = 0;
    for (int k = 1; k < 64; k++) {
        int v = zz[k];
        if (v == 0) {
            run++;
            continue;
        }
        while (run > 15) {
            bw_huff(bw, ac, 0xF0);
            run -= 16;
        }
        int c = bit_category(v);
        if (c > 10) {
            if (v > 0) v = 1023;
            else v = -1023;
            c = 10;
        }
        bw_huff(bw, ac, (run << 4) | c);
        int ev = v < 0 ? v + (1 << c) - 1 : v;
        bw_bits(bw, c, ev);
        run = 0;
    }
    if (run > 0) bw_huff(bw, ac, 0x00);
}

static inline void pixel_ycc(const uint8_t *rgba, int w, int h, int x, int y,
                             float *Y, float *Cb, float *Cr) {
    if (x < 0) x = 0;
    if (x >= w) x = w - 1;
    if (y < 0) y = 0;
    if (y >= h) y = h - 1;
    const uint8_t *p = rgba + ((size_t)y * (size_t)w + (size_t)x) * 4u;
    float r = p[0], g = p[1], b = p[2];
    *Y = 0.299f * r + 0.587f * g + 0.114f * b - 128.0f;
    *Cb = -0.168736f * r - 0.331264f * g + 0.5f * b;
    *Cr = 0.5f * r - 0.418688f * g - 0.081312f * b;
}

static void put_u8(uint8_t *out, int *pos, int cap, int v) {
    if (*pos < cap) out[*pos] = (uint8_t)v;
    (*pos)++;
}
static void put_u16(uint8_t *out, int *pos, int cap, int v) {
    put_u8(out, pos, cap, (v >> 8) & 0xFF);
    put_u8(out, pos, cap, v & 0xFF);
}

static void write_headers(uint8_t *out, int *pos, int cap, int w, int h, int chroma444) {
    put_u8(out, pos, cap, 0xFF); put_u8(out, pos, cap, 0xD8); /* SOI */
    /* APP0 JFIF */
    put_u8(out, pos, cap, 0xFF); put_u8(out, pos, cap, 0xE0);
    put_u16(out, pos, cap, 16);
    put_u8(out, pos, cap, 'J'); put_u8(out, pos, cap, 'F'); put_u8(out, pos, cap, 'I');
    put_u8(out, pos, cap, 'F'); put_u8(out, pos, cap, 0);
    put_u8(out, pos, cap, 1); put_u8(out, pos, cap, 1);
    put_u8(out, pos, cap, 0); put_u16(out, pos, cap, 1); put_u16(out, pos, cap, 1);
    put_u8(out, pos, cap, 0); put_u8(out, pos, cap, 0);
    /* DQT lum */
    put_u8(out, pos, cap, 0xFF); put_u8(out, pos, cap, 0xDB);
    put_u16(out, pos, cap, 67);
    put_u8(out, pos, cap, 0x00);
    for (int k = 0; k < 64; k++) put_u8(out, pos, cap, g_qt_lum[k]);
    /* DQT chr */
    put_u8(out, pos, cap, 0xFF); put_u8(out, pos, cap, 0xDB);
    put_u16(out, pos, cap, 67);
    put_u8(out, pos, cap, 0x01);
    for (int k = 0; k < 64; k++) put_u8(out, pos, cap, g_qt_chr[k]);
    /* SOF0 */
    put_u8(out, pos, cap, 0xFF); put_u8(out, pos, cap, 0xC0);
    put_u16(out, pos, cap, 17);
    put_u8(out, pos, cap, 8);
    put_u16(out, pos, cap, h);
    put_u16(out, pos, cap, w);
    put_u8(out, pos, cap, 3);
    put_u8(out, pos, cap, 1); put_u8(out, pos, cap, chroma444 ? 0x11 : 0x21); put_u8(out, pos, cap, 0);
    put_u8(out, pos, cap, 2); put_u8(out, pos, cap, 0x11); put_u8(out, pos, cap, 1);
    put_u8(out, pos, cap, 3); put_u8(out, pos, cap, 0x11); put_u8(out, pos, cap, 1);
    /* DHT */
    struct { int cls_id; const uint8_t *bits; const uint8_t *vals; int nvals; } tables[4] = {
        { 0x00, DC_LUM_BITS, DC_LUM_VALS, 12 },
        { 0x10, AC_LUM_BITS, AC_LUM_VALS, 162 },
        { 0x01, DC_CHR_BITS, DC_CHR_VALS, 12 },
        { 0x11, AC_CHR_BITS, AC_CHR_VALS, 162 }
    };
    for (int t = 0; t < 4; t++) {
        put_u8(out, pos, cap, 0xFF); put_u8(out, pos, cap, 0xC4);
        put_u16(out, pos, cap, 2 + 1 + 16 + tables[t].nvals);
        put_u8(out, pos, cap, tables[t].cls_id);
        for (int i = 1; i <= 16; i++) put_u8(out, pos, cap, tables[t].bits[i]);
        for (int i = 0; i < tables[t].nvals; i++) put_u8(out, pos, cap, tables[t].vals[i]);
    }
    /* SOS */
    put_u8(out, pos, cap, 0xFF); put_u8(out, pos, cap, 0xDA);
    put_u16(out, pos, cap, 12);
    put_u8(out, pos, cap, 3);
    put_u8(out, pos, cap, 1); put_u8(out, pos, cap, 0x00);
    put_u8(out, pos, cap, 2); put_u8(out, pos, cap, 0x11);
    put_u8(out, pos, cap, 3); put_u8(out, pos, cap, 0x11);
    put_u8(out, pos, cap, 0); put_u8(out, pos, cap, 63); put_u8(out, pos, cap, 0);
}

int cpj_encode_rgba(const uint8_t *rgba, int w, int h, int quality, int chroma444,
                    uint8_t *out, int out_cap) {
    if (!rgba || !out || w <= 0 || h <= 0 || out_cap < 1024) return -1;
    cpj_init(quality);
    int pos = 0;
    write_headers(out, &pos, out_cap, w, h, chroma444);
    if (pos >= out_cap) return -1;

    BitWriter bw;
    bw.buf = out;
    bw.cap = out_cap;
    bw.pos = pos;
    bw.bitbuf = 0;
    bw.bitcnt = 0;
    bw.overflow = 0;

    int prev_y = 0, prev_cb = 0, prev_cr = 0;
    int mcu_w = chroma444 ? 8 : 16;
    float y0[64], y1[64], cb[64], cr[64];

    for (int my = 0; my < h; my += 8) {
        for (int mx = 0; mx < w; mx += mcu_w) {
            if (chroma444) {
                for (int j = 0; j < 8; j++) {
                    for (int i = 0; i < 8; i++) {
                        float Y, Cb, Cr;
                        pixel_ycc(rgba, w, h, mx + i, my + j, &Y, &Cb, &Cr);
                        y0[j * 8 + i] = Y;
                        cb[j * 8 + i] = Cb;
                        cr[j * 8 + i] = Cr;
                    }
                }
                encode_block(&bw, y0, g_qt_lum, &g_dc_lum, &g_ac_lum, &prev_y);
                encode_block(&bw, cb, g_qt_chr, &g_dc_chr, &g_ac_chr, &prev_cb);
                encode_block(&bw, cr, g_qt_chr, &g_dc_chr, &g_ac_chr, &prev_cr);
            } else {
                /* 4:2:2 — two 8x8 luma blocks + one horizontally subsampled 8x8 chroma pair */
                for (int j = 0; j < 8; j++) {
                    for (int i = 0; i < 8; i++) {
                        float Y, Cb, Cr;
                        pixel_ycc(rgba, w, h, mx + i, my + j, &Y, &Cb, &Cr);
                        y0[j * 8 + i] = Y;
                        pixel_ycc(rgba, w, h, mx + 8 + i, my + j, &Y, &Cb, &Cr);
                        y1[j * 8 + i] = Y;
                    }
                }
                for (int j = 0; j < 8; j++) {
                    for (int i = 0; i < 8; i++) {
                        float Ya, Cba, Cra, Yb, Cbb, Crb;
                        pixel_ycc(rgba, w, h, mx + 2 * i, my + j, &Ya, &Cba, &Cra);
                        pixel_ycc(rgba, w, h, mx + 2 * i + 1, my + j, &Yb, &Cbb, &Crb);
                        cb[j * 8 + i] = 0.5f * (Cba + Cbb);
                        cr[j * 8 + i] = 0.5f * (Cra + Crb);
                    }
                }
                encode_block(&bw, y0, g_qt_lum, &g_dc_lum, &g_ac_lum, &prev_y);
                encode_block(&bw, y1, g_qt_lum, &g_dc_lum, &g_ac_lum, &prev_y);
                encode_block(&bw, cb, g_qt_chr, &g_dc_chr, &g_ac_chr, &prev_cb);
                encode_block(&bw, cr, g_qt_chr, &g_dc_chr, &g_ac_chr, &prev_cr);
            }
            if (bw.overflow) return -1;
        }
    }
    bw_flush(&bw);
    if (bw.overflow) return -1;
    int end = bw.pos;
    if (end + 2 > out_cap) return -1;
    out[end++] = 0xFF;
    out[end++] = 0xD9;
    return end;
}
