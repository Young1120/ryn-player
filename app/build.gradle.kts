import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ryn.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    // 分发维度：仓库只保留 public 公开版（无默认源）。
    // 注意：不用 buildConfigField（BuildConfig 分发曾触发 Worker Daemon 连接失败），
    // 分发标记改放 flavor 源码集的 AppDistribution.kt（与 AppFlavor.kt 同模式）。
    flavorDimensions += "device"
    flavorDimensions += "distribution"
    productFlavors {
        create("public") {
            dimension = "distribution"
        }
        create("tv") {
            dimension = "device"
            applicationId = "com.ryn.tv"
            // 约定：TV / 手机双端版本号同步升版，两 flavor 保持一致（当前 1.0.6 / 42）
            versionCode = 42
            versionName = "1.0.6"
        }
        create("phone") {
            dimension = "device"
            applicationId = "com.ryn.app"
            // 约定：TV / 手机双端版本号同步升版，两 flavor 的 versionCode/versionName 保持一致
            versionCode = 42
            versionName = "1.0.6"
        }
    }

    defaultConfig {
        minSdk = 23
        targetSdk = 35
        versionCode = 42
        versionName = "1.0.6"
        // 通用包：同时包含 32 位与 64 位 ARM native 库（Media3 等）
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    // release 签名信息放在工程外的 hidden_files/ryn-signing.properties，不进源码
    val signingPropsFile = rootProject.file("../hidden_files/ryn-signing.properties")
    val signingProps = Properties()
    if (signingPropsFile.exists()) {
        signingPropsFile.inputStream().use { signingProps.load(it) }
    }
    signingConfigs {
        if (signingPropsFile.exists()) {
            create("release") {
                // 配置文件存在但缺 key 时直接报清缺哪项：否则
                // rootProject.file(getProperty(null)) 在配置阶段抛不直观的异常
                val missingKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
                    .filter { signingProps.getProperty(it).isNullOrBlank() }
                if (missingKeys.isNotEmpty()) {
                    throw IllegalStateException(
                        "hidden_files/ryn-signing.properties 缺少配置项：" +
                            missingKeys.joinToString("、") + "，release 签名无法配置"
                    )
                }
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            if (signingPropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.6")
    implementation("androidx.tv:tv-material:1.0.0")
    implementation("androidx.tv:tv-foundation:1.0.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    val media3 = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-rtsp:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-datasource:$media3")
    implementation("androidx.media3:media3-datasource-rtmp:$media3")
    implementation("androidx.media3:media3-exoplayer-smoothstreaming:$media3")
    // Media3 FFmpeg 音频扩展（本工程内引入的 1.5.1 源码模块，
    // libraries/decoder-ffmpeg）：只开 mp3 解码器，MP2 软解兜底用。
    // 没编出原生库时模块仍能编译，运行时 FfmpegLibrary.isAvailable()
    // 为 false，MP2 走老路，不崩溃。
    implementation(project(":decoder-ffmpeg"))

    implementation("io.coil-kt:coil-compose:2.7.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// 固定主要依赖版本，避免传递依赖把版本抬到与 compileSdk/Kotlin 不匹配的新版
configurations.all {
    resolutionStrategy {
        force(
            "androidx.compose.ui:ui:1.7.6",
            "androidx.compose.ui:ui-android:1.7.6",
            "androidx.compose.ui:ui-graphics:1.7.6",
            "androidx.compose.ui:ui-graphics-android:1.7.6",
            "androidx.compose.ui:ui-text:1.7.6",
            "androidx.compose.ui:ui-text-android:1.7.6",
            "androidx.compose.ui:ui-unit:1.7.6",
            "androidx.compose.ui:ui-unit-android:1.7.6",
            "androidx.compose.ui:ui-geometry:1.7.6",
            "androidx.compose.ui:ui-geometry-android:1.7.6",
            "androidx.compose.ui:ui-util:1.7.6",
            "androidx.compose.ui:ui-util-android:1.7.6",
            "androidx.compose.foundation:foundation:1.7.6",
            "androidx.compose.foundation:foundation-android:1.7.6",
            "androidx.compose.foundation:foundation-layout:1.7.6",
            "androidx.compose.foundation:foundation-layout-android:1.7.6",
            "androidx.compose.material3:material3:1.3.1",
            "androidx.compose.material3:material3-android:1.3.1",
            "androidx.compose.animation:animation:1.7.6",
            "androidx.compose.animation:animation-android:1.7.6",
            "androidx.compose.animation:animation-core:1.7.6",
            "androidx.compose.animation:animation-core-android:1.7.6",
            "androidx.compose.runtime:runtime:1.7.6",
            "androidx.compose.runtime:runtime-android:1.7.6",
            "androidx.lifecycle:lifecycle-runtime-ktx:2.8.7",
            "androidx.lifecycle:lifecycle-runtime-ktx-android:2.8.7",
            "androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7",
            "androidx.lifecycle:lifecycle-viewmodel-compose-android:2.8.7",
            "org.jetbrains.kotlin:kotlin-stdlib:2.0.21"
        )
    }
}

// 本地分发扩展点：构建机本地的扩展脚本（不在仓库中）存在时应用，
// 由它注册额外的分发 flavor 与源码集；不存在时只编公开版。
// 扩展脚本与本地分发文件都在 ../hidden_files/personal-overlay/，见其 README。
val distributionExt = rootProject.file("../hidden_files/personal-overlay/overlay.gradle")
if (distributionExt.exists()) apply(from = distributionExt)
