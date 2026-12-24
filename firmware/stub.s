.syntax unified
.arm
.text

.equ STUB_VA, 0x20289700
.equ DISPATCH_RET, 0x2008f7a0
.equ SCHED_BACK, 0x200524d0

/* AWTK widget helpers */
.equ LOOK_A,      0x2014cbf8
.equ LOOK_B,      0x2014d1e8
.equ WIDGET_FIND, 0x20150e50
.equ W_SETTEXT,   0x2014f32c
.equ W_SETVIS,    0x2015108c
.equ W_SETSTYLE,  0x20159cd4
.equ IMG_SET,     0x201b429c
.equ W_INVAL,     0x20157358

/* kernel + tcp */
.equ XTASKCREATE, 0x20051d98
.equ VTASKDELAY,  0x200521b8
.equ PVMALLOC,    0x200516c0
.equ FRT_SOCKET,  0x200b4b84
.equ FRT_CONNECT, 0x200b5e28
.equ FRT_RECV,    0x200b60ac
.equ FRT_SEND,    0x200b63b8
.equ FRT_CLOSE,   0x200b548c
.equ FRT_SETSOPT, 0x200b5690

/* client state block layout */
.equ ST_SOCK,     0
.equ ST_ENA,      4
.equ ST_PORT,     8
.equ ST_IP,       12
.equ ST_HBCNT,    16
.equ ST_FILL,     20
.equ ST_BUFP,     24
.equ ST_HBP,      28
.equ ST_SCRATCH,  32
.equ ST_ALLOC,    36
.equ ST_SOCKADDR, 40
.equ ST_VCAP,     56
.equ ST_BM,       60
.equ ST_NAMES,    64
.equ NAMESLOT,    24
.equ HBOFF,       2304
.equ ACKOFF,      2328
.equ ST_SIZE,     2352
.equ MAXFRAME,    1400000

/* streaming mirror */
.equ BM_CREATE,   0x200a48cc      /* bitmap_create_ex(w,h,line_length,fmt) */
.equ MGR_GET,     0x200aa0e8      /* image_manager() */
.equ IMG_MGR_ADD, 0x200aa2cc      /* image_manager_add(m, name, bitmap) */
.equ MEMCPY,      0x2004d0a0
.equ PVFREE,      0x20051898
.equ STREAM_FMT,  5               /* RGB565 */
.equ ALT_PORT,   30004           /* app installs may listen on a non-default port */

.equ DEF_PORT,    10004
.equ DEF_IP,      0x6302a8c0

stub_start:
/* ------------------------------------------------------------------
 * 114 dispatcher hook: r8=subtype, r6=payload, r7=len
 * ------------------------------------------------------------------ */
hook114:
    bl      process_frame
done:
    b       DISPATCH_RET

/* ------------------------------------------------------------------
 * Shared frame core. r8 = subtype (1..7), r6 = payload, r7 = len.
 * Returns to caller.
 * ------------------------------------------------------------------ */
