#!/usr/bin/env python3
# 从仪表盘 log 里抽出关键事件（跳过每 20s 一次的 RT-Thread 线程统计）
# 用法: python3 parse_cluster_log.py <log 文件>
import re
import sys

line_re = re.compile(r"^(\d{2}-\d{2} \d{2}:\d{2}:\d{2}) [IW]/: (.*)$")
keep_re = re.compile(
    r"Project |software version|software date|Connect to|frame|log transfer|"
    r"usb disconnect|unknown status|timeout |ncm mac|notify speed|usb_mode_type"
)

with open(sys.argv[1], "r", errors="ignore") as f:
    for raw in f:
        for line in raw.replace("\r", "\n").split("\n"):
            m = line_re.match(line)
            if m and keep_re.search(m.group(2)):
                print(m.group(1), m.group(2))
