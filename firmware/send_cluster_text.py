#!/usr/bin/env python3
"""Protocol reference for the patched cluster firmware (type 0x72 / subtype 1).

Frame (same framing as the FOTA 10003 protocol):
    FF 5A FF A5 | u32 type | u32 subtype | u32 len | payload[len] | FF A5 FF 5A

payload: [id:1 byte][utf-8 text]
ids: 1=custom_date 2=custom_nav_turn 3=custom_nav_road 4=custom_nav_remain
     5=custom_nav_eta 6=custom_lyric_1 7=custom_lyric_2 8=custom_lyric_3

NOTE: must be run from a host that can reach 192.168.2.100:10003
      (i.e. on the head unit / via the instrument usb1 network). Not executed yet.
"""
import socket
import struct
import sys

HEAD = bytes.fromhex("FF5AFFA5")
TAIL = bytes.fromhex("FFA5FF5A")
HOST, PORT = "192.168.2.100", 10003


def frame(typ, sub, payload=b""):
    return HEAD + struct.pack("<III", typ, sub, len(payload)) + payload + TAIL


def send_text(widget_id, text):
    payload = bytes([widget_id]) + text.encode("utf-8")
    data = frame(0x72, 1, payload)
    s = socket.create_connection((HOST, PORT), timeout=3)
    try:
        s.sendall(data)
    finally:
        s.close()


if __name__ == "__main__":
    wid = int(sys.argv[1])
    txt = " ".join(sys.argv[2:])
    send_text(wid, txt)
    print(f"sent id={wid} text={txt!r} ({len(frame(0x72,1,bytes([wid])+txt.encode()))} bytes)")
