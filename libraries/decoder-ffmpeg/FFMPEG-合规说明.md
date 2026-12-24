# FFmpeg 合规说明（LGPL）

## 用的什么

- FFmpeg **6.0**（`release/6.0` 分支），许可证 **LGPL-2.1-or-later**
  （`libavcodec`、`libavutil`、`libswresample` 均为 LGPL；FFmpeg
  整体按 LGPL 发行，只要构建时不开 GPL 组件）。
- Media3 decoder_ffmpeg 模块的 Java/JNI 包装代码：Apache 2.0
  （见 `README-UPSTREAM.md` 与各源码文件头）。

## 怎么保证还是 LGPL（没变成 GPL）

构建脚本（`build_ffmpeg_mp3.sh`，源自上游 `build_ffmpeg.sh`）
的公共选项是：

- `--disable-everything`：默认全关，只开明确列出的东西；
- `--enable-decoder=mp3`：只开 mp3 一个解码器；
- **没有** `--enable-gpl`，**没有** `--enable-nonfree`，
  **没有** `--enable-version3`；
- `--enable-swresample`：重采样库，LGPL；
- `--disable-avdevice --disable-avformat --disable-swscale
  --disable-postproc --disable-avfilter`：不需要的库全关。

mp3 解码器（MPEG 音频 Layer I/II/III）是 FFmpeg 自有实现，
不含第三方 GPL 代码。MP3 相关专利于 2017 年已全部过期，
不存在专利许可问题。

## 与本工程 GPL-3.0 的关系

Ryn Player 本工程是 GPL-3.0 开源（见工程根目录 `LICENSE`）。
LGPL 代码可以合进 GPL 工程（LGPL 明确允许按 GPL 再许可），
两者不冲突。FFmpeg 部分仍按 LGPL-2.1 保留其许可证声明，
不改写成 GPL。

## 形态与可替换性

- FFmpeg 以静态库（`libavcodec.a` 等）链接进一个独立的共享库
  `libffmpegJNI.so`，由 `FfmpegLibrary` 在运行时
  `System.loadLibrary("ffmpegJNI")` 动态加载；播放器其他部分
  不静态依赖 FFmpeg 符号。
- 合规义务：FFmpeg 源码获取方式写在 `BUILD-MP3.md`
  （`git clone --branch release/6.0 https://github.com/FFmpeg/FFmpeg.git`），
  构建脚本与配置（`build_ffmpeg_mp3.sh`、上游 `build_ffmpeg.sh`、
  `src/main/jni/CMakeLists.txt`）都在仓库里；需要自行替换
  FFmpeg 库的人按 `BUILD-MP3.md` 重编即可。
- APK 内已按工程约定排除 `META-INF/LGPL2.1` 的打包冲突
  （见 `app/build.gradle.kts` 的 `packaging.resources.excludes`），
  这只是打包去重，不影响许可证义务；FFmpeg 的许可证文本
  随源码仓库提供，不依赖 APK 内的 META-INF。

## 如果以后要加解码器

只加 LGPL 解码器（如 vorbis/opus/flac/aac/ac3/dca）仍合规；
加 `libx264`、`libx265` 这类 GPL 解码器会把 FFmpeg 部分变成 GPL，
须重新评估并改构建说明——不要悄悄加，先改这份说明。
