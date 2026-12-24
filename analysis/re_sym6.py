#!/usr/bin/env python3
"""Xref FreeRTOS_recv strings -> socket-calling functions; dump them."""
import struct
import capstone

BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)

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

def dump(va, n=420):
    off = va - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x6000], va):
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

for sva, name in [(0x20274a20, "recv_err1"), (0x20274b58, "recv_err2"),
                  (0x20274a38, "xReqSockets"), (0x20274a68, "xTfrSockets")]:
    print("=== '%s' refs ===" % name)
    for r in word_refs(sva):
        # find the function start: nearest push below within 0x1200
        fs = None
        for a in range(r - 0x1200, r, 4):
            off = a - BASE
            try:
                i = next(md.disasm(data[off:off + 4], a))
            except StopIteration:
                continue
            if i.mnemonic.startswith("push") and "lr" in i.op_str:
                body = try_decode(a)
                if body and body[-1].address + body[-1].size > r:
                    fs = a
                    break
                # else keep scanning backwards
        if fs is None:
            for a in range(r - 0x1200, r, 4):
                off = a - BASE
                try:
                    i = next(md.disasm(data[off:off + 4], a))
                except StopIteration:
                    continue
                if i.mnemonic.startswith("push") and "lr" in i.op_str:
                    fs = a
                    break
        print("pool ref %08x -> func %s" % (r, hex(fs) if fs else "?"))
        if fs:
            body = try_decode(fs)
            bls = []
            for i in body:
                if i.mnemonic in ("bl", "blx") and i.op_str.startswith("#"):
                    try:
                        bls.append(int(i.op_str[1:].split(",")[0], 16))
                    except ValueError:
                        pass
            print("  end %08x len %d" % (body[-1].address + body[-1].size, len(body)))
            print("  calls:", " ".join(hex(t) for t in bls))
