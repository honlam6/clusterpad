#!/usr/bin/env python3
"""Generate the custom visual assets used by the offline firmware build and ClusterPad.

Outputs (under custom_assets/):
  Bg_1.png / Bg_2.png          1280x480 night/day wallpapers
  CustomBg1.png/CustomBg2.png  extra night/purple wallpapers
  drive_modes/                 16 DriveModeBg_* icons (158x39 EV, 67x25 HPEV)
  nomcar/                      30 recoloured NomCar* layer PNGs (same names + sizes)
  nav_icons/                   7 NavTurn_* 56x56 turn icons
"""
import io
import math
import os

import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter

import repack

HERE = os.path.dirname(os.path.abspath(__file__))
# Generated placeholder assets go to a separate folder; production high-res
# assets live in firmware/custom_assets and must never be overwritten by this script.
OUT = os.path.join(HERE, "custom_assets_generated")
FONT_CJK = os.path.join(HERE, "font_default.ttf")


# ---------------------------------------------------------------- wallpapers
def _grad(size, top, mid, bot):
    w, h = size
    t = np.linspace(0.0, 1.0, h)[:, None, None]
    top = np.array(top, dtype=np.float32)
    mid = np.array(mid, dtype=np.float32)
    bot = np.array(bot, dtype=np.float32)
    up = top + (mid - top) * (t / 0.55).clip(0, 1)
    dn = mid + (bot - mid) * ((t - 0.55) / 0.45).clip(0, 1)
    arr = np.where(t < 0.55, up, dn)
    return np.broadcast_to(arr, (h, w, 3)).astype(np.float32).copy()


def _add_glow(img, cx, cy, radius, color, strength):
    h, w, _ = img.shape
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    d2 = ((xx - cx) ** 2 + (yy - cy) ** 2) / (radius * radius)
    a = (np.exp(-d2 * 2.2) * strength)[..., None]
    c = np.array(color, dtype=np.float32)
    return img * (1 - a) + c * a


def _vignette(img, strength=0.25):
    h, w, _ = img.shape
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    nx = (xx / w - 0.5) * 2
    ny = (yy / h - 0.5) * 2
    v = (1.0 - strength * np.clip((nx * nx * 0.75 + ny * ny * 0.55), 0, 1))[..., None]
    return img * v


def make_wallpapers():
    w, h = 1280, 480
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)

    # --- day: cool pearl with soft blue glow, keeps dark UI text readable
    day = _grad((w, h), (246, 250, 255), (225, 238, 255), (200, 220, 245))
    day = _add_glow(day, 260, 120, 420, (255, 255, 255), 0.85)
    day = _add_glow(day, 1080, 360, 460, (176, 214, 255), 0.55)
    day = _add_glow(day, 680, 420, 380, (255, 244, 228), 0.30)
    # subtle diagonal light bands
    band = (np.sin((xx * 0.55 + yy * 1.35) / 70.0) * 0.5 + 0.5)
    day += ((band - 0.5) * 5.0)[..., None]
    # faint diamond lattice
    lat = ((np.abs((xx + yy) % 160 - 80) < 1.2) | (np.abs((xx - yy) % 160 - 80) < 1.2)).astype(np.float32)
    day -= (lat * 4.0)[..., None]
    day = _vignette(np.clip(day, 0, 255), 0.08)
    # bottom soft shading for bottom bar legibility
    bottom = np.clip((yy - 400) / 80.0, 0, 1)[..., None]
    day = day * (1 - 0.12 * bottom)
    Image.fromarray(np.clip(day, 0, 255).astype(np.uint8), "RGB").convert("RGBA").save(os.path.join(OUT, "Bg_2.png"))

    # --- night: deep navy with cyan/indigo glows and faint geometric lattice
    night = _grad((w, h), (5, 10, 19), (12, 24, 43), (8, 15, 27))
    night = _add_glow(night, 640, 250, 430, (28, 68, 122), 0.55)
    night = _add_glow(night, 170, 150, 360, (22, 92, 134), 0.35)
    night = _add_glow(night, 1120, 110, 340, (64, 44, 122), 0.30)
    night = _add_glow(night, 1010, 400, 320, (16, 60, 86), 0.28)
    lat2 = ((np.abs((xx + yy) % 180 - 90) < 1.0) | (np.abs((xx - yy) % 180 - 90) < 1.0)).astype(np.float32)
    night += (lat2 * 6.0)[..., None]
    # soft horizontal beam lines
    beam = np.exp(-((yy - 240) / 120.0) ** 2)
    night += (beam * 6.0)[..., None]
    night = _vignette(np.clip(night, 0, 255), 0.35)
    bottom = np.clip((yy - 390) / 90.0, 0, 1)[..., None]
    night = night * (1 - 0.42 * bottom)
    Image.fromarray(np.clip(night, 0, 255).astype(np.uint8), "RGB").convert("RGBA").save(os.path.join(OUT, "Bg_1.png"))

    # --- extra: purple night
    purple = _grad((w, h), (10, 6, 23), (31, 17, 58), (13, 8, 28))
    purple = _add_glow(purple, 260, 180, 420, (126, 48, 168), 0.42)
    purple = _add_glow(purple, 980, 300, 430, (38, 110, 168), 0.35)
    purple = _add_glow(purple, 620, 90, 300, (196, 80, 160), 0.25)
    purple += (lat2 * 5.0)[..., None]
    purple = _vignette(np.clip(purple, 0, 255), 0.35)
    bottom = np.clip((yy - 390) / 90.0, 0, 1)[..., None]
    purple = purple * (1 - 0.42 * bottom)
    Image.fromarray(np.clip(purple, 0, 255).astype(np.uint8), "RGB").convert("RGBA").save(os.path.join(OUT, "CustomBg2.png"))

    # CustomBg1 mirrors the night wallpaper
    Image.open(os.path.join(OUT, "Bg_1.png")).save(os.path.join(OUT, "CustomBg1.png"))


