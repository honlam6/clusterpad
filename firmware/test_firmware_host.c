/*
 * Host unit test suite for ClusterPad v3.3 C firmware engine (cp_firmware.c + tjpgd_mini.h).
 * Compiles natively on macOS/Linux with -DHOST_TEST (ASan/UBSan/TSan clean!) and validates:
 *   1. SPSC lock-free ring buffer wrap-around, full/empty, multi-message integrity
 *   2. Legacy hook114 + TCP 10004 framing (fragmented rx, garbage prefix, atomic batch commit)
 *   3. Stream PiP Fusion geometry + stream_mode gating (UDP dropped when stream_mode == 0)
 *   4. UDP 10005 out-of-order chunk reassembly, CRC32 integrity, Video ACK/NACK (subtype 24)
 *   5. UDP regression: stale old-frame packet NEVER clobbers newer frame in progress
 *   6. UDP regression: overlapping/gapped chunk offsets rejected (never publishes corrupt frame)
 *   7. Security regression (P0-1): oversubscribed DHT table (bits[0]=255) rejected with zero OOB
 *   8. Embedded Baseline JPEG -> RGB565 decoder pixel accuracy & UBSan cleanliness
 *   9. Subtype 23 Live 96x96 Album Cover Art -> 'ALBM'
 *  10. Multi-threaded TSan stress test: concurrent TCP album art + UDP video + cp_ui_tick
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <assert.h>
#include <pthread.h>

/* Mock AWTK widget + bitmap runtime (properly aligned for 64-bit host UBSan!) */
typedef struct {
    int32_t x, y, w, h;
    char name[32];
    char text[128];
    char img[32];
    char last_style_k[32];
    char last_style_v[32];
    uint8_t opacity;
    int visible;
    int inval_count;
} mock_widget_t;

#define MOCK_GB_VT_CANARY 0x202777F8U

typedef struct {
    uint32_t vt_canary;
    uint8_t *data;
    uint32_t w, h;
} mock_gb_t;

typedef struct {
    uint32_t w, h, line_len, fmt;
    uint16_t flags;
    int lock_depth;
    mock_gb_t *buffer;
    uint8_t *data; /* convenience alias for assertions */
} mock_bm_host_t;

static mock_widget_t g_widgets[32];
static int g_nwidgets = 0;
static mock_bm_host_t *g_last_bm = NULL;
static char g_last_bm_name[32] = "";
static int g_dirty_marks = 0;
static uint32_t g_mock_oem_theme = 2U; /* 2=Day, 1=Night */

void *host_find_widget(const char *name) {
    for (int i = 0; i < g_nwidgets; i++) {
        if (strcmp(g_widgets[i].name, name) == 0) return &g_widgets[i];
    }
    mock_widget_t *w = &g_widgets[g_nwidgets++];
    memset(w, 0, sizeof(*w));
    w->opacity = 255;
    strncpy(w->name, name, sizeof(w->name) - 1);
    return w;
}

void host_widget_set_text(void *wp, const char *utf8) {
    mock_widget_t *w = (mock_widget_t *)wp;
    strncpy(w->text, utf8, sizeof(w->text) - 1);
}

void host_widget_set_visible(void *wp, int vis) {
    ((mock_widget_t *)wp)->visible = vis;
}

void host_widget_set_opacity(void *wp, uint8_t opacity) {
    ((mock_widget_t *)wp)->opacity = opacity;
}

uint32_t host_read_oem_theme(void) {
    return g_mock_oem_theme;
}

void host_widget_set_style(void *wp, const char *key, const char *val) {
    mock_widget_t *w = (mock_widget_t *)wp;
    strncpy(w->last_style_k, key, sizeof(w->last_style_k) - 1);
    strncpy(w->last_style_v, val, sizeof(w->last_style_v) - 1);
}

void host_image_set(void *wp, const char *name) {
    mock_widget_t *w = (mock_widget_t *)wp;
    strncpy(w->img, name, sizeof(w->img) - 1);
}

void host_widget_invalidate(void *wp) {
    ((mock_widget_t *)wp)->inval_count++;
}

void *host_bitmap_create_ex(uint32_t w, uint32_t h, uint32_t line_len, uint32_t fmt) {
    mock_bm_host_t *bm = (mock_bm_host_t *)calloc(1, sizeof(mock_bm_host_t));
    mock_gb_t *gb = (mock_gb_t *)calloc(1, sizeof(mock_gb_t));
    gb->vt_canary = MOCK_GB_VT_CANARY;
    gb->w = w; gb->h = h;
    gb->data = (uint8_t *)calloc(1, (size_t)line_len * h);
    bm->w = w; bm->h = h; bm->line_len = line_len; bm->fmt = fmt;
    bm->buffer = gb;
    bm->data = gb->data;
    g_last_bm = bm;
    return bm;
}

uint8_t *host_bitmap_lock_write(void *bmp) {
    mock_bm_host_t *bm = (mock_bm_host_t *)bmp;
    assert(bm != NULL && bm->buffer != NULL);
    assert(bm->buffer->vt_canary == MOCK_GB_VT_CANARY);
    assert(bm->lock_depth == 0);
    bm->lock_depth++;
    return bm->buffer->data;
}

void host_bitmap_unlock(void *bmp) {
    mock_bm_host_t *bm = (mock_bm_host_t *)bmp;
    assert(bm != NULL && bm->buffer != NULL);
    assert(bm->buffer->vt_canary == MOCK_GB_VT_CANARY);
    assert(bm->lock_depth == 1);
    bm->lock_depth--;
}

void *host_image_mgr_get(void) { return (void *)0x1234; }
void host_image_mgr_add(void *m, const char *name, void *bm) {
    (void)m; (void)bm;
    strncpy(g_last_bm_name, name, sizeof(g_last_bm_name) - 1);
}
void host_bitmap_mark_dirty(void *bmp, const char *name) {
    /* Enforce OEM nvgUpdateImage (0x2007d28c) & graphic_buffer_t (0x2011364c) contract! */
    mock_bm_host_t *bm = (mock_bm_host_t *)bmp;
    assert(bm != NULL && bm->buffer != NULL && name != NULL);
    assert(bm->buffer->vt_canary == MOCK_GB_VT_CANARY);
    assert(bm->lock_depth == 0);
    assert(bm->fmt == 1U);
    assert(bm->line_len == bm->w * 4U);
    bm->flags |= 8U;
    g_dirty_marks++;
}
static uint32_t g_mock_tick_ms = 0U;
static int g_sp_render_calls = 0;
static uint32_t g_sp_last_rendered_idx = 99U;

