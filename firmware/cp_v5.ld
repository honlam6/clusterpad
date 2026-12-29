ENTRY(cp5_sched_hook)
SECTIONS {
    . = 0x20289700;
    .text : {
        *(.text.trampoline)
        *(.text*)
    }
    __code_end = .;
    .rodata : ALIGN(4) {
        *(.rodata*)
    }
    .data : ALIGN(4) {
        *(.data*)
    }
    .bss : ALIGN(4) {
        *(.bss*)
        *(COMMON)
    }
    __stub_end = .;
}
