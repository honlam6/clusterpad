#!/usr/bin/env python3
"""Render photorealistic 1280x480 ClusterPad v3.1 previews over the user's original
high-res wallpapers featuring LIVE ALBUM COVER ART + Song/Artist + Feathered Map Fusion."""
import io
import os
import sys
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import repack

FONT_CJK = os.path.join(HERE, "custom_assets", "font_default.ttf")
if not os.path.exists(FONT_CJK):
    FONT_CJK = os.path.join(HERE, "font_default.ttf")
FONT_NUM = os.path.join(HERE, "font_Montserrat_Semi_Bold.ttf")

PRESETS = {
    "sky_balanced": {  # ① Default: zero blocking of left tire pressure/power + live album cover!
        "custom_date":        (136, 16, 260, 28, 19, "left"),
        "custom_nav_card":    (426, 94, 428, 74, 0, "left"),
        "custom_nav_bg":      (0, 0, 428, 74, 0, "left"),
        "custom_nav_icon":    (20, 13, 48, 48, 0, "left"),
        "custom_nav_turn":    (80, 10, 114, 34, 27, "left"),
        "custom_nav_road":    (198, 12, 214, 30, 20, "left"),
        "custom_nav_remain":  (80, 46, 208, 22, 15, "left"),
        "custom_nav_eta":     (292, 46, 120, 22, 15, "right"),
        "custom_lyric_box":   (380, 174, 520, 144, 0, "center"),
        "custom_album_art":   (136, 2, 46, 46, 0, "left"),
        "custom_album_frame": (136, 2, 46, 46, 0, "left"),
        "custom_song_title":  (192, 4, 240, 24, 17, "left"),
        "custom_song_artist": (192, 28, 240, 18, 13, "left"),
        "custom_lyric_1":     (10, 54, 500, 22, 15, "center"),
        "custom_lyric_2":     (4, 78, 512, 36, 25, "center"),
        "custom_lyric_3":     (10, 116, 500, 22, 15, "center"),
    },
    "fusion_pro": {    # ⑤ Reference-inspired All-in-One: Left Album+Lyrics + Center Feathered Map + Floating Nav HUD + Right Speed!
        "custom_date":        (136, 16, 260, 28, 19, "left"),
        "custom_nav_card":    (398, 102, 266, 66, 0, "left"),
        "custom_nav_bg":      (0, 0, 266, 66, 0, "left"),
        "custom_nav_icon":    (12, 11, 44, 44, 0, "left"),
        "custom_nav_turn":    (64, 8, 94, 28, 23, "left"),
        "custom_nav_road":    (158, 10, 98, 24, 15, "left"),
        "custom_nav_remain":  (64, 40, 124, 18, 12, "left"),
        "custom_nav_eta":     (188, 40, 68, 18, 12, "right"),
        "custom_lyric_box":   (28, 126, 344, 198, 0, "left"),
        "custom_album_art":   (8, 6, 76, 76, 0, "left"),
        "custom_album_frame": (8, 6, 76, 76, 0, "left"),
        "custom_song_title":  (98, 14, 238, 30, 21, "left"),
        "custom_song_artist": (98, 48, 238, 22, 15, "left"),
        "custom_lyric_1":     (8, 96, 328, 24, 15, "left"),
        "custom_lyric_2":     (8, 126, 328, 34, 22, "left"),
        "custom_lyric_3":     (8, 166, 328, 24, 15, "left"),
    },
}


def make_sample_album_art():
    # Crisp 96x96 stylized vinyl sunset artwork simulating real QQ Music / Apple Music cover
    im = Image.new("RGBA", (96, 96), (22, 34, 62, 255))
    dr = ImageDraw.Draw(im)
    for y in range(96):
        t = y / 95.0
        r = int(28 + t * 180)
        g = int(42 + (1 - abs(t - 0.55) * 1.8) * 105)
        b = int(118 + (1 - t) * 95)
        dr.line([(0, y), (95, y)], fill=(max(0, min(255, r)), max(0, min(255, g)), max(0, min(255, b)), 255))
    dr.ellipse([26, 22, 70, 66], fill=(255, 226, 158, 235))
    dr.polygon([(0, 95), (28, 56), (56, 82), (76, 52), (95, 95)], fill=(18, 24, 48, 240))
    return im


