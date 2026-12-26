/*
 * tjpgd_mini.h - Self-contained, freestanding integer-only Baseline JPEG -> RGB565 decoder.
 * Zero libc dependencies, zero heap allocations, deterministic stack & workspace (~4 KB).
 * Supports Baseline DCT (SOF0) YCbCr 4:4:4, 4:2:2, 4:2:0, and grayscale, with optional
 * restart intervals (DRI) and nearest-neighbor scaling or direct blit into an RGB565 surface.
 */
#ifndef TJPGD_MINI_H
#define TJPGD_MINI_H

#include <stdint.h>

typedef struct {
    uint8_t  bits[16];      /* Number of codes of length 1..16 */
    uint8_t  hval[256];     /* Symbol values */
    uint16_t mincode[17];
    int32_t  maxcode[17];
    uint16_t valptr[17];
    uint8_t  fast_sym[256]; /* 8-bit fast lookup symbol */
    uint8_t  fast_len[256]; /* 8-bit fast lookup bit length (0 = slow path) */
} jdec_huff_t;

typedef struct {
    const uint8_t *src;
    uint32_t src_len;
    uint32_t pos;

    uint32_t bitbuf;
    int32_t  bitcnt;
    int32_t  marker_hit;

    uint16_t width;
    uint16_t height;
    uint8_t  ncomp;
    uint8_t  comp_id[3];
    uint8_t  hsamp[3];
    uint8_t  vsamp[3];
    uint8_t  qsel[3];
    uint8_t  dcsel[3];
    uint8_t  acsel[3];
    uint8_t  max_h, max_v;

    uint16_t rst_interval;
    int32_t  qt[4][64];     /* De-zigzagged quantization tables */
    jdec_huff_t dc_ht[2];
    jdec_huff_t ac_ht[2];
    int32_t  dc_pred[3];

    int16_t  block[64];
    uint8_t  mcu_y[4][64];  /* Up to 2x2 Y blocks (16x16 MCU) */
    uint8_t  mcu_cb[64];
    uint8_t  mcu_cr[64];
} jdec_ctx_t;

static const uint8_t JDEC_ZIGZAG[64] = {
     0,  1,  8, 16,  9,  2,  3, 10,
    17, 24, 32, 25, 18, 11,  4,  5,
    12, 19, 26, 33, 40, 48, 41, 34,
    27, 20, 13,  6,  7, 14, 21, 28,
    35, 42, 49, 56, 57, 50, 43, 36,
    29, 22, 15, 23, 30, 37, 44, 51,
    58, 59, 52, 45, 38, 31, 39, 46,
    53, 60, 61, 54, 47, 55, 62, 63
};

static inline uint8_t jdec_clamp8(int32_t x) {
    if ((uint32_t)x > 255U) return x < 0 ? 0 : 255;
    return (uint8_t)x;
}

static inline uint16_t jdec_be16(const uint8_t *p) {
    return (uint16_t)(((uint16_t)p[0] << 8) | p[1]);
}

static int jdec_build_huff(jdec_huff_t *ht) {
    uint32_t code = 0;
    uint32_t idx = 0;
    for (int i = 0; i < 256; i++) {
        ht->fast_len[i] = 0;
        ht->fast_sym[i] = 0;
    }
    for (int l = 1; l <= 16; l++) {
        uint32_t cnt = ht->bits[l - 1];
        if ((uint64_t)code + (uint64_t)cnt > (1ULL << l)) return -1;
        if (idx + cnt > 256U) return -1;
        if (cnt == 0U) {
            ht->maxcode[l] = -1;
            ht->mincode[l] = 0;
            ht->valptr[l] = (uint16_t)idx;
        } else {
            ht->valptr[l] = (uint16_t)idx;
            ht->mincode[l] = (uint16_t)code;
            for (uint32_t j = 0; j < cnt; j++) {
                if (l <= 8) {
                    uint32_t fill = 1U << (8 - l);
                    uint32_t base = code << (8 - l);
                    if (base + fill > 256U) return -1;
                    uint8_t sym = ht->hval[idx];
                    for (uint32_t k = 0; k < fill; k++) {
                        ht->fast_sym[base + k] = sym;
                        ht->fast_len[base + k] = (uint8_t)l;
                    }
                }
                code++;
                idx++;
            }
            ht->maxcode[l] = (int32_t)(code - 1U);
        }
        code <<= 1;
    }
    return 0;
}

