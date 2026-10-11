plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

kotlin {
    // iOS-only spike：本机无 Android SDK，严禁 androidTarget。
    // iosArm64/iosSimulatorArm64 为验收双 target；macosArm64 供本机直跑实测
    //（DB 建表 / Koin resolve / 同步读全链在真原生进程里取证据）。
    iosArm64()
    listOf(iosSimulatorArm64(), macosArm64()).forEach { target ->
        target.binaries.executable {
            entryPoint = "meow.meowsync.didb.main"
        }
    }
    // 默认层级模板自动产生 appleMain（ios+macos 共同父源集）承载三 target 共享实现。

    sourceSets {
        commonMain.dependencies {
            implementation(libs.androidx.room.runtime)
            implementation(libs.androidx.sqlite.bundled)
            implementation(libs.koin.core)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

// Room KMP：KSP 依赖按 target 逐一挂接（官方 KMP 装配形态）——
// 每个 target 的 ksp<Target> 处理 common+platform 源，生成 *Impl 与
// AppDatabaseConstructor actual（Kotlin codegen，原生可编）。
dependencies {
    add("kspIosArm64", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
    add("kspMacosArm64", libs.androidx.room.compiler)
}

ksp {
    // 非 JVM target 上 Room 必须生成 Kotlin 而非 Java 源（2.7.x 对 KSP 已默认，
    // 显式钉住防默认值漂移）。
    arg("room.generateKotlin", "true")
}

room {
    // 对齐 Android 侧 exportSchema=false 时本目录不落文件；仅登记位置。
    schemaDirectory("$projectDir/schemas")
}
