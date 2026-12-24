#!/usr/bin/env python3
"""Recursive-descent disassembly to build a real function table + call graph."""
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.detail = True

POP_PC = None

def read_word(va):
    off = va - BASE
    if 0 <= off <= len(data) - 4:
        return struct.unpack_from("<I", data, off)[0]
    return None

funcs = {}      # start -> set of call targets
func_start = {} # addr -> True
callers = {}    # target -> set(caller)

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

def scan(start, depth=0):
    if start in funcs or depth > 400:
        return
    ins = try_decode(start)
    if len(ins) < 3:
        return
    if not (ins[0].mnemonic.startswith(("push", "ldm")) or ins[0].mnemonic in
            ("ldr", "mov", "sub", "str", "stm", "cmp", "b", "b.w", "nop", "movs", "add", "adds")):
        return
    targets = set()
    for i in ins:
        if i.mnemonic in ("bl", "blx") and i.op_str.startswith("#"):
            try:
                t = int(i.op_str[1:].split(",")[0], 16)
                targets.add(t)
            except ValueError:
                pass
    funcs[start] = targets
    for t in targets:
        callers.setdefault(t, set()).add(start)
        if (t & 1) == 0:
            scan(t, depth + 1)
    # follow conditional branches inside (they stay in-range; capstone linear covers)

SEEDS = [0x2008d020, 0x2005c540, 0x20052fc0, 0x20051d98, 0x2004fdf8,
         0x200603fc, 0x20060c90, 0x2008d108,
         0x20159cd4, 0x20157358, 0x20150e50, 0x2014f32c, 0x201b429c,
         0x2014cbf8, 0x2014d1e8, 0x2015108c]
for s in SEEDS:
    scan(s)
print("funcs discovered: %d" % len(funcs))

def fn_of(va):
    best = None
    for f in funcs:
        end = f + 0x2000
        if f <= va < end:
            if best is None or f > best:
                best = f
    return best

def dump_fn(start, limit=500):
    off = start - BASE
    n = 0
    for i in md.disasm(data[off:off + 0x2000], start):
        print("%08x: %-8s %s" % (i.address, i.mnemonic, i.op_str))
        n += 1
        if i.mnemonic.startswith("pop") and "pc" in i.op_str:
            break
        if i.mnemonic == "bx" and i.op_str == "lr":
            break
        if n >= limit:
            print("...trunc")
            break

# 1) who contains the 114 hook site, and its callers chain
h = 0x2008EC80
best = None
for f in funcs:
    if f <= h:
        ins = try_decode(f)
        if ins and ins[-1].address + ins[-1].size > h:
            if best is None or f > best:
                best = f
print("\n114 processor func:", hex(best) if best else None)
if best:
    print("callers:", [hex(c) for c in callers.get(best, set())])
    for c in sorted(callers.get(best, set())):
        print("\n--- caller %08x ---" % c)
        dump_fn(c, 160)
