/*
 * ClusterPad v5.0 ARMv7 minimal 2-hook trampoline (E260S / HV10260P).
 *   Hook #1 (0x200524CC): displaced insn `str r0, [r5]` -> launches cp5_init_tasks()
 *   Hook #2 (0x2019191C): displaced insn `bl 0x201907e8` -> observes subpage presses via cp5_subpage_hook()
 */
    .syntax unified
    .arm
    .section .text.trampoline, "ax", %progbits

    .global cp5_sched_hook
    .global cp5_subpage_tramp
    .extern cp5_init_tasks
    .extern cp5_subpage_hook

cp5_sched_hook:
    str     r0, [r5]            /* displaced instruction at 0x200524CC */
    push    {r0-r3, r12, lr}
    bl      cp5_init_tasks
    pop     {r0-r3, r12, lr}
    ldr     pc, =0x200524D0     /* resume right after hook */

cp5_subpage_tramp:
    b       cp5_subpage_hook
