plugins {
    // 版本统一在 gradle/libs.versions.toml；此处仅声明 apply false
    // 供子模块 alias 引用同一插件类路径。
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinCompose) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.kotlinxSerialization) apply false
}
