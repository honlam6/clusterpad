.syntax unified
.arm
.text
.equ STUB_VA, 0x20289700
.equ DISPATCH_RET, 0x2008f7a0

stub_start:
    cmp     r8, #1
    blt     done
    cmp     r8, #7
    bgt     done
    cmp     r7, #1
    blt     done
    ldrb    r0, [r6]
    sub     r0, r0, #1
    cmp     r0, #(NNAMES - 1)
    bhi     done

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
    ldr     r12, =0x2014cbf8
    blx     r12
    ldr     r12, =0x2014d1e8
    blx     r12
    cmp     r0, #0
    beq     cleanup
    mov     r2, #1
    mov     r1, r5
    ldr     r12, =0x20150e50
    blx     r12
    cmp     r0, #0
    beq     cleanup
    mov     r5, r0

    cmp     r8, #1
    bne     not1
    mov     r1, r4
    mov     r0, r5
    ldr     r12, =0x2014f32c
    blx     r12
    b       refresh
not1:
    cmp     r8, #2
    bne     not2
    ldrb    r1, [r4]
    sub     r1, r1, #48
    mov     r0, r5
    ldr     r12, =0x2015108c
    blx     r12
    b       refresh
not2:
    cmp     r8, #3
    bne     not3
    ldr     r1, =style_text_color
    mov     r2, r4
    mov     r0, r5
    ldr     r12, =0x20159cd4
    blx     r12
    b       refresh
not3:
    cmp     r8, #4
    bne     not4
    mov     r1, r4
    mov     r0, r5
    ldr     r12, =0x201b429c
    blx     r12
    b       refresh
not4:
    cmp     r8, #5
    bne     not5
    ldr     r1, =style_bg_color
    mov     r2, r4
    mov     r0, r5
    ldr     r12, =0x20159cd4
    blx     r12
    b       refresh
not5:
    cmp     r8, #6
    bne     not6
    ldr     r1, =style_border_color
    mov     r2, r4
    mov     r0, r5
    ldr     r12, =0x20159cd4
    blx     r12
    b       refresh
not6:
    cmp     r8, #7
    bne     cleanup
    mov     r1, r4
    mov     r2, r4
find_sep:
    ldrb    r3, [r2]
    cmp     r3, #0
    addne   r2, r2, #1
    bne     find_sep
    add     r2, r2, #1
    mov     r0, r5
    ldr     r12, =0x20159cd4
    blx     r12
refresh:
    mov     r0, r5
    ldr     r12, =0x20157358
    blx     r12
cleanup:
    add     sp, sp, #264
done:
    b       DISPATCH_RET

    .align  2
    .equ NNAMES, 14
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
style_text_color:
    .asciz "text_color"
style_bg_color:
    .asciz "bg_color"
style_border_color:
    .asciz "border_color"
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
    .balign 4
