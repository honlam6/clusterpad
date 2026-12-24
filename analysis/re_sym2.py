#!/usr/bin/env python3
"""Follow-up: dump TCP server loop, task-create internals, socket API candidates."""
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

insns = {}
bl_targets = set()
for i in md.disasm(data, BASE):
    insns[i.address] = (i.mnemonic, i.op_str)
    if i.mnemonic in ("bl", "blx") and i.op_str.startswith("#"):
        try:
            bl_targets.add(int(i.op_str[1:].split(",")[0], 16))
        except ValueError:
            pass
addrs = sorted(insns)

def func_bounds(va):
    lo = 0
    for t in bl_targets:
        if t <= va:
            lo = t
        else:
            break
    hi = None
    for t in bl_targets:
        if t > va:
            hi = t
            break
    return lo, (hi if hi else lo + 0x800)

def dump(lo, hi, limit=500):
    n = 0
    for a in addrs:
        if lo <= a < hi:
            m, o = insns[a]
            tag = "  <== START" if a in bl_targets and a == lo else ""
            print("%08x: %-8s %s%s" % (a, m, o, tag))
            n += 1
            if n >= limit:
                print("...trunc")
                break

def callers(target):
    out = []
    for a, (m, o) in insns.items():
        if m in ("bl", "blx") and o.startswith("#"):
            try:
                if int(o[1:].split(",")[0], 16) == target:
                    out.append(a)
            except ValueError:
                pass
    return out

print("=== command processor containing 0x2008EC80 ===")
lo, hi = func_bounds(0x2008EC80)
print("bounds %08x..%08x" % (lo, hi))
print("callers:", [hex(c) for c in callers(lo)][:20])

print("\n=== server loop candidates: dump 0x2008d100..0x2008ec80 ===")
dump(0x2008d108, 0x2008EC80, limit=400)

print("\n=== 0x20060838 (prvInitialiseNewTask?) ===")
lo, hi = func_bounds(0x20060838)
print("bounds %08x..%08x" % (lo, hi))
dump(lo, hi, limit=120)
print("callers of %08x:" % lo, [hex(c) for c in callers(lo)][:30])

print("\n=== xReqSockets string xrefs ===")
for s in ["xReqSockets", "Socket", "socket"]:
    b = s.encode()
    j = data.find(b, 0x240000)
    if j > 0:
        print("str '%s' @ %08x" % (s, BASE + j))
        pat = struct.pack("<I", BASE + j)
        off = 0
        refs = []
        while True:
            k = data.find(pat, off)
            if k < 0:
                break
            if k % 4 == 0:
                refs.append(BASE + k)
            off = k + 1
        print("  word refs:", [hex(r) for r in refs[:6]])
