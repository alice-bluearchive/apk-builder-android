#!/usr/bin/env bash
# ---------------------------------------------------------------
# build_native.sh —— 编译两个 JNI 库，产物直接进 jniLibs
#
#   libpty.so        —— 伪终端（fork + posix_openpt + execve）
#   libjava_shim.so  —— JVM 启动器（dlopen libjvm + JNI_CreateJavaVM）
#
# libjava_shim.so 还兼任 $PREFIX/bin/java、$PREFIX/bin/javac 的软链目标：
# 只有 nativeLibraryDir 里的 ELF 能 exec，data 目录里的不行。
#
# 用法：
#   bash tools/build_native.sh
#   ANDROID_NDK_HOME=/path/to/ndk bash tools/build_native.sh
# ---------------------------------------------------------------
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUTDIR="$ROOT/app/src/main/jniLibs/arm64-v8a"
CPP="$ROOT/app/src/main/cpp"

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) HOST=windows-x86_64; EXE=.exe ;;
  Darwin)               HOST=darwin-x86_64;  EXE= ;;
  *)                    HOST=linux-x86_64;   EXE= ;;
esac

pick_ndk() {
  [ -n "${ANDROID_NDK_HOME:-}" ] && { echo "$ANDROID_NDK_HOME"; return; }
  for cand in ${ANDROID_SDK_ROOT:-/nonexistent}/ndk/* \
              ${HOME}/Android/Sdk/ndk/* \
              /e/tmp/ndk/* /e/SDK/ndk/*; do
    [ -x "$cand/toolchains/llvm/prebuilt/$HOST/bin/clang$EXE" ] && { echo "$cand"; return; }
  done
}

NDK="$(pick_ndk || true)"
[ -n "$NDK" ] || { echo "找不到 NDK，请设置 ANDROID_NDK_HOME"; exit 1; }

CC="$NDK/toolchains/llvm/prebuilt/$HOST/bin/clang$EXE"
mkdir -p "$OUTDIR"

# libpty.so 要被 System.loadLibrary 加载 → 普通共享库（-shared）
# libjava_shim.so 要被当程序 exec（$PREFIX/bin/java 指向它）→ 必须带 main 的 PIE 可执行
TARGET="--target=aarch64-linux-android24"
FLAGS="-O2 -fno-exceptions -Wall"

echo "== libpty.so =="
"$CC" $TARGET $FLAGS -shared -fPIC -o "$OUTDIR/libpty.so" "$CPP/pty.c" -llog

echo "== libjava_shim.so（PIE 可执行，兼作软链入口）=="
# --export-dynamic：shim 里的 free/realloc 要能被 libjvm、libc++ 这些 .so 解析到，
# 用来把 JDK 丢掉的指针 tag 补回去（TBI 检查是 bionic 的 free 做的）
"$CC" $TARGET $FLAGS -fPIE -pie -Wl,--export-dynamic \
  -o "$OUTDIR/libjava_shim.so" "$CPP/java_shim.c" -ldl -llog

# build-tools 里 aapt / aidl / dexdump / split-select 的占位：AGP 只检查存在性，
# 真被调用时给出可读的提示而不是崩在 aapt2 的 usage 里
echo "== libtoolstub.so（PIE 可执行，占位）=="
"$CC" $TARGET $FLAGS -fPIE -pie -o "$OUTDIR/libtoolstub.so" "$CPP/tool_stub.c"

ls -la "$OUTDIR/libpty.so" "$OUTDIR/libjava_shim.so" "$OUTDIR/libtoolstub.so"
