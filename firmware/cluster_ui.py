#!/usr/bin/env python3
"""Head-unit side helper for the patched cluster firmware (offline reference).

Wire protocol (same framing as FOTA 10003):
    FF 5A FF A5 | u32 type=0x72 | u32 subtype | u32 len | payload[len] | FF A5 FF 5A

Subtypes
    1  payload = [id][utf8 text]      -> widget_set_text_utf8
    2  payload = [id]['0'|'1']        -> widget_set_visible_self
    3  payload = [id][#RRGGBB]        -> widget_set_style_str(widget,"text_color",color)
    4  payload = [id][image name]     -> image_base_set_image (for image widgets)

ids
    1 custom_date       2 custom_nav_turn    3 custom_nav_road   4 custom_nav_remain
    5 custom_nav_eta    6 custom_lyric_1     7 custom_lyric_2    8 custom_lyric_3
    9 custom_nav_card   10 DrivingBg
"""
import re
import socket
import struct
import time

HOST, PORT = "192.168.2.100", 10003
HEAD = bytes.fromhex("FF5AFFA5")
TAIL = bytes.fromhex("FFA5FF5A")

ID_DATE, ID_NAV_TURN, ID_NAV_ROAD, ID_NAV_REMAIN, ID_NAV_ETA = 1, 2, 3, 4, 5
ID_LYRIC1, ID_LYRIC2, ID_LYRIC3 = 6, 7, 8
ID_NAV_CARD, ID_DRIVING_BG = 9, 10


def frame(subtype, payload):
    return HEAD + struct.pack("<III", 0x72, subtype, len(payload)) + payload + TAIL


class ClusterSender:
    def __init__(self, host=HOST, port=PORT, dry_run=False):
        self.host, self.port, self.dry_run = host, port, dry_run
        self.sock = None

    def send_frame(self, data):
        if self.dry_run:
            print("TX", data.hex(" "))
            return
        if self.sock is None:
            self.sock = socket.create_connection((self.host, self.port), timeout=3)
        self.sock.sendall(data)

    # ---- primitives ----
    def set_text(self, wid, text):
        self.send_frame(frame(1, bytes([wid]) + text.encode("utf-8")))

    def set_visible(self, wid, visible):
        self.send_frame(frame(2, bytes([wid]) + (b"1" if visible else b"0")))

    def set_color(self, wid, color):
        self.send_frame(frame(3, bytes([wid]) + color.encode("ascii")))

    def set_image(self, wid, image_name):
        self.send_frame(frame(4, bytes([wid]) + image_name.encode("ascii")))

    def close(self):
        if self.sock:
            self.sock.close()
            self.sock = None


# ---------------- theme profiles ----------------
THEMES = {
    "day": {
        "bg": "Bg_2",
        "colors": {
            ID_DATE: "#6B7280",
            ID_NAV_TURN: "#080D11", ID_NAV_ROAD: "#2A2A2A",
            ID_NAV_REMAIN: "#555555", ID_NAV_ETA: "#555555",
            ID_LYRIC1: "#D97706", ID_LYRIC2: "#111827", ID_LYRIC3: "#D97706",
        },
    },
    "night": {
        "bg": "CustomBg1",
        "colors": {
            ID_DATE: "#9FB3D1",
            ID_NAV_TURN: "#080D11", ID_NAV_ROAD: "#2A2A2A",
            ID_NAV_REMAIN: "#555555", ID_NAV_ETA: "#555555",
            ID_LYRIC1: "#FFD866", ID_LYRIC2: "#FFFFFF", ID_LYRIC3: "#FFD866",
        },
    },
    "purple": {
        "bg": "CustomBg2",
        "colors": {
            ID_DATE: "#C9B3E6",
            ID_NAV_TURN: "#080D11", ID_NAV_ROAD: "#2A2A2A",
            ID_NAV_REMAIN: "#555555", ID_NAV_ETA: "#555555",
            ID_LYRIC1: "#FF9DE2", ID_LYRIC2: "#FFFFFF", ID_LYRIC3: "#FF9DE2",
        },
    },
}


def apply_theme(sender, name):
    t = THEMES[name]
    sender.set_image(ID_DRIVING_BG, t["bg"])
    for wid, col in t["colors"].items():
        sender.set_color(wid, col)


# ---------------- lyrics (3-line window, line-scrolling) ----------------
LRC_RE = re.compile(r"^\[(\d+):(\d+(?:[.:]\d+)?)\](.*)$")


def parse_lrc(text):
    """Return sorted list of (seconds, line_text)."""
    out = []
    for raw in text.splitlines():
        m = LRC_RE.match(raw.strip())
        if not m:
            continue
        mm, ss, txt = m.groups()
        sec = int(mm) * 60 + float(ss.replace(":", "."))
        if txt.strip():
            out.append((sec, txt.strip()))
    out.sort()
    return out


class LyricScroller:
    def __init__(self, sender, lines, current_color="#FFFFFF", other_color="#FFD866"):
        self.s, self.lines = sender, lines
        self.cur, self.oth = current_color, other_color
        self.last = None

    def line_at(self, t):
        idx = -1
        for i, (ts, _) in enumerate(self.lines):
            if ts <= t:
                idx = i
            else:
                break
        return idx

    def tick(self, t):
        """Send 3-line window for time t (seconds). Call at ~2 Hz."""
        idx = self.line_at(t)
        if idx == self.last:
            return
        self.last = idx
        texts = []
        for k in (-1, 0, 1):
            j = idx + k
            texts.append(self.lines[j][1] if 0 <= j < len(self.lines) else "")
        self.s.set_text(ID_LYRIC1, texts[0])
        self.s.set_text(ID_LYRIC2, texts[1])
        self.s.set_text(ID_LYRIC3, texts[2])
        # highlight current line (middle)
        self.s.set_color(ID_LYRIC1, self.oth)
        self.s.set_color(ID_LYRIC2, self.cur)
        self.s.set_color(ID_LYRIC3, self.oth)


# ---------------- navigation card ----------------
def send_nav(sender, turn, road, remain, eta):
    sender.set_text(ID_NAV_TURN, turn)
    sender.set_text(ID_NAV_ROAD, road)
    sender.set_text(ID_NAV_REMAIN, remain)
    sender.set_text(ID_NAV_ETA, eta)


def send_date(sender, text):
    sender.set_text(ID_DATE, text)


if __name__ == "__main__":
    import sys
    # protocol self-check only; no preset nav/lyric content
    dry = "--dry-run" in sys.argv
    s = ClusterSender(dry_run=dry)
    send_date(s, "")
    send_nav(s, "", "", "", "")
    sc = LyricScroller(s, [])
    sc.tick(0.0)
    apply_theme(s, "night")
    print("dry-run frames:", 1 + 4 + 4 + 6 if dry else "sent")
