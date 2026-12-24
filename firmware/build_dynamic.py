#!/usr/bin/env python3
"""Offline cluster firmware builder.

Modes
  full         : code hook + custom AWTK widgets + all custom resources (default)
  assets-only  : ONLY replaces existing ROMA image assets (wallpapers, drive-mode
                 icons, 30 car-model layers). No code patch, no UI change.
Usage
  python3 build_dynamic.py [--mode=full|assets-only]
Outputs
  full        -> update_final.bin + cluster_ICsystem_final.zip
  assets-only -> update_assets.bin + cluster_ICsystem_assets.zip
"""
import hashlib
import os
import struct
import sys
import zipfile

import repack
from build_demo import label, mk

STUB_VA = 0x20289700
BASE = 0x1FFC0000
STUB_OFF = STUB_VA - BASE            # 0x2c9700
HOOK_VA = 0x2008EC80                 # cmd 114 dispatcher stub site
HOOK_OFF = HOOK_VA - BASE
DISPATCH_RET = 0x2008F7A0
HOOK2_VA = 0x200524CC                # vTaskStartScheduler, after idle-task xTaskCreate
HOOK2_OFF = HOOK2_VA - BASE
HOOK2_BACK = 0x200524D0
HOOK2_DISP = 0xE5850000              # displaced insn: str r0, [r5]

APP_OFF = 0x40000
BANI_OFF = 0x3C0000
HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS_DIR = os.path.join(HERE, "custom_assets")

NAV_ICONS = ["NavTurn_Left", "NavTurn_Right", "NavTurn_Straight",
             "NavTurn_SlightLeft", "NavTurn_SlightRight", "NavTurn_Uturn",
             "NavTurn_Arrive"]


