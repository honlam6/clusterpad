#!/usr/bin/env python3
"""Locate FreeRTOS-Plus-TCP socket API + task functions in cluster app image."""
import re
import struct
import sys

BASE = 0x20000000
path = "analysis/app_cluster.bin"
data = open(path, "rb").read()
print("image 0x%X..0x%X (%d bytes)" % (BASE, BASE + len(data), len(data)))

import capstone
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

# Pass 1: linear disassembly, collect bl/blx targets
bl_targets = set()
insns = {}
count = 0
for i in md.disasm(data, BASE):
    count += 1
    insns[i.address] = (i.mnemonic, i.op_str, i.size)
    if i.mnemonic in ("bl", "blx") and i.op_str.startswith("#"):
        try:
            t = int(i.op_str[1:].split(",")[0], 16)
            bl_targets.add(t)
        except ValueError:
            pass
print("disassembled %d insns, %d bl targets" % (count, len(bl_targets)))

def find_str(s):
    out = []
    b = s.encode()
    off = 0
    while True:
        j = data.find(b, off)
        if j < 0:
            break
        out.append(BASE + j)
        off = j + 1
    return out

def xrefs_word(va):
    """file offsets where the 4-byte LE word == va (literal pool references)."""
    pat = struct.pack("<I", va)
    out = []
    off = 0
    while True:
        j = data.find(pat, off)
        if j < 0:
            break
        if j % 4 == 0:
            out.append(BASE + j)
        off = j + 1
    return out

def enclosing_func(va):
    """nearest bl-target below va (heuristic function start)."""
    cands = [t for t in bl_targets if t <= va]
    return max(cands) if cands else None

def disasm_range(lo, hi, limit=400):
    out = []
    n = 0
    for a in sorted(insns):
        if lo <= a < hi:
            m, o, sz = insns[a]
            tag = ""
            if a in bl_targets:
                tag = "  <== FUNC START"
            out.append("%08x: %-8s %s%s" % (a, m, o, tag))
            n += 1
            if n >= limit:
                out.append("...truncated")
                break
    return "\n".join(out)

anchors = ["FreeRTOS_Sockets.c", "Tmr Svc", "vCreateNCMLogClientSocket",
           "IDLE", "FreeRTOS_TCP_IP.c", "FreeRTOS_IP.c"]
report = {}
for s in anchors:
    for va in find_str(s):
        refs = xrefs_word(va)
        funcs = sorted({enclosing_func(r) for r in refs if enclosing_func(r)})
        report[s] = (va, refs, funcs)
        print("STR '%s' @ %08x  refs=%s  funcs=%s" % (
            s, va, [hex(r) for r in refs[:8]], [hex(f) for f in funcs]))

# port 10003 literal + movw
port_funcs = set()
for r in xrefs_word(0x2723):
    f = enclosing_func(r)
    if f:
        port_funcs.add((f, r))
for m in re.finditer(b"\x23\x07.\xe3", data):
    off = m.start()
    if off % 4 == 0:
        f = enclosing_func(BASE + off)
        if f:
            port_funcs.add((f, BASE + off))
print("PORT 10003 refs:", [(hex(f), hex(r)) for f, r in sorted(port_funcs)[:10]])

# dump interesting functions for manual identification
def dump_func(start, name):
    nxt = sorted(t for t in bl_targets if t > start)
    end = nxt[0] if nxt else start + 0x400
    print("\n===== %s @ %08x .. %08x =====" % (name, start, end))
    print(disasm_range(start, end, limit=300))

for s, (va, refs, funcs) in report.items():
    for f in funcs[:6]:
        dump_func(f, "xref:" + s)

for f, r in sorted(port_funcs)[:4]:
    dump_func(f, "port10003")
