#!/usr/bin/env python3
import re
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

# pool_addr -> load sites (global)
pool_loads = {}
for i in md.disasm(data, BASE):
    if i.mnemonic.startswith("ldr") and "[pc" in i.op_str:
        m = re.search(r"\[pc, #(-?\w+)\]", i.op_str)
        if m:
            imm = int(m.group(1), 0)
            pa = i.address + 8 + imm
            pool_loads.setdefault(pa, []).append(i.address)

print("total literal loads:", sum(len(v) for v in pool_loads.values()))

def show(paddr):
    sites = pool_loads.get(paddr, [])
    print("pool %08x load sites:" % paddr, [hex(a) for a in sites[:8]])

for pa in (0x2008d0ec, 0x2008d0f0, 0x2008d0f8, 0x20090048):
    show(pa)

# also: who loads the send-fn? sanity check known: 0x200b63b8 via word refs
def word_refs(va):
    pat = struct.pack("<I", va)
    out, off = [], 0
    while True:
        j = data.find(pat, off)
        if j < 0:
            break
        out.append(BASE + j)
        off = j + 1
    return out

print("\nword refs 0x200b63b8:", [hex(x) for x in word_refs(0x200b63b8)])
print("word refs 0x200521b8 (vTaskDelay):", [hex(x) for x in word_refs(0x200521b8)][:10])

# dump around each load site for recv pools
def dump(va, n=400, label=""):
    print("\n===== %s @ %08x =====" % (label, va))
    off = va - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x6000], va):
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

sites = pool_loads.get(0x2008d0f0, [])
for s in sites[:2]:
    fs = None
    for a in range(s - 0x1500, s, 4):
        off = a - BASE
        try:
            i = next(md.disasm(data[off:off + 4], a))
        except StopIteration:
            continue
        if i.mnemonic.startswith("push") and "lr" in i.op_str:
            fs = a
    dump(fs, 300, "recv caller")

sites2 = pool_loads.get(0x20090048, [])
for s in sites2[:2]:
    print("\nrecv_err2 load site:", hex(s))
    fs = None
    for a in range(s - 0x1500, s, 4):
        off = a - BASE
        try:
            i = next(md.disasm(data[off:off + 4], a))
        except StopIteration:
            continue
        if i.mnemonic.startswith("push") and "lr" in i.op_str:
            fs = a
    dump(fs, 300, "recv caller2")