static inline void jdec_refill(jdec_ctx_t *j) {
    while (j->bitcnt <= 24) {
        if (j->pos >= j->src_len) {
            j->bitbuf <<= 8;
            j->bitcnt += 8;
            continue;
        }
        uint8_t b = j->src[j->pos++];
        if (b == 0xFF) {
            while (j->pos < j->src_len && j->src[j->pos] == 0xFF) j->pos++;
            if (j->pos >= j->src_len) {
                b = 0;
            } else {
                uint8_t next = j->src[j->pos++];
                if (next == 0x00) {
                    /* Stuffed 0xFF byte */
                } else {
                    /* Restart or EOI marker */
                    j->marker_hit = next;
                    j->pos -= 2;
                    b = 0;
                }
            }
        }
        j->bitbuf = (j->bitbuf << 8) | b;
        j->bitcnt += 8;
    }
}

static inline uint32_t jdec_get_bits(jdec_ctx_t *j, int n) {
    if (n <= 0) return 0;
    if (j->bitcnt < n) jdec_refill(j);
    j->bitcnt -= n;
    return (j->bitbuf >> j->bitcnt) & ((1U << n) - 1U);
}

static inline int32_t jdec_extend(uint32_t v, int n) {
    if (n == 0) return 0;
    if (v < (1U << (n - 1))) {
        return (int32_t)v - (int32_t)((1U << n) - 1U);
    }
    return (int32_t)v;
}

static inline int32_t jdec_decode_huff(jdec_ctx_t *j, const jdec_huff_t *ht) {
    if (j->bitcnt < 16) jdec_refill(j);
    uint32_t peek8 = (j->bitbuf >> (j->bitcnt - 8)) & 0xFFU;
    uint8_t fl = ht->fast_len[peek8];
    if (fl) {
        j->bitcnt -= fl;
        return ht->fast_sym[peek8];
    }
    int32_t code = 0;
    for (int l = 1; l <= 16; l++) {
        if (j->bitcnt < 1) jdec_refill(j);
        j->bitcnt--;
        code = (code << 1) | (int32_t)((j->bitbuf >> j->bitcnt) & 1U);
        if (code <= ht->maxcode[l]) {
            uint32_t idx = (uint32_t)ht->valptr[l] + (uint32_t)(code - ht->mincode[l]);
            return ht->hval[idx & 0xFFU];
        }
    }
    return -1;
}

static inline int32_t jdec_clamp16(int32_t x) {
    if (x > 32767) return 32767;
    if (x < -32768) return -32768;
    return x;
}

