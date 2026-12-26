#!/usr/bin/env python3
# cluster_listen.py —— 在 192.168.2.99 上监听 10001/10002，打印仪表盘发来的原始字节
# 用法: python3 cluster_listen.py [--bind 192.168.2.99] [--send-hex 0102...] [--send-port 10001]
import argparse
import socket
import threading
import time

parser = argparse.ArgumentParser()
parser.add_argument("--bind", default="0.0.0.0", help="绑定地址 (默认 0.0.0.0)")
parser.add_argument("--send-hex", default=None, help="连接建立后向该端口回发的十六进制字节")
parser.add_argument("--send-port", type=int, default=10001)
args = parser.parse_args()

if not (1 <= args.send_port <= 65535):
    raise SystemExit(f"invalid --send-port: {args.send_port}")

SEND_PAYLOAD = None
if args.send_hex:
    try:
        SEND_PAYLOAD = bytes.fromhex(args.send_hex.replace(" ", ""))
    except ValueError as e:
        raise SystemExit(f"invalid --send-hex: {e}")


def reader(conn, port):
    with conn:
        try:
            while True:
                data = conn.recv(65536)
                if not data:
                    print(f"[{port}] closed", flush=True)
                    break
                print(f"[{port}] recv {len(data)}B: {data[:64].hex(' ')}", flush=True)
        except OSError as e:
            print(f"[{port}] error: {e}", flush=True)


def serve(port):
    with socket.socket() as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind((args.bind, port))
        s.listen(5)
        print(f"listening {args.bind}:{port}", flush=True)
        while True:
            conn, addr = s.accept()
            print(f"[{port}] connect from {addr}", flush=True)
            if SEND_PAYLOAD and port == args.send_port:
                try:
                    conn.sendall(SEND_PAYLOAD)
                    print(f"[{port}] sent {len(SEND_PAYLOAD)}B", flush=True)
                except OSError as e:
                    print(f"[{port}] send failed: {e}", flush=True)
            threading.Thread(target=reader, args=(conn, port), daemon=True).start()


for p in (10001, 10002):
    threading.Thread(target=serve, args=(p,), daemon=True).start()

try:
    while True:
        time.sleep(1)
except KeyboardInterrupt:
    pass
