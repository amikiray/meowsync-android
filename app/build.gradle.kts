plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.meowsync"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.meowsync"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true    // BuildConfig.VERSION_NAME 供 User-Agent 头使用
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            excludes += "META-INF/{LICENSE,NOTICE,license,notice,ASL2.0,LGPL2.1}.txt*"
        }
    }
    lint { baseline = rootProject.file("lint-baseline.xml"); abortOnError = true }
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            // Hilt 版本死锁：≤2.57.x 内置的 kotlin-metadata-jvm 读不了 Kotlin 2.3 metadata，
            // ≥2.59 又强制 AGP 9 —— Kotlin 2.3 + AGP 8.13 下无可用 Hilt 版本，
            // 故将 Kotlin 2.3.21 产出的 class metadata 戳降写为 2.2.0 供旧读取器消费。
            // 存续期约束：本 flag 存在期间不得引入 Kotlin 2.3-only 语言特性
            // （嵌套 typealias、显式 backing field、return 表达式体等）——
            // 戳-内容错位会让老 reader 静默误读。
            // 解除路径：升 Hilt 2.58（AGP 8.x 兼容且原生读 2.3.0 metadata）或
            // Phase 1 DI 迁移（Hilt→Koin）任一发生即删本 flag；Kotlin 2.4+ 将不可钉 2.2.0。
            // （KMP 化后仅作用于 androidTarget JVM class metadata；commonMain/iOS klib
            // 不经 Hilt 读取链路，无需钉版。）
            freeCompilerArgs.add("-Xmetadata-version=2.2.0")
        }
    }
    compilerOptions {
        // expect/actual class 在本项目为有意使用（PlatformFile 等 T1 解耦层），
        // 显式 opt-in 抑制 Beta 警告
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    // T1：仅拉起编译（klib）；framework binaries/导出 留给 T6
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.okio)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
            implementation(libs.coroutines.core)
            implementation(libs.datastore.preferences)
            implementation(libs.room.runtime)
            implementation(libs.sqlite.bundled)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        // compose 编译器插件对所有 target 编译生效并要求 classpath 上存在 compose runtime；
        // iOS 侧以 CMP runtime 满足该检查（也正好是 Phase 1 UI 迁移的目标库）。
        // 不放 commonMain，避免与 androidx.compose.runtime 在 android classpath 上重类
        iosMain.dependencies {
            implementation(libs.compose.mp.runtime)
            implementation(libs.ktor.client.darwin)
        }
        androidUnitTest.dependencies {
            implementation(libs.ktor.client.mock)
        }
    }
}

// Android 侧依赖保持原有 AGP 配置（implementation/debugImplementation/testImplementation
// 照旧进 androidTarget 编译 classpath）；KSP 处理器在 KMP 下走 target 限定配置 kspAndroid。
dependencies {
    add("kspAndroid", libs.hilt.compiler)
    add("kspAndroid", libs.room.compiler)
    add("kspIosArm64", libs.room.compiler)
    add("kspIosSimulatorArm64", libs.room.compiler)

    // ktor-client-okhttp 3.6.0 传递要求 okhttp 5.5.0，其 aar metadata
    // minCompileSdk=37 超出 AGP 8.13.0 上限（36）；钉回 5.3.2（minCompileSdk=1，
    // 与 ktor 编译基线同 okhttp5 族，catalog 内 okhttp3 家族已对齐该版本）。
    // AGP 支持 compileSdk≥37 后可摘除本钉版并升级 okhttp 至 5.5.x。
    constraints {
        implementation("com.squareup.okhttp3:okhttp") {
            version { strictly("5.3.2") }
        }
    }

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.navigation.compose)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.hilt.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.common)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.datastore.preferences)
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okhttp.logging)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
}

ksp {
    // 非 JVM target 上 Room 必须生成 Kotlin 而非 Java 源（2.7.x 对 KSP 已默认，
    // 显式钉住防默认值漂移）。
    arg("room.generateKotlin", "true")
}

room {
    // 对齐 AppDatabase exportSchema=false：本目录不落文件，仅登记位置。
    schemaDirectory("$projectDir/schemas")
}
