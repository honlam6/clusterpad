#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "cp_jpeg_core.h"

int main(int argc, char **argv) {
    int w = 1280, h = 480;
    uint8_t *rgba = (uint8_t *)malloc((size_t)w * h * 4);
    if (!rgba) return 2;
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            uint8_t *p = rgba + ((size_t)y * w + x) * 4;
            int r = (x * 255) / w, g = (y * 255) / h, b = 40 + ((x ^ y) & 63);
            if ((x % 80) < 2) { r = 255; g = 40; b = 40; } /* thin red lines */
            if ((y % 60) < 2) { r = 40; g = 220; b = 255; } /* thin cyan lines */
            if (x > 300 && x < 700 && y > 180 && y < 300) { r = 245; g = 245; b = 250; } /* text-like block */
            if (x >= 32 && x < 96 && y >= 32 && y < 96) { r = 240; g = 20; b = 20; } /* pure red patch */
            if (x >= 128 && x < 192 && y >= 32 && y < 96) { r = 20; g = 20; b = 240; } /* pure blue patch */
            p[0] = (uint8_t)r; p[1] = (uint8_t)g; p[2] = (uint8_t)b; p[3] = 255;
        }
    }
    uint8_t *out = (uint8_t *)malloc(300 * 1024);
    int q = argc > 3 ? atoi(argv[3]) : 92;
    int n = cpj_encode_rgba(rgba, w, h, q, 0, out, 300 * 1024);
    printf("422 q=%d len=%d\n", q, n);
    if (n > 0 && argc > 1) {
        FILE *f = fopen(argv[1], "wb");
        fwrite(out, 1, (size_t)n, f);
        fclose(f);
    }
    n = cpj_encode_rgba(rgba, w, h, q, 1, out, 300 * 1024);
    printf("444 q=%d len=%d\n", q, n);
    if (n > 0 && argc > 2) {
        FILE *f = fopen(argv[2], "wb");
        fwrite(out, 1, (size_t)n, f);
        fclose(f);
    }
    free(out);
    free(rgba);
    return 0;
}
