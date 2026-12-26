#!/usr/bin/env python3
# 从仪表盘 log 里抽出关键事件（保留所有 E/F 错误与崩溃日志，跳过每 20s 一次的 RT-Thread 线程统计）
# 用法: python3 parse_cluster_log.py <log 文件>
import re
import sys

if len(sys.argv) < 2:
    raise SystemExit("用法: python3 parse_cluster_log.py <log 文件>")

line_re = re.compile(r"^(\d{2}-\d{2} \d{2}:\d{2}:\d{2}) ([DIEWF])/: (.*)$")
keep_re = re.compile(
    r"Project |software version|software date|Connect to|frame|log transfer|"
    r"usb disconnect|unknown status|timeout |ncm mac|notify speed|usb_mode_type|"
    r"error|fail|assert|crash|fault|panic",
    re.IGNORECASE,
)

with open(sys.argv[1], "r", errors="ignore") as f:
    for raw in f:
        for line in raw.replace("\r", "\n").split("\n"):
            m = line_re.match(line)
            if not m:
                continue
            ts, lvl, body = m.group(1), m.group(2), m.group(3)
            if lvl in ("E", "F") or keep_re.search(body):
                print(f"{ts} [{lvl}] {body}")
