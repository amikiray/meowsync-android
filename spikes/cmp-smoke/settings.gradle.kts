// S1 spike：自包含 CMP 骨架工程。不得被根工程 settings.gradle.kts include，
// 也不依赖根工程任何模块（自带 LF 化 gradlew 副本——根仓 gradlew 为 CRLF
// 不可直跑——wrapper 按 cwd 解析本工程）。
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "cmp-smoke"
include(":composeApp")