# ------------------------------------------------------------ drive mode icons
def _draw_leaf(d, cx, cy, r, color):
    # pointed leaf with a curved spine from stem (bottom-left) to tip (top-right)
    import numpy as _np
    x0, y0 = cx - r * 0.78, cy + r * 0.62
    x1, y1 = cx + r * 0.78, cy - r * 0.66
    dx, dy = x1 - x0, y1 - y0
    L = math.hypot(dx, dy)
    ux, uy = dx / L, dy / L
    px, py = -uy, ux
    ts = _np.linspace(0.0, 1.0, 28)
    upper, lower = [], []
    for t in ts:
        w = (math.sin(math.pi * t) ** 0.78) * r * 0.40
        bx = x0 + dx * t
        by = y0 + dy * t
        # slight bend of the spine
        bend = math.sin(math.pi * t) * r * 0.10
        bx += px * bend; by += py * bend
        upper.append((bx + px * w, by + py * w))
        lower.append((bx - px * w, by - py * w))
    pts = upper + lower[::-1]
    d.polygon(pts, fill=color)
    # stem
    d.line([(x0 - ux * r * 0.18, y0 - uy * r * 0.18), (x0 + ux * r * 0.10, y0 + uy * r * 0.10)],
           fill=color, width=max(2, int(r * 0.16)))
    # midrib
    d.line([(x0 + ux * r * 0.15, y0 + uy * r * 0.15), (x0 + dx * 0.82 + px * r * 0.07, y0 + dy * 0.82 + py * r * 0.07)],
           fill=(255, 255, 255, 120), width=max(1, int(r * 0.07)))


def _draw_flag(d, cx, cy, r, color):
    # pole
    d.line([(cx - r * 0.62, cy + r * 0.72), (cx - r * 0.62, cy - r * 0.78)], fill=color, width=max(2, int(r * 0.18)))
    # waving flag
    x0, y0 = cx - r * 0.52, cy - r * 0.72
    fw, fh = r * 1.36, r * 0.92
    for j in range(7):
        for i in range(10):
            if (i + j) % 2 == 0:
                x = x0 + fw * i / 10.0
                y = y0 + fh * j / 7.0 + math.sin((i / 10.0) * math.pi * 1.6) * r * 0.12
                d.rectangle([x, y, x + fw / 10.0 - 0.5, y + fh / 7.0 - 0.5], fill=(255, 255, 255, 245))
            else:
                x = x0 + fw * i / 10.0
                y = y0 + fh * j / 7.0 + math.sin((i / 10.0) * math.pi * 1.6) * r * 0.12
                d.rectangle([x, y, x + fw / 10.0 - 0.5, y + fh / 7.0 - 0.5], fill=color)
    # redraw pole on top
    d.line([(cx - r * 0.62, cy + r * 0.72), (cx - r * 0.62, cy - r * 0.78)], fill=color, width=max(2, int(r * 0.18)))


