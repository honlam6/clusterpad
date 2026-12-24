import re, struct, capstone
BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

# collect instructions in region
seq = []
for i in md.disasm(data[0x20150000 - BASE:0x20170000 - BASE], 0x20150000):
    seq.append((i.address, i.mnemonic, i.op_str))

# find function starts (push ... lr)
starts = [j for j,(a,m,o) in enumerate(seq) if m.startswith("push") and "lr" in o]

def fn_of(idx):
    prev = None
    for s in starts:
        if s <= idx:
            prev = s
        else:
            break
    return prev

targets = {"w8": ("0x8",), "w0x10": ("0x10",), "0x14": ("0x14",), "0xc": ("0xc", "0xc")}
for j,(a,m,o) in enumerate(seq):
    if m == "strh":
        mm = re.match(r"(r\d+), \[(r\d+), #(\w+)\]", o)
        if mm and mm.group(3) in ("0x8", "0xc", "0x10", "0x14"):
            fi = fn_of(j)
            print("%08x strh %s  (fn start %s)" % (a, o, hex(seq[fi][0]) if fi else "?"))