int host_subpage_render(void *prev, const void *cur, void *win) {
    (void)prev; (void)win;
    g_sp_render_calls++;
    if (cur) {
        uint32_t w40 = 0;
        memcpy(&w40, (const uint8_t *)cur + 0x40, 4);
        g_sp_last_rendered_idx = (w40 >> 1) & 0x0FU;
    }
    return 0;
}

uint32_t host_tick_ms(void) { return g_mock_tick_ms; }

static mock_widget_t g_sp_widgets[64];
static int g_n_sp_widgets = 0;

void *host_find_child(void *win, const char *name) {
    (void)win;
    for (int i = 0; i < g_n_sp_widgets; i++) {
        if (strcmp(g_sp_widgets[i].name, name) == 0) return &g_sp_widgets[i];
    }
    assert(g_n_sp_widgets < 64);
    mock_widget_t *w = &g_sp_widgets[g_n_sp_widgets++];
    memset(w, 0, sizeof(*w));
    w->opacity = 255;
    strncpy(w->name, name, sizeof(w->name) - 1);
    return w;
}

void *host_malloc(uint32_t sz) { return malloc(sz); }
void  host_free(void *p) { free(p); }

#define HOST_TEST 1
#include "cp_firmware.c"

/* Embedded 64x64 Baseline JPEG: TL=red, TR=green, BL=blue, BR=yellow (724 bytes) */
static const uint8_t TEST_JPEG_64X64[724] = {
    0xff,0xd8,0xff,0xe0,0x00,0x10,0x4a,0x46,0x49,0x46,0x00,0x01,0x01,0x00,0x00,0x01,
    0x00,0x01,0x00,0x00,0xff,0xdb,0x00,0x43,0x00,0x06,0x04,0x05,0x06,0x05,0x04,0x06,
    0x06,0x05,0x06,0x07,0x07,0x06,0x08,0x0a,0x10,0x0a,0x0a,0x09,0x09,0x0a,0x14,0x0e,
    0x0f,0x0c,0x10,0x17,0x14,0x18,0x18,0x17,0x14,0x16,0x16,0x1a,0x1d,0x25,0x1f,0x1a,
    0x1b,0x23,0x1c,0x16,0x16,0x20,0x2c,0x20,0x23,0x26,0x27,0x29,0x2a,0x29,0x19,0x1f,
    0x2d,0x30,0x2d,0x28,0x30,0x25,0x28,0x29,0x28,0xff,0xdb,0x00,0x43,0x01,0x07,0x07,
    0x07,0x0a,0x08,0x0a,0x13,0x0a,0x0a,0x13,0x28,0x1a,0x16,0x1a,0x28,0x28,0x28,0x28,
    0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,
    0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,
    0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0x28,0xff,0xc0,
    0x00,0x11,0x08,0x00,0x40,0x00,0x40,0x03,0x01,0x22,0x00,0x02,0x11,0x01,0x03,0x11,
    0x01,0xff,0xc4,0x00,0x1f,0x00,0x00,0x01,0x05,0x01,0x01,0x01,0x01,0x01,0x01,0x00,
    0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x01,0x02,0x03,0x04,0x05,0x06,0x07,0x08,0x09,
    0x0a,0x0b,0xff,0xc4,0x00,0xb5,0x10,0x00,0x02,0x01,0x03,0x03,0x02,0x04,0x03,0x05,
    0x05,0x04,0x04,0x00,0x00,0x01,0x7d,0x01,0x02,0x03,0x00,0x04,0x11,0x05,0x12,0x21,
    0x31,0x41,0x06,0x13,0x51,0x61,0x07,0x22,0x71,0x14,0x32,0x81,0x91,0xa1,0x08,0x23,
    0x42,0xb1,0xc1,0x15,0x52,0xd1,0xf0,0x24,0x33,0x62,0x72,0x82,0x09,0x0a,0x16,0x17,
    0x18,0x19,0x1a,0x25,0x26,0x27,0x28,0x29,0x2a,0x34,0x35,0x36,0x37,0x38,0x39,0x3a,
    0x43,0x44,0x45,0x46,0x47,0x48,0x49,0x4a,0x53,0x54,0x55,0x56,0x57,0x58,0x59,0x5a,
    0x63,0x64,0x65,0x66,0x67,0x68,0x69,0x6a,0x73,0x74,0x75,0x76,0x77,0x78,0x79,0x7a,
    0x83,0x84,0x85,0x86,0x87,0x88,0x89,0x8a,0x92,0x93,0x94,0x95,0x96,0x97,0x98,0x99,
    0x9a,0xa2,0xa3,0xa4,0xa5,0xa6,0xa7,0xa8,0xa9,0xaa,0xb2,0xb3,0xb4,0xb5,0xb6,0xb7,
    0xb8,0xb9,0xba,0xc2,0xc3,0xc4,0xc5,0xc6,0xc7,0xc8,0xc9,0xca,0xd2,0xd3,0xd4,0xd5,
    0xd6,0xd7,0xd8,0xd9,0xda,0xe1,0xe2,0xe3,0xe4,0xe5,0xe6,0xe7,0xe8,0xe9,0xea,0xf1,
    0xf2,0xf3,0xf4,0xf5,0xf6,0xf7,0xf8,0xf9,0xfa,0xff,0xc4,0x00,0x1f,0x01,0x00,0x03,
    0x01,0x01,0x01,0x01,0x01,0x01,0x01,0x01,0x01,0x00,0x00,0x00,0x00,0x00,0x00,0x01,
    0x02,0x03,0x04,0x05,0x06,0x07,0x08,0x09,0x0a,0x0b,0xff,0xc4,0x00,0xb5,0x11,0x00,
    0x02,0x01,0x02,0x04,0x04,0x03,0x04,0x07,0x05,0x04,0x04,0x00,0x01,0x02,0x77,0x00,
    0x01,0x02,0x03,0x11,0x04,0x05,0x21,0x31,0x06,0x12,0x41,0x51,0x07,0x61,0x71,0x13,
    0x22,0x32,0x81,0x08,0x14,0x42,0x91,0xa1,0xb1,0xc1,0x09,0x23,0x33,0x52,0xf0,0x15,
    0x62,0x72,0xd1,0x0a,0x16,0x24,0x34,0xe1,0x25,0xf1,0x17,0x18,0x19,0x1a,0x26,0x27,
    0x28,0x29,0x2a,0x35,0x36,0x37,0x38,0x39,0x3a,0x43,0x44,0x45,0x46,0x47,0x48,0x49,
    0x4a,0x53,0x54,0x55,0x56,0x57,0x58,0x59,0x5a,0x63,0x64,0x65,0x66,0x67,0x68,0x69,
    0x6a,0x73,0x74,0x75,0x76,0x77,0x78,0x79,0x7a,0x82,0x83,0x84,0x85,0x86,0x87,0x88,
    0x89,0x8a,0x92,0x93,0x94,0x95,0x96,0x97,0x98,0x99,0x9a,0xa2,0xa3,0xa4,0xa5,0xa6,
    0xa7,0xa8,0xa9,0xaa,0xb2,0xb3,0xb4,0xb5,0xb6,0xb7,0xb8,0xb9,0xba,0xc2,0xc3,0xc4,
    0xc5,0xc6,0xc7,0xc8,0xc9,0xca,0xd2,0xd3,0xd4,0xd5,0xd6,0xd7,0xd8,0xd9,0xda,0xe2,
    0xe3,0xe4,0xe5,0xe6,0xe7,0xe8,0xe9,0xea,0xf2,0xf3,0xf4,0xf5,0xf6,0xf7,0xf8,0xf9,
    0xfa,0xff,0xda,0x00,0x0c,0x03,0x01,0x00,0x02,0x11,0x03,0x11,0x00,0x3f,0x00,0xe0,
    0xe8,0xa2,0x8a,0xf9,0x73,0xf7,0x80,0xa2,0x8a,0x28,0x03,0xd2,0x28,0xa2,0x8a,0xf9,
    0xc3,0xf8,0x9c,0x28,0xa2,0x8a,0x00,0xf3,0x7a,0x28,0xa2,0xbe,0x8c,0xfe,0xd8,0x0a,
    0x28,0xa2,0x80,0x3d,0x22,0x8a,0x28,0xaf,0x9c,0x3f,0x89,0xc2,0x8a,0x28,0xa0,0x0f,
    0x03,0xa2,0x8a,0x2b,0xfb,0x0c,0xfd,0x34,0x28,0xa2,0x8a,0x00,0xfb,0x32,0x8a,0x28,
    0xaf,0xe1,0x53,0xe9,0x42,0x8a,0x28,0xa0,0x0f,0x8c,0xe8,0xa2,0x8a,0xfe,0xea,0x3e,
    0x68,0x28,0xa2,0x8a,0x00,0xfb,0x32,0x8a,0x28,0xaf,0xe1,0x53,0xe9,0x42,0x8a,0x28,
    0xa0,0x0f,0xff,0xd9
};

