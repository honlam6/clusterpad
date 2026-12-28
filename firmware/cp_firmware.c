/*
 * ClusterPad v3.0 C Firmware Engine (AMT630HV100 / FreeRTOS + AWTK ARMv7).
 *
 * First-principles architecture:
 *  1. 100% AWTK Main-Thread Safety:
 *     - Neither rev_task (TCP 10004), udp_task (UDP 10005), nor hook114 (legacy 10003)
 *       ever calls any AWTK API directly!
 *     - Producers write into lock-free Single-Producer Single-Consumer (SPSC) ring buffers
 *       and a double-buffered compressed video slot.
 *     - cp_ui_tick() runs at ~60 Hz inside main_loop_simple_run (hooked at 0x201B34A8),
 *       draining control commands and decoding ready video frames exclusively on the AWTK
 *       GUI thread right before Vivante OpenGL frame rendering.
 *  2. O(1) Widget Pointer Cache + Atomic Batch Commit (subtype 22):
 *     - Eliminates O(N) 317-widget tree traversal on every frame and coalesces invalidation.
 *  3. Dual High-Speed Compressed Video Codecs over Dedicated UDP 10005 (and TCP subtype 20):
 *     - fmt 5: Raw RGB565 (backward compatible)
 *     - fmt 6: Tile-Delta RLE-16 RGB565 (sub-millisecond lossless dirty-rect updates)
 *     - fmt 7: Direct-to-RGB565 Baseline JPEG (tjpgd_mini.h, 15-45 KB/frame, zero malloc)
 *  4. Center PiP Fusion (mode 1) + Fullscreen (mode 2) Stream Control (subtype 21):
 *     - Mode 1 places live map cleanly inside center stage with feathered mask while
 *       preserving speed, gear, battery, warnings, and left nav card!
 */

#include <stdint.h>
#include <stddef.h>
#include "tjpgd_mini.h"

/* =====================================================================
 * Firmware Version & Protocol Constants
 * ===================================================================== */
#define CP_FW_VER           0x43500401U /* 'CP' + v4.0 (native subpage ring sub 27, trip/energy telemetry sub 28, charging monitor) */
#define CP_FRAME_TYPE       0x00000072U
#define CP_UDP_MAGIC        0x33565043U /* "CPV3" LE */
#define CP_UDP_FLAG_KEY     0x01U
#define CP_UDP_FLAG_CRC32   0x04U
#define CP_FRT_EAGAIN       (-11)       /* Verified in app_cluster.bin @ 0x200b5118 (mvn r8, #0xa) */

#define CP_DEF_IP           0x6302A8C0U /* 192.168.2.99 in LE memory bytes */
#define CP_DEF_TCP_PORT     10004U
#define CP_DEF_UDP_PORT     10005U

#define CP_INIT_DELAY_MS    1500U
#define CP_RCV_TMO_MS       200U        /* Fast 200ms poll for prompt ACK/NACK & theme flush; heartbeat every 15 ticks (3s) */
#define CP_HB_IDLE_TICKS    15U
#define CP_SND_TMO_MS       3000U
#define CP_BACKOFF_MIN      500U
#define CP_BACKOFF_MAX      4000U

#define CP_MAX_WIDGETS      31U
#define CP_CTRL_Q_SIZE      16384U      /* Must be power of 2 */
#define CP_LEG_Q_SIZE       4096U       /* Must be power of 2 */
#define CP_TCP_RX_SIZE      24576U      /* 24 KB: covers control + batch + 16 KB album art */
#define CP_VID_SLOT_SIZE    65536U      /* 64 KB compressed JPEG / Tile-RLE frame (lazy alloc!) */
#define CP_ALBUM_MAX_BYTES  16384U      /* 16 KB max JPEG for 96x96 album cover */
#define CP_WP_MAX_BYTES     131072U     /* 128 KB max compressed JPEG for live wallpaper (sub 26, lazy alloc!) */
#define CP_ALBUM_W          96U
#define CP_ALBUM_H          96U
#define CP_MAX_RAW_W        1280U
#define CP_MAX_RAW_H        480U
#define CP_STRM_BM_W        640U        /* Exact 1.818 aspect (matches 2325x1280 head unit) & 20x11 32px tiles */
#define CP_STRM_BM_H        352U
#define CP_PIP_X            368         /* Golden borderless center PiP: 544x300 (1.813:1), 0 overlap */
#define CP_PIP_Y            108
#define CP_PIP_W            544
#define CP_PIP_H            300

#define CP_BITMAP_FMT_RGBA8888 1U       /* Matches OEM nvgUpdateImage hardcoded VG_sABGR_8888 (193) */
#define CP_STREAM_FMT_RAW   5U
#define CP_STREAM_FMT_TILE  6U
#define CP_STREAM_FMT_JPEG  7U

/* =====================================================================
 * Verified OEM Firmware Function Bindings (AMT630HV100 / app_cluster.bin)
 * ===================================================================== */
#ifdef HOST_TEST
/* Provided by host test harness */
extern void *host_find_widget(const char *name);
extern void  host_widget_set_text(void *w, const char *utf8);
extern void  host_widget_set_visible(void *w, int vis);
extern void  host_widget_set_opacity(void *w, uint8_t opacity);
extern void  host_widget_set_style(void *w, const char *key, const char *val);
extern void  host_image_set(void *w, const char *name);
extern void  host_widget_invalidate(void *w);
extern void *host_bitmap_create_ex(uint32_t w, uint32_t h, uint32_t line_len, uint32_t fmt);
extern uint8_t *host_bitmap_lock_write(void *bm);
extern void  host_bitmap_unlock(void *bm);
extern void *host_image_mgr_get(void);
extern void  host_image_mgr_add(void *m, const char *name, void *bm);
extern void  host_bitmap_mark_dirty(void *bm, const char *name);
extern uint32_t host_read_oem_theme(void);
extern int      host_subpage_render(void *prev, const void *cur, void *win);
extern uint32_t host_tick_ms(void);
extern void    *host_find_child(void *win, const char *name);
extern void *host_malloc(uint32_t sz);
extern void  host_free(void *p);
#define BARRIER() __atomic_thread_fence(__ATOMIC_SEQ_CST)
static inline uint32_t cp_load_acq(const volatile uint32_t *p) {
    return __atomic_load_n((const uint32_t *)p, __ATOMIC_ACQUIRE);
}
static inline void cp_store_rel(volatile uint32_t *p, uint32_t v) {
    __atomic_store_n((uint32_t *)p, v, __ATOMIC_RELEASE);
}
static inline uint8_t *cp_bm_lock_write(void *bm) {
    return host_bitmap_lock_write(bm);
}
static inline void cp_bm_unlock(void *bm) {
    host_bitmap_unlock(bm);
}
static inline uint32_t cp_get_tick_ms(void) {
    return host_tick_ms();
}
static inline int cp_stock_fota_active(void) { return 0; }
static inline int cp_ui_root_is_top(const void *root_win) { (void)root_win; return 1; }
#else

typedef void *(*fn_look_a_t)(void);
typedef void *(*fn_look_b_t)(void *a);
typedef void *(*fn_widget_find_t)(void *win, const char *name, int recursive);
typedef int   (*fn_w_settext_t)(void *w, const char *utf8);
typedef int   (*fn_w_setvis_t)(void *w, int vis);
typedef int   (*fn_w_setopac_t)(void *w, uint8_t opacity);
typedef int   (*fn_w_setstyle_t)(void *w, const char *key, const char *val);
typedef int   (*fn_img_set_t)(void *w, const char *name);
typedef int   (*fn_w_inval_t)(void *w);
typedef int   (*fn_subpage_render_t)(void *prev, const void *cur, void *win);
typedef uint32_t (*fn_tick_get_t)(void);
typedef void *(*fn_bm_create_t)(uint32_t w, uint32_t h, uint32_t line_len, uint32_t fmt);
typedef uint8_t *(*fn_bm_lock_w_t)(void *bm);
typedef int   (*fn_bm_unlock_t)(void *bm);
typedef void *(*fn_mgr_get_t)(void);
typedef int   (*fn_mgr_add_t)(void *mgr, const char *name, void *bm);
typedef void *(*fn_darray_find_t)(void *darray, void *ctx);

typedef int   (*fn_xtask_create_t)(void (*fn)(void *), const char *name, uint32_t depth,
                                   void *param, uint32_t prio, void **handle);
typedef void  (*fn_vtask_delay_t)(uint32_t ticks);
typedef void *(*fn_pvmalloc_t)(uint32_t sz);
typedef void  (*fn_pvfree_t)(void *p);
typedef void *(*fn_memcpy_t)(void *dst, const void *src, uint32_t n);

typedef void *(*fn_frt_socket_t)(int domain, int type, int proto);
typedef int   (*fn_frt_bind_t)(void *sock, const void *addr, uint32_t addrlen);
typedef int   (*fn_frt_connect_t)(void *sock, const void *addr, uint32_t addrlen);
typedef int   (*fn_frt_recv_t)(void *sock, void *buf, uint32_t len, uint32_t flags);
typedef int   (*fn_frt_recvfrom_t)(void *sock, void *buf, uint32_t len, uint32_t flags,
                                   void *src_addr, uint32_t *addrlen);
typedef int   (*fn_frt_send_t)(void *sock, const void *buf, uint32_t len, uint32_t flags);
typedef int   (*fn_frt_close_t)(void *sock);
typedef int   (*fn_frt_setsopt_t)(void *sock, int level, int opt, const void *val, uint32_t len);

#define OEM_LOOK_A      ((fn_look_a_t)0x2014cbf8U)
#define OEM_LOOK_B      ((fn_look_b_t)0x2014d1e8U)
#define OEM_WIDGET_FIND ((fn_widget_find_t)0x20150e50U)
#define OEM_W_SETTEXT   ((fn_w_settext_t)0x2014f32cU)
#define OEM_W_SETVIS    ((fn_w_setvis_t)0x2015108cU)
#define OEM_W_SETOPACITY ((fn_w_setopac_t)0x2015039cU) /* Verified in app.asm: widget_set_opacity(w, u8) */
#define OEM_W_SETSTYLE  ((fn_w_setstyle_t)0x20159cd4U)
#define OEM_IMG_SET     ((fn_img_set_t)0x201b429cU)
#define OEM_W_INVAL     ((fn_w_inval_t)0x20157358U)
#define OEM_SUBPAGE_RENDER ((fn_subpage_render_t)0x201907e8U) /* Verified @ 0x2019191c: bl 0x201907e8 */
#define OEM_TICK_GET    ((fn_tick_get_t)0x200526acU)          /* Verified xTaskGetTickCount (92 callers) */
#define OEM_BM_CREATE   ((fn_bm_create_t)0x200a48ccU)
#define OEM_BM_LOCK_W   ((fn_bm_lock_w_t)0x200a4b20U) /* Verified in app.asm: bitmap_lock_buffer_for_write */
#define OEM_BM_UNLOCK   ((fn_bm_unlock_t)0x200a4ba4U) /* Verified in app.asm: bitmap_unlock_buffer */
#define OEM_MGR_GET     ((fn_mgr_get_t)0x200aa0e8U)
#define OEM_MGR_ADD     ((fn_mgr_add_t)0x200aa2ccU)
#define OEM_DARRAY_FIND ((fn_darray_find_t)0x20113f48U)
#define CP_CMP_BY_BUF   0x200aa024U /* Verified @ 0x200aabb4 inside image_manager_update_specific */
/* Verified @ 0x2006f02c & 0x201898e0 & 0x2019ca60: 112B live MCU struct @ 0x2207df78, day/night @ +0x68 */
#define OEM_MCU_CUR_ADDR   0x2207df78U
#define OEM_DAY_NIGHT_ADDR 0x2207dfe0U

/* Stock FOTA/upgrade state globals in OEM app .bss (verified from stock 116 handler & USB worker).
 * While any of these is active the OEM installer owns the GUI thread / flash; our engine stays
 * completely passive so it can never interfere with the upgrade page / burn / reboot handshake. */
#define OEM_UPG_STATE_ADDR   0x220800f3U  /* u8: 0=idle, 1=start, 2=ok, 3=fail (set by 116 / USB upgrade) */
#define OEM_UPG_WIN_PTR      0x2207ec5cU  /* u32: upgrade page window (non-zero while shown) */
static inline uint32_t cp_get_tick_ms(void) {
    return OEM_TICK_GET();
}

#define OEM_XTASKCREATE ((fn_xtask_create_t)0x20051d98U)
#define OEM_VTASKDELAY  ((fn_vtask_delay_t)0x200521b8U)
#define OEM_PVMALLOC    ((fn_pvmalloc_t)0x200516c0U)
#define OEM_PVFREE      ((fn_pvfree_t)0x20051898U)
#define OEM_MEMCPY      ((fn_memcpy_t)0x2004d0a0U)

/* Non-zero while the stock firmware's FOTA installer (USB or TCP 116) is running. */
static inline int cp_stock_fota_active(void) {
    if (*(const volatile uint8_t *)OEM_UPG_STATE_ADDR != 0U) return 1;
    if (*(const volatile uint32_t *)OEM_UPG_WIN_PTR != 0U) return 1;
    return 0;
}

/* True only while our cached driving-page root window is the current top window.
 * Prevents touching cached sp_w[] pointers when another window (e.g. upgrade page)
 * is on top, where the AWTK window manager may have closed the driving page. */
static inline int cp_ui_root_is_top(const void *root_win) {
    if (!root_win) return 0;
    return OEM_LOOK_B(OEM_LOOK_A()) == root_win;
}

#define OEM_FRT_SOCKET   ((fn_frt_socket_t)0x200b4b84U)
#define OEM_FRT_BIND     ((fn_frt_bind_t)0x200b52a0U)
#define OEM_FRT_CONNECT  ((fn_frt_connect_t)0x200b5e28U)
#define OEM_FRT_RECV     ((fn_frt_recv_t)0x200b60acU)
#define OEM_FRT_RECVFROM ((fn_frt_recvfrom_t)0x200b4f4cU)
#define OEM_FRT_SEND     ((fn_frt_send_t)0x200b63b8U)
#define OEM_FRT_CLOSE    ((fn_frt_close_t)0x200b548cU)
#define OEM_FRT_SETSOPT  ((fn_frt_setsopt_t)0x200b5690U)

#define BARRIER() __asm__ volatile("dmb sy" ::: "memory")
static inline uint32_t cp_load_acq(const volatile uint32_t *p) {
    uint32_t v = *p;
    BARRIER();
    return v;
}
static inline void cp_store_rel(volatile uint32_t *p, uint32_t v) {
    BARRIER();
    *p = v;
}
/*
 * CRITICAL: [bm + 0x14] is a 20-byte graphic_buffer_t* struct (vt@0, data@4, data_head@8),
 * NOT a raw pixel pointer! Always acquire/release the 64B-aligned pixel buffer through OEM
 * bitmap_lock_buffer_for_write (0x200a4b20) / bitmap_unlock_buffer (0x200a4ba4).
 */
static inline uint8_t *cp_bm_lock_write(void *bm) {
    return bm ? OEM_BM_LOCK_W(bm) : (uint8_t *)0;
}
static inline void cp_bm_unlock(void *bm) {
    if (bm) OEM_BM_UNLOCK(bm);
}
#endif

/* =====================================================================
 * Minimal Freestanding Helpers (avoid implicit libgcc/libc calls)
 * ===================================================================== */
static void cp_memset(void *dst, uint8_t v, uint32_t n) {
    uint8_t *p = (uint8_t *)dst;
    while (n--) *p++ = v;
}

static void cp_memcpy(void *dst, const void *src, uint32_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    if ((((uintptr_t)d | (uintptr_t)s) & 3U) == 0U) {
        uint32_t *dw = (uint32_t *)d;
        const uint32_t *sw = (const uint32_t *)s;
        while (n >= 4U) { *dw++ = *sw++; n -= 4U; }
        d = (uint8_t *)dw;
        s = (const uint8_t *)sw;
    }
    while (n--) *d++ = *s++;
}

static void cp_memmove_fwd(void *dst, const void *src, uint32_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    while (n--) *d++ = *s++;
}

static int cp_streq(const char *a, const char *b) {
    while (*a && *a == *b) { a++; b++; }
    return (*a == *b);
}

static void cp_name_copy(char *dst, const char *src, uint32_t max_len) {
    uint32_t i = 0;
    while (i + 1U < max_len && src[i] != '\0') { dst[i] = src[i]; i++; }
    dst[i] = '\0';
}

static inline uint16_t rd_le16(const uint8_t *p) {
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static inline int16_t rd_le16s(const uint8_t *p) {
    return (int16_t)rd_le16(p);
}

static inline uint32_t rd_le32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static inline void wr_le32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)v;
    p[1] = (uint8_t)(v >> 8);
    p[2] = (uint8_t)(v >> 16);
    p[3] = (uint8_t)(v >> 24);
}

