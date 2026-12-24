#!/usr/bin/env python3
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)

def dump(va, n=600, label=""):
    print("\n===== %s @ %08x =====" % (label, va))
    off = va - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x8000], va):
        print("%08x: %-8s %s" % (i.address, i.mnemonic, i.op_str))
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

for va, n, lb in [
    (0x2008f7e4, 60, "recv wrapper small"),
    (0x2008d958, 40, "helper d958"),
    (0x2008d960, 40, "helper d960"),
    (0x2008d75c, 200, "tfr recv?"),
]:
    dump(va, n, lb)
