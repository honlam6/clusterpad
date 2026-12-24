#!/usr/bin/env python3
"""Find the function containing the 114 hook site and walk up to the TCP task loop."""
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)

def try_decode(va, limit=0x4000):
    out = []
    off = va - BASE
    for i in md.disasm(data[off:off + limit], va):
        out.append(i)
        m = i.mnemonic
        ops = i.op_str
        if m.startswith("pop") and "pc" in ops:
            break
        if m.startswith("ldm") and "sp!" in ops and "pc" in ops:
            break
        if m == "bx" and ops == "lr":
            break
        if len(out) > limit // 2:
            break
    return out

# containing function of hook site
hook = 0x2008EC80
lo = hook - 0x3000
containing = None
for a in range(lo, hook, 4):
    off = a - BASE
    if data[off:off + 2] in (b"\x00", b"\xff"):
        continue
    try:
        i = next(md.disasm(data[off:off + 4], a))
    except StopIteration:
        continue
    if i.mnemonic.startswith("push") and "lr" in i.op_str:
        body = try_decode(a)
        if body and body[-1].address + body[-1].size > hook:
            containing = a  # keep the closest one below
            break
print("114 processor:", hex(containing))
body = try_decode(containing)
print("end: %08x, insns: %d" % (body[-1].address + body[-1].size, len(body)))
bls = []
for i in body:
    if i.mnemonic in ("bl", "blx") and i.op_str.startswith("#"):
        bls.append(int(i.op_str[1:].split(",")[0], 16))
print("calls:", [hex(t) for t in bls])

# linear scan for callers of `containing`
callees_at = {}
for i in md.disasm(data, BASE):
    if i.mnemonic in ("bl", "blx") and i.op_str.startswith("#"):
        try:
            t = int(i.op_str[1:].split(",")[0], 16)
        except ValueError:
            continue
        callees_at.setdefault(t, []).append(i.address)
print("\ncallers of processor:", [hex(c) for c in callees_at.get(containing, [])])
for c in callees_at.get(containing, []):
    pass

def dump(va, n=200):
    off = va - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x4000], va):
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

for c in callees_at.get(containing, [])[:3]:
    print("\n===== caller site %08x =====" % c)
    # find function start below c
    fs = None
    for a in range(c - 0x2000, c, 4):
        off = a - BASE
        try:
            i = next(md.disasm(data[off:off + 4], a))
        except StopIteration:
            continue
        if i.mnemonic.startswith("push") and "lr" in i.op_str:
            fs = a
    if fs:
        dump(fs, 260)