/* Fast Loeffler integer 8x8 IDCT (12-bit fixed point, exact JPEG Annex A precision) */
static void jdec_idct8x8(const int16_t *in, uint8_t *out) {
    int32_t ws[64];
    int32_t *wp = ws;
    const int16_t *ip = in;

    /* Columns */
    for (int i = 0; i < 8; i++, ip++, wp++) {
        if (ip[8] == 0 && ip[16] == 0 && ip[24] == 0 &&
            ip[32] == 0 && ip[40] == 0 && ip[48] == 0 && ip[56] == 0) {
            int32_t dc = jdec_clamp16((int32_t)ip[0] * 4);
            wp[0] = wp[8] = wp[16] = wp[24] = wp[32] = wp[40] = wp[48] = wp[56] = dc;
            continue;
        }
        int32_t p2 = ip[16], p3 = ip[48];
        int32_t p1 = (p2 + p3) * 2217;
        int32_t t2 = p1 + p3 * -7567;
        int32_t t3 = p1 + p2 * 3135;
        p2 = ip[0]; p3 = ip[32];
        int32_t t0 = (p2 + p3) * 4096;
        int32_t t1 = (p2 - p3) * 4096;
        int32_t x0 = t0 + t3 + 512;
        int32_t x3 = t0 - t3 + 512;
        int32_t x1 = t1 + t2 + 512;
        int32_t x2 = t1 - t2 + 512;

        t0 = ip[56]; t1 = ip[40]; t2 = ip[24]; t3 = ip[8];
        p3 = t0 + t2;
        int32_t p4 = t1 + t3;
        p1 = t0 + t3;
        p2 = t1 + t2;
        int32_t p5 = (p3 + p4) * 4816;
        t0 = t0 * 1223;
        t1 = t1 * 8410;
        t2 = t2 * 12586;
        t3 = t3 * 6149;
        p1 = p5 + p1 * -3685;
        p2 = p5 + p2 * -10497;
        p3 = p3 * -8034;
        p4 = p4 * -1597;
        t3 += p1 + p4;
        t2 += p2 + p3;
        t1 += p2 + p4;
        t0 += p1 + p3;

        wp[0]  = jdec_clamp16((x0 + t3) >> 10);
        wp[56] = jdec_clamp16((x0 - t3) >> 10);
        wp[8]  = jdec_clamp16((x1 + t2) >> 10);
        wp[48] = jdec_clamp16((x1 - t2) >> 10);
        wp[16] = jdec_clamp16((x2 + t1) >> 10);
        wp[40] = jdec_clamp16((x2 - t1) >> 10);
        wp[24] = jdec_clamp16((x3 + t0) >> 10);
        wp[32] = jdec_clamp16((x3 - t0) >> 10);
    }

    /* Rows */
    wp = ws;
    uint8_t *op = out;
    for (int i = 0; i < 8; i++, wp += 8, op += 8) {
        if (wp[1] == 0 && wp[2] == 0 && wp[3] == 0 &&
            wp[4] == 0 && wp[5] == 0 && wp[6] == 0 && wp[7] == 0) {
            uint8_t dc = jdec_clamp8(((wp[0] + 16) >> 5) + 128);
            op[0] = op[1] = op[2] = op[3] = op[4] = op[5] = op[6] = op[7] = dc;
            continue;
        }
        int32_t p2 = wp[2], p3 = wp[6];
        int32_t p1 = (p2 + p3) * 2217;
        int32_t t2 = p1 + p3 * -7567;
        int32_t t3 = p1 + p2 * 3135;
        int32_t t0 = (wp[0] + wp[4]) * 4096;
        int32_t t1 = (wp[0] - wp[4]) * 4096;
        int32_t x0 = t0 + t3 + 65536 + (128 * 131072);
        int32_t x3 = t0 - t3 + 65536 + (128 * 131072);
        int32_t x1 = t1 + t2 + 65536 + (128 * 131072);
        int32_t x2 = t1 - t2 + 65536 + (128 * 131072);

        t0 = wp[7]; t1 = wp[5]; t2 = wp[3]; t3 = wp[1];
        p3 = t0 + t2;
        int32_t p4 = t1 + t3;
        p1 = t0 + t3;
        p2 = t1 + t2;
        int32_t p5 = (p3 + p4) * 4816;
        t0 = t0 * 1223;
        t1 = t1 * 8410;
        t2 = t2 * 12586;
        t3 = t3 * 6149;
        p1 = p5 + p1 * -3685;
        p2 = p5 + p2 * -10497;
        p3 = p3 * -8034;
        p4 = p4 * -1597;
        t3 += p1 + p4;
        t2 += p2 + p3;
        t1 += p2 + p4;
        t0 += p1 + p3;

        op[0] = jdec_clamp8((x0 + t3) >> 17);
        op[7] = jdec_clamp8((x0 - t3) >> 17);
        op[1] = jdec_clamp8((x1 + t2) >> 17);
        op[6] = jdec_clamp8((x1 - t2) >> 17);
        op[2] = jdec_clamp8((x2 + t1) >> 17);
        op[5] = jdec_clamp8((x2 - t1) >> 17);
        op[3] = jdec_clamp8((x3 + t0) >> 17);
        op[4] = jdec_clamp8((x3 - t0) >> 17);
    }
}

static int jdec_decode_block(jdec_ctx_t *j, int comp, uint8_t *out8x8) {
    int16_t *blk = j->block;
    for (int i = 0; i < 64; i++) blk[i] = 0;

    const int32_t *qt = j->qt[j->qsel[comp]];
    int32_t s = jdec_decode_huff(j, &j->dc_ht[j->dcsel[comp]]);
    if (s < 0 || s > 15) return -1;
    int32_t diff = s ? jdec_extend(jdec_get_bits(j, s), s) : 0;
    j->dc_pred[comp] = jdec_clamp16(j->dc_pred[comp] + diff);
    blk[0] = (int16_t)jdec_clamp16(j->dc_pred[comp] * qt[0]);

    const jdec_huff_t *ac = &j->ac_ht[j->acsel[comp]];
    int k = 1;
    while (k < 64) {
        s = jdec_decode_huff(j, ac);
        if (s < 0) return -1;
        if (s == 0) break; /* EOB */
        int run = s >> 4;
        int sz = s & 0x0F;
        if (sz == 0) {
            if (run == 15) { k += 16; continue; }
            break;
        }
        k += run;
        if (k >= 64) break;
        int32_t v = jdec_extend(jdec_get_bits(j, sz), sz);
        blk[JDEC_ZIGZAG[k]] = (int16_t)jdec_clamp16(v * qt[k]);
        k++;
    }
    jdec_idct8x8(blk, out8x8);
    return 0;
}

