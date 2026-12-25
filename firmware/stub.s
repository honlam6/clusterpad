.syntax unified
.arm
.text

.equ STUB_VA, 0x20289700
.equ DISPATCH_RET, 0x2008f7a0
.equ SCHED_BACK, 0x200524d0

/* AWTK widget helpers (verified in analysis/app.asm) */
.equ LOOK_A,      0x2014cbf8
.equ LOOK_B,      0x2014d1e8
.equ WIDGET_FIND, 0x20150e50
.equ W_SETTEXT,   0x2014f32c
.equ W_SETVIS,    0x2015108c
.equ W_SETSTYLE,  0x20159cd4
.equ IMG_SET,     0x201b429c
.equ W_INVAL,     0x20157358

/* FreeRTOS kernel + FreeRTOS-Plus-TCP (verified in analysis/app.asm) */
.equ XTASKCREATE, 0x20051d98
.equ VTASKDELAY,  0x200521b8
.equ PVMALLOC,    0x200516c0
.equ PVFREE,      0x20051898
.equ MEMCPY,      0x2004d0a0
.equ FRT_SOCKET,  0x200b4b84
.equ FRT_CONNECT, 0x200b5e28
.equ FRT_RECV,    0x200b60ac
.equ FRT_SEND,    0x200b63b8
.equ FRT_CLOSE,   0x200b548c
.equ FRT_SETSOPT, 0x200b5690

/* Reverse-channel state block layout (320 bytes, fully zeroed on init) */
.equ ST_SOCK,     0
.equ ST_ENA,      4
.equ ST_PORT,     8
.equ ST_IP,       12              /* LE memory bytes: C0 A8 02 63 = 192.168.2.99 */
.equ ST_HBCNT,    16
.equ ST_FILL,     20
.equ ST_BUFP,     24
.equ ST_HBP,      28
.equ ST_SCRATCH,  32
.equ ST_ALLOC,    36
.equ ST_SOCKADDR, 40              /* 16 bytes: 40..55 */
.equ ST_VCAP,     56
.equ ST_BM,       60
.equ ST_NAMES,    64              /* 8 slots x 24 bytes = 192 bytes: 64..255 */
.equ NAMESLOT,    24
.equ HBOFF,       256             /* 24 bytes: 256..279 */
.equ ACKOFF,      280             /* 24 bytes: 280..303 */
.equ ST_BM_BYTES, 304             /* allocated RGB565 bitmap byte capacity */
.equ ST_BACKOFF,  308             /* reconnect backoff ticks (500..4000) */
.equ ST_RX_CNT,   312             /* rx packet counter for periodic hb under load */
.equ ST_SIZE,     320
.equ MAXFRAME,    1400000

/* Streaming mirror */
.equ BM_CREATE,   0x200a48cc      /* bitmap_create_ex(w,h,line_length,fmt) */
.equ MGR_GET,     0x200aa0e8      /* image_manager() */
.equ IMG_MGR_ADD, 0x200aa2cc      /* image_manager_add(m, name, bitmap) */
.equ STREAM_FMT,  5               /* RGB565 */
.equ MAX_STREAM_W, 1280
.equ MAX_STREAM_H, 480

/* Defaults: head unit 192.168.2.99:10004 (same word as OEM 0x2008d0b4) */
.equ DEF_PORT,    10004
.equ DEF_IP,      0x6302a8c0      /* bytes in LE memory: C0 A8 02 63 = 192.168.2.99 */
.equ INIT_DELAY,  1500            /* wait 1.5s for IP stack & AWTK init */
.equ RCV_TMO_MS,  3000            /* 3s idle -> send heartbeat (app timeout 15s) */
.equ SND_TMO_MS,  3000            /* prevent stalled send from hanging task */
.equ BACKOFF_MIN, 500
.equ BACKOFF_MAX, 4000
.equ FW_VER,      0x43500211      /* magic 'CP' 0x4350 + major 0x02 + minor 0x11 = v2.17 (old firmware seq can never collide) */

stub_start:
/* ------------------------------------------------------------------
 * cmd 114 dispatcher hook (0x2008EC80): r8=subtype, r6=payload, r7=len
 * ------------------------------------------------------------------ */
hook114:
    bl      process_frame
done:
    b       DISPATCH_RET

/* ------------------------------------------------------------------
 * Shared helper: find_widget(r0 = 1-based widget id) -> r0 = widget* or 0.
 * Preserves r4-r11.
 * ------------------------------------------------------------------ */
