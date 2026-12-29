#!/usr/bin/env python3
"""ClusterPad v5.0 ARMv7 firmware builder (E260S / HV10260P).

Builds the minimal 2-hook hardware-JPEG display + full telemetry engine:
  - Hook #1 (0x200524CC): b cp5_sched_hook (launches cp5_ctrl & cp5_vid tasks)
  - Hook #2 (0x2019191C): bl cp5_subpage_tramp (observes subpage presses, pass-through)
  - Zero ROMA asset edits, zero AWTK widget edits, untouched Bootloader/BANI/mcuapp.bin.
"""
import hashlib
import json
import os
import shutil
import struct
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
BUILD_DIR = os.path.join(HERE, "build_v5")

BASE_VA = 0x1FFC0000
STUB_VA = 0x20289700
STUB_OFF = STUB_VA - BASE_VA
MAX_STUB_BYTES = 0x20000  # 128 KB code cave budget

HOOK_SCHED_VA = 0x200524CC
HOOK_SCHED_OFF = HOOK_SCHED_VA - BASE_VA
HOOK_SCHED_ORIG = 0xE5850000

HOOK_SUBPAGE_VA = 0x2019191C
HOOK_SUBPAGE_OFF = HOOK_SUBPAGE_VA - BASE_VA
HOOK_SUBPAGE_ORIG = 0xEBFFFBB1

APP_OFF = 0x40000
BANI_OFF = 0x3C0000


def enc_b(src_va, dst_va):
    delta = dst_va - (src_va + 8)
    assert (delta & 3) == 0
    return 0xEA000000 | ((delta >> 2) & 0xFFFFFF)


def enc_bl(src_va, dst_va):
    delta = dst_va - (src_va + 8)
    assert (delta & 3) == 0
    return 0xEB000000 | ((delta >> 2) & 0xFFFFFF)


def run(cmd):
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"Command failed: {' '.join(cmd)}\n{r.stdout}\n{r.stderr}")
    return r.stdout


def build_stub():
    # 1. Mandatory E260S symbol fingerprint verification
    run([sys.executable, os.path.join(ROOT, "analysis", "verify_e260s_v5_symbols.py"),
         "--dump-header", os.path.join(HERE, "e260s_v5_syms.h")])

    os.makedirs(BUILD_DIR, exist_ok=True)
    tramp_o = os.path.join(BUILD_DIR, "cp_v5_trampoline.o")
    fw_o = os.path.join(BUILD_DIR, "cp_v5_firmware.o")
    elf = os.path.join(BUILD_DIR, "cp_v5.elf")
    flat = os.path.join(BUILD_DIR, "cp_v5.bin")

    cc = shutil.which("arm-none-eabi-gcc")
    ld = shutil.which("arm-none-eabi-ld")
    objcopy = shutil.which("arm-none-eabi-objcopy")
    nm = shutil.which("arm-none-eabi-nm")
    if not (cc and ld and objcopy and nm):
        raise RuntimeError("arm-none-eabi toolchain not found (install gcc-arm-none-eabi)")

    arch = ["-march=armv7-a", "-marm", "-mfloat-abi=soft"]
    run([cc] + arch + ["-c", os.path.join(HERE, "cp_v5_trampoline.s"), "-o", tramp_o])
    run([cc] + arch + [
        "-Os", "-ffreestanding", "-fno-pic", "-fno-pie", "-fno-stack-protector",
        "-fno-asynchronous-unwind-tables", "-fno-unwind-tables", "-fno-builtin",
        "-fno-common", "-Wall", "-Wextra", "-Werror",
        "-I", HERE, "-c", os.path.join(HERE, "cp_v5_firmware.c"), "-o", fw_o,
    ])
    run([ld, "-T", os.path.join(HERE, "cp_v5.ld"), "-nostdlib", tramp_o, fw_o, "-o", elf])
    run([objcopy, "-O", "binary", elf, flat])

    syms = {}
    for line in run([nm, "-n", elf]).splitlines():
        parts = line.split()
        if len(parts) >= 3:
            syms[parts[2]] = int(parts[0], 16)

    blob = open(flat, "rb").read()
    assert len(blob) <= MAX_STUB_BYTES, f"v5 stub too large: {len(blob)} > {MAX_STUB_BYTES}"
    assert syms.get("cp5_sched_hook") == STUB_VA, f"cp5_sched_hook must be at 0x{STUB_VA:08x}"
    assert "cp5_subpage_tramp" in syms, "missing cp5_subpage_tramp"

    with open(os.path.join(BUILD_DIR, "v5_symbols.json"), "w", encoding="utf-8") as f:
        json.dump({"base_va": STUB_VA, "size": len(blob), "symbols": syms}, f, indent=2, sort_keys=True)
    return blob, syms


