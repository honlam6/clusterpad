/*
 * ClusterPad v5.0 Hardware-Decoded Display & Full Telemetry Firmware Engine
 * Target: SGMW E260S (HV10260P / AMT630HV100 ARMv7 FreeRTOS)
 *
 * Architecture:
 *  - Minimal 2-hook design (zero AWTK widget injection, zero ROMA patching):
 *      Hook #1 (0x200524CC): starts cp5_ctrl (TCP 10004) & cp5_vid (TCP 10006) tasks.
 *      Hook #2 (0x2019191C): observes steering-wheel subpage presses (pass-through to OEM).
 *  - TCP 10004 (CPV5): pushes 204B TELEMETRY_RAW (meta + raw pkt10[112] + pkt11[56])
 *    within 50ms on any change (1Hz steady heartbeat); receives DISPLAY_CTRL / KEEPALIVE.
 *  - TCP 10006 (CPV5): receives 1280x480 Baseline YUV420 JPEG (<= 256KB), cleans D-cache,
 *    decodes via hardware mfc_jpegdec into double-buffered vbuf, presents on LCD Layer 0.
 *  - Safety fallbacks: 3000ms watchdog, TCP disconnect, boot anim_done==0, OEM FOTA active,
 *    and steering-wheel triple-press within 2000ms all restore OEM cluster immediately.
 */
#include <stdint.h>
#include <stddef.h>
#include "e260s_v5_syms.h"

#define CP5_FW_VER          0x43500500U /* 'CP' + v5.0 */
#define CP5_MAGIC           0x35565043U /* "CPV5" LE */
#define CP5_PROTO_VER       1U
#define CP5_HDR_BYTES       20U
#define CP5_MAX_PAYLOAD     262144U     /* 256 KB max JPEG frame */

#define CP5_MSG_TELEMETRY   0x01U
#define CP5_MSG_DISP_CTRL   0x10U
#define CP5_MSG_KEEPALIVE   0x12U
#define CP5_MSG_FRAME_JPEG  0x21U
#define CP5_MSG_ACK         0x81U

#define CP5_HOST_IP_LE      0x6302A8C0U /* 192.168.2.99 LE */
#define CP5_CTRL_PORT       10004U
#define CP5_VID_PORT        10006U
#define CP5_WATCHDOG_MS     3000U
#define CP5_HB_MS           1000U
#define CP5_TRIPLE_WIN_MS   2000U
#define CP5_MFC_FMT_JPEG    110
#define CP5_LCD_VIDEO_LAYER 0U
#define CP5_LCD_OEM_LAYER   1U
#define CP5_LCD_FMT_YUV420  0U
#define CP5_LCD_YUV420_NV12 1U
#define CP5_FRT_EAGAIN      (-11)

/* Verified against E260S app.asm 0x20090714..0x20090810 (exact 40-byte struct):
 * +0x00 mfc_handle, +0x04 jpg_addr, +0x08 jpg_size,
 * +0x0C y_addr, +0x10 uv_addr, +0x14 v_addr,
 * +0x18..+0x1F reserved[2], +0x20 width, +0x22 height, +0x24 out_fmt */
typedef struct {
    void     *mfc_handle;  /* +0x00 */
    uint32_t  jpg_addr;    /* +0x04 */
    uint32_t  jpg_size;    /* +0x08 */
    uint32_t  y_addr;      /* +0x0C */
    uint32_t  uv_addr;     /* +0x10 */
    uint32_t  v_addr;      /* +0x14 */
    uint32_t  reserved[2]; /* +0x18..+0x1F */
    uint16_t  width;       /* +0x20 */
    uint16_t  height;      /* +0x22 */
    uint32_t  out_fmt;     /* +0x24 */
} cp5_mfc_jpeg_hdr_t;

