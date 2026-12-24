#!/usr/bin/env python3
"""Offline cluster firmware toolkit (read-only with respect to the car).

- parse / serialize this firmware's AWTK binary UI (.bin, magic 12 12 22 11)
- rebuild ROMA resource section + UPDF container checksums (CRC-32/MPEG-2)
- build a demo modified driving_page.bin (custom overlay widgets) and repack update.bin
"""
import struct
import sys
import zlib

MAGIC_UI = b"\x12\x12\x22\x11"
UPDF_MAGIC = b"UPDF"


# ---------- CRC-32/MPEG-2 (poly 0x04C11DB7, init 0xffffffff, no reflect, no xorout) ----------
def _mk_table():
    tbl = []
    for i in range(256):
        c = i << 24
        for _ in range(8):
            c = ((c << 1) ^ 0x04C11DB7) & 0xFFFFFFFF if (c & 0x80000000) else ((c << 1) & 0xFFFFFFFF)
        tbl.append(c)
    return tbl


CRC_TBL = _mk_table()


def crc_mpeg2(data, init=0xFFFFFFFF):
    c = init
    t = CRC_TBL
    for b in data:
        c = (t[(b ^ (c >> 24)) & 0xFF] ^ ((c << 8) & 0xFFFFFFFF)) & 0xFFFFFFFF
    return c


# ---------- UI binary (de)serializer ----------
class Node:
    def __init__(self, typ, x, y, w, h, props, children=None):
        self.typ = typ
        self.x, self.y, self.w, self.h = x, y, w, h
        self.props = props          # list of (key, value) preserving order
        self.children = children or []

    def get(self, key, default=None):
        for k, v in self.props:
            if k == key:
                return v
        return default


def parse_ui(data: bytes) -> Node:
    if data[:4] != MAGIC_UI:
        raise ValueError("bad ui magic")
    p = 4
    stack = []
    root = None

    def rs(p):
        j = data.find(b"\0", p)
        if j < 0:
            raise ValueError("unterminated string")
        return data[p:j].decode("utf-8", "surrogateescape"), j + 1

    while p < len(data):
        typ = data[p:p + 32].split(b"\0")[0].decode("latin1")
        x, y, w, h = struct.unpack_from("<4I", data, p + 32)
        p += 48
        props = []
        while True:
            k, p = rs(p)
            if k == "":
                break
            v, p = rs(p)
            props.append((k, v))
        node = Node(typ, x, y, w, h, props)
        if stack:
            stack[-1].children.append(node)
        else:
            root = node
        stack.append(node)
        closed = False
        while p < len(data) and data[p] == 0:
            p += 1
            stack.pop()
            closed = True
            if not stack:
                break
        if not stack:
            break
        if not closed:
            # node has children, stay on stack (already pushed)
            pass
    if stack:
        raise ValueError("unclosed widgets at EOF")
    return root


def serialize_ui(root: Node) -> bytes:
    out = bytearray(MAGIC_UI)

    def emit(node):
        typ = node.typ.encode("latin1")
        if len(typ) > 31:
            raise ValueError("type too long")
        out.extend(typ + b"\0" * (32 - len(typ)))
        out.extend(struct.pack("<4I", node.x, node.y, node.w, node.h))
        for k, v in node.props:
            out.extend(k.encode("utf-8") + b"\0" + v.encode("utf-8") + b"\0")
        out.extend(b"\0")  # prop list terminator
        if node.children:
            for ch in node.children:
                emit(ch)   # child's own terminator + closing zeros handled below
            # after last child closes (child emits its closing zero), close this node
            out.extend(b"\0")
        else:
            out.extend(b"\0")  # close leaf

    emit(root)
    return bytes(out)


def walk(node):
    yield node
    for c in node.children:
        yield from walk(c)


# ---------- ROMA / UPDF container ----------
ROMA_OFF = 0x4C0000
ROMA_SIZE = 0xED97C0