def _draw_car(d, cx, cy, r, color):
    # body
    d.rounded_rectangle([cx - r * 0.82, cy - r * 0.10, cx + r * 0.82, cy + r * 0.52], radius=r * 0.22, fill=color)
    # roof
    d.polygon([(cx - r * 0.56, cy - r * 0.10), (cx - r * 0.34, cy - r * 0.62),
               (cx + r * 0.34, cy - r * 0.62), (cx + r * 0.56, cy - r * 0.10)], fill=color)
    # windshield cutout
    d.polygon([(cx - r * 0.38, cy - r * 0.16), (cx - r * 0.25, cy - r * 0.48),
               (cx + r * 0.25, cy - r * 0.48), (cx + r * 0.38, cy - r * 0.16)], fill=(0, 0, 0, 0))
    # wheels
    d.ellipse([cx - r * 0.72, cy + r * 0.34, cx - r * 0.38, cy + r * 0.68], fill=color)
    d.ellipse([cx + r * 0.38, cy + r * 0.34, cx + r * 0.72, cy + r * 0.68], fill=color)
    # headlights
    d.ellipse([cx - r * 0.68, cy + r * 0.02, cx - r * 0.44, cy + r * 0.22], fill=(255, 255, 255, 210))
    d.ellipse([cx + r * 0.44, cy + r * 0.02, cx + r * 0.68, cy + r * 0.22], fill=(255, 255, 255, 210))


def make_drive_modes():
    d = os.path.join(OUT, "drive_modes")
    os.makedirs(d, exist_ok=True)
    specs = [
        ("ECO", "eco", "经济模式", "经济", (47, 191, 113)),
        ("ECO1", "eco", "经济模式+", "经济+", (47, 191, 113)),
        ("Std", "car", "标准模式", "标准", (45, 155, 255)),
        ("Spt", "flag", "运动模式", "运动", (240, 72, 72)),
    ]
    # variant 1 = light text for night wallpaper, variant 2 = dark text for day wallpaper
    for variant, text_color in (("1", (218, 226, 230)), ("2", (8, 13, 17))):
        for kind in ("EV", "HPEV"):
            W, H = (158, 39) if kind == "EV" else (67, 25)
            S = 4
            for key, icon, ev_text, hpev_text, icolor in specs:
                text = ev_text if kind == "EV" else hpev_text
                img = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
                dr = ImageDraw.Draw(img)
                if kind == "EV":
                    r = 11 * S
                    cx, cy = 15 * S, (H / 2) * S
                    if icon == "eco":
                        _draw_leaf(dr, cx, cy, r, icolor + (255,))
                        if key == "ECO1":
                            dr.ellipse([cx + 4 * S, cy - r - 2 * S, cx + 13 * S, cy - r + 7 * S], outline=icolor + (255,), width=2 * S)
                            dr.line([(cx + 8.5 * S, cy - r + 0.5 * S), (cx + 8.5 * S, cy - r + 4.5 * S)], fill=icolor + (255,), width=max(1, S))
                            dr.line([(cx + 6.5 * S, cy - r + 2.5 * S), (cx + 10.5 * S, cy - r + 2.5 * S)], fill=icolor + (255,), width=max(1, S))
                    elif icon == "car":
                        _draw_car(dr, cx, cy, r * 1.05, icolor + (255,))
                    else:
                        _draw_flag(dr, cx, cy, r * 1.05, icolor + (255,))
                    max_w = (W - 34) * S
                    size = 25
                    while size > 12:
                        f = ImageFont.truetype(FONT_CJK, size * S)
                        if dr.textlength(text, font=f) <= max_w:
                            break
                        size -= 1
                    dr.text((34 * S, (H / 2 + 0.5) * S), text, font=f, fill=text_color + (255,), anchor="lm")
                else:
                    r = 7.5 * S
                    cx, cy = 10 * S, (H / 2 + 0.2) * S
                    if icon == "eco":
                        _draw_leaf(dr, cx, cy, r, icolor + (255,))
                        if key == "ECO1":
                            dr.line([(cx + 2.2 * S, cy - r - 1.5 * S), (cx + 5.2 * S, cy - r - 1.5 * S)], fill=icolor + (255,), width=int(1.2 * S))
                            dr.line([(cx + 3.7 * S, cy - r - 3 * S), (cx + 3.7 * S, cy - r)], fill=icolor + (255,), width=int(1.2 * S))
                    elif icon == "car":
                        _draw_car(dr, cx, cy, r * 1.05, icolor + (255,))
                    else:
                        _draw_flag(dr, cx, cy, r * 1.05, icolor + (255,))
                    max_w = (W - 21) * S
                    size = 15
                    while size > 8:
                        f = ImageFont.truetype(FONT_CJK, size * S)
                        if dr.textlength(text, font=f) <= max_w:
                            break
                        size -= 1
                    dr.text((21 * S, (H / 2 + 0.3) * S), text, font=f, fill=text_color + (255,), anchor="lm")
                out = img.resize((W, H), Image.LANCZOS)
                fn = "DriveModeBg_%s_%s%s.png" % (key, kind, variant)
                out.save(os.path.join(d, fn))