static uint32_t cp_crc32(const uint8_t *data, uint32_t len) {
    uint32_t crc = 0xFFFFFFFFU;
    for (uint32_t i = 0; i < len; i++) {
        crc ^= (uint32_t)data[i];
        for (int b = 0; b < 8; b++) {
            uint32_t mask = (uint32_t)(-(int32_t)(crc & 1U));
            crc = (crc >> 1) ^ (0xEDB88320U & mask);
        }
    }
    return ~crc;
}

/* Freestanding integer division & formatting (zero libgcc / __aeabi_* helpers!) */
static uint32_t cp_udiv32(uint32_t n, uint32_t d) {
    if (d == 0U) return 0U;
    uint32_t q = 0U, r = 0U;
    for (int i = 31; i >= 0; i--) {
        r = (r << 1) | ((n >> i) & 1U);
        if (r >= d) {
            r -= d;
            q |= (1U << i);
        }
    }
    return q;
}

static uint32_t cp_udiv64_32(uint64_t n, uint32_t d) {
    if (d == 0U) return 0U;
    uint64_t r = 0ULL;
    uint32_t q = 0U;
    for (int i = 63; i >= 0; i--) {
        r = (r << 1) | ((n >> i) & 1ULL);
        if (r >= (uint64_t)d) {
            r -= (uint64_t)d;
            if (i < 32) q |= (1U << i);
            else q = 0xFFFFFFFFU;
        }
    }
    return q;
}

static char *cp_put_str(char *p, const char *s) {
    while (*s) *p++ = *s++;
    return p;
}

static char *cp_put_u32(char *p, uint32_t v) {
    char tmp[12];
    int k = 0;
    if (v == 0U) {
        *p++ = '0';
        return p;
    }
    while (v > 0U && k < 12) {
        uint32_t q = cp_udiv32(v, 10U);
        tmp[k++] = (char)('0' + (v - q * 10U));
        v = q;
    }
    while (k > 0) *p++ = tmp[--k];
    return p;
}

static char *cp_put_u2(char *p, uint32_t v) {
    if (v >= 100U) return cp_put_u32(p, v);
    uint32_t tens = cp_udiv32(v, 10U);
    *p++ = (char)('0' + tens);
    *p++ = (char)('0' + (v - tens * 10U));
    return p;
}

static void cp_fmt_fixed1(char *dst, uint32_t v_x10, const char *suffix) {
    uint32_t ip = cp_udiv32(v_x10, 10U);
    uint32_t fp = v_x10 - ip * 10U;
    char *p = cp_put_u32(dst, ip);
    *p++ = '.';
    *p++ = (char)('0' + fp);
    p = cp_put_str(p, suffix);
    *p = '\0';
}

static void cp_fmt_fixed2(char *dst, uint32_t v_x100, const char *suffix) {
    uint32_t ip = cp_udiv32(v_x100, 100U);
    uint32_t fp = v_x100 - ip * 100U;
    char *p = cp_put_u32(dst, ip);
    *p++ = '.';
    p = cp_put_u2(p, fp);
    p = cp_put_str(p, suffix);
    *p = '\0';
}

static void cp_fmt_mmss(char *dst, uint32_t sec) {
    uint32_t m = cp_udiv32(sec, 60U);
    uint32_t s = sec - m * 60U;
    char *p = cp_put_u2(dst, m);
    *p++ = ':';
    p = cp_put_u2(p, s);
    *p = '\0';
}

/* =====================================================================
 * Native Subpage Ring Constants & Internal Widget Cache
 * ===================================================================== */
#define SP_FLAG_LYRIC       1U
#define SP_FLAG_TRIP        2U
#define SP_KIND_OEM1        0U
#define SP_KIND_OEM2        1U
#define SP_KIND_OEM3        2U
#define SP_KIND_LYRIC       3U
#define SP_KIND_TRIP        4U
#define SP_PROG_MAX_W       268
#define SP_W_COUNT          45U

enum {
    SPW_OEM1 = 0, SPW_OEM2 = 1, SPW_OEM3 = 2, SPW_CHRG = 3, SPW_ICON_EV = 4,
    SPW_DOTS = 5, SPW_DOT0 = 6,
    SPW_LYRIC = 11, SPW_ART = 12, SPW_ART_FRAME = 13, SPW_SONG_TITLE = 14, SPW_SONG_ARTIST = 15,
    SPW_LYR_PREV = 16, SPW_LYR_CUR = 17, SPW_LYR_NEXT = 18,
    SPW_PROG_BG = 19, SPW_PROG_FG = 20, SPW_TIME_L = 21, SPW_TIME_R = 22,
    SPW_TRIP = 23, SPW_TR_HDR = 24, SPW_TR_AVG_LBL = 25, SPW_TR_AVG_VAL = 26, SPW_TR_AVG_UNIT = 27,
    SPW_TR_KM_LBL = 28, SPW_TR_KM_VAL = 29, SPW_TR_TM_LBL = 30, SPW_TR_TM_VAL = 31,
    SPW_TR_NET_LBL = 32, SPW_TR_NET_VAL = 33, SPW_TR_REG_LBL = 34, SPW_TR_REG_VAL = 35,
    SPW_TR_SPD_LBL = 36, SPW_TR_SPD_VAL = 37, SPW_TR_PK_LBL = 38, SPW_TR_PK_VAL = 39,
    SPW_CHRG_BOX = 40, SPW_CHRG_KWH = 41, SPW_CHRG_META = 42,
    SPW_LYR_CUR_B = 43, SPW_SONG_TITLE_B = 44
};

static const char *const SP_WIDGET_NAMES[SP_W_COUNT] = {
    "subpage1", "subpage2", "subpage3EV", "subpageChrg", "SubpageICON_EV",
    "custom_sp_dots",
    "sp_dot_0", "sp_dot_1", "sp_dot_2", "sp_dot_3", "sp_dot_4",
    "custom_sp_lyric",
    "sp_album_art", "sp_album_frame", "sp_song_title", "sp_song_artist",
    "sp_lyric_prev", "sp_lyric_cur", "sp_lyric_next",
    "sp_lyric_prog_bg", "sp_lyric_prog_fg", "sp_lyric_time_l", "sp_lyric_time_r",
    "custom_sp_trip",
    "sp_trip_hdr", "sp_trip_avg_lbl", "sp_trip_avg_val", "sp_trip_avg_unit",
    "sp_tr_km_lbl", "sp_tr_km_val", "sp_tr_time_lbl", "sp_tr_time_val",
    "sp_tr_net_lbl", "sp_tr_net_val", "sp_tr_reg_lbl", "sp_tr_reg_val",
    "sp_tr_spd_lbl", "sp_tr_spd_val", "sp_tr_pk_lbl", "sp_tr_pk_val",
    "custom_sp_chrg", "sp_chrg_kwh", "sp_chrg_meta",
    "sp_lyric_cur_b", "sp_song_title_b"
};

/* =====================================================================
 * Widget Name Table (IDs 1..31; 1..24 100% compatible with v2.17)
 * ===================================================================== */
static const char *const CP_WIDGET_NAMES[CP_MAX_WIDGETS] = {
    "custom_date",       /* 1  */
    "custom_nav_turn",   /* 2  */
    "custom_nav_road",   /* 3  */
    "custom_nav_remain", /* 4  */
    "custom_nav_eta",    /* 5  */
    "custom_lyric_1",    /* 6  */
    "custom_lyric_2",    /* 7  */
    "custom_lyric_3",    /* 8  */
    "custom_nav_card",   /* 9  */
    "DrivingBg",         /* 10 */
    "custom_nav_icon",   /* 11 */
    "custom_lyric_box",  /* 12 */
    "custom_lyric_4",    /* 13 */
    "custom_lyric_5",    /* 14 */
    "custom_dyn_1",      /* 15 */
    "custom_dyn_2",      /* 16 */
    "custom_dyn_3",      /* 17 */
    "custom_dyn_4",      /* 18 */
    "custom_dyn_5",      /* 19 */
    "custom_dyn_6",      /* 20 */
    "custom_dyn_7",      /* 21 */
    "custom_dyn_8",      /* 22 */
    "custom_lyric_2b",   /* 23 */
    "custom_stream",     /* 24 */
    "custom_nav_bg",     /* 25 (v3.0 glassmorphic nav backdrop) */
    "custom_map_mask",   /* 26 (v3.0 feathered PiP map frame overlay) */
    "custom_pill_bg",    /* 27 (v3.0 glassmorphic top-right info pill) */
    "custom_album_art",  /* 28 (v3.1 live decoded RGB565 album cover bitmap) */
    "custom_album_frame",/* 29 (v3.1 rounded glass bezel over album art) */
    "custom_song_title", /* 30 (v3.1 live song title) */
    "custom_song_artist" /* 31 (v3.1 live artist name) */
};

/* =====================================================================
 * SPSC Ring Buffer (Single-Producer Single-Consumer, lock-free!)
 * Each message stored as: [u8 subtype][u8 rsv][u16 len][payload...][pad to 4B]
 * ===================================================================== */
typedef struct {
    volatile uint32_t head; /* Written only by producer */
    volatile uint32_t tail; /* Written only by consumer */
    uint32_t mask;
    uint8_t *buf;
} spsc_q_t;

static void spsc_init(spsc_q_t *q, uint8_t *buf, uint32_t size_pow2) {
    q->head = 0;
    q->tail = 0;
    q->mask = size_pow2 - 1U;
    q->buf = buf;
}

static inline uint32_t spsc_used(const spsc_q_t *q) {
    return cp_load_acq(&q->head) - cp_load_acq(&q->tail);
}

static inline uint32_t spsc_free(const spsc_q_t *q) {
    return (q->mask + 1U) - (cp_load_acq(&q->head) - cp_load_acq(&q->tail));
}

static void spsc_write_bytes(spsc_q_t *q, uint32_t pos, const uint8_t *src, uint32_t n) {
    uint32_t cap = q->mask + 1U;
    uint32_t idx = pos & q->mask;
    uint32_t first = cap - idx;
    if (first >= n) {
        cp_memcpy(q->buf + idx, src, n);
    } else {
        cp_memcpy(q->buf + idx, src, first);
        cp_memcpy(q->buf, src + first, n - first);
    }
}

static void spsc_read_bytes(spsc_q_t *q, uint32_t pos, uint8_t *dst, uint32_t n) {
    uint32_t cap = q->mask + 1U;
    uint32_t idx = pos & q->mask;
    uint32_t first = cap - idx;
    if (first >= n) {
        cp_memcpy(dst, q->buf + idx, n);
    } else {
        cp_memcpy(dst, q->buf + idx, first);
        cp_memcpy(dst + first, q->buf, n - first);
    }
}

static int spsc_push(spsc_q_t *q, uint8_t subtype, const uint8_t *payload, uint16_t len) {
    uint32_t rec_len = (4U + (uint32_t)len + 3U) & ~3U;
    uint32_t h = q->head;
    uint32_t t = cp_load_acq(&q->tail);
    if (rec_len > q->mask + 1U || ((q->mask + 1U) - (h - t)) < rec_len) return 0;
    uint8_t hdr[4];
    hdr[0] = subtype;
    hdr[1] = 0;
    hdr[2] = (uint8_t)(len & 0xFFU);
    hdr[3] = (uint8_t)(len >> 8);
    spsc_write_bytes(q, h, hdr, 4U);
    if (len > 0) spsc_write_bytes(q, h + 4U, payload, len);
    cp_store_rel(&q->head, h + rec_len);
    return 1;
}

static int spsc_pop(spsc_q_t *q, uint8_t *subtype, uint8_t *dst, uint16_t max_len, uint16_t *out_len) {
    uint32_t t = q->tail;
    uint32_t h = cp_load_acq(&q->head);
    uint32_t avail = h - t;
    if (avail < 4U) return 0;
    uint8_t hdr[4];
    spsc_read_bytes(q, t, hdr, 4U);
    uint16_t len = (uint16_t)((uint16_t)hdr[2] | ((uint16_t)hdr[3] << 8));
    uint32_t rec_len = (4U + (uint32_t)len + 3U) & ~3U;
    if (avail < rec_len) return 0;
    *subtype = hdr[0];
    uint16_t copy_n = len <= max_len ? len : max_len;
    if (copy_n > 0) spsc_read_bytes(q, t + 4U, dst, copy_n);
    *out_len = copy_n;
    cp_store_rel(&q->tail, t + rec_len);
    return 1;
}

/* =====================================================================
 * Lock-Free 2-Slot SPSC Compressed Video & Album Art Buffers
 * ===================================================================== */
typedef struct {
    uint8_t  fmt;
    uint8_t  flags;
    uint16_t frame_id;
    uint32_t len;
    uint8_t  data[CP_VID_SLOT_SIZE];
} cp_vid_slot_t;

typedef struct {
    uint32_t len;
    uint8_t  data[CP_ALBUM_MAX_BYTES];
} cp_album_slot_t;

typedef struct {
    /* Network config & sockets */
    void    *tcp_sock;
    volatile uint32_t rev_enabled;
    volatile uint32_t target_ip;
    volatile uint32_t target_port;
    uint32_t backoff_ms;
    uint32_t rx_pkt_cnt;
    uint32_t hb_cnt;
    uint32_t idle_ticks;

    /* Pending createWidget ACK from UI thread back to rev_task */
    volatile uint32_t ack_pending;
    uint8_t  ack_frame[24];
    uint8_t  hb_frame[24];

    /* Pending Video ACK/NACK (subtype 24) back to rev_task:
     * low 16 bits = frame_id, high 16 bits = status (0=OK, 1=UDP drop/CRC, 2=decode err) */
    volatile uint32_t vid_ack_pending;
    volatile uint32_t vid_ack_word;
    uint8_t  vid_ack_frame[24];

    /* Live OEM Day/Night state (subtype 25): 0=uninitialized, 1=night (Bg_1), 2=day (Bg_2) */
    volatile uint32_t oem_theme_val;
    volatile uint32_t oem_theme_pending;
    uint8_t  oem_theme_frame[24];

    /* SPSC queues (producer -> AWTK main thread) */
    spsc_q_t ctrl_q;
    spsc_q_t leg_q;
    uint8_t  ctrl_buf[CP_CTRL_Q_SIZE];
    uint8_t  leg_buf[CP_LEG_Q_SIZE];

    /* TCP receive scratch buffer */
    uint8_t *tcp_rx;
    uint32_t tcp_rx_cap;
    uint32_t tcp_rx_fill;

    /* Lock-free 2-slot SPSC video queue (ONLY cp_udp_task produces, ONLY cp_ui_tick consumes) */
    cp_vid_slot_t *vid_slot[2];
    volatile uint32_t vid_head;        /* Written only by cp_udp_task */
    volatile uint32_t vid_tail;        /* Written only by cp_ui_tick */

    /* Lock-free 2-slot SPSC album cover queue (ONLY cp_rev_task produces, ONLY cp_ui_tick consumes) */
    cp_album_slot_t *album_slot[2];
    volatile uint32_t album_head;      /* Written only by cp_rev_task */
    volatile uint32_t album_tail;      /* Written only by cp_ui_tick */
    void    *album_bm;

    /* Live uploaded wallpaper hot-push (subtype 26, lazy-allocated on demand, TCP 10004 SPSC handoff) */
    uint8_t *wp_rx_buf;                /* Owned by cp_rev_task while wp_cmd_pending == 0, by UI while != 0 */
    uint32_t wp_total_len;
    uint32_t wp_rx_got;
    uint32_t wp_crc32;
    uint16_t wp_req_w;
    uint16_t wp_req_h;
    uint16_t wp_cur_seq;
    uint8_t  wp_receiving;
    uint8_t  wp_active;
    volatile uint32_t wp_cmd_pending;  /* 0=idle, 1=commit JPEG in wp_rx_buf, 2=clear -> OEM Bg_1/Bg_2 */
    volatile uint32_t wp_clear_theme;  /* 1=Bg_1 night, 2=Bg_2 day */
    volatile uint32_t wp_ack_pending;
    volatile uint32_t wp_ack_word;     /* (seq << 16) | status */
    uint8_t  wp_ack_frame[24];
    uint32_t wp_rev_ack_pending;       /* Owned exclusively by cp_rev_task */
    uint32_t wp_rev_ack_word;
    void    *wp_bm;                    /* "WPLV" RGBA8888 bitmap (1280x480 or fallback 640x240) */
    uint16_t wp_bm_w;
    uint16_t wp_bm_h;

    /* UDP reassembly tracking (owned exclusively by udp_task) */
    uint8_t  udp_has_fid;
    uint8_t  udp_frame_done;
    uint8_t  udp_frame_fmt;
    uint8_t  udp_frame_flags;
    uint16_t udp_cur_fid;
    uint16_t udp_total_chunks;
    uint16_t udp_got_chunks;
    uint32_t udp_max_end;
    uint8_t  udp_chunk_mask[64];
    uint16_t udp_chunk_off[64];
    uint16_t udp_chunk_len[64];
    volatile uint32_t udp_reset_req;   /* Set by UI thread when stream_mode -> 0 */

    /* AWTK main-thread-only state */
    void    *last_root_win;
    void    *wcache[CP_MAX_WIDGETS];
    void    *sp_root_win;
    void    *sp_w[SP_W_COUNT];
    uint32_t dyn_alloc_mask;
    char     dyn_names[8][24];
    void    *stream_bm_pip;            /* Single shared 640x352 RGBA8888 GPU bitmap (901 KB) for PiP & Fullscreen */
    volatile uint32_t stream_mode;     /* 0=off, 1=PiP, 2=fullscreen */
    uint32_t last_ui_oem_theme;        /* UI-thread cached OEM theme (1=night, 2=day) */

    /* Native subpage ring (Hook #4 @ 0x2019191c, AWTK main thread only) */
    uint8_t  sp_flags;                 /* bit0=native lyric page, bit1=native trip/energy page */
    uint8_t  sp_hide_global_lyric;     /* 1=suppress center lyric overlay when native lyric enabled */
    uint8_t  sp_inited;
    uint8_t  sp_last_mcu_idx;
    uint8_t  sp_virt_pos;              /* 0..N-1 */
    uint8_t  sp_last_chrg;
    uint8_t  sp_last_theme;
    uint8_t  sp_force_refresh;
    uint8_t  sp_last_tx_sig_valid;
    uint32_t sp_last_tx_word;
    volatile uint32_t sp_state_pending;
    volatile uint32_t sp_state_word;
    uint8_t  sp_state_frame[24];
    const void *mcu_cur_ptr;           /* Live 112B MCU struct captured from Hook #4 */

    /* Native trip/energy/charging accumulator (pure integer, AWTK main thread only) */
    uint8_t  tr_inited;
    uint8_t  tr_in_chrg;
    uint8_t  tr_soc_pct;
    uint8_t  tr_chrg_flag;
    uint32_t tr_last_tick;
    uint32_t tr_last_ui_tick;
    uint32_t tr_last_tx_tick;
    uint32_t tr_trip_base_d10;
    uint32_t tr_trip_d10;
    uint32_t tr_drive_ms;
    uint32_t tr_max_spd;
    uint32_t tr_max_pwr_w;
    int32_t  tr_prev_pwr_w;
    uint32_t tr_spd_kmh;
    uint32_t tr_range_km;
    uint32_t tr_volt_v;
    int32_t  tr_curr_a;
    int32_t  tr_motor_rpm;
    uint32_t tr_chrg_min;
    uint64_t tr_dis_mws;               /* Positive discharge energy in milliwatt-seconds */
    uint64_t tr_reg_mws;               /* Regen energy in milliwatt-seconds */
    uint64_t tr_chrg_mws;              /* Current charging session energy in mWs */
    uint64_t tr_spd_ms;                /* Moving speed * ms integral for average speed */
    uint32_t tr_move_ms;               /* Time with speed > 0 */
    volatile uint32_t trip_tx_pending;
    uint16_t tr_raw_pwr;
    uint16_t tr_raw_curr;
    uint8_t  trip_tx_frame[60];

    jdec_ctx_t jdec;
    uint8_t  ui_scratch[512];
    uint8_t  ui_msg_buf[2048];
    uint8_t  udp_pkt_buf[1504];
} cp_state_t;

