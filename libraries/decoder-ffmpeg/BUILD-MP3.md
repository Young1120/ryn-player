# FFmpeg 软解扩展：只开 mp3 解码器，让 MP2 直接出声

## 背景

多数电视/手机没有 MP2（MPEG-1/2 Layer II）系统解码器：Android 只强制
要求 MP3 解码器，TS 里 MP2 轨报 `audio/mpeg-L2`，没有任何系统解码器
认领，ExoPlayer 直接不选轨也不报错，只剩有画面没声音。v1.0.4 之前
的做法是检测到 MP2 无声就自动切其他线路，用户反馈“MP2 还是没有声音
而且直接就切其他线路了”——切线治标不治本。

新方案：接 Media3 官方 FFmpeg 音频扩展（`FfmpegAudioRenderer`），
只开 `mp3` 一个解码器。Media3 的 `FfmpegLibrary` 把
`audio/mpeg`、`audio/mpeg-L1`、`audio/mpeg-L2` 全映射到 `"mp3"`
解码器；FFmpeg 6.0 的 mp3 解码器是统一的 MPEG 音频解码路径，按帧头
layer 分支处理 Layer I/II/III，所以一个 `mp3` 解码器就能覆盖
MP1/MP2/MP3。AC3/DTS/EAC3 不在覆盖范围，仍走切线（见
`AudioCodecPolicy.shouldAutoSwitchForUnsupported`）。

## 已完成的部分（本任务，不用再做）

- `libraries/decoder-ffmpeg/`：Media3 **1.5.1** 标签下
  `libraries/decoder_ffmpeg` 的 Java/JNI 源码原样引入
  （Apache 2.0，见 `README-UPSTREAM.md`），构建文件改写为本工程
  的 Kotlin DSL（上游构建文件依赖 media3 仓库自身的构建逻辑，
  在本工程无法直接复用；依赖改为 Maven 坐标，离线仓库已有）。
- `settings.gradle.kts` 已 include `:decoder-ffmpeg`，
  `app/build.gradle.kts` 已加 `implementation(project(":decoder-ffmpeg"))`。
- `AppState` 播放器初始化：`DefaultRenderersFactory` 加了
  `.setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)`——设备解码器
  优先，只在 MediaCodec 不支持该格式时才用 FFmpeg 软解兜底
  （`EXTENSION_RENDERER_MODE_PREFER` 会让软解抢先，不要用）。
  `DefaultRenderersFactory` 内部用反射加载 `FfmpegAudioRenderer`，
  类不存在时直接跳过，所以 App 代码里没有直接引用它。
- `scheduleNoAudioCheck` 的 MP2 自动切线已改门控：
  MP2 + 软解可用时不切线（软解直接出声）；只有软解库没编进本版
  或编码是 AC3/DTS 这类 FFmpeg 也解不了的，才自动切线。
- MP2 软解没编进本版时工程仍能正常编译（模块的 CMake 是条件启用，
  见 `build.gradle.kts`），运行时 `FfmpegLibrary.isAvailable()`
  为 false，走老路，不崩溃。

## 待办：编 FFmpeg 原生库（本任务没做，没构建、没发布）

以下步骤在构建机上跑一次，产物留在本地（已 gitignore，不进仓库）；
换机器/清掉 `src/main/jni/ffmpeg/` 后要重跑。

### 1. 装 NDK r26b 与 CMake

Media3 1.5.1 官方说明用 NDK r26b（`26.1.10909125`）验证过。
本机现状：SDK 里没有 `ndk/` 目录，也没有 `cmake/`，须先装。

```bash
export JAVA_HOME=$HOME/workspace/android-toolchain/jdk
export ANDROID_HOME=$HOME/workspace/android-sdk
# 方式 A：sdkmanager（本机命令行工具版本较旧，--list 曾因代理报
# NoSuchElementException，失败时改用方式 B）
$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "ndk;26.1.10909125" "cmake;3.22.1"
# 方式 B：直接下载解压（curl 到 dl.google.com 已验证 200）
cd $ANDROID_HOME && mkdir -p ndk
curl -L -o /tmp/android-ndk-r26b-linux.zip \
  https://dl.google.com/android/repository/android-ndk-r26b-linux.zip
unzip -q /tmp/android-ndk-r26b-linux.zip -d ndk-tmp
mv ndk-tmp/android-ndk-r26b ndk/26.1.10909125
```

