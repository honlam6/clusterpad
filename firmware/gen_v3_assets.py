#!/usr/bin/env python3
"""Generate ClusterPad v3.0 studio-grade automotive HMI assets (all strict 8-bit RGBA PNG).

Generates under firmware/custom_assets/v3/:
  Wallpapers (1280x480):
    Bg_1.png (Night Obsidian-Sapphire), Bg_2.png (Day Arctic Pearl), CustomBg2.png (Nebula Purple)
  Noise-Reduced Stock Adornments (exact OEM pixel dimensions):
    BgDrivingAdorn_L1/L2.png (388x454) - subtle architectural ambient wing arc
    BgDrivingAdorn_R1/R2.png (388x454) - precision luminous speedometer ring halo
    BgDrivingAdorn_B1/B2.png (1280x76) - frosted bottom dock with 1px specular horizon
    DrivingBg_Lane1/2.png    (360x277) - NIO/Li-Auto translucent luminous perspective lane
  Glassmorphic v3.0 Overlays:
    NavCardBg_Night/Day/Purple.png (360x204) - frosted glass nav card + accent glow rail
    PillBg_Night/Day/Purple.png    (336x40)  - top-right traffic-light / speed-limit pill
    MapMask_Night/Day.png          (548x344) - feathered rounded vignette bezel for PiP map
  Crisp 64x64 Vector Nav Turn Icons:
    nav_icons/NavTurn_*.png (7 icons, 4x supersampled anti-aliased with subtle bloom)
  Refined Drive Mode Badges (exact OEM 158x39 EV / 67x25 HPEV):
    drive_modes/DriveModeBg_*.png (16 badges)
"""
import math
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "custom_assets", "v3")
FONT_CJK = os.path.join(HERE, "custom_assets", "font_default.ttf")
if not os.path.exists(FONT_CJK):
    FONT_CJK = os.path.join(HERE, "font_default.ttf")


