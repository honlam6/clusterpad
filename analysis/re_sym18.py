import re, capstone
BASE = 0x20000000
data = open("analysis/app_cluster.bin", "rb").read()
md = capstone.Cs(capstone.CS_ARCH_ARM, capstone.CS_MODE_ARM)
md.skipdata = True

seq = []
for i in md.disasm(data, BASE):
    seq.append((i.address, i.mnemonic, i.op_str))

# all strh with [reg, #imm] or [reg]
strhs = []
for idx, (a, m, o) in enumerate(seq):
    if m == "strh":
        mm = re.match(r"(r\d+), \[(r\d+)(?:, #(\w+))?\]", o)
        if mm:
            strhs.append((idx, a, mm.group(1), mm.group(2), mm.group(3) or "0"))

print("total strh:", len(strhs))
# pairs: same base reg, second within 8 insns, offsets differ
seen = {}
for i in range(len(strhs) - 1):
    i1, a1, rd1, rb, off1 = strhs[i]
    for j in range(i + 1, min(i + 9, len(strhs))):
        i2, a2, rd2, rb2, off2 = strhs[j]
        if rb2 == rb and off1 != off2:
            key = (off1, off2)
            seen.setdefault(key, []).append((hex(a1), hex(a2), rb))
for k, v in sorted(seen.items()):
    print("offset pair %s: %d sites, e.g. %s" % (k, len(v), v[:3]))