static void append_frame(cp_state_t *st, uint32_t sub, const uint8_t *payload, uint32_t plen) {
    uint8_t hdr[16] = {0xFF, 0x5A, 0xFF, 0xA5};
    wr_le32(hdr + 4, CP_FRAME_TYPE);
    wr_le32(hdr + 8, sub);
    wr_le32(hdr + 12, plen);
    uint8_t tail[4] = {0xFF, 0xA5, 0xFF, 0x5A};
    memcpy(st->tcp_rx + st->tcp_rx_fill, hdr, 16); st->tcp_rx_fill += 16;
    if (plen) { memcpy(st->tcp_rx + st->tcp_rx_fill, payload, plen); st->tcp_rx_fill += plen; }
    memcpy(st->tcp_rx + st->tcp_rx_fill, tail, 4); st->tcp_rx_fill += 4;
}

static void make_udp_pkt(uint8_t *dst, uint16_t fid, uint16_t cidx, uint16_t ctot,
                         uint8_t fmt, uint8_t flg, uint16_t off,
                         const uint8_t *payload, uint32_t plen) {
    wr_le32(dst, CP_UDP_MAGIC);
    dst[4] = (uint8_t)(fid & 0xFF);  dst[5] = (uint8_t)(fid >> 8);
    dst[6] = (uint8_t)(cidx & 0xFF); dst[7] = (uint8_t)(cidx >> 8);
    dst[8] = (uint8_t)(ctot & 0xFF); dst[9] = (uint8_t)(ctot >> 8);
    dst[10] = fmt;
    dst[11] = flg;
    dst[12] = (uint8_t)(off & 0xFF); dst[13] = (uint8_t)(off >> 8);
    memcpy(dst + 14, payload, plen);
}

typedef struct {
    cp_state_t *st;
    volatile uint32_t stop;
} tsan_ctx_t;

static void *tsan_tcp_producer(void *arg) {
    tsan_ctx_t *tc = (tsan_ctx_t *)arg;
    uint8_t abuf[4 + sizeof(TEST_JPEG_64X64)];
    abuf[0] = 64; abuf[1] = 0; abuf[2] = 64; abuf[3] = 0;
    memcpy(abuf + 4, TEST_JPEG_64X64, sizeof(TEST_JPEG_64X64));
    for (int i = 0; i < 400; i++) {
        tc->st->tcp_rx_fill = 0;
        append_frame(tc->st, 23, abuf, sizeof(abuf));
        cp_parse_tcp_frames(tc->st);
    }
    return NULL;
}

static void *tsan_udp_producer(void *arg) {
    tsan_ctx_t *tc = (tsan_ctx_t *)arg;
    uint8_t frame[4 + sizeof(TEST_JPEG_64X64) + 4];
    frame[0] = 64; frame[1] = 0; frame[2] = 64; frame[3] = 0;
    memcpy(frame + 4, TEST_JPEG_64X64, sizeof(TEST_JPEG_64X64));
    uint32_t plen = 4 + (uint32_t)sizeof(TEST_JPEG_64X64);
    uint32_t crc = cp_crc32(frame, plen);
    wr_le32(frame + plen, crc);
    uint8_t pkt[14 + sizeof(frame)];
    for (uint16_t fid = 200; fid < 600; fid++) {
        make_udp_pkt(pkt, fid, 0, 1, CP_STREAM_FMT_JPEG, CP_UDP_FLAG_KEY | CP_UDP_FLAG_CRC32,
                     0, frame, plen + 4);
        cp_handle_udp_packet(tc->st, pkt, 14 + plen + 4);
    }
    return NULL;
}