def patch_firmware(blob, syms):
    sys.path.insert(0, HERE)
    import repack

    stock_path = os.path.join(HERE, "update.bin")
    if not os.path.exists(stock_path):
        stock_path = os.path.join(ROOT, "android-app", "assets", "base_stock_update.bin")
    fw = bytearray(open(stock_path, "rb").read())

    # Verify original instructions before patching
    w1 = struct.unpack_from("<I", fw, HOOK_SCHED_OFF)[0]
    w2 = struct.unpack_from("<I", fw, HOOK_SUBPAGE_OFF)[0]
    assert w1 == HOOK_SCHED_ORIG, f"Hook #1 mismatch: 0x{w1:08x} != 0x{HOOK_SCHED_ORIG:08x}"
    assert w2 == HOOK_SUBPAGE_ORIG, f"Hook #2 mismatch: 0x{w2:08x} != 0x{HOOK_SUBPAGE_ORIG:08x}"

    # Write stub (+ zeroed .bss) & 2 hooks, and extend UPDF header app_size @0x20
    stub_total = syms["__stub_end"] - STUB_VA
    assert stub_total <= MAX_STUB_BYTES, f"v5 stub+bss too large: {stub_total}"
    cave = fw[STUB_OFF:STUB_OFF + stub_total]
    assert all(b == 0xFF for b in cave), "Code cave at STUB_OFF is not empty 0xFF!"

    fw[STUB_OFF:STUB_OFF + len(blob)] = blob
    if stub_total > len(blob):
        fw[STUB_OFF + len(blob):STUB_OFF + stub_total] = b"\x00" * (stub_total - len(blob))

    new_app_end = (STUB_OFF + stub_total + 63) & ~63
    assert new_app_end <= BANI_OFF, "stub overflows into BANI section"
    struct.pack_into("<I", fw, 0x20, new_app_end - APP_OFF)

    hook1_word = enc_b(HOOK_SCHED_VA, syms["cp5_sched_hook"])
    hook2_word = enc_bl(HOOK_SUBPAGE_VA, syms["cp5_subpage_tramp"])
    struct.pack_into("<I", fw, HOOK_SCHED_OFF, hook1_word)
    struct.pack_into("<I", fw, HOOK_SUBPAGE_OFF, hook2_word)

    # Recompute and assert UPDF v3 triple CRCs cleanly
    fw = repack.Firmware(bytes(fw)).rebuild()

    out_bin = os.path.join(HERE, "update_v5.bin")
    with open(out_bin, "wb") as f:
        f.write(fw)

    asset_bin = os.path.join(ROOT, "android-app", "assets", "base_v5_update.bin")
    shutil.copy2(out_bin, asset_bin)

    # Pack cluster_ICsystem_v5.zip
    mcu_path = os.path.join(HERE, "mcuapp.bin")
    if not os.path.exists(mcu_path):
        mcu_path = os.path.join(ROOT, "android-app", "assets", "mcuapp.bin")
    out_zip = os.path.join(HERE, "cluster_ICsystem_v5.zip")
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(out_bin, "update.bin")
        zf.write(mcu_path, "mcuapp.bin")

    roma_off = struct.unpack_from("<I", fw, 0x34)[0]
    code_sha = hashlib.sha256(fw[0x40:roma_off]).hexdigest()
    bin_sha = hashlib.sha256(fw).hexdigest()

    # Append/update v5_* keys in android-app/assets/firmware_manifest.properties
    manifest_path = os.path.join(ROOT, "android-app", "assets", "firmware_manifest.properties")
    lines = []
    if os.path.exists(manifest_path):
        for ln in open(manifest_path, "r", encoding="utf-8"):
            if not ln.startswith(("v5_code_sha256=", "v5_hook1=", "v5_hook2=", "v5_version=")):
                lines.append(ln.rstrip("\n"))
    lines.extend([
        "v5_version=5.0",
        f"v5_code_sha256={code_sha}",
        f"v5_hook1=0x{hook1_word:08x}",
        f"v5_hook2=0x{hook2_word:08x}",
    ])
    with open(manifest_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")

    print(f"Built v5.0 firmware: {out_bin} ({len(fw)} B, stub={len(blob)} B, code_end=0x{syms['__code_end']:08x})")
    print(f"  v5_code_sha256 = {code_sha}")
    print(f"  update_v5.bin  = {bin_sha}")
    print(f"  hook1 (0x{HOOK_SCHED_VA:08x}) = 0x{hook1_word:08x}")
    print(f"  hook2 (0x{HOOK_SUBPAGE_VA:08x}) = 0x{hook2_word:08x}")


if __name__ == "__main__":
    blob, syms = build_stub()
    patch_firmware(blob, syms)
