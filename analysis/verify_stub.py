#!/usr/bin/env python3
"""Strict verifier for both full (update_final.bin) and recovery (update_recovery.bin) stubs.
Validates exact symbol targets from firmware/build/stub_symbols.json and disassembles all branches.
"""
import json
import os
import struct
import sys
import capstone

HERE = os.path.dirname(os.path.abspath(__file__))
FW_DIR = os.path.normpath(os.path.join(HERE, "..", "firmware"))
FULL_BIN = os.path.join(FW_DIR, "update_final.bin")
REC_BIN = os.path.join(FW_DIR, "update_recovery.bin")
SYM_JSON = os.path.join(FW_DIR, "build", "stub_symbols.json")

BASE = 0x1FFC0000
STUB_OFF = 0x2C9700
STUB_VA = 0x20289700
STUB_SCAN = 0x10000

HOOK1_VA = 0x2008EC80
HOOK2_VA = 0x200524CC
HOOK3_VA = 0x201B34A8
HOOK4_VA = 0x2019191C
HOOK2_STOCK = 0xE5850000
HOOK3_STOCK = 0xEBFC04CD
HOOK4_STOCK = 0xEBFFFBB1

# Verified OEM target addresses used by cp_trampoline.s / cp_firmware.c
ALLOWED_EXT = {
    0x2008F7A0, 0x200524D0, 0x200B47E4, 0x201907E8, 0x200526AC,
    0x2014CBF8, 0x2014D1E8, 0x20150E50, 0x2014F32C, 0x2015108C,
    0x2015039C, 0x20159CD4, 0x201B429C, 0x20157358, 0x200A48CC,
    0x200A4B20, 0x200A4BA4, 0x200AA0E8, 0x200AA2CC, 0x20113F48,
    0x20051D98, 0x200521B8, 0x200516C0, 0x20051898, 0x2004D0A0,
    0x200B4B84, 0x200B52A0, 0x200B5E28, 0x200B60AC, 0x200B4F4C,
    0x200B63B8, 0x200B548C, 0x200B5690,
}


def decode_branch(va, word):
    op = word >> 24
    imm24 = word & 0xFFFFFF
    if imm24 & 0x800000:
        imm24 -= 0x1000000
    target = (va + 8 + (imm24 << 2)) & 0xFFFFFFFF
    return op, target


def verify_full():
    print("=== Verifying FULL firmware (update_final.bin) ===")
    blob = open(FULL_BIN, "rb").read()
    app_off, app_size = struct.unpack_from("<II", blob, 0x1C)
    print(f"app_off=0x{app_off:x} app_size=0x{app_size:x} end=0x{app_off + app_size:x}")

    syms = None
    if os.path.exists(SYM_JSON):
        syms = json.load(open(SYM_JSON, "r", encoding="utf-8"))["symbols"]

    expected = [
        ("HOOK1(cmd114)", HOOK1_VA, 0xEA, syms["hook114"] if syms else None),
        ("HOOK2(sched)", HOOK2_VA, 0xEA, syms["rev_init"] if syms else None),
        ("HOOK3(awtk_step)", HOOK3_VA, 0xEB, syms["awtk_step_hook"] if syms else None),
        ("HOOK4(subpage)", HOOK4_VA, 0xEB, syms["subpage_hook"] if syms else None),
    ]
    for name, va, want_op, want_target in expected:
        word = struct.unpack_from("<I", blob, va - BASE)[0]
        op, target = decode_branch(va, word)
        print(f"  {name:18s} @ 0x{va:08x} = 0x{word:08x} (op=0x{op:02x} -> 0x{target:08x})")
        assert op == want_op, f"{name}: opcode 0x{op:02x} != 0x{want_op:02x}"
        assert STUB_VA <= target < STUB_VA + STUB_SCAN, f"{name}: target out of stub: 0x{target:08x}"
        if want_target is not None:
            assert target == want_target, f"{name}: target 0x{target:08x} != exact symbol 0x{want_target:08x}"

    stub = blob[STUB_OFF:STUB_OFF + STUB_SCAN]
    last = max(i for i, b in enumerate(stub) if b != 0xFF)
    stub = stub[:last + 1]
    assert app_off + app_size >= STUB_OFF + len(stub), "stub exceeds app partition"
    print(f"stub bytes: {len(stub)} (0x{len(stub):x})")

    md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
    md.skipdata = True
    insns = list(md.disasm(stub, STUB_VA))

    # Use exact .text end boundary exported by link_stub.py (fallback to symbol/string scan)
    if syms and "__code_end" in syms:
        code_end_va = int(syms["__code_end"])
    else:
        rodata_off = stub.find(b"custom_date")
        if syms and "JDEC_ZIGZAG" in syms:
            rodata_off = min(rodata_off if rodata_off > 0 else len(stub), syms["JDEC_ZIGZAG"] - STUB_VA)
        code_end_va = STUB_VA + (rodata_off if rodata_off > 0 else len(stub))
    print(f"code region: 0x{STUB_VA:08x}..0x{code_end_va:08x} ({code_end_va - STUB_VA} bytes)")

    bad = 0
    for i in insns:
        if i.address >= code_end_va:
            break
        if i.mnemonic in ("bl", "b") and i.op_str.startswith("#0x"):
            t = int(i.op_str[1:].split(",")[0], 16)
            inside_stub = STUB_VA <= t < code_end_va
            if not inside_stub and t not in ALLOWED_EXT:
                print(f"SUSPECT branch 0x{i.address:08x} -> 0x{t:08x} ({i.mnemonic} {i.op_str})")
                bad += 1
    print("full suspect branches:", bad)
    return bad == 0