process_frame:
    push    {r4, r5, lr}
    cmp     r8, #1
    blt     pf_done
    cmp     r8, #8
    bgt     pf_done
    cmp     r7, #1
    blt     pf_done
    ldrb    r0, [r6]
    sub     r0, r0, #1
    cmp     r0, #(NNAMES - 1)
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

    ldrb    r0, [r6]
    sub     r0, r0, #1
    ldr     r1, =names_table
    ldr     r5, [r1, r0, lsl #2]
    ldr     r12, =LOOK_A
    blx     r12
    ldr     r12, =LOOK_B
    blx     r12
    cmp     r0, #0
    beq     cleanup
    mov     r2, #1
    mov     r1, r5
    ldr     r12, =WIDGET_FIND
    blx     r12
    cmp     r0, #0
    beq     cleanup
    mov     r5, r0

    cmp     r8, #1
    bne     not1
    mov     r1, r4
    mov     r0, r5
    ldr     r12, =W_SETTEXT
    blx     r12
    b       refresh
not1:
    cmp     r8, #2
    bne     not2
    ldrb    r1, [r4]
    sub     r1, r1, #48
    mov     r0, r5
    ldr     r12, =W_SETVIS
    blx     r12
    b       refresh
not2:
    cmp     r8, #3
    bne     not3
    ldr     r1, =style_text_color
    mov     r2, r4
    mov     r0, r5
    ldr     r12, =W_SETSTYLE
    blx     r12
    b       refresh
not3:
    cmp     r8, #4
    bne     not4
    mov     r1, r4
    mov     r0, r5
    ldr     r12, =IMG_SET
    blx     r12
    b       refresh
not4:
    cmp     r8, #5
    bne     not5
    ldr     r1, =style_bg_color
    mov     r2, r4
    mov     r0, r5
    ldr     r12, =W_SETSTYLE
    blx     r12
    b       refresh
not5:
    cmp     r8, #6
    bne     not6
    ldr     r1, =style_border_color
    mov     r2, r4
    mov     r0, r5
    ldr     r12, =W_SETSTYLE
    blx     r12
    b       refresh
not6:
    cmp     r8, #7
    bne     not7
    mov     r1, r4
    mov     r2, r4
find_sep:
    ldrb    r3, [r2]
    cmp     r3, #0
    addne   r2, r2, #1
    bne     find_sep
    add     r2, r2, #1
    mov     r0, r5
    ldr     r12, =W_SETSTYLE
    blx     r12
    b       refresh
not7:
    /* subtype 8: stack buffer holds x,y,w,h (4x int16 LE) after the id byte */
    cmp     r7, #9
    blt     cleanup
    ldrsh   r1, [r4]
    ldrsh   r2, [r4, #2]
    cmn     r1, #1
    strhne  r1, [r5, #0x10]
    cmn     r2, #1
    strhne  r2, [r5, #0x14]
    ldrsh   r1, [r4, #4]
    ldrsh   r2, [r4, #6]
    cmp     r1, #0
    strhgt  r1, [r5, #8]
    cmp     r2, #0
    strhgt  r2, [r5, #0xc]
    b       refresh
refresh:
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
cleanup:
    add     sp, sp, #264
pf_done:
    pop     {r4, r5, pc}
    .ltorg

/* ------------------------------------------------------------------
 * One-shot task spawn, called from vTaskStartScheduler.
 * Displaced instruction (str r0, [r5]) is re-executed before return.
 * ------------------------------------------------------------------ */
rev_init:
    push    {r0, lr}
    sub     sp, sp, #8
    mov     r0, #1
    str     r0, [sp]
    mov     r0, #0
    str     r0, [sp, #4]
    ldr     r0, =rev_task
    ldr     r1, =tname
    mov     r2, #768
    mov     r3, #0
    ldr     r12, =XTASKCREATE
    blx     r12
    add     sp, sp, #8
    pop     {r0, lr}
    str     r0, [r5]
    ldr     r12, =SCHED_BACK
    bx      r12
    .ltorg

/* ------------------------------------------------------------------
 * Reverse-channel client task. r4 = state block.
 * ------------------------------------------------------------------ */
rev_task:
    push    {r4, r5, r6, r7, r8, lr}
    ldr     r0, =ST_SIZE
    ldr     r12, =PVMALLOC
    blx     r12
    cmp     r0, #0
    bne     rt_got
rt_nomem:
    mov     r0, #100
    ldr     r12, =VTASKDELAY
    blx     r12
    ldr     r0, =ST_SIZE
    ldr     r12, =PVMALLOC
    blx     r12
    cmp     r0, #0
    beq     rt_nomem
rt_got:
    mov     r4, r0
    mov     r1, r4
    mov     r2, #0
    mov     r3, #0
rt_zero:
    str     r3, [r1], #4
    add     r2, r2, #4
    cmp     r2, #256
    blt     rt_zero
    mov     r0, #1
    str     r0, [r4, #ST_ENA]
    ldr     r0, =DEF_PORT
    str     r0, [r4, #ST_PORT]
    ldr     r0, =DEF_IP
    str     r0, [r4, #ST_IP]
    add     r0, r4, #HBOFF
    str     r0, [r4, #ST_HBP]
    /* frame buffer: separate growable allocation (video frames need MBs) */
rt_vbuf:
    mov     r0, #2048
    ldr     r12, =PVMALLOC
    blx     r12
    cmp     r0, #0
    beq     rt_vbuffail
    str     r0, [r4, #ST_BUFP]
    mov     r1, #2048
    str     r1, [r4, #ST_VCAP]
    /* let the network stack finish coming up before our first dial */
    mov     r0, #200
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_loop
rt_vbuffail:
    mov     r0, #100
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_vbuf
rt_loop:
    ldr     r0, [r4, #ST_ENA]
    cmp     r0, #0
    bne     rt_ena
    ldr     r0, [r4, #ST_SOCK]
    cmp     r0, #0
    ble     rt_slp
    ldr     r12, =FRT_CLOSE
    blx     r12
    mov     r0, #0
    str     r0, [r4, #ST_SOCK]
rt_slp:
    mov     r0, #100
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_loop
rt_ena:
    ldr     r0, [r4, #ST_SOCK]
    cmp     r0, #0
    bne     rt_recv
    /* create socket */
    mov     r0, #2
    mov     r1, #1
    mov     r2, #6
    ldr     r12, =FRT_SOCKET
    blx     r12
    cmn     r0, #1
    beq     rt_fail
    mov     r5, r0
    /* receive timeout so heartbeats keep flowing while idle */
    ldr     r3, =1000
    str     r3, [r4, #ST_SCRATCH]
    sub     sp, sp, #8
    mov     r3, #4
    str     r3, [sp]
    mov     r0, r5
    mov     r1, #0
    mov     r2, #0
    add     r3, r4, #ST_SCRATCH
    ldr     r12, =FRT_SETSOPT
    blx     r12
    add     sp, sp, #8
    /* sockaddr_in: bytes 0-1 unused, 2-3 port BE, 4-7 addr BE, 8-15 zero */
    add     r0, r4, #ST_SOCKADDR
    mov     r1, #0
    strb    r1, [r0]
    strb    r1, [r0, #1]
    ldr     r1, [r4, #ST_HBCNT]   /* retry parity: alternate between the two ports */
    tst     r1, #1
    ldreq   r2, [r4, #ST_PORT]
    ldrne   r2, =ALT_PORT
    mov     r3, r2, lsr #8
    strb    r3, [r0, #2]
    strb    r2, [r0, #3]
    ldr     r2, [r4, #ST_IP]
    mov     r3, r2, lsr #24
    strb    r3, [r0, #4]
    mov     r3, r2, lsr #16
    strb    r3, [r0, #5]
    mov     r3, r2, lsr #8
    strb    r3, [r0, #6]
    strb    r2, [r0, #7]
    mov     r3, #0
    strb    r3, [r0, #8]
    strb    r3, [r0, #9]
    strb    r3, [r0, #10]
    strb    r3, [r0, #11]
    strb    r3, [r0, #12]
    strb    r3, [r0, #13]
    strb    r3, [r0, #14]
    strb    r3, [r0, #15]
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
    ldr     r0, [r4, #ST_HBCNT]
    add     r0, r0, #1
    str     r0, [r4, #ST_HBCNT]
    mov     r0, #100
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_loop
rt_conn:
    str     r5, [r4, #ST_SOCK]
    mov     r0, #0
    str     r0, [r4, #ST_FILL]
    /* prebuild heartbeat frame (24 bytes, counter patched per send) */
    ldr     r0, [r4, #ST_HBP]
    mov     r1, #0xFF
    strb    r1, [r0]
    mov     r1, #0x5A
    strb    r1, [r0, #1]
    mov     r1, #0xFF
    strb    r1, [r0, #2]
    mov     r1, #0xA5
    strb    r1, [r0, #3]
    ldr     r1, =0x72
    str     r1, [r0, #4]
    mov     r1, #13
    str     r1, [r0, #8]
    mov     r1, #4
    str     r1, [r0, #12]
    mov     r1, #0xFF
    strb    r1, [r0, #20]
    mov     r1, #0xA5
    strb    r1, [r0, #21]
    mov     r1, #0xFF
    strb    r1, [r0, #22]
    mov     r1, #0x5A
    strb    r1, [r0, #23]
rt_recv:
    ldr     r0, [r4, #ST_SOCK]
    ldr     r1, [r4, #ST_BUFP]
    ldr     r6, [r4, #ST_FILL]
    add     r1, r1, r6
    ldr     r2, [r4, #ST_VCAP]
    sub     r2, r2, r6
    mov     r3, #0
    ldr     r12, =FRT_RECV
    blx     r12
    cmp     r0, #0
    ble     rt_probe
    ldr     r1, [r4, #ST_FILL]
    add     r1, r1, r0
    str     r1, [r4, #ST_FILL]
    bl      parse_frames
    b       rt_loop
rt_probe:
    /* recv timed out or peer closed: heartbeat proves the link either way */
    ldr     r1, [r4, #ST_HBCNT]
    add     r0, r1, #1
    str     r0, [r4, #ST_HBCNT]
    ldr     r2, [r4, #ST_HBP]
    str     r1, [r2, #16]
    ldr     r0, [r4, #ST_SOCK]
    mov     r1, r2
    mov     r2, #24
    mov     r3, #0
    ldr     r12, =FRT_SEND
    blx     r12
    cmp     r0, #1
    blt     rt_dead
    mov     r0, #10
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_loop
rt_dead:
    ldr     r0, [r4, #ST_SOCK]
    ldr     r12, =FRT_CLOSE
    blx     r12
    mov     r0, #0
    str     r0, [r4, #ST_SOCK]
    str     r0, [r4, #ST_FILL]
    mov     r0, #50
    ldr     r12, =VTASKDELAY
    blx     r12
    b       rt_loop

/* ------------------------------------------------------------------
 * subtype 9: activate a spare widget slot (ids 15-22).
 * r0 = payload [u16 reqId][u8 parent][u8 type][i16 x][y][w][h][name\0]
 * r1 = len, r4 = state.  Replies with a subtype-12 ack frame.
 * ------------------------------------------------------------------ */
rev_create:
    push    {r4-r11, lr}
    mov     r6, r0
    add     r10, r6, #12        /* name ptr */
    cmp     r1, #12
    blt     rc_fail
    ldrb    r7, [r6, #3]        /* typeCode */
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
    /* pass 1: name already bound to an allocated candidate slot (idempotent replay) */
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
    sub     r1, r5, #15
    mov     r2, #NAMESLOT
    mla     r0, r1, r2, r0
    mov     r1, r10
    bl      streq
    cmp     r0, #0
    bne     rc_have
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
    beq     rc_try
    add     r5, r5, #1
    subs    r11, r11, #1
    bne     rc_floop
    mov     r7, #2              /* status: no free slot */
    mov     r8, #0
    b       rc_ack
rc_try:
    /* resolve the spare widget by its fixed name before claiming */
    sub     r0, r5, #1
    ldr     r1, =names_table
    ldr     r6, [r1, r0, lsl #2]
    ldr     r12, =LOOK_A
    blx     r12
    ldr     r12, =LOOK_B
    blx     r12
    cmp     r0, #0
    beq     rc_fail
    mov     r2, #1
    mov     r1, r6
    ldr     r12, =WIDGET_FIND
    blx     r12
    cmp     r0, #0
    beq     rc_fail
    mov     r5, r0              /* widget */
    /* claim slot + remember name */
    mov     r0, #1
    sub     r1, r8, #15
    mov     r2, r0, lsl r1
    ldr     r3, [r4, #ST_ALLOC]
    orr     r3, r3, r2
    str     r3, [r4, #ST_ALLOC]
    add     r0, r4, #ST_NAMES
    sub     r1, r8, #15
    mov     r2, #NAMESLOT
    mla     r0, r1, r2, r0
    mov     r1, r10
    bl      name_copy
rc_have:
    /* apply geometry + show */
    ldrsh   r1, [r10, #-8]
    ldrsh   r2, [r10, #-6]
    cmn     r1, #1
    strhne  r1, [r5, #0x10]
    cmn     r2, #1
    strhne  r2, [r5, #0x14]
    ldrsh   r1, [r10, #-4]
    ldrsh   r2, [r10, #-2]
    cmp     r1, #0
    strhgt  r1, [r5, #8]
    cmp     r2, #0
    strhgt  r2, [r5, #0xc]
    mov     r0, r5
    mov     r1, #1
    ldr     r12, =W_SETVIS
    blx     r12
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
    mov     r7, #0              /* status ok */
    b       rc_ack
rc_fail:
    mov     r7, #1              /* status: fail */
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
    ldr     r1, =ACKOFF
    add     r1, r1, r4
    mov     r2, #24
    mov     r3, #0
    ldr     r12, =FRT_SEND
    blx     r12
    pop     {r4-r11, pc}

/* ------------------------------------------------------------------
 * subtype 14: release a dynamic slot (payload [u8 id]).
 * ------------------------------------------------------------------ */
rev_free:
    push    {r4-r7, lr}
    ldrb    r5, [r0]
    cmp     r5, #15
    blt     rf_out
    cmp     r5, #22
    bgt     rf_out
    mov     r0, #1
    sub     r1, r5, #15
    mov     r2, r0, lsl r1
    ldr     r3, [r4, #ST_ALLOC]
    tst     r3, r2
    beq     rf_out
    bics    r3, r3, r2
    str     r3, [r4, #ST_ALLOC]
    add     r0, r4, #ST_NAMES
    sub     r1, r5, #15
    mov     r2, #NAMESLOT
    mla     r0, r1, r2, r0
    mov     r1, #0
    strb    r1, [r0]
    sub     r0, r5, #1
    ldr     r1, =names_table
    ldr     r6, [r1, r0, lsl #2]
    ldr     r12, =LOOK_A
    blx     r12
    ldr     r12, =LOOK_B
    blx     r12
    cmp     r0, #0
    beq     rf_out
    mov     r2, #1
    mov     r1, r6
    ldr     r12, =WIDGET_FIND
    blx     r12
    cmp     r0, #0
    beq     rf_out
    mov     r5, r0
    mov     r0, r5
    mov     r1, #0
    ldr     r12, =W_SETVIS
    blx     r12
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
rf_out:
    pop     {r4-r7, pc}

/* ------------------------------------------------------------------
 * Grow the frame buffer to hold a bigger frame.
 * r0 = needed total bytes, r4 = state. Preserves caller r5-r11.
 * ------------------------------------------------------------------ */
grow_buf:
    push    {r4-r8, lr}
    ldr     r1, [r4, #ST_VCAP]
    lsl     r2, r1, #1
    cmp     r0, r2
    movgt   r2, r0
    ldr     r0, =MAXFRAME
    cmp     r2, r0
    movgt   r2, r0
    add     r2, r2, #3
    bic     r2, r2, #3
    mov     r8, r2               /* aligned new capacity */
    ldr     r6, [r4, #ST_BUFP]   /* old buffer */
    mov     r0, r2
    ldr     r12, =PVMALLOC
    blx     r12
    cmp     r0, #0
    beq     gb_fail
    mov     r7, r0               /* new buffer */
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
 * subtype 20: video frame blit.
 * r0 = payload [u8 fmt][u16 w][u16 h][RGB565 pixels], r1 = len, r4 = state.
 * ------------------------------------------------------------------ */
rev_stream:
    push    {r4-r8, r10, lr}
    mov     r10, r0
    mov     r8, r1
    cmp     r1, #5
    blt     rs_out
    ldr     r6, [r4, #ST_BM]
    cmp     r6, #0
    bne     rs_have
    /* one-time: create the bitmap and register it as "STRM" */
    ldrb    r2, [r10, #1]
    ldrb    r3, [r10, #2]
    orr     r2, r2, r3, lsl #8   /* width */
    ldrb    r3, [r10, #3]
    ldrb    r5, [r10, #4]
    orr     r3, r3, r5, lsl #8   /* height */
    ldrb    r7, [r10]            /* pixel format */
    mov     r0, r2
    mov     r1, r3
    lsl     r2, r2, #1           /* line_length = w * 2 */
    mov     r3, r7
    ldr     r12, =BM_CREATE
    blx     r12
    cmp     r0, #0
    beq     rs_out
    mov     r6, r0
    str     r6, [r4, #ST_BM]
    ldr     r12, =MGR_GET
    blx     r12
    ldr     r1, =sname
    mov     r2, r6
    ldr     r12, =IMG_MGR_ADD
    blx     r12
rs_have:
    /* blit min(len-5, w*h*2) bytes into the persistent bitmap, then repaint */
    ldrb    r2, [r10, #1]
    ldrb    r3, [r10, #2]
    orr     r2, r2, r3, lsl #8
    ldrb    r3, [r10, #3]
    ldrb    r0, [r10, #4]
    orr     r3, r3, r0, lsl #8
    mul     r2, r2, r3
    lsl     r2, r2, #1
    sub     r0, r8, #5
    cmp     r0, r2
    movlo   r2, r0
    ldr     r0, [r6, #0x14]
    add     r1, r10, #5
    ldr     r12, =MEMCPY
    blx     r12
    mov     r0, #23              /* widget id 24 -> table index 23 */
    ldr     r1, =names_table
    ldr     r6, [r1, r0, lsl #2]
    ldr     r12, =LOOK_A
    blx     r12
    ldr     r12, =LOOK_B
    blx     r12
    cmp     r0, #0
    beq     rs_out
    mov     r2, #1
    mov     r1, r6
    ldr     r12, =WIDGET_FIND
    blx     r12
    cmp     r0, #0
    beq     rs_out
    mov     r5, r0
    mov     r0, r5
    ldr     r1, =sname
    ldr     r12, =IMG_SET
    blx     r12
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
rs_out:
    pop     {r4-r8, r10, pc}

/* ------------------------------------------------------------------
 * subtype 21: stream surface on/off. r0 = payload [u8 on], r4 = state.
 * ------------------------------------------------------------------ */
rev_streamctl:
    push    {r4-r7, lr}
    ldrb    r7, [r0]
    mov     r0, #24
    sub     r0, r0, #1
    ldr     r1, =names_table
    ldr     r6, [r1, r0, lsl #2]
    ldr     r12, =LOOK_A
    blx     r12
    ldr     r12, =LOOK_B
    blx     r12
    cmp     r0, #0
    beq     rsc_out
    mov     r2, #1
    mov     r1, r6
    ldr     r12, =WIDGET_FIND
    blx     r12
    cmp     r0, #0
    beq     rsc_out
    mov     r5, r0
    cmp     r7, #1
    bne     rsc_off
    mov     r0, r5
    ldr     r1, =sname
    ldr     r12, =IMG_SET
    blx     r12
    mov     r0, r5
    mov     r1, #1
    ldr     r12, =W_SETVIS
    blx     r12
    /* hide the text overlays so the mirror is clean */
    bl      rsc_hide12_9
    b       rsc_inv
rsc_off:
    mov     r0, r5
    mov     r1, #0
    ldr     r12, =W_SETVIS
    blx     r12
rsc_inv:
    mov     r0, r5
    ldr     r12, =W_INVAL
    blx     r12
rsc_out:
    pop     {r4-r7, pc}

rsc_hide12_9:
    push    {lr}
    mov     r0, #12
    sub     r0, r0, #1
    ldr     r1, =names_table
    ldr     r6, [r1, r0, lsl #2]
    ldr     r12, =LOOK_A
    blx     r12
    ldr     r12, =LOOK_B
    blx     r12
    cmp     r0, #0
    beq     rsc_h2
    mov     r2, #1
    mov     r1, r6
    ldr     r12, =WIDGET_FIND
    blx     r12
    cmp     r0, #0
    beq     rsc_h2
    mov     r1, #0
    ldr     r12, =W_SETVIS
    blx     r12
rsc_h2:
    mov     r0, #9
    sub     r0, r0, #1
    ldr     r1, =names_table
    ldr     r6, [r1, r0, lsl #2]
    ldr     r12, =LOOK_A
    blx     r12
    ldr     r12, =LOOK_B
    blx     r12
    cmp     r0, #0
    beq     rsc_h3
    mov     r2, #1
    mov     r1, r6
    ldr     r12, =WIDGET_FIND
    blx     r12
    cmp     r0, #0
    beq     rsc_h3
    mov     r1, #0
    ldr     r12, =W_SETVIS
    blx     r12
rsc_h3:
    pop     {pc}

/* frame builder: r0=buf, r1=subtype, r2=len (payload left to caller); clobbers r3/r12 */
mkframe:
    mov     r3, #0xFF
    strb    r3, [r0]
    mov     r3, #0x5A
    strb    r3, [r0, #1]
    mov     r3, #0xFF
    strb    r3, [r0, #2]
    mov     r3, #0xA5
    strb    r3, [r0, #3]
    ldr     r3, =0x72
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

/* c-string equality: r0/r1 = strings, returns r0 = 1/0; clobbers r2/r3 */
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

/* bounded copy: r0=dst, r1=src; copies until NUL or NAMESLOT-1 bytes */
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
 * Drain inbound bytes into complete frames and dispatch them.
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
    /* u32 LE header fields via byte loads (buffer offsets are unaligned) */
    ldrb    r0, [r6, #12]
    ldrb    r1, [r6, #13]
    orr     r0, r0, r1, lsl #8
    ldrb    r1, [r6, #14]
    orr     r0, r0, r1, lsl #16
    ldrb    r1, [r6, #15]
    orr     r0, r0, r1, lsl #24
    mov     r7, r0                 /* payload len */
    ldr     r1, =MAXFRAME
    cmp     r0, r1
    bhi     pf_drop4
    add     r1, r0, #20            /* total bytes needed for this frame */
    ldr     r2, [r4, #ST_VCAP]
    cmp     r1, r2
    bls     pf_have_cap
    mov     r0, r1
    bl      grow_buf
    ldr     r2, [r4, #ST_VCAP]
    add     r1, r7, #20
    cmp     r1, r2
    bhi     pf_drop4               /* grow failed (heap exhausted): drop frame */
pf_have_cap:
    cmp     r5, r1
    blt     pf_ret
    add     r2, r0, #16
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
    push    {r7}
    add     r0, r6, #16
    bl      rev_streamctl
    pop     {r7}
    b       pf_consume
pf_sub10:
    add     r0, r6, #16
    mov     r1, r7
    bl      parse_ipport
    b       pf_consume
pf_sub11:
    ldrb    r0, [r6, #16]
    sub     r0, r0, #48
    cmp     r0, #1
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
 * parse_ipport: r0 = payload ("a.b.c.d:port"), r1 = len, r6 = state.
 * ------------------------------------------------------------------ */
parse_ipport:
    push    {r4, r5, r6, r7, r8, r9, lr}
    mov     r8, r0
    mov     r2, #0
    mov     r3, #0
    mov     r5, #0
    mov     r9, #24
    mov     r7, #0
pp_l:
    cmp     r2, r1
    bge     pp_done
    ldrb    r0, [r8, r2]
    cmp     r0, #0
    beq     pp_done
    cmp     r0, #':'              /* 58 */
    beq     pp_colon
    cmp     r7, #1
    beq     pp_digit
    cmp     r0, #'.'              /* 46 */
    beq     pp_dot
pp_digit:
    cmp     r0, #'0'
    blo     pp_done
    cmp     r0, #'9'
    bhi     pp_done
    sub     r0, r0, #'0'
    mov     r12, #10
    mla     r3, r3, r12, r0
    add     r2, r2, #1
    b       pp_l
pp_colon:
    mov     r7, #1
    mov     r3, #0
    add     r2, r2, #1
    b       pp_l
pp_dot:
    cmp     r9, #0
    blt     pp_done
    add     r5, r5, r3, lsl r9
    sub     r9, r9, #8
    mov     r3, #0
    add     r2, r2, #1
    b       pp_l
pp_done:
    cmp     r9, #-8
    bne     pp_noip
    str     r5, [r6, #ST_IP]
pp_noip:
    cmp     r7, #1
    bne     pp_out
    cmp     r3, #0
    beq     pp_out
    str     r3, [r6, #ST_PORT]
pp_out:
    pop     {r4, r5, r6, r7, r8, r9, pc}

/* ------------------------------------------------------------------
 * forward copy: r0 = dst, r1 = src, r2 = n (dst always <= src here)
 * ------------------------------------------------------------------ */
xmemcpy:
    cmp     r2, #0
    bxeq    lr
    push    {r5, r6, lr}
    mov     r5, r0
    mov     r6, r1
xm_l:
    ldrb    r0, [r6], #1
    strb    r0, [r5], #1
    subs    r2, r2, #1
    bne     xm_l
    pop     {r5, r6, pc}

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
