#!/usr/bin/env bash
# 用法: ./step1.sh <车机IP> [端口，默认5555] [--redact]
# 作用: 严格指定序列号连接车机 ADB → 采集到独立临时目录 → 可选隐私脱敏 → 原子打包 car_dump.tar.gz
set -euo pipefail

IP="${1:?用法: ./step1.sh <车机IP> [端口] [--redact]}"
PORT="${2:-5555}"
REDACT="${3:-}"
SERIAL="${IP}:${PORT}"
DIR="$(cd "$(dirname "$0")" && pwd)"
STAMP="$(date +%Y%m%d_%H%M%S)"
TMP_DIR="${DIR}/.car_dump_${STAMP}_$$"
TMP_TAR="${DIR}/.car_dump_${STAMP}_$$.tar.gz"
trap 'rm -rf "$TMP_DIR" "$TMP_TAR"' EXIT

echo "[*] adb connect ${SERIAL}"
if ! adb connect "${SERIAL}" | grep -qiE "connected|already"; then
  echo "[!] 无法连接到 ${SERIAL}" >&2
  exit 1
fi
sleep 1
adb -s "${SERIAL}" get-state

echo "[*] 设备基本信息 (${SERIAL})"
adb -s "${SERIAL}" shell 'echo ---ID---; id; echo ---MODEL---; getprop ro.product.model; echo ---ANDROID---; getprop ro.build.version.release'

mkdir -p "${TMP_DIR}"
ANDROID_SERIAL="${SERIAL}" bash "${DIR}/dump_headunit.sh" "${TMP_DIR}"

if [ "${REDACT}" = "--redact" ]; then
  echo "[*] 正在对 VIN / MAC / 序列号做隐私脱敏…"
  python3 - "${TMP_DIR}" <<'PY'
import os, re, sys
root = sys.argv[1]
pats = [
    (re.compile(r"\b[A-HJ-NPR-Z0-9]{17}\b"), "<REDACTED_VIN>"),
    (re.compile(r"\b([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\b"), "<REDACTED_MAC>"),
    (re.compile(r"(ro\.serialno|persist\.sys\.vin|ro\.boot\.serialno)\]: \[[^\]]+\]"), r"\1]: [<REDACTED>]"),
]
for dirpath, _, files in os.walk(root):
    for fn in files:
        if not fn.endswith(".txt"): continue
        p = os.path.join(dirpath, fn)
        txt = open(p, "r", errors="ignore").read()
        for rx, rep in pats:
            txt = rx.sub(rep, txt)
        open(p, "w").write(txt)
PY
fi

rm -rf "${DIR}/car_dump"
mv "${TMP_DIR}" "${DIR}/car_dump"
echo "[*] 打包"
tar -czf "${TMP_TAR}" -C "${DIR}" car_dump
mv "${TMP_TAR}" "${DIR}/car_dump.tar.gz"
ls -lh "${DIR}/car_dump.tar.gz"
echo "[+] 完成: ${DIR}/car_dump.tar.gz"
