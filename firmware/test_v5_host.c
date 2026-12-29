/*
 * Host unit & sanitizer test suite for ClusterPad v5.0 HW-JPEG Display & Telemetry Firmware.
 * Compiles with:
 *   gcc -DHOST_TEST -O1 -g -fsanitize=address,undefined -Wall -Wextra -Werror \
 *       firmware/test_v5_host.c firmware/cp_v5_firmware.c -o /tmp/test_v5_host
 */
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* ---- Host mock hardware state ---- */
static uint8_t  g_pkt10[112];
static uint8_t  g_pkt11[56];
static uint32_t g_tick_ms = 1000;
static uint8_t  g_anim_done = 1;
static uint8_t  g_upg_state = 0;

static int      g_mfc_inited = 0;
static int      g_mfc_decode_calls = 0;
static int      g_mfc_fail_next = 0;
static int      g_dcache_cleans = 0;

static int      g_lcd_enabled = 0;
static int      g_oem_layer_enabled = 1;
static int      g_lcd_syncs = 0;
static uint32_t g_lcd_w = 0, g_lcd_h = 0;
static uint32_t g_lcd_y = 0, g_lcd_u = 0;
static int      g_vsyncs = 0;

static uint32_t g_vbuf_addr[2] = { 0x24000000U, 0x24200000U };
static uint32_t g_vbuf_state[2] = { 0, 0 }; /* 0=free, 1=decoding, 2=display */
static int      g_vbuf_locks = 0;
static int      g_oem_subpage_calls = 0;

/* Host callbacks required by cp_v5_firmware.c under -DHOST_TEST */
const uint8_t *host5_pkt10(void) { return g_pkt10; }
const uint8_t *host5_pkt11(void) { return g_pkt11; }
uint32_t host5_tick_ms(void) { return g_tick_ms; }
uint32_t host5_free_heap(void) { return 8U * 1024U * 1024U; }
uint8_t  host5_anim_done(void) { return g_anim_done; }
uint8_t  host5_upg_state(void) { return g_upg_state; }
void    *host5_malloc(uint32_t sz) { return malloc(sz); }
void     host5_free(void *p) { free(p); }
void     host5_dcache_clean(uint32_t start, uint32_t end) { (void)start; (void)end; g_dcache_cleans++; }

void *host5_mfc_init(int32_t fmt) {
    assert(fmt == 110); /* JPEG */
    g_mfc_inited = 1;
    return (void *)(uintptr_t)0xCAFE0001U;
}
void host5_mfc_uninit(void *h) { (void)h; g_mfc_inited = 0; }

typedef struct {
    void     *mfc_handle;
    uint32_t  jpg_addr;
    uint32_t  jpg_size;
    uint32_t  y_addr;
    uint32_t  uv_addr;
    uint32_t  v_addr;
    uint32_t  reserved[2];
    uint16_t  width;
    uint16_t  height;
    uint32_t  out_fmt;
} host_mfc_jpeg_hdr_t;

int32_t host5_mfc_jpegdec(void *hdr_ptr) {
    host_mfc_jpeg_hdr_t *h = (host_mfc_jpeg_hdr_t *)hdr_ptr;
    g_mfc_decode_calls++;
    if (g_mfc_fail_next) { g_mfc_fail_next = 0; return -1; }
    h->width = 1280;
    h->height = 480;
    h->uv_addr = h->y_addr + 1280U * 480U;
    h->out_fmt = 0x20001U;
    return 0;
}

int32_t host5_lcd_set_sync(uint8_t layer) { (void)layer; g_lcd_syncs++; return 0; }
int32_t host5_lcd_set_size(uint8_t layer, uint32_t w, uint32_t h) { (void)layer; g_lcd_w = w; g_lcd_h = h; return 0; }
int32_t host5_lcd_set_fmt(uint8_t layer, uint8_t fmt) { (void)layer; (void)fmt; return 0; }
int32_t host5_lcd_enable(uint8_t layer, uint8_t en) {
    if (layer == 0U) g_lcd_enabled = (int)en;
    else if (layer == 1U) g_oem_layer_enabled = (int)en;
    return 0;
}
int32_t host5_lcd_set_pos(uint8_t layer, int32_t x, int32_t y) { (void)layer; (void)x; (void)y; return 0; }
int32_t host5_lcd_set_yaddr(uint8_t layer, uint32_t a) { (void)layer; g_lcd_y = a; return 0; }
int32_t host5_lcd_set_uaddr(uint8_t layer, uint32_t a) { (void)layer; g_lcd_u = a; return 0; }
int32_t host5_lcd_set_vaddr(uint8_t layer, uint32_t a) { (void)layer; (void)a; return 0; }
int32_t host5_lcd_set_yuv420_mode(uint8_t layer, uint8_t m) { (void)layer; (void)m; return 0; }
int32_t host5_lcd_wait_vsync(void) { g_vsyncs++; return 0; }

