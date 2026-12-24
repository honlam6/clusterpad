#!/system/bin/sh
# 用法: sh port2pid.sh 10001 10002
# 在 /proc/net/{tcp,tcp6,udp,udp6} 里按端口找 inode，再反查持有该 socket 的进程
for port in "$@"; do
  hex=$(printf '%04X' "$port")
  echo "== port $port (hex $hex) =="
  awk -v h="$hex" 'NR>1 && $2 ~ ":"h"$" {print FILENAME": "$0}' \
    /proc/net/tcp /proc/net/tcp6 /proc/net/udp /proc/net/udp6 2>/dev/null
  inodes=$(awk -v h="$hex" 'NR>1 && $2 ~ ":"h"$" {print $10}' \
    /proc/net/tcp /proc/net/tcp6 /proc/net/udp /proc/net/udp6 2>/dev/null)
  for ino in $inodes; do
    for fd in /proc/[0-9]*/fd/*; do
      [ "$(readlink "$fd" 2>/dev/null)" = "socket:[$ino]" ] || continue
      pid=${fd#/proc/}; pid=${pid%%/*}
      echo "pid=$pid comm=$(cat /proc/$pid/comm 2>/dev/null) cmd=$(tr '\0' ' ' < /proc/$pid/cmdline 2>/dev/null)"
    done
  done
done