#ifdef HOST_TEST
extern const uint8_t *host5_pkt10(void);
extern const uint8_t *host5_pkt11(void);
extern uint32_t host5_tick_ms(void);
extern uint32_t host5_free_heap(void);
extern uint8_t  host5_anim_done(void);
extern uint8_t  host5_upg_state(void);
extern void    *host5_malloc(uint32_t sz);
extern void     host5_free(void *p);
extern void     host5_dcache_clean(uint32_t start, uint32_t end);
extern void    *host5_mfc_init(int32_t fmt);
extern void     host5_mfc_uninit(void *h);
extern int32_t  host5_mfc_jpegdec(void *hdr);
extern int32_t  host5_lcd_set_sync(uint8_t layer);
extern int32_t  host5_lcd_set_size(uint8_t layer, uint32_t w, uint32_t h);
extern int32_t  host5_lcd_set_fmt(uint8_t layer, uint8_t fmt);
extern int32_t  host5_lcd_enable(uint8_t layer, uint8_t en);
extern int32_t  host5_lcd_set_pos(uint8_t layer, int32_t x, int32_t y);
extern int32_t  host5_lcd_set_yaddr(uint8_t layer, uint32_t a);
extern int32_t  host5_lcd_set_uaddr(uint8_t layer, uint32_t a);
extern int32_t  host5_lcd_set_vaddr(uint8_t layer, uint32_t a);
extern int32_t  host5_lcd_set_yuv420_mode(uint8_t layer, uint8_t m);
extern int32_t  host5_lcd_wait_vsync(void);
extern int32_t  host5_vbuf_lock(uint32_t tmo);
extern void     host5_vbuf_unlock(void);
extern uint32_t host5_vbuf_get_free(void);
extern void     host5_vbuf_set_display(uint32_t addr);
extern void     host5_vbuf_release(uint32_t addr);
extern int      host5_oem_subpage_render(void *prev, const void *cur, void *win);

#define HW_PKT10()              host5_pkt10()
#define HW_PKT11()              host5_pkt11()
#define HW_TICK_MS()            host5_tick_ms()
#define HW_FREE_HEAP()          host5_free_heap()
#define HW_ANIM_DONE()          host5_anim_done()
#define HW_UPG_STATE()          host5_upg_state()
#define HW_MALLOC(sz)           host5_malloc(sz)
#define HW_FREE(p)              host5_free(p)
#define HW_DCACHE_CLEAN(a, b)   host5_dcache_clean((a), (b))
#define HW_MFC_INIT(f)          host5_mfc_init(f)
#define HW_MFC_UNINIT(h)        host5_mfc_uninit(h)
#define HW_MFC_JPEGDEC(h)       host5_mfc_jpegdec(h)
#define HW_LCD_SYNC(l)          host5_lcd_set_sync(l)
#define HW_LCD_SIZE(l, w, h)    host5_lcd_set_size((l), (w), (h))
#define HW_LCD_FMT(l, f)        host5_lcd_set_fmt((l), (f))
#define HW_LCD_ENABLE(l, e)     host5_lcd_enable((l), (e))
#define HW_LCD_POS(l, x, y)     host5_lcd_set_pos((l), (x), (y))
#define HW_LCD_YADDR(l, a)      host5_lcd_set_yaddr((l), (a))
#define HW_LCD_UADDR(l, a)      host5_lcd_set_uaddr((l), (a))
#define HW_LCD_VADDR(l, a)      host5_lcd_set_vaddr((l), (a))
#define HW_LCD_YUV420(l, m)     host5_lcd_set_yuv420_mode((l), (m))
#define HW_LCD_VSYNC()          host5_lcd_wait_vsync()
#define HW_VBUF_LOCK(t)         host5_vbuf_lock(t)
#define HW_VBUF_UNLOCK()        host5_vbuf_unlock()
#define HW_VBUF_GET_FREE()      host5_vbuf_get_free()
#define HW_VBUF_SET_DISP(a)     host5_vbuf_set_display(a)
#define HW_VBUF_RELEASE(a)      host5_vbuf_release(a)
#define HW_OEM_SUBPAGE(p, c, w) host5_oem_subpage_render((p), (c), (w))
#else
typedef void    *(*fn_malloc_t)(uint32_t);
typedef void     (*fn_free_t)(void *);
typedef uint32_t (*fn_u32_void_t)(void);
typedef int      (*fn_xtask_create_t)(void (*)(void *), const char *, uint32_t, void *, uint32_t, void **);
typedef void     (*fn_vtask_delay_t)(uint32_t);
typedef void    *(*fn_fr_socket_t)(int, int, int);
typedef int      (*fn_fr_connect_t)(void *, const void *, uint32_t);
typedef int      (*fn_fr_recv_t)(void *, void *, uint32_t, uint32_t);
typedef int      (*fn_fr_send_t)(void *, const void *, uint32_t, uint32_t);
typedef int      (*fn_fr_close_t)(void *);
typedef int      (*fn_fr_setsopt_t)(void *, int, int, const void *, uint32_t);
typedef void     (*fn_dcache_t)(uint32_t, uint32_t);
typedef void    *(*fn_mfc_init_t)(int32_t);
typedef void     (*fn_mfc_uninit_t)(void *);
typedef int32_t  (*fn_mfc_jpegdec_t)(cp5_mfc_jpeg_hdr_t *);
typedef int32_t  (*fn_lcd_u8_t)(uint8_t);
typedef int32_t  (*fn_lcd_size_t)(uint8_t, uint32_t, uint32_t);
typedef int32_t  (*fn_lcd_u8u8_t)(uint8_t, uint8_t);
typedef int32_t  (*fn_lcd_pos_t)(uint8_t, int32_t, int32_t);
typedef int32_t  (*fn_lcd_addr_t)(uint8_t, uint32_t);
typedef int32_t  (*fn_lcd_void_t)(void);
typedef int32_t  (*fn_vbuf_lock_t)(uint32_t);
typedef void     (*fn_vbuf_void_t)(void);
typedef void     (*fn_vbuf_addr_t)(uint32_t);
typedef int      (*fn_oem_subpage_t)(void *, const void *, void *);

