.syntax unified
.arm
.section .text.entry, "ax", %progbits

/*
 * ClusterPad v3.0 minimal ARMv7 trampoline (placed at STUB_VA = 0x20289700).
 * All logic lives in pure C (cp_firmware.c). Zero AWTK calls happen outside
 * the AWTK main GUI thread (hooked cleanly at main_loop_simple_run -> main_loop_step).
 */

.equ DISPATCH_RET,    0x2008f7a0
.equ SCHED_BACK,      0x200524d0
.equ MAIN_LOOP_STEP,  0x200b47e4

.global hook114
.global rev_init
.global awtk_step_hook
.global subpage_hook

/* ------------------------------------------------------------------
 * Hook #1: cmd 114 dispatcher @ 0x2008EC80 -> b STUB_VA (hook114)
 * Entry regs: r8 = subtype, r6 = payload*, r7 = len.
 * Preserves ALL callee-saved regs and jumps back to DISPATCH_RET.
 * Enqueues safely into SPSC queue; NEVER calls AWTK from OEM TCP task.
 * ------------------------------------------------------------------ */
hook114:
    push    {r0-r3, r12, lr}
    mov     r0, r8
    mov     r1, r6
    mov     r2, r7
    bl      cp_hook114_enqueue
    pop     {r0-r3, r12, lr}
    ldr     r12, =DISPATCH_RET
    bx      r12

/* ------------------------------------------------------------------
 * Hook #2: vTaskStartScheduler @ 0x200524CC -> b rev_init
 * Displaced instruction: str r0, [r5] (0xE5850000).
 * Initializes state and spawns CPRev (TCP 10004) + CPVid (UDP 10005).
 * ------------------------------------------------------------------ */
rev_init:
    push    {r0-r3, r12, lr}
    bl      cp_boot_init
    pop     {r0-r3, r12, lr}
    str     r0, [r5]
    ldr     r12, =SCHED_BACK
    bx      r12

/* ------------------------------------------------------------------
 * Hook #3: main_loop_simple_run @ 0x201B34A8 (replaces bl main_loop_step)
 * Runs at ~60 Hz strictly inside the AWTK main GUI thread!
 * Drains queued control/video updates before AWTK renders the frame.
 * ------------------------------------------------------------------ */
awtk_step_hook:
    push    {r0-r3, r12, lr}
    bl      cp_ui_tick
    pop     {r0-r3, r12, lr}
    ldr     r12, =MAIN_LOOP_STEP
    bx      r12

/* ------------------------------------------------------------------
 * Hook #4: driving-page subpage wrapper @ 0x2019191C (replaces bl 0x201907e8)
 * Entry regs: r0 = prev (112B), r1 = cur (112B), r2 = driving_page win.
 * Preserves 8-byte AAPCS stack alignment and returns r0 from cp_subpage_hook.
 * ------------------------------------------------------------------ */
subpage_hook:
    push    {r4, lr}
    bl      cp_subpage_hook
    pop     {r4, pc}

    .ltorg
