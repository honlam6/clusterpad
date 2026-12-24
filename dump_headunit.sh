#!/usr/bin/env bash
# 采集安卓车机信息，输出到 ./car_dump/
# 用法: ./dump_headunit.sh [输出目录]
set -u
OUT="${1:-car_dump}"
mkdir -p "$OUT"

save() {
  local name="$1"; shift
  echo "[*] $name"
  adb shell "$@" > "$OUT/$name" 2>&1 || true
}

adb wait-for-device

save getprop.txt 'getprop'
save net.txt 'ip -o addr show; echo ---ROUTE---; ip route; echo ---LINK---; ip -details link show'
save proc_net.txt 'cat /proc/net/tcp; echo ---TCP6---; cat /proc/net/tcp6; echo ---UDP---; cat /proc/net/udp; echo ---UNIX---; cat /proc/net/unix'
save ps.txt 'ps -A -o PID,PPID,USER,NAME,ARGS'
save packages.txt 'pm list packages -f'
save dev.txt 'ls -l /dev'
save services.txt 'dumpsys activity services'
save media_session.txt 'dumpsys media_session'
save logcat.txt 'logcat -d -b all -v time'
save bins.txt 'ls -l /system/bin /vendor/bin /system/xbin 2>/dev/null'
save props_vehicle.txt 'getprop | grep -iE "can|cluster|mcu|vehicle|car|vendor|project|model"'
save can.txt 'ls -l /dev/can* 2>/dev/null; ip -details link show type can 2>/dev/null; cat /proc/net/can/rcvlist_all 2>/dev/null'

echo "[+] done -> $OUT"
