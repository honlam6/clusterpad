#!/usr/bin/env python3
"""Shared AWTK widget helpers for the offline firmware builder.
No demo text/data is preset here; all dynamic text stays empty until sent by the head unit.
"""
import repack


def mk(typ, x, y, w, h, props, children=None):
    return repack.Node(typ, x, y, w, h, list(props.items()), children or [])


def label(name, x, y, w, h, text, size, color, align="left", font="default"):
    return mk("label", x, y, w, h, {
        "name": name,
        "visible": "true",
        "style:normal:text_color": color,
        "style:normal:font_name": font,
        "style:normal:font_size": str(size),
        "style:normal:text_align_h": align,
        "text": text,
    })
