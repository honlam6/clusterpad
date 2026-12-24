#!/usr/bin/env bash
# 用法: ./step1.sh <车机IP> [端口，默认5555]
# 作用: 连接车机 ADB → 跑 dump_headunit.sh → 打包 car_dump.tar.gz
set -u
IP="${1:?用法: ./step1.sh <车机IP> [端口]}"
PORT="${2:-5555}"
DIR="$(cd "$(dirname "$0")" && pwd)"

echo "[*] adb connect ${IP}:${PORT}"
adb connect "${IP}:${PORT}" || true
sleep 2
adb devices

echo "[*] 设备基本信息"
adb shell 'echo ---ID---; id; echo ---MODEL---; getprop ro.product.model; echo ---ANDROID---; getprop ro.build.version.release'

bash "${DIR}/dump_headunit.sh" "${DIR}/car_dump"

echo "[*] 打包"
tar -czf "${DIR}/car_dump.tar.gz" -C "${DIR}" car_dump
ls -lh "${DIR}/car_dump.tar.gz"
echo "[+] 完成: ${DIR}/car_dump.tar.gz"