#define HW_PKT10()              ((const uint8_t *)VEH_PKT10_ADDR)
#define HW_PKT11()              ((const uint8_t *)VEH_PKT11_ADDR)
#define HW_TICK_MS()            (((fn_u32_void_t)FN_XTASK_GET_TICKS)())
#define HW_FREE_HEAP()          (((fn_u32_void_t)FN_XPORT_GET_FREE_HEAP)())
#define HW_ANIM_DONE()          (*(const volatile uint8_t *)REG_ANIM_DONE)
#define HW_UPG_STATE()          (*(const volatile uint8_t *)OEM_UPG_STATE_ADDR)
#define HW_MALLOC(sz)           (((fn_malloc_t)FN_PVPORT_MALLOC)(sz))
#define HW_FREE(p)              (((fn_free_t)FN_VPORT_FREE)(p))
#define HW_DCACHE_CLEAN(a, b)   (((fn_dcache_t)FN_DCACHE_CLEAN)((a), (b)))
#define HW_MFC_INIT(f)          (((fn_mfc_init_t)FN_MFC_INIT)(f))
#define HW_MFC_UNINIT(h)        (((fn_mfc_uninit_t)FN_MFC_UNINIT)(h))
#define HW_MFC_JPEGDEC(h)       (((fn_mfc_jpegdec_t)FN_MFC_JPEGDEC)(h))
#define HW_LCD_SYNC(l)          (((fn_lcd_u8_t)FN_LCD_SET_SYNC)(l))
#define HW_LCD_SIZE(l, w, h)    (((fn_lcd_size_t)FN_LCD_SET_SIZE)((l), (w), (h)))
#define HW_LCD_FMT(l, f)        (((fn_lcd_u8u8_t)FN_LCD_SET_FMT)((l), (f)))
#define HW_LCD_ENABLE(l, e)     (((fn_lcd_u8u8_t)FN_LCD_ENABLE)((l), (e)))
#define HW_LCD_POS(l, x, y)     (((fn_lcd_pos_t)FN_LCD_SET_POS)((l), (x), (y)))
#define HW_LCD_YADDR(l, a)      (((fn_lcd_addr_t)FN_LCD_SET_YADDR)((l), (a)))
#define HW_LCD_UADDR(l, a)      (((fn_lcd_addr_t)FN_LCD_SET_UADDR)((l), (a)))
#define HW_LCD_VADDR(l, a)      (((fn_lcd_addr_t)FN_LCD_SET_VADDR)((l), (a)))
#define HW_LCD_YUV420(l, m)     (((fn_lcd_u8u8_t)FN_LCD_SET_YUV420_MODE)((l), (m)))
#define HW_LCD_VSYNC()          (((fn_lcd_void_t)FN_LCD_WAIT_VSYNC)())
#define HW_VBUF_LOCK(t)         (((fn_vbuf_lock_t)FN_VBUF_LOCK)(t))
#define HW_VBUF_UNLOCK()        (((fn_vbuf_void_t)FN_VBUF_UNLOCK)())
#define HW_VBUF_GET_FREE()      (((fn_u32_void_t)FN_VBUF_GET_FREE)())
#define HW_VBUF_SET_DISP(a)     (((fn_vbuf_addr_t)FN_VBUF_SET_DISPLAY)(a))
#define HW_VBUF_RELEASE(a)      (((fn_vbuf_addr_t)FN_VBUF_RELEASE)(a))
#define HW_OEM_SUBPAGE(p, c, w) (((fn_oem_subpage_t)FN_ORIG_SUBPAGE)((p), (c), (w)))
#endif