int main(int argc, char **argv) {
    cp_state_t *st = (cp_state_t *)calloc(1, sizeof(cp_state_t));
    st->tcp_rx = (uint8_t *)calloc(1, CP_TCP_RX_SIZE);
    st->tcp_rx_cap = CP_TCP_RX_SIZE;
    cp_store_rel(&st->rev_enabled, 1U);
    spsc_init(&st->ctrl_q, st->ctrl_buf, CP_CTRL_Q_SIZE);
    spsc_init(&st->leg_q, st->leg_buf, CP_LEG_Q_SIZE);
    g_cp = st;

    /* 1. Test SPSC wrap-around across 2000 pushes/pops */
    uint8_t tmp[64], out[64];
    for (int i = 0; i < 2000; i++) {
        tmp[0] = (uint8_t)(i & 0xFF);
        tmp[1] = (uint8_t)((i >> 8) & 0xFF);
        assert(spsc_push(&st->ctrl_q, 1, tmp, 29) == 1);
        uint8_t sub = 0; uint16_t ol = 0;
        assert(spsc_pop(&st->ctrl_q, &sub, out, sizeof(out), &ol) == 1);
        assert(sub == 1 && ol == 29 && out[0] == tmp[0] && out[1] == tmp[1]);
    }
    printf("[PASS] 1. SPSC lock-free ring buffer wrap-around (2000 ops)\n");

    /* 2. Test TCP parser with garbage prefix + Atomic Batch Commit (subtype 22) */
    uint8_t batch[256];
    uint32_t bp = 0;
    batch[bp++] = 1; batch[bp++] = 5; batch[bp++] = 0;
    batch[bp++] = 2; memcpy(batch + bp, "250m", 4); bp += 4;
    batch[bp++] = 3; batch[bp++] = 8; batch[bp++] = 0;
    batch[bp++] = 2; memcpy(batch + bp, "#EAF2FF", 7); bp += 7;
    batch[bp++] = 15; batch[bp++] = 2; batch[bp++] = 0;
    batch[bp++] = 2; batch[bp++] = 200;

    st->tcp_rx[0] = 0xAA; st->tcp_rx[1] = 0xBB; st->tcp_rx_fill = 2;
    append_frame(st, 22, batch, bp);
    cp_parse_tcp_frames(st);
    cp_ui_tick();
    mock_widget_t *w_turn = (mock_widget_t *)host_find_widget("custom_nav_turn");
    assert(strcmp(w_turn->text, "250m") == 0);
    assert(w_turn->opacity == 200);
    assert(w_turn->inval_count == 1);
    assert(cp_load_acq(&st->oem_theme_val) == 2U && cp_load_acq(&st->oem_theme_pending) == 1U);
    cp_store_rel(&st->oem_theme_pending, 0U);
    g_mock_oem_theme = 1U;
    cp_ui_tick();
    assert(cp_load_acq(&st->oem_theme_val) == 1U && cp_load_acq(&st->oem_theme_pending) == 1U);
    printf("[PASS] 2. TCP framing + Atomic Batch Commit + real opacity + OEM Day/Night sync\n");

    /* 3. Verify UDP dropped while stream_mode == 0, then enable Borderless PiP mode 1 */
    uint8_t dummy_pkt[32];
    make_udp_pkt(dummy_pkt, 1, 0, 1, CP_STREAM_FMT_JPEG, 0, 0, (const uint8_t *)"\0\0\0\0", 4);
    cp_handle_udp_packet(st, dummy_pkt, 18);
    assert(st->vid_head == 0);

    uint8_t m1[1] = {1};
    cp_hook114_enqueue(21, m1, 1);
    cp_ui_tick();
    mock_widget_t *w_strm = (mock_widget_t *)host_find_widget("custom_stream");
    mock_widget_t *w_mask = (mock_widget_t *)host_find_widget("custom_map_mask");
    assert(w_strm->visible == 1 && w_strm->x == CP_PIP_X && w_strm->y == CP_PIP_Y && w_strm->w == CP_PIP_W && w_strm->h == CP_PIP_H);
    assert(w_mask->visible == 0); /* Borderless: no black vignette mask! */
    printf("[PASS] 3. Stream Borderless PiP geometry + stream_mode gating\n");

    /* 4. Test UDP out-of-order reassembly + Tile-Delta RLE-16 decode + Video ACK */
    uint8_t tile_frame[64];
    tile_frame[0] = (uint8_t)(CP_STRM_BM_W & 0xFF); tile_frame[1] = (uint8_t)(CP_STRM_BM_W >> 8);
    tile_frame[2] = (uint8_t)(CP_STRM_BM_H & 0xFF); tile_frame[3] = (uint8_t)(CP_STRM_BM_H >> 8);
    tile_frame[4] = 1; tile_frame[5] = 0;
    uint32_t tp = 6;
    tile_frame[tp++] = 10; tile_frame[tp++] = 0;
    tile_frame[tp++] = 20; tile_frame[tp++] = 0;
    tile_frame[tp++] = 4;  tile_frame[tp++] = 0;
    tile_frame[tp++] = 2;  tile_frame[tp++] = 0;
    tile_frame[tp++] = 8;  tile_frame[tp++] = 0;
    tile_frame[tp++] = 0x80 | 5;
    tile_frame[tp++] = 0x00; tile_frame[tp++] = 0xF8;
    tile_frame[tp++] = 1;
    tile_frame[tp++] = 0xE0; tile_frame[tp++] = 0x07;
    tile_frame[tp++] = 0x1F; tile_frame[tp++] = 0x00;

    uint8_t u1[64], u0[64];
    make_udp_pkt(u1, 7, 1, 2, CP_STREAM_FMT_TILE, 0, 12, tile_frame + 12, tp - 12);
    make_udp_pkt(u0, 7, 0, 2, CP_STREAM_FMT_TILE, 0, 0, tile_frame, 12);
    cp_handle_udp_packet(st, u1, 14 + (tp - 12));
    cp_handle_udp_packet(st, u0, 14 + 12);
    cp_ui_tick();
    assert(g_last_bm != NULL && strcmp(g_last_bm_name, "STRM") == 0);
    assert(g_last_bm->fmt == CP_BITMAP_FMT_RGBA8888 && g_last_bm->line_len == CP_STRM_BM_W * 4U);
    uint32_t *px = (uint32_t *)g_last_bm->data;
    assert(px[20 * CP_STRM_BM_W + 10] == 0xFF0000FFU); /* R=255, G=0, B=0, A=255 */
    assert(px[21 * CP_STRM_BM_W + 12] == 0xFF00FF00U); /* G=255 */
    assert(px[21 * CP_STRM_BM_W + 13] == 0xFFFF0000U); /* B=255 */
    assert(cp_load_acq(&st->vid_ack_pending) == 1U);
    assert(cp_load_acq(&st->vid_ack_word) == 7U); /* fid=7, status=0 (OK) */
    cp_store_rel(&st->vid_ack_pending, 0U);
    printf("[PASS] 4. UDP out-of-order + Tile-Delta RLE-16 -> 640x352 RGBA8888 + Video ACK (fid=7)\n");

    /* 5. Regression P1-4b #1: Stale packet (fid=8) arriving mid-frame (fid=9) MUST NOT kill fid=9! */
    uint32_t head_before = st->vid_head;
    uint8_t p_f9_c0[64], p_f8_stale[64], p_f9_c1[64];
    make_udp_pkt(p_f9_c0, 9, 0, 2, CP_STREAM_FMT_TILE, 0, 0, tile_frame, 12);
    make_udp_pkt(p_f8_stale, 8, 0, 1, CP_STREAM_FMT_TILE, 0, 0, tile_frame, 12);
    make_udp_pkt(p_f9_c1, 9, 1, 2, CP_STREAM_FMT_TILE, 0, 12, tile_frame + 12, tp - 12);
    cp_handle_udp_packet(st, p_f9_c0, 14 + 12);
    cp_handle_udp_packet(st, p_f8_stale, 14 + 12);
    cp_handle_udp_packet(st, p_f9_c1, 14 + (tp - 12));
    assert(st->vid_head == head_before + 1U);
    cp_ui_tick();
    assert(cp_load_acq(&st->vid_ack_word) == 9U);
    printf("[PASS] 5. Regression: stale old-frame UDP packet ignored without killing current frame\n");

    /* 6. Regression P1-4b #2: Overlapping offsets (both off=0) MUST be rejected! */
    head_before = st->vid_head;
    uint8_t bad_c0[64], bad_c1[64];
    make_udp_pkt(bad_c0, 10, 0, 2, CP_STREAM_FMT_TILE, 0, 0, tile_frame, 12);
    make_udp_pkt(bad_c1, 10, 1, 2, CP_STREAM_FMT_TILE, 0, 0, tile_frame, 12);
    cp_handle_udp_packet(st, bad_c0, 14 + 12);
    cp_handle_udp_packet(st, bad_c1, 14 + 12);
    assert(st->vid_head == head_before); /* Rejected! */
    assert(cp_load_acq(&st->vid_ack_word) == (10U | (1U << 16))); /* NACK status=1 */
    printf("[PASS] 6. Regression: overlapping/gapped UDP chunks rejected with NACK\n");

    /* 7. Regression P0-1: Oversubscribed DHT (bits[0]=255) MUST be rejected with ZERO heap overflow! */
    uint8_t evil_jpg[300];
    uint32_t ep = 0;
    evil_jpg[ep++] = 64; evil_jpg[ep++] = 0; evil_jpg[ep++] = 64; evil_jpg[ep++] = 0;
    evil_jpg[ep++] = 0xFF; evil_jpg[ep++] = 0xD8; /* SOI */
    evil_jpg[ep++] = 0xFF; evil_jpg[ep++] = 0xC4; /* DHT */
    uint16_t dht_len = 2 + 1 + 16 + 255;
    evil_jpg[ep++] = (uint8_t)(dht_len >> 8);
    evil_jpg[ep++] = (uint8_t)(dht_len & 0xFF);
    evil_jpg[ep++] = 0x00; /* DC table 0 */
    evil_jpg[ep++] = 255;  /* bits[0] = 255 (illegal! max for len=1 is 2) */
    for (int i = 1; i < 16; i++) evil_jpg[ep++] = 0;
    for (int i = 0; i < 255; i++) evil_jpg[ep++] = (uint8_t)i;
    uint8_t evil_udp[14 + sizeof(evil_jpg)];
    make_udp_pkt(evil_udp, 11, 0, 1, CP_STREAM_FMT_JPEG, 0, 0, evil_jpg, ep);
    cp_handle_udp_packet(st, evil_udp, 14 + ep);
    cp_ui_tick();
    assert(cp_load_acq(&st->vid_ack_word) == (11U | (2U << 16))); /* Decode error NACK, NO crash! */
    printf("[PASS] 7. Security P0-1: oversubscribed DHT (bits[0]=255) rejected safely (ASan clean)\n");

    /* 8. Regression: Real Baseline JPEG + CRC32 (valid & corrupted) + UBSan clean IDCT */
    uint8_t jframe[4 + sizeof(TEST_JPEG_64X64) + 4];
    jframe[0] = 64; jframe[1] = 0; jframe[2] = 64; jframe[3] = 0;
    memcpy(jframe + 4, TEST_JPEG_64X64, sizeof(TEST_JPEG_64X64));
    uint32_t jlen = 4 + (uint32_t)sizeof(TEST_JPEG_64X64);
    uint32_t jcrc = cp_crc32(jframe, jlen);
    wr_le32(jframe + jlen, jcrc ^ 1U); /* Flip 1 bit in CRC -> MUST reject */
    uint8_t judp[14 + sizeof(jframe)];
    head_before = st->vid_head;
    make_udp_pkt(judp, 12, 0, 1, CP_STREAM_FMT_JPEG, CP_UDP_FLAG_CRC32, 0, jframe, jlen + 4);
    cp_handle_udp_packet(st, judp, 14 + jlen + 4);
    assert(st->vid_head == head_before);

    wr_le32(jframe + jlen, jcrc); /* Valid CRC */
    make_udp_pkt(judp, 13, 0, 1, CP_STREAM_FMT_JPEG, CP_UDP_FLAG_KEY | CP_UDP_FLAG_CRC32, 0, jframe, jlen + 4);
    cp_handle_udp_packet(st, judp, 14 + jlen + 4);
    cp_ui_tick();
    assert(cp_load_acq(&st->vid_ack_word) == 13U);
    uint32_t p_tl = px[8 * CP_STRM_BM_W + 8];
    uint32_t p_tr = px[8 * CP_STRM_BM_W + 48];
    uint32_t p_bl = px[48 * CP_STRM_BM_W + 8];
    int r_tl = p_tl & 0xFF, g_tl = (p_tl >> 8) & 0xFF, b_tl = (p_tl >> 16) & 0xFF;
    int r_tr = p_tr & 0xFF, g_tr = (p_tr >> 8) & 0xFF, b_tr = (p_tr >> 16) & 0xFF;
    int r_bl = p_bl & 0xFF, g_bl = (p_bl >> 8) & 0xFF, b_bl = (p_bl >> 16) & 0xFF;
    assert((p_tl >> 24) == 0xFF && r_tl > 190 && g_tl < 50 && b_tl < 50);
    assert((p_tr >> 24) == 0xFF && g_tr > 180 && r_tr < 50 && b_tr < 50);
    assert((p_bl >> 24) == 0xFF && b_bl > 190 && r_bl < 50 && g_bl < 50);
    printf("[PASS] 8. Embedded Baseline JPEG -> RGBA8888 + CRC32 verified pixel-accurate & UBSan clean\n");

    /* 9. Subtype 23 Live Album Cover Art -> 'ALBM' via 2-slot SPSC */
    st->tcp_rx_fill = 0;
    append_frame(st, 23, jframe, jlen);
    cp_parse_tcp_frames(st);
    cp_ui_tick();
    mock_widget_t *wa = (mock_widget_t *)host_find_widget("custom_album_art");
    assert(strcmp(wa->img, "ALBM") == 0 && strcmp(g_last_bm_name, "ALBM") == 0);
    printf("[PASS] 9. Subtype 23 Live Album Cover Art decoded -> 'ALBM'\n");

    /* Optional external CLI JPEG tests if provided */
    if (argc > 1) {
        FILE *f = fopen(argv[1], "rb");
        assert(f != NULL);
        fseek(f, 0, SEEK_END); long fl = ftell(f); fseek(f, 0, SEEK_SET);
        assert(fl > 0 && fl + 4 <= CP_VID_SLOT_SIZE);
        uint8_t *jb = (uint8_t *)malloc((size_t)fl + 4);
        jb[0] = (uint8_t)(CP_STRM_BM_W & 0xFF); jb[1] = (uint8_t)(CP_STRM_BM_W >> 8);
        jb[2] = (uint8_t)(CP_STRM_BM_H & 0xFF); jb[3] = (uint8_t)(CP_STRM_BM_H >> 8);
        assert(fread(jb + 4, 1, (size_t)fl, f) == (size_t)fl);
        fclose(f);
        cp_publish_video(st, CP_STREAM_FMT_JPEG, 0, 99, jb, (uint32_t)fl + 4);
        cp_ui_tick();
        free(jb);
        printf("[PASS] CLI external JPEG verified (%ld B)\n", fl);
    }

    /* 10. Multi-threaded TSan stress test (concurrent TCP album + UDP video + GUI tick) */
    tsan_ctx_t tctx = { st, 0 };
    pthread_t th_tcp, th_udp;
    assert(pthread_create(&th_tcp, NULL, tsan_tcp_producer, &tctx) == 0);
    assert(pthread_create(&th_udp, NULL, tsan_udp_producer, &tctx) == 0);
    for (int i = 0; i < 600; i++) {
        cp_ui_tick();
    }
    pthread_join(th_tcp, NULL);
    pthread_join(th_udp, NULL);
    cp_ui_tick();
    printf("[PASS] 10. Multi-threaded TSan stress test (TCP album + UDP video + GUI tick)\n");

    /* 11. Subtype 26 Live Uploaded Wallpaper hot-push -> 'WPLV' on DrivingBg */
    {
        uint32_t jcrc = cp_crc32(TEST_JPEG_64X64, sizeof(TEST_JPEG_64X64));
        uint8_t begin_bad[15] = { 0, 1, 0, 0x40, 0x01, 0xF0, 0x00, 0, 0, 0, 0, 0, 0, 0, 0 }; /* invalid 320x240 */
        st->tcp_rx_fill = 0;
        st->wp_rev_ack_pending = 0;
        append_frame(st, 26, begin_bad, sizeof(begin_bad));
        cp_parse_tcp_frames(st);
        assert(st->wp_rev_ack_pending == 1U && (st->wp_rev_ack_word & 0xFFFFU) == 1U);
        st->wp_rev_ack_pending = 0;

        /* Bad CRC rejected */
        uint8_t begin_crc[15];
        begin_crc[0] = 0; begin_crc[1] = 2; begin_crc[2] = 0;
        begin_crc[3] = (uint8_t)(640 & 0xFF); begin_crc[4] = (uint8_t)(640 >> 8);
        begin_crc[5] = (uint8_t)(240 & 0xFF); begin_crc[6] = (uint8_t)(240 >> 8);
        wr_le32(begin_crc + 7, sizeof(TEST_JPEG_64X64));
        wr_le32(begin_crc + 11, jcrc ^ 0xDEADBEEFU);
        append_frame(st, 26, begin_crc, sizeof(begin_crc));
        uint8_t ch1[5 + 300];
        ch1[0] = 1; wr_le32(ch1 + 1, 0); memcpy(ch1 + 5, TEST_JPEG_64X64, 300);
        append_frame(st, 26, ch1, sizeof(ch1));
        uint8_t ch2[5 + (sizeof(TEST_JPEG_64X64) - 300)];
        ch2[0] = 1; wr_le32(ch2 + 1, 300); memcpy(ch2 + 5, TEST_JPEG_64X64 + 300, sizeof(TEST_JPEG_64X64) - 300);
        append_frame(st, 26, ch2, sizeof(ch2));
        uint8_t commit_op[1] = { 2 };
        append_frame(st, 26, commit_op, 1);
        cp_parse_tcp_frames(st);
        assert(st->wp_rev_ack_pending == 1U && (st->wp_rev_ack_word & 0xFFFFU) == 1U);
        assert(st->wp_cmd_pending == 0U);
        st->wp_rev_ack_pending = 0;

        /* Valid 2-chunk 640x240 transfer -> status 0 & DrivingBg bound to WPLV */
        uint8_t begin_ok[15];
        begin_ok[0] = 0; begin_ok[1] = 3; begin_ok[2] = 0;
        begin_ok[3] = (uint8_t)(640 & 0xFF); begin_ok[4] = (uint8_t)(640 >> 8);
        begin_ok[5] = (uint8_t)(240 & 0xFF); begin_ok[6] = (uint8_t)(240 >> 8);
        wr_le32(begin_ok + 7, sizeof(TEST_JPEG_64X64));
        wr_le32(begin_ok + 11, jcrc);
        st->tcp_rx_fill = 0;
        append_frame(st, 26, begin_ok, sizeof(begin_ok));
        append_frame(st, 26, ch1, sizeof(ch1));
        append_frame(st, 26, ch2, sizeof(ch2));
        append_frame(st, 26, commit_op, 1);
        cp_parse_tcp_frames(st);
        assert(st->wp_cmd_pending == 1U);
        cp_ui_tick();
        assert(st->wp_cmd_pending == 0U && st->wp_active == 1U);
        assert(st->wp_ack_pending == 1U && st->wp_ack_word == ((3U << 16) | 0U));
        mock_widget_t *wbg = (mock_widget_t *)host_find_widget("DrivingBg");
        assert(strcmp(wbg->img, "WPLV") == 0);
        st->wp_ack_pending = 0;

        /* Dimension change after allocation rejected cleanly with status 6 */
        uint8_t begin_dim[15];
        begin_dim[0] = 0; begin_dim[1] = 4; begin_dim[2] = 0;
        begin_dim[3] = (uint8_t)(1280 & 0xFF); begin_dim[4] = (uint8_t)(1280 >> 8);
        begin_dim[5] = (uint8_t)(480 & 0xFF); begin_dim[6] = (uint8_t)(480 >> 8);
        wr_le32(begin_dim + 7, sizeof(TEST_JPEG_64X64));
        wr_le32(begin_dim + 11, jcrc);
        st->tcp_rx_fill = 0;
        append_frame(st, 26, begin_dim, sizeof(begin_dim));
        append_frame(st, 26, ch1, sizeof(ch1));
        append_frame(st, 26, ch2, sizeof(ch2));
        append_frame(st, 26, commit_op, 1);
        cp_parse_tcp_frames(st);
        cp_ui_tick();
        assert(st->wp_ack_pending == 1U && st->wp_ack_word == ((4U << 16) | 6U));
        st->wp_ack_pending = 0;

        /* Clear restores OEM Bg_1 (night) with status 5 */
        uint8_t clear_op[4] = { 3, 5, 0, 1 };
        st->tcp_rx_fill = 0;
        append_frame(st, 26, clear_op, sizeof(clear_op));
        cp_parse_tcp_frames(st);
        cp_ui_tick();
        assert(st->wp_active == 0U && strcmp(wbg->img, "Bg_1") == 0);
        assert(st->wp_ack_pending == 1U && st->wp_ack_word == ((5U << 16) | 5U));
        printf("[PASS] 11. Subtype 26 Live Uploaded Wallpaper (bad param/CRC, chunked WPLV, dim guard, clear)\n");
    }

    /* 12. Native EV Subpage Ring (Hook #4), Lyric Mirror + Progress, Trip/Energy (>1.5 kWh) & Charging */
    {
        uint8_t prev[112], cur[112];
        memset(prev, 0, sizeof(prev));
        memset(cur, 0, sizeof(cur));
        void *win = (void *)0x5555;
        /* Set EV mcu_tot=3, mcu_idx=0, Night theme (1), chrg=0 */
        wr_le32(cur + 0x40, (0U << 1) | (3U << 6));
        wr_le32(cur + 0x44, (0U << 8));
        cur[0x68] = 1U;
        wr_le32(cur + 0x18, 100U); /* OEM trip = 10.0 km */
        /* 350 V, +50 A -> 17.5 kW (raw curr = 1050), spd = 36 km/h, range = 320 km, SOC = 80% */
        wr_le32(cur + 0x1C, 36U | ((32768U + 2500U) << 16));
        wr_le32(cur + 0x20, (1195U) | (350U << 16));
        wr_le32(cur + 0x24, (1050U) | (320U << 16));
        wr_le32(cur + 0x28, (0U) | (80U << 16));

        /* Enable 5-page mode (lyric + trip, keep global=0) via sub 27 op=0 */
        uint8_t cfg5[3] = { 0, 3, 1 };
        st->tcp_rx_fill = 0;
        append_frame(st, 27, cfg5, 3);
        cp_parse_tcp_frames(st);
        cp_ui_tick();
        cp_subpage_hook(prev, cur, win);
        mock_widget_t *w_o1 = (mock_widget_t *)host_find_child(win, "subpage1");
        mock_widget_t *w_o2 = (mock_widget_t *)host_find_child(win, "subpage2");
        mock_widget_t *w_o3 = (mock_widget_t *)host_find_child(win, "subpage3EV");
        mock_widget_t *w_ly = (mock_widget_t *)host_find_child(win, "custom_sp_lyric");
        mock_widget_t *w_tr = (mock_widget_t *)host_find_child(win, "custom_sp_trip");
        mock_widget_t *w_ch = (mock_widget_t *)host_find_child(win, "custom_sp_chrg");
        mock_widget_t *w_dt = (mock_widget_t *)host_find_child(win, "custom_sp_dots");
        assert(w_o1->visible == 1 && w_ly->visible == 0 && w_tr->visible == 0 && w_dt->visible == 1);

        /* Right clicks: 0 -> 1 -> 2 -> 3 (Lyric) -> 4 (Trip) -> 0 (wrap!) */
        uint32_t seq_mcu[5] = { 1, 2, 0, 1, 2 };
        uint32_t exp_pos[5] = { 1, 2, 3, 4, 0 };
        for (int i = 0; i < 5; i++) {
            wr_le32(cur + 0x40, (seq_mcu[i] << 1) | (3U << 6));
            cp_subpage_hook(prev, cur, win);
            assert(st->sp_virt_pos == exp_pos[i]);
            if (exp_pos[i] == 3) assert(w_ly->visible == 1 && w_o1->visible == 0 && w_o2->visible == 0 && w_o3->visible == 0);
            if (exp_pos[i] == 4) assert(w_tr->visible == 1 && w_ly->visible == 0);
            if (exp_pos[i] == 0) assert(w_o1->visible == 1 && w_tr->visible == 0);
        }
        /* Left click from 0 wraps straight to 4 (Trip), then 3 (Lyric) */
        wr_le32(cur + 0x40, (1U << 1) | (3U << 6)); /* 2 -> 1 is delta=2 (Left) */
        cp_subpage_hook(prev, cur, win);
        assert(st->sp_virt_pos == 4 && w_tr->visible == 1);
        wr_le32(cur + 0x40, (0U << 1) | (3U << 6));
        cp_subpage_hook(prev, cur, win);
        assert(st->sp_virt_pos == 3 && w_ly->visible == 1);

        /* Verify global lyric suppression & lyric mirror + progress bar */
        uint8_t lyr_txt[1 + 6] = { 7, 'H', 'e', 'l', 'l', 'o', 0 };
        uint8_t lyr_vis[2] = { 12, '1' };
        uint8_t prog[7] = { 2, 0xF4, 0x01, 65, 0, 130, 0 }; /* 500 permille, 01:05 / 02:10 */
        st->tcp_rx_fill = 0;
        append_frame(st, 1, lyr_txt, 7);
        append_frame(st, 2, lyr_vis, 2);
        append_frame(st, 27, prog, 7);
        cp_parse_tcp_frames(st);
        cp_ui_tick();
        assert(strcmp(((mock_widget_t *)host_find_child(win, "sp_lyric_cur"))->text, "Hello") == 0);
        assert(((mock_widget_t *)host_find_widget("custom_lyric_box"))->visible == 0);
        assert(((mock_widget_t *)host_find_child(win, "sp_lyric_prog_fg"))->w == 134);
        assert(strcmp(((mock_widget_t *)host_find_child(win, "sp_lyric_time_l"))->text, "01:05") == 0);
        assert(strcmp(((mock_widget_t *)host_find_child(win, "sp_lyric_time_r"))->text, "02:10") == 0);

        /* 4-page mode (lyric only) */
        uint8_t cfg4[3] = { 0, 1, 0 };
        st->tcp_rx_fill = 0;
        append_frame(st, 27, cfg4, 3);
        cp_parse_tcp_frames(st);
        cp_ui_tick();
        assert(cp_sp_total_pages(st->sp_flags) == 4U);

        /* Restore 5-page mode & test pure-integer >1.5 kWh integration (tests uint64_t net_mws!) */
        st->tcp_rx_fill = 0;
        append_frame(st, 27, cfg5, 3);
        cp_parse_tcp_frames(st);
        cp_ui_tick();
        uint8_t rst[1] = { 3 };
        st->tcp_rx_fill = 0;
        append_frame(st, 27, rst, 1);
        cp_parse_tcp_frames(st);
        cp_ui_tick();

        /* Jump to trip page (4) and integrate 400s @ 17.5 kW (350V*50A) -> ~1.94 kWh, then 40s regen @ -10.5 kW */
        uint8_t jmp4[2] = { 1, 4 };
        st->tcp_rx_fill = 0;
        append_frame(st, 27, jmp4, 2);
        cp_parse_tcp_frames(st);
        cp_ui_tick();
        g_mock_tick_ms = 10000U;
        st->tr_inited = 0U;
        cp_sample_telemetry(st, cur, g_mock_tick_ms);
        wr_le32(cur + 0x18, 200U); /* +10.0 km trip */
        for (int s = 0; s < 400; s++) {
            g_mock_tick_ms += 1000U;
            cp_sample_telemetry(st, cur, g_mock_tick_ms);
        }
        /* Switch to regen: -30A / 10.5 kW for 40s (~0.116 kWh) */
        wr_le32(cur + 0x20, (915U) | (350U << 16));
        wr_le32(cur + 0x24, (970U) | (320U << 16));
        for (int s = 0; s < 40; s++) {
            g_mock_tick_ms += 1000U;
            cp_sample_telemetry(st, cur, g_mock_tick_ms);
        }
        cp_trip_refresh_ui(st, win);
        st->trip_tx_pending = 0U; /* Simulate rev_task having flushed the earlier reset snapshot */
        cp_trip_queue_snapshot(st);
        assert(st->tr_dis_mws > 6000000000ULL); /* > 1.67 kWh, proves no 32-bit truncation! */
        assert(st->tr_reg_mws > 350000000ULL);
        assert(st->trip_tx_pending == 1U && rd_le32(st->trip_tx_frame + 8) == 28U && rd_le32(st->trip_tx_frame + 16) == 100U);
        assert(rd_le32(st->trip_tx_frame + 24) > 16000U); /* > 1600.0 Wh discharged */
        assert(rd_le32(st->trip_tx_frame + 28) > 1000U);  /* > 100.0 Wh regenerated */
        assert(st->tr_max_pwr_w == 17500U); /* Regression: negative regen must never underflow uint32 peak power */
        assert(strstr(((mock_widget_t *)host_find_child(win, "sp_tr_km_val"))->text, "10.0 km") != NULL);
        assert(strcmp(((mock_widget_t *)host_find_child(win, "sp_tr_avg_val"))->text, "--.-") != 0);

        /* Charging passthrough (chrg=3) hides custom subpages, shows custom_sp_chrg, integrates 7.0 kW */
        wr_le32(cur + 0x44, (3U << 8));
        wr_le32(cur + 0x20, (1090U) | (350U << 16)); /* 1020 + 70 = 7.0 kW charging */
        cp_subpage_hook(prev, cur, win);
        assert(w_ch->visible == 1 && w_ly->visible == 0 && w_tr->visible == 0 && w_dt->visible == 0);
        for (int s = 0; s < 10; s++) {
            g_mock_tick_ms += 1000U;
            cp_sample_telemetry(st, cur, g_mock_tick_ms);
        }
        assert(st->tr_chrg_mws == 70000000ULL); /* 7000W * 10s */

        /* Non-EV cluster (mcu_tot=6) passes through untouched */
        wr_le32(cur + 0x44, 0U);
        wr_le32(cur + 0x40, (0U << 1) | (6U << 6));
        cp_subpage_hook(prev, cur, win);
        assert(w_ly->visible == 0 && w_tr->visible == 0 && w_dt->visible == 0 && w_ch->visible == 0);
        printf("[PASS] 12. Native Subpage Ring (3/4/5), Lyric Mirror/Progress, Trip/Energy (>1.5 kWh), Charging & Non-EV guards\n");
    }

    for (int i = 0; i < 2; i++) {
        if (st->vid_slot[i]) free(st->vid_slot[i]);
        if (st->album_slot[i]) free(st->album_slot[i]);
    }
    if (st->stream_bm_pip) {
        mock_bm_host_t *b = (mock_bm_host_t *)st->stream_bm_pip;
        free(b->data); free(b->buffer); free(b);
    }
    if (st->album_bm) {
        mock_bm_host_t *b = (mock_bm_host_t *)st->album_bm;
        free(b->data); free(b->buffer); free(b);
    }
    if (st->wp_bm) {
        mock_bm_host_t *b = (mock_bm_host_t *)st->wp_bm;
        free(b->data); free(b->buffer); free(b);
    }
    if (st->wp_rx_buf) free(st->wp_rx_buf);
    free(st->tcp_rx);
    free(st);
    printf("ALL FIRMWARE HOST TESTS PASSED!\n");
    return 0;
}
