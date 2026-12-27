#!/usr/bin/env python3
"""Compile & statically link cp_trampoline.s + cp_firmware.c into a flat ARMv7 binary
anchored at STUB_VA = 0x20289700, resolving all ELF32-ARM relocations cleanly.

Zero external linker required (uses Apple clang --target=arm-none-eabi + pure Python ELF linker).
Outputs:
  - flat binary bytes
  - symbol address dict (must contain hook114 == STUB_VA, rev_init, awtk_step_hook)
"""
import json
import os
import shutil
import struct
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
BUILD_DIR = os.path.join(HERE, "build")
STUB_VA = 0x20289700

SHF_ALLOC = 0x2
SHT_PROGBITS = 1
SHT_SYMTAB = 2
SHT_STRTAB = 3
SHT_NOBITS = 8
SHT_REL = 9

# ARM ELF32 relocation types
R_ARM_NONE = 0
R_ARM_PC24 = 1
R_ARM_ABS32 = 2
R_ARM_REL32 = 3
R_ARM_CALL = 28
R_ARM_JUMP24 = 29
R_ARM_TARGET1 = 38
R_ARM_MOVW_ABS_NC = 43
R_ARM_MOVT_ABS = 44


def _arm_clang_cmd():
    if sys.platform == "darwin" and shutil.which("xcrun"):
        base = ["xcrun", "clang"]
    else:
        base = [shutil.which("clang") or "clang"]
    return base + [
        "--target=arm-none-eabi",
        "-march=armv7-a",
        "-marm",
        "-mfloat-abi=soft",
    ]


