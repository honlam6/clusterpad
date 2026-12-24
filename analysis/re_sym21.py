import capstone, re
BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

sites = []
for i in md.disasm(data, BASE):
    if i.mnemonic == "bl" and i.op_str == "#0x20051e58":
        sites.append(i.address)
print("prvInitialiseNewTask callers:", [hex(a) for a in sites])

def dump(va, n=120, label=""):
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

# dump a window before each caller to see arg setup, and find the dynamic xTaskCreate
for s in sites:
    fs = None
    for a in range(s - 0x600, s, 4):
        off = a - BASE
        try:
            i = next(md.disasm(data[off:off + 4], a))
        except StopIteration:
            continue
        if i.mnemonic.startswith("push") and "lr" in i.op_str:
            fs = a
    print("\n--- caller %08x (fn %s) ---" % (s, hex(fs) if fs else "?"))
    off = (fs if fs else s - 0x40) - BASE
    k = 0
    for i in md.disasm(data[off:off + 0x400], fs if fs else s - 0x40):
        mark = "  <<< CALL" if i.address == s else ""
        print("%08x: %-8s %s%s" % (i.address, i.mnemonic, i.op_str, mark))
        k += 1
        if i.address >= s + 0x10 or k > 60:
            break