find_widget:
    push    {r4, lr}
    sub     r0, r0, #1
    cmp     r0, #(NNAMES - 1)
    bhi     fw_none
    ldr     r1, =names_table
    ldr     r4, [r1, r0, lsl #2]
    ldr     r12, =LOOK_A
    blx     r12
    ldr     r12, =LOOK_B
    blx     r12
    cmp     r0, #0
    beq     fw_none
    mov     r2, #1
    mov     r1, r4
    ldr     r12, =WIDGET_FIND
    blx     r12
    pop     {r4, pc}
fw_none:
    mov     r0, #0
    pop     {r4, pc}

/* ------------------------------------------------------------------
 * Shared helper: apply_geom(r0 = widget*, r1 = ptr to [i16 x,y,w,h]).
 * -1 skips move, <=0 skips resize. Clamps coords to [-2000,2000] and
 * size to [1,1280]x[1,480]. Preserves r4-r11.
 * ------------------------------------------------------------------ */
apply_geom:
    push    {r4, r5, lr}
    mov     r4, r0
    mov     r5, r1
    /* Invalidate the old rect before moving/resizing so the cluster never
     * leaves a ghost of the previous text/card position. */
    ldr     r12, =W_INVAL
    blx     r12
    ldrsh   r2, [r5]
    cmn     r2, #1
    beq     ag_y
    ldr     r3, =2000
    cmp     r2, r3
    movgt   r2, r3
    rsb     r3, r3, #0
    cmp     r2, r3
    movlt   r2, r3
    str     r2, [r4]                /* widget->x (int32_t @ +0x00, verified 0x201573f4) */
ag_y:
    ldrsh   r2, [r5, #2]
    cmn     r2, #1
    beq     ag_w
    ldr     r3, =2000
    cmp     r2, r3
    movgt   r2, r3
    rsb     r3, r3, #0
    cmp     r2, r3
    movlt   r2, r3
    str     r2, [r4, #4]            /* widget->y (int32_t @ +0x04) */
ag_w:
    ldrsh   r2, [r5, #4]
    cmp     r2, #0
    ble     ag_h
    ldr     r3, =MAX_STREAM_W
    cmp     r2, r3
    movgt   r2, r3
    str     r2, [r4, #8]            /* widget->w (int32_t @ +0x08) */
ag_h:
    ldrsh   r2, [r5, #6]
    cmp     r2, #0
    ble     ag_done
    ldr     r3, =MAX_STREAM_H
    cmp     r2, r3
    movgt   r2, r3
    str     r2, [r4, #0xc]          /* widget->h (int32_t @ +0x0c) */
ag_done:
    pop     {r4, r5, pc}

/* ------------------------------------------------------------------
 * Shared frame core. r8 = subtype (1..8), r6 = payload, r7 = len.
 * Preserves r4-r11. Fully bounds-checked.
 * ------------------------------------------------------------------ */
process_frame:
    push    {r4, r5, lr}
    sub     r0, r8, #1
    cmp     r0, #7
    bhi     pf_done
    cmp     r7, #1
    blt     pf_done
    cmp     r6, #0
    beq     pf_done
    ldrb    r0, [r6]
    sub     r1, r0, #1
    cmp     r1, #(NNAMES - 1)
    bhi     pf_done

    sub     r3, r7, #1
    cmp     r3, #255
    movgt   r3, #255
    sub     sp, sp, #264
    mov     r4, sp
    add     r1, r6, #1
    mov     r0, #0
copy_loop:
    cmp     r0, r3
    bge     copy_done
    ldrb    r2, [r1, r0]
    strb    r2, [r4, r0]
    add     r0, r0, #1
    b       copy_loop
copy_done:
    mov     r1, #0
    strb    r1, [r4, r3]
    strb    r3, [r4, #256]          /* preserve copied_len across find_widget */

    ldrb    r0, [r6]
    bl      find_widget
    cmp     r0, #0
    beq     cleanup
    mov     r5, r0

    cmp     r8, #1
    bne     not1
    mov     r1, r4
    ldr     r12, =W_SETTEXT
    blx     r12
    b       refresh
not1:
    cmp     r8, #2
    bne     not2
    ldrb    r1, [r4]
    cmp     r1, #'1'
    moveq   r1, #1
    movne   r1, #0
    ldr     r12, =W_SETVIS
    blx     r12
    b       refresh
not2:
    cmp     r8, #3
    bne     not3
    ldr     r1, =style_text_color
    mov     r2, r4
    ldr     r12, =W_SETSTYLE
    blx     r12
    b       refresh
not3:
    cmp     r8, #4
    bne     not4
    mov     r1, r4
    ldr     r12, =IMG_SET
    blx     r12
    b       refresh
not4:
    cmp     r8, #5
    bne     not5
    ldr     r1, =style_bg_color
    mov     r2, r4
    ldr     r12, =W_SETSTYLE
    blx     r12
    b       refresh
not5:
    cmp     r8, #6
    bne     not6
    ldr     r1, =style_border_color
    mov     r2, r4
    ldr     r12, =W_SETSTYLE
    blx     r12
    b       refresh
not6:
    cmp     r8, #7
    bne     not7
    /* Bounded search for key\0value\0 separator inside [r4, r4+saved_len] */
    ldrb    r3, [r4, #256]
    mov     r1, r4
    mov     r2, r4
    add     r0, r4, r3
find_sep:
    cmp     r2, r0
    bge     cleanup
    ldrb    r3, [r2]
    cmp     r3, #0
    addne   r2, r2, #1
    bne     find_sep
    add     r2, r2, #1
    cmp     r2, r0
    bgt     cleanup
    mov     r0, r5
    ldr     r12, =W_SETSTYLE
    blx     r12
    b       refresh
not7:
    cmp     r7, #9
    blt     cleanup
    mov     r0, r5
    mov     r1, r4
    bl      apply_geom
refresh:
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
cleanup:
    add     sp, sp, #264
pf_done:
    pop     {r4, r5, pc}

/* ------------------------------------------------------------------
 * One-shot task spawn from vTaskStartScheduler (0x200524CC).
 * Preserves all caller regs; replays displaced `str r0, [r5]`.
 * ------------------------------------------------------------------ */
rev_init:
    push    {r0, r1, r2, r3, r12, lr}
    sub     sp, sp, #8
    mov     r0, #1
    str     r0, [sp]                /* uxPriority = 1 */
    mov     r0, #0
    str     r0, [sp, #4]            /* pxCreatedTask = NULL */
    ldr     r0, =rev_task
    ldr     r1, =tname
    mov     r2, #1024               /* 1024 words = 4096 bytes stack headroom */
    mov     r3, #0
    ldr     r12, =XTASKCREATE
    blx     r12
    add     sp, sp, #8
    pop     {r0, r1, r2, r3, r12, lr}
    str     r0, [r5]
    ldr     r12, =SCHED_BACK
    bx      r12
    .ltorg

/* ------------------------------------------------------------------
 * Reverse-channel client task. r4 = state block.
 * Connects directly to 192.168.2.99:10004 (LE bytes C0 A8 02 63).
 * ------------------------------------------------------------------ */
rev_task:
    push    {r4, r5, r6, r7, r8, lr}
rt_alloc:
    ldr     r0, =ST_SIZE
    ldr     r12, =PVMALLOC
    blx     r12
    cmp     r0, #0
    bne     rt_got
    mov     r0, #200
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_alloc
rt_got:
    mov     r4, r0
    /* Zero the ENTIRE ST_SIZE (320 bytes) */
    mov     r1, r4
    mov     r2, #0
    mov     r3, #0
rt_zero:
    str     r3, [r1], #4
    add     r2, r2, #4
    cmp     r2, #ST_SIZE
    blt     rt_zero

    mov     r0, #1
    str     r0, [r4, #ST_ENA]
    ldr     r0, =DEF_PORT
    str     r0, [r4, #ST_PORT]
    ldr     r0, =DEF_IP
    str     r0, [r4, #ST_IP]
    ldr     r0, =BACKOFF_MIN
    str     r0, [r4, #ST_BACKOFF]
    add     r0, r4, #HBOFF
    str     r0, [r4, #ST_HBP]
    mov     r1, #13
    mov     r2, #4
    bl      mkframe

rt_vbuf:
    mov     r0, #2048
    ldr     r12, =PVMALLOC
    blx     r12
    cmp     r0, #0
    bne     rt_vbuf_ok
    mov     r0, #200
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_vbuf
rt_vbuf_ok:
    str     r0, [r4, #ST_BUFP]
    mov     r1, #2048
    str     r1, [r4, #ST_VCAP]

    /* Wait for FreeRTOS-Plus-TCP & AWTK initialization */
    ldr     r0, =INIT_DELAY
    ldr     r12, =VTASKDELAY
    blx     r12

rt_loop:
    ldr     r0, [r4, #ST_ENA]
    cmp     r0, #0
    bne     rt_ena
    ldr     r0, [r4, #ST_SOCK]
    cmp     r0, #0
    beq     rt_slp
    cmn     r0, #1
    beq     rt_slp_clr
    ldr     r12, =FRT_CLOSE
    blx     r12
rt_slp_clr:
    mov     r0, #0
    str     r0, [r4, #ST_SOCK]
    str     r0, [r4, #ST_FILL]
rt_slp:
    mov     r0, #200
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_loop

rt_ena:
    ldr     r0, [r4, #ST_SOCK]
    cmp     r0, #0
    bne     rt_recv

    mov     r0, #2                  /* AF_INET */
    mov     r1, #1                  /* SOCK_STREAM */
    mov     r2, #6                  /* IPPROTO_TCP */
    ldr     r12, =FRT_SOCKET
    blx     r12
    cmp     r0, #0
    beq     rt_fail
    cmn     r0, #1
    beq     rt_fail
    mov     r5, r0

    /* RCVTIMEO (opt 0) = 3000ms, SNDTIMEO (opt 1) = 3000ms */
    sub     sp, sp, #8
    mov     r3, #4
    str     r3, [sp]
    ldr     r3, =RCV_TMO_MS
    str     r3, [r4, #ST_SCRATCH]
    mov     r0, r5
    mov     r1, #0
    mov     r2, #0
    add     r3, r4, #ST_SCRATCH
    ldr     r12, =FRT_SETSOPT
    blx     r12
    ldr     r3, =SND_TMO_MS
    str     r3, [r4, #ST_SCRATCH]
    mov     r0, r5
    mov     r1, #0
    mov     r2, #1
    add     r3, r4, #ST_SCRATCH
    ldr     r12, =FRT_SETSOPT
    blx     r12
    add     sp, sp, #8

    /* sockaddr_in: [0..1]=0, [2..3]=port BE, [4..7]=IPv4 network order, [8..15]=0
     * ST_IP holds 0x6302a8c0 -> bytes C0, A8, 02, 63 = 192.168.2.99 (LSB first!) */
    add     r0, r4, #ST_SOCKADDR
    mov     r1, #0
    str     r1, [r0]
    str     r1, [r0, #4]
    str     r1, [r0, #8]
    str     r1, [r0, #12]
    ldr     r2, [r4, #ST_PORT]
    mov     r3, r2, lsr #8
    strb    r3, [r0, #2]
    strb    r2, [r0, #3]
    ldr     r2, [r4, #ST_IP]
    strb    r2, [r0, #4]            /* 192 (0xC0) */
    mov     r3, r2, lsr #8
    strb    r3, [r0, #5]            /* 168 (0xA8) */
    mov     r3, r2, lsr #16
    strb    r3, [r0, #6]            /* 2   (0x02) */
    mov     r3, r2, lsr #24
    strb    r3, [r0, #7]            /* 99  (0x63) */

    mov     r0, r5
    add     r1, r4, #ST_SOCKADDR
    mov     r2, #8
    ldr     r12, =FRT_CONNECT
    blx     r12
    cmp     r0, #0
    beq     rt_conn
    mov     r0, r5
    ldr     r12, =FRT_CLOSE
    blx     r12

rt_fail:
    ldr     r0, [r4, #ST_BACKOFF]
    lsl     r1, r0, #1
    ldr     r2, =BACKOFF_MAX
    cmp     r1, r2
    movgt   r1, r2
    str     r1, [r4, #ST_BACKOFF]
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_loop

rt_conn:
    str     r5, [r4, #ST_SOCK]
    mov     r0, #0
    str     r0, [r4, #ST_FILL]
    ldr     r0, =BACKOFF_MIN
    str     r0, [r4, #ST_BACKOFF]
    b       rt_send_hb              /* send immediate heartbeat on connect */

rt_recv:
    ldr     r1, [r4, #ST_BUFP]
    ldr     r6, [r4, #ST_FILL]
    ldr     r2, [r4, #ST_VCAP]
    subs    r2, r2, r6
    bgt     rt_do_recv
    mov     r6, #0
    str     r6, [r4, #ST_FILL]
    ldr     r2, [r4, #ST_VCAP]
rt_do_recv:
    ldr     r0, [r4, #ST_SOCK]
    add     r1, r1, r6
    mov     r3, #0
    ldr     r12, =FRT_RECV
    blx     r12
    cmp     r0, #0
    blt     rt_dead
    beq     rt_send_hb
    ldr     r1, [r4, #ST_FILL]
    add     r1, r1, r0
    str     r1, [r4, #ST_FILL]
    bl      parse_frames
    ldr     r0, [r4, #ST_RX_CNT]
    add     r0, r0, #1
    cmp     r0, #8
    movge   r0, #0
    str     r0, [r4, #ST_RX_CNT]
    bge     rt_send_hb
    b       rt_loop

rt_send_hb:
    ldr     r1, [r4, #ST_HBCNT]
    add     r0, r1, #1
    str     r0, [r4, #ST_HBCNT]
    ldr     r2, [r4, #ST_HBP]
    ldr     r1, =FW_VER
    str     r1, [r2, #16]           /* heartbeat payload = firmware version (legacy = 0) */
    ldr     r0, [r4, #ST_SOCK]
    mov     r1, r2
    mov     r2, #24
    mov     r3, #0
    ldr     r12, =FRT_SEND
    blx     r12
    cmp     r0, #1
    blt     rt_dead
    b       rt_loop

rt_dead:
    ldr     r0, [r4, #ST_SOCK]
    cmp     r0, #0
    beq     rt_dead_clr
    cmn     r0, #1
    beq     rt_dead_clr
    ldr     r12, =FRT_CLOSE
    blx     r12
rt_dead_clr:
    mov     r0, #0
    str     r0, [r4, #ST_SOCK]
    str     r0, [r4, #ST_FILL]
    ldr     r0, =BACKOFF_MIN
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_loop
    .ltorg

/* ------------------------------------------------------------------
 * subtype 9: activate a spare widget slot (ids 15-22).
 * r0 = payload [u16 reqId][u8 parent][u8 type][i16 x][y][w][h][name\0]
 * r1 = len, r4 = state. Replies with subtype-12 ack frame.
 * ------------------------------------------------------------------ */
rev_create:
    push    {r4-r11, lr}
    add     r10, r0, #12            /* name ptr */
    cmp     r1, #13
    blt     rc_fail
    ldrb    r7, [r0, #3]            /* typeCode: 1=label 2=view 3=image */
    cmp     r7, #1
    beq     rc_t1
    cmp     r7, #2
    beq     rc_t2
    cmp     r7, #3
    beq     rc_t3
    b       rc_fail
rc_t1:
    mov     r8, #15
    mov     r9, #5
    b       rc_scan
rc_t2:
    mov     r8, #20
    mov     r9, #1
    b       rc_scan
rc_t3:
    mov     r8, #21
    mov     r9, #2
rc_scan:
    /* pass 1: idempotent replay if name already bound */
    mov     r5, r8
    mov     r11, r9
rc_mloop:
    mov     r0, #1
    sub     r1, r5, #15
    mov     r2, r0, lsl r1
    ldr     r3, [r4, #ST_ALLOC]
    tst     r3, r2
    beq     rc_mnext
    add     r0, r4, #ST_NAMES
    mov     r2, #NAMESLOT
    mla     r0, r1, r2, r0
    mov     r1, r10
    bl      streq
    cmp     r0, #0
    bne     rc_have_id
rc_mnext:
    add     r5, r5, #1
    subs    r11, r11, #1
    bne     rc_mloop

    /* pass 2: first free slot */
    mov     r5, r8
    mov     r11, r9
rc_floop:
    mov     r0, #1
    sub     r1, r5, #15
    mov     r2, r0, lsl r1
    ldr     r3, [r4, #ST_ALLOC]
    tst     r3, r2
    beq     rc_claim_id
    add     r5, r5, #1
    subs    r11, r11, #1
    bne     rc_floop
    mov     r7, #2                  /* status: no free slot */
    mov     r8, #0
    b       rc_ack

rc_have_id:
    mov     r8, r5
    mov     r0, r5
    bl      find_widget
    cmp     r0, #0
    beq     rc_fail
    mov     r5, r0
    b       rc_have

rc_claim_id:
    mov     r8, r5                  /* save chosen slot id BEFORE clobbering r5 */
    mov     r0, r5
    bl      find_widget
    cmp     r0, #0
    beq     rc_fail
    mov     r5, r0
    mov     r0, #1
    sub     r1, r8, #15
    mov     r2, r0, lsl r1
    ldr     r3, [r4, #ST_ALLOC]
    orr     r3, r3, r2
    str     r3, [r4, #ST_ALLOC]
    add     r0, r4, #ST_NAMES
    mov     r2, #NAMESLOT
    mla     r0, r1, r2, r0
    mov     r1, r10
    bl      name_copy

rc_have:
    mov     r0, r5
    sub     r1, r10, #8
    bl      apply_geom
    mov     r0, r5
    mov     r1, #1
    ldr     r12, =W_SETVIS
    blx     r12
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
    mov     r7, #0
    b       rc_ack

rc_fail:
    mov     r7, #1
    mov     r8, #0

rc_ack:
    ldr     r0, =ACKOFF
    add     r0, r0, r4
    mov     r1, #12
    mov     r2, #4
    bl      mkframe
    ldr     r3, =ACKOFF
    add     r3, r3, r4
    add     r3, r3, #16
    ldrb    r0, [r10, #-12]
    strb    r0, [r3]
    ldrb    r0, [r10, #-11]
    strb    r0, [r3, #1]
    strb    r7, [r3, #2]
    strb    r8, [r3, #3]
    ldr     r0, [r4, #ST_SOCK]
    cmp     r0, #0
    beq     rc_done
    ldr     r1, =ACKOFF
    add     r1, r1, r4
    mov     r2, #24
    mov     r3, #0
    ldr     r12, =FRT_SEND
    blx     r12
rc_done:
    pop     {r4-r11, pc}

/* ------------------------------------------------------------------
 * subtype 14: release a dynamic slot (payload [u8 id]).
 * ------------------------------------------------------------------ */
rev_free:
    push    {r4-r7, lr}
    ldrb    r5, [r0]
    sub     r1, r5, #15
    cmp     r1, #7
    bhi     rf_out
    mov     r0, #1
    mov     r2, r0, lsl r1
    ldr     r3, [r4, #ST_ALLOC]
    tst     r3, r2
    beq     rf_out
    bics    r3, r3, r2
    str     r3, [r4, #ST_ALLOC]
    add     r0, r4, #ST_NAMES
    mov     r2, #NAMESLOT
    mla     r0, r1, r2, r0
    mov     r1, #0
    strb    r1, [r0]
    mov     r0, r5
    bl      find_widget
    cmp     r0, #0
    beq     rf_out
    mov     r5, r0
    mov     r1, #0
    ldr     r12, =W_SETVIS
    blx     r12
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
rf_out:
    pop     {r4-r7, pc}

/* ------------------------------------------------------------------
 * Grow frame buffer to hold at least r0 bytes (capped at MAXFRAME+20).
 * ------------------------------------------------------------------ */
grow_buf:
    push    {r4-r8, lr}
    ldr     r1, =MAXFRAME
    add     r1, r1, #20
    cmp     r0, r1
    bhi     gb_fail
    ldr     r2, [r4, #ST_VCAP]
    lsl     r2, r2, #1
    cmp     r0, r2
    movgt   r2, r0
    cmp     r2, r1
    movgt   r2, r1
    add     r2, r2, #3
    bic     r2, r2, #3
    mov     r8, r2
    ldr     r6, [r4, #ST_BUFP]
    mov     r0, r2
    ldr     r12, =PVMALLOC
    blx     r12
    cmp     r0, #0
    beq     gb_fail
    mov     r7, r0
    ldr     r2, [r4, #ST_FILL]
    mov     r1, r6
    ldr     r12, =MEMCPY
    blx     r12
    str     r8, [r4, #ST_VCAP]
    str     r7, [r4, #ST_BUFP]
    mov     r0, r6
    ldr     r12, =PVFREE
    blx     r12
gb_fail:
    pop     {r4-r8, pc}

/* ------------------------------------------------------------------
 * subtype 20: video frame blit (bounds-checked against allocated bitmap).
 * ------------------------------------------------------------------ */
rev_stream:
    push    {r4-r8, r10, lr}
    mov     r10, r0
    mov     r8, r1
    cmp     r1, #5
    blt     rs_out
    ldrb    r7, [r10]
    cmp     r7, #STREAM_FMT
    bne     rs_out
    ldrb    r2, [r10, #1]
    ldrb    r3, [r10, #2]
    orr     r2, r2, r3, lsl #8
    ldrb    r3, [r10, #3]
    ldrb    r5, [r10, #4]
    orr     r3, r3, r5, lsl #8
    cmp     r2, #1
    blt     rs_out
    ldr     r0, =MAX_STREAM_W
    cmp     r2, r0
    bgt     rs_out
    cmp     r3, #1
    blt     rs_out
    ldr     r0, =MAX_STREAM_H
    cmp     r3, r0
    bgt     rs_out
    ldr     r6, [r4, #ST_BM]
    cmp     r6, #0
    bne     rs_have
    mul     r5, r2, r3
    lsl     r5, r5, #1
    mov     r0, r2
    mov     r1, r3
    lsl     r2, r2, #1
    mov     r3, r7
    ldr     r12, =BM_CREATE
    blx     r12
    cmp     r0, #0
    beq     rs_out
    mov     r6, r0
    str     r6, [r4, #ST_BM]
    str     r5, [r4, #ST_BM_BYTES]
    ldr     r12, =MGR_GET
    blx     r12
    cmp     r0, #0
    beq     rs_out
    ldr     r1, =sname
    mov     r2, r6
    ldr     r12, =IMG_MGR_ADD
    blx     r12
rs_have:
    ldr     r0, [r6, #0x14]
    cmp     r0, #0
    beq     rs_out
    ldr     r2, [r4, #ST_BM_BYTES]
    cmp     r2, #0
    beq     rs_out
    sub     r3, r8, #5
    cmp     r3, r2
    movlo   r2, r3
    add     r1, r10, #5
    ldr     r12, =MEMCPY
    blx     r12
    mov     r0, #24
    bl      find_widget
    cmp     r0, #0
    beq     rs_out
    mov     r5, r0
    ldr     r1, =sname
    ldr     r12, =IMG_SET
    blx     r12
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
rs_out:
    pop     {r4-r8, r10, pc}

/* ------------------------------------------------------------------
 * subtype 21: stream surface on/off.
 * ------------------------------------------------------------------ */
rev_streamctl:
    push    {r4-r7, lr}
    ldrb    r7, [r0]
    mov     r0, #24
    bl      find_widget
    cmp     r0, #0
    beq     rsc_out
    mov     r5, r0
    cmp     r7, #1
    bne     rsc_off
    ldr     r1, =sname
    ldr     r12, =IMG_SET
    blx     r12
    mov     r0, r5
    mov     r1, #1
    ldr     r12, =W_SETVIS
    blx     r12
    /* hide lyric box (12) and nav card (9) while mirroring */
    mov     r0, #12
    bl      find_widget
    cmp     r0, #0
    movne   r1, #0
    ldrne   r12, =W_SETVIS
    blxne   r12
    mov     r0, #9
    bl      find_widget
    cmp     r0, #0
    movne   r1, #0
    ldrne   r12, =W_SETVIS
    blxne   r12
    b       rsc_inv
rsc_off:
    mov     r1, #0
    ldr     r12, =W_SETVIS
    blx     r12
rsc_inv:
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
rsc_out:
    pop     {r4-r7, pc}
    .ltorg

/* Frame builder: r0=buf, r1=subtype, r2=len; clobbers r3/r12 */
mkframe:
    mov     r3, #0xFF
    strb    r3, [r0]
    mov     r3, #0x5A
    strb    r3, [r0, #1]
    mov     r3, #0xFF
    strb    r3, [r0, #2]
    mov     r3, #0xA5
    strb    r3, [r0, #3]
    mov     r3, #0x72
    str     r3, [r0, #4]
    str     r1, [r0, #8]
    str     r2, [r0, #12]
    add     r3, r0, #16
    add     r3, r3, r2
    mov     r12, #0xFF
    strb    r12, [r3]
    mov     r12, #0xA5
    strb    r12, [r3, #1]
    mov     r12, #0xFF
    strb    r12, [r3, #2]
    mov     r12, #0x5A
    strb    r12, [r3, #3]
    bx      lr

/* C-string equality: r0/r1 = strings, returns r0 = 1/0 */
streq:
    push    {r2, r3, lr}
sq_l:
    ldrb    r2, [r0], #1
    ldrb    r3, [r1], #1
    cmp     r2, r3
    bne     sq_ne
    cmp     r2, #0
    beq     sq_eq
    b       sq_l
sq_ne:
    mov     r0, #0
    pop     {r2, r3, pc}
sq_eq:
    mov     r0, #1
    pop     {r2, r3, pc}

/* Bounded copy: r0=dst, r1=src; copies until NUL or NAMESLOT-1 bytes */
name_copy:
    mov     r2, #0
nc_l:
    ldrb    r3, [r1, r2]
    cmp     r3, #0
    beq     nc_done
    strb    r3, [r0, r2]
    add     r2, r2, #1
    cmp     r2, #(NAMESLOT - 1)
    blt     nc_l
nc_done:
    mov     r3, #0
    strb    r3, [r0, r2]
    bx      lr

/* ------------------------------------------------------------------
 * Drain inbound bytes into complete verified cmd-114 frames and dispatch.
 * r4 = state. Preserves r4.
 * ------------------------------------------------------------------ */
parse_frames:
    push    {r5, r6, r7, r8, lr}
pf_loop:
    ldr     r5, [r4, #ST_FILL]
    cmp     r5, #4
    blt     pf_ret
    ldr     r6, [r4, #ST_BUFP]
    mov     r7, #0
pf_scan:
    add     r0, r7, #4
    cmp     r0, r5
    bgt     pf_none
    add     r8, r6, r7
    ldrb    r0, [r8]
    cmp     r0, #0xFF
    bne     pf_scan2
    ldrb    r0, [r8, #1]
    cmp     r0, #0x5A
    bne     pf_scan2
    ldrb    r0, [r8, #2]
    cmp     r0, #0xFF
    bne     pf_scan2
    ldrb    r0, [r8, #3]
    cmp     r0, #0xA5
    beq     pf_found
pf_scan2:
    add     r7, r7, #1
    b       pf_scan
pf_none:
    cmp     r5, #3
    bls     pf_ret
    sub     r1, r5, #3
    add     r1, r6, r1
    mov     r0, r6
    mov     r2, #3
    bl      xmemcpy
    mov     r0, #3
    str     r0, [r4, #ST_FILL]
pf_ret:
    pop     {r5, r6, r7, r8, pc}
pf_found:
    cmp     r7, #0
    beq     pf_hdr
    mov     r0, r6
    add     r1, r6, r7
    sub     r2, r5, r7
    bl      xmemcpy
    sub     r5, r5, r7
    str     r5, [r4, #ST_FILL]
pf_hdr:
    cmp     r5, #20
    blt     pf_ret
    /* Verify frame type == 0x00000072 (LE) */
    ldrb    r0, [r6, #4]
    cmp     r0, #0x72
    bne     pf_drop4
    ldrb    r0, [r6, #5]
    ldrb    r1, [r6, #6]
    orr     r0, r0, r1
    ldrb    r1, [r6, #7]
    orrs    r0, r0, r1
    bne     pf_drop4
    /* Read payload length (u32 LE via byte loads) */
    ldrb    r0, [r6, #12]
    ldrb    r1, [r6, #13]
    orr     r0, r0, r1, lsl #8
    ldrb    r1, [r6, #14]
    orr     r0, r0, r1, lsl #16
    ldrb    r1, [r6, #15]
    orr     r0, r0, r1, lsl #24
    mov     r7, r0
    ldr     r1, =MAXFRAME
    cmp     r7, r1
    bhi     pf_drop4
    add     r1, r7, #20
    ldr     r2, [r4, #ST_VCAP]
    cmp     r1, r2
    bls     pf_have_cap
    mov     r0, r1
    bl      grow_buf
    ldr     r6, [r4, #ST_BUFP]
    ldr     r2, [r4, #ST_VCAP]
    add     r1, r7, #20
    cmp     r1, r2
    bhi     pf_drop4
pf_have_cap:
    cmp     r5, r1
    blt     pf_ret
    /* Verify tail marker using r7 (NOT clobbered r0!) */
    add     r2, r7, #16
    add     r2, r6, r2
    ldrb    r3, [r2]
    cmp     r3, #0xFF
    bne     pf_drop4
    ldrb    r3, [r2, #1]
    cmp     r3, #0xA5
    bne     pf_drop4
    ldrb    r3, [r2, #2]
    cmp     r3, #0xFF
    bne     pf_drop4
    ldrb    r3, [r2, #3]
    cmp     r3, #0x5A
    bne     pf_drop4
    ldrb    r1, [r6, #8]
    ldrb    r3, [r6, #9]
    orr     r1, r1, r3, lsl #8
    ldrb    r3, [r6, #10]
    orr     r1, r1, r3, lsl #16
    ldrb    r3, [r6, #11]
    orr     r1, r1, r3, lsl #24
    cmp     r1, #9
    beq     pf_sub9
    cmp     r1, #14
    beq     pf_sub14
    cmp     r1, #20
    beq     pf_sub20
    cmp     r1, #21
    beq     pf_sub21
    cmp     r1, #10
    beq     pf_sub10
    cmp     r1, #11
    beq     pf_sub11
    add     r6, r6, #16
    mov     r8, r1
    bl      process_frame
    b       pf_consume
pf_sub9:
    push    {r7}
    add     r0, r6, #16
    mov     r1, r7
    bl      rev_create
    pop     {r7}
    b       pf_consume
pf_sub14:
    cmp     r7, #1
    blt     pf_consume
    push    {r7}
    add     r0, r6, #16
    bl      rev_free
    pop     {r7}
    b       pf_consume
pf_sub20:
    push    {r7}
    add     r0, r6, #16
    mov     r1, r7
    bl      rev_stream
    pop     {r7}
    b       pf_consume
pf_sub21:
    cmp     r7, #1
    blt     pf_consume
    push    {r7}
    add     r0, r6, #16
    bl      rev_streamctl
    pop     {r7}
    b       pf_consume
pf_sub10:
    cmp     r7, #9
    blt     pf_consume
    add     r0, r6, #16
    mov     r1, r7
    mov     r2, r4
    bl      parse_ipport
    b       pf_consume
pf_sub11:
    cmp     r7, #1
    blt     pf_consume
    ldrb    r0, [r6, #16]
    cmp     r0, #'1'
    moveq   r0, #1
    movne   r0, #0
    str     r0, [r4, #ST_ENA]
pf_consume:
    ldr     r5, [r4, #ST_FILL]
    ldr     r6, [r4, #ST_BUFP]
    add     r1, r7, #20
    sub     r2, r5, r1
    cmp     r2, #0
    ble     pf_trim
    add     r1, r6, r1
    mov     r0, r6
    bl      xmemcpy
pf_trim:
    ldr     r0, [r4, #ST_FILL]
    sub     r0, r0, r7
    sub     r0, r0, #20
    cmp     r0, #0
    movlt   r0, #0
    str     r0, [r4, #ST_FILL]
    b       pf_loop
pf_drop4:
    ldr     r5, [r4, #ST_FILL]
    ldr     r6, [r4, #ST_BUFP]
    sub     r2, r5, #4
    cmp     r2, #0
    ble     pf_dropclr
    add     r1, r6, #4
    mov     r0, r6
    bl      xmemcpy
pf_dropclr:
    ldr     r0, [r4, #ST_FILL]
    sub     r0, r0, #4
    cmp     r0, #0
    movlt   r0, #0
    str     r0, [r4, #ST_FILL]
    b       pf_loop

/* ------------------------------------------------------------------
 * parse_ipport: r0 = payload ("a.b.c.d:port"), r1 = len, r2 = state.
 * Stores IPv4 in LE memory order matching ST_IP (C0 A8 02 63 = 192.168.2.99).
 * ------------------------------------------------------------------ */
parse_ipport:
    push    {r4, r5, r6, r7, r8, r9, r10, lr}
    mov     r8, r0
    mov     r10, r1
    mov     r4, r2
    mov     r2, #0
    mov     r3, #0
    mov     r5, #0
    mov     r9, #0
    mov     r7, #0
    mov     r6, #0
pp_l:
    cmp     r2, r10
    bge     pp_done
    ldrb    r0, [r8, r2]
    cmp     r0, #0
    beq     pp_done
    cmp     r0, #'.'
    beq     pp_dot
    cmp     r0, #':'
    beq     pp_colon
    cmp     r0, #'0'
    blo     pp_done
    cmp     r0, #'9'
    bhi     pp_done
    sub     r0, r0, #'0'
    mov     r12, #10
    mla     r3, r3, r12, r0
    ldr     r12, =65536
    cmp     r3, r12
    bge     pp_out
    add     r2, r2, #1
    b       pp_l
pp_dot:
    cmp     r7, #0
    bne     pp_out
    cmp     r6, #3
    bge     pp_out
    cmp     r3, #255
    bhi     pp_out
    orr     r5, r5, r3, lsl r9
    add     r9, r9, #8
    add     r6, r6, #1
    mov     r3, #0
    add     r2, r2, #1
    b       pp_l
pp_colon:
    cmp     r7, #0
    bne     pp_out
    cmp     r6, #3
    bne     pp_out
    cmp     r3, #255
    bhi     pp_out
    orr     r5, r5, r3, lsl r9
    add     r6, r6, #1
    mov     r7, #1
    mov     r3, #0
    add     r2, r2, #1
    b       pp_l
pp_done:
    cmp     r6, #4
    bne     pp_out
    cmp     r7, #1
    bne     pp_out
    cmp     r3, #1
    blt     pp_out
    ldr     r12, =65535
    cmp     r3, r12
    bgt     pp_out
    ldr     r0, [r4, #ST_IP]
    ldr     r1, [r4, #ST_PORT]
    str     r5, [r4, #ST_IP]
    str     r3, [r4, #ST_PORT]
    cmp     r0, r5
    cmpeq   r1, r3
    beq     pp_out
    ldr     r0, [r4, #ST_SOCK]
    cmp     r0, #0
    beq     pp_out
    ldr     r12, =FRT_CLOSE
    blx     r12
    mov     r0, #0
    str     r0, [r4, #ST_SOCK]
    str     r0, [r4, #ST_FILL]
pp_out:
    pop     {r4, r5, r6, r7, r8, r9, r10, pc}

/* Fast forward copy (dst <= src): 4-byte aligned word loop when possible. */
xmemcpy:
    cmp     r2, #0
    bxeq    lr
    push    {r5, r6, lr}
    mov     r5, r0
    mov     r6, r1
    orr     r3, r5, r6
    tst     r3, #3
    bne     xm_byte
    cmp     r2, #4
    blt     xm_byte
xm_word:
    ldr     r0, [r6], #4
    str     r0, [r5], #4
    sub     r2, r2, #4
    cmp     r2, #4
    bge     xm_word
    cmp     r2, #0
    beq     xm_done
xm_byte:
    ldrb    r0, [r6], #1
    strb    r0, [r5], #1
    subs    r2, r2, #1
    bne     xm_byte
xm_done:
    pop     {r5, r6, pc}
    .ltorg

    .align  2
    .equ NNAMES, 24
names_table:
    .word   STUB_VA + (name1 - stub_start)
    .word   STUB_VA + (name2 - stub_start)
    .word   STUB_VA + (name3 - stub_start)
    .word   STUB_VA + (name4 - stub_start)
    .word   STUB_VA + (name5 - stub_start)
    .word   STUB_VA + (name6 - stub_start)
    .word   STUB_VA + (name7 - stub_start)
    .word   STUB_VA + (name8 - stub_start)
    .word   STUB_VA + (name9 - stub_start)
    .word   STUB_VA + (name10 - stub_start)
    .word   STUB_VA + (name11 - stub_start)
    .word   STUB_VA + (name12 - stub_start)
    .word   STUB_VA + (name13 - stub_start)
    .word   STUB_VA + (name14 - stub_start)
    .word   STUB_VA + (name15 - stub_start)
    .word   STUB_VA + (name16 - stub_start)
    .word   STUB_VA + (name17 - stub_start)
    .word   STUB_VA + (name18 - stub_start)
    .word   STUB_VA + (name19 - stub_start)
    .word   STUB_VA + (name20 - stub_start)
    .word   STUB_VA + (name21 - stub_start)
    .word   STUB_VA + (name22 - stub_start)
    .word   STUB_VA + (name23 - stub_start)
    .word   STUB_VA + (name24 - stub_start)
style_text_color:
    .asciz "text_color"
style_bg_color:
    .asciz "bg_color"
style_border_color:
    .asciz "border_color"
tname:
    .asciz "CPRev"
sname:
    .asciz "STRM"
    .balign 4
name1:  .asciz "custom_date"
name2:  .asciz "custom_nav_turn"
name3:  .asciz "custom_nav_road"
name4:  .asciz "custom_nav_remain"
name5:  .asciz "custom_nav_eta"
name6:  .asciz "custom_lyric_1"
name7:  .asciz "custom_lyric_2"
name8:  .asciz "custom_lyric_3"
name9:  .asciz "custom_nav_card"
name10: .asciz "DrivingBg"
name11: .asciz "custom_nav_icon"
name12: .asciz "custom_lyric_box"
name13: .asciz "custom_lyric_4"
name14: .asciz "custom_lyric_5"
name15: .asciz "custom_dyn_1"
name16: .asciz "custom_dyn_2"
name17: .asciz "custom_dyn_3"
name18: .asciz "custom_dyn_4"
name19: .asciz "custom_dyn_5"
name20: .asciz "custom_dyn_6"
name21: .asciz "custom_dyn_7"
name22: .asciz "custom_dyn_8"
name23: .asciz "custom_lyric_2b"
name24: .asciz "custom_stream"
    .balign 4