static void cp5_memcpy(void *dst, const void *src, uint32_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    while (n--) *d++ = *s++;
}

static void cp5_memset(void *dst, uint8_t v, uint32_t n) {
    uint8_t *d = (uint8_t *)dst;
    while (n--) *d++ = v;
}

static int cp5_memcmp(const void *a, const void *b, uint32_t n) {
    const uint8_t *pa = (const uint8_t *)a;
    const uint8_t *pb = (const uint8_t *)b;
    while (n--) {
        if (*pa != *pb) return (int)*pa - (int)*pb;
        pa++; pb++;
    }
    return 0;
}

static uint32_t rd_le32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void wr_le16(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFFU);
    p[1] = (uint8_t)((v >> 8) & 0xFFU);
}

static void wr_le32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFFU);
    p[1] = (uint8_t)((v >> 8) & 0xFFU);
    p[2] = (uint8_t)((v >> 16) & 0xFFU);
    p[3] = (uint8_t)((v >> 24) & 0xFFU);
}

uint32_t cp5_crc32(const uint8_t *p, uint32_t n) {
    uint32_t crc = 0xFFFFFFFFU;
    for (uint32_t i = 0; i < n; i++) {
        crc ^= (uint32_t)p[i];
        for (int b = 0; b < 8; b++) {
            uint32_t m = -(crc & 1U);
            crc = (crc >> 1) ^ (0xEDB88320U & m);
        }
    }
    return ~crc;
}

typedef struct {
    volatile uint32_t display_allowed;     /* 0=OEM, 1=host fullscreen requested */
    volatile uint32_t video_active;        /* 0=OEM shown, 1=LCD video layer live */
    volatile uint32_t user_oem_override;   /* 1=steering-wheel triple-press forced OEM */
    volatile uint32_t last_frame_ms;       /* last valid JPEG or KEEPALIVE tick */
    volatile uint32_t decoded_frames;
    volatile uint32_t err_frames;
    volatile uint32_t tx_seq;
    volatile uint32_t subpage_seq;
    volatile uint32_t last_subpage_idx;
    volatile uint32_t subpage_inited;
    uint32_t press_times[3];
    uint32_t press_count;

    void    *mfc_handle;
    uint32_t disp_vbuf_addr;

    uint8_t  last_pkt10[112];
    uint8_t  last_pkt11[56];
    uint32_t last_tel_ms;
    uint32_t tel_sent_once;
} cp5_state_t;

static cp5_state_t g_cp5;

void cp5_reset_for_test(void) {
    cp5_memset(&g_cp5, 0, sizeof(g_cp5));
}

int cp5_is_video_active(void) {
    return (int)g_cp5.video_active;
}

int cp5_is_user_oem_override(void) {
    return (int)g_cp5.user_oem_override;
}

static void cp5_restore_oem_layer(void) {
    if (g_cp5.video_active) {
        /* Re-enable OEM AWTK Layer 1 first to avoid any black frame, then disable Layer 0 */
        HW_LCD_ENABLE(CP5_LCD_OEM_LAYER, 1U);
        HW_LCD_SYNC(CP5_LCD_OEM_LAYER);
        HW_LCD_ENABLE(CP5_LCD_VIDEO_LAYER, 0U);
        HW_LCD_SYNC(CP5_LCD_VIDEO_LAYER);
        g_cp5.video_active = 0U;
    }
    if (g_cp5.disp_vbuf_addr != 0U) {
        HW_VBUF_RELEASE(g_cp5.disp_vbuf_addr);
        g_cp5.disp_vbuf_addr = 0U;
    }
}