def assemble_recovery():
    os.makedirs(BUILD_DIR, exist_ok=True)
    rec_s = os.path.join(HERE, "stub_recovery.s")
    rec_o = os.path.join(BUILD_DIR, "stub_recovery.o")
    r = subprocess.run(_arm_clang_cmd() + ["-c", rec_s, "-o", rec_o], capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError("assemble stub_recovery.s failed:\n" + r.stderr)
    return rec_o


def compile_objects():
    os.makedirs(BUILD_DIR, exist_ok=True)
    tramp_s = os.path.join(HERE, "cp_trampoline.s")
    tramp_o = os.path.join(BUILD_DIR, "cp_trampoline.o")
    fw_c = os.path.join(HERE, "cp_firmware.c")
    fw_o = os.path.join(BUILD_DIR, "cp_firmware.o")

    common = _arm_clang_cmd()
    r1 = subprocess.run(common + ["-c", tramp_s, "-o", tramp_o], capture_output=True, text=True)
    if r1.returncode != 0:
        raise RuntimeError("assemble cp_trampoline.s failed:\n" + r1.stderr)

    cflags = [
        "-Os",
        "-ffreestanding",
        "-fno-pic",
        "-fno-pie",
        "-fno-stack-protector",
        "-fno-asynchronous-unwind-tables",
        "-fno-unwind-tables",
        "-fno-builtin",
        "-fno-common",
        "-Wall", "-Wextra", "-Wno-unused-function",
        "-c", fw_c, "-o", fw_o,
    ]
    r2 = subprocess.run(common + cflags, capture_output=True, text=True)
    if r2.returncode != 0:
        raise RuntimeError("compile cp_firmware.c failed:\n" + r2.stderr)
    if r2.stderr.strip():
        print("clang warnings:\n" + r2.stderr.strip())
    return [tramp_o, fw_o]


def parse_elf(path):
    raw = open(path, "rb").read()
    assert raw[:4] == b"\x7fELF" and raw[4] == 1 and raw[5] == 1, f"Not ELF32-LE: {path}"
    e_shoff = struct.unpack_from("<I", raw, 0x20)[0]
    e_shentsize = struct.unpack_from("<H", raw, 0x2E)[0]
    e_shnum = struct.unpack_from("<H", raw, 0x30)[0]
    e_shstrndx = struct.unpack_from("<H", raw, 0x32)[0]

    shs = []
    for i in range(e_shnum):
        fields = struct.unpack_from("<IIIIIIIIII", raw, e_shoff + i * e_shentsize)
        shs.append({
            "idx": i, "name_off": fields[0], "type": fields[1], "flags": fields[2],
            "addr": fields[3], "off": fields[4], "size": fields[5], "link": fields[6],
            "info": fields[7], "align": max(1, fields[8]), "entsize": fields[9],
        })
    shstr = raw[shs[e_shstrndx]["off"]:shs[e_shstrndx]["off"] + shs[e_shstrndx]["size"]]
    for s in shs:
        s["name"] = shstr[s["name_off"]:].split(b"\x00", 1)[0].decode("ascii", "replace")
        if s["type"] == SHT_NOBITS:
            s["data"] = bytes(s["size"])
        elif s["type"] in (SHT_PROGBITS, SHT_SYMTAB, SHT_STRTAB, SHT_REL):
            s["data"] = raw[s["off"]:s["off"] + s["size"]]
        else:
            s["data"] = b""

    sym_sec = next(s for s in shs if s["type"] == SHT_SYMTAB)
    str_sec = shs[sym_sec["link"]]
    strtab = str_sec["data"]
    syms = []
    for i in range(sym_sec["size"] // 16):
        st_name, st_value, st_size, st_info, st_other, st_shndx = struct.unpack_from(
            "<IIIBBH", sym_sec["data"], i * 16)
        nm = strtab[st_name:].split(b"\x00", 1)[0].decode("ascii", "replace")
        syms.append({
            "idx": i, "name": nm, "value": st_value, "size": st_size,
            "bind": st_info >> 4, "type": st_info & 0xF, "shndx": st_shndx,
        })

    rels = []
    for s in shs:
        if s["type"] == SHT_REL:
            target_sh = s["info"]
            for i in range(s["size"] // 8):
                roff, rinfo = struct.unpack_from("<II", s["data"], i * 8)
                rels.append((target_sh, roff, rinfo & 0xFF, rinfo >> 8))
    return {"path": path, "shs": shs, "syms": syms, "rels": rels}


def _sign_ext(val, bits):
    sign = 1 << (bits - 1)
    return (val & (sign - 1)) - (val & sign)


def _patch_movw_movt(word, val16):
    imm4 = (val16 >> 12) & 0xF
    imm12 = val16 & 0xFFF
    return (word & 0xFFF0F000) | (imm4 << 16) | imm12


def link_flat(obj_paths, base_va=STUB_VA):
    objs = [parse_elf(p) for p in obj_paths]

    # Place sections in deterministic order: .text.entry first, then .text*, .rodata*, .data*, .bss*
    def sec_order(name):
        if name == ".text.entry":
            return (0, name)
        if name.startswith(".text"):
            return (1, name)
        if name.startswith(".rodata"):
            return (2, name)
        if name.startswith(".data"):
            return (3, name)
        if name.startswith(".bss"):
            return (4, name)
        return (5, name)

    placed = []  # list of (obj_idx, sh_idx, sec_dict)
    for oi, obj in enumerate(objs):
        for s in obj["shs"]:
            if (s["flags"] & SHF_ALLOC) and s["size"] > 0:
                if s["name"].startswith(".ARM.exidx") or s["name"].startswith(".ARM.extab"):
                    continue
                placed.append((oi, s["idx"], s))
    placed.sort(key=lambda item: (sec_order(item[2]["name"]), item[0], item[1]))

    image = bytearray()
    sec_va = {}
    code_end_va = base_va
    for oi, si, s in placed:
        align = max(4, s["align"])
        pad = (-len(image)) & (align - 1)
        if pad:
            image.extend(b"\x00" * pad)
        va = base_va + len(image)
        sec_va[(oi, si)] = (va, len(image))
        image.extend(s["data"])
        if s["name"].startswith(".text"):
            code_end_va = base_va + len(image)

    # Pad total size to 4-byte boundary
    if len(image) & 3:
        image.extend(b"\x00" * (4 - (len(image) & 3)))

    # Build global symbol table
    global_syms = {"__code_end": code_end_va}
    for oi, obj in enumerate(objs):
        for sym in obj["syms"]:
            if sym["shndx"] != 0 and sym["bind"] in (1, 2) and sym["name"]:
                key = (oi, sym["shndx"])
                if key in sec_va:
                    va = sec_va[key][0] + sym["value"]
                    if sym["name"] in global_syms and sym["bind"] == 1:
                        raise ValueError(f"Duplicate global symbol: {sym['name']}")
                    global_syms[sym["name"]] = va

    # Apply all relocations
    for oi, obj in enumerate(objs):
        for target_sh, roff, rtype, symidx in obj["rels"]:
            if (oi, target_sh) not in sec_va:
                continue
            tva_base, toff_base = sec_va[(oi, target_sh)]
            p_off = toff_base + roff
            p_va = tva_base + roff

            sym = obj["syms"][symidx]
            if sym["shndx"] == 0:
                if sym["name"] not in global_syms:
                    raise ValueError(
                        f"Undefined external symbol '{sym['name']}' in {os.path.basename(obj['path'])}"
                    )
                s_va = global_syms[sym["name"]]
            else:
                if (oi, sym["shndx"]) not in sec_va:
                    raise ValueError(f"Symbol {sym['name']} in unplaced section {sym['shndx']}")
                s_va = sec_va[(oi, sym["shndx"])][0] + sym["value"]

            word = struct.unpack_from("<I", image, p_off)[0]
            if rtype == R_ARM_NONE:
                continue
            elif rtype in (R_ARM_ABS32, R_ARM_TARGET1):
                new_word = (s_va + word) & 0xFFFFFFFF
                struct.pack_into("<I", image, p_off, new_word)
            elif rtype == R_ARM_REL32:
                addend = _sign_ext(word, 32)
                new_word = (s_va + addend - p_va) & 0xFFFFFFFF
                struct.pack_into("<I", image, p_off, new_word)
            elif rtype in (R_ARM_PC24, R_ARM_CALL, R_ARM_JUMP24):
                addend = _sign_ext(word & 0xFFFFFF, 24) << 2
                delta = s_va + addend - p_va
                assert (delta & 3) == 0, f"Unaligned branch delta 0x{delta:x}"
                disp = delta >> 2
                assert -(1 << 23) <= disp < (1 << 23), f"Branch out of range: 0x{delta:x}"
                new_word = (word & 0xFF000000) | (disp & 0xFFFFFF)
                struct.pack_into("<I", image, p_off, new_word)
            elif rtype == R_ARM_MOVW_ABS_NC:
                addend = (((word >> 16) & 0xF) << 12) | (word & 0xFFF)
                if addend & 0x8000:
                    addend -= 0x10000
                val = (s_va + addend) & 0xFFFF
                struct.pack_into("<I", image, p_off, _patch_movw_movt(word, val))
            elif rtype == R_ARM_MOVT_ABS:
                addend = (((word >> 16) & 0xF) << 12) | (word & 0xFFF)
                if addend & 0x8000:
                    addend -= 0x10000
                val = ((s_va + addend) >> 16) & 0xFFFF
                struct.pack_into("<I", image, p_off, _patch_movw_movt(word, val))
            else:
                raise ValueError(f"Unsupported ARM relocation type {rtype} at 0x{p_va:08x} for {sym['name']}")

    assert global_syms.get("hook114") == base_va, (
        f"hook114 must be at 0x{base_va:08x}, got 0x{global_syms.get('hook114', 0):08x}"
    )
    assert "rev_init" in global_syms, "missing rev_init"
    assert "awtk_step_hook" in global_syms, "missing awtk_step_hook"
    assert "subpage_hook" in global_syms, "missing subpage_hook"
    return bytes(image), global_syms


def build_stub(base_va=STUB_VA):
    objs = compile_objects()
    blob, syms = link_flat(objs, base_va)
    os.makedirs(BUILD_DIR, exist_ok=True)
    sym_path = os.path.join(BUILD_DIR, "stub_symbols.json")
    with open(sym_path, "w", encoding="utf-8") as f:
        json.dump({
            "base_va": base_va,
            "size": len(blob),
            "symbols": syms,
        }, f, indent=2, sort_keys=True)
    return blob, syms


if __name__ == "__main__":
    blob, syms = build_stub()
    print(f"Built v4.0 C stub: {len(blob)} bytes @ 0x{STUB_VA:08x}..0x{STUB_VA + len(blob):08x}")
    for k in ("hook114", "rev_init", "awtk_step_hook", "subpage_hook", "cp_boot_init", "cp_ui_tick", "cp_hook114_enqueue", "cp_subpage_hook"):
        if k in syms:
            print(f"  {k:22s} = 0x{syms[k]:08x}")
