import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

val localSigningProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use(::load)
}
fun signingProp(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: localSigningProps.getProperty(name)?.takeIf { it.isNotBlank() }

val releaseKeystoreFile = signingProp("KEYSTORE_PATH")
    ?.let(::file)
    ?.takeIf { it.isFile }
val releaseStorePassword = signingProp("KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp("KEY_ALIAS")
val releaseKeyPassword = signingProp("KEY_PASSWORD")
val hasReleaseSigning = releaseKeystoreFile != null &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null
val requireReleaseSigning = providers.gradleProperty("requireReleaseSigning")
    .orNull?.equals("true", ignoreCase = true) == true
if (requireReleaseSigning && !hasReleaseSigning) {
    throw GradleException(
        "Release signing required (-PrequireReleaseSigning=true) but keystore credentials or file are missing.",
    )
}
val appVersionCode = providers.gradleProperty("releaseVersionCode")
    .orNull?.takeIf { it.isNotBlank() }
    ?.let { raw ->
        raw.toIntOrNull()?.takeIf { it > 0 }
            ?: throw GradleException("Invalid -PreleaseVersionCode=$raw (must be a positive integer)")
    }
    ?: 2
val appVersionName = providers.gradleProperty("releaseVersionName")
    .orNull?.takeIf { it.isNotBlank() }
    ?: "0.1.1"

android {
    namespace = "io.github.aimkiray.meowsync"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.aimkiray.meowsync"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        ndk {
            abiFilters += "arm64-v8a"
        }
    }
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    buildTypes {
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    testOptions {
        // 纯 JVM 钉测构造真 OkHttpClient/MockWebServer 会触达 android.jar
        // stub（OkHttp Platform.isAndroid→Log.isLoggable）——不豁免即
        // "not mocked" RuntimeException（StreamPrefetcherTest 等）。
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    compilerOptions {
        // expect/actual class 在本项目为有意使用（PlatformFile 等 T1 解耦层），
        // 显式 opt-in 抑制 Beta 警告
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    // T6e：iOS 壳接入——两 ios target 各产静态 framework `MeowSync`
    //（baseName 与根仓 iosApp/ 工程 FRAMEWORK_SEARCH_PATHS/OTHER_LDFLAGS
    // 引用一致；isStatic=true 免动态库 embed&sign 链，对齐 cmp-smoke spike
    // 实证形态。framework 产物路径 app/build/xcode-frameworks/<cfg>/<sdk>）。
    listOf(
        iosArm64(),
        iosSimulatorArm64(),
    ).forEach {
        it.binaries.framework {
            baseName = "MeowSync"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.okio)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
            // Ktor Logging 插件——对齐原 okhttp 链 HttpLoggingInterceptor(BASIC)
            // 的 DEBUG 请求行日志（开关由平台层注入，见 MeowSyncClientConfig）
            implementation(libs.ktor.client.logging)
            implementation(libs.coroutines.core)
            implementation(libs.datastore.preferences)
            implementation(libs.room.runtime)
            implementation(libs.sqlite.bundled)
            // T5：koin-core 进 commonMain 为 T6 common DI 图铺路（本轮无 common 装配）
            implementation(libs.koin.core)
            // T6c：ViewModel/viewModelScope/SavedStateHandle 进 commonMain
            //（lifecycle 2.9.x 本即 KMP artifact；import 面零改）
            implementation(libs.lifecycle.viewmodel)
            implementation(libs.lifecycle.viewmodel.savedstate)
            // T6a：CMP UI 栈入 commonMain（ui/pixel+ui/theme 迁移目标面）。
            // android 变体透传到 androidx.compose 同名 artifact（包名不变、
            // 无重类），androidMain 的 BOM 系显式声明继续共存；iOS 落到
            // CMP/Skiko 实现。uiToolingPreview 仅供 common @Preview 注解面。
            implementation(libs.compose.mp.runtime)
            implementation(libs.compose.mp.ui)
            implementation(libs.compose.mp.foundation)
            implementation(libs.compose.mp.material3)
            implementation(libs.compose.mp.components.resources)
            implementation(libs.compose.mp.components.ui.tooling.preview)
            // T6b：ui/components 入 commonMain——coil3 本为 KMP artifact，仅取
            // compose 集成层（AsyncImage/LocalPlatformContext）；网络后端不入
            // common：Android 续用 okhttp（见下），iOS 由 iosMain ktor3 供。
            implementation(libs.coil.compose)
            // T6d：导航/DI 跨端依赖预置（供后续屏幕迁移消费，本轮无消费方）。
            // navigation-compose 走 JetBrains fork（android 透传 androidx
            // navigation-compose:2.9.4——与 androidMain 既有 pin 逐字对齐）；
            // ui-backhandler 提供 common BackHandler（androidx.activity 无 KMP
            // 产物；navigationevent 只落 common/ios 不触红线——见 toml）；
            // lifecycle-runtime-compose androidx 坐标本即 KMP artifact
            //（collectAsStateWithLifecycle common 可用）；
            // koin-compose-viewmodel 供 common 侧 org.koin.compose.viewmodel.koinViewModel，
            // 其 android 变体传递 androidx.activity:activity-compose:1.12.4
            //（minCompileSdk36）仍由下方 implementation 约束钉回 1.10.1。
            implementation(libs.navigation.compose.jb)
            implementation(libs.ui.backhandler)
            implementation(libs.lifecycle.runtime.compose)
            implementation(libs.koin.compose.viewmodel)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            implementation(libs.koin.android)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
            // T6b：iOS 侧 AsyncImage 的 http(s) fetcher——ktor3 线复用仓内
            // ktor-client-darwin 引擎；Android 不走此件（okhttp 单后端）。
            implementation(libs.coil.network.ktor3)
        }
        androidUnitTest.dependencies {
            implementation(libs.ktor.client.mock)
        }
        // W3 测试基建：commonTest 承载 QueueOpsTest/QueueManagerTest 等纯 Kotlin
        // 用例（kotlin.test 在 android target 自动映射 JUnit runner；native 侧
        // 走 K/N test framework——iosTest 仅需 kotlin("test")）。
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
        iosTest.dependencies {
            implementation(kotlin("test"))
            // R-iOS-2：MockEngine 注入引擎侧异常钉传输层取消豁免记账
            //（DarwinHttpRequestException 公开构造 + NSError 可合成，免真 NSURLSession）
            implementation(libs.ktor.client.mock)
        }
    }
}

// T6a：CMP Res 类包名钉住（对齐 spike 做法），生成物为
// `io.github.aimkiray.meowsync.generated.resources.Res`，commonMain 以 `Res.font.*` 引用。
compose.resources {
    packageOfResClass = "io.github.aimkiray.meowsync.generated.resources"
}

// Android 侧依赖保持原有 AGP 配置（implementation/debugImplementation/testImplementation
// 照旧进 androidTarget 编译 classpath）；KSP 处理器在 KMP 下走 target 限定配置 kspAndroid。
dependencies {
    add("kspAndroid", libs.room.compiler)
    add("kspIosArm64", libs.room.compiler)
    add("kspIosSimulatorArm64", libs.room.compiler)

    // ktor-client-okhttp 3.6.0 传递要求 okhttp 5.5.0，其 aar metadata
    // minCompileSdk=37 超出 AGP 8.13.0 上限（36）；钉回 5.3.2（minCompileSdk=1，
    // 与 ktor 编译基线同 okhttp5 族，catalog 内 okhttp3 家族已对齐该版本）。
    // AGP 支持 compileSdk≥37 后可摘除本钉版并升级 okhttp 至 5.5.x。
    // koin 4.2.2 传递要求 androidx.activity 1.12.4（minCompileSdk=36，
    // 本机 SDK 仅 android-35）——整族钉回 catalog 版本 1.10.1；
    // navigationevent 1.0.2 仅由 activity:1.12.4 传递，随钉版消失。
    // 升 compileSdk 36 后本约束可摘除。
    constraints {
        implementation("com.squareup.okhttp3:okhttp") {
            version { strictly("5.3.2") }
        }
        implementation("androidx.activity:activity") {
            version { strictly("1.10.1") }
        }
        implementation("androidx.activity:activity-ktx") {
            version { strictly("1.10.1") }
        }
        implementation("androidx.activity:activity-compose") {
            version { strictly("1.10.1") }
        }
    }

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.navigation.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.common)
    implementation(libs.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.coil.network.okhttp)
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
