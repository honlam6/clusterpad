#!/usr/bin/env bash
# Build WP7 native JPEG encoder libcp_jpeg.so (arm64-v8a + armeabi-v7a) with zero external deps.
# Uses the NDK when installed; otherwise falls back to a freestanding clang + Android build-tools lld
# build (no libc / libm / libgcc dependencies).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
NAT="$ROOT/android-app/native"
OUT="$ROOT/android-app/lib"
SDK="${SDK:-/opt/homebrew/share/android-commandlinetools}"
NDK_DIR="${ANDROID_NDK_HOME:-$SDK/ndk/27.2.12479018}"

mkdir -p "$OUT/arm64-v8a" "$OUT/armeabi-v7a"

if [ -x "$NDK_DIR/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android28-clang" ]; then
  TC="$NDK_DIR/toolchains/llvm/prebuilt/darwin-x86_64/bin"
  "$TC/aarch64-linux-android28-clang" -O2 -shared -fPIC -Wl,-z,max-page-size=16384 \
    -o "$OUT/arm64-v8a/libcp_jpeg.so" "$NAT/cp_jpeg_jni.c" "$NAT/cp_jpeg_core.c" -lm
  "$TC/armv7a-linux-androideabi28-clang" -O2 -shared -fPIC \
    -o "$OUT/armeabi-v7a/libcp_jpeg.so" "$NAT/cp_jpeg_jni.c" "$NAT/cp_jpeg_core.c" -lm
  echo "built with NDK: $NDK_DIR"
else
  LLD="$SDK/build-tools/34.0.0/lld"
  [ -x "$LLD" ] || LLD="$SDK/build-tools/35.0.0/lld"
  JINC="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}/include"
  OBJ="$(mktemp -d)"
  trap 'rm -rf "$OBJ"' EXIT
  clang --target=aarch64-linux-android28 -O2 -fPIC -ffreestanding -fvisibility=hidden \
    -I"$NAT/include" -I"$JINC" -c "$NAT/cp_jpeg_jni.c" -o "$OBJ/jni64.o"
  clang --target=aarch64-linux-android28 -O2 -fPIC -ffreestanding -I"$NAT/include" \
    -c "$NAT/cp_jpeg_core.c" -o "$OBJ/core64.o"
  "$LLD" -flavor gnu -shared -z max-page-size=16384 -o "$OUT/arm64-v8a/libcp_jpeg.so" "$OBJ/jni64.o" "$OBJ/core64.o"
  clang --target=armv7a-linux-androideabi28 -O2 -fPIC -ffreestanding -fvisibility=hidden \
    -I"$NAT/include" -I"$JINC" -c "$NAT/cp_jpeg_jni.c" -o "$OBJ/jni32.o"
  clang --target=armv7a-linux-androideabi28 -O2 -fPIC -ffreestanding -I"$NAT/include" \
    -c "$NAT/cp_jpeg_core.c" -o "$OBJ/core32.o"
  clang --target=armv7a-linux-androideabi28 -O2 -fPIC -ffreestanding -I"$NAT/include" \
    -c "$NAT/cp_aeabi.c" -o "$OBJ/aeabi32.o"
  "$LLD" -flavor gnu -shared -z max-page-size=4096 -o "$OUT/armeabi-v7a/libcp_jpeg.so" \
    "$OBJ/jni32.o" "$OBJ/core32.o" "$OBJ/aeabi32.o"
  echo "built freestanding (clang + lld)"
fi
ls -la "$OUT/arm64-v8a/libcp_jpeg.so" "$OUT/armeabi-v7a/libcp_jpeg.so"
