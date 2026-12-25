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


# ------------------------------------------------------ Noise-Reduced OEM Adornments (v3.2 Zero-Clutter)
def make_adornments():
    # 1. Left wing (388x454 @ x=56, y=26): 100% transparent so custom castle wallpaper & OEM tire pressure breathe!
    for idx in ("1", "2"):
        save_rgba(Image.new("RGBA", (388, 454), (0, 0, 0, 0)),
                  os.path.join(OUT, f"BgDrivingAdorn_L{idx}.png"))

    # 2. Right wing (388x454 @ x=836, y=26): 100% transparent — ZERO circle around speedometer!
    for idx in ("1", "2"):
        save_rgba(Image.new("RGBA", (388, 454), (0, 0, 0, 0)),
                  os.path.join(OUT, f"BgDrivingAdorn_R{idx}.png"))

    # 3. Bottom dock (1280x76 @ 0, 400): ZERO horizontal line! Pure invisible-edge soft vignette fade at bottom edge.
    for idx, is_day in (("1", False), ("2", True)):
        W, H = 1280, 76
        yy, _ = np.mgrid[0:H, 0:W].astype(np.float32)
        # Smoothstep starting at y=28 (alpha=0, slope=0 -> completely invisible boundary, zero line!)
        t = np.clip((yy - 28.0) / float(H - 28), 0.0, 1.0)
        s = t * t * (3.0 - 2.0 * t)
        arr = np.zeros((H, W, 4), dtype=np.float32)
        if is_day:
            arr[..., 0] = 242; arr[..., 1] = 247; arr[..., 2] = 252
            arr[..., 3] = s * 105.0
        else:
            arr[..., 0] = 4; arr[..., 1] = 8; arr[..., 2] = 16
            arr[..., 3] = s * 145.0
        save_rgba(Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGBA"),
                  os.path.join(OUT, f"BgDrivingAdorn_B{idx}.png"))

    # 4. Center Perspective Lane (360x277 inside radar_D): ZERO garish cyan rails!
    #    Only a realistic soft ambient contact shadow underneath the car so the wallpaper stays 100% pure.
    for idx, is_day in (("1", False), ("2", True)):
        W, H = 360, 277
        S = 2
        sh = _radial(H * S, W * S, 180 * S, 206 * S, 54 * S, 32 * S, 2.3)
        sh_arr = np.zeros((H * S, W * S, 4), dtype=np.float32)
        sh_arr[..., 0] = 4; sh_arr[..., 1] = 8; sh_arr[..., 2] = 16
        sh_arr[..., 3] = sh * (68.0 if is_day else 115.0)
        sh_im = Image.fromarray(np.clip(sh_arr, 0, 255).astype(np.uint8), "RGBA")
        save_rgba(sh_im.resize((W, H), Image.LANCZOS), os.path.join(OUT, f"DrivingBg_Lane{idx}.png"))


