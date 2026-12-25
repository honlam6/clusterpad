import os, struct, sys, capstone

HERE = os.path.dirname(os.path.abspath(__file__))
BIN = os.path.join(HERE, "..", "firmware", "update_final.bin")
BASE = 0x1FFC0000
STUB_OFF = 0x2C9700
STUB_VA = 0x20289700
STUB_SCAN = 0x10000  # 64 KB scan window matching SafetyGuard v3.0

blob = open(BIN, "rb").read()
app_off, app_size = struct.unpack_from("<II", blob, 0x1C)
print("app_off=0x%x app_size=0x%x end=0x%x" % (app_off, app_size, app_off + app_size))
for name, va in [("HOOK1(cmd114)", 0x2008EC80), ("HOOK2(sched)", 0x200524CC), ("HOOK3(awtk_step)", 0x201B34A8)]:
    word = struct.unpack_from("<I", blob, va - BASE)[0]
    op = word >> 24
    imm24 = word & 0xFFFFFF
    if imm24 & 0x800000:
        imm24 -= 0x1000000
    target = (va + 8 + (imm24 << 2)) & 0xFFFFFFFF
    print("  %-18s @ 0x%08x = 0x%08x (op=0x%02x -> 0x%08x)" % (name, va, word, op, target))
    assert op in (0xEA, 0xEB), f"invalid hook opcode at {name}"
    assert STUB_VA <= target < STUB_VA + STUB_SCAN, f"hook target out of stub: 0x{target:08x}"

stub = blob[STUB_OFF:STUB_OFF + STUB_SCAN]
last = max(i for i, b in enumerate(stub) if b != 0xFF)
stub = stub[:last + 1]
assert app_off + app_size >= STUB_OFF + len(stub), "stub exceeds app partition"
print("stub bytes: %d (0x%x)" % (len(stub), len(stub)))

# Disassemble only the code portion (everything before .rodata; verify all B/BL targets)
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True
insns = list(md.disasm(stub, STUB_VA))
print("decoded entries:", len(insns))

# Restrict branch target checks to code section (skip string/rodata table tail)
# Look up where rodata begins by checking known string "custom_date" inside stub
rodata_off = stub.find(b"custom_date")
code_end_va = STUB_VA + (rodata_off if rodata_off > 0 else len(stub))
print("code region: 0x%08x..0x%08x (%d bytes)" % (STUB_VA, code_end_va, code_end_va - STUB_VA))

bad = 0
for i in insns:
    if i.address >= code_end_va:
        break
    if i.mnemonic in ("bl", "b") and i.op_str.startswith("#0x"):
        t = int(i.op_str[1:].split(",")[0], 16)
        inside_stub = STUB_VA <= t < code_end_va
        known_ext = (0x2004c000 <= t < 0x201c0000)
        if not inside_stub and not known_ext:
            print("SUSPECT branch 0x%08x -> 0x%08x (%s %s)" % (i.address, t, i.mnemonic, i.op_str))
            bad += 1
print("suspect branches:", bad)
sys.exit(1 if bad else 0)