int32_t host5_vbuf_lock(uint32_t tmo) { (void)tmo; g_vbuf_locks++; return 0; }
void    host5_vbuf_unlock(void) { g_vbuf_locks--; }
uint32_t host5_vbuf_get_free(void) {
    for (int i = 0; i < 2; i++) {
        if (g_vbuf_state[i] == 0) {
            g_vbuf_state[i] = 1;
            return g_vbuf_addr[i];
        }
    }
    return 0;
}
void host5_vbuf_set_display(uint32_t addr) {
    for (int i = 0; i < 2; i++) {
        if (g_vbuf_addr[i] == addr) g_vbuf_state[i] = 2;
        else if (g_vbuf_state[i] == 2) g_vbuf_state[i] = 0;
    }
}
void host5_vbuf_release(uint32_t addr) {
    for (int i = 0; i < 2; i++) {
        if (g_vbuf_addr[i] == addr) g_vbuf_state[i] = 0;
    }
}
int host5_oem_subpage_render(void *prev, const void *cur, void *win) {
    (void)prev; (void)cur; (void)win;
    g_oem_subpage_calls++;
    return 0;
}

/* ---- Functions under test from firmware/cp_v5_firmware.c ---- */
extern void     cp5_reset_for_test(void);
extern uint32_t cp5_crc32(const uint8_t *p, uint32_t n);
extern int      cp5_validate_header(const uint8_t *hdr20, uint8_t *out_type, uint32_t *out_seq,
                                    uint32_t *out_len, uint32_t *out_crc);
extern uint32_t cp5_build_telemetry_frame(uint8_t *out_buf, uint32_t cap, int force_send);
extern int      cp5_handle_ctrl_frame(uint8_t msg_type, const uint8_t *payload, uint32_t len);
extern int      cp5_handle_video_frame(const uint8_t *jpg, uint32_t len);
extern void     cp5_watchdog_tick(void);
extern void     cp5_on_video_disconnect(void);
extern int      cp5_subpage_hook(void *prev, const void *cur, void *win);
extern int      cp5_is_video_active(void);
extern int      cp5_is_user_oem_override(void);

static void reset_all(void) {
    memset(g_pkt10, 0, sizeof(g_pkt10));
    memset(g_pkt11, 0, sizeof(g_pkt11));
    g_tick_ms = 1000;
    g_anim_done = 1;
    g_upg_state = 0;
    g_mfc_inited = 0;
    g_mfc_decode_calls = 0;
    g_mfc_fail_next = 0;
    g_dcache_cleans = 0;
    g_lcd_enabled = 0;
    g_lcd_syncs = 0;
    g_lcd_w = 0; g_lcd_h = 0;
    g_lcd_y = 0; g_lcd_u = 0;
    g_vsyncs = 0;
    g_vbuf_state[0] = 0; g_vbuf_state[1] = 0;
    g_vbuf_locks = 0;
    g_oem_subpage_calls = 0;
    cp5_reset_for_test();
}

