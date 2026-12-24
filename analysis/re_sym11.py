#!/usr/bin/env python3
import re
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

def dump(va, n=300, label=""):
    print("\n===== %s @ %08x =====" % (label, va))
    off = va - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x5000], va):
        ann = ""
        if i.mnemonic.startswith("ldr") and "[pc" in i.op_str:
            m = re.search(r"\[pc, #(-?\w+)\]", i.op_str)
            if m:
                pa = i.address + 8 + int(m.group(1), 0)
                wo = pa - BASE
                if 0 <= wo <= len(data) - 4:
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

for va, lb in [(0x2008cb88, "helper cb88"), (0x2008cbf4, "bind/connect wrapper"),
               (0x200b4cb0, "get peer cfg"), (0x200b4d90, "d90"),
               (0x200b4d28, "d28"), (0x200b4e4c, "wait evt"),
               (0x200b4df8, "wait bits")]:
    dump(va, 160, lb)

# rodata value used as setsockopt optval
print("\n[20287610] =", hex(struct.unpack_from("<I", data, 0x20287610 - BASE)[0]))
