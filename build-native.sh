#!/bin/bash
# Builds libvoice.so (tinyasr + JNI bridge) for arm64 Android without the NDK: Rust's own Android target, clang/lld,
# and link-time stubs for the system libraries, which the phone provides.
set -euo pipefail
cd "$(dirname "$0")"; TINYASR=${TINYASR:-$PWD/../tinyasr}; JAVA_INC=$(dirname "$(find -L /usr/lib/jvm -name jni.h | head -1)")
[ -d "$TINYASR" ] || { git init -q "$TINYASR"; git -C "$TINYASR" fetch -q --depth 1 https://github.com/dkaraush/tinyasr c2e03f26442ab2e4b9e14c3919a85eede2f86d84; git -C "$TINYASR" checkout -q FETCH_HEAD; }
OUT=build/native; mkdir -p $OUT
T=aarch64-linux-android
(cd "$TINYASR" && cargo build --release --features c-api --target $T)
CC="clang --target=${T}26 -O2 -fPIC -ffreestanding -fvisibility=hidden -Wall -Wno-unused-parameter"
$CC -Ijni/shim -I"$JAVA_INC" -I"$JAVA_INC/linux" -I"$TINYASR/include" -c jni/voice_jni.c -o $OUT/voice_jni.o
$CC -c jni/unwind_stub.c -o $OUT/unwind_stub.o
LD="ld.lld -m aarch64linux -shared"
# empty libraries that only carry the names to look symbols up in
echo > $OUT/empty.c; $CC -c $OUT/empty.c -o $OUT/empty.o
for l in c m dl; do $LD -soname lib$l.so -o $OUT/lib$l.so $OUT/empty.o; done
$LD -soname libvoice.so -z max-page-size=16384 -z relro -z now --hash-style=gnu --build-id --gc-sections --strip-all \
  --exclude-libs ALL --no-as-needed -o $OUT/libvoice.so $OUT/voice_jni.o $OUT/unwind_stub.o \
  "$TINYASR/target/$T/release/libtinyasr.a" -L$OUT -lc -lm -ldl --unresolved-symbols=ignore-all
ls -la $OUT/libvoice.so