class Firmware:
    def __init__(self, blob: bytes):
        self.blob = bytearray(blob)
        self.roma_count, self.roma_size, self.roma_crc = struct.unpack_from("<III", self.blob, ROMA_OFF + 4)
        self.assets = []   # (name, offset, size)
        p = ROMA_OFF + 16
        for _ in range(self.roma_count):
            name = bytes(self.blob[p:p + 64]).split(b"\0")[0].decode("latin1")
            off, size = struct.unpack_from("<II", self.blob, p + 64)
            self.assets.append([name, off, size])
            p += 72

    def get_asset(self, name):
        for a in self.assets:
            if a[0] == name:
                if len(a) > 3:
                    return a[3]
                off, size = a[1], a[2]
                return bytes(self.blob[ROMA_OFF + off:ROMA_OFF + off + size])
        raise KeyError(name)

    def set_asset(self, name, data: bytes):
        for a in self.assets:
            if a[0] == name:
                if len(a) > 3: a[3] = data
                else: a.append(data)
                return
        raise KeyError(name)

    def rebuild(self):
        """rebuild ROMA section (64-byte aligned assets, 0xFF pad), update UPDF header/section table + CRCs."""
        andata = []
        for a in self.assets:
            content = a[3] if len(a) > 3 else bytes(self.blob[ROMA_OFF + a[1]:ROMA_OFF + a[1] + a[2]])
            andata.append(content)
        table_bytes = 16 + 72 * len(self.assets)
        pos = (table_bytes + 63) & ~63
        first_off = pos
        offs = []
        for content in andata:
            offs.append(pos)
            pos += len(content)
            pos = (pos + 63) & ~63
        roma_size = pos
        roma = bytearray(b"\xff") * roma_size
        roma[0:first_off] = b"\x00" * first_off
        struct.pack_into("<4sIII", roma, 0, b"ROMA", len(self.assets), roma_size, 0)
        p = 16
        for (a, off, content) in zip(self.assets, offs, andata):
            nm = a[0].encode("latin1")
            roma[p:p + len(nm)] = nm
            struct.pack_into("<II", roma, p + 64, off, len(content))
            roma[off:off + len(content)] = content
            p += 72
        crc = crc_mpeg2(bytes(roma), 0xFFFFFFFF)
        struct.pack_into("<I", roma, 12, crc)
        new_blob = bytearray(self.blob[:ROMA_OFF]) + roma
        # UPDF header: total size @0x08, crc @0x0c, ROMA section size in header table @0x38
        struct.pack_into("<I", new_blob, 0x08, len(new_blob))
        struct.pack_into("<I", new_blob, 0x38, roma_size)
        struct.pack_into("<I", new_blob, 0x0C, 0)
        hcrc = crc_mpeg2(bytes(new_blob), 0xFFFFFFFF)
        struct.pack_into("<I", new_blob, 0x0C, hcrc)
        # verify
        assert struct.unpack_from("<I", new_blob, 12)[0] == hcrc
        chk = bytearray(new_blob[ROMA_OFF:ROMA_OFF + roma_size]); chk[12:16] = b"\0\0\0\0"
        assert crc_mpeg2(bytes(chk), 0xFFFFFFFF) == struct.unpack_from("<I", new_blob, ROMA_OFF + 12)[0]
        bani_off, bani_size = struct.unpack_from("<II", new_blob, 0x28)
        bani = bytearray(new_blob[bani_off:bani_off + bani_size])
        bchk = bytearray(bani); bchk[0x24:0x28] = b"\0\0\0\0"
        assert crc_mpeg2(bytes(bchk), 0xFFFFFFFF) == struct.unpack_from("<I", bani, 0x24)[0]
        self.blob = new_blob
        self.roma_size = roma_size
        self.roma_crc = crc
        p = ROMA_OFF + 16
        for i, a in enumerate(self.assets):
            off, size = struct.unpack_from("<II", self.blob, p + 64)
            self.assets[i] = [a[0], off, size]
            p += 72
        return bytes(self.blob)


if __name__ == "__main__":
    blob = open("update.bin", "rb").read()
    fw = Firmware(blob)
    for ui in ["driving_page.bin", "home_page.bin", "IgOff_page.bin", "upgrade_page.bin"]:
        src = fw.get_asset("assets/default/raw/ui/" + ui)
        root = parse_ui(src)
        rt = serialize_ui(root)
        print(ui, "widgets", len(list(walk(root))), "roundtrip", rt == src, len(src), len(rt))
    out = fw.rebuild()
    print("rebuild identical:", out == blob, len(out))
