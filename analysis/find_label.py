import re, struct, capstone
BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

# exact "label\0" string occurrences with context
cands = []
off = 0
while True:
    j = data.find(b"label\x00", off)
    if j < 0: break
    ctx = data[max(0, j-16):j]
    cands.append(BASE + j)
    off = j + 1
print("'label' occurrences:", [hex(a) for a in cands])

def word_refs(va):
    pat = struct.pack("<I", va)
    out, off = [], 0
    while True:
        k = data.find(pat, off)
        if k < 0: break
        out.append(BASE + k)
        off = k + 1
    return out

def fn_start_below(va, back=0x1000):
    best = None
    for a in range(va - back, va, 4):
        o = a - BASE
        try:
            i = next(md.disasm(data[o:o+4], a))
        except StopIteration:
            continue
        if i.mnemonic.startswith("push") and "lr" in i.op_str:
            best = a
    return best

for va in cands:
    refs = word_refs(va)
    if not refs:
        continue
    for r in refs:
        fs = fn_start_below(r)
        print("str %08x ref %08x -> fn %s" % (va, r, hex(fs) if fs else "?"))
