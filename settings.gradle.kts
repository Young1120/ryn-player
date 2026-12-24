pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "RynPlayer"
include(":app")
// Media3 FFmpeg 音频解码扩展（本工程内引入的 1.5.1 源码，见
// libraries/decoder-ffmpeg/BUILD-MP3.md）：只用于 MP1/MP2/MP3 软解兜底。
include(":decoder-ffmpeg")
project(":decoder-ffmpeg").projectDir = File("libraries/decoder-ffmpeg")