# ---------------------------------------------------------------- nav icons
def make_nav_icons():
    d = os.path.join(OUT, "nav_icons")
    os.makedirs(d, exist_ok=True)
    S = 4
    W = H = 56
    fg = (234, 242, 255, 255)
    accent = (96, 178, 255, 255)

    def new():
        return Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))

    def line(dr, pts, color=fg, width=7):
        dr.line([(x * S, y * S) for x, y in pts], fill=color, width=width * S, joint="curve")
        # round caps
        for x, y in (pts[0], pts[-1]):
            r = width * S / 2
            dr.ellipse([x * S - r, y * S - r, x * S + r, y * S + r], fill=color)

    def arrow(dr, tip, tail, head=11):
        line(dr, [tail, tip])
        tx, ty = tip
        dx, dy = tail[0] - tx, tail[1] - ty
        L = math.hypot(dx, dy) or 1
        ux, uy = dx / L, dy / L
        px, py = -uy, ux
        for sign in (1, -1):
            hx = tx + (ux * head * 0.9 + px * sign * head * 0.62)
            hy = ty + (uy * head * 0.9 + py * sign * head * 0.62)
            line(dr, [tip, (hx, hy)], width=6)

    def save(img, name):
        out = img.resize((W, H), Image.LANCZOS)
        # soft glow layer
        glow = out.filter(ImageFilter.GaussianBlur(2.2))
        glow.putalpha(glow.getchannel("A").point(lambda a: int(a * 0.35)))
        comp = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        comp.alpha_composite(glow); comp.alpha_composite(out)
        comp.save(os.path.join(d, name + ".png"))

    img = new(); dr = ImageDraw.Draw(img)
    arrow(dr, (18, 28), (42, 28), 12)
    save(img, "NavTurn_Left")

    img = new(); dr = ImageDraw.Draw(img)
    arrow(dr, (38, 28), (14, 28), 12)
    save(img, "NavTurn_Right")

    img = new(); dr = ImageDraw.Draw(img)
    arrow(dr, (28, 14), (28, 44), 12)
    save(img, "NavTurn_Straight")

    img = new(); dr = ImageDraw.Draw(img)
    line(dr, [(37, 46), (30, 30), (20, 20)])
    arrow(dr, (16, 16), (24, 24), 10)
    save(img, "NavTurn_SlightLeft")

    img = new(); dr = ImageDraw.Draw(img)
    line(dr, [(19, 46), (26, 30), (36, 20)])
    arrow(dr, (40, 16), (32, 24), 10)
    save(img, "NavTurn_SlightRight")

    img = new(); dr = ImageDraw.Draw(img)
    line(dr, [(40, 47), (40, 26), (28, 14), (16, 26), (16, 34)])
    arrow(dr, (16, 36), (16, 30), 9)
    save(img, "NavTurn_Uturn")

    img = new(); dr = ImageDraw.Draw(img)
    dr.ellipse([14 * S, 8 * S, 42 * S, 36 * S], outline=fg, width=5 * S)
    dr.ellipse([23 * S, 17 * S, 33 * S, 27 * S], fill=accent)
    line(dr, [(28, 36), (28, 48)], color=fg, width=5)
    save(img, "NavTurn_Arrive")