static void wr_le32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFFU);
    p[1] = (uint8_t)((v >> 8) & 0xFFU);
    p[2] = (uint8_t)((v >> 16) & 0xFFU);
    p[3] = (uint8_t)((v >> 24) & 0xFFU);
}
static uint32_t rd_le32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void test_cpv5_header_crc_reject(void) {
    reset_all();
    uint8_t hdr[20];
    memset(hdr, 0, sizeof(hdr));
    uint8_t type = 0; uint32_t seq = 0, len = 0, crc = 0;

    /* Bad magic */
    wr_le32(hdr + 0, 0x12345678U);
    hdr[4] = 1; hdr[5] = 0x21;
    assert(cp5_validate_header(hdr, &type, &seq, &len, &crc) < 0);

    /* Oversize payload (> 256 KB) */
    wr_le32(hdr + 0, 0x35565043U); /* "CPV5" */
    wr_le32(hdr + 12, 262145U);
    assert(cp5_validate_header(hdr, &type, &seq, &len, &crc) < 0);

    /* Valid header */
    wr_le32(hdr + 8, 7U);
    wr_le32(hdr + 12, 128U);
    wr_le32(hdr + 16, 0xAABBCCDDU);
    assert(cp5_validate_header(hdr, &type, &seq, &len, &crc) == 0);
    assert(type == 0x21 && seq == 7U && len == 128U && crc == 0xAABBCCDDU);
    printf("PASS: test_cpv5_header_crc_reject\n");
}

static void test_telemetry_push_on_change(void) {
    reset_all();
    uint8_t buf[512];
    /* First call sends initial snapshot */
    uint32_t n = cp5_build_telemetry_frame(buf, sizeof(buf), 0);
    assert(n > 20U);
    assert(rd_le32(buf + 0) == 0x35565043U);
    assert(buf[5] == 0x01U); /* TELEMETRY_RAW */
    uint32_t plen = rd_le32(buf + 12);
    assert(plen == 204U); /* 36B meta + 112B pkt10 + 56B pkt11 */
    assert(rd_le32(buf + 16) == cp5_crc32(buf + 20, plen));
    assert(rd_le32(buf + 20) == 0x43500500U); /* CP_FW_VER v5.0 */

    /* No change after 100ms -> 0 bytes */
    g_tick_ms += 100;
    assert(cp5_build_telemetry_frame(buf, sizeof(buf), 0) == 0U);

    /* Change 1 byte in pkt10 -> immediate push */
    g_pkt10[0x1C] = 68; /* speed 68 km/h */
    g_tick_ms += 50;
    n = cp5_build_telemetry_frame(buf, sizeof(buf), 0);
    assert(n == 224U);
    assert(buf[20 + 36 + 0x1C] == 68);

    /* Steady state for 1000ms -> heartbeat push */
    g_tick_ms += 1000;
    n = cp5_build_telemetry_frame(buf, sizeof(buf), 0);
    assert(n == 224U);
    printf("PASS: test_telemetry_push_on_change\n");
}

static void test_hw_jpeg_decode_and_vbuf_swap(void) {
    reset_all();
    uint8_t ctrl[4] = { 1, 0, 0, 0 }; /* enable fullscreen display */
    assert(cp5_handle_ctrl_frame(0x10U, ctrl, sizeof(ctrl)) == 0);

    uint8_t fake_jpg[64];
    memset(fake_jpg, 0xAB, sizeof(fake_jpg));
    fake_jpg[0] = 0xFF; fake_jpg[1] = 0xD8;
    fake_jpg[62] = 0xFF; fake_jpg[63] = 0xD9;

    assert(cp5_handle_video_frame(fake_jpg, sizeof(fake_jpg)) == 0);
    assert(g_mfc_inited == 1);
    assert(g_mfc_decode_calls == 1);
    assert(g_dcache_cleans >= 1);
    assert(g_lcd_enabled == 1);
    assert(g_lcd_w == 1280U && g_lcd_h == 480U);
    assert(cp5_is_video_active() == 1);
    uint32_t first_y = g_lcd_y;

    /* Second frame swaps cleanly to second vbuf and releases first */
    g_tick_ms += 33;
    assert(cp5_handle_video_frame(fake_jpg, sizeof(fake_jpg)) == 0);
    assert(g_mfc_decode_calls == 2);
    assert(g_lcd_y != first_y);
    /* Exactly one buffer in display (2) and one free (0), 0 stuck in decode (1) */
    assert((g_vbuf_state[0] == 2 && g_vbuf_state[1] == 0) ||
           (g_vbuf_state[0] == 0 && g_vbuf_state[1] == 2));
    assert(g_vbuf_locks == 0);
    printf("PASS: test_hw_jpeg_decode_and_vbuf_swap\n");
}