int cp5_validate_header(const uint8_t *hdr20, uint8_t *out_type, uint32_t *out_seq,
                        uint32_t *out_len, uint32_t *out_crc) {
    if (!hdr20) return -1;
    if (rd_le32(hdr20 + 0) != CP5_MAGIC) return -2;
    if (hdr20[4] != CP5_PROTO_VER) return -3;
    uint32_t plen = rd_le32(hdr20 + 12);
    if (plen > CP5_MAX_PAYLOAD) return -4;
    if (out_type) *out_type = hdr20[5];
    if (out_seq)  *out_seq  = rd_le32(hdr20 + 8);
    if (out_len)  *out_len  = plen;
    if (out_crc)  *out_crc  = rd_le32(hdr20 + 16);
    return 0;
}

uint32_t cp5_build_telemetry_frame(uint8_t *out_buf, uint32_t cap, int force_send) {
    const uint32_t payload_len = 36U + 112U + 56U; /* 204 B */
    const uint32_t total_len = CP5_HDR_BYTES + payload_len;
    if (!out_buf || cap < total_len) return 0U;

    const uint8_t *p10 = HW_PKT10();
    const uint8_t *p11 = HW_PKT11();
    uint32_t now = HW_TICK_MS();

    int changed = !g_cp5.tel_sent_once ||
                  cp5_memcmp(p10, g_cp5.last_pkt10, 112U) != 0 ||
                  cp5_memcmp(p11, g_cp5.last_pkt11, 56U) != 0;
    int heartbeat = (now - g_cp5.last_tel_ms) >= CP5_HB_MS;
    if (!force_send && !changed && !heartbeat) return 0U;

    cp5_memcpy(g_cp5.last_pkt10, p10, 112U);
    cp5_memcpy(g_cp5.last_pkt11, p11, 56U);
    g_cp5.last_tel_ms = now;
    g_cp5.tel_sent_once = 1U;

    uint8_t *pl = out_buf + CP5_HDR_BYTES;
    wr_le32(pl + 0,  CP5_FW_VER);
    wr_le16(pl + 4,  1280U);
    wr_le16(pl + 6,  480U);
    wr_le32(pl + 8,  HW_FREE_HEAP());
    wr_le32(pl + 12, now);
    wr_le32(pl + 16, g_cp5.decoded_frames);
    wr_le32(pl + 20, g_cp5.err_frames);
    pl[24] = (uint8_t)(g_cp5.video_active ? 1U : 0U);
    pl[25] = (uint8_t)(g_cp5.user_oem_override ? 1U : 0U);
    pl[26] = HW_ANIM_DONE();
    pl[27] = HW_UPG_STATE();
    wr_le32(pl + 28, g_cp5.subpage_seq);
    pl[32] = (uint8_t)((p10[0x68] & 0x3FU) == 1U ? 1U : 2U); /* 1=night, 2=day */
    pl[33] = 0U; pl[34] = 0U; pl[35] = 0U;

    cp5_memcpy(pl + 36, p10, 112U);
    cp5_memcpy(pl + 36 + 112, p11, 56U);

    uint32_t seq = ++g_cp5.tx_seq;
    uint32_t crc = cp5_crc32(pl, payload_len);
    wr_le32(out_buf + 0,  CP5_MAGIC);
    out_buf[4] = CP5_PROTO_VER;
    out_buf[5] = CP5_MSG_TELEMETRY;
    wr_le16(out_buf + 6,  0U);
    wr_le32(out_buf + 8,  seq);
    wr_le32(out_buf + 12, payload_len);
    wr_le32(out_buf + 16, crc);
    return total_len;
}

int cp5_handle_ctrl_frame(uint8_t msg_type, const uint8_t *payload, uint32_t len) {
    if (msg_type == CP5_MSG_DISP_CTRL) {
        if (!payload || len < 1U) return -1;
        if (payload[0] == 0U) {
            g_cp5.display_allowed = 0U;
            /* LCD/vbuf teardown is owned exclusively by cp5_vid_task via cp5_watchdog_tick() */
        } else {
            g_cp5.display_allowed = 1U;
            g_cp5.user_oem_override = 0U;
            g_cp5.last_frame_ms = HW_TICK_MS();
        }
        return 0;
    }
    if (msg_type == CP5_MSG_KEEPALIVE) {
        g_cp5.last_frame_ms = HW_TICK_MS();
        return 0;
    }
    return -2;
}