装好后确认 `ndk/26.1.10909125/toolchains/llvm/prebuilt/linux-x86_64/bin/`
里有 `armv7a-linux-androideabi23-clang`（ANDROID_ABI=23 对应 minSdk 23）。

### 2. 编 FFmpeg（只开 mp3）

```bash
cd ~/workspace/goals/tv/app
export NDK_PATH=$HOME/workspace/android-sdk/ndk/26.1.10909125
./libraries/decoder-ffmpeg/build_ffmpeg_mp3.sh
```

脚本做的事：没有 FFmpeg 源码时 `git clone --depth 1 --branch release/6.0`
到 `src/main/jni/ffmpeg/`；再按上游 `build_ffmpeg.sh` 的公共选项
（`--disable-everything` + `--enable-decoder=mp3`，只编
armeabi-v7a 与 arm64-v8a）编出
`src/main/jni/ffmpeg/android-libs/{armeabi-v7a,arm64-v8a}/`
（`libavcodec.a`、`libavutil.a`、`libswresample.a`）。
本机 4 核，两个架构约需 10–20 分钟；内存 8GB 够用（FFmpeg 编译
单文件不吃内存，别把 `-j` 再调大）。

### 3. 构建 App 并验证

```bash
# 正常走本工程的构建配方（Gradle --offline --no-daemon，见工程约定）：
# 有 ffmpeg/ 目录时模块自动启用 CMake 编 libffmpegJNI.so 打进 APK。
```

验证清单（真机）：

1. 播一条已知 MP2 音频的台（如之前无声的那条），应直接出声，
   不自动切线；logcat 应出现 `Loaded FfmpegAudioRenderer`。
2. `adb shell dumpsys media.player` 或 logcat 搜 `ffmpeg`，
   确认 `FfmpegLibrary.isAvailable()` 为 true。
3. 正常 AAC/MP3 台不受影响（设备解码器优先，软解只兜底）。
4. AC3/DTS 台仍无声并自动切线（只开了 mp3，预期行为）。
5. 包体积：只开 mp3 时 `libffmpegJNI.so` 每架构约 1–2MB，
   双架构 APK 增大约 2–4MB，实测以出包为准。

## 环境现状（2026-12-18 核查）

- NDK：未装（`android-sdk/ndk/` 不存在）。
- Ninja：未装（`/usr/bin/ninja` 不存在）；随 SDK 的 cmake 包
  （`sdkmanager "cmake;3.22.1"`）自带 ninja，装 cmake 即解决；
  系统 cmake 3.28.3 已装，满足模块要求的 3.21.0+。
- 网络：`dl.google.com`（NDK 直链 200）、`github.com`
  （Media3/FFmpeg 源码）、`ffmpeg.org` 均可达；但 `sdkmanager --list`
  在本机曾因代理隧道抛 `NoSuchElementException`，优先用方式 B。
- 磁盘：145GB 空闲，FFmpeg 源码 + 构建产物约 1–2GB，够用。
- 离线构建：模块的 Java 依赖（media3-decoder/exoplayer 1.5.1、
  annotation 1.9.1、checker-qual 3.42.0）都在
  `~/workspace/android-toolchain/local-maven`，Gradle `--offline`
  可解；NDK/CMake/FFmpeg 源码须先按上面步骤联网取好，
  取好后构建本身不需要联网。

## 许可证

见同目录 `FFMPEG-合规说明.md`：FFmpeg 6.0 走 LGPL-2.1，
构建时不开 `--enable-gpl`/`--enable-nonfree`，只开 mp3 解码器；
与本工程 GPL-3.0 不冲突。