# ---------------------------------------------------------------- NomCar recolor
def _rgb_to_hsv(arr):
    r, g, b = arr[..., 0], arr[..., 1], arr[..., 2]
    mx = arr.max(axis=-1); mn = arr.min(axis=-1)
    df = mx - mn
    h = np.zeros_like(mx)
    mask = df > 1e-6
    rm = mask & (mx == r)
    gm = mask & (mx == g) & ~rm
    bm = mask & (mx == b) & ~rm & ~gm
    h[rm] = ((g[rm] - b[rm]) / df[rm]) % 6
    h[gm] = (b[gm] - r[gm]) / df[gm] + 2
    h[bm] = (r[bm] - g[bm]) / df[bm] + 4
    h /= 6.0
    s = np.where(mx > 1e-6, df / np.maximum(mx, 1e-6), 0)
    return h, s, mx


def _hsv_to_rgb(h, s, v):
    i = np.floor(h * 6.0).astype(np.int32)
    f = h * 6.0 - i
    p = v * (1 - s); q = v * (1 - f * s); t = v * (1 - (1 - f) * s)
    i = i % 6
    r = np.choose(i, [v, q, p, p, t, v])
    g = np.choose(i, [t, v, v, q, p, p])
    b = np.choose(i, [p, p, t, v, v, q])
    return np.stack([r, g, b], axis=-1)


def _recolor_car(data, target_hue=0.075):
    rgba = np.asarray(Image.open(io.BytesIO(data)).convert("RGBA"), dtype=np.float32)
    rgb = rgba[..., :3] / 255.0
    alpha = rgba[..., 3:4]
    h, s, v = _rgb_to_hsv(rgb)
    # original body is light blue: hue around 0.55-0.62, moderate saturation
    # keep highlights and gray interior: require some saturation
    w = np.clip((s - 0.14) / 0.18, 0, 1) * np.clip((0.78 - np.abs(h - 0.58)) / 0.16, 0, 1)
    nh = h + (target_hue - h) * w
    ns = np.clip(s * (1.0 + 0.10 * w), 0, 1)
    nv = np.clip(v * (1.0 + 0.03 * w), 0, 1)
    out = _hsv_to_rgb(nh, ns, nv) * 255.0
    res = np.concatenate([out, alpha], axis=-1)
    return Image.fromarray(np.clip(res, 0, 255).astype(np.uint8), "RGBA")


def make_nomcar():
    d = os.path.join(OUT, "nomcar")
    os.makedirs(d, exist_ok=True)
    fw = repack.Firmware(open(os.path.join(HERE, "update.bin"), "rb").read())
    count = 0
    for name, off, size in fw.assets:
        if "/images/xx/NomCar" not in name:
            continue
        data = fw.get_asset(name)
        base = name.split("/")[-1]
        body_parts = ("NomCar.png", "NomCarDoor", "NomCarPosition")
        if base.startswith(body_parts):
            im = _recolor_car(data)
        else:
            im = Image.open(io.BytesIO(data)).convert("RGBA")
        im.save(os.path.join(d, base))
        count += 1
    print("nomcar generated", count)



# ---------------------------------------------------------------- ui square icons
def make_ui_icons():
    d = os.path.join(OUT, "ui_icons")
    os.makedirs(d, exist_ok=True)
    S = 4
    W = 64
    for nm, kind, color in (("eco", "eco", (47, 191, 113)), ("std", "car", (45, 155, 255)), ("spt", "flag", (240, 72, 72))):
        img = Image.new("RGBA", (W * S, W * S), (0, 0, 0, 0))
        dr = ImageDraw.Draw(img)
        if kind == "eco":
            _draw_leaf(dr, 32 * S, 32 * S, 24 * S, color + (255,))
        elif kind == "car":
            _draw_car(dr, 32 * S, 33 * S, 22 * S, color + (255,))
        else:
            _draw_flag(dr, 32 * S, 31 * S, 22 * S, color + (255,))
        img.resize((W, W), Image.LANCZOS).save(os.path.join(d, "icon_" + nm + ".png"))

def main():
    os.makedirs(OUT, exist_ok=True)
    make_wallpapers()
    make_drive_modes()
    make_nav_icons()
    make_ui_icons()
    make_nomcar()
    print("custom assets in", OUT)


if __name__ == "__main__":
    main()