def verify_recovery():
    if not os.path.exists(REC_BIN):
        print("SKIP recovery (update_recovery.bin not found)")
        return True
    print("=== Verifying RECOVERY firmware (update_recovery.bin) ===")
    blob = open(REC_BIN, "rb").read()
    app_off, app_size = struct.unpack_from("<II", blob, 0x1C)
    w1 = struct.unpack_from("<I", blob, HOOK1_VA - BASE)[0]
    w2 = struct.unpack_from("<I", blob, HOOK2_VA - BASE)[0]
    w3 = struct.unpack_from("<I", blob, HOOK3_VA - BASE)[0]
    w4 = struct.unpack_from("<I", blob, HOOK4_VA - BASE)[0]
    op1, t1 = decode_branch(HOOK1_VA, w1)
    print(f"  HOOK1 @ 0x{HOOK1_VA:08x} = 0x{w1:08x} -> 0x{t1:08x}")
    print(f"  HOOK2 @ 0x{HOOK2_VA:08x} = 0x{w2:08x} (must be stock 0x{HOOK2_STOCK:08x})")
    print(f"  HOOK3 @ 0x{HOOK3_VA:08x} = 0x{w3:08x} (must be stock 0x{HOOK3_STOCK:08x})")
    print(f"  HOOK4 @ 0x{HOOK4_VA:08x} = 0x{w4:08x} (must be stock 0x{HOOK4_STOCK:08x})")
    assert op1 == 0xEA and t1 == STUB_VA, f"recovery HOOK1 invalid: 0x{w1:08x} -> 0x{t1:08x}"
    assert w2 == HOOK2_STOCK, f"recovery HOOK2 mutated: 0x{w2:08x}"
    assert w3 == HOOK3_STOCK, f"recovery HOOK3 mutated: 0x{w3:08x}"
    assert w4 == HOOK4_STOCK, f"recovery HOOK4 mutated: 0x{w4:08x}"
    assert app_off == 0x40000 and app_off + app_size <= 0x3C0000
    print("recovery checks PASSED")
    return True


def verify_v5():
    v5_bin = os.path.join(FW_DIR, "update_v5.bin")
    v5_sym = os.path.join(FW_DIR, "build_v5", "v5_symbols.json")
    if not os.path.exists(v5_bin):
        print("SKIP v5 (update_v5.bin not found)")
        return True
    print("=== Verifying V5 firmware (update_v5.bin) ===")
    blob = open(v5_bin, "rb").read()
    app_off, app_size = struct.unpack_from("<II", blob, 0x1C)
    syms = json.load(open(v5_sym, "r", encoding="utf-8"))["symbols"]

    w_sched = struct.unpack_from("<I", blob, HOOK2_VA - BASE)[0]
    w_sub   = struct.unpack_from("<I", blob, HOOK4_VA - BASE)[0]
    w_awtk  = struct.unpack_from("<I", blob, HOOK3_VA - BASE)[0]
    op_s, tgt_s = decode_branch(HOOK2_VA, w_sched)
    op_p, tgt_p = decode_branch(HOOK4_VA, w_sub)
    assert op_s == 0xEA and tgt_s == syms["cp5_sched_hook"], f"v5 sched hook mismatch: 0x{tgt_s:08x}"
    assert op_p == 0xEB and tgt_p == syms["cp5_subpage_tramp"], f"v5 subpage hook mismatch: 0x{tgt_p:08x}"
    assert w_awtk == HOOK3_STOCK, f"v5 must NOT modify AWTK step hook: 0x{w_awtk:08x}"

    code_end_va = int(syms["__code_end"])
    stub_end_va = int(syms["__stub_end"])
    assert app_off + app_size >= STUB_OFF + (stub_end_va - STUB_VA), "v5 stub exceeds app partition"
    stub = blob[STUB_OFF:STUB_OFF + (code_end_va - STUB_VA)]
    md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
    md.skipdata = True
    bad = 0
    for i in md.disasm(stub, STUB_VA):
        if i.mnemonic in ("bl", "b") and i.op_str.startswith("#0x"):
            t = int(i.op_str[1:].split(",")[0], 16)
            if not (STUB_VA <= t < code_end_va) and t not in ALLOWED_EXT:
                print(f"SUSPECT v5 branch 0x{i.address:08x} -> 0x{t:08x} ({i.mnemonic} {i.op_str})")
                bad += 1
    print(f"v5 code bytes: {len(stub)}, suspect branches: {bad}")
    return bad == 0


if __name__ == "__main__":
    if "--v5" in sys.argv:
        sys.exit(0 if verify_v5() else 1)
    ok1 = verify_full()
    ok2 = verify_recovery()
    ok3 = verify_v5()
    sys.exit(0 if (ok1 and ok2 and ok3) else 1)