int cp5_handle_video_frame(const uint8_t *jpg, uint32_t len) {
    if (!jpg || len < 4U || len > CP5_MAX_PAYLOAD) { g_cp5.err_frames++; return -1; }
    if (jpg[0] != 0xFFU || jpg[1] != 0xD8U) { g_cp5.err_frames++; return -2; }
    if (!g_cp5.display_allowed || g_cp5.user_oem_override || HW_UPG_STATE() != 0U) {
        cp5_restore_oem_layer();
        return -3;
    }

    if (!g_cp5.mfc_handle) {
        g_cp5.mfc_handle = HW_MFC_INIT(CP5_MFC_FMT_JPEG);
        if (!g_cp5.mfc_handle) { g_cp5.err_frames++; return -4; }
    }

    /* FN_VBUF_GET_FREE / SET_DISP / RELEASE acquire and release the internal vbuf mutex themselves */
    uint32_t out_addr = HW_VBUF_GET_FREE();
    if (out_addr == 0U) { g_cp5.err_frames++; return -6; }

    uintptr_t jpg_va = (uintptr_t)jpg;
    HW_DCACHE_CLEAN((uint32_t)jpg_va, (uint32_t)(jpg_va + len));

    cp5_mfc_jpeg_hdr_t hdr;
    cp5_memset(&hdr, 0, sizeof(hdr));
    hdr.mfc_handle = g_cp5.mfc_handle;
    hdr.jpg_addr   = (uint32_t)jpg_va;
    hdr.jpg_size   = len;
    hdr.y_addr     = out_addr;

    if (HW_MFC_JPEGDEC(&hdr) != 0 || hdr.width == 0U || hdr.height == 0U) {
        HW_VBUF_RELEASE(out_addr);
        g_cp5.err_frames++;
        return -7;
    }

    /* Exact E260S LCD presentation sequence (app.asm 0x200907a0..0x2009082c):
     * Enable Layer 0 (YUV420 NV12 video) and disable Layer 1 (opaque OEM AWTK OSD). */
    HW_LCD_SIZE(CP5_LCD_VIDEO_LAYER, hdr.width, hdr.height);
    HW_LCD_POS(CP5_LCD_VIDEO_LAYER, 0, 0);
    HW_LCD_FMT(CP5_LCD_VIDEO_LAYER, CP5_LCD_FMT_YUV420);
    HW_LCD_YUV420(CP5_LCD_VIDEO_LAYER, CP5_LCD_YUV420_NV12);
    HW_LCD_ENABLE(CP5_LCD_VIDEO_LAYER, 1U);
    HW_LCD_ENABLE(CP5_LCD_OEM_LAYER, 0U);
    HW_LCD_YADDR(CP5_LCD_VIDEO_LAYER, hdr.y_addr);
    HW_LCD_UADDR(CP5_LCD_VIDEO_LAYER, hdr.uv_addr);
    HW_LCD_VADDR(CP5_LCD_VIDEO_LAYER, hdr.v_addr);
    HW_LCD_SYNC(CP5_LCD_VIDEO_LAYER);
    HW_LCD_SYNC(CP5_LCD_OEM_LAYER);
    HW_LCD_VSYNC();

    HW_VBUF_SET_DISP(out_addr);
    g_cp5.disp_vbuf_addr = out_addr;
    g_cp5.video_active = 1U;
    g_cp5.last_frame_ms = HW_TICK_MS();
    g_cp5.decoded_frames++;
    return 0;
}

void cp5_watchdog_tick(void) {
    if (!g_cp5.video_active) return;
    if (HW_UPG_STATE() != 0U || g_cp5.user_oem_override || !g_cp5.display_allowed) {
        cp5_restore_oem_layer();
        return;
    }
    uint32_t now = HW_TICK_MS();
    if ((now - g_cp5.last_frame_ms) > CP5_WATCHDOG_MS) {
        cp5_restore_oem_layer();
    }
}

void cp5_on_video_disconnect(void) {
    cp5_restore_oem_layer();
}

