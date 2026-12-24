#!/bin/bash
# Ryn Player 专用：只编 FFmpeg 的 mp3 解码器（覆盖 MP1/MP2/MP3），供
# Media3 decoder_ffmpeg 扩展软解 MP2 音频用。
# 由上游 build_ffmpeg.sh（同目录，Media3 1.5.1 原样）精简而来：
# 只保留 armeabi-v7a / arm64-v8a 两个架构（本工程 abiFilters 只要这两个，
# x86/x86_64 的构建时间纯浪费），解码器固定为 mp3 一个。
#
# 用法（在本仓库根目录执行）：
#   export NDK_PATH=$HOME/workspace/android-sdk/ndk/26.1.10909125
#   ./libraries/decoder-ffmpeg/build_ffmpeg_mp3.sh
# 脚本会：① 若无 FFmpeg 源码则 git clone release/6.0 到
# libraries/decoder-ffmpeg/src/main/jni/ffmpeg（约 100MB+，需联网）；
# ② 编出 android-libs/armeabi-v7a 与 android-libs/arm64-v8a；
# ③ 完成后 Gradle 构建自动启用 CMake 编 libffmpegJNI.so 打进 APK。
# 未执行本脚本时工程仍能编译（CMake 条件关闭），只是 MP2 软解不可用。
set -eu

MODULE_DIR="$(cd "$(dirname "$0")" && pwd)"
JNI_DIR="$MODULE_DIR/src/main/jni"
FFMPEG_DIR="$JNI_DIR/ffmpeg"
NDK_PATH="${NDK_PATH:-}"
if [ -z "$NDK_PATH" ]; then
    echo "请先设置 NDK_PATH，例如："
    echo "  export NDK_PATH=\$HOME/workspace/android-sdk/ndk/26.1.10909125  # NDK r26b"
    exit 1
fi
HOST_PLATFORM="linux-x86_64"
# 与 app minSdk 23 一致（ANDROID_ABI 不得大于 minSdk）；64 位沿用 21 下限逻辑见上游脚本
ANDROID_ABI=23
ENABLED_DECODERS=(mp3)

if [ ! -d "$FFMPEG_DIR" ]; then
    echo "正在拉取 FFmpeg release/6.0 ..."
    git clone --depth 1 --branch release/6.0 https://github.com/FFmpeg/FFmpeg.git "$FFMPEG_DIR"
else
    echo "FFmpeg 源码已存在：$FFMPEG_DIR（请确认是 release/6.0 分支）"
    (cd "$FFMPEG_DIR" && git rev-parse --abbrev-ref HEAD; git describe --tags 2>/dev/null || true)
fi

# 调上游脚本：它按参数编全部四个架构；这里只传 mp3，x86 部分由下方的
# 精简逻辑跳过——做法是直接复用上游脚本的公共选项与两个 ARM 段，
# 为避免改上游文件，本脚本内联这两个段（与上游 1.5.1 版一致）。
JOBS="$(nproc 2> /dev/null || echo 4)"
echo "使用 $JOBS 个并行任务"
COMMON_OPTIONS="
    --target-os=android
    --enable-static
    --disable-shared
    --disable-doc
    --disable-programs
    --disable-everything
    --disable-avdevice
    --disable-avformat
    --disable-swscale
    --disable-postproc
    --disable-avfilter
    --disable-symver
    --enable-swresample
    --extra-ldexeflags=-pie
    --disable-v4l2-m2m
    --disable-vulkan
    --enable-decoder=mp3
    "
TOOLCHAIN_PREFIX="${NDK_PATH}/toolchains/llvm/prebuilt/${HOST_PLATFORM}/bin"
[ -d "$TOOLCHAIN_PREFIX" ] || { echo "NDK_PATH 不对：$NDK_PATH"; exit 1; }
ARMV7_CLANG="${TOOLCHAIN_PREFIX}/armv7a-linux-androideabi${ANDROID_ABI}-clang"
[ -e "$ARMV7_CLANG" ] || { echo "找不到 $ARMV7_CLANG，NDK 版本或 ANDROID_ABI 不对"; exit 1; }

cd "$FFMPEG_DIR"
./configure \
    --libdir=android-libs/armeabi-v7a \
    --arch=arm \
    --cpu=armv7-a \
    --cross-prefix="${TOOLCHAIN_PREFIX}/armv7a-linux-androideabi${ANDROID_ABI}-" \
    --nm="${TOOLCHAIN_PREFIX}/llvm-nm" \
    --ar="${TOOLCHAIN_PREFIX}/llvm-ar" \
    --ranlib="${TOOLCHAIN_PREFIX}/llvm-ranlib" \
    --strip="${TOOLCHAIN_PREFIX}/llvm-strip" \
    --extra-cflags="-march=armv7-a -mfloat-abi=softfp" \
    --extra-ldflags="-Wl,--fix-cortex-a8" \
    ${COMMON_OPTIONS}
make -j"$JOBS"
make install-libs
make clean
./configure \
    --libdir=android-libs/arm64-v8a \
    --arch=aarch64 \
    --cpu=armv8-a \
    --cross-prefix="${TOOLCHAIN_PREFIX}/aarch64-linux-android${ANDROID_ABI}-" \
    --nm="${TOOLCHAIN_PREFIX}/llvm-nm" \
    --ar="${TOOLCHAIN_PREFIX}/llvm-ar" \
    --ranlib="${TOOLCHAIN_PREFIX}/llvm-ranlib" \
    --strip="${TOOLCHAIN_PREFIX}/llvm-strip" \
    ${COMMON_OPTIONS}
make -j"$JOBS"
make install-libs
make clean

echo "完成。产物："
ls -la "$FFMPEG_DIR/android-libs/armeabi-v7a" "$FFMPEG_DIR/android-libs/arm64-v8a"
echo "下一步：正常构建 App，Gradle 会自动用 CMake 编 libffmpegJNI.so 打进 APK。"
