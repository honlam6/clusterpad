import re, struct, capstone
BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

seq = list(md.disasm(data, BASE))
fn_starts = [a for a, m, o in [(i.address, i.mnemonic, i.op_str) for i in seq]
             if m.startswith("push") and "lr" in o]

def fn_of(a):
    best = None
    for s in fn_starts:
        if s <= a: best = s
        else: break
    return best

# functions containing strh to ALL of 8, 0xc, 0x10, 0x14 (same or any base)
hits = {}
for i in seq:
    if i.mnemonic == "strh":
        mm = re.match(r"(r\d+), \[(r\d+), #(\w+)\]", i.op_str)
        if mm and mm.group(3) in ("8", "0xc", "0x10", "0x14"):
            f = fn_of(i.address)
            if f is not None:
                hits.setdefault(f, set()).add(mm.group(3))

perfect = [(f, offs) for f, offs in hits.items() if len(offs) >= 4]
print("functions with all 4 int16 field writes:", len(perfect))
for f, offs in sorted(perfect):
    print("%08x offs=%s" % (f, sorted(offs)))
