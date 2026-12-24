import capstone
BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

def dump(va, n=220, label=""):
    print("\n===== %s @ %08x =====" % (label, va))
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

# find fn start below 0x20013978
fs = None
for a in range(0x20013978 - 0x800, 0x20013978, 4):
    off = a - BASE
    try:
        i = next(md.disasm(data[off:off + 4], a))
    except StopIteration:
        continue
    if i.mnemonic.startswith("push") and "lr" in i.op_str:
        fs = a
dump(fs, 200, "x@0x10 y@0x14 writer")
dump(0x2005b114, 60, "rect helper")