static void test_watchdog_3s_auto_restore(void) {
    reset_all();
    uint8_t ctrl[4] = { 1, 0, 0, 0 };
    assert(cp5_handle_ctrl_frame(0x10U, ctrl, sizeof(ctrl)) == 0);
    uint8_t fake_jpg[16] = { 0xFF, 0xD8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF, 0xD9 };
    assert(cp5_handle_video_frame(fake_jpg, sizeof(fake_jpg)) == 0);
    assert(cp5_is_video_active() == 1);

    /* Keepalive at 2500ms refreshes watchdog */
    g_tick_ms += 2500;
    assert(cp5_handle_ctrl_frame(0x12U, NULL, 0) == 0);
    cp5_watchdog_tick();
    assert(cp5_is_video_active() == 1);

    /* Advance 3001ms without frame or keepalive -> auto restore OEM */
    g_tick_ms += 3001;
    cp5_watchdog_tick();
    assert(cp5_is_video_active() == 0);
    assert(g_lcd_enabled == 0);
    assert(g_vbuf_state[0] == 0 && g_vbuf_state[1] == 0);
    printf("PASS: test_watchdog_3s_auto_restore\n");
}

static void test_disconnect_and_fota_restore(void) {
    reset_all();
    uint8_t ctrl[4] = { 1, 0, 0, 0 };
    uint8_t fake_jpg[16] = { 0xFF, 0xD8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF, 0xD9 };
    assert(cp5_handle_ctrl_frame(0x10U, ctrl, sizeof(ctrl)) == 0);
    assert(cp5_handle_video_frame(fake_jpg, sizeof(fake_jpg)) == 0);
    assert(cp5_is_video_active() == 1);
    assert(g_lcd_enabled == 1 && g_oem_layer_enabled == 0);

    /* Disconnect immediately restores OEM Layer 1 and disables Layer 0 */
    cp5_on_video_disconnect();
    assert(cp5_is_video_active() == 0);
    assert(g_lcd_enabled == 0 && g_oem_layer_enabled == 1);

    /* OEM FOTA active immediately disables video and restores OEM Layer 1 */
    assert(cp5_handle_video_frame(fake_jpg, sizeof(fake_jpg)) == 0);
    assert(cp5_is_video_active() == 1);
    assert(g_lcd_enabled == 1 && g_oem_layer_enabled == 0);
    g_upg_state = 1;
    cp5_watchdog_tick();
    assert(cp5_is_video_active() == 0);
    assert(g_lcd_enabled == 0 && g_oem_layer_enabled == 1);
    assert(cp5_handle_video_frame(fake_jpg, sizeof(fake_jpg)) < 0);
    printf("PASS: test_disconnect_and_fota_restore\n");
}

static void test_steering_wheel_triple_press_toggle(void) {
    reset_all();
    uint8_t ctrl[4] = { 1, 0, 0, 0 };
    uint8_t fake_jpg[16] = { 0xFF, 0xD8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF, 0xD9 };
    assert(cp5_handle_ctrl_frame(0x10U, ctrl, sizeof(ctrl)) == 0);
    assert(cp5_handle_video_frame(fake_jpg, sizeof(fake_jpg)) == 0);
    assert(cp5_is_video_active() == 1);

    uint8_t cur[112];
    memset(cur, 0, sizeof(cur));
    /* Initial subpage 0 */
    cur[0x40] = (0U << 1);
    cp5_subpage_hook(NULL, cur, NULL);

    /* 3 subpage presses within 1200ms -> forces OEM restore */
    g_tick_ms += 300; cur[0x40] = (1U << 1); cp5_subpage_hook(NULL, cur, NULL);
    g_tick_ms += 300; cur[0x40] = (2U << 1); cp5_subpage_hook(NULL, cur, NULL);
    g_tick_ms += 300; cur[0x40] = (0U << 1); cp5_subpage_hook(NULL, cur, NULL);
    assert(cp5_is_user_oem_override() == 1);
    cp5_watchdog_tick();
    assert(cp5_is_video_active() == 0);
    assert(g_oem_subpage_calls == 4);
    printf("PASS: test_steering_wheel_triple_press_toggle\n");
}

int main(void) {
    test_cpv5_header_crc_reject();
    test_telemetry_push_on_change();
    test_hw_jpeg_decode_and_vbuf_swap();
    test_watchdog_3s_auto_restore();
    test_disconnect_and_fota_restore();
    test_steering_wheel_triple_press_toggle();
    printf("ALL 6 V5 FIRMWARE HOST TESTS PASSED\n");
    return 0;
}