static inline uint16_t jdec_ycbcr_to_rgb565(int32_t y, int32_t cb, int32_t cr) {
    cb -= 128;
    cr -= 128;
    int32_t r = y + ((cr * 359) >> 8);
    int32_t g = y - ((cb * 88 + cr * 183) >> 8);
    int32_t b = y + ((cb * 454) >> 8);
    uint32_t ur = jdec_clamp8(r);
    uint32_t ug = jdec_clamp8(g);
    uint32_t ub = jdec_clamp8(b);
    return (uint16_t)(((ur & 0xF8U) << 8) | ((ug & 0xFCU) << 3) | (ub >> 3));
}

/*
 * Decode a Baseline JPEG directly into an RGB565 surface (dst_w x dst_h, stride dst_w pixels).
 * Clips safely if JPEG dimensions exceed dst_w/dst_h. Returns 0 on success, <0 on error.
 */
static int jdec_decode_rgb565(jdec_ctx_t *j, const uint8_t *data, uint32_t len,
                              uint16_t *dst, uint32_t dst_w, uint32_t dst_h) {
    if (!j || !data || len < 4 || !dst || dst_w == 0 || dst_h == 0) return -1;
    if (data[0] != 0xFF || data[1] != 0xD8) return -2; /* Not SOI */

    /* Zero key fields */
    j->src = data;
    j->src_len = len;
    j->pos = 2;
    j->bitbuf = 0;
    j->bitcnt = 0;
    j->marker_hit = 0;
    j->width = 0;
    j->height = 0;
    j->ncomp = 0;
    j->rst_interval = 0;
    j->dc_pred[0] = j->dc_pred[1] = j->dc_pred[2] = 0;

    uint8_t dqt_seen[4] = {0, 0, 0, 0};
    uint8_t dc_seen[2]  = {0, 0};
    uint8_t ac_seen[2]  = {0, 0};

    int sos_found = 0;
    while (j->pos + 2 <= len) {
        if (data[j->pos] != 0xFF) { j->pos++; continue; }
        while (j->pos < len && data[j->pos] == 0xFF) j->pos++;
        if (j->pos >= len) break;
        uint8_t marker = data[j->pos++];
        if (marker == 0xD9) break; /* EOI */
        if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) continue;
        if (j->pos + 2 > len) return -3;
        uint16_t seglen = jdec_be16(data + j->pos);
        if (seglen < 2 || j->pos + seglen > len) return -4;
        const uint8_t *seg = data + j->pos + 2;
        uint32_t segoff_end = j->pos + seglen;

        if (marker == 0xDB) { /* DQT */
            const uint8_t *p = seg;
            const uint8_t *e = data + segoff_end;
            while (p < e) {
                uint8_t pq_tq = *p++;
                uint8_t prec = pq_tq >> 4;
                uint8_t tq = pq_tq & 0x0F;
                if (tq > 3) return -5;
                dqt_seen[tq] = 1;
                if (prec == 0) {
                    if (p + 64 > e) return -5;
                    for (int i = 0; i < 64; i++) j->qt[tq][i] = p[i];
                    p += 64;
                } else {
                    if (p + 128 > e) return -5;
                    for (int i = 0; i < 64; i++) { j->qt[tq][i] = jdec_be16(p); p += 2; }
                }
            }
        } else if (marker == 0xC0) { /* SOF0 Baseline DCT */
            if (seglen < 11) return -6;
            if (seg[0] != 8) return -6; /* 8-bit only */
            j->height = jdec_be16(seg + 1);
            j->width  = jdec_be16(seg + 3);
            j->ncomp  = seg[5];
            if (j->width == 0 || j->height == 0 || j->width > 1280 || j->height > 480 || (j->ncomp != 1 && j->ncomp != 3)) return -7;
            if (seglen < 8 + j->ncomp * 3) return -7;
            j->max_h = 1; j->max_v = 1;
            for (int c = 0; c < j->ncomp; c++) {
                j->comp_id[c] = seg[6 + c * 3];
                uint8_t hv = seg[7 + c * 3];
                j->hsamp[c] = hv >> 4;
                j->vsamp[c] = hv & 0x0F;
                j->qsel[c]  = seg[8 + c * 3] & 0x03;
                if (j->hsamp[c] == 0 || j->hsamp[c] > 2 || j->vsamp[c] == 0 || j->vsamp[c] > 2) return -8;
                if (j->hsamp[c] > j->max_h) j->max_h = j->hsamp[c];
                if (j->vsamp[c] > j->max_v) j->max_v = j->vsamp[c];
            }
            if (j->ncomp == 3 && (j->hsamp[1] != 1 || j->vsamp[1] != 1 || j->hsamp[2] != 1 || j->vsamp[2] != 1)) {
                return -8;
            }
        } else if (marker == 0xC2) {
            return -9; /* Progressive JPEG not supported (we always emit Baseline) */
        } else if (marker == 0xC4) { /* DHT */
            const uint8_t *p = seg;
            const uint8_t *e = data + segoff_end;
            while (p < e) {
                if (p + 17 > e) return -10;
                uint8_t tc_th = *p++;
                uint8_t tc = tc_th >> 4;
                uint8_t th = tc_th & 0x0F;
                if (tc > 1 || th > 1) return -10;
                jdec_huff_t *ht = tc ? &j->ac_ht[th] : &j->dc_ht[th];
                uint32_t tot = 0;
                for (int i = 0; i < 16; i++) { ht->bits[i] = p[i]; tot += p[i]; }
                p += 16;
                if (tot > 256 || p + tot > e) return -10;
                for (uint32_t i = 0; i < tot; i++) ht->hval[i] = p[i];
                p += tot;
                if (jdec_build_huff(ht) != 0) return -10;
                if (tc) ac_seen[th] = 1; else dc_seen[th] = 1;
            }
        } else if (marker == 0xDD) { /* DRI */
            if (seglen >= 4) j->rst_interval = jdec_be16(seg);
        } else if (marker == 0xDA) { /* SOS */
            if (j->width == 0 || j->ncomp == 0) return -11;
            uint8_t ns = seg[0];
            if (ns != j->ncomp || seglen < 6 + ns * 2) return -11;
            for (int c = 0; c < ns; c++) {
                uint8_t cid = seg[1 + c * 2];
                uint8_t td_ta = seg[2 + c * 2];
                int idx = c;
                for (int k = 0; k < j->ncomp; k++) if (j->comp_id[k] == cid) { idx = k; break; }
                j->dcsel[idx] = (td_ta >> 4) & 1;
                j->acsel[idx] = td_ta & 1;
            }
            for (int c = 0; c < j->ncomp; c++) {
                if (!dqt_seen[j->qsel[c]] || !dc_seen[j->dcsel[c]] || !ac_seen[j->acsel[c]]) {
                    return -11;
                }
            }
            j->pos = segoff_end;
            sos_found = 1;
            break;
        }
        j->pos = segoff_end;
    }

    if (!sos_found) return -12;

    uint32_t mcu_w = (uint32_t)j->max_h * 8U;
    uint32_t mcu_h = (uint32_t)j->max_v * 8U;
    uint32_t mcu_w_shift = (j->max_h == 2U) ? 4U : 3U;
    uint32_t mcu_h_shift = (j->max_v == 2U) ? 4U : 3U;
    uint32_t mcu_cols = (j->width + mcu_w - 1U) >> mcu_w_shift;
    uint32_t mcu_rows = (j->height + mcu_h - 1U) >> mcu_h_shift;
    uint32_t rst_left = j->rst_interval;
    if (mcu_cols == 0 || mcu_rows == 0 || mcu_cols > 160U || mcu_rows > 60U) return -12;

    for (uint32_t my = 0; my < mcu_rows; my++) {
        uint32_t py0 = my * mcu_h;
        for (uint32_t mx = 0; mx < mcu_cols; mx++) {
            uint32_t px0 = mx * mcu_w;
            if (j->rst_interval && rst_left == 0) {
                /* Skip restart marker */
                j->bitbuf = 0;
                j->bitcnt = 0;
                j->marker_hit = 0;
                while (j->pos + 1 < len) {
                    if (data[j->pos] == 0xFF && (data[j->pos + 1] >= 0xD0 && data[j->pos + 1] <= 0xD7)) {
                        j->pos += 2;
                        break;
                    }
                    j->pos++;
                }
                j->dc_pred[0] = j->dc_pred[1] = j->dc_pred[2] = 0;
                rst_left = j->rst_interval;
            }

            if (j->ncomp == 1) {
                if (jdec_decode_block(j, 0, j->mcu_y[0]) < 0) return -13;
                for (uint32_t y = 0; y < 8 && py0 + y < dst_h && py0 + y < j->height; y++) {
                    uint16_t *row = dst + (py0 + y) * dst_w + px0;
                    const uint8_t *ys = j->mcu_y[0] + y * 8;
                    for (uint32_t x = 0; x < 8 && px0 + x < dst_w && px0 + x < j->width; x++) {
                        uint32_t v = ys[x];
                        row[x] = (uint16_t)(((v & 0xF8U) << 8) | ((v & 0xFCU) << 3) | (v >> 3));
                    }
                }
            } else {
                int nb = 0;
                for (int vy = 0; vy < j->vsamp[0]; vy++) {
                    for (int vx = 0; vx < j->hsamp[0]; vx++) {
                        if (jdec_decode_block(j, 0, j->mcu_y[nb++]) < 0) return -14;
                    }
                }
                if (jdec_decode_block(j, 1, j->mcu_cb) < 0) return -15;
                if (jdec_decode_block(j, 2, j->mcu_cr) < 0) return -16;

                uint32_t hshift = (j->max_h == 2) ? 1U : 0U;
                uint32_t vshift = (j->max_v == 2) ? 1U : 0U;
                uint32_t ymax = mcu_h;
                if (py0 + ymax > dst_h) ymax = (py0 < dst_h) ? (dst_h - py0) : 0;
                if (py0 + ymax > j->height) ymax = (py0 < j->height) ? (j->height - py0) : 0;
                uint32_t xmax = mcu_w;
                if (px0 + xmax > dst_w) xmax = (px0 < dst_w) ? (dst_w - px0) : 0;
                if (px0 + xmax > j->width) xmax = (px0 < j->width) ? (j->width - px0) : 0;

                for (uint32_t y = 0; y < ymax; y++) {
                    uint16_t *row = dst + (py0 + y) * dst_w + px0;
                    uint32_t cy = (y >> vshift) * 8U;
                    uint32_t by = (y >> 3) * j->hsamp[0];
                    uint32_t ly = (y & 7U) * 8U;
                    const uint8_t *yblk0 = j->mcu_y[by] + ly;
                    const uint8_t *yblk1 = (j->hsamp[0] == 2) ? (j->mcu_y[by + 1] + ly) : yblk0;
                    const uint8_t *cbp = j->mcu_cb + cy;
                    const uint8_t *crp = j->mcu_cr + cy;
                    for (uint32_t x = 0; x < xmax; x++) {
                        uint8_t yv = (x < 8) ? yblk0[x] : yblk1[x - 8];
                        uint32_t cx = x >> hshift;
                        row[x] = jdec_ycbcr_to_rgb565(yv, cbp[cx], crp[cx]);
                    }
                }
            }
            if (j->rst_interval) rst_left--;
        }
    }
    return 0;
}