# ---------------------------------------------------------- Atmospheric Borderless Glass Overlays (v3.2)
def make_glass_card(W, H, radius, bg_rgba, border_rgba, top_hi_rgba, accent_rgba=None, divider_y=None):
    S = 2
    img = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
    pad = 4 * S
    box = [pad, pad - S, W * S - pad, H * S - pad - S]
    # Soft ambient elevation shadow (floats organically over wallpaper with generous inner breathing room)
    sh = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle([pad + S, pad + 2 * S, W * S - pad - S, H * S - pad + S],
                                         radius=radius * S, fill=(0, 4, 12, 82))
    sh = sh.filter(ImageFilter.GaussianBlur(4 * S))
    img.alpha_composite(sh)

    # Translucent smoked/pearl atmospheric glass body
    mask = Image.new("L", (W * S, H * S), 0)
    ImageDraw.Draw(mask).rounded_rectangle(box, radius=radius * S, fill=255)
    yy, _ = np.mgrid[0:H * S, 0:W * S].astype(np.float32)
    t = np.clip((yy - box[1]) / max(1.0, float(box[3] - box[1])), 0.0, 1.0)
    c_arr = np.zeros((H * S, W * S, 4), dtype=np.float32)
    c_arr[..., 0] = bg_rgba[0] + (1.0 - t) * 10.0
    c_arr[..., 1] = bg_rgba[1] + (1.0 - t) * 12.0
    c_arr[..., 2] = bg_rgba[2] + (1.0 - t) * 16.0
    c_arr[..., 3] = bg_rgba[3]
    m_arr = np.asarray(mask, dtype=np.float32) / 255.0
    c_arr[..., 3] *= m_arr
    card = Image.fromarray(np.clip(c_arr, 0, 255).astype(np.uint8), "RGBA")
    img.alpha_composite(card)

    # Whisper-thin 1px luxury glass rim + delicate top light catch (NO harsh neon border!)
    dr = ImageDraw.Draw(img)
    dr.rounded_rectangle(box, radius=radius * S, outline=border_rgba, width=2)
    dr.line([(box[0] + radius * S, box[1] + 1), (box[2] - radius * S, box[1] + 1)], fill=top_hi_rgba, width=2)
    return img.resize((W, H), Image.LANCZOS)


