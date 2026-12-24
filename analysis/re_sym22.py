import capstone
BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

off = 0x200b6218 - BASE
k = 0
for i in md.disasm(data[off:off + 0x200], 0x200b6218):
    print("%08x: %-8s %s" % (i.address, i.mnemonic, i.op_str))
    k += 1
    if k > 70:
        break
