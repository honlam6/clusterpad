// cansend.c —— 在安卓车机(需 root + SocketCAN)或 Linux 上安全发送一帧 CAN
// 警告：严禁在行车过程中向车辆 CAN 总线注入未知报文！仅限静止台架/P档排查。
// 用法: ./cansend can0 1B2:1122334455667788         (标准 11-bit ID: 0..7FF)
//       ./cansend --ext can0 18DAF110:02010D0000000000 (扩展 29-bit ID: 0..1FFFFFFF)
#include <ctype.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <net/if.h>
#include <net/if_arp.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <linux/can.h>
#include <linux/can/raw.h>

static int hex_nibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

int main(int argc, char **argv) {
    int ext = 0;
    int argi = 1;
    if (argc > 1 && strcmp(argv[1], "--ext") == 0) {
        ext = 1;
        argi = 2;
    }
    if (argc - argi != 2) {
        fprintf(stderr, "usage: %s [--ext] <can_if> <HEX_ID>:<HEX_DATA>\n", argv[0]);
        return 1;
    }
    const char *ifname = argv[argi];
    const char *spec = argv[argi + 1];
    const char *colon = strchr(spec, ':');
    if (!colon || colon == spec || strchr(colon + 1, ':') != NULL) {
        fprintf(stderr, "bad frame syntax (expected HEX_ID:HEX_DATA): %s\n", spec);
        return 1;
    }

    size_t id_len = (size_t)(colon - spec);
    if (id_len == 0 || id_len > 8) {
        fprintf(stderr, "invalid CAN ID length\n");
        return 1;
    }
    unsigned long id = 0;
    for (size_t i = 0; i < id_len; i++) {
        int nib = hex_nibble(spec[i]);
        if (nib < 0) {
            fprintf(stderr, "invalid hex character in CAN ID: %c\n", spec[i]);
            return 1;
        }
        id = (id << 4) | (unsigned long)nib;
    }
    unsigned long max_id = ext ? CAN_EFF_MASK : CAN_SFF_MASK;
    if (id > max_id) {
        fprintf(stderr, "CAN ID 0x%lX out of range (max 0x%lX; pass --ext for 29-bit)\n", id, max_id);
        return 1;
    }

    const char *hex = colon + 1;
    size_t hex_len = strlen(hex);
    if ((hex_len & 1U) != 0 || hex_len > 16) {
        fprintf(stderr, "CAN payload must be 0..8 bytes (even number of hex digits, got %zu)\n", hex_len);
        return 1;
    }
    struct can_frame f;
    memset(&f, 0, sizeof(f));
    f.can_id = (canid_t)id | (ext ? CAN_EFF_FLAG : 0);
    f.can_dlc = (__u8)(hex_len / 2);
    for (size_t i = 0; i < f.can_dlc; i++) {
        int hi = hex_nibble(hex[i * 2]);
        int lo = hex_nibble(hex[i * 2 + 1]);
        if (hi < 0 || lo < 0) {
            fprintf(stderr, "invalid hex byte at offset %zu\n", i);
            return 1;
        }
        f.data[i] = (__u8)((hi << 4) | lo);
    }

    int s = socket(PF_CAN, SOCK_RAW, CAN_RAW);
    if (s < 0) { perror("socket"); return 1; }

    struct ifreq ifr;
    memset(&ifr, 0, sizeof(ifr));
    strncpy(ifr.ifr_name, ifname, IFNAMSIZ - 1);
    if (ioctl(s, SIOCGIFHWADDR, &ifr) < 0 || ifr.ifr_hwaddr.sa_family != ARPHRD_CAN) {
        fprintf(stderr, "interface %s is not a SocketCAN device\n", ifname);
        close(s);
        return 1;
    }
    if (ioctl(s, SIOCGIFINDEX, &ifr) < 0) {
        perror("SIOCGIFINDEX");
        close(s);
        return 1;
    }

    struct sockaddr_can addr;
    memset(&addr, 0, sizeof(addr));
    addr.can_family = AF_CAN;
    addr.can_ifindex = ifr.ifr_ifindex;
    if (bind(s, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        perror("bind");
        close(s);
        return 1;
    }
    if (write(s, &f, sizeof(f)) != (ssize_t)sizeof(f)) {
        perror("write");
        close(s);
        return 1;
    }
    close(s);
    return 0;
}