def save_rgba(img, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.convert("RGBA").save(path, format="PNG", optimize=True)


def _radial(h, w, cx, cy, rx, ry, power=2.0):
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    d2 = ((xx - cx) / rx) ** 2 + ((yy - cy) / ry) ** 2
    return np.exp(-np.power(np.maximum(d2, 0.0), power * 0.5))


# ------------------------------------------------------------------ Wallpapers
def make_wallpapers():
    W, H = 1280, 480
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    ny = yy / float(H - 1)
    nx = (xx / float(W - 1)) * 2.0 - 1.0

    # 1. NIGHT: Deep Obsidian-Sapphire Cockpit Studio (high contrast, zero visual clutter)
    top = np.array([4, 8, 16], np.float32)
    mid = np.array([9, 17, 32], np.float32)
    bot = np.array([4, 7, 14], np.float32)
    t1 = np.clip(ny / 0.52, 0, 1)[..., None]
    t2 = np.clip((ny - 0.52) / 0.48, 0, 1)[..., None]
    night = np.where(ny[..., None] < 0.52, top + (mid - top) * t1, mid + (bot - mid) * t2)

    # Sculpted horizon & symmetrical instrument wing glows
    g_center = _radial(H, W, 640, 290, 420, 220, 1.9)[..., None]
    g_left   = _radial(H, W, 220, 235, 310, 210, 2.0)[..., None]
    g_right  = _radial(H, W, 1030, 260, 290, 200, 2.0)[..., None]
    g_top    = _radial(H, W, 640, 20, 480, 90, 2.0)[..., None]
    night += g_center * np.array([16, 46, 86], np.float32) * 0.65
    night += g_left   * np.array([14, 58, 96], np.float32) * 0.38
    night += g_right  * np.array([20, 62, 112], np.float32) * 0.42
    night += g_top    * np.array([28, 72, 128], np.float32) * 0.22

    # Ultra-subtle horizon shimmer line at y=220 (architectural depth)
    horiz = np.exp(-((yy - 224.0) / 1.8) ** 2) * np.exp(-((nx / 0.72) ** 2))
    night += horiz[..., None] * np.array([56, 140, 220], np.float32) * 0.16

    # Gentle edge vignette & darker bottom dock band
    vig = 1.0 - 0.30 * np.clip(nx * nx * 0.65 + (ny - 0.45) ** 2 * 0.9, 0, 1)
    night *= vig[..., None]
    dock = np.clip((yy - 404.0) / 76.0, 0, 1)[..., None]
    night *= (1.0 - 0.48 * dock)
    save_rgba(Image.fromarray(np.clip(night, 0, 255).astype(np.uint8), "RGB"), os.path.join(OUT, "Bg_1.png"))

    # 2. DAY: Sculpted Arctic Pearl Silver-Blue Studio (crisp daylight legibility)
    d_top = np.array([232, 240, 250], np.float32)
    d_mid = np.array([244, 248, 254], np.float32)
    d_bot = np.array([216, 228, 242], np.float32)
    day = np.where(ny[..., None] < 0.48, d_top + (d_mid - d_top) * np.clip(ny / 0.48, 0, 1)[..., None],
                   d_mid + (d_bot - d_mid) * np.clip((ny - 0.48) / 0.52, 0, 1)[..., None])
    day += _radial(H, W, 640, 180, 520, 220, 1.8)[..., None] * np.array([16, 18, 22], np.float32)
    day += _radial(H, W, 1040, 260, 310, 210, 2.0)[..., None] * np.array([-14, -4, 14], np.float32) * 0.55
    day += _radial(H, W, 220, 240, 310, 210, 2.0)[..., None] * np.array([-10, -2, 12], np.float32) * 0.45
    day -= horiz[..., None] * np.array([26, 42, 64], np.float32) * 0.14
    day *= (1.0 - 0.06 * np.clip(nx * nx * 0.7, 0, 1))[..., None]
    day *= (1.0 - 0.10 * dock)
    save_rgba(Image.fromarray(np.clip(day, 0, 255).astype(np.uint8), "RGB"), os.path.join(OUT, "Bg_2.png"))

    # 3. PURPLE: Nebula Obsidian-Amethyst Luxury Night
    p_top = np.array([8, 5, 18], np.float32)
    p_mid = np.array([19, 11, 38], np.float32)
    p_bot = np.array([7, 4, 15], np.float32)
    pur = np.where(ny[..., None] < 0.50, p_top + (p_mid - p_top) * np.clip(ny / 0.50, 0, 1)[..., None],
                   p_mid + (p_bot - p_mid) * np.clip((ny - 0.50) / 0.50, 0, 1)[..., None])
    pur += _radial(H, W, 640, 280, 440, 230, 1.9)[..., None] * np.array([72, 28, 124], np.float32) * 0.55
    pur += _radial(H, W, 210, 220, 320, 210, 2.0)[..., None] * np.array([96, 36, 148], np.float32) * 0.42
    pur += _radial(H, W, 1040, 260, 300, 200, 2.0)[..., None] * np.array([34, 72, 148], np.float32) * 0.44
    pur += horiz[..., None] * np.array([164, 96, 240], np.float32) * 0.22
    pur *= vig[..., None]
    pur *= (1.0 - 0.48 * dock)
    save_rgba(Image.fromarray(np.clip(pur, 0, 255).astype(np.uint8), "RGB"), os.path.join(OUT, "CustomBg2.png"))


# ------------------------------------------------------ Noise-Reduced OEM Adornments
def make_adornments():
    # 1. Left wing (388x454 @ x=56, y=26): ultra-clean transparent wing so custom wallpaper castles/artwork shine!
    for idx, is_day in (("1", False), ("2", True)):
        W, H = 388, 454
        im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        save_rgba(im, os.path.join(OUT, f"BgDrivingAdorn_L{idx}.png"))

    # 2. Right wing (388x454 @ x=836, y=26): ultra-delicate luminous speedometer halo (transparent center, zero diamond clutter!)
    for idx, is_day in (("1", False), ("2", True)):
        S = 2
        W, H = 388, 454
        im = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
        dr = ImageDraw.Draw(im)
        cx, cy = 194 * S, 250 * S
        r_out = 132 * S

        ring_soft = (46, 116, 210, 32) if is_day else (72, 182, 255, 38)
        ring_main = (38, 108, 206, 86) if is_day else (126, 214, 255, 118)
        tick_col  = (58, 114, 186, 62) if is_day else (150, 216, 255, 72)

        dr.arc([cx - r_out, cy - r_out, cx + r_out, cy + r_out], start=142, end=398, fill=ring_soft, width=6 * S)
        dr.arc([cx - r_out, cy - r_out, cx + r_out, cy + r_out], start=148, end=392, fill=ring_main, width=2 * S)
        for deg in range(150, 391, 15):
            rad = math.radians(deg)
            major = ((deg - 150) % 60 == 0)
            r0 = (126 if major else 129) * S
            r1 = 135 * S
            x0, y0 = cx + math.cos(rad) * r0, cy + math.sin(rad) * r0
            x1, y1 = cx + math.cos(rad) * r1, cy + math.sin(rad) * r1
            dr.line([(x0, y0), (x1, y1)], fill=ring_main if major else tick_col, width=(2 if major else 1) * S)

        glow = im.filter(ImageFilter.GaussianBlur(5.0))
        glow.putalpha(glow.getchannel("A").point(lambda a: int(a * 0.38)))
        comp = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
        comp.alpha_composite(glow)
        comp.alpha_composite(im)
        save_rgba(comp.resize((W, H), Image.LANCZOS), os.path.join(OUT, f"BgDrivingAdorn_R{idx}.png"))

    # 3. Bottom dock (1280x76 @ 0, 400): sleek frosted gradient bar + 1px specular horizon edge
    for idx, is_day in (("1", False), ("2", True)):
        W, H = 1280, 76
        yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
        t = np.clip((yy - 16.0) / float(H - 16), 0.0, 1.0)
        arr = np.zeros((H, W, 4), dtype=np.float32)
        if is_day:
            arr[..., 0] = 235; arr[..., 1] = 242; arr[..., 2] = 250
            arr[..., 3] = (t ** 1.15) * 165.0
            line_col = np.array([120, 154, 196, 110], np.float32)
        else:
            arr[..., 0] = 6; arr[..., 1] = 12; arr[..., 2] = 24
            arr[..., 3] = (t ** 1.1) * 195.0
            line_col = np.array([105, 185, 255, 95], np.float32)
        # 1px fading horizon hairline at y=24
        nx = (np.arange(W, dtype=np.float32) / float(W - 1)) * 2.0 - 1.0
        fade = np.clip(1.0 - (nx ** 2) * 0.85, 0.0, 1.0)
        arr[24, :, :3] = line_col[:3]
        arr[24, :, 3] = np.maximum(arr[24, :, 3], line_col[3] * fade)
        save_rgba(Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGBA"),
                  os.path.join(OUT, f"BgDrivingAdorn_B{idx}.png"))

    # 4. Center Perspective Lane (360x277 inside radar_D): ultra-delicate luminous rails + subtle car shadow
    #    Zero milky fill so custom horizon/sunset/aurora wallpaper remains crystal clear!
    for idx, is_day in (("1", False), ("2", True)):
        W, H = 360, 277
        S = 2
        top_l, top_r = 126 * S, 234 * S
        bot_l, bot_r = 22 * S, 338 * S
        top_y, bot_y = 66 * S, H * S

        yy, xx = np.mgrid[0:H * S, 0:W * S].astype(np.float32)
        vt = np.clip((yy - top_y) / max(1.0, float(bot_y - top_y)), 0.0, 1.0)

        rails = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
        rdr = ImageDraw.Draw(rails)
        rail_col = (64, 146, 240, 140) if is_day else (98, 206, 255, 175)
        core_col = (255, 255, 255, 130)
        rdr.line([(top_l, top_y), (bot_l, bot_y)], fill=rail_col, width=3 * S)
        rdr.line([(top_r, top_y), (bot_r, bot_y)], fill=rail_col, width=3 * S)
        rdr.line([(top_l, top_y), (bot_l, bot_y)], fill=core_col, width=1 * S)
        rdr.line([(top_r, top_y), (bot_r, bot_y)], fill=core_col, width=1 * S)

        r_arr = np.asarray(rails, dtype=np.float32)
        r_arr[..., 3] *= np.clip((vt / 0.42), 0.0, 1.0) * (1.0 - 0.30 * np.clip((vt - 0.78) / 0.22, 0.0, 1.0))
        rails_faded = Image.fromarray(np.clip(r_arr, 0, 255).astype(np.uint8), "RGBA")
        rails_glow = rails_faded.filter(ImageFilter.GaussianBlur(4.0))

        sh = _radial(H * S, W * S, 180 * S, 202 * S, 54 * S, 36 * S, 2.2)
        sh_arr = np.zeros((H * S, W * S, 4), dtype=np.float32)
        sh_arr[..., 0] = 4; sh_arr[..., 1] = 10; sh_arr[..., 2] = 22
        sh_arr[..., 3] = sh * (78.0 if is_day else 125.0)
        sh_im = Image.fromarray(np.clip(sh_arr, 0, 255).astype(np.uint8), "RGBA")

        comp = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
        comp.alpha_composite(rails_glow)
        comp.alpha_composite(rails_faded)
        comp.alpha_composite(sh_im)
        save_rgba(comp.resize((W, H), Image.LANCZOS), os.path.join(OUT, f"DrivingBg_Lane{idx}.png"))


# ---------------------------------------------------------- Glassmorphic v3 Overlays
def make_glass_card(W, H, radius, bg_rgba, border_rgba, top_hi_rgba, accent_rgba, divider_y=None):
    S = 2
    img = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
    # Soft drop shadow inset
    pad = 6 * S
    box = [pad, pad - 2 * S, W * S - pad, H * S - pad - 2 * S]
    sh = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle([pad, pad + 3 * S, W * S - pad, H * S - pad + 2 * S],
                                         radius=radius * S, fill=(0, 6, 18, 120))
    sh = sh.filter(ImageFilter.GaussianBlur(5 * S))
    img.alpha_composite(sh)

    # Translucent frosted body with subtle top-to-bottom vertical sheen
    card = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
    mask = Image.new("L", (W * S, H * S), 0)
    ImageDraw.Draw(mask).rounded_rectangle(box, radius=radius * S, fill=255)
    yy, xx = np.mgrid[0:H * S, 0:W * S].astype(np.float32)
    t = np.clip((yy - box[1]) / max(1.0, float(box[3] - box[1])), 0.0, 1.0)
    c_arr = np.zeros((H * S, W * S, 4), dtype=np.float32)
    c_arr[..., 0] = bg_rgba[0] + (1.0 - t) * 14.0
    c_arr[..., 1] = bg_rgba[1] + (1.0 - t) * 18.0
    c_arr[..., 2] = bg_rgba[2] + (1.0 - t) * 24.0
    c_arr[..., 3] = bg_rgba[3]
    # Subtle left-edge accent light bleed
    if accent_rgba is not None:
        bleed = np.exp(-np.maximum(0.0, (xx - box[0]) / (38.0 * S)) ** 1.4)
        c_arr[..., 0] = c_arr[..., 0] * (1.0 - bleed * 0.22) + accent_rgba[0] * (bleed * 0.22)
        c_arr[..., 1] = c_arr[..., 1] * (1.0 - bleed * 0.22) + accent_rgba[1] * (bleed * 0.22)
        c_arr[..., 2] = c_arr[..., 2] * (1.0 - bleed * 0.22) + accent_rgba[2] * (bleed * 0.22)
    m_arr = np.asarray(mask, dtype=np.float32) / 255.0
    c_arr[..., 3] *= m_arr
    card = Image.fromarray(np.clip(c_arr, 0, 255).astype(np.uint8), "RGBA")
    img.alpha_composite(card)

    # Crisp glass rim + specular top highlight
    dr = ImageDraw.Draw(img)
    dr.rounded_rectangle(box, radius=radius * S, outline=border_rgba, width=2)
    dr.line([(box[0] + radius * S, box[1] + 1), (box[2] - radius * S, box[1] + 1)], fill=top_hi_rgba, width=2)

    # Glowing vertical semantic accent rail on left interior edge
    if accent_rgba is not None:
        rail = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
        rx0 = box[0] + 6 * S
        ry0 = box[1] + 22 * S
        ry1 = box[3] - 22 * S
        ImageDraw.Draw(rail).rounded_rectangle([rx0, ry0, rx0 + 4 * S, ry1], radius=2 * S, fill=accent_rgba)
        rail_g = rail.filter(ImageFilter.GaussianBlur(3 * S))
        img.alpha_composite(rail_g)
        img.alpha_composite(rail)

    # Hairline horizontal divider above ETA/remain row
    if divider_y is not None:
        dy = divider_y * S
        dr.line([(box[0] + 22 * S, dy), (box[2] - 22 * S, dy)], fill=(border_rgba[0], border_rgba[1], border_rgba[2], 70), width=2)

    return img.resize((W, H), Image.LANCZOS)


def make_glass_overlays():
    # Sleek Frosted Glass Navigation Card Backdrops (428x78 universal banner; scales cleanly to all 4 presets!)
    save_rgba(make_glass_card(
        428, 78, 20,
        bg_rgba=(10, 20, 38, 186),
        border_rgba=(124, 194, 255, 118),
        top_hi_rgba=(225, 244, 255, 175),
        accent_rgba=(56, 186, 255, 245),
        divider_y=None,
    ), os.path.join(OUT, "NavCardBg_Night.png"))

    save_rgba(make_glass_card(
        428, 78, 20,
        bg_rgba=(250, 252, 255, 204),
        border_rgba=(140, 176, 224, 148),
        top_hi_rgba=(255, 255, 255, 245),
        accent_rgba=(37, 118, 246, 245),
        divider_y=None,
    ), os.path.join(OUT, "NavCardBg_Day.png"))

    save_rgba(make_glass_card(
        428, 78, 20,
        bg_rgba=(22, 14, 44, 188),
        border_rgba=(182, 136, 255, 125),
        top_hi_rgba=(238, 218, 255, 175),
        accent_rgba=(172, 98, 255, 245),
        divider_y=None,
    ), os.path.join(OUT, "NavCardBg_Purple.png"))

    # Top-Right Traffic-Light / Speed-Limit Capsule Pills (336x38 @ 904,84)
    save_rgba(make_glass_card(
        336, 38, 16,
        bg_rgba=(12, 22, 42, 205),
        border_rgba=(110, 180, 255, 95),
        top_hi_rgba=(210, 238, 255, 140),
        accent_rgba=None,
    ), os.path.join(OUT, "PillBg_Night.png"))

    save_rgba(make_glass_card(
        336, 38, 16,
        bg_rgba=(245, 250, 255, 224),
        border_rgba=(140, 176, 224, 140),
        top_hi_rgba=(255, 255, 255, 240),
        accent_rgba=None,
    ), os.path.join(OUT, "PillBg_Day.png"))

    save_rgba(make_glass_card(
        336, 38, 16,
        bg_rgba=(24, 14, 46, 208),
        border_rgba=(176, 130, 255, 110),
        top_hi_rgba=(236, 212, 255, 150),
        accent_rgba=None,
    ), os.path.join(OUT, "PillBg_Purple.png"))

    # Center PiP Map Cinema Edge-Feathered Vignette (500x340 around 480x320 stream @ 392,96)
    # Wide soft gradient dissolve on all 4 sides so the live map melts naturally into the cockpit!
    for tag, frame_rgb, rim_rgba in (
        ("Night", (6, 13, 25), (108, 192, 255, 110)),
        ("Day",   (228, 238, 248), (118, 156, 206, 125)),
    ):
        W, H = 500, 340
        outer = Image.new("RGBA", (W, H), (frame_rgb[0], frame_rgb[1], frame_rgb[2], 255))
        hole = Image.new("L", (W, H), 255)
        ImageDraw.Draw(hole).rounded_rectangle([10, 10, W - 11, H - 11], radius=24, fill=0)
        # Wide 30px soft feather dissolve into the map interior (reference-photo seamless look!)
        hole_soft = Image.new("L", (W, H), 255)
        ImageDraw.Draw(hole_soft).rounded_rectangle([32, 28, W - 33, H - 29], radius=22, fill=0)
        hole_soft = hole_soft.filter(ImageFilter.GaussianBlur(14.0))
        a_out = np.asarray(hole, dtype=np.float32)
        a_soft = np.asarray(hole_soft, dtype=np.float32) * 0.88
        alpha = np.clip(np.maximum(a_out, a_soft), 0, 255).astype(np.uint8)
        yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
        edge_d = np.minimum(np.minimum(xx, W - 1 - xx), np.minimum(yy, H - 1 - yy))
        edge_fade = np.clip(edge_d / 12.0, 0.0, 1.0)
        alpha = (alpha.astype(np.float32) * edge_fade).astype(np.uint8)
        outer.putalpha(Image.fromarray(alpha, "L"))
        rim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        ImageDraw.Draw(rim).rounded_rectangle([12, 12, W - 13, H - 13], radius=22, outline=rim_rgba, width=1)
        outer.alpha_composite(rim)
        save_rgba(outer, os.path.join(OUT, f"MapMask_{tag}.png"))

    # Rounded Glass Bezel Overlay for Live 96x96 Album Cover Art (AlbumFrame_Night/Day.png)
    # Masks square RGB565 JPEG corners into razor-sharp rounded squares + specular glass rim!
    for tag, corner_rgb, rim_rgba in (
        ("Night", (10, 20, 38), (185, 224, 255, 165)),
        ("Day",   (242, 248, 255), (120, 160, 212, 165)),
    ):
        W, H = 96, 96
        bezel = Image.new("RGBA", (W, H), (corner_rgb[0], corner_rgb[1], corner_rgb[2], 235))
        hole = Image.new("L", (W, H), 255)
        ImageDraw.Draw(hole).rounded_rectangle([2, 2, W - 3, H - 3], radius=16, fill=0)
        bezel.putalpha(hole)
        rim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        ImageDraw.Draw(rim).rounded_rectangle([2, 2, W - 3, H - 3], radius=16, outline=rim_rgba, width=2)
        bezel.alpha_composite(rim)
        save_rgba(bezel, os.path.join(OUT, f"AlbumFrame_{tag}.png"))

    # Default Fallback Vinyl/Music Cover Art (96x96) when Bluetooth sends no artwork
    W, H = 96, 96
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    t = (xx + yy) / float(W + H)
    alb = np.zeros((H, W, 4), dtype=np.float32)
    alb[..., 0] = 28 + t * 54
    alb[..., 1] = 52 + t * 88
    alb[..., 2] = 112 + t * 116
    alb[..., 3] = 255
    alb_im = Image.fromarray(np.clip(alb, 0, 255).astype(np.uint8), "RGBA")
    adr = ImageDraw.Draw(alb_im)
    adr.ellipse([16, 16, 80, 80], fill=(14, 22, 38, 220), outline=(140, 210, 255, 190), width=2)
    adr.ellipse([36, 36, 60, 60], fill=(56, 164, 255, 235), outline=(235, 248, 255, 230), width=2)
    adr.ellipse([45, 45, 51, 51], fill=(14, 22, 38, 255))
    mask = Image.new("L", (W, H), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, W - 1, H - 1], radius=16, fill=255)
    alb_im.putalpha(mask)
    save_rgba(alb_im, os.path.join(OUT, "AlbumDefault.png"))