int cp5_subpage_hook(void *prev, const void *cur, void *win) {
    if (cur) {
        const uint8_t *c = (const uint8_t *)cur;
        uint32_t idx = (rd_le32(c + 0x40U) >> 1) & 0x0FU;
        if (!g_cp5.subpage_inited) {
            g_cp5.subpage_inited = 1U;
            g_cp5.last_subpage_idx = idx;
        } else if (idx != g_cp5.last_subpage_idx) {
            g_cp5.last_subpage_idx = idx;
            g_cp5.subpage_seq++;
            uint32_t now = HW_TICK_MS();
            if (g_cp5.press_count < 3U) {
                g_cp5.press_times[g_cp5.press_count++] = now;
            } else {
                g_cp5.press_times[0] = g_cp5.press_times[1];
                g_cp5.press_times[1] = g_cp5.press_times[2];
                g_cp5.press_times[2] = now;
            }
            if (g_cp5.press_count == 3U && (now - g_cp5.press_times[0]) <= CP5_TRIPLE_WIN_MS) {
                g_cp5.user_oem_override ^= 1U;
                g_cp5.press_count = 0U;
            }
        }
    }
    return HW_OEM_SUBPAGE(prev, cur, win);
}

#ifndef HOST_TEST
typedef struct {
    uint16_t sin_len_family;
    uint16_t sin_port;
    uint32_t sin_addr;
} cp5_sockaddr_t;

static uint16_t cp5_htons(uint16_t v) {
    return (uint16_t)((v >> 8) | (v << 8));
}

static int cp5_recv_exact(void *sock, uint8_t *buf, uint32_t n) {
    uint32_t got = 0U;
    uint32_t timeouts = 0U;
    while (got < n) {
        int r = ((fn_fr_recv_t)FN_FR_RECV)(sock, buf + got, n - got, 0U);
        if (r == 0 || r == CP5_FRT_EAGAIN) {
            /* FreeRTOS-Plus-TCP returns 0 on normal SO_RCVTIMEO; wait for remaining bytes */
            if (++timeouts >= 15U) return -1;
            continue;
        }
        if (r < 0) return -1;
        timeouts = 0U;
        got += (uint32_t)r;
    }
    return (int)got;
}

static void *cp5_connect_host(uint16_t port, uint32_t rcv_tmo_ms) {
    void *s = ((fn_fr_socket_t)FN_FR_SOCKET)(2, 1, 6);
    if (!s) return (void *)0;
    ((fn_fr_setsopt_t)FN_FR_SETSOCKOPT)(s, 0, 0, &rcv_tmo_ms, sizeof(rcv_tmo_ms));
    uint32_t snd_tmo = 3000U;
    ((fn_fr_setsopt_t)FN_FR_SETSOCKOPT)(s, 0, 1, &snd_tmo, sizeof(snd_tmo));
    cp5_sockaddr_t addr;
    addr.sin_len_family = 2U;
    addr.sin_port = cp5_htons(port);
    addr.sin_addr = CP5_HOST_IP_LE;
    if (((fn_fr_connect_t)FN_FR_CONNECT)(s, &addr, sizeof(addr)) != 0) {
        ((fn_fr_close_t)FN_FR_CLOSE)(s);
        return (void *)0;
    }
    return s;
}

static void cp5_ctrl_task(void *param) {
    (void)param;
    ((fn_vtask_delay_t)FN_VTASK_DELAY)(1500U);
    uint8_t tx_buf[256];
    uint8_t rx_hdr[CP5_HDR_BYTES];
    uint8_t rx_pl[64];

    for (;;) {
        void *s = cp5_connect_host(CP5_CTRL_PORT, 50U);
        if (!s) {
            ((fn_vtask_delay_t)FN_VTASK_DELAY)(1000U);
            continue;
        }
        g_cp5.tel_sent_once = 0U;
        for (;;) {
            if (HW_UPG_STATE() != 0U) {
                g_cp5.display_allowed = 0U;
                ((fn_vtask_delay_t)FN_VTASK_DELAY)(500U);
                continue;
            }
            uint32_t tn = cp5_build_telemetry_frame(tx_buf, sizeof(tx_buf), 0);
            if (tn > 0U) {
                if (((fn_fr_send_t)FN_FR_SEND)(s, tx_buf, tn, 0U) <= 0) break;
            }
            int r = ((fn_fr_recv_t)FN_FR_RECV)(s, rx_hdr, CP5_HDR_BYTES, 0U);
            if (r == 0 || r == CP5_FRT_EAGAIN) continue; /* Normal 50ms timeout */
            if (r < 0) break;
            if ((uint32_t)r < CP5_HDR_BYTES) {
                if (cp5_recv_exact(s, rx_hdr + r, CP5_HDR_BYTES - (uint32_t)r) <= 0) break;
            }
            uint8_t type = 0U; uint32_t seq = 0U, plen = 0U, crc = 0U;
            if (cp5_validate_header(rx_hdr, &type, &seq, &plen, &crc) != 0 || plen > sizeof(rx_pl)) break;
            if (plen > 0U && cp5_recv_exact(s, rx_pl, plen) <= 0) break;
            if (plen > 0U && cp5_crc32(rx_pl, plen) != crc) continue;
            int rc = cp5_handle_ctrl_frame(type, rx_pl, plen);
            /* Send ACK */
            uint8_t ack[CP5_HDR_BYTES + 8U];
            wr_le32(ack + CP5_HDR_BYTES + 0, seq);
            wr_le32(ack + CP5_HDR_BYTES + 4, (uint32_t)rc);
            wr_le32(ack + 0, CP5_MAGIC);
            ack[4] = CP5_PROTO_VER; ack[5] = CP5_MSG_ACK;
            wr_le16(ack + 6, 0U);
            wr_le32(ack + 8, ++g_cp5.tx_seq);
            wr_le32(ack + 12, 8U);
            wr_le32(ack + 16, cp5_crc32(ack + CP5_HDR_BYTES, 8U));
            if (((fn_fr_send_t)FN_FR_SEND)(s, ack, sizeof(ack), 0U) <= 0) break;
        }
        ((fn_fr_close_t)FN_FR_CLOSE)(s);
        ((fn_vtask_delay_t)FN_VTASK_DELAY)(800U);
    }
}

