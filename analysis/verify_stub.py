import struct, capstone
BASE = 0x1FFC0000
blob = open("/Users/honlam/.zcode/workspace/draft-e618d32c-7510-4272-863c-eda8f01a553c/car-cluster-tools/firmware/update_final.bin", "rb").read()
STUB_OFF = 0x2C9700
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
stub = blob[STUB_OFF:STUB_OFF + 4600]
k = 0
bad = 0
for i in md.disasm(stub, 0x20289700):
    if k < 8 or i.mnemonic in ("bl", "b", "bx", "blx") and i.op_str.startswith("#"):
        pass
    k += 1
# check hook sites
for va, off in [(0x2008EC80, 0x2008EC80 - BASE), (0x200524CC, 0x200524CC - BASE)]:
    w = struct.unpack_from("<I", blob, off)[0]
    print("hook @ %08x = %08x" % (va, w))
# disasm first 20 insns of stub
print("--- stub head ---")
for i in list(md.disasm(stub, 0x20289700))[:12]:
    print("%08x: %-8s %s" % (i.address, i.mnemonic, i.op_str))
# verify all bl/b targets land inside stub
for i in md.disasm(stub, 0x20289700):
    if i.mnemonic in ("bl", "b") and i.op_str.startswith("#"):
        t = int(i.op_str[1:].split(",")[0], 16)
        if not (0x20289700 <= t < 0x20289700 + 2344) and not (0x2008f7a0 <= t <= 0x2008f7a4):
            print("SUSPECT branch %08x -> %08x" % (i.address, t))
            bad += 1
print("insns:", k, "suspect:", bad)