static inline uint32_t jdec_ycbcr_to_rgba8888(int32_t y, int32_t cb, int32_t cr) {
    int32_t c = cb - 128;
    int32_t d = cr - 128;
    int32_t r = y + ((359 * d) >> 8);
    int32_t g = y - ((88 * c + 183 * d) >> 8);
    int32_t b = y + ((454 * c) >> 8);
    uint32_t ur = jdec_clamp8(r);
    uint32_t ug = jdec_clamp8(g);
    uint32_t ub = jdec_clamp8(b);
    /* Little-endian memory bytes [R, G, B, A=0xFF] = AWTK BITMAP_FMT_RGBA8888 (1) = Vivante VG_sABGR_8888 (193) */
    return 0xFF000000U | (ub << 16) | (ug << 8) | ur;
}

static int jdec_decode_rgba8888(jdec_ctx_t *j, const uint8_t *data, uint32_t len,
                                uint32_t *dst, uint32_t dst_w, uint32_t dst_h) {
    if (!j || !data || len < 4 || !dst || dst_w == 0 || dst_h == 0) return -1;
    if (data[0] != 0xFF || data[1] != 0xD8) return -2; /* Not SOI */

    j->src = data;
    j->src_len = len;
    j->pos = 2;
    j->bitbuf = 0;
    j->bitcnt = 0;
    j->marker_hit = 0;
    j->width = 0;
    j->height = 0;
    j->ncomp = 0;
    j->rst_interval = 0;
    j->dc_pred[0] = j->dc_pred[1] = j->dc_pred[2] = 0;

    uint8_t dqt_seen[4] = {0, 0, 0, 0};
    uint8_t dc_seen[2]  = {0, 0};
    uint8_t ac_seen[2]  = {0, 0};

    int sos_found = 0;
    while (j->pos + 2 <= len) {
        if (data[j->pos] != 0xFF) { j->pos++; continue; }
        while (j->pos < len && data[j->pos] == 0xFF) j->pos++;
        if (j->pos >= len) break;
        uint8_t marker = data[j->pos++];
        if (marker == 0xD9) break;
        if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) continue;
        if (j->pos + 2 > len) return -3;
        uint16_t seglen = jdec_be16(data + j->pos);
        if (seglen < 2 || j->pos + seglen > len) return -4;
        const uint8_t *seg = data + j->pos + 2;
        uint32_t segoff_end = j->pos + seglen;

        if (marker == 0xDB) {
            const uint8_t *p = seg;
            const uint8_t *e = data + segoff_end;
            while (p < e) {
                uint8_t pq_tq = *p++;
                uint8_t prec = pq_tq >> 4;
                uint8_t tq = pq_tq & 0x0F;
                if (tq > 3) return -5;
                dqt_seen[tq] = 1;
                if (prec == 0) {
                    if (p + 64 > e) return -5;
                    for (int i = 0; i < 64; i++) j->qt[tq][i] = p[i];
                    p += 64;
                } else {
                    if (p + 128 > e) return -5;
                    for (int i = 0; i < 64; i++) { j->qt[tq][i] = jdec_be16(p); p += 2; }
                }
            }
        } else if (marker == 0xC0) {
            if (seglen < 11) return -6;
            if (seg[0] != 8) return -6;
            j->height = jdec_be16(seg + 1);
            j->width  = jdec_be16(seg + 3);
            j->ncomp  = seg[5];
            if (j->width == 0 || j->height == 0 || j->width > 1280 || j->height > 480 || (j->ncomp != 1 && j->ncomp != 3)) return -7;
            if (seglen < 8 + j->ncomp * 3) return -7;
            j->max_h = 1; j->max_v = 1;
            for (int c = 0; c < j->ncomp; c++) {
                j->comp_id[c] = seg[6 + c * 3];
                uint8_t hv = seg[7 + c * 3];
                j->hsamp[c] = hv >> 4;
                j->vsamp[c] = hv & 0x0F;
                j->qsel[c]  = seg[8 + c * 3] & 0x03;
                if (j->hsamp[c] == 0 || j->hsamp[c] > 2 || j->vsamp[c] == 0 || j->vsamp[c] > 2) return -8;
                if (j->hsamp[c] > j->max_h) j->max_h = j->hsamp[c];
                if (j->vsamp[c] > j->max_v) j->max_v = j->vsamp[c];
            }
            if (j->ncomp == 3 && (j->hsamp[1] != 1 || j->vsamp[1] != 1 || j->hsamp[2] != 1 || j->vsamp[2] != 1)) {
                return -8;
            }
        } else if (marker == 0xC2) {
            return -9;
        } else if (marker == 0xC4) {
            const uint8_t *p = seg;
            const uint8_t *e = data + segoff_end;
            while (p < e) {
                if (p + 17 > e) return -10;
                uint8_t tc_th = *p++;
                uint8_t tc = tc_th >> 4;
                uint8_t th = tc_th & 0x0F;
                if (tc > 1 || th > 1) return -10;
                jdec_huff_t *ht = tc ? &j->ac_ht[th] : &j->dc_ht[th];
                uint32_t tot = 0;
                for (int i = 0; i < 16; i++) { ht->bits[i] = p[i]; tot += p[i]; }
                p += 16;
                if (tot > 256 || p + tot > e) return -10;
                for (uint32_t i = 0; i < tot; i++) ht->hval[i] = p[i];
                p += tot;
                if (jdec_build_huff(ht) != 0) return -10;
                if (tc) ac_seen[th] = 1; else dc_seen[th] = 1;
            }
        } else if (marker == 0xDD) {
            if (seglen >= 4) j->rst_interval = jdec_be16(seg);
        } else if (marker == 0xDA) {
            if (j->width == 0 || j->ncomp == 0) return -11;
            uint8_t ns = seg[0];
            if (ns != j->ncomp || seglen < 6 + ns * 2) return -11;
            for (int c = 0; c < ns; c++) {
                uint8_t cid = seg[1 + c * 2];
                uint8_t td_ta = seg[2 + c * 2];
                int idx = c;
                for (int k = 0; k < j->ncomp; k++) if (j->comp_id[k] == cid) { idx = k; break; }
                j->dcsel[idx] = (td_ta >> 4) & 1;
                j->acsel[idx] = td_ta & 1;
            }
            for (int c = 0; c < j->ncomp; c++) {
                if (!dqt_seen[j->qsel[c]] || !dc_seen[j->dcsel[c]] || !ac_seen[j->acsel[c]]) {
                    return -11;
                }
            }
            j->pos = segoff_end;
            sos_found = 1;
            break;
        }
        j->pos = segoff_end;
    }

    if (!sos_found) return -12;

    uint32_t mcu_w = (uint32_t)j->max_h * 8U;
    uint32_t mcu_h = (uint32_t)j->max_v * 8U;
    uint32_t mcu_w_shift = (j->max_h == 2U) ? 4U : 3U;
    uint32_t mcu_h_shift = (j->max_v == 2U) ? 4U : 3U;
    uint32_t mcu_cols = (j->width + mcu_w - 1U) >> mcu_w_shift;
    uint32_t mcu_rows = (j->height + mcu_h - 1U) >> mcu_h_shift;
    uint32_t rst_left = j->rst_interval;
    if (mcu_cols == 0 || mcu_rows == 0 || mcu_cols > 160U || mcu_rows > 60U) return -12;

    for (uint32_t my = 0; my < mcu_rows; my++) {
        uint32_t py0 = my * mcu_h;
        for (uint32_t mx = 0; mx < mcu_cols; mx++) {
            uint32_t px0 = mx * mcu_w;
            if (j->rst_interval && rst_left == 0) {
                j->bitbuf = 0;
                j->bitcnt = 0;
                j->marker_hit = 0;
                while (j->pos + 1 < len) {
                    if (data[j->pos] == 0xFF && (data[j->pos + 1] >= 0xD0 && data[j->pos + 1] <= 0xD7)) {
                        j->pos += 2;
                        break;
                    }
                    j->pos++;
                }
                j->dc_pred[0] = j->dc_pred[1] = j->dc_pred[2] = 0;
                rst_left = j->rst_interval;
            }

            if (j->ncomp == 1) {
                if (jdec_decode_block(j, 0, j->mcu_y[0]) < 0) return -13;
                for (uint32_t y = 0; y < 8 && py0 + y < dst_h && py0 + y < j->height; y++) {
                    uint32_t *row = dst + (py0 + y) * dst_w + px0;
                    const uint8_t *ys = j->mcu_y[0] + y * 8;
                    for (uint32_t x = 0; x < 8 && px0 + x < dst_w && px0 + x < j->width; x++) {
                        uint32_t v = ys[x];
                        row[x] = 0xFF000000U | (v << 16) | (v << 8) | v;
                    }
                }
            } else {
                int nb = 0;
                for (int vy = 0; vy < j->vsamp[0]; vy++) {
                    for (int vx = 0; vx < j->hsamp[0]; vx++) {
                        if (jdec_decode_block(j, 0, j->mcu_y[nb++]) < 0) return -14;
                    }
                }
                if (jdec_decode_block(j, 1, j->mcu_cb) < 0) return -15;
                if (jdec_decode_block(j, 2, j->mcu_cr) < 0) return -16;

                uint32_t hshift = (j->max_h == 2) ? 1U : 0U;
                uint32_t vshift = (j->max_v == 2) ? 1U : 0U;
                uint32_t ymax = mcu_h;
                if (py0 + ymax > dst_h) ymax = (py0 < dst_h) ? (dst_h - py0) : 0;
                if (py0 + ymax > j->height) ymax = (py0 < j->height) ? (j->height - py0) : 0;
                uint32_t xmax = mcu_w;
                if (px0 + xmax > dst_w) xmax = (px0 < dst_w) ? (dst_w - px0) : 0;
                if (px0 + xmax > j->width) xmax = (px0 < j->width) ? (j->width - px0) : 0;

                for (uint32_t y = 0; y < ymax; y++) {
                    uint32_t *row = dst + (py0 + y) * dst_w + px0;
                    uint32_t cy = (y >> vshift) * 8U;
                    uint32_t by = (y >> 3) * j->hsamp[0];
                    uint32_t ly = (y & 7U) * 8U;
                    const uint8_t *yblk0 = j->mcu_y[by] + ly;
                    const uint8_t *yblk1 = (j->hsamp[0] == 2) ? (j->mcu_y[by + 1] + ly) : yblk0;
                    const uint8_t *cbp = j->mcu_cb + cy;
                    const uint8_t *crp = j->mcu_cr + cy;
                    for (uint32_t x = 0; x < xmax; x++) {
                        uint8_t yv = (x < 8) ? yblk0[x] : yblk1[x - 8];
                        uint32_t cx = x >> hshift;
                        row[x] = jdec_ycbcr_to_rgba8888(yv, cbp[cx], crp[cx]);
                    }
                }
            }
            if (j->rst_interval) rst_left--;
        }
    }
    return 0;
}

#endif /* TJPGD_MINI_H */
