#!/usr/bin/env bash
set -euo pipefail

ROM_SRC="${ROM_SRC:-/home/antigravity/supersonic-rom/src}"
GCC="$ROM_SRC/prebuilts/gcc/linux-x86/arm/arm-linux-androideabi-4.7/bin/arm-linux-androideabi-gcc"
STRIP="$ROM_SRC/prebuilts/gcc/linux-x86/arm/arm-linux-androideabi-4.7/bin/arm-linux-androideabi-strip"
READELF="$ROM_SRC/prebuilts/gcc/linux-x86/arm/arm-linux-androideabi-4.7/bin/arm-linux-androideabi-readelf"

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
OUT_DIR="$SCRIPT_DIR/../jniLibs/armeabi-v7a"
OUT_SO="$OUT_DIR/libsupersonic_hdmi.so"
mkdir -p "$OUT_DIR"

SYS_LIB="$ROM_SRC/out/target/product/supersonic/obj/lib"

"$GCC" \
  -shared -fPIC -O2 -std=gnu99 \
  -march=armv7-a -mfloat-abi=softfp -mfpu=neon \
  -nostdlib -Wl,-soname,libsupersonic_hdmi.so -Wl,--no-undefined \
  -I"$ROM_SRC/bionic/libc/include" \
  -I"$ROM_SRC/bionic/libc/arch-arm/include" \
  -I"$ROM_SRC/bionic/libc/kernel/common" \
  -I"$ROM_SRC/bionic/libc/kernel/arch-arm" \
  -I"$ROM_SRC/libnativehelper/include/nativehelper" \
  -I"$ROM_SRC/system/core/include" \
  "$SCRIPT_DIR/supersonic_hdmi.c" \
  -L"$SYS_LIB" -llog -lc \
  -o "$OUT_SO"

"$STRIP" --strip-unneeded "$OUT_SO"
ls -lh "$OUT_SO"
"$READELF" -d "$OUT_SO" | grep -E "NEEDED|SONAME|TEXTREL" || true