/* Single 4-byte global pointer in .data (initialized to 0 in flash image) */
static cp_state_t *volatile g_cp = (cp_state_t *)0;

/* =====================================================================
 * Frame Builder Helper (24-byte control/heartbeat/ack frames)
 * ===================================================================== */
static void cp_mkframe24(uint8_t *buf, uint32_t subtype, uint32_t payload_word) {
    buf[0] = 0xFF; buf[1] = 0x5A; buf[2] = 0xFF; buf[3] = 0xA5;
    wr_le32(buf + 4, CP_FRAME_TYPE);
    wr_le32(buf + 8, subtype);
    wr_le32(buf + 12, 4U);
    wr_le32(buf + 16, payload_word);
    buf[20] = 0xFF; buf[21] = 0xA5; buf[22] = 0xFF; buf[23] = 0x5A;
}

/* =====================================================================
 * AWTK Main-Thread Helpers (ONLY called inside cp_ui_tick!)
 * ===================================================================== */
static void *ui_find_widget(cp_state_t *st, uint8_t id) {
    if (id < 1U || id > CP_MAX_WIDGETS) return (void *)0;
#ifdef HOST_TEST
    if (!st->wcache[id - 1U]) {
        st->wcache[id - 1U] = host_find_widget(CP_WIDGET_NAMES[id - 1U]);
    }
    return st->wcache[id - 1U];
#else
    void *a = OEM_LOOK_A();
    void *win = OEM_LOOK_B(a);
    if (!win) return (void *)0;
    if (win != st->last_root_win) {
        st->last_root_win = win;
        for (uint32_t i = 0; i < CP_MAX_WIDGETS; i++) st->wcache[i] = (void *)0;
    }
    void *w = st->wcache[id - 1U];
    if (!w) {
        w = OEM_WIDGET_FIND(win, CP_WIDGET_NAMES[id - 1U], 1);
        st->wcache[id - 1U] = w;
    }
    return w;
#endif
}

static inline void ui_set_text(void *w, const char *s) {
#ifdef HOST_TEST
    host_widget_set_text(w, s);
#else
    OEM_W_SETTEXT(w, s);
#endif
}

static inline void ui_set_vis(void *w, int v) {
#ifdef HOST_TEST
    host_widget_set_visible(w, v);
#else
    OEM_W_SETVIS(w, v);
#endif
}

static inline void ui_set_opacity(void *w, uint8_t v) {
#ifdef HOST_TEST
    host_widget_set_opacity(w, v);
#else
    OEM_W_SETOPACITY(w, v);
#endif
}

static inline uint32_t ui_read_oem_theme(void) {
#ifdef HOST_TEST
    return host_read_oem_theme();
#else
    uint8_t t = (*(const volatile uint8_t *)OEM_DAY_NIGHT_ADDR) & 0x3FU;
    return (t == 1U) ? 1U : 2U; /* 1=Night (Bg_1 / white text), 2=Day (Bg_2 / black text) */
#endif
}

static inline void ui_set_style(void *w, const char *k, const char *v) {
#ifdef HOST_TEST
    host_widget_set_style(w, k, v);
#else
    OEM_W_SETSTYLE(w, k, v);
#endif
}

static inline void ui_set_img(void *w, const char *name) {
#ifdef HOST_TEST
    host_image_set(w, name);
#else
    OEM_IMG_SET(w, name);
#endif
}

static inline void ui_inval(void *w) {
#ifdef HOST_TEST
    host_widget_invalidate(w);
#else
    OEM_W_INVAL(w);
#endif
}

static void ui_apply_geom(void *w, const uint8_t *p8) {
    /* Invalidate old rect BEFORE moving/resizing to prevent ghosting */
    ui_inval(w);
    int32_t *fields = (int32_t *)w; /* Verified: x@0, y@4, w@8, h@12 */
    int32_t x = rd_le16s(p8);
    int32_t y = rd_le16s(p8 + 2);
    int32_t ww = rd_le16s(p8 + 4);
    int32_t hh = rd_le16s(p8 + 6);
    if (x != -1) {
        if (x > 2000) x = 2000;
        if (x < -2000) x = -2000;
        fields[0] = x;
    }
    if (y != -1) {
        if (y > 2000) y = 2000;
        if (y < -2000) y = -2000;
        fields[1] = y;
    }
    if (ww > 0) {
        if (ww > (int32_t)CP_MAX_RAW_W) ww = (int32_t)CP_MAX_RAW_W;
        fields[2] = ww;
    }
    if (hh > 0) {
        if (hh > (int32_t)CP_MAX_RAW_H) hh = (int32_t)CP_MAX_RAW_H;
        fields[3] = hh;
    }
}

static inline uint32_t cp_rgb565_to_rgba8888(uint16_t p) {
    uint32_t r = (uint32_t)((p >> 11) & 0x1FU);
    uint32_t g = (uint32_t)((p >> 5) & 0x3FU);
    uint32_t b = (uint32_t)(p & 0x1FU);
    r = (r << 3) | (r >> 2);
    g = (g << 2) | (g >> 4);
    b = (b << 3) | (b >> 2);
    return 0xFF000000U | (b << 16) | (g << 8) | r;
}

/* =====================================================================
 * Tile-Delta RLE-16 RGB565 Decoder (fmt = 6) -> RGBA8888 GPU bitmap
 * Header: [u16 frame_w][u16 frame_h][u16 tile_count]
 * Tile:   [u16 tx][u16 ty][u16 tw][u16 th][u16 payload_bytes][rle16 stream...]
 * RLE-16 stream tokens:
 *   byte tag:
 *     bit7 == 1 -> run of (tag & 0x7F) + 1 identical RGB565 pixels (followed by 2B pixel)
 *     bit7 == 0 -> literal run of (tag + 1) RGB565 pixels (followed by 2*(tag+1) bytes)
 * Sub-millisecond on ARMv7; lossless crisp map text & incremental dirty tiles!
 * ===================================================================== */
static int cp_decode_tile_rle16(const uint8_t *src, uint32_t len,
                                uint32_t *dst, uint32_t dst_w, uint32_t dst_h) {
    if (len < 6U) return -1;
    uint32_t tile_cnt = rd_le16(src + 4);
    uint32_t pos = 6U;
    for (uint32_t t = 0; t < tile_cnt; t++) {
        if (pos + 10U > len) return -2;
        uint32_t tx = rd_le16(src + pos);
        uint32_t ty = rd_le16(src + pos + 2);
        uint32_t tw = rd_le16(src + pos + 4);
        uint32_t th = rd_le16(src + pos + 6);
        uint32_t plen = rd_le16(src + pos + 8);
        pos += 10U;
        if (pos + plen > len) return -3;
        if (tw == 0 || th == 0 || tx >= dst_w || ty >= dst_h) {
            pos += plen;
            continue;
        }
        const uint8_t *p = src + pos;
        const uint8_t *end = p + plen;
        uint32_t total_px = tw * th;
        uint32_t written = 0;
        uint32_t lx = 0, ly = 0;
        while (p < end && written < total_px) {
            uint8_t tag = *p++;
            if (tag & 0x80U) {
                uint32_t run = (uint32_t)(tag & 0x7FU) + 1U;
                if (p + 2U > end) break;
                uint32_t pix = cp_rgb565_to_rgba8888(rd_le16(p));
                p += 2U;
                while (run-- && written < total_px) {
                    if (tx + lx < dst_w && ty + ly < dst_h) {
                        dst[(ty + ly) * dst_w + (tx + lx)] = pix;
                    }
                    if (++lx == tw) { lx = 0; ly++; }
                    written++;
                }
            } else {
                uint32_t lit = (uint32_t)tag + 1U;
                if (p + lit * 2U > end) break;
                while (lit-- && written < total_px) {
                    uint32_t pix = cp_rgb565_to_rgba8888(rd_le16(p));
                    p += 2U;
                    if (tx + lx < dst_w && ty + ly < dst_h) {
                        dst[(ty + ly) * dst_w + (tx + lx)] = pix;
                    }
                    if (++lx == tw) { lx = 0; ly++; }
                    written++;
                }
            }
        }
        pos += plen;
    }
    return 0;
}

/*
 * CRITICAL Vivante OpenVG GPU texture refresh fix (verified in app.asm @ 0x2008379c & 0x2007d248):
 *  - OEM nvgUpdateImage (0x2007d248) HARDCODES vg_fmt = 193 (VG_sABGR_8888, 4 BPP) at 0x2007d28c!
 *  - Passing an RGB565 (2 BPP) bitmap with BITMAP_FLAG_CHANGED (0x08) causes vgImageSubData to
 *    read 2x past the allocated heap buffer and hang Vivante GPU / FreeRTOS!
 *  - Therefore ALBM and STRM bitmaps MUST be created with CP_BITMAP_FMT_RGBA8888 (fmt=1, line_length=w*4),
 *    which maps to VG_sABGR_8888 (193) on BOTH initial creation (0x200837fc) and dirty upload (0x2007d28c).
 *  - Also saves & restores mgr->compare (+0x10) so OEM image_manager lookups are never corrupted.
 */
static void ui_mark_bitmap_dirty(void *bm, const char *name) {
    if (!bm) return;
#ifdef HOST_TEST
    host_bitmap_mark_dirty(bm, name);
#else
    void *mgr = OEM_MGR_GET();
    if (!mgr) return;
    uint8_t key[96];
    cp_memset(key, 0, sizeof(key));
    *(void **)(key + 0x14) = *(void **)((uint8_t *)bm + 0x14);
    uint32_t saved_cmp = *(uint32_t *)((uint8_t *)mgr + 0x10);
    *(uint32_t *)((uint8_t *)mgr + 0x10) = CP_CMP_BY_BUF;
    void *entry = OEM_DARRAY_FIND(mgr, key);
    *(uint32_t *)((uint8_t *)mgr + 0x10) = saved_cmp;
    if (entry) {
        *(uint16_t *)((uint8_t *)entry + 12) |= 8U; /* BITMAP_FLAG_CHANGED */
    } else if (name) {
        /* If image_manager ever evicted our entry, re-register our persistent bitmap cleanly */
        *(uint8_t *)((uint8_t *)bm + 0x2c) = 0U; /* should_free_data = 0 */
        OEM_MGR_ADD(mgr, name, bm);
    }
    *(uint16_t *)((uint8_t *)bm + 12) |= 8U;
#endif
}

static void *ui_ensure_stream_bitmap(cp_state_t *st, uint32_t *out_w, uint32_t *out_h) {
    /* Single shared 640x352 RGBA8888 GPU texture (901 KB, exact 1.818 aspect & VG_sABGR_8888!)
     * for BOTH PiP and Fullscreen. AWTK GPU draw_type="scale" scales it smoothly with zero extra heap.
     * Note: graphic_buffer_default_create (0x20113754) already zeros the aligned pixel buffer on creation! */
    if (!st->stream_bm_pip) {
#ifdef HOST_TEST
        void *bm = host_bitmap_create_ex(CP_STRM_BM_W, CP_STRM_BM_H, CP_STRM_BM_W * 4U, CP_BITMAP_FMT_RGBA8888);
        void *mgr = host_image_mgr_get();
        if (bm && mgr) host_image_mgr_add(mgr, "STRM", bm);
#else
        void *bm = OEM_BM_CREATE(CP_STRM_BM_W, CP_STRM_BM_H, CP_STRM_BM_W * 4U, CP_BITMAP_FMT_RGBA8888);
        if (bm) {
            /* Mark should_free_data=0 so image_manager eviction can never double-free our persistent buffer */
            *(uint8_t *)((uint8_t *)bm + 0x2c) = 0U;
            void *mgr = OEM_MGR_GET();
            if (mgr) OEM_MGR_ADD(mgr, "STRM", bm);
        }
#endif
        if (bm) {
            st->stream_bm_pip = bm;
        }
    }
    if (out_w) *out_w = CP_STRM_BM_W;
    if (out_h) *out_h = CP_STRM_BM_H;
    return st->stream_bm_pip;
}

static inline void cp_signal_vid_ack(cp_state_t *st, uint16_t fid, uint16_t status) {
    uint32_t w = (uint32_t)fid | ((uint32_t)status << 16);
    cp_store_rel(&st->vid_ack_word, w);
    cp_store_rel(&st->vid_ack_pending, 1U);
}

static void ui_process_video(cp_state_t *st, uint8_t fmt, uint16_t fid, const uint8_t *payload, uint32_t len) {
    if (len < 4U) return;
    uint32_t bw = 0, bh = 0;
    void *bm = ui_ensure_stream_bitmap(st, &bw, &bh);
    if (!bm) return;

    uint8_t *pixels = cp_bm_lock_write(bm);
    if (!pixels) return;

    int ok = -1;
    if (fmt == CP_STREAM_FMT_RAW) {
        uint32_t npx = (len - 4U) >> 1;
        uint32_t max_px = bw * bh;
        if (npx > max_px) npx = max_px;
        uint32_t *dst32 = (uint32_t *)pixels;
        const uint8_t *src = payload + 4U;
        for (uint32_t i = 0; i < npx; i++) {
            dst32[i] = cp_rgb565_to_rgba8888(rd_le16(src + (i << 1)));
        }
        ok = 0;
    } else if (fmt == CP_STREAM_FMT_TILE) {
        ok = cp_decode_tile_rle16(payload, len, (uint32_t *)pixels, bw, bh);
    } else if (fmt == CP_STREAM_FMT_JPEG) {
        ok = jdec_decode_rgba8888(&st->jdec, payload + 4U, len - 4U,
                                  (uint32_t *)pixels, bw, bh);
    }
    cp_bm_unlock(bm);

    if (ok == 0) {
        ui_mark_bitmap_dirty(bm, "STRM");
        void *sw = ui_find_widget(st, 24U);
        if (sw) {
            ui_set_img(sw, "STRM");
            ui_inval(sw);
        }
        if (fid != 0U) cp_signal_vid_ack(st, fid, 0U);
    } else if (fid != 0U) {
        cp_signal_vid_ack(st, fid, 2U); /* Decode error -> request clean keyframe */
    }
}

