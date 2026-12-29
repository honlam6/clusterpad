#!/usr/bin/env python3
"""Offline cluster firmware builder (ClusterPad v3.0).

Modes
  full         : C-compiled v3.0 ARMv7 engine (3 hooks: cmd114 + scheduler + AWTK main-loop)
                 + v3.0 luxury cockpit UI tree + studio RGBA assets (default)
  recovery     : minimal stub_recovery.s (subtypes 1-7 only, no background tasks)
  assets-only  : ONLY replaces existing ROMA image assets (wallpapers, adornments,
                 lane, drive-mode icons, 30 car-model layers). No code patch, no UI change.
Usage
  python3 build_dynamic.py [--mode=full|recovery|assets-only]
"""
import hashlib
import os
import struct
import sys
import zipfile

import link_stub
import repack
from build_demo import label, mk

STUB_VA = 0x20289700
BASE = 0x1FFC0000
STUB_OFF = STUB_VA - BASE            # 0x2c9700

HOOK1_VA = 0x2008EC80                # cmd 114 dispatcher -> b hook114
HOOK1_OFF = HOOK1_VA - BASE
DISPATCH_RET = 0x2008F7A0

HOOK2_VA = 0x200524CC                # vTaskStartScheduler -> b rev_init
HOOK2_OFF = HOOK2_VA - BASE
HOOK2_DISP = 0xE5850000              # displaced insn: str r0, [r5]

HOOK3_VA = 0x201B34A8                # main_loop_simple_run -> bl awtk_step_hook
HOOK3_OFF = HOOK3_VA - BASE
HOOK3_DISP = 0xEBFC04CD              # displaced insn: bl 0x200b47e4 (main_loop_step)

HOOK4_VA = 0x2019191C                # subpage wrapper -> bl subpage_hook
HOOK4_OFF = HOOK4_VA - BASE
HOOK4_DISP = 0xEBFFFBB1              # displaced insn: bl 0x201907e8 (subpage renderer)

APP_OFF = 0x40000
BANI_OFF = 0x3C0000
HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS_DIR = os.path.join(HERE, "custom_assets")
V3_DIR = os.path.join(ASSETS_DIR, "v3")

NAV_ICONS = ["NavTurn_Left", "NavTurn_Right", "NavTurn_Straight",
             "NavTurn_SlightLeft", "NavTurn_SlightRight", "NavTurn_Uturn",
             "NavTurn_Arrive"]

ADORN_ASSETS = [
    "BgDrivingAdorn_L1.png", "BgDrivingAdorn_L2.png",
    "BgDrivingAdorn_R1.png", "BgDrivingAdorn_R2.png",
    "BgDrivingAdorn_B1.png", "BgDrivingAdorn_B2.png",
    "DrivingBg_Lane1.png",   "DrivingBg_Lane2.png",
]

V3_EXTRA_ASSETS = [
    "CustomBg2.png",
    "NavCardBg_Night.png", "NavCardBg_Day.png", "NavCardBg_Purple.png",
    "PillBg_Night.png",    "PillBg_Day.png",    "PillBg_Purple.png",
    "MapMask_Night.png",   "MapMask_Day.png",
    "AlbumFrame_Night.png","AlbumFrame_Day.png","AlbumDefault.png",
    "NavLimitSign.png",
]


def enc_b(src_va, dst_va):
    delta = (dst_va - (src_va + 8)) >> 2
    return 0xEA000000 | (delta & 0xFFFFFF)


def enc_bl(src_va, dst_va):
    delta = (dst_va - (src_va + 8)) >> 2
    return 0xEB000000 | (delta & 0xFFFFFF)


