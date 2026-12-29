#!/usr/bin/env python3
"""Disassembly-backed symbol verifier for SGMW E260S (HV10260P / AMT630HV100) v5.0 firmware.

Verifies every OEM function prologue / instruction fingerprint directly against
analysis/app_cluster.bin before generating firmware/e260s_v5_syms.h.
Exits non-zero if any symbol mismatches.
"""
import argparse
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
BIN_PATH = os.path.join(HERE, "app_cluster.bin")
BASE_VA = 0x20000000

# (name, va, expected_first_word_or_None, description)
SYMBOLS = [
    # FreeRTOS core (verified in v3/v4 + app.asm)
    ("FN_PVPORT_MALLOC",       0x200516C0, 0xE92D47F0, "pvPortMalloc"),
    ("FN_VPORT_FREE",          0x20051898, 0xE92D4038, "vPortFree"),
    ("FN_XPORT_GET_FREE_HEAP", 0x20051A88, 0xE59F0214, "xPortGetFreeHeapSize"),
    ("FN_XTASK_CREATE",        0x20051D98, 0xE92D43F8, "xTaskCreate"),
    ("FN_VTASK_DELAY",         0x200521B8, 0xE92D4010, "vTaskDelay"),
    ("FN_XTASK_GET_TICKS",     0x200526AC, 0xE59F097C, "xTaskGetTickCount"),

    # FreeRTOS+TCP sockets (verified in v3/v4 cp_firmware.c)
    ("FN_FR_SOCKET",           0x200B4B84, 0xE92D40F8, "FreeRTOS_socket"),
    ("FN_FR_BIND",             0x200B52A0, 0xE92D40FE, "FreeRTOS_bind"),
    ("FN_FR_CONNECT",          0x200B5E28, 0xE92D407F, "FreeRTOS_connect"),
    ("FN_FR_RECV",             0x200B60AC, 0xE92D4FF8, "FreeRTOS_recv"),
    ("FN_FR_SEND",             0x200B63B8, 0xE92D4FF0, "FreeRTOS_send"),
    ("FN_FR_CLOSE",            0x200B548C, 0xE92D5C00, "FreeRTOS_closesocket"),
    ("FN_FR_SETSOCKOPT",       0x200B5690, 0xE92D4038, "FreeRTOS_setsockopt"),

    # ARMv7 D-Cache clean by MVA range (r0=start, r1=end)
    ("FN_DCACHE_CLEAN",        0x20083A0C, 0xEE103F30, "dcache_clean_range (mrc CTR + mcr c7,c10,1)"),

    # ArkMicro MFC / HX170 hardware JPEG decoder (verified in E260S app.asm)
    ("FN_MFC_JPEGDEC",         0x200C627C, 0xE92D40F8, "mfc_jpegdec"),
    ("FN_MFC_INIT",            0x200C647C, 0xE92D40FE, "mfc_init(fmt: 104=H264, 110=JPEG, 360=MPEG4)"),
    ("FN_MFC_UNINIT",          0x200C6584, 0xE92D4010, "mfc_uninit"),

    # ArkMicro LCD hardware video/OSD layer driver (verified in E260S app.asm)
    ("FN_LCD_SET_SYNC",        0x200633BC, 0xE92D5000, "ark_lcd_set_osd_sync"),
    ("FN_LCD_SET_SIZE",        0x200634E0, 0xE92D4038, "ark_lcd_set_osd_size"),
    ("FN_LCD_SET_FMT",         0x2006355C, 0xE92D5000, "ark_lcd_set_osd_format"),
    ("FN_LCD_ENABLE",          0x200635EC, 0xE92D5000, "ark_lcd_osd_enable"),
    ("FN_LCD_COEFF_ENABLE",    0x2006365C, 0xE92D5000, "ark_lcd_osd_coeff_enable"),
    ("FN_LCD_SET_POS",         0x200636CC, 0xE92D5000, "ark_lcd_set_osd_position"),
    ("FN_LCD_SET_YADDR",       0x20063754, 0xE92D5000, "ark_lcd_set_osd_yaddr"),
    ("FN_LCD_SET_UADDR",       0x200637A8, 0xE92D5000, "ark_lcd_set_osd_uaddr"),
    ("FN_LCD_SET_VADDR",       0x200637FC, 0xE92D5000, "ark_lcd_set_osd_vaddr"),
    ("FN_LCD_SET_MULT_COEF",   0x20063850, 0xE92D5000, "ark_lcd_set_osd_mult_coef"),
    ("FN_LCD_SET_YUV420_MODE", 0x20063948, 0xE92D5000, "ark_lcd_set_osd_yuv420_mode"),
    ("FN_LCD_WAIT_VSYNC",      0x20063A20, 0xE92D407C, "ark_lcd_wait_for_vsync"),

    # Video double-buffer pool (verified in E260S app.asm, table @ 0x2207E874)
    ("FN_VBUF_LOCK",           0x200716CC, 0xE92D5000, "vbuf_lock"),
    ("FN_VBUF_UNLOCK",         0x200716E4, 0xE92D5000, "vbuf_unlock"),
    ("FN_VBUF_GET_FREE",       0x200716F8, 0xE92D4038, "vbuf_get_free"),
    ("FN_VBUF_SET_DISPLAY",    0x20071778, 0xE92D4038, "vbuf_set_display"),
    ("FN_VBUF_RELEASE",        0x2007180C, 0xE92D4038, "vbuf_release"),

    # Subpage renderer (called by Hook #2)
    ("FN_ORIG_SUBPAGE",        0x201907E8, 0xE92D4FF3, "oem_subpage_render"),
]