# ---------------------------------------------------------- Crisp 64x64 Nav Icons
def make_nav_icons():
    d = os.path.join(OUT, "nav_icons")
    os.makedirs(d, exist_ok=True)
    S = 4
    W = H = 64
    fg = (248, 252, 255, 255)
    accent = (74, 210, 255, 255)
    badge_bg = (32, 102, 224, 225)
    badge_rim = (138, 210, 255, 175)

    def new():
        im = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
        dr = ImageDraw.Draw(im)
        dr.rounded_rectangle([3 * S, 3 * S, (W - 3) * S, (H - 3) * S],
                             radius=16 * S, fill=badge_bg, outline=badge_rim, width=2 * S)
        return im

    def stroke(dr, pts, color=fg, width=6):
        dr.line([(x * S, y * S) for x, y in pts], fill=color, width=width * S, joint="curve")
        for x, y in pts:
            r = width * S / 2.0
            dr.ellipse([x * S - r, y * S - r, x * S + r, y * S + r], fill=color)

    def arrow(dr, tip, tail, head=11, color=fg):
        stroke(dr, [tail, tip], color=color, width=6)
        tx, ty = tip
        dx, dy = tail[0] - tx, tail[1] - ty
        L = math.hypot(dx, dy) or 1.0
        ux, uy = dx / L, dy / L
        px, py = -uy, ux
        for sign in (1, -1):
            hx = tx + (ux * head * 0.88 + px * sign * head * 0.65)
            hy = ty + (uy * head * 0.88 + py * sign * head * 0.65)
            stroke(dr, [tip, (hx, hy)], color=color, width=5)

    def save(im, name):
        out = im.resize((W, H), Image.LANCZOS)
        save_rgba(out, os.path.join(d, name + ".png"))

    im = new(); dr = ImageDraw.Draw(im)
    stroke(dr, [(36, 48), (36, 30), (20, 30)])
    arrow(dr, (16, 30), (28, 30), 10)
    save(im, "NavTurn_Left")

    im = new(); dr = ImageDraw.Draw(im)
    stroke(dr, [(28, 48), (28, 30), (44, 30)])
    arrow(dr, (48, 30), (36, 30), 10)
    save(im, "NavTurn_Right")

    im = new(); dr = ImageDraw.Draw(im)
    arrow(dr, (32, 16), (32, 48), 11)
    save(im, "NavTurn_Straight")

    im = new(); dr = ImageDraw.Draw(im)
    stroke(dr, [(40, 48), (36, 32), (22, 20)])
    arrow(dr, (18, 17), (27, 24), 10)
    save(im, "NavTurn_SlightLeft")

    im = new(); dr = ImageDraw.Draw(im)
    stroke(dr, [(24, 48), (28, 32), (42, 20)])
    arrow(dr, (46, 17), (37, 24), 10)
    save(im, "NavTurn_SlightRight")

    im = new(); dr = ImageDraw.Draw(im)
    stroke(dr, [(44, 48), (44, 24), (32, 16), (20, 24), (20, 36)])
    arrow(dr, (20, 42), (20, 30), 9)
    save(im, "NavTurn_Uturn")

    im = new(); dr = ImageDraw.Draw(im)
    dr.ellipse([18 * S, 12 * S, 46 * S, 40 * S], outline=fg, width=5 * S)
    dr.ellipse([27 * S, 21 * S, 37 * S, 31 * S], fill=accent)
    stroke(dr, [(32, 40), (32, 50)], color=fg, width=5)
    save(im, "NavTurn_Arrive")


