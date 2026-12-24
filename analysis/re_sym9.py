#!/usr/bin/env python3
import re
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)

TARGETS = {0x2008d0ec: "str:xReqSockets", 0x2008d0f0: "str:recv_err1",
           0x2008d0f8: "str:xTfrSockets", 0x20090048: "str:recv_err2",
           0x2026f84c: "str:log resend", 0x2026f884: "str:NCM frame len"}

# scan ldr pc-relative in region, resolve literal address
hits = {}
for i in md.disasm(data[0x2008b000 - BASE:0x20092000 - BASE], 0x2008b000):
    if i.mnemonic.startswith("ldr") and "pc" in i.op_str:
        m = re.search(r"\[pc, #(\w+)\]", i.op_str)
        if m:
            imm = int(m.group(1), 0)
            pa = i.address + 8 + imm
            if pa in TARGETS:
                hits.setdefault(TARGETS[pa], []).append(i.address)
for k, v in hits.items():
    print(k, "->", [hex(a) for a in v])

def dump(va, n=500, label=""):
    print("\n===== %s @ %08x =====" % (label, va))
    off = va - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x8000], va):
        ann = ""
        if i.mnemonic.startswith("ldr") and "[pc" in i.op_str:
            m = re.search(r"\[pc, #(\w+)\]", i.op_str)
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

dump(0x2008dc1c, 300, "response frame sender")