/* =====================================================================
 * Native Subpage Ring + Trip/Energy/Charging Helpers (AWTK Main Thread)
 * ===================================================================== */
static void *cp_sp_find(cp_state_t *st, void *win, uint32_t idx) {
    if (idx >= SP_W_COUNT) return (void *)0;
#ifdef HOST_TEST
    if (win != st->sp_root_win) {
        st->sp_root_win = win;
        for (uint32_t i = 0; i < SP_W_COUNT; i++) st->sp_w[i] = (void *)0;
    }
    if (!st->sp_w[idx]) {
        st->sp_w[idx] = host_find_child(win, SP_WIDGET_NAMES[idx]);
    }
    return st->sp_w[idx];
#else
    if (!win) {
        void *a = OEM_LOOK_A();
        win = OEM_LOOK_B(a);
    }
    if (!win) return (void *)0;
    if (win != st->sp_root_win) {
        st->sp_root_win = win;
        for (uint32_t i = 0; i < SP_W_COUNT; i++) st->sp_w[i] = (void *)0;
    }
    if (!st->sp_w[idx]) {
        st->sp_w[idx] = OEM_WIDGET_FIND(win, SP_WIDGET_NAMES[idx], 1);
    }
    return st->sp_w[idx];
#endif
}

static uint32_t cp_sp_total_pages(uint8_t flags) {
    uint32_t n = 3U;
    if (flags & SP_FLAG_LYRIC) n++;
    if (flags & SP_FLAG_TRIP) n++;
    return n;
}

static uint32_t cp_sp_kind_at(uint8_t flags, uint32_t pos) {
    if (pos < 3U) return pos;
    uint32_t cur = 3U;
    if (flags & SP_FLAG_LYRIC) {
        if (pos == cur) return SP_KIND_LYRIC;
        cur++;
    }
    if (flags & SP_FLAG_TRIP) {
        if (pos == cur) return SP_KIND_TRIP;
    }
    return SP_KIND_OEM1;
}

static void cp_sp_set_vis(cp_state_t *st, void *win, uint32_t idx, int vis) {
    void *w = cp_sp_find(st, win, idx);
    if (w) {
        ui_set_vis(w, vis);
        ui_inval(w);
    }
}

static void cp_sp_set_text(cp_state_t *st, void *win, uint32_t idx, const char *txt) {
    void *w = cp_sp_find(st, win, idx);
    if (w) {
        ui_set_text(w, txt);
        ui_inval(w);
    }
}

static void cp_sp_set_color(cp_state_t *st, void *win, uint32_t idx, const char *color) {
    void *w = cp_sp_find(st, win, idx);
    if (w) {
        ui_set_style(w, "text_color", color);
        ui_inval(w);
    }
}

static void cp_sp_apply_theme(cp_state_t *st, void *win, uint32_t theme) {
    int night = (theme == 1U);
    const char *fg = night ? "#FFFFFF" : "#000000";
    const char *mut = night ? "#C8DAF0" : "#2E4058";
    const char *acc = night ? "#7FE0FF" : "#0066CC";
    const char *reg = night ? "#6BFFB8" : "#008A52";

    void *fr = cp_sp_find(st, win, SPW_ART_FRAME);
    if (fr) { ui_set_img(fr, night ? "AlbumFrame_Night" : "AlbumFrame_Day"); ui_inval(fr); }
    cp_sp_set_color(st, win, SPW_SONG_TITLE, fg);
    cp_sp_set_color(st, win, SPW_SONG_TITLE_B, fg);
    cp_sp_set_color(st, win, SPW_SONG_ARTIST, mut);
    cp_sp_set_color(st, win, SPW_LYR_PREV, mut);
    cp_sp_set_color(st, win, SPW_LYR_CUR, fg);
    cp_sp_set_color(st, win, SPW_LYR_CUR_B, fg);
    cp_sp_set_color(st, win, SPW_LYR_NEXT, mut);
    cp_sp_set_color(st, win, SPW_TIME_L, mut);
    cp_sp_set_color(st, win, SPW_TIME_R, mut);
    void *pbg = cp_sp_find(st, win, SPW_PROG_BG);
    if (pbg) { ui_set_style(pbg, "bg_color", night ? "#2A3E57" : "#C9D4E2"); ui_inval(pbg); }
    void *pfg = cp_sp_find(st, win, SPW_PROG_FG);
    if (pfg) { ui_set_style(pfg, "bg_color", acc); ui_inval(pfg); }

    cp_sp_set_color(st, win, SPW_TR_HDR, fg);
    cp_sp_set_color(st, win, SPW_TR_AVG_LBL, mut);
    cp_sp_set_color(st, win, SPW_TR_AVG_VAL, acc);
    cp_sp_set_color(st, win, SPW_TR_AVG_UNIT, mut);
    cp_sp_set_color(st, win, SPW_TR_KM_LBL, mut);
    cp_sp_set_color(st, win, SPW_TR_KM_VAL, fg);
    cp_sp_set_color(st, win, SPW_TR_TM_LBL, mut);
    cp_sp_set_color(st, win, SPW_TR_TM_VAL, fg);
    cp_sp_set_color(st, win, SPW_TR_NET_LBL, mut);
    cp_sp_set_color(st, win, SPW_TR_NET_VAL, fg);
    cp_sp_set_color(st, win, SPW_TR_REG_LBL, mut);
    cp_sp_set_color(st, win, SPW_TR_REG_VAL, reg);
    cp_sp_set_color(st, win, SPW_TR_SPD_LBL, mut);
    cp_sp_set_color(st, win, SPW_TR_SPD_VAL, fg);
    cp_sp_set_color(st, win, SPW_TR_PK_LBL, mut);
    cp_sp_set_color(st, win, SPW_TR_PK_VAL, fg);

    cp_sp_set_color(st, win, SPW_CHRG_KWH, reg);
    cp_sp_set_color(st, win, SPW_CHRG_META, mut);
}

static void cp_sp_update_dots(cp_state_t *st, void *win, uint32_t virt_pos, uint32_t total, uint32_t theme) {
    int night = (theme == 1U);
    const char *act_c = night ? "#FFFFFF" : "#080D11";
    const char *ina_c = night ? "#566C87" : "#9AA7B8";
    /* Center inside custom_sp_dots (x=152, w=80 -> center=40, matching OEM SubpageICON_EV @ x=167..217) */
    int32_t total_w = (int32_t)(total * 6U + 8U + (total > 0U ? (total - 1U) * 6U : 0U));
    int32_t cx = (80 - total_w) / 2;
    if (cx < 0) cx = 0;

    for (uint32_t i = 0; i < 5U; i++) {
        void *d = cp_sp_find(st, win, SPW_DOT0 + i);
        if (!d) continue;
        if (i < total) {
            int active = (i == virt_pos);
            int32_t dw = active ? 14 : 6;
            int32_t *f = (int32_t *)d;
            f[0] = cx; f[1] = 2; f[2] = dw; f[3] = 6;
            ui_set_style(d, "bg_color", active ? act_c : ina_c);
            ui_set_vis(d, 1);
            ui_inval(d);
            cx += dw + 6;
        } else {
            ui_set_vis(d, 0);
            ui_inval(d);
        }
    }
    cp_sp_set_vis(st, win, SPW_DOTS, 1);
}

static void cp_sp_emit_state(cp_state_t *st, uint32_t virt_pos, uint32_t total, uint32_t kind, uint32_t chrg) {
    uint32_t word = (virt_pos & 0xFFU) | ((total & 0xFFU) << 8)
                  | ((kind & 0xFFU) << 16) | ((chrg & 0xFFU) << 24);
    if (!st->sp_last_tx_sig_valid || word != st->sp_last_tx_word) {
        st->sp_last_tx_sig_valid = 1U;
        st->sp_last_tx_word = word;
        cp_store_rel(&st->sp_state_word, word);
        cp_store_rel(&st->sp_state_pending, 1U);
    }
}

static void cp_sp_apply_visibility(cp_state_t *st, void *win, uint32_t kind, uint32_t total,
                                   uint32_t theme, uint32_t chrg) {
    if (st->sp_last_theme != (uint8_t)theme) {
        st->sp_last_theme = (uint8_t)theme;
        cp_sp_apply_theme(st, win, theme);
    }
    if (chrg == 3U) {
        cp_sp_set_vis(st, win, SPW_DOTS, 0);
        cp_sp_set_vis(st, win, SPW_LYRIC, 0);
        cp_sp_set_vis(st, win, SPW_TRIP, 0);
        cp_sp_set_vis(st, win, SPW_CHRG_BOX, 1);
        cp_sp_emit_state(st, st->sp_virt_pos, total, kind, chrg);
        return;
    }
    cp_sp_set_vis(st, win, SPW_CHRG_BOX, 0);
    if (st->sp_flags == 0U || total <= 3U) {
        cp_sp_set_vis(st, win, SPW_DOTS, 0);
        cp_sp_set_vis(st, win, SPW_LYRIC, 0);
        cp_sp_set_vis(st, win, SPW_TRIP, 0);
        cp_sp_emit_state(st, st->sp_virt_pos, 3U, kind, chrg);
        return;
    }
    cp_sp_set_vis(st, win, SPW_ICON_EV, 0);
    cp_sp_set_vis(st, win, SPW_CHRG, 0);
    cp_sp_set_vis(st, win, SPW_OEM1, kind == SP_KIND_OEM1 ? 1 : 0);
    cp_sp_set_vis(st, win, SPW_OEM2, kind == SP_KIND_OEM2 ? 1 : 0);
    cp_sp_set_vis(st, win, SPW_OEM3, kind == SP_KIND_OEM3 ? 1 : 0);
    cp_sp_set_vis(st, win, SPW_LYRIC, kind == SP_KIND_LYRIC ? 1 : 0);
    cp_sp_set_vis(st, win, SPW_TRIP, kind == SP_KIND_TRIP ? 1 : 0);
    cp_sp_update_dots(st, win, st->sp_virt_pos, total, theme);
    if (kind == SP_KIND_LYRIC && st->sp_hide_global_lyric) {
        void *lb = ui_find_widget(st, 12U);
        if (lb) { ui_set_vis(lb, 0); ui_inval(lb); }
    }
    cp_sp_emit_state(st, st->sp_virt_pos, total, kind, chrg);
}

static void cp_trip_reset(cp_state_t *st, uint32_t cur_trip_raw_d10) {
    st->tr_trip_base_d10 = cur_trip_raw_d10;
    st->tr_trip_d10 = 0U;
    st->tr_drive_ms = 0U;
    st->tr_move_ms = 0U;
    st->tr_max_spd = 0U;
    st->tr_max_pwr_w = 0U;
    st->tr_dis_mws = 0ULL;
    st->tr_reg_mws = 0ULL;
    st->tr_spd_ms = 0ULL;
    st->tr_last_ui_tick = 0U;
    st->tr_last_tx_tick = 0U;
}

static void cp_trip_refresh_ui(cp_state_t *st, void *win) {
    char buf[48];
    uint64_t net_mws = (st->tr_dis_mws >= st->tr_reg_mws) ? (st->tr_dis_mws - st->tr_reg_mws) : 0ULL;
    uint32_t net_x100 = cp_udiv64_32(net_mws, 36000000U);
    uint32_t reg_x100 = cp_udiv64_32(st->tr_reg_mws, 36000000U);
    uint32_t chrg_x100 = cp_udiv64_32(st->tr_chrg_mws, 36000000U);
    uint32_t drive_sec = cp_udiv32(st->tr_drive_ms, 1000U);
    uint32_t avg_spd = (st->tr_move_ms >= 1000U) ? cp_udiv64_32(st->tr_spd_ms, st->tr_move_ms) : 0U;

    if (st->tr_chrg_flag == 3U) {
        char *p = cp_put_str(buf, "已充 ");
        cp_fmt_fixed2(p, chrg_x100, " kWh");
        cp_sp_set_text(st, win, SPW_CHRG_KWH, buf);
        p = cp_put_str(buf, "SOC ");
        p = cp_put_u32(p, st->tr_soc_pct);
        p = cp_put_str(p, "%");
        *p = '\0';
        cp_sp_set_text(st, win, SPW_CHRG_META, buf);
        return;
    }

    /* Header: SOC + remaining range */
    char *p = cp_put_str(buf, "本次行程 · SOC ");
    p = cp_put_u32(p, st->tr_soc_pct);
    p = cp_put_str(p, "% · ");
    p = cp_put_u32(p, st->tr_range_km);
    p = cp_put_str(p, "km");
    *p = '\0';
    cp_sp_set_text(st, win, SPW_TR_HDR, buf);

    /* Avg consumption kWh/100km (exact Wh/km * 10 = net_mws / (trip_d10 * 360000)) */
    if (st->tr_trip_d10 >= 2U) {
        uint32_t wh_x10 = cp_udiv64_32(net_mws, 360000U);
        uint32_t avg_x10 = cp_udiv32(wh_x10, st->tr_trip_d10);
        if (avg_x10 > 999U) avg_x10 = 999U;
        cp_fmt_fixed1(buf, avg_x10, "");
    } else {
        cp_name_copy(buf, "--.-", sizeof(buf));
    }
    cp_sp_set_text(st, win, SPW_TR_AVG_VAL, buf);

    cp_fmt_fixed1(buf, st->tr_trip_d10, " km");
    cp_sp_set_text(st, win, SPW_TR_KM_VAL, buf);

    cp_fmt_mmss(buf, drive_sec);
    cp_sp_set_text(st, win, SPW_TR_TM_VAL, buf);

    cp_fmt_fixed2(buf, net_x100, " kWh");
    cp_sp_set_text(st, win, SPW_TR_NET_VAL, buf);

    cp_fmt_fixed2(buf, reg_x100, " kWh");
    cp_sp_set_text(st, win, SPW_TR_REG_VAL, buf);

    p = cp_put_u32(buf, avg_spd);
    p = cp_put_str(p, " / ");
    p = cp_put_u32(p, st->tr_max_spd);
    p = cp_put_str(p, " km/h");
    *p = '\0';
    cp_sp_set_text(st, win, SPW_TR_SPD_VAL, buf);

    cp_fmt_fixed1(buf, cp_udiv32(st->tr_max_pwr_w, 100U), " kW");
    cp_sp_set_text(st, win, SPW_TR_PK_VAL, buf);
}

static void cp_trip_queue_snapshot(cp_state_t *st) {
    if (cp_load_acq(&st->trip_tx_pending) != 0U) return;
    uint8_t *f = st->trip_tx_frame;
    f[0] = 0xFF; f[1] = 0x5A; f[2] = 0xFF; f[3] = 0xA5;
    wr_le32(f + 4U, CP_FRAME_TYPE);
    wr_le32(f + 8U, 28U);
    wr_le32(f + 12U, 40U);
    uint8_t *p = f + 16U;
    uint32_t drive_sec = cp_udiv32(st->tr_drive_ms, 1000U);
    uint32_t dis_wh_x10 = cp_udiv64_32(st->tr_dis_mws, 360000U);
    uint32_t reg_wh_x10 = cp_udiv64_32(st->tr_reg_mws, 360000U);
    uint32_t chrg_wh_x10 = cp_udiv64_32(st->tr_chrg_mws, 360000U);
    uint64_t net_mws = (st->tr_dis_mws >= st->tr_reg_mws) ? (st->tr_dis_mws - st->tr_reg_mws) : 0ULL;
    uint32_t avg_x10 = 0U;
    if (st->tr_trip_d10 >= 2U) {
        avg_x10 = cp_udiv32(cp_udiv64_32(net_mws, 360000U), st->tr_trip_d10);
        if (avg_x10 > 999U) avg_x10 = 999U;
    }
    wr_le32(p + 0U, st->tr_trip_d10);
    wr_le32(p + 4U, drive_sec);
    wr_le32(p + 8U, dis_wh_x10);
    wr_le32(p + 12U, reg_wh_x10);
    wr_le32(p + 16U, chrg_wh_x10);
    p[20] = (uint8_t)(avg_x10 & 0xFFU); p[21] = (uint8_t)(avg_x10 >> 8);
    p[22] = (uint8_t)(st->tr_volt_v & 0xFFU); p[23] = (uint8_t)(st->tr_volt_v >> 8);
    uint16_t cu = (uint16_t)((int16_t)st->tr_curr_a);
    p[24] = (uint8_t)(cu & 0xFFU); p[25] = (uint8_t)(cu >> 8);
    p[26] = st->tr_soc_pct; p[27] = st->tr_chrg_flag;
    p[28] = (uint8_t)(st->tr_spd_kmh & 0xFFU); p[29] = (uint8_t)(st->tr_spd_kmh >> 8);
    p[30] = (uint8_t)(st->tr_range_km & 0xFFU); p[31] = (uint8_t)(st->tr_range_km >> 8);
    wr_le32(p + 32U, st->tr_max_pwr_w);
    p[36] = (uint8_t)(st->tr_raw_pwr & 0xFFU); p[37] = (uint8_t)(st->tr_raw_pwr >> 8);
    p[38] = (uint8_t)(st->tr_raw_curr & 0xFFU); p[39] = (uint8_t)(st->tr_raw_curr >> 8);
    f[56] = 0xFF; f[57] = 0xA5; f[58] = 0xFF; f[59] = 0x5A;
    cp_store_rel(&st->trip_tx_pending, 1U);
}