def load_recovery_stub(obj_path=None):
    if obj_path is None:
        obj_path = link_stub.assemble_recovery()
    elif not os.path.isabs(obj_path):
        obj_path = os.path.join(HERE, obj_path)
    o = open(obj_path, "rb").read()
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

    symtab = secs[".symtab"]; strtab = secs[".strtab"]
    symstr = o[strtab[4]:strtab[4] + strtab[5]]
    syms = {}
    done_off = None
    for i in range(symtab[5] // 16):
        st_name, st_value, st_size, st_info, st_other, st_shndx = struct.unpack_from("<IIIBBH", o, symtab[4] + i * 16)
        nm = symstr[st_name:].split(b"\0")[0].decode()
        syms[i] = (nm, st_value)
        if nm == "done":
            done_off = st_value
    if done_off is None:
        raise ValueError("symbol `done` not found in stub_recovery.o")
    if ".rel.text" in secs:
        rs = secs[".rel.text"]
        for i in range(rs[5] // 8):
            roff, rinfo = struct.unpack_from("<II", o, rs[4] + i * 8)
            rtype = rinfo & 0xFF
            symidx = rinfo >> 8
            if rtype == 2:
                addend = struct.unpack_from("<I", text, roff)[0]
                struct.pack_into("<I", text, roff, (STUB_VA + addend) & 0xFFFFFFFF)
            elif rtype in (1, 28, 29):
                sym_off = syms[symidx][1]
                disp = (sym_off - (roff + 8)) >> 2
                word = struct.unpack_from("<I", text, roff)[0]
                struct.pack_into("<I", text, roff, (word & 0xFF000000) | (disp & 0xFFFFFF))
    delta = (DISPATCH_RET - (STUB_VA + done_off + 8)) >> 2
    struct.pack_into("<I", text, done_off, 0xEA000000 | (delta & 0xFFFFFF))
    return bytes(text), {}


def patch_code(blob, stub, syms):
    app_off, app_size = struct.unpack_from("<II", blob, 0x1C)
    app_end = app_off + app_size
    assert app_off == APP_OFF, hex(app_off)
    assert app_end <= STUB_OFF, "stub overlaps declared app partition"
    assert all(b == 0xFF for b in blob[STUB_OFF:STUB_OFF + len(stub)]), "stub area not free"
    assert all(b == 0xFF for b in blob[app_end:STUB_OFF]), "gap before stub not erased"
    blob[STUB_OFF:STUB_OFF + len(stub)] = stub

    # Hook #1: cmd 114 dispatcher -> b hook114 (STUB_VA)
    struct.pack_into("<I", blob, HOOK1_OFF, enc_b(HOOK1_VA, STUB_VA))

    # Hook #2: vTaskStartScheduler -> b rev_init
    if "rev_init" in syms:
        disp = struct.unpack_from("<I", blob, HOOK2_OFF)[0]
        assert disp == HOOK2_DISP, "unexpected insn at HOOK2: 0x%08x" % disp
        struct.pack_into("<I", blob, HOOK2_OFF, enc_b(HOOK2_VA, syms["rev_init"]))
    else:
        print("hook2 skipped (recovery stub)")

    # Hook #3: main_loop_simple_run -> bl awtk_step_hook (100% AWTK GUI thread safety!)
    if "awtk_step_hook" in syms:
        disp3 = struct.unpack_from("<I", blob, HOOK3_OFF)[0]
        assert disp3 == HOOK3_DISP, "unexpected insn at HOOK3: 0x%08x" % disp3
        struct.pack_into("<I", blob, HOOK3_OFF, enc_bl(HOOK3_VA, syms["awtk_step_hook"]))
    else:
        print("hook3 skipped (recovery stub)")

    # Hook #4: driving-page subpage wrapper -> bl subpage_hook (native 4th/5th subpages!)
    if "subpage_hook" in syms:
        disp4 = struct.unpack_from("<I", blob, HOOK4_OFF)[0]
        assert disp4 == HOOK4_DISP, "unexpected insn at HOOK4: 0x%08x" % disp4
        struct.pack_into("<I", blob, HOOK4_OFF, enc_bl(HOOK4_VA, syms["subpage_hook"]))
    else:
        print("hook4 skipped (recovery stub)")

    new_app_end = (STUB_OFF + len(stub) + 63) & ~63
    assert new_app_end <= BANI_OFF, "stub overflows into BANI section"
    new_app_size = new_app_end - APP_OFF
    assert new_app_size > app_size
    struct.pack_into("<I", blob, 0x20, new_app_size)
    print("stub %d B @ file 0x%x (VA 0x%x); app size 0x%x -> 0x%x (end 0x%x)"
          % (len(stub), STUB_OFF, STUB_VA, app_size, new_app_size, new_app_end))
    return len(stub)


# ------------------------------------------------------------------ v3.0 Cockpit UI
def build_ui(fw):
    page_name = "assets/default/raw/ui/driving_page.bin"
    root = repack.parse_ui(fw.get_asset(page_name))
    if any(n.get("name") == "custom_date" for n in repack.walk(root)):
        raise ValueError("base firmware already contains custom overlay widgets")
    before = len(list(repack.walk(root)))

    # Align stock car-light sprites pixel-exact to the custom 30-layer yellow SUV model
    light_shifts = {
        "NomCarBrakeL": (0, 10),
        "NomCarBrakeR": (2, 10),
        "NomCarBrakeR_RO": (2, 10),
        "NomCarPosition_DoorClose": (0, 14),
        "NomCarPositionL_DoorOpen": (-3, 14),
        "NomCarPositionR_DoorOpen": (0, 14),
        "NomCarPositionM_DoorOpen": (0, 14),
        "NomCarTurnLeft": (-4, 11),
        "NomCarTurnLeft_DoorOpen": (-2, 11),
        "NomCarTurnRight_FCRC": (4, 11),
        "NomCarTurnRight_FCRO": (2, 11),
        "NomCarTurnRight_FORC": (2, 11),
        "NomCarTurnRight_FORO": (2, 11),
        "NomCarHighBeam": (0, -6),
    }
    for n in repack.walk(root):
        nm = n.get("name")
        sh = light_shifts.get(nm)
        if sh:
            n.x += sh[0]
            n.y += sh[1]
        if nm == "DrivingBg":
            n.props = [(k, "scale" if k == "draw_type" else v) for k, v in n.props]

    # 1. Restore beloved original bottom-center date right below the car model (28px, centered, white in dark / black in day)
    date = label("custom_date", 480, 440, 320, 34, "", 28, "#FFFFFF", "center")
    date.props = [(k, "false" if k == "visible" else v) for k, v in date.props]

    # 2. Default Layout ("极简全景 · 零遮挡"):
    #    Atmospheric frosted glass nav pill in the open center sky (426, 94, 428x74),
    #    100% preserving OEM left-wing tire pressure / power / energy flow AND clean bare right speedometer!
    nav_children = [
        mk("image", 0, 0, 428, 74, {
            "name": "custom_nav_bg",
            "visible": "true",
            "draw_type": "scale",
            "image": "NavCardBg_Night",
        }),
        mk("image", 20, 13, 48, 48, {
            "name": "custom_nav_icon",
            "visible": "true",
            "draw_type": "scale",
            "image": "NavTurn_Straight",
        }),
        label("custom_nav_turn", 80, 10, 114, 34, "", 27, "#FFFFFF", "left"),
        label("custom_nav_road", 198, 12, 214, 30, "", 20, "#DCE9F9", "left"),
        label("custom_nav_remain", 80, 46, 208, 22, "", 16, "#A6BDD8", "left"),
        label("custom_nav_eta", 292, 46, 120, 22, "", 16, "#88A4C4", "right"),
    ]
    nav_card = mk("view", 426, 94, 428, 74, {
        "name": "custom_nav_card",
        "visible": "false",
    }, nav_children)

    # 3. Center-stage cinema lyrics + optional live album cover art & song/artist (360, 168, 560x168)
    #    Crisp large default fonts (32px main lyric, 20px side lines, 22px title, 16px artist)
    #    Album/title/artist default hidden until enabled so there's zero unwanted icon when toggled off!
    lyric_2b = label("custom_lyric_2b", 4, 88, 552, 46, "", 32, "#FFFFFF", "center")
    lyric_2b.props = [(k, "false" if k == "visible" else v) for k, v in lyric_2b.props]
    lyric_4 = label("custom_lyric_4", 10, 46, 540, 20, "", 14, "#6E85A3", "center")
    lyric_4.props = [(k, "false" if k == "visible" else v) for k, v in lyric_4.props]
    lyric_5 = label("custom_lyric_5", 10, 150, 540, 20, "", 14, "#6E85A3", "center")
    lyric_5.props = [(k, "false" if k == "visible" else v) for k, v in lyric_5.props]
    song_title = label("custom_song_title", 204, 4, 286, 28, "", 22, "#FFFFFF", "left")
    song_title.props = [(k, "false" if k == "visible" else v) for k, v in song_title.props]
    song_artist = label("custom_song_artist", 204, 34, 286, 22, "", 16, "#A8BED8", "left")
    song_artist.props = [(k, "false" if k == "visible" else v) for k, v in song_artist.props]
    lyric_children = [
        mk("image", 138, 2, 54, 54, {
            "name": "custom_album_art",
            "visible": "false",
            "draw_type": "scale",
            "image": "AlbumDefault",
        }),
        mk("image", 138, 2, 54, 54, {
            "name": "custom_album_frame",
            "visible": "false",
            "draw_type": "scale",
            "image": "AlbumFrame_Night",
        }),
        song_title,
        song_artist,
        lyric_4,
        label("custom_lyric_1", 10, 62, 540, 26, "", 20, "#9AB2CE", "center"),
        lyric_2b,
        label("custom_lyric_2", 4, 92, 552, 44, "", 32, "#FFFFFF", "center"),
        label("custom_lyric_3", 10, 140, 540, 26, "", 20, "#9AB2CE", "center"),
        lyric_5,
    ]
    lyric_box = mk("view", 360, 168, 560, 168, {
        "name": "custom_lyric_box",
        "visible": "false",
    }, lyric_children)

    # 4. Top-right glassmorphic capsule pill (traffic light + speed limit) + spare dynamic slots
    #    Sits cleanly at y=84..122 (16px clear above speedometer ring!)
    pill_bg = mk("image", 904, 84, 336, 38, {
        "name": "custom_pill_bg",
        "visible": "false",
        "draw_type": "scale",
        "image": "PillBg_Night",
    })
    dyn_children = [
        pill_bg,
        label("custom_dyn_1", 916, 88, 194, 30, "", 18, "#E8F4FF", "left"),
        label("custom_dyn_2", 1114, 88, 112, 30, "", 18, "#7CC8FF", "right"),
        label("custom_dyn_3", 40, 326, 320, 30, "", 18, "#E8F4FF", "left"),
        label("custom_dyn_4", 40, 360, 320, 30, "", 18, "#E8F4FF", "left"),
        label("custom_dyn_5", 40, 394, 320, 30, "", 18, "#E8F4FF", "left"),
        mk("view", 40, 260, 300, 60, {
            "name": "custom_dyn_6",
            "visible": "false",
            "style:normal:bg_color": "#101E36",
            "style:normal:round_radius": "14",
            "style:normal:border_color": "#4CA8FF",
            "style:normal:border_width": "1",
        }),
        mk("image", 40, 300, 64, 64, {
            "name": "custom_dyn_7",
            "visible": "false",
            "draw_type": "scale",
            "image": "NavTurn_Straight",
        }),
        mk("image", 40, 370, 64, 64, {
            "name": "custom_dyn_8",
            "visible": "false",
            "draw_type": "scale",
            "image": "NavTurn_Straight",
        }),
        # Borderless Golden Center PiP (544x300 @ 368,108 -> exact 1.813:1 matching head unit, zero overlap!)
        mk("image", 368, 108, 544, 300, {
            "name": "custom_stream",
            "visible": "false",
            "draw_type": "scale",
            "image": "Bg_1",
        }),
        # Feathered glass vignette bezel overlaid directly around custom_stream in PiP mode
        mk("image", 382, 86, 500, 340, {
            "name": "custom_map_mask",
            "visible": "false",
            "draw_type": "scale",
            "image": "MapMask_Night",
        }),
    ]
    for w in dyn_children:
        w.props = [(k, "false" if k == "visible" else v) for k, v in w.props]

    # 5. Native EV Left-Wing Subpages (x=44..348, y=114..400, zero overlap with PiP @ x=368!)
    #    a) Rounded pill indicator bar centered at x=192, y=409 (exact SubpageICON_EV row)
    sp_dots = mk("view", 152, 409, 80, 10, {
        "name": "custom_sp_dots",
        "visible": "false",
    }, [
        mk("view", 0, 2, 6, 6, {
            "name": f"sp_dot_{i}",
            "visible": "false",
            "style:normal:bg_color": "#566C87",
            "style:normal:round_radius": "3",
        }) for i in range(5)
    ])

    #    b) Native 4th subpage: Lyrics + Album cover + Progress bar + timers (v4.1 bigger/brighter/bold)
    sp_lyric = mk("view", 44, 114, 304, 286, {
        "name": "custom_sp_lyric",
        "visible": "false",
        "style:normal:bg_color": "#0D182E",
        "style:normal:border_color": "#2A3E57",
        "style:normal:border_width": "1",
        "style:normal:round_radius": "20",
    }, [
        mk("image", 14, 10, 72, 72, {
            "name": "sp_album_art",
            "visible": "true",
            "draw_type": "scale",
            "image": "AlbumDefault",
        }),
        mk("image", 14, 10, 72, 72, {
            "name": "sp_album_frame",
            "visible": "true",
            "draw_type": "scale",
            "image": "AlbumFrame_Night",
        }),
        mk("label", 97, 13, 196, 32, {
            "name": "sp_song_title_b", "visible": "false", "text": "",
            "style:normal:font_size": "24", "style:normal:text_color": "#FFFFFF",
            "style:normal:text_align_h": "left",
        }),
        label("sp_song_title", 96, 12, 196, 32, "", 22, "#FFFFFF", "left"),
        label("sp_song_artist", 96, 46, 196, 24, "", 16, "#C8DAF0", "left"),
        label("sp_lyric_prev", 12, 98, 280, 28, "", 17, "#C8DAF0", "center"),
        mk("label", 7, 133, 292, 72, {
            "name": "sp_lyric_cur_b", "visible": "false", "text": "",
            "style:normal:font_size": "24", "style:normal:text_color": "#FFFFFF",
            "style:normal:text_align_h": "center",
        }),
        label("sp_lyric_cur", 12, 132, 280, 68, "等待歌词同步", 24, "#FFFFFF", "center"),
        label("sp_lyric_next", 12, 210, 280, 28, "", 17, "#C8DAF0", "center"),
        mk("view", 18, 254, 268, 6, {
            "name": "sp_lyric_prog_bg",
            "visible": "true",
            "style:normal:bg_color": "#2A3E57",
            "style:normal:round_radius": "3",
        }),
        mk("view", 18, 254, 0, 6, {
            "name": "sp_lyric_prog_fg",
            "visible": "false",
            "style:normal:bg_color": "#7FE0FF",
            "style:normal:round_radius": "3",
        }),
        label("sp_lyric_time_l", 18, 264, 90, 20, "00:00", 15, "#C8DAF0", "left", font="Montserrat_Semi_Bold"),
        label("sp_lyric_time_r", 196, 264, 90, 20, "--:--", 15, "#C8DAF0", "right", font="Montserrat_Semi_Bold"),
    ])

    #    c) Native 5th subpage: Real-time Trip & Energy consumption card (bigger/bold numeric values)
    sp_trip = mk("view", 44, 114, 304, 286, {
        "name": "custom_sp_trip",
        "visible": "false",
        "style:normal:bg_color": "#0D182E",
        "style:normal:border_color": "#2A3E57",
        "style:normal:border_width": "1",
        "style:normal:round_radius": "20",
    }, [
        label("sp_trip_hdr", 16, 8, 272, 26, "本次行程", 20, "#FFFFFF", "left"),
        label("sp_trip_avg_lbl", 16, 38, 110, 20, "平均电耗", 17, "#C8DAF0", "left"),
        label("sp_trip_avg_val", 16, 58, 130, 44, "--.-", 40, "#7FE0FF", "left", font="Montserrat_Semi_Bold"),
        label("sp_trip_avg_unit", 148, 72, 140, 24, "kWh/100km", 16, "#C8DAF0", "left"),
        label("sp_tr_km_lbl", 16, 112, 110, 24, "本次里程", 17, "#C8DAF0", "left"),
        label("sp_tr_km_val", 120, 112, 168, 24, "0.0 km", 21, "#FFFFFF", "right", font="Montserrat_Semi_Bold"),
        label("sp_tr_time_lbl", 16, 139, 110, 24, "行车时长", 17, "#C8DAF0", "left"),
        label("sp_tr_time_val", 120, 139, 168, 24, "00:00", 21, "#FFFFFF", "right", font="Montserrat_Semi_Bold"),
        label("sp_tr_net_lbl", 16, 166, 110, 24, "净耗电量", 17, "#C8DAF0", "left"),
        label("sp_tr_net_val", 120, 166, 168, 24, "0.00 kWh", 21, "#FFFFFF", "right", font="Montserrat_Semi_Bold"),
        label("sp_tr_reg_lbl", 16, 193, 110, 24, "动能回收", 17, "#C8DAF0", "left"),
        label("sp_tr_reg_val", 120, 193, 168, 24, "0.00 kWh", 21, "#6BFFB8", "right", font="Montserrat_Semi_Bold"),
        label("sp_tr_spd_lbl", 16, 220, 110, 24, "均速/极速", 17, "#C8DAF0", "left"),
        label("sp_tr_spd_val", 120, 220, 168, 24, "0 / 0 km/h", 20, "#FFFFFF", "right", font="Montserrat_Semi_Bold"),
        label("sp_tr_pk_lbl", 16, 247, 110, 24, "峰值功率", 17, "#C8DAF0", "left"),
        label("sp_tr_pk_val", 120, 247, 168, 24, "0.0 kW", 20, "#FFFFFF", "right", font="Montserrat_Semi_Bold"),
    ])

    #    d) Charging extra monitor row (sits cleanly beneath OEM subpageChrg @ y=372..404)
    sp_chrg = mk("view", 60, 372, 260, 32, {
        "name": "custom_sp_chrg",
        "visible": "false",
    }, [
        label("sp_chrg_kwh", 0, 2, 156, 28, "已充 0.00 kWh", 20, "#6BFFB8", "left"),
        label("sp_chrg_meta", 156, 2, 104, 28, "SOC --%", 19, "#C8DAF0", "right", font="Montserrat_Semi_Bold"),
    ])

    # Insert before OEM fault popups so safety alerts ALWAYS stay on top!
    insert_at = len(root.children)
    for i, ch in enumerate(root.children):
        if "Popups" in (ch.get("name") or ""):
            insert_at = i
            break
    added = [date, nav_card, lyric_box, sp_dots, sp_lyric, sp_trip, sp_chrg] + dyn_children
    root.children[insert_at:insert_at] = added
    new_page = repack.serialize_ui(root)
    rp = repack.parse_ui(new_page)
    assert repack.serialize_ui(rp) == new_page, "UI roundtrip mismatch"
    added_count = len(list(repack.walk(rp))) - before
    assert added_count == 70, f"expected 70 added widgets, got {added_count}"
    print("driving_page.bin: %d -> %d widgets (+%d), %d bytes" % (before, before + added_count, added_count, len(new_page)))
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
    replaced = 0
    added = 0
    total_bytes = 0
    # 1. Preserve user's original high-res custom wallpapers in firmware/custom_assets/!
    for fn in ("Bg_2.png", "Bg_1.png"):
        p = os.path.join(ASSETS_DIR, fn)
        if not os.path.exists(p):
            p = os.path.join(V3_DIR, fn)
        total_bytes += replace_existing(fw, "assets/default/raw/images/xx/" + fn, p)
        replaced += 1

    # 2. Noise-reduced OEM adornments & luminous perspective lane
    for fn in ADORN_ASSETS:
        p = os.path.join(V3_DIR, fn)
        if os.path.exists(p):
            total_bytes += replace_existing(fw, "assets/default/raw/images/xx/" + fn, p)
            replaced += 1

    # 3. 16 drive-mode badges — ALWAYS preserve user's custom anime/star/mushroom/flame badges!
    dm_dir = os.path.join(ASSETS_DIR, "drive_modes")
    if not os.path.isdir(dm_dir):
        dm_dir = os.path.join(V3_DIR, "drive_modes")
    for fn in sorted(f for f in os.listdir(dm_dir) if f.endswith(".png")):
        total_bytes += replace_existing(fw, "assets/default/raw/images/xx/" + fn, os.path.join(dm_dir, fn))
        replaced += 1

    # 4. 30 car-model layers (preserve user's custom 30-layer car model)
    nc_dir = os.path.join(ASSETS_DIR, "nomcar")
    for fn in sorted(f for f in os.listdir(nc_dir) if f.endswith(".png")):
        total_bytes += replace_existing(fw, "assets/default/raw/images/xx/" + fn, os.path.join(nc_dir, fn))
        replaced += 1

    # 5. Subsetted + Hangul default.ttf
    custom_font = os.path.join(ASSETS_DIR, "font_default.ttf")
    if os.path.exists(custom_font):
        fb = _read(custom_font)
        fw.set_asset("assets/default/raw/fonts/default.ttf", fb)
        replaced += 1
        total_bytes += len(fb)

    if full:
        for fn in V3_EXTRA_ASSETS:
            p = os.path.join(V3_DIR, fn)
            if not os.path.exists(p):
                p = os.path.join(ASSETS_DIR, fn)
            b = _read(p)
            upsert_asset(fw, "assets/default/raw/images/xx/" + fn, b)
            added += 1
            total_bytes += len(b)

        nav_dir = os.path.join(V3_DIR, "nav_icons")
        if not os.path.isdir(nav_dir):
            nav_dir = os.path.join(ASSETS_DIR, "nav_icons")
        for nm in NAV_ICONS:
            b = _read(os.path.join(nav_dir, nm + ".png"))
            upsert_asset(fw, "assets/default/raw/images/xx/" + nm + ".png", b)
            added += 1
            total_bytes += len(b)
    print(f"assets: replaced={replaced}, added={added}, total_bytes={total_bytes}")


def verify(out, fw, stub_len=0):
    total, hcrc = struct.unpack_from("<II", out, 8)
    assert total == len(out)
    assert len(out) <= 0x14C0000, f"firmware exceeds 0x14C0000 limit: {len(out)}"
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


def write_deterministic_zip(zp, entries):
    """Write a bit-for-bit reproducible ZIP with fixed DOS timestamp (1980-01-01 00:00:00)."""
    with zipfile.ZipFile(zp, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for name, data in entries:
            zi = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.create_system = 3
            zi.external_attr = 0o100644 << 16
            z.writestr(zi, data)


def code_region_sha256(fw_bytes):
    return hashlib.sha256(fw_bytes[0x40:repack.ROMA_OFF]).hexdigest()


def read_u32(b, off):
    return struct.unpack_from("<I", b, off)[0]


def build_one(mode):
    blob = bytearray(_read(os.path.join(HERE, "update.bin")))
    if mode == "recovery":
        stub, syms = load_recovery_stub()
        stub_len = patch_code(blob, stub, syms)
        fw = repack.Firmware(bytes(blob))
        build_ui(fw)
        apply_assets(fw, True)
        bin_name, zip_name = "update_recovery.bin", "cluster_ICsystem_recovery.zip"
    elif mode == "full":
        stub, syms = link_stub.build_stub(STUB_VA)
        stub_len = patch_code(blob, stub, syms)
        fw = repack.Firmware(bytes(blob))
        build_ui(fw)
        apply_assets(fw, True)
        bin_name, zip_name = "update_final.bin", "cluster_ICsystem_final.zip"
    else:
        stub_len = 0
        fw = repack.Firmware(bytes(blob))
        apply_assets(fw, False)
        bin_name, zip_name = "update_assets.bin", "cluster_ICsystem_assets.zip"

    out = fw.rebuild()
    hcrc, rcrc, bcrc = verify(out, fw, stub_len)

    open(os.path.join(HERE, bin_name), "wb").write(out)
    mcu = _read(os.path.join(HERE, "mcuapp.bin"))
    zp = os.path.join(HERE, zip_name)
    write_deterministic_zip(zp, [("mcuapp.bin", mcu), ("update.bin", out)])
    zb = _read(zp)
    print("%s: %d B  assets=%d  hdr=0x%08x roma=0x%08x bani=0x%08x code_sha=%s"
          % (bin_name, len(out), len(fw.assets), hcrc, rcrc, bcrc, code_region_sha256(out)[:16]))
    print("%s: %d B md5=%s sha256=%s"
          % (zip_name, len(zb), hashlib.md5(zb).hexdigest(), hashlib.sha256(zb).hexdigest()[:16]))
    return out


def sync_android_assets(stock_bytes, full_bytes, recovery_bytes, assets_bytes):
    app_assets = os.path.normpath(os.path.join(HERE, "..", "android-app", "assets"))
    os.makedirs(app_assets, exist_ok=True)
    mcu = _read(os.path.join(HERE, "mcuapp.bin"))

    open(os.path.join(app_assets, "base_full_update.bin"), "wb").write(full_bytes)
    open(os.path.join(app_assets, "base_assets_update.bin"), "wb").write(assets_bytes)
    open(os.path.join(app_assets, "mcuapp.bin"), "wb").write(mcu)
    # base_stock_update.bin stays synchronized with stock firmware/update.bin (or trimmed assets-only stock)
    stock_dst = os.path.join(app_assets, "base_stock_update.bin")
    if not os.path.exists(stock_dst):
        open(stock_dst, "wb").write(stock_bytes)
    else:
        existing_stock = _read(stock_dst)
        assert code_region_sha256(existing_stock) == code_region_sha256(stock_bytes), (
            "base_stock_update.bin code region diverges from firmware/update.bin!"
        )

    manifest = "\n".join([
        "# Auto-generated by firmware/build_dynamic.py — DO NOT EDIT BY HAND",
        "version=4.2",
        f"stock_code_sha256={code_region_sha256(stock_bytes)}",
        f"full_code_sha256={code_region_sha256(full_bytes)}",
        f"recovery_code_sha256={code_region_sha256(recovery_bytes)}",
        f"mcuapp_sha256={hashlib.sha256(mcu).hexdigest()}",
        f"mcuapp_size={len(mcu)}",
        f"full_hook1=0x{read_u32(full_bytes, HOOK1_OFF):08x}",
        f"full_hook2=0x{read_u32(full_bytes, HOOK2_OFF):08x}",
        f"full_hook3=0x{read_u32(full_bytes, HOOK3_OFF):08x}",
        f"full_hook4=0x{read_u32(full_bytes, HOOK4_OFF):08x}",
        f"recovery_hook1=0x{read_u32(recovery_bytes, HOOK1_OFF):08x}",
        f"recovery_hook2=0x{read_u32(recovery_bytes, HOOK2_OFF):08x}",
        f"recovery_hook3=0x{read_u32(recovery_bytes, HOOK3_OFF):08x}",
        f"recovery_hook4=0x{read_u32(recovery_bytes, HOOK4_OFF):08x}",
        "",
    ])
    open(os.path.join(app_assets, "firmware_manifest.properties"), "w", encoding="utf-8").write(manifest)
    print("Synced android-app/assets/ + firmware_manifest.properties")


def main():
    mode = "full"
    for a in sys.argv[1:]:
        if a.startswith("--mode="):
            mode = a.split("=", 1)[1]
    if mode == "all":
        stock_bytes = _read(os.path.join(HERE, "update.bin"))
        full_bytes = build_one("full")
        rec_bytes = build_one("recovery")
        assets_bytes = build_one("assets-only")
        sync_android_assets(stock_bytes, full_bytes, rec_bytes, assets_bytes)
        return
    if mode not in ("full", "assets-only", "recovery"):
        raise SystemExit("mode must be full, assets-only, recovery or all")
    build_one(mode)


if __name__ == "__main__":
    main()
