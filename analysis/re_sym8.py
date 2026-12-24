#!/usr/bin/env python3
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)

def dump(va, n=800, label=""):
    print("\n===== %s @ %08x =====" % (label, va))
    off = va - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x8000], va):
        ann = ""
        if i.mnemonic.startswith("ldr") and "[pc" in i.op_str:
            # resolve literal pool word
            import re
            m = re.search(r"\[pc, #(\w+)\]", i.op_str)
            if m:
                imm = int(m.group(1), 0)
                pa = i.address + 8 + imm
                wo = pa - BASE
                if 0 <= wo <= len(data) - 4:
                    import struct
                    w = struct.unpack_from("<I", data, wo)[0]
                    ann = "  ; [%08x] = %08x" % (pa, w)
        print("%08x: %-8s %s%s" % (i.address, i.mnemonic, i.op_str, ann))
        k += 1
        if i.mnemonic.startswith("pop") and "pc" in i.op_str:
            break
        if i.mnemonic.startswith("ldm") and "sp!" in i.op_str and "pc" in i.op_str:
            break
        if i.mnemonic == "bx" and i.op_str == "lr":
            break
        if k >= n:
            print("...trunc")
            break

dump(0x2008c378, 400, "fota transfer orchestration")
dump(0x200b3f28, 150, "sdk recv?")
dump(0x200bb2c8, 150, "sdk bb2c8")
dump(0x200bb3a4, 150, "sdk bb3a4")