# ------------------------------------------------------------------ ELF / stub
def load_stub(obj="stub.o"):
    o = open(os.path.join(HERE, obj), "rb").read()
    e_shoff = struct.unpack_from("<I", o, 0x20)[0]
    e_shentsize = struct.unpack_from("<H", o, 0x2E)[0]
    e_shnum = struct.unpack_from("<H", o, 0x30)[0]
    e_shstrndx = struct.unpack_from("<H", o, 0x32)[0]

    def sh(i):
        return struct.unpack_from("<IIIIIIIIII", o, e_shoff + i * e_shentsize)

    shstr = sh(e_shstrndx)
    shstrtab = o[shstr[4]:shstr[4] + shstr[5]]
    secs = {}
    for i in range(e_shnum):
        s = sh(i)
        nm = shstrtab[s[0]:].split(b"\0")[0].decode()
        secs[nm] = s
    text_sec = secs[".text"]
    text = bytearray(o[text_sec[4]:text_sec[4] + text_sec[5]])

    # Re-encode the tail branch at symbol `done` to absolute DISPATCH_RET.
    symtab = secs[".symtab"]; strtab = secs[".strtab"]
    symstr = o[strtab[4]:strtab[4] + strtab[5]]
    syms = {}
    done_off = None
    rev_init_off = None
    for i in range(symtab[5] // 16):
        st_name, st_value, st_size, st_info, st_other, st_shndx = struct.unpack_from("<IIIBBH", o, symtab[4] + i * 16)
        nm = symstr[st_name:].split(b"\0")[0].decode()
        syms[i] = (nm, st_value)
        if nm == "done":
            done_off = st_value
        elif nm == "rev_init":
            rev_init_off = st_value
    if done_off is None:
        raise ValueError("symbol `done` not found in stub.o")
    if rev_init_off is None:
        print("note: no `rev_init` symbol (recovery stub) — second hook disabled")
        rev_init_off = None

    # Apply relocations. R_ARM_ABS32 words are section-relative; CALL24/JUMP24
    # placeholders use the symbol's section offset for the displacement.
    if ".rel.text" in secs:
        rs = secs[".rel.text"]
        n = rs[5] // 8
        for i in range(n):
            roff, rinfo = struct.unpack_from("<II", o, rs[4] + i * 8)
            rtype = rinfo & 0xFF
            symidx = rinfo >> 8
            if rtype == 2:  # R_ARM_ABS32 (literal pool word for a local symbol)
                addend = struct.unpack_from("<I", text, roff)[0]
                struct.pack_into("<I", text, roff, (STUB_VA + addend) & 0xFFFFFFFF)
            elif rtype in (1, 28, 29):  # R_ARM_PC24/CALL24/JUMP24 (bl/b to local label)
                sym_off = syms[symidx][1]
                disp = (sym_off - (roff + 8)) >> 2
                word = struct.unpack_from("<I", text, roff)[0]
                struct.pack_into("<I", text, roff, (word & 0xFF000000) | (disp & 0xFFFFFF))
            else:
                raise ValueError("unsupported relocation type %d @0x%x" % (rtype, roff))
    word = struct.unpack_from("<I", text, done_off)[0]
    if (word >> 24) != 0xEA:
        raise ValueError("expected ARM branch at done (0x%x), got 0x%08x" % (done_off, word))
    delta = (DISPATCH_RET - (STUB_VA + done_off + 8)) >> 2
    struct.pack_into("<I", text, done_off, 0xEA000000 | (delta & 0xFFFFFF))
    return bytes(text), rev_init_off


def enc_b(src_va, dst_va):
    delta = (dst_va - (src_va + 8)) >> 2
    return 0xEA000000 | (delta & 0xFFFFFF)


def patch_code(blob, stub=None, rev_init_off=None):
    """Write stub, hook branches, and extend UPDF app partition to cover the stub."""
    if stub is None:
        stub, rev_init_off = load_stub()
    rev_init_va = STUB_VA + rev_init_off if rev_init_off is not None else None
    app_off, app_size = struct.unpack_from("<II", blob, 0x1C)
    app_end = app_off + app_size
    assert app_off == APP_OFF, hex(app_off)
    assert app_end <= STUB_OFF, "stub overlaps declared app partition"
    assert all(b == 0xFF for b in blob[STUB_OFF:STUB_OFF + len(stub)]), "stub area not free"
    assert all(b == 0xFF for b in blob[app_end:STUB_OFF]), "gap before stub not erased"
    blob[STUB_OFF:STUB_OFF + len(stub)] = stub

    # hook: cmd 114 handler -> b stub
    struct.pack_into("<I", blob, HOOK_OFF, enc_b(HOOK_VA, STUB_VA))

    # hook 2: one-shot client task spawn inside vTaskStartScheduler
    if rev_init_off is not None:
        disp = struct.unpack_from("<I", blob, HOOK2_OFF)[0]
        assert disp == HOOK2_DISP, "unexpected instruction at scheduler hook site: 0x%08x" % disp
        struct.pack_into("<I", blob, HOOK2_OFF, enc_b(HOOK2_VA, rev_init_va))
    else:
        print("second hook skipped (recovery stub)")

    # extend partition 0 (offset 0x1c, size 0x20) to cover the stub, 64-byte aligned
    new_app_end = (STUB_OFF + len(stub) + 63) & ~63
    assert new_app_end <= BANI_OFF, "stub overflows into BANI section"
    new_app_size = new_app_end - APP_OFF
    assert new_app_size > app_size
    struct.pack_into("<I", blob, 0x20, new_app_size)
    print("stub %d bytes @ file 0x%x (VA 0x%x); app size 0x%x -> 0x%x (end 0x%x)"
          % (len(stub), STUB_OFF, STUB_VA, app_size, new_app_size, new_app_end))
    return len(stub)


# ------------------------------------------------------------------ UI overlay
def build_ui(fw):
    page_name = "assets/default/raw/ui/driving_page.bin"
    root = repack.parse_ui(fw.get_asset(page_name))
    if any(n.get("name") == "custom_date" for n in repack.walk(root)):
        raise ValueError("base firmware already contains custom overlay widgets")
    before = len(list(repack.walk(root)))

    # Align the stock car-light overlay sprites to the geometry of our custom 30-layer
    # car model (its round tail lamps sit at rel x=24.1 / 84.5, y=72.3 inside NomCar).
    # Brake lamps were tuned earlier and verified on the car; tail/turn lamps sat a
    # touch high, so tail gets +4 more and the turn lamps get their first alignment.
    light_shifts = {
        "NomCarBrakeL": (0, 10),
        "NomCarBrakeR": (2, 10),
        "NomCarBrakeR_RO": (2, 10),
        "NomCarPosition_DoorClose": (0, 14),
        "NomCarPositionL_DoorOpen": (-3, 14),
        "NomCarPositionR_DoorOpen": (0, 14),
        "NomCarPositionM_DoorOpen": (0, 14),
        "NomCarTurnLeft": (-2, 11),
        "NomCarTurnLeft_DoorOpen": (-2, 11),
        "NomCarTurnRight_FCRC": (2, 11),
        "NomCarTurnRight_FCRO": (1, 11),
        "NomCarTurnRight_FORC": (1, 11),
        "NomCarTurnRight_FORO": (1, 11),
        "NomCarHighBeam": (0, -6),
    }
    for n in repack.walk(root):
        sh = light_shifts.get(n.get("name"))
        if sh:
            n.x += sh[0]
            n.y += sh[1]

    # Date/weekday: bottom center directly below the car model (car occupies y 330..438).
    # Same font size as the stock clock (time_info is 28px) and near-black default color.
    date = label("custom_date", 480, 440, 320, 34, "", 28, "#080D11", "center")
    date.props = [(k, "false" if k == "visible" else v) for k, v in date.props]

    nav_children = [
        mk("image", 14, 15, 46, 46, {
            "name": "custom_nav_icon",
            "visible": "true",
            "draw_type": "default",
            "image": "NavTurn_Straight",
        }),
        label("custom_nav_turn", 70, 12, 110, 32, "", 26, "#EAF2FF"),
        label("custom_nav_road", 182, 14, 186, 28, "", 20, "#C7D5EA"),
        label("custom_nav_remain", 70, 46, 175, 22, "", 15, "#9FB3D1"),
        label("custom_nav_eta", 248, 46, 120, 22, "", 15, "#7F93B0", "right"),
    ]
    nav_card = mk("view", 450, 94, 380, 76, {
        "name": "custom_nav_card",
        "visible": "false",
        "style:normal:bg_color": "#121E36",
        "style:normal:round_radius": "18",
        "style:normal:border_color": "#3B82F6",
        "style:normal:border_width": "1",
    }, nav_children)

    # Borderless 5-line player-style floating lyric area over the open sky center.
    # ID 6/7/8 = prev/cur/next; ID 13/14 = prev2/next2; ID 23 (custom_lyric_2b) is kept
    # hidden to preserve widget count/IDs while eliminating duplicate-label text overlap.
    lyric_2b = label("custom_lyric_2b", 4, 62, 592, 52, "", 26, "#FFFFFF", "center")
    lyric_2b.props = [(k, "false" if k == "visible" else v) for k, v in lyric_2b.props]
    lyric_children = [
        label("custom_lyric_4", 10, 0, 580, 26, "", 14, "#8FA6C0", "center"),
        label("custom_lyric_1", 10, 28, 580, 32, "", 17, "#9CC2EC", "center"),
        lyric_2b,
        label("custom_lyric_2", 4, 62, 592, 52, "", 26, "#FFFFFF", "center"),
        label("custom_lyric_3", 10, 116, 580, 32, "", 17, "#9CC2EC", "center"),
        label("custom_lyric_5", 10, 150, 580, 26, "", 14, "#8FA6C0", "center"),
    ]
    lyric_box = mk("view", 340, 162, 600, 180, {
        "name": "custom_lyric_box",
        "visible": "false",
    }, lyric_children)

    # Hidden spares activated at runtime by subtype 9 (dynamic widgets, ids 15-22):
    # 15-19 labels, 20 view, 21-22 images.
    def dyn_label(nm):
        return label(nm, 40, 60, 300, 32, "", 20, "#FFFFFF", "center")

    dyn_children = [
        dyn_label("custom_dyn_1"),
        dyn_label("custom_dyn_2"),
        dyn_label("custom_dyn_3"),
        dyn_label("custom_dyn_4"),
        dyn_label("custom_dyn_5"),
        mk("view", 40, 60, 300, 60, {
            "name": "custom_dyn_6",
            "visible": "false",
            "style:normal:bg_color": "#121E36",
            "style:normal:round_radius": "12",
            "style:normal:border_color": "#3B82F6",
            "style:normal:border_width": "1",
        }),
        mk("image", 40, 60, 64, 64, {
            "name": "custom_dyn_7",
            "visible": "false",
            "draw_type": "default",
            "image": "NavTurn_Straight",
        }),
        mk("image", 40, 60, 64, 64, {
            "name": "custom_dyn_8",
            "visible": "false",
            "draw_type": "default",
            "image": "NavTurn_Straight",
        }),
        # Fullscreen video mirror surface (subtype 20 frames blit into a runtime
        # bitmap registered under the name the widget displays; subtype 21 toggles).
        mk("image", 0, 0, 1280, 480, {
            "name": "custom_stream",
            "visible": "false",
            "draw_type": "default",
            "image": "Bg_1",
        }),
    ]
    for w in dyn_children:
        w.props = [(k, "false" if k == "visible" else v) for k, v in w.props]

    # Insert before the stock warning/popup widgets so original fault alerts always
    # stay on top of our overlay; still above background/radar/vehicle/status icons.
    insert_at = len(root.children)
    for i, ch in enumerate(root.children):
        if "Popups" in (ch.get("name") or ""):
            insert_at = i
            break
    root.children[insert_at:insert_at] = [date, nav_card, lyric_box] + dyn_children
    new_page = repack.serialize_ui(root)
    rp = repack.parse_ui(new_page)
    assert repack.serialize_ui(rp) == new_page, "UI roundtrip mismatch"
    assert len(list(repack.walk(rp))) == before + 23
    print("driving_page.bin: %d -> %d widgets, %d bytes" % (before, before + 23, len(new_page)))
    fw.set_asset(page_name, new_page)


# ------------------------------------------------------------------ resources
def _read(p):
    return open(p, "rb").read()


def _png_size(data):
    if data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR":
        raise ValueError("not a PNG")
    return struct.unpack_from(">II", data, 16)


def upsert_asset(fw, name, data):
    for a in fw.assets:
        if a[0] == name:
            fw.set_asset(name, data)
            return
    fw.assets.append([name, 0, 0, data])


def replace_existing(fw, name, path, check_dims=True):
    old = fw.get_asset(name)
    new = _read(path)
    if check_dims and _png_size(old) != _png_size(new):
        raise ValueError("%s: size %s != original %s" % (name, _png_size(new), _png_size(old)))
    fw.set_asset(name, new)
    return len(new)


def apply_assets(fw, full):
    n = 0
    # Bg_2 = light theme background (used by driving/IgOff/upgrade pages), Bg_1 = dark
    # theme background switched at runtime by the app (ID_DRIVING_BG -> Bg_1 / Bg_2).
    # Both MUST be 8-bit RGBA PNG like all stock images; palette PNG is not rendered.
    for fn in ("Bg_2.png", "Bg_1.png"):
        p = os.path.join(ASSETS_DIR, fn)
        if os.path.exists(p):
            n += replace_existing(fw, "assets/default/raw/images/xx/" + fn, p)
        else:
            print("warning: missing", p)

    # 16 drive-mode icons
    dm_dir = os.path.join(ASSETS_DIR, "drive_modes")
    dm_files = sorted(f for f in os.listdir(dm_dir) if f.endswith(".png")) if os.path.isdir(dm_dir) else []
    if len(dm_files) != 16:
        print("warning: expected 16 drive-mode icons, found", len(dm_files))
    for fn in dm_files:
        n += replace_existing(fw, "assets/default/raw/images/xx/" + fn, os.path.join(dm_dir, fn))

    # 30 car-model layers
    nc_dir = os.path.join(ASSETS_DIR, "nomcar")
    nc_files = sorted(f for f in os.listdir(nc_dir) if f.endswith(".png")) if os.path.isdir(nc_dir) else []
    if len(nc_files) != 30:
        print("warning: expected 30 NomCar layers, found", len(nc_files))
    for fn in nc_files:
        n += replace_existing(fw, "assets/default/raw/images/xx/" + fn, os.path.join(nc_dir, fn))

    # Subsetted + Korean Hangul merged default.ttf (100% GB2312 + firmware chars + 2,350 Hangul)
    custom_font = os.path.join(ASSETS_DIR, "font_default.ttf")
    if os.path.exists(custom_font):
        fw.set_asset("assets/default/raw/fonts/default.ttf", _read(custom_font))
        n += 1

    if full:
        # Only a compact purple wallpaper is added as an extra asset. CustomBg1 is NOT
        # added because it duplicates Bg_1 (+792 KB) and pushed ROMA over the cluster's
        # 16 MB ROMA partition limit (0x4C0000..0x14C0000).
        upsert_asset(fw, "assets/default/raw/images/xx/CustomBg2.png",
                     _read(os.path.join(ASSETS_DIR, "CustomBg2.png")))
        n += 1
        # turn icons for custom_nav_icon
        nav_dir = os.path.join(ASSETS_DIR, "nav_icons")
        for nm in NAV_ICONS:
            upsert_asset(fw, "assets/default/raw/images/xx/" + nm + ".png", _read(os.path.join(nav_dir, nm + ".png")))
            n += 1
    print("assets replaced/added:", n)


def verify(out, fw, stub_len=0):
    total, hcrc = struct.unpack_from("<II", out, 8)
    assert total == len(out)
    chk = bytearray(out); chk[0x0C:0x10] = b"\0\0\0\0"
    assert repack.crc_mpeg2(bytes(chk)) == hcrc, "header crc"
    rc = struct.unpack_from("<I", out, repack.ROMA_OFF + 12)[0]
    chk = bytearray(out[repack.ROMA_OFF:repack.ROMA_OFF + fw.roma_size]); chk[12:16] = b"\0\0\0\0"
    assert repack.crc_mpeg2(bytes(chk)) == rc, "roma crc"
    boff, bsize = struct.unpack_from("<II", out, 0x28)
    bc = struct.unpack_from("<I", out, boff + 0x24)[0]
    chk = bytearray(out[boff:boff + bsize]); chk[0x24:0x28] = b"\0\0\0\0"
    assert repack.crc_mpeg2(bytes(chk)) == bc, "bani crc"
    if stub_len:
        app_off, app_size = struct.unpack_from("<II", out, 0x1C)
        assert app_off == APP_OFF and app_off + app_size >= STUB_OFF + stub_len
        assert app_off + app_size <= BANI_OFF
    return hcrc, rc, bc


def main():
    mode = "full"
    for a in sys.argv[1:]:
        if a.startswith("--mode="):
            mode = a.split("=", 1)[1]
    if mode not in ("full", "assets-only", "recovery"):
        raise SystemExit("mode must be full, assets-only or recovery")

    blob = bytearray(_read(os.path.join(HERE, "update.bin")))
    if mode == "recovery":
        stub, rev_init_off = load_stub("stub_recovery.o")
        stub_len = patch_code(blob, stub, rev_init_off)
        fw = repack.Firmware(bytes(blob))
        build_ui(fw)
        apply_assets(fw, True)
        bin_name, zip_name = "update_recovery.bin", "cluster_ICsystem_recovery.zip"
    else:
        stub_len = patch_code(blob) if mode == "full" else 0
        fw = repack.Firmware(bytes(blob))
        if mode == "full":
            build_ui(fw)
        apply_assets(fw, mode == "full")
        if mode == "full":
            bin_name, zip_name = "update_final.bin", "cluster_ICsystem_final.zip"
        else:
            bin_name, zip_name = "update_assets.bin", "cluster_ICsystem_assets.zip"
    out = fw.rebuild()
    hcrc, rcrc, bcrc = verify(out, fw, stub_len)

    open(os.path.join(HERE, bin_name), "wb").write(out)
    mcu = _read(os.path.join(HERE, "mcuapp.bin"))
    zp = os.path.join(HERE, zip_name)
    with zipfile.ZipFile(zp, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("mcuapp.bin", mcu)
        z.writestr("update.bin", out)
    zb = _read(zp)
    print("%s: %d B  assets=%d  hdr=0x%08x roma=0x%08x bani=0x%08x"
          % (bin_name, len(out), len(fw.assets), hcrc, rcrc, bcrc))
    print("%s: %d B md5=%s" % (zip_name, len(zb), hashlib.md5(zb).hexdigest()))


if __name__ == "__main__":
    main()