def make_glass_overlays():
    # Ultra-clean Atmospheric Frosted Glass Navigation Capsule (zero harsh box / zero blue stick!)
    save_rgba(make_glass_card(
        428, 78, 22,
        bg_rgba=(8, 14, 26, 152),
        border_rgba=(215, 232, 255, 48),
        top_hi_rgba=(255, 255, 255, 95),
    ), os.path.join(OUT, "NavCardBg_Night.png"))

    save_rgba(make_glass_card(
        428, 78, 22,
        bg_rgba=(248, 251, 255, 186),
        border_rgba=(160, 184, 214, 72),
        top_hi_rgba=(255, 255, 255, 210),
    ), os.path.join(OUT, "NavCardBg_Day.png"))

    save_rgba(make_glass_card(
        428, 78, 22,
        bg_rgba=(16, 10, 32, 156),
        border_rgba=(218, 195, 255, 52),
        top_hi_rgba=(245, 232, 255, 98),
    ), os.path.join(OUT, "NavCardBg_Purple.png"))

    # Top-Right Traffic-Light / Speed-Limit Capsule Pills (subtle smoked glass)
    save_rgba(make_glass_card(
        336, 38, 16,
        bg_rgba=(8, 14, 26, 150),
        border_rgba=(215, 232, 255, 42),
        top_hi_rgba=(255, 255, 255, 80),
    ), os.path.join(OUT, "PillBg_Night.png"))

    save_rgba(make_glass_card(
        336, 38, 16,
        bg_rgba=(248, 251, 255, 186),
        border_rgba=(160, 184, 214, 68),
        top_hi_rgba=(255, 255, 255, 200),
    ), os.path.join(OUT, "PillBg_Day.png"))

    save_rgba(make_glass_card(
        336, 38, 16,
        bg_rgba=(16, 10, 32, 156),
        border_rgba=(218, 195, 255, 48),
        top_hi_rgba=(245, 232, 255, 85),
    ), os.path.join(OUT, "PillBg_Purple.png"))

    # Center PiP Map Cinema Edge-Feathered Vignette (500x340 around 480x320 stream @ 392,96)
    # Ultra-wide 44px seamless dissolve on all 4 sides, ZERO hard border box!
    for tag, frame_rgb in (
        ("Night", (5, 10, 20)),
        ("Day",   (232, 240, 248)),
    ):
        W, H = 500, 340
        outer = Image.new("RGBA", (W, H), (frame_rgb[0], frame_rgb[1], frame_rgb[2], 255))
        hole = Image.new("L", (W, H), 255)
        ImageDraw.Draw(hole).rounded_rectangle([12, 12, W - 13, H - 13], radius=28, fill=0)
        hole_soft = Image.new("L", (W, H), 255)
        ImageDraw.Draw(hole_soft).rounded_rectangle([42, 36, W - 43, H - 37], radius=24, fill=0)
        hole_soft = hole_soft.filter(ImageFilter.GaussianBlur(18.0))
        a_out = np.asarray(hole, dtype=np.float32)
        a_soft = np.asarray(hole_soft, dtype=np.float32) * 0.92
        alpha = np.clip(np.maximum(a_out, a_soft), 0, 255).astype(np.float32)
        yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
        edge_d = np.minimum(np.minimum(xx, W - 1 - xx), np.minimum(yy, H - 1 - yy))
        edge_fade = np.clip(edge_d / 16.0, 0.0, 1.0)
        edge_fade = edge_fade * edge_fade * (3.0 - 2.0 * edge_fade)
        outer.putalpha(Image.fromarray(np.clip(alpha * edge_fade, 0, 255).astype(np.uint8), "L"))
        save_rgba(outer, os.path.join(OUT, f"MapMask_{tag}.png"))

    # Sleek Rounded Corner Mask + 1px Specular Edge for Live 96x96 Album Cover Art
    for tag, corner_rgb, rim_rgba in (
        ("Night", (8, 14, 26), (225, 240, 255, 90)),
        ("Day",   (240, 246, 254), (150, 178, 210, 110)),
    ):
        W, H = 96, 96
        bezel = Image.new("RGBA", (W, H), (corner_rgb[0], corner_rgb[1], corner_rgb[2], 220))
        hole = Image.new("L", (W, H), 255)
        ImageDraw.Draw(hole).rounded_rectangle([2, 2, W - 3, H - 3], radius=18, fill=0)
        bezel.putalpha(hole)
        rim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        ImageDraw.Draw(rim).rounded_rectangle([2, 2, W - 3, H - 3], radius=18, outline=rim_rgba, width=1)
        bezel.alpha_composite(rim)
        save_rgba(bezel, os.path.join(OUT, f"AlbumFrame_{tag}.png"))

    # Default Subtle Glass Music Cover Art (96x96) when track has no artwork yet
    W, H = 96, 96
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    t = (xx + yy) / float(W + H)
    alb = np.zeros((H, W, 4), dtype=np.float32)
    alb[..., 0] = 22 + t * 38
    alb[..., 1] = 38 + t * 64
    alb[..., 2] = 74 + t * 86
    alb[..., 3] = 245
    alb_im = Image.fromarray(np.clip(alb, 0, 255).astype(np.uint8), "RGBA")
    adr = ImageDraw.Draw(alb_im)
    adr.ellipse([18, 18, 78, 78], fill=(12, 18, 32, 210), outline=(180, 220, 255, 130), width=2)
    adr.ellipse([38, 38, 58, 58], fill=(78, 170, 255, 220), outline=(245, 250, 255, 200), width=2)
    adr.ellipse([45, 45, 51, 51], fill=(12, 18, 32, 255))
    mask = Image.new("L", (W, H), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, W - 1, H - 1], radius=18, fill=255)
    alb_im.putalpha(mask)
    save_rgba(alb_im, os.path.join(OUT, "AlbumDefault.png"))


# ---------------------------------------------------------- Clean Floating Vector Nav Icons (v3.2)
def make_nav_icons():
    d = os.path.join(OUT, "nav_icons")
    os.makedirs(d, exist_ok=True)
    S = 4
    W = H = 64
    fg = (255, 255, 255, 255)
    accent = (74, 206, 255, 255)

    def new():
        # Clean translucent circular/squircle glass badge (no heavy flat blue sticker box!)
        im = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
        dr = ImageDraw.Draw(im)
        dr.rounded_rectangle([4 * S, 4 * S, (W - 4) * S, (H - 4) * S],
                             radius=18 * S, fill=(38, 128, 255, 195), outline=(210, 236, 255, 110), width=2 * S)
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