/* Sample live 112B MCU struct (0x2207df78) at 5 Hz with pure-integer trapezoidal integration */
static void cp_sample_telemetry(cp_state_t *st, const uint8_t *c, uint32_t now_ms) {
    if (!c) return;
    if (!st->tr_inited) {
        st->tr_inited = 1U;
        st->tr_last_tick = now_ms;
        st->tr_trip_base_d10 = rd_le32(c + 0x18U);
        return;
    }
    uint32_t dt_ms = now_ms - st->tr_last_tick;
    if (dt_ms < 200U) return;
    st->tr_last_tick = now_ms;
    if (dt_ms > 5000U) return; /* Ignore boot/sleep jumps */

    uint32_t trip_raw_d10 = rd_le32(c + 0x18U);
    uint32_t w1c = rd_le32(c + 0x1CU);
    uint32_t w20 = rd_le32(c + 0x20U);
    uint32_t w24 = rd_le32(c + 0x24U);
    uint32_t w28 = rd_le32(c + 0x28U);
    uint32_t chrg = (rd_le32(c + 0x44U) >> 8) & 0xFFU;

    uint32_t spd_kmh = w1c & 0xFFFFU;
    int32_t  motor_rpm = (int32_t)(w1c >> 16) - 32768;
    uint32_t pwr_raw = w20 & 0x7FFFU;
    uint32_t volt_v = w20 >> 16;
    uint32_t curr_raw = w24 & 0xFFFFU;
    int32_t  curr_a = (int32_t)curr_raw - 1000;
    if (curr_a < -1000) curr_a = -1000;
    if (curr_a > 1000) curr_a = 1000;
    uint32_t range_km = w24 >> 16;
    uint32_t chrg_min = w28 & 0xFFFFU;
    uint32_t soc_pct = (w28 >> 16) & 0xFFU;
    if (soc_pct > 100U) soc_pct = 100U;

    st->tr_spd_kmh = spd_kmh;
    st->tr_motor_rpm = motor_rpm;
    st->tr_volt_v = volt_v;
    st->tr_curr_a = curr_a;
    st->tr_range_km = range_km;
    st->tr_chrg_min = chrg_min;
    st->tr_soc_pct = (uint8_t)soc_pct;
    st->tr_chrg_flag = (uint8_t)chrg;
    st->tr_raw_pwr = (uint16_t)pwr_raw;
    st->tr_raw_curr = (uint16_t)curr_raw;

    int valid_vi = (volt_v >= 100U && volt_v <= 1000U);
    /* MCU reports power magnitude in 0.1 kW (low 15 bits of +0x20); prefer it over V*I
     * (current raw scale/sign may vary), using current sign only for discharge/regen direction. */
    uint32_t pwr_mag_w = (pwr_raw > 0U && pwr_raw < 3000U) ? (pwr_raw * 100U) : 0U;
    int32_t p_watts;
    if (pwr_mag_w > 0U) {
        p_watts = (curr_a < 0) ? -(int32_t)pwr_mag_w : (int32_t)pwr_mag_w;
    } else {
        p_watts = valid_vi ? ((int32_t)volt_v * curr_a) : 0;
    }

    if (chrg == 3U) {
        if (!st->tr_in_chrg) {
            st->tr_in_chrg = 1U;
            st->tr_chrg_mws = 0ULL;
        }
        uint32_t chrg_p_w = (pwr_raw > 0U && pwr_raw < 3000U)
                ? (pwr_raw * 100U)
                : (uint32_t)(p_watts < 0 ? -p_watts : p_watts);
        st->tr_chrg_mws += (uint64_t)chrg_p_w * dt_ms;
        st->tr_prev_pwr_w = 0;
    } else {
        st->tr_in_chrg = 0U;
        if (trip_raw_d10 < st->tr_trip_base_d10) {
            st->tr_trip_base_d10 = trip_raw_d10;
        }
        st->tr_trip_d10 = trip_raw_d10 - st->tr_trip_base_d10;
        if (spd_kmh > 0U || p_watts > 500 || p_watts < -500) {
            st->tr_drive_ms += dt_ms;
        }
        if (spd_kmh > 0U && spd_kmh < 300U) {
            st->tr_move_ms += dt_ms;
            st->tr_spd_ms += (uint64_t)spd_kmh * dt_ms;
            if (spd_kmh > st->tr_max_spd) st->tr_max_spd = spd_kmh;
        }
        if (valid_vi) {
            int32_t avg_p = (p_watts + st->tr_prev_pwr_w) / 2;
            if (avg_p >= 0) {
                st->tr_dis_mws += (uint64_t)avg_p * dt_ms;
                if ((uint32_t)p_watts > st->tr_max_pwr_w) st->tr_max_pwr_w = (uint32_t)p_watts;
            } else {
                st->tr_reg_mws += (uint64_t)(-avg_p) * dt_ms;
            }
            st->tr_prev_pwr_w = p_watts;
        }
    }

    if (st->tr_last_ui_tick == 0U || (now_ms - st->tr_last_ui_tick) >= 1000U) {
        st->tr_last_ui_tick = now_ms;
        uint32_t kind = cp_sp_kind_at(st->sp_flags, st->sp_virt_pos);
        if ((chrg == 3U || kind == SP_KIND_TRIP) && cp_ui_root_is_top(st->sp_root_win)) {
            cp_trip_refresh_ui(st, st->sp_root_win);
        }
    }
    if (st->tr_last_tx_tick == 0U || (now_ms - st->tr_last_tx_tick) >= 2000U) {
        st->tr_last_tx_tick = now_ms;
        cp_trip_queue_snapshot(st);
    }
}

/* Hook #4 C handler (replaces bl 0x201907e8 at 0x2019191c) */
int cp_subpage_hook(void *prev, const void *cur, void *win) {
    cp_state_t *st = g_cp;
    if (cp_stock_fota_active()) {
#ifdef HOST_TEST
        return host_subpage_render(prev, cur, win);
#else
        return OEM_SUBPAGE_RENDER(prev, cur, win);
#endif
    }
    if (!st || !cur || !win) {
#ifdef HOST_TEST
        return host_subpage_render(prev, cur, win);
#else
        return OEM_SUBPAGE_RENDER(prev, cur, win);
#endif
    }
    const uint8_t *c = (const uint8_t *)cur;
    st->mcu_cur_ptr = cur;

    uint32_t w40 = rd_le32(c + 0x40U);
    uint32_t mcu_idx = (w40 >> 1) & 0x0FU;
    uint32_t mcu_tot = (w40 >> 6) & 0xFFU;
    uint32_t chrg = (rd_le32(c + 0x44U) >> 8) & 0xFFU;
    uint32_t theme = ((c[0x68U] & 0x3FU) == 1U) ? 1U : 2U;

    /* Passthrough untouched on non-EV clusters (mcu_tot != 3) or when all custom subpages are off */
    if (mcu_tot != 3U || st->sp_flags == 0U) {
        cp_sp_set_vis(st, win, SPW_DOTS, 0);
        cp_sp_set_vis(st, win, SPW_LYRIC, 0);
        cp_sp_set_vis(st, win, SPW_TRIP, 0);
        cp_sp_set_vis(st, win, SPW_CHRG_BOX, (chrg == 3U) ? 1 : 0);
        st->sp_last_chrg = (uint8_t)chrg;
        st->sp_last_mcu_idx = (uint8_t)mcu_idx;
#ifdef HOST_TEST
        return host_subpage_render(prev, cur, win);
#else
        return OEM_SUBPAGE_RENDER(prev, cur, win);
#endif
    }

    uint32_t total = cp_sp_total_pages(st->sp_flags);
    if (!st->sp_inited) {
        st->sp_inited = 1U;
        st->sp_last_mcu_idx = (uint8_t)mcu_idx;
        st->sp_virt_pos = (mcu_idx < 3U) ? (uint8_t)mcu_idx : 0U;
        st->sp_last_chrg = (uint8_t)chrg;
        st->sp_force_refresh = 1U;
    }

    if (chrg == 3U) {
        st->sp_last_chrg = 3U;
        st->sp_last_mcu_idx = (uint8_t)mcu_idx;
        cp_sp_apply_visibility(st, win, cp_sp_kind_at(st->sp_flags, st->sp_virt_pos), total, theme, chrg);
#ifdef HOST_TEST
        return host_subpage_render(prev, cur, win);
#else
        return OEM_SUBPAGE_RENDER(prev, cur, win);
#endif
    }

    int chrg_exited = (st->sp_last_chrg == 3U);
    if (chrg_exited) {
        st->sp_last_chrg = (uint8_t)chrg;
        st->sp_last_mcu_idx = (uint8_t)mcu_idx;
        st->sp_force_refresh = 1U;
    }

    int changed = st->sp_force_refresh || (st->sp_last_theme != (uint8_t)theme);
    st->sp_force_refresh = 0U;

    if (st->sp_virt_pos >= total) {
        st->sp_virt_pos = 0U;
        changed = 1;
    }
    if (mcu_idx < 3U && mcu_idx != st->sp_last_mcu_idx) {
        uint32_t last_idx = (st->sp_last_mcu_idx < 3U) ? st->sp_last_mcu_idx : 0U;
        uint32_t delta = mcu_idx + 3U - last_idx;
        if (delta >= 3U) delta -= 3U;
        if (delta == 1U) {
            uint32_t nxt = (uint32_t)st->sp_virt_pos + 1U;
            st->sp_virt_pos = (uint8_t)(nxt >= total ? 0U : nxt);
            changed = 1;
        } else if (delta == 2U) {
            st->sp_virt_pos = (uint8_t)(st->sp_virt_pos == 0U ? (total - 1U) : (st->sp_virt_pos - 1U));
            changed = 1;
        }
        st->sp_last_mcu_idx = (uint8_t)mcu_idx;
    }

    uint32_t kind = cp_sp_kind_at(st->sp_flags, st->sp_virt_pos);
    int ret = 0;
    if (chrg_exited || changed || kind < 3U) {
        uint8_t fake_cur[112];
        cp_memcpy(fake_cur, c, 112U);
        uint32_t fw40 = rd_le32(fake_cur + 0x40U);
        uint32_t oem_idx = (kind < 3U) ? kind : 0U;
        fw40 = (fw40 & ~(0x0FU << 1)) | (oem_idx << 1);
        wr_le32(fake_cur + 0x40U, fw40);
#ifdef HOST_TEST
        ret = host_subpage_render(prev, fake_cur, win);
#else
        ret = OEM_SUBPAGE_RENDER(prev, fake_cur, win);
#endif
    }

    if (changed || chrg_exited || win != st->sp_root_win) {
        cp_sp_apply_visibility(st, win, kind, total, theme, chrg);
        if (kind == SP_KIND_TRIP) cp_trip_refresh_ui(st, win);
    }
    return ret;
}

static void cp_mirror_lyric_widget(cp_state_t *st, uint8_t wid, const char *txt) {
    uint32_t target = 0xFFFFFFFFU;
    if (wid == 6U) target = SPW_LYR_PREV;
    else if (wid == 7U) target = SPW_LYR_CUR;
    else if (wid == 8U) target = SPW_LYR_NEXT;
    else if (wid == 30U) target = SPW_SONG_TITLE;
    else if (wid == 31U) target = SPW_SONG_ARTIST;
    if (target != 0xFFFFFFFFU) {
        cp_sp_set_text(st, st->sp_root_win, target, txt);
        if (target == SPW_LYR_CUR) cp_sp_set_text(st, st->sp_root_win, SPW_LYR_CUR_B, txt);
        else if (target == SPW_SONG_TITLE) cp_sp_set_text(st, st->sp_root_win, SPW_SONG_TITLE_B, txt);
    }
}

/* =====================================================================
 * Single Widget Command Execution (runs strictly on AWTK main thread)
 * Returns touched widget pointer (for coalesced invalidation in batches).
 * ===================================================================== */
