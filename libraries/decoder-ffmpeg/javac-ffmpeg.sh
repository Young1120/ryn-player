#!/bin/bash
# 手工编译 decoder-ffmpeg 的 Java 源码（绕过 Gradle Worker Daemon）。
#
# 背景：本机构建环境的 loopback 被拦截，Gradle Worker Daemon 与主进程
# 之间的 socket 必然损坏（MessageIOException / Could not read message），
# AGP 的 compile*JavaWithJavac 任务每次都在这一步失败；Kotlin 编译走
# 进程内策略不受影响。Java 文件只有 6 个（785 行），直接用 javac 编，
# 产物写到 AGP 期望的 intermediates/javac/<variant>/classes 目录，
# 下游打包任务（bundleLibCompileToJar*）直接取用。
#
# 用法：./javac-ffmpeg.sh [release|debug]（默认 release）
# 环境变量：JAVA_HOME、ANDROID_HOME（工程构建配方里已设置）。
set -eu
VARIANT="${1:-release}"
MODULE_DIR="$(cd "$(dirname "$0")" && pwd)"
MAVEN="${MAVEN_REPO:-$HOME/workspace/android-toolchain/local-maven}"
ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/android-sdk}"
CP_DIR="$MODULE_DIR/build/tmp/ffmpeg-javac-cp"
# AGP 8 的 JavaCompile 目的地是 intermediates/javac/<variant>/
# compile<Variant>JavaWithJavac/classes，不是 intermediates/javac/<variant>/classes。
if [ "$VARIANT" = "release" ]; then TASK_DIR="compileReleaseJavaWithJavac"; else TASK_DIR="compileDebugJavaWithJavac"; fi
OUT_DIR="$MODULE_DIR/build/intermediates/javac/$VARIANT/$TASK_DIR/classes"

rm -rf "$CP_DIR" "$OUT_DIR"
mkdir -p "$CP_DIR" "$OUT_DIR"

# AAR 里取 classes.jar（只取编译这 6 个文件需要的传递依赖）
for a in media3-common media3-decoder media3-exoplayer media3-extractor media3-datasource media3-database media3-container; do
    unzip -o -q "$MAVEN/androidx/media3/$a/1.5.1/$a-1.5.1.aar" classes.jar -d "$CP_DIR/$a"
    cp "$CP_DIR/$a/classes.jar" "$CP_DIR/$a.jar"
done
cp "$MAVEN/androidx/annotation/annotation-jvm/1.9.1/annotation-jvm-1.9.1.jar" "$CP_DIR/"
cp "$MAVEN/org/checkerframework/checker-qual/3.42.0/checker-qual-3.42.0.jar" "$CP_DIR/"
cp "$MAVEN/com/google/guava/guava/33.3.1-android/guava-33.3.1-android.jar" "$CP_DIR/"
cp "$MAVEN/com/google/guava/listenablefuture/1.0/listenablefuture-1.0.jar" "$CP_DIR/"
cp "$MAVEN/com/google/guava/failureaccess/1.0.2/failureaccess-1.0.2.jar" "$CP_DIR/"
cp "$MAVEN/org/jetbrains/kotlin/kotlin-stdlib/2.1.20/kotlin-stdlib-2.1.20.jar" "$CP_DIR/"

CP="$(ls "$CP_DIR"/*.jar | tr '\n' ':')$ANDROID_HOME/platforms/android-35/android.jar"
# 注意：不要用 local-maven 里的 annotation-1.9.1.jar，那是 Kotlin
# multiplatform 元数据包，没有 JVM 类；必须用 annotation-jvm-1.9.1.jar。
"$JAVA_HOME/bin/javac" -source 17 -target 17 -cp "$CP" -d "$OUT_DIR" \
    "$MODULE_DIR"/src/main/java/androidx/media3/decoder/ffmpeg/*.java
echo "javac $VARIANT 完成：$(find "$OUT_DIR" -name '*.class' | wc -l) 个类 -> $OUT_DIR"
