// Ryn Player 引入的 Media3 FFmpeg 音频解码扩展（只用于 MP1/MP2/MP3 软解兜底）。
// 来源：androidx/media 仓库 1.5.1 标签下的 libraries/decoder_ffmpeg，
// Java/JNI 源码原样复制（Apache 2.0），只把构建文件由上游的 Groovy
// build.gradle 改写为本工程统一的 Kotlin DSL；上游构建文件依赖 media3
// 仓库自身的构建逻辑（common_library_config.gradle 与版本目录），
// 在本工程里无法直接复用，故依赖改写为 Maven 坐标（离线仓库已有 1.5.1）。
// 上游原文见 README-UPSTREAM.md；MP3 专用的构建步骤见 BUILD-MP3.md。
plugins {
    id("com.android.library")
}

android {
    namespace = "androidx.media3.decoder.ffmpeg"
    compileSdk = 35
    // 与 app 模块一致；不写则 AGP 默认要 34.0.0，本机只装了 35.0.0。
    buildToolsVersion = "35.0.0"
    // 本机只装了 NDK r26b（BUILD-MP3.md 要求版）；不写则 AGP 默认要 27.x。
    ndkVersion = "26.1.10909125"

    defaultConfig {
        minSdk = 23
        // 只出本工程要的两个 ARM 架构（与 app 的 abiFilters 一致）：
        // 创维电视与手机都是 ARM，x86/x86_64 的 FFmpeg 构建时间纯浪费。
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    // 原生构建只在 FFmpeg 源码已按 BUILD-MP3.md 建好时才启用
    // （上游同款条件判断）：没建 FFmpeg 时工程仍能正常编译打包，
    // 只是运行时 FfmpegLibrary.isAvailable() 为 false，MP2 走老路
    // （无声提示 + 视情况切线），不崩溃、不阻塞出包。
    if (project.file("src/main/jni/ffmpeg").exists()) {
        externalNativeBuild {
            cmake {
                path = file("src/main/jni/CMakeLists.txt")
                // 与 CMakeLists.txt 的 cmake_minimum_required 保持一致
                version = "3.21.0+"
            }
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 本机构建环境 loopback 被拦截，Gradle Worker Daemon 与主进程
    // 的 socket 必然损坏，AGP 的 compile*JavaWithJavac 每次都失败
    //（isFork=false 也绕不过，AGP 强制走 Worker API）。改手工 javac，
    // 见下面 afterEvaluate 的替换逻辑。
    // AGP 的编译任务在 afterEvaluate 之后才创建，配置期直接 named 会找不到。
    // 注意：不能只把编译任务跳过（onlyIf false）——任务被跳过时它的输出
    // 目录会被下游当成空，打包出的 classes.jar 只有 R.class。必须让任务
    // 本身执行、但执行内容换成手工 javac：清空 AGP 的编译动作（走 Worker
    // Daemon），换成 doLast 里跑 javac-ffmpeg.sh，产物仍写到任务声明的
    // 输出目录，下游打包与依赖消费都不用改。
    afterEvaluate {
        tasks.named<org.gradle.api.tasks.compile.JavaCompile>("compileReleaseJavaWithJavac") {
            actions.clear()
            doLast {
                project.exec {
                    workingDir = projectDir
                    commandLine("bash", "javac-ffmpeg.sh", "release")
                }
            }
        }
        tasks.named<org.gradle.api.tasks.compile.JavaCompile>("compileDebugJavaWithJavac") {
            actions.clear()
            doLast {
                project.exec {
                    workingDir = projectDir
                    commandLine("bash", "javac-ffmpeg.sh", "debug")
                }
            }
        }
    }
}

dependencies {
    // FfmpegAudioDecoder 继承 media3-decoder 的 SimpleDecoder
    implementation("androidx.media3:media3-decoder:1.5.1")
    // FfmpegAudioRenderer 继承 media3-exoplayer 的 DecoderAudioRenderer
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.annotation:annotation:1.9.1")
    // 只在编译期用（FfmpegLibrary 的 @MonotonicNonNull 注解）
    compileOnly("org.checkerframework:checker-qual:3.42.0")
}
