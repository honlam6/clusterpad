#!/usr/bin/env python3
# cluster_listen.py —— 在 192.168.2.99 上监听 10001/10002，打印仪表盘发来的原始字节
# 用法: python3 cluster_listen.py [--send-hex 0102...] [--send-port 10001]
import argparse
import socket
import threading
import time

parser = argparse.ArgumentParser()
parser.add_argument("--send-hex", default=None, help="连接建立后向该端口回发的十六进制字节")
parser.add_argument("--send-port", type=int, default=10001)
args = parser.parse_args()


def reader(conn, port):
    while True:
        data = conn.recv(65536)
        if not data:
            print(f"[{port}] closed", flush=True)
            break
        print(f"[{port}] recv {len(data)}B: {data[:64].hex(' ')}", flush=True)


def serve(port):
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("0.0.0.0", port))
    s.listen(5)
    print(f"listening {port}", flush=True)
    while True:
        conn, addr = s.accept()
        print(f"[{port}] connect from {addr}", flush=True)
        threading.Thread(target=reader, args=(conn, port), daemon=True).start()
        if args.send_hex and port == args.send_port:
            payload = bytes.fromhex(args.send_hex.replace(" ", ""))
            conn.sendall(payload)
            print(f"[{port}] sent {len(payload)}B", flush=True)


for p in (10001, 10002):
    threading.Thread(target=serve, args=(p,), daemon=True).start()

while True:
    time.sleep(1)