static void cp5_vid_task(void *param) {
    (void)param;
    ((fn_vtask_delay_t)FN_VTASK_DELAY)(1800U);
    uint8_t *jpg_buf = (uint8_t *)HW_MALLOC(CP5_MAX_PAYLOAD);
    uint8_t hdr[CP5_HDR_BYTES];

    for (;;) {
        if (!jpg_buf) {
            jpg_buf = (uint8_t *)HW_MALLOC(CP5_MAX_PAYLOAD);
            ((fn_vtask_delay_t)FN_VTASK_DELAY)(1000U);
            continue;
        }
        void *s = cp5_connect_host(CP5_VID_PORT, 200U);
        if (!s) {
            cp5_watchdog_tick();
            ((fn_vtask_delay_t)FN_VTASK_DELAY)(800U);
            continue;
        }
        for (;;) {
            cp5_watchdog_tick();
            int r = ((fn_fr_recv_t)FN_FR_RECV)(s, hdr, CP5_HDR_BYTES, 0U);
            if (r == 0 || r == CP5_FRT_EAGAIN) continue; /* Normal 200ms timeout; watchdog handles >3s stall */
            if (r < 0) break;
            if ((uint32_t)r < CP5_HDR_BYTES) {
                if (cp5_recv_exact(s, hdr + r, CP5_HDR_BYTES - (uint32_t)r) <= 0) break;
            }
            uint8_t type = 0U; uint32_t seq = 0U, plen = 0U, crc = 0U;
            if (cp5_validate_header(hdr, &type, &seq, &plen, &crc) != 0) break;
            if (plen > 0U && cp5_recv_exact(s, jpg_buf, plen) <= 0) break;
            if (plen > 0U && cp5_crc32(jpg_buf, plen) != crc) { g_cp5.err_frames++; continue; }
            if (type == CP5_MSG_FRAME_JPEG) {
                cp5_handle_video_frame(jpg_buf, plen);
            } else if (type == CP5_MSG_KEEPALIVE) {
                cp5_handle_ctrl_frame(CP5_MSG_KEEPALIVE, (const uint8_t *)0, 0U);
            }
        }
        cp5_on_video_disconnect();
        ((fn_fr_close_t)FN_FR_CLOSE)(s);
        ((fn_vtask_delay_t)FN_VTASK_DELAY)(800U);
    }
}

void cp5_init_tasks(void) {
    g_cp5.display_allowed = 1U; /* Default straight to v5 cluster as soon as host streams */
    ((fn_xtask_create_t)FN_XTASK_CREATE)(cp5_ctrl_task, "cp5_ctrl", 1024U, (void *)0, 2U, (void **)0);
    ((fn_xtask_create_t)FN_XTASK_CREATE)(cp5_vid_task,  "cp5_vid",  1024U, (void *)0, 3U, (void **)0);
}
#endif