static void *ui_exec_one(cp_state_t *st, uint8_t sub, const uint8_t *p, uint16_t len, int defer_inval) {
    if (sub >= 1U && sub <= 8U) {
        if (len < 1U) return (void *)0;
        uint8_t wid = p[0];
        void *w = ui_find_widget(st, wid);
        if (!w) return (void *)0;
        uint16_t slen = (uint16_t)(len - 1U);
        if (slen > 255U) slen = 255U;
        uint8_t *tmp = st->ui_scratch;
        if (slen > 0) cp_memcpy(tmp, p + 1U, slen);
        tmp[slen] = 0;

        if (sub == 1U) {
            ui_set_text(w, (const char *)tmp);
            cp_mirror_lyric_widget(st, wid, (const char *)tmp);
        } else if (sub == 2U) {
            int vis = (slen > 0 && tmp[0] == '1') ? 1 : 0;
            if (wid == 12U && vis && st->sp_hide_global_lyric && (st->sp_flags & SP_FLAG_LYRIC)) {
                vis = 0;
            }
            ui_set_vis(w, vis);
        } else if (sub == 3U) {
            ui_set_style(w, "text_color", (const char *)tmp);
        } else if (sub == 4U) {
            ui_set_img(w, (const char *)tmp);
        } else if (sub == 5U) {
            ui_set_style(w, "bg_color", (const char *)tmp);
        } else if (sub == 6U) {
            ui_set_style(w, "border_color", (const char *)tmp);
        } else if (sub == 7U) {
            /* key\0value\0 */
            uint16_t sep = 0;
            while (sep < slen && tmp[sep] != 0) sep++;
            if (sep + 1U <= slen) {
                ui_set_style(w, (const char *)tmp, (const char *)(tmp + sep + 1U));
            }
        } else if (sub == 8U) {
            if (slen >= 8U) ui_apply_geom(w, tmp);
        }
        if (!defer_inval) ui_inval(w);
        return w;
    }

    if (sub == 9U) { /* createWidget (activate spare slot 15..22, idempotent) */
        if (len < 13U) return (void *)0;
        uint8_t tcode = p[3];
        uint8_t base_id = 0, count = 0;
        if (tcode == 1U) { base_id = 15U; count = 5U; }
        else if (tcode == 2U) { base_id = 20U; count = 1U; }
        else if (tcode == 3U) { base_id = 21U; count = 2U; }
        else { return (void *)0; }

        char nm[24];
        cp_name_copy(nm, (const char *)(p + 12U), 24U);
        uint8_t chosen = 0, status = 2U;

        /* Pass 1: already bound to same name */
        for (uint8_t i = 0; i < count; i++) {
            uint8_t id = (uint8_t)(base_id + i);
            uint32_t bit = 1U << (id - 15U);
            if ((st->dyn_alloc_mask & bit) && cp_streq(st->dyn_names[id - 15U], nm)) {
                chosen = id; status = 0U; break;
            }
        }
        /* Pass 2: first free slot */
        if (chosen == 0) {
            for (uint8_t i = 0; i < count; i++) {
                uint8_t id = (uint8_t)(base_id + i);
                uint32_t bit = 1U << (id - 15U);
                if (!(st->dyn_alloc_mask & bit)) {
                    chosen = id; status = 0U;
                    st->dyn_alloc_mask |= bit;
                    cp_name_copy(st->dyn_names[id - 15U], nm, 24U);
                    break;
                }
            }
        }
        void *w = (status == 0U) ? ui_find_widget(st, chosen) : (void *)0;
        if (w) {
            ui_apply_geom(w, p + 4U);
            ui_set_vis(w, 1);
            if (!defer_inval) ui_inval(w);
        } else if (status == 0U) {
            status = 1U; chosen = 0U;
        }
        /* Queue subtype-12 ACK back to rev_task */
        uint32_t ack_word = (uint32_t)p[0] | ((uint32_t)p[1] << 8)
                          | ((uint32_t)status << 16) | ((uint32_t)chosen << 24);
        cp_mkframe24(st->ack_frame, 12U, ack_word);
        cp_store_rel(&st->ack_pending, 1U);
        return w;
    }

    if (sub == 14U) { /* releaseWidget */
        if (len < 1U) return (void *)0;
        uint8_t id = p[0];
        if (id >= 15U && id <= 22U) {
            uint32_t bit = 1U << (id - 15U);
            st->dyn_alloc_mask &= ~bit;
            st->dyn_names[id - 15U][0] = '\0';
            void *w = ui_find_widget(st, id);
            if (w) {
                ui_set_vis(w, 0);
                if (!defer_inval) ui_inval(w);
                return w;
            }
        }
        return (void *)0;
    }

    if (sub == 15U) { /* setOpacity [id][u8 0..255] -> real AWTK widget->opacity (+0x34) */
        if (len < 2U) return (void *)0;
        void *w = ui_find_widget(st, p[0]);
        if (!w) return (void *)0;
        ui_set_opacity(w, p[1]);
        if (!defer_inval) ui_inval(w);
        return w;
    }

    if (sub == 21U) { /* stream surface control: 0=off, 1=Borderless PiP, 2=Fullscreen */
        if (len < 1U) return (void *)0;
        uint8_t mode = p[0];
        cp_store_rel(&st->stream_mode, (uint32_t)mode);
        if (mode == 0U) cp_store_rel(&st->udp_reset_req, 1U);
        void *sw = ui_find_widget(st, 24U);
        void *mw = ui_find_widget(st, 26U); /* custom_map_mask (always hidden: no black border!) */
        void *lb = ui_find_widget(st, 12U); /* custom_lyric_box */
        void *nc = ui_find_widget(st, 9U);  /* custom_nav_card */
        if (!sw) return (void *)0;
        if (mw) { ui_set_vis(mw, 0); ui_inval(mw); }
        if (mode == 0U) {
            ui_set_vis(sw, 0);
            ui_inval(sw);
        } else {
            /* Optional explicit rect: [mode][i16 x][i16 y][i16 w][i16 h] */
            uint8_t rect_buf[8];
            if (len >= 9U) {
                cp_memcpy(rect_buf, p + 1U, 8U);
            } else if (mode == 1U) {
                /* Borderless Golden Center PiP: keeps speed, gear, battery, warnings & left info visible! */
                int16_t rx = CP_PIP_X, ry = CP_PIP_Y, rw = CP_PIP_W, rh = CP_PIP_H;
                rect_buf[0] = (uint8_t)(rx & 0xFF); rect_buf[1] = (uint8_t)(rx >> 8);
                rect_buf[2] = (uint8_t)(ry & 0xFF); rect_buf[3] = (uint8_t)(ry >> 8);
                rect_buf[4] = (uint8_t)(rw & 0xFF); rect_buf[5] = (uint8_t)(rw >> 8);
                rect_buf[6] = (uint8_t)(rh & 0xFF); rect_buf[7] = (uint8_t)(rh >> 8);
            } else {
                int16_t rx = 0, ry = 0, rw = 1280, rh = 480;
                rect_buf[0] = (uint8_t)(rx & 0xFF); rect_buf[1] = (uint8_t)(rx >> 8);
                rect_buf[2] = (uint8_t)(ry & 0xFF); rect_buf[3] = (uint8_t)(ry >> 8);
                rect_buf[4] = (uint8_t)(rw & 0xFF); rect_buf[5] = (uint8_t)(rw >> 8);
                rect_buf[6] = (uint8_t)(rh & 0xFF); rect_buf[7] = (uint8_t)(rh >> 8);
            }
            ui_apply_geom(sw, rect_buf);
            /* Always ensure "STRM" bitmap exists in image_manager BEFORE binding/showing! */
            if (!ui_ensure_stream_bitmap(st, (uint32_t *)0, (uint32_t *)0)) return sw;
            ui_set_img(sw, "STRM");
            ui_set_vis(sw, 1);
            if (mode == 1U) {
                /* Only hide lyrics when lyrics overlap center stage (x >= 320);
                 * in Fusion Pro mode lyrics live on left wing (x < 320) and stay visible! */
                if (lb && ((int32_t *)lb)[0] >= 320) { ui_set_vis(lb, 0); ui_inval(lb); }
            } else {
                if (lb) { ui_set_vis(lb, 0); ui_inval(lb); }
                if (nc) { ui_set_vis(nc, 0); ui_inval(nc); }
            }
            ui_inval(sw);
        }
        return sw;
    }

    if (sub == 22U) { /* Atomic Batch Commit: repeated [u8 sub][u16 len][data...] */
        uint32_t pos = 0;
        void *dirty[32];
        uint32_t ndirty = 0;
        while (pos + 3U <= len) {
            uint8_t csub = p[pos];
            uint16_t clen = rd_le16(p + pos + 1U);
            pos += 3U;
            if (pos + clen > len) break;
            if (csub != 22U) {
                void *tw = ui_exec_one(st, csub, p + pos, clen, 1);
                if (tw && ndirty < 32U) {
                    int seen = 0;
                    for (uint32_t i = 0; i < ndirty; i++) if (dirty[i] == tw) { seen = 1; break; }
                    if (!seen) dirty[ndirty++] = tw;
                }
            }
            pos += clen;
        }
        for (uint32_t i = 0; i < ndirty; i++) ui_inval(dirty[i]);
        return (void *)0;
    }

    if (sub == 27U && len >= 1U) { /* Native subpage & lyric progress control */
        uint8_t op = p[0];
        void *win = st->sp_root_win;
        uint32_t theme = (st->last_ui_oem_theme == 1U) ? 1U : 2U;
        if (op == 0U && len >= 3U) {
            uint8_t flags = (uint8_t)(p[1] & 0x03U);
            uint8_t hide_g = (uint8_t)(p[2] ? 1U : 0U);
            st->sp_flags = flags;
            st->sp_hide_global_lyric = hide_g;
            uint32_t total = cp_sp_total_pages(flags);
            if (st->sp_virt_pos >= total) st->sp_virt_pos = 0U;
            st->sp_force_refresh = 1U;
            if (win) {
                uint32_t kind = cp_sp_kind_at(flags, st->sp_virt_pos);
                cp_sp_apply_visibility(st, win, kind, total, theme, st->tr_chrg_flag);
                if (kind == SP_KIND_TRIP) cp_trip_refresh_ui(st, win);
            }
            if (hide_g && (flags & SP_FLAG_LYRIC)) {
                void *lb = ui_find_widget(st, 12U);
                if (lb) { ui_set_vis(lb, 0); ui_inval(lb); }
            }
        } else if (op == 1U && len >= 2U) {
            uint32_t total = cp_sp_total_pages(st->sp_flags);
            uint32_t target = (uint32_t)p[1];
            if (target < total) {
                st->sp_virt_pos = (uint8_t)target;
                st->sp_force_refresh = 1U;
                if (win) {
                    uint32_t kind = cp_sp_kind_at(st->sp_flags, target);
                    cp_sp_apply_visibility(st, win, kind, total, theme, st->tr_chrg_flag);
                    if (kind == SP_KIND_TRIP) cp_trip_refresh_ui(st, win);
                }
            }
        } else if (op == 2U && len >= 7U) {
            uint32_t permille = rd_le16(p + 1U);
            if (permille > 1000U) permille = 1000U;
            uint32_t pos_sec = rd_le16(p + 3U);
            uint32_t dur_sec = rd_le16(p + 5U);
            void *pfg = cp_sp_find(st, win, SPW_PROG_FG);
            if (pfg) {
                int32_t pw = (int32_t)cp_udiv32(permille * (uint32_t)SP_PROG_MAX_W, 1000U);
                ((int32_t *)pfg)[2] = pw;
                ui_set_vis(pfg, pw > 0 ? 1 : 0);
                ui_inval(pfg);
            }
            char tb[16];
            cp_fmt_mmss(tb, pos_sec);
            cp_sp_set_text(st, win, SPW_TIME_L, tb);
            if (dur_sec > 0U) cp_fmt_mmss(tb, dur_sec);
            else cp_name_copy(tb, "--:--", sizeof(tb));
            cp_sp_set_text(st, win, SPW_TIME_R, tb);
        } else if (op == 3U) {
            const uint8_t *mc = (const uint8_t *)st->mcu_cur_ptr;
            uint32_t base = mc ? rd_le32(mc + 0x18U) : (st->tr_trip_base_d10 + st->tr_trip_d10);
            cp_trip_reset(st, base);
            if (win) cp_trip_refresh_ui(st, win);
            cp_trip_queue_snapshot(st);
        }
        return (void *)0;
    }

    return (void *)0;
}

static void ui_process_album_art(cp_state_t *st, const uint8_t *payload, uint32_t len) {
    if (len < 6U) return;
    if (!st->album_bm) {
#ifdef HOST_TEST
        void *bm = host_bitmap_create_ex(CP_ALBUM_W, CP_ALBUM_H, CP_ALBUM_W * 4U, CP_BITMAP_FMT_RGBA8888);
        void *mgr = host_image_mgr_get();
        if (bm && mgr) host_image_mgr_add(mgr, "ALBM", bm);
#else
        void *bm = OEM_BM_CREATE(CP_ALBUM_W, CP_ALBUM_H, CP_ALBUM_W * 4U, CP_BITMAP_FMT_RGBA8888);
        if (bm) {
            *(uint8_t *)((uint8_t *)bm + 0x2c) = 0U; /* should_free_data = 0 */
            void *mgr = OEM_MGR_GET();
            if (mgr) OEM_MGR_ADD(mgr, "ALBM", bm);
        }
#endif
        if (bm) {
            st->album_bm = bm;
        }
    }
    if (!st->album_bm) return;
    uint8_t *pixels = cp_bm_lock_write(st->album_bm);
    if (!pixels) return;
    /* Payload: [u16 w][u16 h][Baseline JPEG bytes] -> RGBA8888 */
    int dec_ok = jdec_decode_rgba8888(&st->jdec, payload + 4U, len - 4U,
                                      (uint32_t *)pixels, CP_ALBUM_W, CP_ALBUM_H);
    cp_bm_unlock(st->album_bm);
    if (dec_ok == 0) {
        ui_mark_bitmap_dirty(st->album_bm, "ALBM");
        void *aw = ui_find_widget(st, 28U);
        if (aw) {
            ui_set_img(aw, "ALBM");
            ui_inval(aw);
        }
        void *saw = cp_sp_find(st, st->sp_root_win, SPW_ART);
        if (saw) {
            ui_set_img(saw, "ALBM");
            ui_inval(saw);
        }
    }
}

/* =====================================================================
 * Live Uploaded Wallpaper Hot-Push (subtype 26, AWTK Main Thread)
 * Status codes: 0=OK, 1=CRC/param err, 2=OOM, 3=busy, 4=decode err, 5=cleared, 6=dim mismatch
 * ===================================================================== */
static inline void cp_signal_wp_ack(cp_state_t *st, uint16_t seq, uint16_t status) {
    uint32_t w = ((uint32_t)seq << 16) | (uint32_t)status;
    cp_store_rel(&st->wp_ack_word, w);
    cp_store_rel(&st->wp_ack_pending, 1U);
}

static void ui_process_wp_commit(cp_state_t *st) {
    uint16_t seq = st->wp_cur_seq;
    uint16_t req_w = st->wp_req_w;
    uint16_t req_h = st->wp_req_h;
    if (!st->wp_rx_buf || st->wp_total_len < 128U || st->wp_total_len > CP_WP_MAX_BYTES) {
        cp_signal_wp_ack(st, seq, 1U);
        return;
    }
    if (!st->wp_bm) {
#ifdef HOST_TEST
        void *bm = host_bitmap_create_ex(req_w, req_h, (uint32_t)req_w * 4U, CP_BITMAP_FMT_RGBA8888);
        void *mgr = host_image_mgr_get();
        if (bm && mgr) host_image_mgr_add(mgr, "WPLV", bm);
#else
        void *bm = OEM_BM_CREATE(req_w, req_h, (uint32_t)req_w * 4U, CP_BITMAP_FMT_RGBA8888);
        if (bm) {
            *(uint8_t *)((uint8_t *)bm + 0x2c) = 0U; /* should_free_data = 0 */
            void *mgr = OEM_MGR_GET();
            if (mgr) OEM_MGR_ADD(mgr, "WPLV", bm);
        }
#endif
        if (!bm) {
            cp_signal_wp_ack(st, seq, 2U); /* OOM -> App retries 640x240 */
            return;
        }
        st->wp_bm = bm;
        st->wp_bm_w = req_w;
        st->wp_bm_h = req_h;
    } else if (st->wp_bm_w != req_w || st->wp_bm_h != req_h) {
        cp_signal_wp_ack(st, seq, 6U); /* Already allocated with different dim until reboot */
        return;
    }

    uint8_t *pixels = cp_bm_lock_write(st->wp_bm);
    if (!pixels) {
        cp_signal_wp_ack(st, seq, 2U);
        return;
    }
    int ok = jdec_decode_rgba8888(&st->jdec, st->wp_rx_buf, st->wp_total_len,
                                  (uint32_t *)pixels, st->wp_bm_w, st->wp_bm_h);
    cp_bm_unlock(st->wp_bm);
    if (ok == 0) {
        ui_mark_bitmap_dirty(st->wp_bm, "WPLV");
        void *bg = ui_find_widget(st, 10U); /* DrivingBg */
        if (bg) {
            ui_set_img(bg, "WPLV");
            ui_inval(bg);
        }
        st->wp_active = 1U;
        cp_signal_wp_ack(st, seq, 0U);
    } else {
        cp_signal_wp_ack(st, seq, 4U);
    }
}

static void ui_process_wp_clear(cp_state_t *st) {
    uint16_t seq = st->wp_cur_seq;
    uint32_t th = cp_load_acq(&st->wp_clear_theme);
    void *bg = ui_find_widget(st, 10U); /* DrivingBg */
    if (bg) {
        ui_set_img(bg, (th == 1U) ? "Bg_1" : "Bg_2");
        ui_inval(bg);
    }
    st->wp_active = 0U;
    cp_signal_wp_ack(st, seq, 5U);
}

/* =====================================================================
 * AWTK Main-Thread Tick (Hook #3 @ 0x201B34A8 -> runs ~60 Hz on GUI thread!)
 * ===================================================================== */
void cp_ui_tick(void) {
    cp_state_t *st = g_cp;
    if (!st) return;
    if (cp_stock_fota_active()) return; /* stay passive during OEM FOTA */

    uint8_t *msg_buf = st->ui_msg_buf;
    uint8_t sub = 0;
    uint16_t mlen = 0;

    /* 1. Drain control queue (TCP 10004) - up to 64 messages per frame */
    for (uint32_t n = 0; n < 64U; n++) {
        if (!spsc_pop(&st->ctrl_q, &sub, msg_buf, sizeof(st->ui_msg_buf), &mlen)) break;
        ui_exec_one(st, sub, msg_buf, mlen, 0);
    }

    /* 2. Drain legacy queue (port 10003 cmd 114) - up to 16 messages per frame */
    for (uint32_t n = 0; n < 16U; n++) {
        if (!spsc_pop(&st->leg_q, &sub, msg_buf, sizeof(st->ui_msg_buf), &mlen)) break;
        ui_exec_one(st, sub, msg_buf, mlen, 0);
    }

    /* 3. Consume latest live album art JPEG from lock-free 2-slot SPSC ring */
    {
        uint32_t at = st->album_tail;
        uint32_t ah = cp_load_acq(&st->album_head);
        if (at != ah) {
            /* If 2 are queued, skip directly to the latest album cover */
            if (ah - at > 1U) at = ah - 1U;
            cp_album_slot_t *aslot = st->album_slot[at & 1U];
            if (aslot) ui_process_album_art(st, aslot->data, aslot->len);
            cp_store_rel(&st->album_tail, ah);
        }
    }

    /* 3b. Consume pending live uploaded wallpaper commit/clear (subtype 26) */
    {
        uint32_t wpc = cp_load_acq(&st->wp_cmd_pending);
        if (wpc == 1U) {
            ui_process_wp_commit(st);
            cp_store_rel(&st->wp_cmd_pending, 0U);
        } else if (wpc == 2U) {
            ui_process_wp_clear(st);
            cp_store_rel(&st->wp_cmd_pending, 0U);
        }
    }

    /* 4. Consume ready video frames in order from lock-free 2-slot SPSC ring */
    for (uint32_t processed = 0; processed < 2U; processed++) {
        uint32_t vt = st->vid_tail;
        uint32_t vh = cp_load_acq(&st->vid_head);
        if (vt == vh) break;
        cp_vid_slot_t *slot = st->vid_slot[vt & 1U];
        if (slot) ui_process_video(st, slot->fmt, slot->frame_id, slot->data, slot->len);
        cp_store_rel(&st->vid_tail, vt + 1U);
    }

    /* 5. Poll OEM cluster hardware Day/Night state (0x2207dfe0 & 0x3F: 1=Night Bg_1, else Day Bg_2) */
    {
        uint32_t cur_theme = ui_read_oem_theme();
        if (cur_theme != 0U && cur_theme != st->last_ui_oem_theme) {
            st->last_ui_oem_theme = cur_theme;
            cp_store_rel(&st->oem_theme_val, cur_theme);
            cp_store_rel(&st->oem_theme_pending, 1U);
            if (st->sp_root_win && st->sp_inited && cp_ui_root_is_top(st->sp_root_win)) {
                uint32_t total = cp_sp_total_pages(st->sp_flags);
                cp_sp_apply_visibility(st, st->sp_root_win,
                                       cp_sp_kind_at(st->sp_flags, st->sp_virt_pos),
                                       total, cur_theme, st->tr_chrg_flag);
            }
        }
    }

    /* 6. Sample live MCU telemetry struct (0x2207df78) for native trip/energy/charging monitor */
    {
#ifdef HOST_TEST
        const uint8_t *mc = (const uint8_t *)st->mcu_cur_ptr;
#else
        const uint8_t *mc = st->mcu_cur_ptr ? (const uint8_t *)st->mcu_cur_ptr
                                            : (const uint8_t *)OEM_MCU_CUR_ADDR;
#endif
        if (mc) {
            cp_sample_telemetry(st, mc, cp_get_tick_ms());
        }
    }
}

