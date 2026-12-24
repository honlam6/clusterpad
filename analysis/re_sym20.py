import capstone
BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

def dump(va, n=160, label=""):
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

dump(0x20051cbc, 120, "0x20051cbc")

# all bl to it
sites = []
for i in md.disasm(data, BASE):
    if i.mnemonic == "bl" and i.op_str == "#0x20051cbc":
        sites.append(i.address)
print("\nbl sites:", [hex(a) for a in sites])
