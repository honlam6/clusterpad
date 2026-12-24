// cansend.c —— 在安卓车机(需 root + SocketCAN)或 Linux 上发一帧 CAN
// 交叉编译: $ANDROID_NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android30-clang -static -O2 -o cansend cansend.c
// 用法: ./cansend can0 1B2:1122334455667788   (ID 十六进制, 冒号后为 0-8 字节 hex)
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <net/if.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <linux/can.h>
#include <linux/can/raw.h>

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s can0 1B2:1122334455667788\n", argv[0]);
        return 1;
    }
    int s = socket(PF_CAN, SOCK_RAW, CAN_RAW);
    if (s < 0) { perror("socket"); return 1; }

    struct ifreq ifr;
    memset(&ifr, 0, sizeof(ifr));
    strncpy(ifr.ifr_name, argv[1], IFNAMSIZ - 1);
    if (ioctl(s, SIOCGIFINDEX, &ifr) < 0) { perror("SIOCGIFINDEX"); return 1; }

    struct sockaddr_can addr;
    memset(&addr, 0, sizeof(addr));
    addr.can_family = AF_CAN;
    addr.can_ifindex = ifr.ifr_ifindex;
    if (bind(s, (struct sockaddr *)&addr, sizeof(addr)) < 0) { perror("bind"); return 1; }

    unsigned int id = 0;
    char hex[32] = {0};
    if (sscanf(argv[2], "%x:%31s", &id, hex) != 2) {
        fprintf(stderr, "bad frame: %s\n", argv[2]);
        return 1;
    }
    size_t n = strlen(hex) / 2;
    if (n > 8) n = 8;

    struct can_frame f;
    memset(&f, 0, sizeof(f));
    f.can_id = id;
    f.can_dlc = (__u8)n;
    for (size_t i = 0; i < n; i++) {
        unsigned int b = 0;
        sscanf(hex + i * 2, "%2x", &b);
        f.data[i] = (__u8)b;
    }
    if (write(s, &f, sizeof(f)) != (ssize_t)sizeof(f)) { perror("write"); return 1; }
    return 0;
}
