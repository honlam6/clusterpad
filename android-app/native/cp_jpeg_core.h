#ifndef CP_JPEG_CORE_H
#define CP_JPEG_CORE_H

#include <stdint.h>

/*
 * ClusterPad WP7 native baseline JPEG encoder (no external dependencies).
 * Encodes BGRA8888 pixels (Android Bitmap ARGB_8888 memory layout) into a standard
 * baseline JPEG (SOF0) with either 4:2:2 or 4:4:4 chroma (no 4:2:0 half-resolution
 * chroma smear on thin colored lines / small map text).
 *
 * Returns the encoded byte length (> 0) on success, or -1 on error / buffer overflow.
 */
int cpj_encode_bgra(const uint8_t *bgra, int w, int h, int quality, int chroma444,
                    uint8_t *out, int out_cap);

#endif