/* =====================================================================
 * Hook #1 Producer: Legacy Port 10003 cmd 114 -> SPSC leg_q (Thread-Safe!)
 * ===================================================================== */
void cp_hook114_enqueue(uint32_t subtype, const uint8_t *payload, uint32_t len) {
    cp_state_t *st = g_cp;
    if (cp_stock_fota_active()) return;
    if (!st || !payload || len == 0 || len > 1024U) return;
    if ((subtype >= 1U && subtype <= 8U) || subtype == 15U || subtype == 21U || subtype == 22U) {
        spsc_push(&st->leg_q, (uint8_t)subtype, payload, (uint16_t)len);
    }
}

/* =====================================================================
 * IP:Port Parser (subtype 10)
 * ===================================================================== */
static void cp_parse_ipport(cp_state_t *st, const uint8_t *p, uint32_t len) {
    uint32_t ip = 0, part = 0, dots = 0, shift = 0, in_port = 0;
    for (uint32_t i = 0; i < len && p[i] != 0; i++) {
        uint8_t c = p[i];
        if (c == '.') {
            if (in_port || dots >= 3U || part > 255U) return;
            ip |= (part << shift);
            shift += 8U; dots++; part = 0;
        } else if (c == ':') {
            if (in_port || dots != 3U || part > 255U) return;
            ip |= (part << shift);
            dots++; in_port = 1U; part = 0;
        } else if (c >= '0' && c <= '9') {
            part = part * 10U + (uint32_t)(c - '0');
            if (part > 65535U) return;
        } else {
            break;
        }
    }
    if (dots == 4U && in_port && part >= 1U && part <= 65535U) {
        cp_store_rel(&st->target_ip, ip);
        cp_store_rel(&st->target_port, part);
    }
}

static cp_vid_slot_t *cp_ensure_vid_slot(cp_state_t *st, uint32_t idx) {
    idx &= 1U;
    if (!st->vid_slot[idx]) {
#ifdef HOST_TEST
        cp_vid_slot_t *s = (cp_vid_slot_t *)host_malloc(sizeof(cp_vid_slot_t));
#else
        cp_vid_slot_t *s = (cp_vid_slot_t *)OEM_PVMALLOC(sizeof(cp_vid_slot_t));
#endif
        if (!s) return (cp_vid_slot_t *)0;
        cp_memset(s, 0, sizeof(cp_vid_slot_t));
        BARRIER();
        st->vid_slot[idx] = s;
    }
    return st->vid_slot[idx];
}

static cp_album_slot_t *cp_ensure_album_slot(cp_state_t *st, uint32_t idx) {
    idx &= 1U;
    if (!st->album_slot[idx]) {
#ifdef HOST_TEST
        cp_album_slot_t *s = (cp_album_slot_t *)host_malloc(sizeof(cp_album_slot_t));
#else
        cp_album_slot_t *s = (cp_album_slot_t *)OEM_PVMALLOC(sizeof(cp_album_slot_t));
#endif
        if (!s) return (cp_album_slot_t *)0;
        cp_memset(s, 0, sizeof(cp_album_slot_t));
        BARRIER();
        st->album_slot[idx] = s;
    }
    return st->album_slot[idx];
}

/* =====================================================================
 * Video Slot Publisher (Single Producer: cp_udp_task -> SPSC 2-slot ring)
 * ===================================================================== */
static void cp_publish_video(cp_state_t *st, uint8_t fmt, uint8_t flags,
                             uint16_t fid, const uint8_t *data, uint32_t len) {
    if (len < 4U || len > CP_VID_SLOT_SIZE) return;
    uint32_t vh = st->vid_head;
    uint32_t vt = cp_load_acq(&st->vid_tail);
    if ((vh - vt) >= 2U) return; /* Both slots owned by consumer; drop safely */
    cp_vid_slot_t *slot = cp_ensure_vid_slot(st, vh & 1U);
    if (!slot) return;
    slot->fmt = fmt;
    slot->flags = flags;
    slot->frame_id = fid;
    slot->len = len;
    if (data && data != slot->data) cp_memcpy(slot->data, data, len);
    cp_store_rel(&st->vid_head, vh + 1U);
}

/* =====================================================================
 * UDP Fast Video Datagram Reassembler (Port 10005, Single Producer)
 * Packet format:
 *   [0..3]   magic 0x33565043 ("CPV3")
 *   [4..5]   u16 frame_id
 *   [6..7]   u16 chunk_idx
 *   [8..9]   u16 total_chunks (1..64)
 *   [10]     u8 fmt (6=Tile-RLE16, 7=JPEG)
 *   [11]     u8 flags (bit0=keyframe, bit2=CRC32 appended)
 *   [12..13] u16 byte_offset (direct offset inside frame buffer)
 *   [14..]   payload bytes
 * ===================================================================== */
static void cp_handle_udp_packet(cp_state_t *st, const uint8_t *pkt, uint32_t len) {
    if (cp_load_acq(&st->udp_reset_req)) {
        cp_store_rel(&st->udp_reset_req, 0U);
        st->udp_has_fid = 0U;
        st->udp_frame_done = 0U;
        st->udp_got_chunks = 0U;
    }
    if (cp_load_acq(&st->stream_mode) == 0U) return;
    if (len < 15U) return;
    if (rd_le32(pkt) != CP_UDP_MAGIC) return;
    uint16_t fid  = rd_le16(pkt + 4U);
    uint16_t cidx = rd_le16(pkt + 6U);
    uint16_t ctot = rd_le16(pkt + 8U);
    uint8_t  fmt  = pkt[10U];
    uint8_t  flg  = pkt[11U];
    uint16_t off  = rd_le16(pkt + 12U);
    uint32_t plen = len - 14U;

    if (ctot == 0U || ctot > 64U || cidx >= ctot || plen == 0U) return;
    if (fmt != CP_STREAM_FMT_TILE && fmt != CP_STREAM_FMT_JPEG && fmt != CP_STREAM_FMT_RAW) return;
    if ((uint32_t)off + plen > CP_VID_SLOT_SIZE) return;

    uint32_t vh = st->vid_head;
    uint32_t vt = cp_load_acq(&st->vid_tail);
    if ((vh - vt) >= 2U) return; /* Queue full: never touch a slot owned by consumer */
    cp_vid_slot_t *slot = cp_ensure_vid_slot(st, vh & 1U);
    if (!slot) return;

    if (!st->udp_has_fid) {
        st->udp_has_fid = 1U;
        st->udp_cur_fid = fid;
        st->udp_total_chunks = ctot;
        st->udp_got_chunks = 0U;
        st->udp_max_end = 0U;
        st->udp_frame_fmt = fmt;
        st->udp_frame_flags = flg;
        st->udp_frame_done = 0U;
        cp_memset(st->udp_chunk_mask, 0, ctot);
    } else {
        int16_t diff = (int16_t)(fid - st->udp_cur_fid);
        if (diff < 0) return; /* Late packet from older frame: drop without disturbing current frame */
        if (diff == 0) {
            if (st->udp_frame_done) return; /* Duplicate packet for already-published frame */
            if (ctot != st->udp_total_chunks || fmt != st->udp_frame_fmt || flg != st->udp_frame_flags) {
                return;
            }
        } else {
            /* Newer frame arrived: if previous frame was incomplete, signal NACK so sender heals */
            if (!st->udp_frame_done && st->udp_cur_fid != 0U) {
                cp_signal_vid_ack(st, st->udp_cur_fid, 1U);
            }
            st->udp_cur_fid = fid;
            st->udp_total_chunks = ctot;
            st->udp_got_chunks = 0U;
            st->udp_max_end = 0U;
            st->udp_frame_fmt = fmt;
            st->udp_frame_flags = flg;
            st->udp_frame_done = 0U;
            cp_memset(st->udp_chunk_mask, 0, ctot);
        }
    }

    if (st->udp_chunk_mask[cidx]) return; /* Ignore duplicate chunk */
    cp_memcpy(slot->data + off, pkt + 14U, plen);
    st->udp_chunk_mask[cidx] = 1U;
    st->udp_chunk_off[cidx] = off;
    st->udp_chunk_len[cidx] = (uint16_t)plen;
    st->udp_got_chunks++;
    uint32_t end = (uint32_t)off + plen;
    if (end > st->udp_max_end) st->udp_max_end = end;

    if (st->udp_got_chunks == st->udp_total_chunks) {
        st->udp_frame_done = 1U;
        st->udp_got_chunks = 0U;

        /* Verify exact contiguous byte coverage from 0..udp_max_end (no gaps, no overlaps) */
        uint32_t expected_off = 0U;
        int valid = 1;
        for (uint16_t i = 0; i < st->udp_total_chunks; i++) {
            if (st->udp_chunk_off[i] != expected_off || st->udp_chunk_len[i] == 0U) {
                valid = 0;
                break;
            }
            expected_off += st->udp_chunk_len[i];
        }
        uint32_t flen = st->udp_max_end;
        if (!valid || expected_off != flen || flen < 4U) {
            if (fid != 0U) cp_signal_vid_ack(st, fid, 1U);
            return;
        }
        if (st->udp_frame_flags & CP_UDP_FLAG_CRC32) {
            if (flen < 8U) {
                if (fid != 0U) cp_signal_vid_ack(st, fid, 1U);
                return;
            }
            uint32_t payload_len = flen - 4U;
            uint32_t want_crc = rd_le32(slot->data + payload_len);
            if (cp_crc32(slot->data, payload_len) != want_crc) {
                if (fid != 0U) cp_signal_vid_ack(st, fid, 1U);
                return;
            }
            flen = payload_len;
        }
        cp_publish_video(st, st->udp_frame_fmt, st->udp_frame_flags, fid, slot->data, flen);
    }
}

/* =====================================================================
 * TCP Stream Frame Parser (Port 10004)
 * ===================================================================== */
static void cp_parse_tcp_frames(cp_state_t *st) {
    while (st->tcp_rx_fill >= 4U) {
        uint8_t *buf = st->tcp_rx;
        uint32_t fill = st->tcp_rx_fill;
        uint32_t pos = 0;
        int found = 0;
        while (pos + 4U <= fill) {
            if (buf[pos] == 0xFF && buf[pos + 1] == 0x5A &&
                buf[pos + 2] == 0xFF && buf[pos + 3] == 0xA5) {
                found = 1;
                break;
            }
            pos++;
        }
        if (!found) {
            if (fill > 3U) {
                cp_memmove_fwd(buf, buf + fill - 3U, 3U);
                st->tcp_rx_fill = 3U;
            }
            return;
        }
        if (pos > 0) {
            cp_memmove_fwd(buf, buf + pos, fill - pos);
            fill -= pos;
            st->tcp_rx_fill = fill;
        }
        if (fill < 20U) return;
        if (rd_le32(buf + 4U) != CP_FRAME_TYPE) {
            cp_memmove_fwd(buf, buf + 4U, fill - 4U);
            st->tcp_rx_fill = fill - 4U;
            continue;
        }
        uint32_t sub = rd_le32(buf + 8U);
        uint32_t plen = rd_le32(buf + 12U);
        if (plen + 20U > st->tcp_rx_cap) {
            /* Oversized frame guard */
            cp_memmove_fwd(buf, buf + 4U, fill - 4U);
            st->tcp_rx_fill = fill - 4U;
            continue;
        }
        if (fill < plen + 20U) return;
        uint8_t *tail = buf + 16U + plen;
        if (tail[0] != 0xFF || tail[1] != 0xA5 || tail[2] != 0xFF || tail[3] != 0x5A) {
            cp_memmove_fwd(buf, buf + 4U, fill - 4U);
            st->tcp_rx_fill = fill - 4U;
            continue;
        }

        const uint8_t *payload = buf + 16U;
        if (sub == 10U) {
            cp_parse_ipport(st, payload, plen);
        } else if (sub == 11U && plen >= 1U) {
            cp_store_rel(&st->rev_enabled, (payload[0] == '1') ? 1U : 0U);
        } else if (sub == 20U) {
            /* v3 video runs strictly on dedicated UDP 10005 single-producer queue */
        } else if (sub == 23U && plen >= 6U && plen <= CP_ALBUM_MAX_BYTES) {
            uint32_t ah = st->album_head;
            uint32_t at = cp_load_acq(&st->album_tail);
            if ((ah - at) < 2U) {
                cp_album_slot_t *aslot = cp_ensure_album_slot(st, ah & 1U);
                if (aslot) {
                    cp_memcpy(aslot->data, payload, plen);
                    aslot->len = plen;
                    cp_store_rel(&st->album_head, ah + 1U);
                }
            }
        } else if (sub == 26U && plen >= 1U) {
            uint8_t op = payload[0U];
            if (op == 0U && plen >= 15U) {
                uint16_t seq = rd_le16(payload + 1U);
                uint16_t w = rd_le16(payload + 3U);
                uint16_t h = rd_le16(payload + 5U);
                uint32_t total = rd_le32(payload + 7U);
                uint32_t crc = rd_le32(payload + 11U);
                if (cp_load_acq(&st->wp_cmd_pending) != 0U) {
                    st->wp_rev_ack_word = ((uint32_t)seq << 16) | 3U;
                    st->wp_rev_ack_pending = 1U;
                } else if (((w != 1280U || h != 480U) && (w != 640U || h != 240U))
                           || total < 128U || total > CP_WP_MAX_BYTES) {
                    st->wp_receiving = 0U;
                    st->wp_rev_ack_word = ((uint32_t)seq << 16) | 1U;
                    st->wp_rev_ack_pending = 1U;
                } else {
                    if (!st->wp_rx_buf) {
#ifdef HOST_TEST
                        st->wp_rx_buf = (uint8_t *)host_malloc(CP_WP_MAX_BYTES);
#else
                        st->wp_rx_buf = (uint8_t *)OEM_PVMALLOC(CP_WP_MAX_BYTES);
#endif
                    }
                    if (!st->wp_rx_buf) {
                        st->wp_receiving = 0U;
                        st->wp_rev_ack_word = ((uint32_t)seq << 16) | 2U;
                        st->wp_rev_ack_pending = 1U;
                    } else {
                        st->wp_cur_seq = seq;
                        st->wp_req_w = w;
                        st->wp_req_h = h;
                        st->wp_total_len = total;
                        st->wp_crc32 = crc;
                        st->wp_rx_got = 0U;
                        st->wp_receiving = 1U;
                    }
                }
            } else if (op == 1U && plen >= 6U) {
                uint32_t off = rd_le32(payload + 1U);
                uint32_t dlen = plen - 5U;
                if (st->wp_receiving && st->wp_rx_buf && cp_load_acq(&st->wp_cmd_pending) == 0U
                        && off == st->wp_rx_got && dlen <= (st->wp_total_len - off)) {
                    cp_memcpy(st->wp_rx_buf + off, payload + 5U, dlen);
                    st->wp_rx_got += dlen;
                } else {
                    st->wp_receiving = 0U;
                }
            } else if (op == 2U) {
                if (cp_load_acq(&st->wp_cmd_pending) != 0U) {
                    st->wp_receiving = 0U;
                    st->wp_rev_ack_word = ((uint32_t)st->wp_cur_seq << 16) | 3U;
                    st->wp_rev_ack_pending = 1U;
                } else if (st->wp_receiving && st->wp_rx_buf
                           && st->wp_rx_got == st->wp_total_len
                           && cp_crc32(st->wp_rx_buf, st->wp_total_len) == st->wp_crc32) {
                    st->wp_receiving = 0U;
                    cp_store_rel(&st->wp_cmd_pending, 1U);
                } else {
                    st->wp_receiving = 0U;
                    st->wp_rev_ack_word = ((uint32_t)st->wp_cur_seq << 16) | 1U;
                    st->wp_rev_ack_pending = 1U;
                }
            } else if (op == 3U && plen >= 4U) {
                uint16_t seq = rd_le16(payload + 1U);
                uint8_t th = payload[3U];
                if (cp_load_acq(&st->wp_cmd_pending) != 0U) {
                    st->wp_rev_ack_word = ((uint32_t)seq << 16) | 3U;
                    st->wp_rev_ack_pending = 1U;
                } else {
                    st->wp_receiving = 0U;
                    st->wp_cur_seq = seq;
                    cp_store_rel(&st->wp_clear_theme, (th == 1U) ? 1U : 2U);
                    cp_store_rel(&st->wp_cmd_pending, 2U);
                }
            }
        } else if (plen <= 2048U) {
            spsc_push(&st->ctrl_q, (uint8_t)sub, payload, (uint16_t)plen);
        }

        uint32_t rem = fill - (plen + 20U);
        if (rem > 0) cp_memmove_fwd(buf, buf + plen + 20U, rem);
        st->tcp_rx_fill = rem;
    }
}