def render_scenario(fw, name_out, theme="night", preset="sky_balanced", show_nav=True, show_lyric=True, show_pip=False):
    amap = {a[0].split("/")[-1]: a[0] for a in fw.assets}
    canvas = Image.new("RGBA", (1280, 480), (0, 0, 0, 255))

    def get_img(n):
        key = n if n.endswith(".png") else n + ".png"
        if key not in amap:
            return None
        return Image.open(io.BytesIO(fw.get_asset(amap[key]))).convert("RGBA")

    if theme == "day":
        bg_name, adorn_suf, nav_bg, pill_bg, mask_img, alb_frame = "Bg_2", "2", "NavCardBg_Day", "PillBg_Day", "MapMask_Day", "AlbumFrame_Day"
        c_date, c_turn, c_road, c_rem, c_eta = "#253A52", "#0B1522", "#1F2F45", "#4D627D", "#5E7490"
        c_lyr_cur, c_lyr_oth = "#0B1626", "#4E637A"
        c_main, c_sub = "#0B1522", "#3A4F68"
    else:
        bg_name, adorn_suf, nav_bg, pill_bg, mask_img, alb_frame = "Bg_1", "1", "NavCardBg_Night", "PillBg_Night", "MapMask_Night", "AlbumFrame_Night"
        c_date, c_turn, c_road, c_rem, c_eta = "#C5D8EE", "#F4F8FF", "#D8E7FA", "#A7BEDA", "#87A4C4"
        c_lyr_cur, c_lyr_oth = "#FFFFFF", "#8CA5C4"
        c_main, c_sub = "#EFF6FF", "#9BB1CC"

    def hexcol(s):
        s = s.lstrip("#")
        return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), 255)

    def blit(img_name, x, y, w=None, h=None):
        im = get_img(img_name)
        if not im:
            return
        if w and h and im.size != (w, h):
            im = im.resize((w, h), Image.LANCZOS)
        canvas.alpha_composite(im, (x, y))

    blit(bg_name, 0, 0, 1280, 480)
    blit(f"BgDrivingAdorn_L{adorn_suf}", 56, 26, 388, 454)
    blit(f"BgDrivingAdorn_R{adorn_suf}", 836, 26, 388, 454)
    blit(f"BgDrivingAdorn_B{adorn_suf}", 0, 400, 1280, 76)
    if not show_pip:
        blit(f"DrivingBg_Lane{adorn_suf}", 436 + 24, 114 + 86, 360, 277)
        blit("NomCar", 436 + 150, 114 + 216, 109, 108)

    dr = ImageDraw.Draw(canvas)
    dr.text((54, 14), "09:42", font=ImageFont.truetype(FONT_NUM, 26), fill=hexcol(c_main))
    f_gear = ImageFont.truetype(FONT_NUM, 24)
    for i, g in enumerate(("P", "R", "N", "D")):
        gc = (76, 186, 255, 255) if (g == "D" and theme != "day") else ((28, 104, 224, 255) if g == "D" else hexcol(c_sub))
        dr.text((572 + i * 44, 58), g, font=f_gear, fill=gc)
    dr.text((1030, 248), "68", font=ImageFont.truetype(FONT_NUM, 134), fill=hexcol(c_main), anchor="mm")
    dr.text((1030, 344), "km/h", font=ImageFont.truetype(FONT_NUM, 24), fill=hexcol(c_sub), anchor="mm")

    f_l = ImageFont.truetype(FONT_CJK, 18)
    if preset != "fusion_pro":
        dr.text((58, 148), "胎压监测", font=ImageFont.truetype(FONT_CJK, 20), fill=hexcol(c_main))
        dr.text((58, 186), "左前 240 kPa    右前 240 kPa", font=f_l, fill=hexcol(c_sub))
        dr.text((58, 220), "左后 245 kPa    右后 245 kPa", font=f_l, fill=hexcol(c_sub))
        dr.text((58, 268), "电耗 12.4 kWh/100km", font=f_l, fill=hexcol(c_sub))
    dr.text((58, 336), "小计里程  42.6 km", font=f_l, fill=hexcol(c_main))
    dr.text((58, 368), "总计里程  12,480 km", font=f_l, fill=hexcol(c_main))

    dr.text((53, 441), "78 %", font=ImageFont.truetype(FONT_NUM, 24), fill=hexcol(c_main))
    dr.rounded_rectangle([136, 447, 232, 461], radius=5, outline=hexcol(c_sub), width=2)
    dr.rounded_rectangle([139, 450, 212, 458], radius=3, fill=(52, 216, 140, 255))
    dr.text((254, 441), "412 km", font=ImageFont.truetype(FONT_NUM, 24), fill=hexcol(c_main))
    blit(f"DriveModeBg_Std_EV{adorn_suf}", 1048, 434, 158, 39)

    blit(pill_bg, 904, 84, 336, 38)
    dr.text((916, 103), "● 绿灯 18s", font=ImageFont.truetype(FONT_CJK, 18),
            fill=hexcol("#3CE69A" if theme != "day" else "#0E9F6E"), anchor="lm")
    dr.text((1226, 103), "限速 80", font=ImageFont.truetype(FONT_CJK, 18),
            fill=hexcol("#7CC8FF" if theme != "day" else "#1D68D8"), anchor="rm")

    P = PRESETS[preset]

    def draw_lbl(nm, ox, oy, txt, col):
        x, y, w, h, fs, al = P[nm]
        if w <= 0 or h <= 0:
            return
        ax, ay = x + ox, y + oy
        f = ImageFont.truetype(FONT_CJK, fs)
        cy = ay + h / 2.0
        if al == "center":
            dr.text((ax + w / 2.0, cy), txt, font=f, fill=hexcol(col), anchor="mm")
        elif al == "right":
            dr.text((ax + w, cy), txt, font=f, fill=hexcol(col), anchor="rm")
        else:
            dr.text((ax, cy), txt, font=f, fill=hexcol(col), anchor="lm")

    draw_lbl("custom_date", 0, 0, "·  12月25日 周五", c_date)

    # Render seamless feathered 3D map FIRST so nav HUD can float cleanly over its corner!
    if show_pip:
        pip_map = Image.new("RGBA", (480, 320), (14, 22, 38, 255) if theme != "day" else (234, 240, 246, 255))
        mdr = ImageDraw.Draw(pip_map)
        road_c = (32, 48, 76, 255) if theme != "day" else (208, 218, 230, 255)
        for rx in (72, 176, 310, 415):
            mdr.line([(rx, 0), (rx - 26, 320)], fill=road_c, width=10)
        for ry in (68, 162, 252):
            mdr.line([(0, ry), (480, ry + 18)], fill=road_c, width=10)
        # 3D perspective blue route & car beacon
        mdr.line([(240, 320), (240, 172), (344, 172), (344, 0)], fill=(42, 148, 255, 255), width=14, joint="curve")
        mdr.line([(240, 320), (240, 172), (344, 172), (344, 0)], fill=(156, 226, 255, 255), width=5, joint="curve")
        mdr.ellipse([228, 224, 252, 248], fill=(42, 148, 255, 110))
        mdr.polygon([(240, 214), (226, 246), (240, 238), (254, 246)], fill=(255, 255, 255, 255))
        canvas.alpha_composite(pip_map, (392, 96))
        blit(mask_img, 382, 86, 500, 340)

    if show_nav:
        cx, cy, cw, ch, _, _ = P["custom_nav_card"]
        bx, by, bw, bh, _, _ = P["custom_nav_bg"]
        ix, iy, iw, ih, _, _ = P["custom_nav_icon"]
        blit(nav_bg, cx + bx, cy + by, bw, bh)
        blit("NavTurn_Right" if preset == "fusion_pro" else "NavTurn_Left", cx + ix, cy + iy, iw, ih)
        draw_lbl("custom_nav_turn", cx, cy, "250 米", c_turn)
        draw_lbl("custom_nav_road", cx, cy, "前方道路", c_road)
        draw_lbl("custom_nav_remain", cx, cy, "剩 6.8km·12分", c_rem)
        draw_lbl("custom_nav_eta", cx, cy, "10:15 到达", c_eta)

    if show_lyric:
        lx, ly, lw, lh, _, _ = P["custom_lyric_box"]
        # Optional translucent glass backdrop for left-wing music card in fusion_pro
        if preset == "fusion_pro":
            blit(nav_bg, lx - 6, ly - 6, lw + 12, lh + 12)
        ax, ay, aw, ah, _, _ = P["custom_album_art"]
        art = make_sample_album_art().resize((aw, ah), Image.LANCZOS)
        canvas.alpha_composite(art, (lx + ax, ly + ay))
        blit(alb_frame, lx + ax, ly + ay, aw, ah)
        draw_lbl("custom_song_title", lx, ly, "星晴 / Sunny Day", c_lyr_cur)
        draw_lbl("custom_song_artist", lx, ly, "歌手示例 · 专辑封面实时同步", c_lyr_oth)
        draw_lbl("custom_lyric_1", lx, ly, "手牵手 一步两步三步四步", c_lyr_oth)
        draw_lbl("custom_lyric_2", lx, ly, "望着天 看星星 一颗两颗三颗", c_lyr_cur)
        draw_lbl("custom_lyric_3", lx, ly, "连成线 背着背默默许下心愿", c_lyr_oth)

    out_path = os.path.join(HERE, name_out)
    canvas.convert("RGB").save(out_path)
    print("rendered", out_path)


def main():
    fw = repack.Firmware(open(os.path.join(HERE, "update_final.bin"), "rb").read())
    render_scenario(fw, "preview_v31_sky_album_night.png", theme="night", preset="sky_balanced", show_pip=False)
    render_scenario(fw, "preview_v31_sky_album_day.png", theme="day", preset="sky_balanced", show_pip=False)
    render_scenario(fw, "preview_v31_fusion_pro.png", theme="night", preset="fusion_pro", show_pip=True)


if __name__ == "__main__":
    main()