# ---------------------------------------------------------- Luminous Capsule Drive Mode Badges
def make_drive_modes():
    d = os.path.join(OUT, "drive_modes")
    os.makedirs(d, exist_ok=True)
    specs = [
        ("ECO",  "经济模式",  "经济",  (42, 214, 134)),
        ("ECO1", "经济模式+", "经济+", (42, 214, 134)),
        ("Std",  "标准模式",  "标准",  (64, 172, 255)),
        ("Spt",  "运动模式",  "运动",  (255, 92, 82)),
    ]
    for variant, is_day in (("1", False), ("2", True)):
        text_col = (14, 24, 38, 255) if is_day else (234, 244, 255, 255)
        pill_bg  = (242, 248, 255, 200) if is_day else (18, 32, 56, 195)
        for kind in ("EV", "HPEV"):
            W, H = (158, 39) if kind == "EV" else (67, 25)
            S = 4
            for key, ev_txt, hp_txt, acc in specs:
                txt = ev_txt if kind == "EV" else hp_txt
                im = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
                dr = ImageDraw.Draw(im)
                dr.rounded_rectangle([2 * S, 2 * S, (W - 2) * S, (H - 2) * S],
                                     radius=(H // 2 - 2) * S,
                                     fill=pill_bg,
                                     outline=(acc[0], acc[1], acc[2], 165), width=2 * S)
                # Glowing status dot on left of pill
                dot_r = (5.5 if kind == "EV" else 3.5) * S
                dot_cx = (18 if kind == "EV" else 11) * S
                dot_cy = (H / 2.0) * S
                dr.ellipse([dot_cx - dot_r, dot_cy - dot_r, dot_cx + dot_r, dot_cy + dot_r],
                           fill=(acc[0], acc[1], acc[2], 255))
                tx = (32 if kind == "EV" else 19) * S
                fsize = 21 if kind == "EV" else 13
                while fsize > 8:
                    f = ImageFont.truetype(FONT_CJK, fsize * S)
                    if dr.textlength(txt, font=f) <= (W - (38 if kind == "EV" else 23)) * S:
                        break
                    fsize -= 1
                dr.text((tx, dot_cy), txt, font=f, fill=text_col, anchor="lm")
                save_rgba(im.resize((W, H), Image.LANCZOS), os.path.join(d, f"DriveModeBg_{key}_{kind}{variant}.png"))


def main():
    os.makedirs(OUT, exist_ok=True)
    make_wallpapers()
    make_adornments()
    make_glass_overlays()
    make_nav_icons()
    make_drive_modes()
    print("Generated all v3.0 studio HMI assets in", OUT)


if __name__ == "__main__":
    main()