#ifndef HOST_TEST
/* =====================================================================
 * FreeRTOS Tasks (TCP 10004 Control + UDP 10005 Video)
 * ===================================================================== */
static void cp_sockaddr_build(uint8_t *sa16, uint32_t ip_le, uint32_t port) {
    cp_memset(sa16, 0, 16U);
    sa16[2] = (uint8_t)(port >> 8);
    sa16[3] = (uint8_t)(port & 0xFFU);
    sa16[4] = (uint8_t)(ip_le & 0xFFU);
    sa16[5] = (uint8_t)((ip_le >> 8) & 0xFFU);
    sa16[6] = (uint8_t)((ip_le >> 16) & 0xFFU);
    sa16[7] = (uint8_t)((ip_le >> 24) & 0xFFU);
}

static void cp_udp_task(void *param);

static void cp_rev_task(void *param) {
    (void)param;
    /* Let AWTK, Vivante GPU, FreeRTOS-Plus-TCP, and CAN/MCU finish 100% of boot FIRST */
    OEM_VTASKDELAY(CP_INIT_DELAY_MS);

    cp_state_t *st = (cp_state_t *)0;
    while (!st) {
        st = (cp_state_t *)OEM_PVMALLOC(sizeof(cp_state_t));
        if (!st) OEM_VTASKDELAY(200U);
    }
    cp_memset(st, 0, sizeof(cp_state_t));

    uint8_t *rx = (uint8_t *)0;
    while (!rx) {
        rx = (uint8_t *)OEM_PVMALLOC(CP_TCP_RX_SIZE);
        if (!rx) OEM_VTASKDELAY(200U);
    }
    st->tcp_rx = rx;
    st->tcp_rx_cap = CP_TCP_RX_SIZE;
    cp_store_rel(&st->rev_enabled, 1U);
    cp_store_rel(&st->target_ip, CP_DEF_IP);
    cp_store_rel(&st->target_port, CP_DEF_TCP_PORT);
    st->sp_flags = SP_FLAG_LYRIC | SP_FLAG_TRIP;
    st->backoff_ms = CP_BACKOFF_MIN;

    spsc_init(&st->ctrl_q, st->ctrl_buf, CP_CTRL_Q_SIZE);
    spsc_init(&st->leg_q, st->leg_buf, CP_LEG_Q_SIZE);
    cp_mkframe24(st->hb_frame, 13U, CP_FW_VER);

    BARRIER();
    g_cp = st;

    /* Spawn dedicated UDP 10005 video task only AFTER state & IP stack are 100% ready */
    OEM_XTASKCREATE(cp_udp_task, "CPVid", 1024U, (void *)0, 1U, (void **)0);

    for (;;) {
        if (cp_stock_fota_active()) {
            /* OEM firmware upgrade in progress: keep the reverse link alive with heartbeats only. */
            if (st->tcp_sock) {
                cp_mkframe24(st->hb_frame, 13U, CP_FW_VER);
                if (OEM_FRT_SEND(st->tcp_sock, st->hb_frame, 24U, 0U) < 1) {
                    OEM_FRT_CLOSE(st->tcp_sock);
                    st->tcp_sock = (void *)0;
                    st->tcp_rx_fill = 0;
                }
            }
            OEM_VTASKDELAY(3000U);
            continue;
        }
        if (!st->rev_enabled) {
            if (st->tcp_sock) {
                OEM_FRT_CLOSE(st->tcp_sock);
                st->tcp_sock = (void *)0;
                st->tcp_rx_fill = 0;
            }
            OEM_VTASKDELAY(200U);
            continue;
        }

        if (!st->tcp_sock) {
            void *s = OEM_FRT_SOCKET(2, 1, 6); /* AF_INET, SOCK_STREAM, TCP */
            if (!s || s == (void *)(uintptr_t)-1) {
                OEM_VTASKDELAY(st->backoff_ms);
                st->backoff_ms = (st->backoff_ms * 2U > CP_BACKOFF_MAX) ? CP_BACKOFF_MAX : st->backoff_ms * 2U;
                continue;
            }
            uint32_t tmo = CP_RCV_TMO_MS;
            OEM_FRT_SETSOPT(s, 0, 0, &tmo, 4U); /* RCVTIMEO */
            tmo = CP_SND_TMO_MS;
            OEM_FRT_SETSOPT(s, 0, 1, &tmo, 4U); /* SNDTIMEO */

            uint8_t sa[16];
            cp_sockaddr_build(sa, st->target_ip, st->target_port);
            if (OEM_FRT_CONNECT(s, sa, 8U) != 0) {
                OEM_FRT_CLOSE(s);
                OEM_VTASKDELAY(st->backoff_ms);
                st->backoff_ms = (st->backoff_ms * 2U > CP_BACKOFF_MAX) ? CP_BACKOFF_MAX : st->backoff_ms * 2U;
                continue;
            }
            st->tcp_sock = s;
            st->tcp_rx_fill = 0;
            st->backoff_ms = CP_BACKOFF_MIN;
            st->idle_ticks = 0;
            /* Immediate heartbeat announcing v3.7 */
            cp_mkframe24(st->hb_frame, 13U, CP_FW_VER);
            if (OEM_FRT_SEND(s, st->hb_frame, 24U, 0U) < 1) {
                OEM_FRT_CLOSE(s);
                st->tcp_sock = (void *)0;
                continue;
            }
            /* Immediately push current OEM Day/Night state on connect so Follow-Car syncs at T=0 */
            uint32_t init_theme = cp_load_acq(&st->oem_theme_val);
            if (init_theme != 0U) {
                cp_store_rel(&st->oem_theme_pending, 0U);
                cp_mkframe24(st->oem_theme_frame, 25U, init_theme);
                if (OEM_FRT_SEND(s, st->oem_theme_frame, 24U, 0U) < 1) {
                    OEM_FRT_CLOSE(s);
                    st->tcp_sock = (void *)0;
                    continue;
                }
            }
        }

        /* Flush pending createAck from AWTK thread */
        if (cp_load_acq(&st->ack_pending)) {
            cp_store_rel(&st->ack_pending, 0U);
            if (OEM_FRT_SEND(st->tcp_sock, st->ack_frame, 24U, 0U) < 1) {
                OEM_FRT_CLOSE(st->tcp_sock);
                st->tcp_sock = (void *)0;
                st->tcp_rx_fill = 0;
                OEM_VTASKDELAY(CP_BACKOFF_MIN);
                continue;
            }
        }

        /* Flush pending OEM Day/Night state change (subtype 25) back to head unit */
        if (cp_load_acq(&st->oem_theme_pending)) {
            uint32_t th = cp_load_acq(&st->oem_theme_val);
            cp_store_rel(&st->oem_theme_pending, 0U);
            if (th != 0U) {
                cp_mkframe24(st->oem_theme_frame, 25U, th);
                if (OEM_FRT_SEND(st->tcp_sock, st->oem_theme_frame, 24U, 0U) < 1) {
                    OEM_FRT_CLOSE(st->tcp_sock);
                    st->tcp_sock = (void *)0;
                    st->tcp_rx_fill = 0;
                    OEM_VTASKDELAY(CP_BACKOFF_MIN);
                    continue;
                }
            }
        }

        /* Flush pending Video ACK/NACK (subtype 24) back to head unit */
        if (cp_load_acq(&st->vid_ack_pending)) {
            uint32_t vaw = cp_load_acq(&st->vid_ack_word);
            cp_store_rel(&st->vid_ack_pending, 0U);
            cp_mkframe24(st->vid_ack_frame, 24U, vaw);
            if (OEM_FRT_SEND(st->tcp_sock, st->vid_ack_frame, 24U, 0U) < 1) {
                OEM_FRT_CLOSE(st->tcp_sock);
                st->tcp_sock = (void *)0;
                st->tcp_rx_fill = 0;
                OEM_VTASKDELAY(CP_BACKOFF_MIN);
                continue;
            }
        }

        /* Flush pending Live Wallpaper ACK (subtype 26) back to head unit */
        if (cp_load_acq(&st->wp_ack_pending)) {
            uint32_t waw = cp_load_acq(&st->wp_ack_word);
            cp_store_rel(&st->wp_ack_pending, 0U);
            cp_mkframe24(st->wp_ack_frame, 26U, waw);
            if (OEM_FRT_SEND(st->tcp_sock, st->wp_ack_frame, 24U, 0U) < 1) {
                OEM_FRT_CLOSE(st->tcp_sock);
                st->tcp_sock = (void *)0;
                st->tcp_rx_fill = 0;
                OEM_VTASKDELAY(CP_BACKOFF_MIN);
                continue;
            }
        }
        if (st->wp_rev_ack_pending) {
            uint32_t waw = st->wp_rev_ack_word;
            st->wp_rev_ack_pending = 0U;
            cp_mkframe24(st->wp_ack_frame, 26U, waw);
            if (OEM_FRT_SEND(st->tcp_sock, st->wp_ack_frame, 24U, 0U) < 1) {
                OEM_FRT_CLOSE(st->tcp_sock);
                st->tcp_sock = (void *)0;
                st->tcp_rx_fill = 0;
                OEM_VTASKDELAY(CP_BACKOFF_MIN);
                continue;
            }
        }

        /* Flush pending native subpage state (subtype 27) back to head unit */
        if (cp_load_acq(&st->sp_state_pending)) {
            uint32_t sw = cp_load_acq(&st->sp_state_word);
            cp_store_rel(&st->sp_state_pending, 0U);
            cp_mkframe24(st->sp_state_frame, 27U, sw);
            if (OEM_FRT_SEND(st->tcp_sock, st->sp_state_frame, 24U, 0U) < 1) {
                OEM_FRT_CLOSE(st->tcp_sock);
                st->tcp_sock = (void *)0;
                st->tcp_rx_fill = 0;
                OEM_VTASKDELAY(CP_BACKOFF_MIN);
                continue;
            }
        }

        /* Flush pending trip/energy/charging snapshot (subtype 28, 52B frame) */
        if (cp_load_acq(&st->trip_tx_pending)) {
            uint8_t tbuf[60];
            cp_memcpy(tbuf, st->trip_tx_frame, 60U);
            cp_store_rel(&st->trip_tx_pending, 0U);
            if (OEM_FRT_SEND(st->tcp_sock, tbuf, 60U, 0U) < 1) {
                OEM_FRT_CLOSE(st->tcp_sock);
                st->tcp_sock = (void *)0;
                st->tcp_rx_fill = 0;
                OEM_VTASKDELAY(CP_BACKOFF_MIN);
                continue;
            }
        }

        if (st->tcp_rx_fill >= st->tcp_rx_cap) st->tcp_rx_fill = 0;
        int n = OEM_FRT_RECV(st->tcp_sock,
                             st->tcp_rx + st->tcp_rx_fill,
                             st->tcp_rx_cap - st->tcp_rx_fill, 0U);
        if (n < 0) {
            OEM_FRT_CLOSE(st->tcp_sock);
            st->tcp_sock = (void *)0;
            st->tcp_rx_fill = 0;
            OEM_VTASKDELAY(CP_BACKOFF_MIN);
            continue;
        }
        if (n == 0) {
            /* Short idle timeout (200ms) -> send heartbeat every 3s, loop flushes ACK/NACK immediately */
            if (++st->idle_ticks >= CP_HB_IDLE_TICKS) {
                st->idle_ticks = 0;
                st->hb_cnt++;
                cp_mkframe24(st->hb_frame, 13U, CP_FW_VER);
                if (OEM_FRT_SEND(st->tcp_sock, st->hb_frame, 24U, 0U) < 1) {
                    OEM_FRT_CLOSE(st->tcp_sock);
                    st->tcp_sock = (void *)0;
                    st->tcp_rx_fill = 0;
                    OEM_VTASKDELAY(CP_BACKOFF_MIN);
                }
            }
            continue;
        }
        st->idle_ticks = 0;
        st->tcp_rx_fill += (uint32_t)n;
        cp_parse_tcp_frames(st);
        if (++st->rx_pkt_cnt >= 16U) {
            st->rx_pkt_cnt = 0;
            cp_mkframe24(st->hb_frame, 13U, CP_FW_VER);
            if (OEM_FRT_SEND(st->tcp_sock, st->hb_frame, 24U, 0U) < 1) {
                OEM_FRT_CLOSE(st->tcp_sock);
                st->tcp_sock = (void *)0;
                st->tcp_rx_fill = 0;
                OEM_VTASKDELAY(CP_BACKOFF_MIN);
            }
        }
    }
}

static void cp_udp_task(void *param) {
    (void)param;
    cp_state_t *st = g_cp;
    while (!st) { OEM_VTASKDELAY(100U); st = g_cp; }

    OEM_VTASKDELAY(CP_INIT_DELAY_MS + 300U);

    uint8_t *pkt = st->udp_pkt_buf;
    uint8_t src_sa[16];
    for (;;) {
        void *s = OEM_FRT_SOCKET(2, 2, 17); /* AF_INET, SOCK_DGRAM, IPPROTO_UDP */
        if (!s || s == (void *)(uintptr_t)-1) {
            OEM_VTASKDELAY(1000U);
            continue;
        }
        uint32_t tmo = 2000U;
        OEM_FRT_SETSOPT(s, 0, 0, &tmo, 4U);

        uint8_t bind_sa[16];
        cp_sockaddr_build(bind_sa, 0U, CP_DEF_UDP_PORT);
        if (OEM_FRT_BIND(s, bind_sa, 8U) != 0) {
            OEM_FRT_CLOSE(s);
            OEM_VTASKDELAY(1000U);
            continue;
        }

        for (;;) {
            uint32_t slen = 8U;
            cp_memset(src_sa, 0, sizeof(src_sa));
            int n = OEM_FRT_RECVFROM(s, pkt, sizeof(st->udp_pkt_buf), 0U, src_sa, &slen);
            if (n == CP_FRT_EAGAIN || n == 0) {
                /* Normal recv timeout: NEVER close/rebind socket! */
                continue;
            }
            if (n < 0) break; /* Fatal socket error -> recreate */
            if (!cp_load_acq(&st->rev_enabled) || cp_load_acq(&st->stream_mode) == 0U
                    || cp_stock_fota_active()) {
                continue;
            }
            /* Defense in depth: only accept UDP video from the authorized head unit IP */
            uint32_t src_ip = rd_le32(src_sa + 4U);
            if (src_ip != cp_load_acq(&st->target_ip)) {
                continue;
            }
            cp_handle_udp_packet(st, pkt, (uint32_t)n);
        }
        OEM_FRT_CLOSE(s);
        OEM_VTASKDELAY(500U);
    }
}

/* =====================================================================
 * Hook #2 Boot Entry (runs once inside vTaskStartScheduler)
 * Minimal & identical to proven boot contract: ONLY creates CPRev task!
 * Zero large mallocs before scheduler & OEM drivers finish booting.
 * ===================================================================== */
void cp_boot_init(void) {
    OEM_XTASKCREATE(cp_rev_task, "CPRev", 1024U, (void *)0, 1U, (void **)0);
}
#endif /* !HOST_TEST */
