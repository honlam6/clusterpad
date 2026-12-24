#!/usr/bin/env python3
"""Find xTaskCreate via idle-task creation; pattern-scan widget_move/resize."""
import re
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

def dump(va, n=260, label=""):
    print("\n===== %s @ %08x =====" % (label, va))
    off = va - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x4000], va):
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

print("assert strings: %08x=%r  %08x=%r" % (
    0x20249308, data[0x20249308 - BASE:0x20249308 - BASE + 40].split(b"\0")[0],
    0x20243bac, data[0x20243bac - BASE:0x20243bac - BASE + 40].split(b"\0")[0]))

# find function that loads "IDLE" (0x20285824) from pool 0x20053024 -> vTaskStartScheduler
pool_loads = {}
for i in md.disasm(data, BASE):
    if i.mnemonic.startswith("ldr") and "[pc" in i.op_str:
        m = re.search(r"\[pc, #(-?\w+)\]", i.op_str)
        if m:
            pa = i.address + 8 + int(m.group(1), 0)
            if pa == 0x20053024:
                pool_loads.setdefault(pa, []).append(i.address)
print("IDLE-pool load sites:", [hex(a) for a in pool_loads.get(0x20053024, [])])
for s in pool_loads.get(0x20053024, [])[:2]:
    fs = None
    for a in range(s - 0x1000, s, 4):
        off = a - BASE
        try:
            i = next(md.disasm(data[off:off + 4], a))
        except StopIteration:
            continue
        if i.mnemonic.startswith("push") and "lr" in i.op_str:
            fs = a
    if fs:
        dump(fs, 240, "vTaskStartScheduler?")

# widget_move/resize pattern scan in widget.c region
print("\n=== widget move/resize pattern scan (0x20140000..0x201b6000) ===")
seq = []
for i in md.disasm(data[0x20140000 - BASE:0x201b6000 - BASE], 0x20140000):
    seq.append((i.address, i.mnemonic, i.op_str))
for j in range(len(seq) - 8):
    a0, m0, o0 = seq[j]
    if not (m0.startswith("push") and "lr" in o0):
        continue
    body = seq[j:j + 9]
    ops = [t[2] for t in body]
    mn = [t[1] for t in body]
    strh = [k for k, t in enumerate(body) if t[1] == "strh"]
    inval = [k for k, t in enumerate(body) if t[1] == "bl" and t[2] == "#0x20157358"]
    if inval and len(strh) >= 2:
        pairs = []
        for k in strh:
            mm = re.match(r"(r\d+), \[(r\d+), #(\w+)\]", ops[k])
            if mm:
                pairs.append((mm.group(1), mm.group(2), mm.group(3)))
        if pairs:
            print("cand @ %08x: strh %s bl_inval@+%d" % (a0, pairs, inval[0]))
