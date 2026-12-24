#!/usr/bin/env python3
"""Find 0x2008e248 registration site + socket-layer function-name strings."""
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)

def word_refs(va):
    pat = struct.pack("<I", va)
    out = []
    off = 0
    while True:
        j = data.find(pat, off)
        if j < 0:
            break
        out.append(BASE + j)
        off = j + 1
    return out

def fn_start_below(va, back=0x4000):
    best = None
    for a in range(va - back, va, 4):
        off = a - BASE
        try:
            i = next(md.disasm(data[off:off + 4], a))
        except StopIteration:
            continue
        if i.mnemonic.startswith("push") and "lr" in i.op_str:
            best = a
    return best

def try_decode(va, limit=0x4000):
    out = []
    off = va - BASE
    for i in md.disasm(data[off:off + limit], va):
        out.append(i)
        m = i.mnemonic
        if m.startswith("pop") and "pc" in i.op_str:
            break
        if m.startswith("ldm") and "sp!" in i.op_str and "pc" in i.op_str:
            break
        if m == "bx" and i.op_str == "lr":
            break
        if len(out) > limit // 2:
            break
    return out

def dump(va, n=300):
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

print("=== word refs to processor 0x2008e248 ===")
for r in word_refs(0x2008e248):
    fs = fn_start_below(r, 0x800)
    print("ref %08x  (nearest push-func %s)" % (r, hex(fs) if fs else "?"))

print("\n=== strings near function-name clusters ===")
def cstr(va):
    off = va - BASE
    end = data.find(b"\x00", off)
    return data[off:end].decode("ascii", "replace")

for lo, hi in [(0x2026f700, 0x2026fa00), (0x20274800, 0x20274c00)]:
    print("-- cluster %08x..%08x" % (lo, hi))
    off = lo - BASE
    while off < hi - BASE:
        end = data.find(b"\x00", off)
        if end < 0:
            break
        s = data[off:end]
        if len(s) >= 4 and all(32 <= c < 127 for c in s):
            va = BASE + off
            print("  %08x: %s" % (va, s.decode()))
        off = end + 1
        if (off - BASE) % 1 != 0:
            off = (off - BASE)

print("\n=== task-like fn 0x2008d108 ===")
dump(0x2008d108, 200)