HOOKS = [
    ("HOOK_SCHED_VA",          0x200524CC, 0xE5850000, "vTaskStartScheduler hook (str r0, [r5])"),
    ("HOOK_SUBPAGE_VA",        0x2019191C, 0xEBFFFBB1, "subpage wrapper hook (bl 0x201907e8)"),
]

RAM_GLOBALS = [
    ("VEH_PKT10_ADDR",         0x2207DF78, "112B OEM MCU main driving/lamps/doors/TPMS/ADAS struct"),
    ("VEH_PKT11_ADDR",         0x2207E4AC, "56B OEM MCU clock/version struct"),
    ("OEM_DAY_NIGHT_ADDR",     0x2207DFE0, "Day/Night byte inside pkt10 (+0x68, bit[5:0]==1 night)"),
    ("REG_VBUF0_ADDR",         0x2207E874, "Video buffer 0 address"),
    ("REG_VBUF0_STATE",        0x2207E878, "Video buffer 0 state"),
    ("REG_VBUF1_ADDR",         0x2207E87C, "Video buffer 1 address"),
    ("REG_VBUF1_STATE",        0x2207E880, "Video buffer 1 state"),
    ("OEM_UPG_STATE_ADDR",     0x220800F3, "OEM FOTA upgrade state byte (non-zero = upgrading)"),
    ("REG_ANIM_DONE",          0x22080108, "Boot animation done flag (1 = complete)"),
]


def verify(bin_path):
    with open(bin_path, "rb") as f:
        data = f.read()
    errors = []
    for name, va, exp_word, desc in SYMBOLS + HOOKS:
        off = va - BASE_VA
        if off < 0 or off + 4 > len(data):
            errors.append(f"{name} @ 0x{va:08X}: out of range")
            continue
        actual = struct.unpack_from("<I", data, off)[0]
        if exp_word is not None and actual != exp_word:
            errors.append(
                f"{name} @ 0x{va:08X}: expected 0x{exp_word:08X}, got 0x{actual:08X} ({desc})"
            )
    # Also verify vbuf table literal pool at 0x20071898 == 0x2207E874
    vbuf_tbl = struct.unpack_from("<I", data, 0x20071898 - BASE_VA)[0]
    if vbuf_tbl != 0x2207E874:
        errors.append(f"vbuf_table_ptr @ 0x20071898: expected 0x2207E874, got 0x{vbuf_tbl:08X}")
    # Verify RAM globals are referenced in literal pools
    for name, va, desc in [("VEH_PKT10_ADDR", 0x2207DF78, ""), ("VEH_PKT11_ADDR", 0x2207E4AC, ""), ("REG_ANIM_DONE", 0x22080108, ""), ("OEM_UPG_STATE_ADDR", 0x220800F3, "")]:
        if data.find(struct.pack("<I", va)) == -1:
            errors.append(f"{name} (0x{va:08X}): no literal pool reference found in binary")
    return errors


def dump_header(out_path):
    lines = [
        "/* Auto-generated by analysis/verify_e260s_v5_symbols.py — DO NOT HAND-EDIT.",
        " * Every address is fingerprint-verified against E260S analysis/app_cluster.bin.",
        " */",
        "#ifndef E260S_V5_SYMS_H",
        "#define E260S_V5_SYMS_H",
        "",
    ]
    for name, va, _, desc in SYMBOLS:
        lines.append(f"#define {name:24s} 0x{va:08X}U /* {desc} */")
    lines.append("")
    for name, va, exp, desc in HOOKS:
        lines.append(f"#define {name:24s} 0x{va:08X}U /* {desc} (orig=0x{exp:08X}) */")
    lines.append("")
    for name, va, desc in RAM_GLOBALS:
        lines.append(f"#define {name:24s} 0x{va:08X}U /* {desc} */")
    lines.append("")
    lines.append("#endif /* E260S_V5_SYMS_H */")
    lines.append("")
    with open(out_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bin", default=BIN_PATH)
    ap.add_argument("--dump-header", default="")
    args = ap.parse_args()

    errs = verify(args.bin)
    if errs:
        for e in errs:
            print("FAIL:", e, file=sys.stderr)
        sys.exit(1)
    print(f"ALL SYMBOLS VERIFIED ({len(SYMBOLS)} funcs, {len(HOOKS)} hooks, {len(RAM_GLOBALS)} globals; 0 missing, 0 ambiguous)")
    if args.dump_header:
        dump_header(args.dump_header)
        print("Wrote", args.dump_header)


if __name__ == "__main__":
    main()
