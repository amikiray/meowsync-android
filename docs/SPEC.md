# MeowSync Android 客户端技术规格书（Spec A）

- **目标仓库**：`/Users/meow/Code/meowsync-android`（新建独立仓库，当前为空）
- **产出物**：一份自包含实现规格。实现工程师**无需阅读** MeowSync 服务端源码即可施工。
- **架构参照**：Finamp（自托管 Jellyfin 播放器）。队列语义、播放器分层、离线优先思想以 Finamp 为蓝本；代码形态为 Kotlin + Compose Multiplatform + Media3（Android 侧 Jetpack Compose），而非 Flutter 移植。
- **固定技术栈（不可推翻）**：Kotlin Multiplatform（`androidTarget` + `iosArm64`/`iosSimulatorArm64`）、Compose Multiplatform 1.10.2（common UI）+ Android 侧 androidx Compose BOM 2025.09.00、Media3 ExoPlayer + `MediaSessionService`（Android 播放面）、Koin 4.2.2（KMP DI）、Room 2.7.2（KMP，KSP）、DataStore Preferences 1.1.7、Ktor 3.6.0（`ktor-client-okhttp` / `ktor-client-darwin`）+ kotlinx.serialization、Coil3 3.2.0、Navigation-Compose（JB fork 2.9.1 / androidx 2.9.4）、单 `:app` Gradle 模块（KMP 源集 `commonMain` / `main`(androidMain) / `iosMain`，iOS 壳为仓内 `iosApp/` Xcode 工程）、`minSdk 26`、`compileSdk 35`、`targetSdk 35`、包名 `io.github.aimkiray.meowsync`。
- **语言约定**：本文档字段名/接口名/路径用英文原文；叙述用中文。

---

## 0. 名词与全局约定

| 名词 | 含义 |
|---|---|
| base URL | 用户在设置里配置的服务端地址，形如 `http://192.168.1.5:3101`，**可以带路径前缀**（如 `http://nas.lan:3101/meowsync`）。所有 API 路径都拼接在 base URL 之后 |
| 轨迹（Track） | 单曲对象，id 形态多样：网易云数字 id、`bv_<bvid>[_pN]`、`yt_<videoId>`、`qq_<songmid>`、`file_<...>`（本地上传） |
| 服务端歌单（archives） | 服务端 SQLite 中持久化的歌单行（`/playlists`），含 `local_uploads` 伪歌单（上传资产库） |
| 用户歌单（library） | Web 端 localStorage `userPlaylists` 经 `playlist:<id>`/`lib:index` 同步下来的个人歌单库 |
| 解锁（unlock） | 服务端在 `song_url` 里对无版权/试听曲目执行的回退源解析（pyncmd→youtube 链），客户端只消费结果 |
| vault URL | `/audio-proxy/t/<token>` 形态的服务端代理凭据化地址，GET 免鉴权 |

约定：除特别说明，所有 JSON 响应第一层必有 `code` 字段（`200` 为成功），HTTP 状态码与 `code` 同步。所有 `id` 类字段在传输上可能是数字或字符串，**客户端一律按 String 解码**（见 §5.4 自定义序列化器）。

---

## 1. 产品范围

### 1.1 核心场景

MeowSync Android 是自建 MeowSync 服务的原生 Android 播放器客户端：

1. 配置服务端地址 → 登录（或开放部署免登录）→ 浏览歌单/搜索 → 播放。
2. 后台播放、媒体通知、蓝牙/线控、音频焦点、队列管理（Previous / Next Up / Main Queue、乱序、循环）。
3. 下载到本地（音频 + 封面 + 歌词三件式工件），离线优先播放。
4. 同步：拉取 Web 端的歌单库、播放历史等 LWW 数据；只推「歌单删除墓碑」与 `lib:index`。

### 1.2 非目标（明确不做）

- Android Auto / 车机专属界面
- 远端控制 WebSocket（`/remote` 面不接入）
- Bilibili / YouTube 导入入口（`POST /uploads`、import UI、`/bilibili/favlist` 等不实现；但**既有曲目的 provider 播放要支持**，即歌单里已有的 `bv_`/`yt_`/`qq_`/`file_` 曲目可播）
- QQ 搜索/歌单导入（`/qq/search`、`/qq/playlist` 不使用）
- 上传（`/uploads` POST/DELETE 不实现；`local_uploads` 歌单的**读取与播放**要做）
- AI 生成/对话类功能不实现；但 **AI 歌词翻译已实现**：`GET /ai/status`（能力探测）+ `POST /ai/lyric-translate`（歌词屏后处理；端点见 §4.12）
- 歌词对齐人工入口 `/lyric-align`、服务端配置面 `/settings` 不实现（本端无写口；`RequestPolicies` 仅保留路径段以做写保护/超时判定）
- **`/match` 不是非目标**：UGC 曲词源绑定读写已实现——`GET /match/state`（读口幂等）+ `POST /match/retry`（重试匹配，最坏 ~55s；端点见 §4.12）
- 服务端下载队列管理（`/downloads` POST/队列路由不实现；仅用 `GET /downloads/songs/:songId/file` 读取 `file_` 工件，以及 `DELETE /downloads/local/mirror/:localId` 清理服务端镜像副本）

### 1.3 可用但未做显式 UI 的端点

以下端点在契约白名单内、规格中给出签名，v1 无专属界面：`/toplist`、`/album`、`/artists`、`/banner`、`/personalized`、`/check_music`、`/song_url_v1`、`/lyric_new`、`/song-meta`（歌词偏移校准，歌词屏可选挂载）、`/qq/status`（用于 VIP 可播判定）。

---

## 2. 技术栈与版本矩阵

**实况（以 HEAD `gradle/libs.versions.toml` / `app/build.gradle.kts` 为准）**：Kotlin Multiplatform 单 `:app` 模块双平台（Android + iOS），common UI 走 Compose Multiplatform，网络走 Ktor，DI 走 Koin。**Retrofit / Hilt / 单平台 Android 栈已废弃（见本节末表），勿照旧稿施工。**

选择原则：与 `compileSdk 35` 时代兼容的稳定版组合（新版依赖声明的 `minCompileSdk` 仍 ≤35，验证依据：`media3 1.8.0` 的 aar-metadata `minCompileSdk=35`；CMP 1.12.x 的 android 变体要求 compileSdk 37，故 CMP 锁 1.10.2；Ktor 3.6.0 传递的 okhttp 5.5.0 要求 compileSdk 37，故 okhttp 钉 5.3.2）。**若个别依赖报 `requires compileSdk ≥ 36`，禁止上调 compileSdk，改为下调该依赖到「发布时 compileSdk=35」的最近版本。**

| 组件 | 版本 | 说明 |
|---|---|---|
| Gradle wrapper | **8.14.3** | `gradle/wrapper/gradle-wrapper.properties`（AGP 8.x 不支持 Gradle 9 运行时） |
| Android Gradle Plugin | **8.13.0** | `com.android.application`；AGP 8 系末班车，最低要求 Gradle 8.13 |
| Kotlin | **2.3.21** | `org.jetbrains.kotlin.multiplatform`（无 `kotlin.android` 单栈插件） |
| Compose Multiplatform | **1.10.2** | `org.jetbrains.compose`；runtime/ui/foundation/material3 进 `commonMain` |
| CMP Material3 | **1.9.0** | `org.jetbrains.compose.material3:material3`（独立于 CMP 的版本线） |
| Compose BOM（Android 侧） | **2025.09.00** | `androidx.compose:compose-bom`，与 CMP 的 android 变体共存 |
| Compose compiler plugin | 随 Kotlin | `org.jetbrains.kotlin.plugin.compose`（Kotlin 2.x 起与语言同版） |
| kotlinx-serialization plugin | 随 Kotlin | `org.jetbrains.kotlin.plugin.serialization` |
| KSP | **2.3.12** | Room 处理器按 target 限定：`kspAndroid`/`kspIosArm64`/`kspIosSimulatorArm64` |
| Room | **2.7.2** | KMP 运行时 `room-runtime`/`room-ktx`；`androidx.room` Gradle 插件生成 schema |
| SQLite（KMP） | **2.5.2** | `androidx.sqlite:sqlite-bundled`（iOS/native 驱动） |
| Ktor | **3.6.0** | common：`client-core`/`content-negotiation`/`logging`；android：`client-okhttp`；iOS：`client-darwin` |
| Koin | **4.2.2** | `koin-core`(common) + `koin-android`/`koin-androidx-compose`/`koin-compose-viewmodel` |
| Media3 | **1.8.0** | `media3-exoplayer`、`media3-session`、`media3-datasource-okhttp`、`media3-common`（仅 Android 播放面） |
| OkHttp | **5.3.2** | Android 传输/Coil/ExoPlayer 共用；`constraints` 严格钉版（Ktor 3.6 传递 5.5.0 触 compileSdk 37 红线，见 §3.4） |
| Navigation | **2.9.4 / 2.9.1** | `androidx.navigation:navigation-compose`（androidMain）+ JB fork `org.jetbrains.androidx.navigation:navigation-compose`（common） |
| DataStore | **1.1.7** | `datastore-preferences`（KMP） |
| kotlinx-serialization-json | **1.9.0** | |
| kotlinx-coroutines | **1.10.2** | `core`(common) + `android` + `test` |
| Coil3 | **3.2.0** | `coil-compose`(common) + `coil-network-okhttp`(android) + `coil-network-ktor3`(iOS) |
| Lifecycle | **2.9.4** | `lifecycle-viewmodel`/`viewmodel-savedstate`/`runtime-compose`（KMP artifact） |
| activity-compose | **1.10.1** | `constraints` 钉版（Koin 传递请求 1.12.4 触 compileSdk 36 红线） |
| core-ktx | **1.16.0** | |
| JUnit | **4.13.2** | JVM 单测框架 |
| Turbine | **1.2.1** | Flow 测试 |
| Robolectric | **4.14.1** | JVM 侧重 Android 依赖测试 |
| OkHttp MockWebServer | **5.3.2** | API 层测试（随 okhttp 版本） |

**已废弃（勿照抄旧稿）**：

| 已废弃方案 | 替代方案 | 漂移依据 |
|---|---|---|
| Retrofit 3.0.0 + `converter-kotlinx-serialization` | `MeowSyncApi` 纯 Kotlin 接口 + `KtorMeowSyncApi`（§6.5）；base URL 由传输插件重写（§6.7） | app 源码零 Retrofit 调用/零注解（`MeowSyncApi.kt:29-36`）；catalog 坐标残留但仅挂在 Android classpath |
| Hilt 2.57.2（KSP）+ `hilt-navigation-compose` | Koin 4.2.2：`startKoin { modules(...) }` + `by inject()` / `koinViewModel()`（§3.6） | `app/src/**` 无 `@HiltAndroidApp`/`@AndroidEntryPoint`/`hiltViewModel`；`MeowSyncApp.kt:31-42` |
| OkHttp 4.12.0 | OkHttp 5.3.2（Ktor 3.6 同族；5.5.0 触 compileSdk 37 红线） | `libs.versions.toml` `okhttp = "5.3.2"` |
| 单平台 Android `app` 模块（`src/main` + `src/test`） | KMP 单 `:app` 模块：`commonMain`/`commonTest` + `main`(androidMain)/`test` + `iosMain`/`iosTest` + `iosApp/` Xcode 壳 | `app/build.gradle.kts:46-69` `androidTarget()` + `iosArm64()`/`iosSimulatorArm64()` |

> 版本号写进 `gradle/libs.versions.toml`，implementation 侧只用 catalog 引用。首次 `assembleDebug` 若出现 `AarMetadata`/compileSdk 校验错误，按上表脚注规则降依赖版本，不改 SDK 号。

---

## 3. 工程骨架

### 3.1 目录树

```text
meowsync-android/
├── settings.gradle.kts                  # include(":app")（内容见 §3.2）
├── build.gradle.kts                     # 根构建脚本：plugin alias + apply false（含 kotlin.multiplatform）
├── gradle.properties
├── lint-baseline.xml                    # 由 ./gradlew lintDebug 生成后提交
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/gradle-wrapper.properties
├── gradlew / gradlew.bat                # wrapper 产物
├── iosApp/                              # iOS 壳（Xcode 工程；SwiftUI 托管 MainViewController()）
│   ├── iosApp.xcodeproj/
│   └── iosApp/{iOSApp.swift, Info.plist, PrivacyInfo.xcprivacy, Assets.xcassets/}
├── spikes/                              # 选型取证工程（cmp-smoke、di-db）——不参与 :app 构建
├── tools/                               # 仓内校验脚本
├── docs/                                # 规格与取证文档
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/
        ├── commonMain/kotlin/io/github/aimkiray/meowsync/…   # 跨端业务/网络/模型/UI（见 §17 文件权属表）
        ├── commonMain/composeResources/                      # CMP 资源（Res 类）
        ├── commonTest/kotlin/io/github/aimkiray/meowsync/…   # 跨端可测用例（映射 JVM / K-N 测试）
        ├── androidMain/AndroidManifest.xml                   # Android 清单（androidMain 源集，§3.5）
        ├── main/java/io/github/aimkiray/meowsync/…           # Android 实现（AGP main 源集＝androidMain 变体）
        ├── main/res/, main/assets/                           # Android 资源
        ├── test/java/io/github/aimkiray/meowsync/…           # Android JVM 单测（`testDebugUnitTest`，§15）
        ├── debug/java/io/github/aimkiray/meowsync/…          # debug-only（PixelGallery）
        ├── iosMain/kotlin/io/github/aimkiray/meowsync/…      # iOS actual 实现 + MainViewController
        └── iosTest/kotlin/io/github/aimkiray/meowsync/…      # iOS 用例（`iosSimulatorArm64Test`）
```

### 3.2 `settings.gradle.kts`

```kotlin
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "meowsync-android"
include(":app")
```

### 3.3 `libs.versions.toml`（节选关键 alias）

```toml
[versions]
agp = "8.13.0"
kotlin = "2.3.21"
ksp = "2.3.12"
composeMultiplatform = "1.10.2"
composeMaterial3 = "1.9.0"
composeBom = "2025.09.00"
koin = "4.2.2"
ktor = "3.6.0"
media3 = "1.8.0"
room = "2.7.2"
sqlite = "2.5.2"
okhttp = "5.3.2"
navigation = "2.9.4"
navigationComposeJb = "2.9.1"
uiBackhandler = "1.10.2"
datastore = "1.1.7"
kotlinxSerialization = "1.9.0"
coroutines = "1.10.2"
coil = "3.2.0"
lifecycle = "2.9.4"
activityCompose = "1.10.1"
coreKtx = "1.16.0"
junit = "4.13.2"
turbine = "1.2.1"
robolectric = "4.14.1"
okio = "3.10.2"

[libraries]
# ── commonMain（跨端）──
compose-mp-runtime = { module = "org.jetbrains.compose.runtime:runtime", version.ref = "composeMultiplatform" }
compose-mp-ui = { module = "org.jetbrains.compose.ui:ui", version.ref = "composeMultiplatform" }
compose-mp-foundation = { module = "org.jetbrains.compose.foundation:foundation", version.ref = "composeMultiplatform" }
compose-mp-material3 = { module = "org.jetbrains.compose.material3:material3", version.ref = "composeMaterial3" }
compose-mp-components-resources = { module = "org.jetbrains.compose.components:components-resources", version.ref = "composeMultiplatform" }
ktor-client-core = { module = "io.ktor:ktor-client-core", version.ref = "ktor" }
ktor-client-content-negotiation = { module = "io.ktor:ktor-client-content-negotiation", version.ref = "ktor" }
ktor-serialization-kotlinx-json = { module = "io.ktor:ktor-serialization-kotlinx-json", version.ref = "ktor" }
ktor-client-logging = { module = "io.ktor:ktor-client-logging", version.ref = "ktor" }
koin-core = { module = "io.insert-koin:koin-core", version.ref = "koin" }
koin-compose-viewmodel = { module = "io.insert-koin:koin-compose-viewmodel", version.ref = "koin" }
room-runtime = { module = "androidx.room:room-runtime", version.ref = "room" }
sqlite-bundled = { module = "androidx.sqlite:sqlite-bundled", version.ref = "sqlite" }
lifecycle-viewmodel = { module = "androidx.lifecycle:lifecycle-viewmodel", version.ref = "lifecycle" }
lifecycle-viewmodel-savedstate = { module = "androidx.lifecycle:lifecycle-viewmodel-savedstate", version.ref = "lifecycle" }
lifecycle-runtime-compose = { module = "androidx.lifecycle:lifecycle-runtime-compose", version.ref = "lifecycle" }
navigation-compose-jb = { module = "org.jetbrains.androidx.navigation:navigation-compose", version.ref = "navigationComposeJb" }
ui-backhandler = { module = "org.jetbrains.compose.ui:ui-backhandler", version.ref = "uiBackhandler" }
coil-compose = { module = "io.coil-kt.coil3:coil-compose", version.ref = "coil" }
datastore-preferences = { module = "androidx.datastore:datastore-preferences", version.ref = "datastore" }
kotlinx-serialization-json = { module = "org.jetbrains.kotlinx:kotlinx-serialization-json", version.ref = "kotlinxSerialization" }
coroutines-core = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-core", version.ref = "coroutines" }
okio = { module = "com.squareup.okio:okio", version.ref = "okio" }
# ── androidMain ──
ktor-client-okhttp = { module = "io.ktor:ktor-client-okhttp", version.ref = "ktor" }
koin-android = { module = "io.insert-koin:koin-android", version.ref = "koin" }
koin-androidx-compose = { module = "io.insert-koin:koin-androidx-compose", version.ref = "koin" }
media3-exoplayer = { module = "androidx.media3:media3-exoplayer", version.ref = "media3" }
media3-session = { module = "androidx.media3:media3-session", version.ref = "media3" }
media3-datasource-okhttp = { module = "androidx.media3:media3-datasource-okhttp", version.ref = "media3" }
media3-common = { module = "androidx.media3:media3-common", version.ref = "media3" }
navigation-compose = { module = "androidx.navigation:navigation-compose", version.ref = "navigation" }
compose-bom = { module = "androidx.compose:compose-bom", version.ref = "composeBom" }
compose-ui = { module = "androidx.compose.ui:ui" }
compose-material3 = { module = "androidx.compose.material3:material3" }
activity-compose = { module = "androidx.activity:activity-compose", version.ref = "activityCompose" }
core-ktx = { module = "androidx.core:core-ktx", version.ref = "coreKtx" }
coil-network-okhttp = { module = "io.coil-kt.coil3:coil-network-okhttp", version.ref = "coil" }
okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
okhttp-logging = { module = "com.squareup.okhttp3:logging-interceptor", version.ref = "okhttp" }
coroutines-android = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-android", version.ref = "coroutines" }
# ── iosMain ──
ktor-client-darwin = { module = "io.ktor:ktor-client-darwin", version.ref = "ktor" }
coil-network-ktor3 = { module = "io.coil-kt.coil3:coil-network-ktor3", version.ref = "coil" }
# ── 测试 ──
junit = { module = "junit:junit", version.ref = "junit" }
coroutines-test = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-test", version.ref = "coroutines" }
turbine = { module = "app.cash.turbine:turbine", version.ref = "turbine" }
robolectric = { module = "org.robolectric:robolectric", version.ref = "robolectric" }
okhttp-mockwebserver = { module = "com.squareup.okhttp3:mockwebserver", version.ref = "okhttp" }
ktor-client-mock = { module = "io.ktor:ktor-client-mock", version.ref = "ktor" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-multiplatform = { id = "org.jetbrains.kotlin.multiplatform", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
compose-multiplatform = { id = "org.jetbrains.compose", version.ref = "composeMultiplatform" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
androidx-room = { id = "androidx.room", version.ref = "room" }
```

> 目录中仍余 `retrofit` / `retrofit-kotlinx` 坐标（挂在 Android classpath），但 `app/src/**` 零调用/零注解——**不得**据此恢复 Retrofit 方案；Hilt 坐标已整体移除。

### 3.4 `app/build.gradle.kts` 要点

```kotlin
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.multiplatform)     // KMP：androidTarget + 两个 ios target
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)    // org.jetbrains.compose
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

android {
    namespace = "io.github.aimkiray.meowsync"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.aimkiray.meowsync"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    buildFeatures { compose = true; buildConfig = true }   // BuildConfig.VERSION_NAME 供 UA
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { resources { excludes += "META-INF/{LICENSE,NOTICE,license,notice,ASL2.0,LGPL2.1}.txt*" } }
    lint { baseline = rootProject.file("lint-baseline.xml"); abortOnError = true }
    testOptions { unitTests.isReturnDefaultValues = true }   // 纯 JVM 构造真 OkHttpClient 不撞 android.jar stub
}

kotlin {
    androidTarget { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework { baseName = "MeowSync"; isStatic = true }   // iosApp 静态 framework
    }
    sourceSets {
        commonMain.dependencies {
            implementation(libs.ktor.client.core); implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json); implementation(libs.ktor.client.logging)
            implementation(libs.koin.core); implementation(libs.room.runtime); implementation(libs.sqlite.bundled)
            implementation(libs.compose.mp.runtime); implementation(libs.compose.mp.ui)
            implementation(libs.compose.mp.foundation); implementation(libs.compose.mp.material3)
            implementation(libs.navigation.compose.jb); implementation(libs.ui.backhandler)
            implementation(libs.koin.compose.viewmodel); implementation(libs.coil.compose)
            // + lifecycle-viewmodel(-savedstate)/runtime-compose、datastore-preferences、okio、coroutines-core、serialization-json
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp); implementation(libs.koin.android)
            implementation(libs.koin.androidx.compose)
        }
        iosMain.dependencies { implementation(libs.ktor.client.darwin); implementation(libs.coil.network.ktor3) }
        commonTest.dependencies { implementation(kotlin("test")); implementation(libs.coroutines.test) }
        iosTest.dependencies { implementation(kotlin("test")) }
    }
}

dependencies {
    // KMP 下 KSP 处理器按 target 限定（Room 2.7.x 对非 JVM target 生成 Kotlin 源）
    add("kspAndroid", libs.room.compiler)
    add("kspIosArm64", libs.room.compiler)
    add("kspIosSimulatorArm64", libs.room.compiler)

    // compileSdk 35 红线钉版（摘除条件：升 compileSdk 36/37 后）
    constraints {
        implementation("com.squareup.okhttp3:okhttp") { version { strictly("5.3.2") } }
        implementation("androidx.activity:activity") { version { strictly("1.10.1") } }
        implementation("androidx.activity:activity-ktx") { version { strictly("1.10.1") } }
        implementation("androidx.activity:activity-compose") { version { strictly("1.10.1") } }
    }

    // Android 侧 androidx/Media3/OkHttp 类路径照旧（AGP 配置进 androidTarget 编译）
    implementation(platform(libs.compose.bom))
    implementation(libs.media3.exoplayer); implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp); implementation(libs.media3.common)
    implementation(libs.room.ktx); implementation(libs.activity.compose); implementation(libs.core.ktx)
    implementation(libs.coil.network.okhttp); implementation(libs.okhttp); implementation(libs.okhttp.logging)
    testImplementation(libs.junit); testImplementation(libs.robolectric); testImplementation(libs.okhttp.mockwebserver)
}

ksp { arg("room.generateKotlin", "true") }
room { schemaDirectory("$projectDir/schemas") }
```

> **已废弃写法**：`alias(libs.plugins.kotlin.android)` + `alias(libs.plugins.hilt)` + `buildFeatures { compose = true }` 的单平台 `app` 构建脚本。HEAD 用 `kotlin.multiplatform` + `compose.multiplatform`，Hilt 插件与 `ksp(libs.hilt.compiler)` 已不存在。

### 3.5 `AndroidManifest.xml` 要点

清单位于 **`app/src/androidMain/AndroidManifest.xml`**（KMP 的 androidMain 源集；`app/src/main/` 只放 Android 资源与 `java/` 实现）：

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET"/>
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC"/>
    <uses-permission android:name="android.permission.WAKE_LOCK"/>
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/> <!-- API33+ 运行时申请，通知权限拒绝时照常播放 -->
    <uses-permission android:name="android.permission.BLUETOOTH"/>       <!-- 仅媒体按钮/输出切换观察用 -->
    <application
        android:name=".MeowSyncApp"
        android:label="MeowSync"
        android:icon="@mipmap/ic_launcher"
        android:networkSecurityConfig="@xml/network_security_config"
        android:usesCleartextTraffic="true"
        android:enableOnBackInvokedCallback="true"
        android:theme="@style/Theme.MeowSync">
        <activity android:name=".MainActivity" android:exported="true"
            android:configChanges="orientation|screenSize|screenLayout|keyboardHidden|uiMode">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>
        <service android:name=".core.playback.MeowSyncPlaybackService"
            android:exported="true"
            android:foregroundServiceType="mediaPlayback">
            <intent-filter>
                <action android:name="androidx.media3.session.MediaSessionService"/>
                <action android:name="android.media.browse.MediaBrowserService"/>
            </intent-filter>
        </service>
        <service android:name=".core.download.DownloadExecutorService"
            android:exported="false"
            android:foregroundServiceType="dataSync"/>
        <!-- 通知点击透明跳板（HyperOS 存活态直达 PI 被吞；Activity 跳板合法） -->
        <activity android:name=".ui.nav.NavTrampolineActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Translucent.NoTitleBar"
            android:excludeFromRecents="true"
            android:noHistory="true"/>
    </application>
</manifest>
```

`res/xml/network_security_config.xml`：允许明文（自建服务多为 `http://局域网IP`，无法预设域名白名单）：

```xml
<network-security-config>
    <base-config cleartextTrafficPermitted="true"/>
</network-security-config>
```

> 风险记录：明文许可全量放开是 LAN 部署的现实约束（服务端可能跑在任意内网 IP/域名），见 §18；iOS 侧有意收窄（仅 `NSAllowsLocalNetworking`，公网明文被 ATS 拒）见 §4.3。

### 3.6 应用与 DI 骨架

- **Android**：`MeowSyncApp : Application`（**非** `@HiltAndroidApp`）在 `onCreate` 里 `startKoin { androidContext(this@MeowSyncApp); modules(appModule, databaseModule, networkModule, playbackModule, downloadModule, viewModelModule) }`；随后按序触发注入期副作用：`koin.get<SessionCookieJar>()`（§6.2 预热）、`koin.get<OkHttpClient>()` 注入 Coil `SingletonImageLoader.setSafe`（共享 Cookie/UA）、`SyncRepository.start()`/`PlayHistoryWriter.start()`/`DownloadedCoverIndex.start()`/`PlayingTrackCoverHydrator.start()`，并注册 `ActivityLifecycleCallbacks` 做回前台补拉（>60s 节流，§12.3）。
- **Android 壳**：`MainActivity : ComponentActivity`（**非** `@AndroidEntryPoint`），依赖字段用 `by inject()`（`org.koin.android.ext.android.inject`），`setContent { MeowSyncTheme { ... AppScaffold(...) } }`；启动路由决策 `decideStartDestination()`（§13.1）。
- **iOS 壳**：`iosMain` 的 `MainViewController(): UIViewController` —— `startIosKoin()`（幂等）→ `IosPlaybackHost.attachPlayer(IosQueuePlayer)` 暖机 → `ComposeUIViewController { MeowSyncTheme { ... AppScaffold(...) } }`；由仓内 `iosApp/iosApp/iOSApp.swift` 托管。
- **屏级 ViewModel**：统一 `org.koin.compose.viewmodel.koinViewModel`（`koin-compose-viewmodel`，commonMain 可用）；`viewModelModule` 以 Koin `viewModel { }` 装配。`hiltViewModel()` 已废弃。

### 3.7 `MeowSyncPlaybackService` 的装配（Koin `by inject()`；`@AndroidEntryPoint` 已废弃）

`MeowSyncPlaybackService : MediaSessionService` **不是** `@AndroidEntryPoint`（Hilt 方案已废弃，见 §2）；`ExoPlayer`、`QueueManager`、`PlaybackErrorHandler`、`MediaItemMapper`、`SettingsRepository` 均以 `by inject()` 惰性解析（`MeowSyncPlaybackService.kt:41-49`，Koin 图由 `MeowSyncApp.startKoin` 建好）。服务内持有的 `ExoPlayer` 在 `onCreate` 由注入工厂创建，在 `onDestroy` 释放；`QueueManager` 是 Koin `single`（应用级），Service 只是其生命周期宿主。

---

## 4. 服务端 API 契约（唯一权威以本节为准）

### 4.1 通用约定

- **请求方法**：除注明外全部 `GET`。写操作 `POST`/`PUT`/`DELETE`，body 为 JSON（`Content-Type: application/json`）。
- **成功包络**：`{"code":200, ...}`——数据可能在顶层字段（`/playlists` → `playlists`），也可能在 `data` 里（`/auth/status` → `data`），逐端点见下表。
- **错误**：`{"code":<code>,"message":"<中文消息>"}`，HTTP 状态 == `code`（`code` 为 http-ish 码；`502`/`429`/`400`/`401`/`403`/`404`/`409`/`413`/`500` 均可能）。
- **`_t` 反缓存**：客户端对**每个 GET API 请求**注入 `_t=<epochMillis>` 查询参数；媒体/文件流路径（`/audio-proxy`、`/downloads/songs/*/file`、`/*/stream`）除外——这些端点由 ExoPlayer/下载器直接请求（详见 §6.3 拦截器规则）。
- **User-Agent**：`MeowSync-Android/<versionName>`（如 `MeowSync-Android/0.1.0`）。
- **Origin**：**禁止发送** `Origin`/`Sec-Fetch-Site`/`Sec-Fetch-*` 等浏览器头。服务端 `csrfOriginOk` 对「无 Origin 请求」放行（curl/原生客户端语义），发送了跨站头反而可能被 403。
- **Cookie**：`ms_session` 为 `HttpOnly; SameSite=Lax; Path=/` 会话 Cookie，登录成功后由 `Set-Cookie` 下发；所有同 host 请求必须自动回带（见 §6.2 CookieJar）。`Secure` 只在 HTTPS 部署出现，存储与回带对 scheme 不敏感（按 host+path 匹配）。

### 4.2 鉴权端点

| 端点 | 说明 | 请求 | 成功响应 |
|---|---|---|---|
| `GET /auth/status` | 会话/部署状态探针 | – | `{code:200, data:{authEnabled:Boolean, setupRequired:Boolean, authenticated:Boolean, username:String?}}` |
| `POST /auth/setup` | 首次建号（users 表为空时可用，建号即登录） | `{username, password}` | `{code:200, data:{username}}`；409 = 管理员已存在 |
| `POST /auth/login` | 登录 | `{username, password}` | `{code:200, data:{username}}` + `Set-Cookie: ms_session=…`；401 = 用户名或密码错误；429 = 限流（20 次/10min/IP + 8 次/10min/账号） |
| `POST /auth/logout` | 登出（清服务端会话） | 空 body | `{code:200}` |
| `GET /auth/me` | 当前会话信息 | – | `{code:200, data:{username:String, role:String}}`；401 = 未登录 |

**部署形态三态**：`authEnabled=false` → 开放部署，除受保护写（见 §4.9）外全部直接可用；`authEnabled=true && setupRequired=true` → 走 setup；`authenticated=false` → 走 login。

**会话失效判定**：任何响应 `HTTP 401` 且响应头 `x-ms-auth: required`（头名大小写不敏感）→ 本地会话失效，执行 §6.6 流程。裸 401（如登录密码错）**不带此头，不得**触发登出。

### 4.3 健康检查

`GET /ping` → `{"ok":true}`。**该端点不随 base-path 前缀挂载**（服务端在根级豁免），因此 ping 用 `scheme://host[:port]/ping`（剥离用户路径前缀）探测可达性，API 才用带前缀的 base URL。

`PingRepository.ping` 归一回 `PingResult`（`commonMain` `core/network/PingRepository.kt:7-38`）：`Ok` 仅当 HTTP 2xx 且 body `{"ok":true}`；失败分 `InvalidUrl`/`Timeout`/`Tls`/`CleartextBlocked`/`Unreachable`/`Http`/`BadResponse` 七类，UI 文案由 `pingErrorMessage` 统一映射（`feature/onboarding/OnboardingViewModel.kt:47-63`，onboarding/settings 共用）。

- **iOS ATS 明文收窄（实线）**：`iosApp/iosApp/Info.plist` 的 `NSAppTransportSecurity` **仅**声明 `NSAllowsLocalNetworking`（`Info.plist:37-44`）——私网/IP 字面量明文放行，**公网明文 http 被 ATS 拒绝**（`NSURLErrorAppTransportSecurityRequiresSecureConnection` = -1022），iOS ping 归因为 `CleartextBlocked`（`iosMain` `core/network/NetworkPlatform.ios.kt:40-42`、`PingRepository.ios.kt:74-90`），文案「公网明文 http 被 iOS 安全策略拒绝——请改用 https:// 或局域网地址」（`OnboardingViewModel.kt:54-55`）。Android 侧 `usesCleartextTraffic=true` 不拦明文，不出产该归因（§3.5、§18）。

### 4.4 动态网易代理 `GET /{apiName}`

单段路径转发，**仅白名单内** apiName 可用（其他名 404）：

```text
search, cloudsearch, search_suggest, search_hot,
playlist_detail, playlist_track_all, toplist,
song_url, song_url_v1, song_detail,
lyric, lyric_new, check_music,
album, artists, banner, personalized
```

查询参数原样透传上游。危险参数（`proxy`、`realIP`、`crypto`、`ua` 等）服务端过滤；客户端不传。

#### 实际使用的调用形态

| apiName | 参数 | 响应顶层字段 |
|---|---|---|
| `cloudsearch` | `keywords=<kw>&type=1&limit=30&offset=<n>` | `result:{songs:[Track], songCount:Int}` |
| `search` | `keywords=<kw>&type=1000&limit=100&offset?=` | `result:{playlists:[NeteasePlaylistBrief], playlistCount:Int}` |
| `search_suggest` | `keywords=<kw>&type=mobile` | `result:{allMatch:[{keyword:String,type:Int}]}` |
| `search_hot` | – | `result:{hots:[{first:String}]}`（`first` 为热搜词） |
| `playlist_detail` | `id=<neteaseId>` | `playlist:{id,name,coverImgUrl,creator:{nickname},trackCount,trackIds:[{id}],description?,…}`；不存在时 `code:200` 但 `playlist:null` |
| `playlist_track_all` | `id=&limit=<trackIds.length>&offset=0` | `songs:[Track]` |
| `song_detail` | `ids=<逗号分隔>` | `songs:[Track]`（含 `privileges` 数组——只用 `songs` 字段即可，`privilege.fee` 以 Track 上的为准） |
| `song_url` | `id=<逗号分隔>&br=<320000\|192000>&purpose=playback` | `data:[SongUrlItem]`（见 §4.5） |
| `lyric` | `id=` | `lrc:{lyric}, tlyric:{lyric}, romalrc:{lyric}`（均可缺省/null） |
| `lyric_new` | `id=` | 同上（备用词源） |
| `personalized` | `limit=12` | `result:[{id,name,picUrl,copywriter?,playCount?,…}]` |
| `toplist` | – | `list:[NeteasePlaylistBrief]` |
| `check_music` | `id=&br=` | `{success:Boolean, message:String?}`（可选预检，v1 可不接） |
| `album` / `artists` / `banner` | `id=` / `type?=` | 上游原样；本版不使用，签名单独声明 |

> `playlist_detail`/`playlist_track_all` 的服务端内部上游超时 120s（千曲歌单会撑到）；客户端读超时见 §6.4 超时矩阵。

### 4.5 `song_url` 与曲目可播性（核心）

`GET /song_url?id=<ids 逗号分隔>&br=<br>&purpose=playback`

- `br`：`320000`（高音质）或 `192000`（标准音质），映射设置项（§14）。
- `purpose`：固定 `playback`（`download` 是服务端下载队列内部用途，客户端不使用）。
- **服务端限速**：解锁处理在 `music:unlock` 桶按 **30 次/分钟** 限速；单次调用内「需要解锁」的条目超过 **20** 会被服务端截断并标记 `unlockFailed`。**客户端必须逐曲懒请求（一首一调），禁止批量预取**——这正好与「签名 URL 会过期、URI 懒解析」的要求一致。

`data[]` 单项模型：

```json
{
  "id": 33894312,
  "url": "https://m701.music.126.net/…/song.mp3" 或 "http://<server>/audio-proxy/t/<token>" 或 null,
  "br": 320000, "size": 10240000, "type": "mp3",
  "time": 240000,                    // 曲长 ms（解锁成功后可能是回退源实测值）
  "fee": 0,
  "freeTrialInfo": null | {"start":0,"end":30},
  "unlockFailed": true?,             // 全回退源失败——url 已清 null
  "unblocked": true?,                // 解锁成功标记
  "unblockedSource": "youtube"?,     // 命中的回退源
  "unblockedBr": 128000?,
  "usedAudioProxy": true?
}
```

可播性判定（与服务端 `needsUnlock` 同口径，按优先级）：

1. `url == null` → 不可播（服务端已清链）。
2. `unlockFailed == true` → 不可播。
3. `freeTrialInfo != null` → 试听片 → 先按 §8.6 回退链重试，仍试听则判不可播。
4. **时长启发式**：`url != null && time > 0 && time <= 60000 && fee > 0` → 试听片同 3。
5. 否则可播；`url` 为最终播放地址。

`url` 形态处理：以 `http://`/`https://` 开头直接用；以 `/` 开头拼到 base URL（如 `/audio-proxy/t/<token>`）；其他形态判非法。

> **契约核查差异 ①**：服务端实际产出的是**绝对** `http(s)://<server-origin>/audio-proxy/t/<token>`（由请求 Host 推导），但保留相对路径兼容处理是防御正确姿势。

### 4.6 Provider 曲目（bv_/yt_/qq_/file_）的播放契约

`Track` 上的 `bilibili`/`youtube`/`qq`/`file` 对象是该曲的播放凭据（见 §5.1）。对应的流端点：

| 曲目前缀 | 流端点 | 参数 | 成功响应 |
|---|---|---|---|
| `bv_<bvid>` / `bv_<bvid>_p<n>` | `GET /bilibili/stream` | `bvid=<bvid>&p=<n 缺省1>&kind=audio` | **HTTP 302 → `/audio-proxy/t/<token>`**（由 HTTP 栈自动跟随）；错误回 JSON `{code,message}`（404/429/502） |
| `yt_<videoId>` | `GET /youtube/stream` | `v=<videoId>&kind=audio`（可选 `retry=1` 旁路服务端误判缓存） | 同上 302 |
| `qq_<songmid>` | `GET /qq/stream` | `mid=<songmid>`（可选 `mmid=<mediaMid>`、`prefer=best`——`prefer=best` 需要服务端 QQ 凭据，无凭据静默降档/404） | 同上 302 |
| `file_<…>` | `GET /downloads/songs/<songId>/file` | `playlistId=local_uploads&kind=audio` | 字节流（支持 Range）；`kind=cover`/`kind=lyrics` 取封面/歌词工件 |

> **契约核查差异 ②**：stream 端点**不返回 `{code,url}` JSON**，而是 `302 → vault 相对 Location`。因此解析层的「懒解析」实现为：直接把「`{base}/bilibili/stream?…`」作为最终播放 URI 交给 ExoPlayer（302 由 OkHttpDataSource 跟随，每一次 open 都会经服务端重新铸 token——天然抗过期）。`/bilibili/resolve`、`/youtube/resolve`、`/qq/resolve` 三个元数据端点客户端 v1 不调用（仅 web 导入链路用），登记在附录备查。

辅助：`GET /qq/status` → `{code:200, loggedIn:Boolean}`——仅用于 §4.7 的 `isVipUnplayable` 凭据感知判定（`qq` 曲在 `loggedIn=true` 时视为可播）。

### 4.7 曲目 VIP/不可播谓词（与 Web 端同口径）

```text
isVip(t)     = t.fee == 1 || t.privilege?.fee == 1 || t.qq?.payPlay == true || t.qq?.vipOnly == true
isUnplayable(t, qqLoggedIn) = isVip(t) && !(t.qq != null && qqLoggedIn)
```

UI 对 `isVip` 曲目恒挂 VIP 徽标呈现（不降灰、不变色）；点击播放时走正常解析链（服务端会再判一次并返回 404/`unlockFailed`，客户端用错误提示兜底）。

### 4.8 服务端歌单（archives）端点

| 端点 | 请求 | 响应 |
|---|---|---|
| `GET /playlists` | – | `{code:200, playlists:[ServerPlaylistBrief]}`，`ServerPlaylistBrief = {id:Int, neteasePlaylistId:String, name, coverImgUrl, creator:{nickname}, trackCount:Int, source:String, isDefault:Boolean, createdAt, updatedAt, lastSyncedAt}` |
| `GET /playlists/:id` | – | `{code:200, playlist:{…brief 字段全量, tracks:[Track]}}`；404 = 不存在 |
| `POST /playlists/import` | `{neteasePlaylistId:String, isDefault?:Boolean}` | `{code:200, playlist}`；400 参数非法；409 歌单删除中；502 上游失败 |
| `POST /playlists/:id/refresh` | 空 body | 同 import 响应；`local_uploads`/非数字 `neteasePlaylistId` 回 400（本地单无远端源） |
| `DELETE /playlists/:id` | – | `{code:200}`；404 不存在；`local_uploads` 伪歌单回 400 |

> **契约核查差异 ③**：`creator` 是嵌套对象 `{nickname}`，不是平铺 `creatorNickname`；`local_uploads` 会作为一行普通歌单出现在 `GET /playlists`（`neteasePlaylistId="local_uploads"`、`source="upload"` 类标记），客户端照普通 archives 展示即可，曲目为 `file_` id。

### 4.9 写保护附加头（DOWNLOAD_TOKEN 部署）

当服务端配置了 `DOWNLOAD_TOKEN` 且未走登录会话时，对 `/downloads/*`、`/playlists/*`、`/sync/*` 等前缀的**非 GET/HEAD** 请求要求 `x-download-token: <token>` 头（缺失/错误 → 401）。登录会话用户自动豁免。Android 端策略：设置页提供可选「下载令牌」输入（§14），注入到所有写请求；缺省时照常请求，401 提示配置。

### 4.10 歌词偏移 `song-meta`

- `GET /song-meta/<songId>` → `{code:200, songId, offsetMs:Int}`（无记录回 `offsetMs:0`，非 404）。
- `PUT /song-meta/<songId>` `{offsetMs:Int}`，`offsetMs ∈ [-300000, 300000]`，`0` 表示清除校准。
- 语义：正值 = 歌词整体提前显示（`显示时钟 = 播放位置 + offsetMs`）。可选功能，挂载在歌词屏。

### 4.11 同步端点

| 端点 | 说明 |
|---|---|
| `GET /sync/pull?since=<seq>` | 返回 `{code, items:[{key,value,updatedAt,deleted,seq}], serverTime, hasMore?, reset?}`；`since=0`/缺省 = 全量（含墓碑）；`serverTime` 仅诊断，**禁止回喂 `since`**（`seq` 是交付水位线，与时钟无关）；`hasMore` 时立即用末行 `seq` 续拉；`reset=true`（`since` 越顶自愈）→ 清空本地同步表后按全量应用 |
| `POST /sync/push` | body `{changes:[{key,value,updatedAt,deleted}]}`；响应按**服务端实线**形态 `{code:200, applied:[String], conflicts:[{key, item:SyncItem}], rejected:[{key,reason}]}`——`applied` 是 **key 字符串数组**（如 `["playlist:a","lib:index"]`），`conflicts` 是 **`{key, item}` 嵌套行**（外层 `key` 权威，`item` 为服务端现值 `{key,value,updatedAt,deleted,seq}`，定义见 `core/model/Sync.kt` 的 `SyncPushResponse`/`PushConflict`）。`conflicts` 内的 item 走与 pull 相同的应用路径。上限：`changes ≤ 500`、单条 `value ≤ 256KB`、整批 `value ≤ 4MB`、body ≤ 8MB、`updatedAt` 不得超前服务端 5min（整批 400 与条目 rejected 两种失败形态都要处理）；客户端按 ≤450/批切块续推（§12.3） |

**键空间**：`^(playlist|doc|lib):[\w.:-]{1,120}$`。
- `playlist:<id>`：单个歌单文档（`{id,name,coverImgUrl,tracks:[Track],trackOrder?:[id],updatedAt?,…}`，Web 端 `userPlaylists` 元素形态）。
- `doc:<lsKey>`：整文档 KV（`meowsync-play-history`、`meowsync-playlist-history`、`meowsync-player-state`、`meowsync-theme`、`meowsync-lyric-fs`、`meowsync-watch-tab`、`meowsync-bili-video`、`meowsync-setup-dismissed` 等）。
- `lib:index`：歌单库索引（`{playlists:[{id,name,coverImgUrl,trackCount?…}], updatedAt?}` 形态，客户端对内部字段只读透传，不必逐字段建模——存原始 JSON + 提取 id/name/cover/trackCount 渲染用）。

**LWW 语义**：`updatedAt`（客户端 ms 时钟）为冲突裁决字段，大者赢；平局/过期进入 `conflicts`；服务端 `seq` 仅是交付水位线。**删除** = `deleted:true, value:null` 的墓碑行，pull 会下发，客户端不得因 value=null 跳过（要清除本地行并保留墓碑知识，§12.4）。

### 4.12 端点总表（`MeowSyncApi` 签名见 §6.5）

> 本表按 `core/network/MeowSyncApi.kt` 与 `KtorMeowSyncApi.kt` 的**实际签名**逐端点核对（27 个接口方法）；超时取自 `RequestPolicies.kt`。

| 端点 | 用途 | 读超时 |
|---|---|---|
| `GET /ping` | 连通性 | 10s（connect/read 同） |
| `GET /auth/status` `GET /auth/me` | 会话 | 默认（UI 直等口另有 20s 总时限，§6.4b） |
| `POST /auth/setup` `POST /auth/login` `POST /auth/logout` | 鉴权 | 默认（同上） |
| `GET /{apiName}`（白名单） | 网易代理 | 按 apiName 覆盖（§6.4） |
| `GET /lyric/external` | 外部歌词级联 | 80s |
| `GET /lyric/candidates` | 手选词源候选（三源宽检扇出） | 45s |
| `GET /lyric/manual` `POST /lyric/manual` `DELETE /lyric/manual` | 手选词源绑定：读命中 / 绑定 / 解绑（未绑 404 由包装层归一） | 默认 30s（写面需 token，§4.9） |
| `GET /ai/status` | AI 翻译能力探测 | 默认 socket 30s（UI 直等 20s 总时限） |
| `POST /ai/lyric-translate` | AI 歌词翻译（服务端 deadline ~150s） | **240s** |
| `GET /match/state` | UGC 曲词源绑定状态（读口幂等） | 默认 socket 30s（UI 直等 20s 总时限） |
| `POST /match/retry` | 重试词源匹配（服务端预算 ~55s） | **60s** |
| `GET /playlists` `/playlists/:id` | archives 读 | 默认 |
| `POST /playlists/import` `/playlists/:id/refresh` | archives 写 | **600s**（服务端串行拉取上游可远超 120s） |
| `DELETE /playlists/:id` | archives 删 | 默认 |
| `DELETE /downloads/local/mirror/:localId` | 删除服务端镜像副本（路径段编码） | 默认 socket 30s（UI 直等 20s 总时限） |
| `GET /song-meta/:id` `PUT /song-meta/:id` | 词偏移 | 默认（GET/PUT 走 UI 直等 20s 总时限） |
| `GET /sync/pull` `POST /sync/push` | 同步 | **60s**（8MB 页/批在慢链路余量） |
| `GET /qq/status` | 凭据感知 | 默认（UI 直等 20s 总时限） |
| `GET /bilibili/stream` `/youtube/stream` `/qq/stream` | 媒体流 302 | 数据链不套 API 超时（ExoPlayer 侧 30s read） |
| `GET /downloads/songs/:id/file` | file_ 工件流 | 同上 |
| `GET /audio-proxy/t/:token` | vault 流 | 同上 |

### 4.13 服务端限流桶（客户端只需知道「可能 429 → 提示重试」）

`song_url`（music:unlock 桶）30/min；`auth-login` 20/10min/IP + 8/10min/账号；`sync-pull`/`sync-push` 30/min；`pl-import` 10/min；`pl-refresh` 20/min；`qq-*`/`bilibili-*`/`yt-*`/`lyric-ext` 各桶数十/min。统一处理：429 → `ApiException(code=429)` → UI toast「请求太频繁，稍后再试」，非流端点允许指数退避自动重试一次（≥2s）。

---

## 5. 数据模型（`core/model/`，全部 `@Serializable`）

统一 JSON 配置：`Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }`。**可空策略**：上游字段一律可空 + 默认值兜底；客户端写入模型（sync push body）不补可空字段（`encodeDefaults=false` 防无意义噪音字段）。

### 5.1 Track（多来源单曲）

```kotlin
@Serializable
data class Track(
    @Serializable(with = FlexibleStringIdSerializer::class)
    val id: String,                          // "33894312" | "bv_BV1xx_p2" | "yt_xxx" | "qq_mid" | "file_..."
    val name: String = "",
    @Serializable(with = ArtistListSerializer::class)
    val ar: List<Artist> = emptyList(),      // 兼容元素为裸字符串的老数据
    val al: JsonElement? = null,             // 对象形或字符串形（老数据）——经 albumOrNull/albumName 归一
    val album: JsonElement? = null,          // 部分上游形态用 album 而非 al
    val picUrl: String? = null,
    val dt: Long? = null,                    // ms
    val duration: Long? = null,              // file_ 曲：媒体秒数；其他曲同 dt 兜底
    val fee: Int? = null,
    val privilege: TrackPrivilege? = null,   // 只保留 {fee}
    val neteaseId: String? = null,
    val bilibili: BilibiliMeta? = null,
    val youtube: YoutubeMeta? = null,
    val qq: QqMeta? = null,
    val file: FileMeta? = null,
    val custom: JsonObject? = null,
) {
    val durationMs: Long get() = dt ?: duration?.let { if (it < 100000) it * 1000 else it } ?: 0L
    /** 归一后的专辑对象：al/album 两形取先；JsonElement 对象形 decode 为 Album，字符串形归 albumName */
    val albumOrNull: Album? get() = decodeAlbum(al) ?: decodeAlbum(album)
    val albumName: String? get() = (al as? JsonPrimitive)?.contentOrNull
        ?: (album as? JsonPrimitive)?.contentOrNull ?: albumOrNull?.name
    val artistsText: String get() = ar.mapNotNull { it.name }.ifEmpty { null }?.joinToString(", ") ?: "未知艺术家"
    val isVip: Boolean get() = fee == 1 || privilege?.fee == 1 || qq?.payPlay == true || qq?.vipOnly == true

    companion object { fun decodeAlbum(e: JsonElement?): Album? = /* 对象形→decode；其他→null */ }
}

@Serializable data class Artist(val name: String? = null, val id: String? = null)
@Serializable data class Album(val id: String? = null, val name: String? = null,
                               val picUrl: String? = null, val pic_str: String? = null)
@Serializable data class TrackPrivilege(val fee: Int? = null)
@Serializable data class BilibiliMeta(val bvid: String? = null, val cid: Long? = null,
                                      val page: Int? = null, val cover: String? = null,
                                      val author: String? = null, val title: String? = null)
@Serializable data class YoutubeMeta(val videoId: String? = null, val author: String? = null,
                                     val authorClean: String? = null)
@Serializable data class QqMeta(val mid: String? = null, val mediaMid: String? = null,
                                val payPlay: Boolean? = null, val vipOnly: Boolean? = null)
@Serializable data class FileMeta(val hasCover: Boolean? = null, val coverV: Long? = null,
                                  val hasVideo: Boolean? = null, val ext: String? = null)
```

**ID 谓词**（`core/util/IdPrefixes.kt`）：

```kotlin
val BV_TRACK_ID_RE  = Regex("^bv_([A-Za-z0-9]+?)(?:_p(\\d+))?$")
val YT_TRACK_ID_RE  = Regex("^yt_([A-Za-z0-9_-]{6,15})$")
val QQ_TRACK_ID_RE  = Regex("^qq_([A-Za-z0-9]+)$")
val FILE_TRACK_ID_RE = Regex("^file_(.+)$")
val NETEASE_ID_RE   = Regex("^\\d+$")
```

`trackSource()` 返回 `SourceKind { NETEASE, BILIBILI, YOUTUBE, QQ, FILE }`：provider 对象优先、id 前缀兜底（持久化老行可能缺 provider 对象）。

### 5.2 鉴权模型

```kotlin
@Serializable data class AuthStatusResponse(val code: Int, val data: AuthStatus? = null)
@Serializable data class AuthStatus(val authEnabled: Boolean = false, val setupRequired: Boolean = false,
                                    val authenticated: Boolean = false, val username: String? = null)
@Serializable data class CredentialsBody(val username: String, val password: String)
@Serializable data class AuthUserResponse(val code: Int, val data: AuthUser? = null)
@Serializable data class AuthUser(val username: String, val role: String? = null)
@Serializable data class AuthMeResponse(val code: Int, val data: AuthUser? = null)
@Serializable data class ApiErrorBody(val code: Int = 0, val message: String? = null)
```

### 5.3 歌单/搜索/个性化模型

```kotlin
@Serializable data class ServerPlaylistsResponse(val code: Int, val playlists: List<ServerPlaylist> = emptyList())
@Serializable data class ServerPlaylistResponse(val code: Int, val playlist: ServerPlaylist? = null)
@Serializable data class ServerPlaylist(
    val id: Long, val neteasePlaylistId: String? = null, val name: String = "",
    val coverImgUrl: String? = null, val creator: Creator? = null,
    val trackCount: Int = 0, val source: String? = null, val isDefault: Boolean = false,
    val createdAt: String? = null, val updatedAt: String? = null, val lastSyncedAt: String? = null,
    val tracks: List<Track>? = null,           // detail 响应才带
)
@Serializable data class Creator(val nickname: String? = null)

@Serializable data class CloudSearchResponse(val code: Int, val result: SearchSongsResult? = null)
@Serializable data class SearchSongsResult(val songs: List<Track> = emptyList(), val songCount: Int = 0)
@Serializable data class PlaylistSearchResponse(val code: Int, val result: SearchPlaylistsResult? = null)
@Serializable data class SearchPlaylistsResult(val playlists: List<NeteasePlaylistBrief> = emptyList(),
                                               val playlistCount: Int = 0)
@Serializable data class NeteasePlaylistBrief(
    @Serializable(with = FlexibleStringIdSerializer::class) val id: String,
    val name: String = "", val coverImgUrl: String? = null, val playCount: Long? = null,
    val trackCount: Int? = null, val creator: Creator? = null, val description: String? = null,
)
@Serializable data class SuggestResponse(val code: Int, val result: SuggestResult? = null)
@Serializable data class SuggestResult(val allMatch: List<SuggestItem> = emptyList())
@Serializable data class SuggestItem(val keyword: String = "", val type: Int? = null)
@Serializable data class SearchHotResponse(val code: Int, val result: SearchHotResult? = null)
@Serializable data class SearchHotResult(val hots: List<SearchHotItem> = emptyList())
@Serializable data class SearchHotItem(val first: String = "")
@Serializable data class PersonalizedResponse(val code: Int, val result: List<NeteasePlaylistBrief> = emptyList())
@Serializable data class ToplistResponse(val code: Int, val list: List<NeteasePlaylistBrief> = emptyList())
@Serializable data class NeteasePlaylistDetailResponse(val code: Int, val playlist: NeteasePlaylistDetail? = null)
@Serializable data class NeteasePlaylistDetail(
    @Serializable(with = FlexibleStringIdSerializer::class) val id: String,
    val name: String = "", val coverImgUrl: String? = null, val trackCount: Int = 0,
    val creator: Creator? = null, val description: String? = null,
    val trackIds: List<TrackIdRef>? = null,
)
@Serializable data class TrackIdRef(val id: Long? = null)
@Serializable data class TrackAllResponse(val code: Int, val songs: List<Track> = emptyList())
@Serializable data class SongDetailResponse(val code: Int, val songs: List<Track> = emptyList())
@Serializable data class CheckMusicResponse(val code: Int? = null, val success: Boolean? = null, val message: String? = null)
```

### 5.4 `FlexibleStringIdSerializer`（JVM 可测纯逻辑）

`JsonTransformingSerializer<String>`/`KSerializer`：`deserialize` 对 `JsonPrimitive` 取 `content`（数字 `33894312` → `"33894312"`；字符串原样；`JsonNull` → 抛 `SerializationException`）；`serialize` 按字符串写回。`ArtistListSerializer` 兼容 `[{"name":"x"}]` 与 `["x"]` 混合数组。

**wire 与 domain 合并为同一个 `Track`**：`al`/`album` 声明为 `JsonElement?`，读路径经 `albumOrNull`/`albumName` 归一（对象形 → `decodeAlbum`；字符串形 → `albumName`）——网易云 `al.picUrl` 取封面用 `albumOrNull?.picUrl`。序列化回写（快照/落库）原样透传 `JsonElement`。`TrackMapper`（U1）提供 `slimTrack` 同口径裁剪函数（队列快照与 Room 存量都只保留 §5.1 白名单字段）。

### 5.5 song_url / 歌词 / song-meta 模型

```kotlin
@Serializable data class SongUrlResponse(val code: Int, val data: List<SongUrlItem> = emptyList())
@Serializable data class SongUrlItem(
    @Serializable(with = FlexibleStringIdSerializer::class) val id: String,
    val url: String? = null, val br: Int? = null, val size: Long? = null,
    val type: String? = null, val time: Long? = null, val fee: Int? = null,
    val freeTrialInfo: JsonObject? = null,
    val unlockFailed: Boolean? = null, val unblocked: Boolean? = null,
    val unblockedSource: String? = null, val unblockedBr: Int? = null,
    val usedAudioProxy: Boolean? = null,
)

@Serializable data class LyricResponse(val code: Int, val lrc: LrcBlock? = null,
                                       val tlyric: LrcBlock? = null, val romalrc: LrcBlock? = null)
@Serializable data class LrcBlock(val lyric: String? = null)
@Serializable data class ExternalLyricResponse(val code: Int, val lrc: String? = null,
                                               val plain: String? = null, val source: String? = null,
                                               val extId: String? = null, val synced: Boolean? = null)
@Serializable data class QqLyricResponse(val code: Int, val lyric: String? = null, val trans: String? = null)
@Serializable data class SongMetaResponse(val code: Int, val songId: String? = null, val offsetMs: Int = 0)
@Serializable data class SongMetaBody(val offsetMs: Int)
```

### 5.6 同步模型

```kotlin
@Serializable data class SyncPullResponse(
    val code: Int, val items: List<SyncItem> = emptyList(), val serverTime: Long? = null,
    val hasMore: Boolean? = null, val reset: Boolean? = null,
)
@Serializable data class SyncItem(
    val key: String, val value: JsonElement? = null, val updatedAt: Long = 0,
    val deleted: Boolean = false, val seq: Long = 0,
)
@Serializable data class SyncPushRequest(val changes: List<SyncChange>)
@Serializable data class SyncChange(val key: String, val value: JsonElement? = null,
                                    val updatedAt: Long, val deleted: Boolean = false)
// 服务端实线形态：applied 是 key 字符串数组，conflicts 是 {key, item:SyncItem} 嵌套行
@Serializable data class SyncPushResponse(
    val code: Int,
    val applied: List<String> = emptyList(),
    val conflicts: List<PushConflict> = emptyList(),
    val rejected: List<RejectedItem> = emptyList(),
)
@Serializable data class PushConflict(val key: String, val item: SyncItem)  // 外层 key 权威
@Serializable data class RejectedItem(val key: String? = null, val reason: String? = null)
```

`SyncPushResponse`/`PushConflict` 的权威定义见 `app/src/commonMain/kotlin/io/github/aimkiray/meowsync/core/model/Sync.kt:42-55`。该形态由服务端 `syncItems.js` 与 Web 客户端 `sync.js` 双向证实；JVM 探针实测按旧 `applied: List<SyncItem>` 平铺形态解析必抛 `SerializationException`——**不得**再按平铺形态建模。

### 5.7 Provider/杂项响应模型

```kotlin
@Serializable data class QqStatusResponse(val code: Int, val loggedIn: Boolean = false)
@Serializable data class PingResponse(val ok: Boolean = false)
@Serializable data class OkResponse(val code: Int)
```

`bv_`/`yt_`/`qq_`/`file_` 流端点因 302/字节流语义**不走 Retrofit JSON 面**（§8.5 直接作为 URI 交给 ExoPlayer/下载器）。

---

## 6. 网络层实现（`core/network/`，U1）

### 6.1 OkHttpClient 组装

```kotlin
OkHttpClient.Builder()
    .cookieJar(SessionCookieJar(cookieStore))          // §6.2
    .addInterceptor(UserAgentInterceptor())            // MeowSync-Android/<versionName>
    .addInterceptor(AntiCacheInterceptor())            // §6.3 _t 注入
    .addInterceptor(TimeoutOverrideInterceptor())      // §6.4 按路径覆写 readTimeout
    .addInterceptor(SessionExpiryInterceptor(sessionBus)) // §6.6 401+x-ms-auth 事件
    .connectTimeout(10, SECONDS)
    .readTimeout(30, SECONDS)                          // 默认读超时
    .writeTimeout(30, SECONDS)
    .retryOnConnectionFailure(true)
    .followRedirects(true).followSslRedirects(true)
    .build()
```

**该 OkHttpClient 单例同时供三处复用**：Retrofit API、Coil `OkHttpNetworkFetcherFactory`（封面走 Cookie+UA）、ExoPlayer `OkHttpDataSource.Factory`（媒体请求自动回带 `ms_session`——`/downloads/songs/*/file` 在开启鉴权时是鉴权路由，必须带 Cookie）。注意：`OkHttpDataSource` 默认不跟随非 http(s) 自定义 scheme，本地 `file://` 由 `DefaultDataSource` 层分流（§8.5）。

### 6.2 `SessionCookieJar`（持久化 CookieJar）

只持久化 `ms_session`（其余 Set-Cookie 无业务价值），存储用 `SharedPreferences`（`CookieJar.loadForRequest` 是同步接口，不能用 DataStore）：

```kotlin
class SessionCookieJar(private val store: SharedPreferences) : CookieJar {
    private val cache = ConcurrentHashMap<String, Cookie>()   // host -> cookie

    init { /* 启动时从 store 读 host/value/expiresAt 回填 cache，过期项剔除 */ }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.filter { it.name == "ms_session" }.forEach { c ->
            if (c.expiresAt < now || c.value.isEmpty()) cache.remove(host) else cache[host] = c
            persist()  // 写回 SP：json {host,name,value,expiresAt,secure}
        }
    }
    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        cache[url.host]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let(::listOf) ?: emptyList()

    fun clear() { cache.clear(); store.edit().clear().apply() }
}
```

- 按 host 隔离（多服务器切换场景）。
- Cookie 值恒不回写到日志（`logging-interceptor` 只在 debug build 挂且 redact `Cookie`/`Set-Cookie`）。
- `logout`/`sessionExpired` → `clear()` + `SessionManager.markLoggedOut()`。

### 6.3 `AntiCacheInterceptor`（`_t` 注入）

```kotlin
override fun intercept(chain: Chain): Response {
    val req = chain.request()
    if (req.method != "GET" || MEDIA_PATHS.any { req.url.encodedPath.startsWith(it) }) return chain.proceed(req)
    val url = req.url.newBuilder().addQueryParameter("_t", System.currentTimeMillis().toString()).build()
    return chain.proceed(req.newBuilder().url(url).build())
}
```

`MEDIA_PATHS = listOf("/audio-proxy", "/downloads/songs")` + `endsWith("/stream")`（bilibili/youtube/qq 流端点）。注意**前缀匹配要考虑 base-path**：拦截器拿到的是完整 `encodedPath`（含用户配的前缀），匹配规则改为「路径**末段**判断」或「contains `/audio-proxy/`」——实现：`encodedPath` 以 `/audio-proxy`、`/downloads/songs`、`/bilibili/stream`、`/youtube/stream`、`/qq/stream` 这些**相对片段包含**判定（`encodedPath.contains("/audio-proxy/")` 等）。

### 6.4 超时矩阵

`TimeoutOverrideInterceptor` 读 `encodedPath` 末段判定，命中即 `chain.withReadTimeout(ms)`：

| 匹配（路径末段） | read timeout | 依据 |
|---|---|---|
| `playlist_detail` | **120_000** | 服务端内部上游超时 120s，千曲歌单实际可达 |
| `playlist_track_all` | **120_000** | 同上 |
| `song_detail` | **60_000** | 客户端仅小批调用（≤30 id），但上游批量有内部 120s 上限；折中 60s |
| `song_url` / `song_url_v1` | **90_000** | 服务端解锁链最坏 ~60s × 串行源 + 队头 |
| `lyric/external` 路径含 `/lyric/external` | **80_000** | 三源级联最坏 ~70s |
| `playlists/import`、`playlists/*/refresh` | **600_000** | 服务端为每 500 曲一批 `song_detail`（每批内部 120s 上限），千曲级歌单总时长可达分钟级 |
| `ping` | **10_000** | 快速失败 |
| `sync/pull`、`sync/push` | **60_000** | 8MB 页/批在慢链路上的余量 |
| 其余 | **30_000**（默认） | – |

connectTimeout 全局 10s 不变；写超时 30s（push body ≤8MB 局域网足够）。

### 6.5 Retrofit 接口（`MeowSyncApi`）

base URL 动态化策略：见 §6.7 `BaseUrlManager`（`@GET` 全部用相对/绝对路径 + host 切换拦截器）。接口形态：

```kotlin
interface MeowSyncApi {
    // ── 鉴权（/ping 不走本接口——根级无前缀，见 §4.3 PingRepository 裸 OkHttp 调用）──
    @GET("/auth/status") suspend fun authStatus(): AuthStatusResponse
    @GET("/auth/me") suspend fun authMe(): AuthMeResponse
    @POST("/auth/setup") suspend fun authSetup(@Body body: CredentialsBody): AuthUserResponse
    @POST("/auth/login") suspend fun authLogin(@Body body: CredentialsBody): AuthUserResponse
    @POST("/auth/logout") suspend fun authLogout(): OkResponse

    // ── 动态网易代理：apiName 只允许 §4.4 白名单（仓库层校验，见下）──
    @GET("/{apiName}")
    suspend fun neteaseApi(
        @Path("apiName", encoded = true) apiName: String,
        @QueryMap params: Map<String, String>,
    ): JsonObject

    // ── 外部歌词 ──
    @GET("/lyric/external")
    suspend fun externalLyric(
        @Query("id") id: String, @Query("title") title: String,
        @Query("artist") artist: String, @Query("duration") durationSec: Long,
    ): ExternalLyricResponse   // 404 由包装层归一 null

    // ── archives ──
    @GET("/playlists") suspend fun serverPlaylists(): ServerPlaylistsResponse
    @GET("/playlists/{id}") suspend fun serverPlaylistDetail(@Path("id") id: Long): ServerPlaylistResponse
    @POST("/playlists/import") suspend fun importPlaylist(@Body body: ImportPlaylistBody): ServerPlaylistResponse
    @POST("/playlists/{id}/refresh") suspend fun refreshPlaylist(@Path("id") id: Long): ServerPlaylistResponse
    @DELETE("/playlists/{id}") suspend fun deletePlaylist(@Path("id") id: Long): OkResponse

    // ── 词偏移 ──
    @GET("/song-meta/{id}") suspend fun songMeta(@Path("id") songId: String): SongMetaResponse
    @PUT("/song-meta/{id}") suspend fun putSongMeta(@Path("id") songId: String, @Body body: SongMetaBody): SongMetaResponse

    // ── 同步 ──
    @GET("/sync/pull") suspend fun syncPull(@Query("since") since: Long): SyncPullResponse
    @POST("/sync/push") suspend fun syncPush(@Body body: SyncPushRequest): SyncPushResponse

    // ── 凭据感知 ──
    @GET("/qq/status") suspend fun qqStatus(): QqStatusResponse
}
```

`ImportPlaylistBody = {neteasePlaylistId: String, isDefault: Boolean?}`。

`MusicRepository`（U1）封装 `neteaseApi`：

```kotlin
class MusicRepository @Inject constructor(private val api: MeowSyncApi, private val json: Json) {
    companion object { val ALLOWED = setOf("search","cloudsearch","search_suggest","search_hot",
        "playlist_detail","playlist_track_all","toplist","song_url","song_url_v1","song_detail",
        "lyric","lyric_new","check_music","album","artists","banner","personalized") }

    suspend fun call(apiName: String, params: Map<String,String>): JsonObject {
        require(apiName in ALLOWED) { "apiName not in allowlist: $apiName" }
        val body = api.neteaseApi(apiName, params).unwrap200(apiName)
        return body
    }
    suspend fun cloudSearch(kw: String, limit: Int = 30, offset: Int = 0): SearchSongsResult
    suspend fun searchPlaylists(kw: String, limit: Int = 100): SearchPlaylistsResult
    suspend fun searchSuggest(kw: String): List<SuggestItem>
    suspend fun searchHot(): List<SearchHotItem>
    suspend fun playlistDetail(id: String): NeteasePlaylistDetail?   // playlist:null → null
    suspend fun playlistTrackAll(id: String, limit: Int): List<Track>
    suspend fun songDetail(ids: List<String>): List<Track>
    suspend fun songUrl(ids: List<String>, br: Int): List<SongUrlItem>
    suspend fun lyric(id: String): LyricResponse
    suspend fun personalized(limit: Int = 12): List<NeteasePlaylistBrief>
}
```

`JsonObject.unwrap200()`：`code != 200` → 抛 `ApiException`；code 缺省（网易云个别响应形态）也放行但包错处理。

### 6.6 `ApiException` 与错误模型

```kotlin
class ApiException(
    val code: Int,            // body.code ?: httpStatus
    override val message: String,
    val httpStatus: Int,
) : IOException(message)
```

- `SessionExpiryInterceptor`：HTTP 非 2xx 时尝试读 body `code`/`message`（body 经 `response.peekBody(1MB)` 读取再原样回链——用 `peekBody` 不消耗流）；对所有 `401 + x-ms-auth: required` 触发 `SessionEventBus.emit(SessionEvent.SessionExpired)`；**不阻塞**响应链。
- Retrofit 层由 `suspend fun Response<T>.asApi()` 或 `CallAdapter`？——简化：`MusicRepository`/各 repo 包 `try/catch HttpException → 读 errorBody → ApiException`；`code != 200`（HTTP 200 但业务 code 非 200，如 `assertCode200`）→ `ApiException(code, message, 200)`。
- 网络 IO/超时保持 `IOException`/`SocketTimeoutException` 透传，UI 层归一为「网络错误」。

### 6.7 `BaseUrlManager`（动态 base URL）

Retrofit 的 `baseUrl` 不支持运行时切换。方案：Retrofit 固定 baseUrl `http://meowsync.invalid/`（占位），由 `BaseUrlInterceptor`（OkHttp interceptor，注册在最先）把 `meowsync.invalid` 请求重写成当前 `serverUrl`（含路径前缀）：

```kotlin
class BaseUrlInterceptor(private val serverUrlStore: ServerUrlStore) : Interceptor {
    override fun intercept(chain: Chain): Response {
        val base = serverUrlStore.currentHttpUrl() ?: throw IOException("server url not configured")
        val orig = chain.request().url
        if (orig.host != "meowsync.invalid") return chain.proceed(chain.request())   // 直链放行
        val merged = base.newBuilder()
            .encodedPath(base.encodedPath + orig.encodedPath)   // 前缀拼接，注意双斜杠归一
            .encodedQuery(orig.encodedQuery).fragment(orig.fragment).build()
        return chain.proceed(chain.request().newBuilder().url(merged).build())
    }
}
```

细节：base URL 尾部 `/` 与 API 路径头部 `/` 归一；`serverUrl` 变更时 `MusicRepository` 无感（URL 在请求时拼接）。**CookieJar host 键**用重写后的 host——`saveFromResponse` 在拦截链末尾执行拿到的是最终 URL（顺序：BaseUrl 拦截器放在 CookieJar 之前？CookieJar 是 OkHttp 内建环节，在应用拦截器之前读/写 cookie——实际上 OkHttp 的 `CookieJar` 是在 `BridgeInterceptor`（应用拦截器之后）调用 `loadForRequest`。因此 `loadForRequest` 看到的是**重写后的 URL**——宿主匹配正确。）

`ping` 例外：`/ping` 不挂前缀——`PingRepository` 单独用 `OkHttpClient` 裸调（不走 Retrofit）：

```kotlin
suspend fun ping(base: HttpUrl): Boolean { /* GET scheme://host/ping → {ok:true} */ }
```

### 6.8 `SessionEventBus`（会话事件总线）

```kotlin
@Singleton class SessionManager @Inject constructor(private val cookieJar: SessionCookieJar) {
    sealed interface SessionEvent { data object SessionExpired : SessionEvent }
    private val _events = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<SessionEvent> = _events

    enum class SessionState { UNKNOWN, OPEN, SETUP_REQUIRED, LOGGED_OUT, LOGGED_IN }
    private val _state = MutableStateFlow(SessionState.UNKNOWN)
    val state: StateFlow<SessionState> = _state
    val username = MutableStateFlow<String?>(null)

    fun applyStatus(s: AuthStatus) { /* 三态判定写 _state/username */ }
    suspend fun onSessionExpired() { cookieJar.clear(); _state.value = SessionState.LOGGED_OUT; _events.emit(SessionExpired) }
    suspend fun logout(api: MeowSyncApi) { runCatching { api.authLogout() }; cookieJar.clear(); … }
}
```

`SessionExpired` 全局收口实线为 **AppScaffold 的 state 派生**（非 events 直收）：订阅 `sessionManager.state`，`LOGGED_OUT` 且当前路由基名 ∉ {login,onboarding} → `navigate(Login){popUpTo(0);launchSingleTop}`；snackbar「登录已过期」仅 LOGGED_OUT 转换沿（订阅时存量沿视作沿）弹出，`consumeVoluntaryLogoutEdge()` 命中主动登出沿时跳文案（`ui/components/AppScaffold.kt:130-162`）。

---

## 7. 持久化层（`core/data/`，U2）

### 7.1 Room 数据库 `meowsync.db`（version 1）

```kotlin
@Entity(tableName = "synced_playlist")
data class SyncedPlaylistEntity(
    @PrimaryKey val playlistId: String,        // key 去掉 "playlist:" 前缀后的 id
    val name: String, val coverImgUrl: String?, val trackCount: Int,
    val updatedAt: Long,                       // LWW 戳（value.updatedAt/行 seq 兜底）
    val deleted: Boolean,
    val rawJson: String,                       // value 原文——渲染层再展开 tracks
)

@Entity(tableName = "synced_kv")
data class SyncedKvEntity(
    @PrimaryKey val key: String,               // 完整 key 原文：doc:xxx / lib:index
    val valueJson: String?, val updatedAt: Long, val deleted: Boolean,
    val localDirty: Boolean = false,           // 本地改过待推——lib:index 与白名单 doc:*（§12.1）
)

@Entity(tableName = "playlist_tombstone")
data class PlaylistTombstoneEntity(
    @PrimaryKey val playlistId: String, val deletedAt: Long, val pushed: Boolean,
)

@Entity(tableName = "queue_snapshot")
data class QueueSnapshotEntity(
    @PrimaryKey val id: Int,                   // 恒 1（单快照）
    val json: String, val updatedAt: Long,
)

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val trackId: String,
    val playlistId: String?,                   // 发起下载的歌单上下文（可为 null）
    val state: DownloadState,                  // QUEUED/RUNNING/PAUSED/COMPLETED/FAILED（TEXT 列+codec 密封枚举；CANCELLED 幽灵态已移除——取消=物理删行）
    val progress: Float,                       // 0..1
    val filePath: String?,                     // 音频工件相对路径
    val bytes: Long,                           // 已落盘字节
    val totalBytes: Long?,                     // 预期字节（Content-Length 可得时）
    val coverPath: String?, val lyricsPath: String?,
    val downloadedAt: Long?,                   // 完成时刻
    val error: String?,                        // 最近失败原因
    val updatedAt: Long,
)

@Entity(tableName = "sync_meta")
data class SyncMetaEntity(@PrimaryKey val key: String, val value: String)  // "since"/"lastPullAt"/"lastPushAt"
```

DAO（`Daos.kt`）：常规 `@Insert(onConflict=REPLACE)` upsert + `Flow` 查询；`downloads` 提供 `observeAll(): Flow<List<DownloadEntity>>`、`byTrackId(id)`、`byState()`；`sync_meta` 提供 `getSince()`/`setSince(v)` 事务接口。**队列快照/墓碑/meta 的写路径用 `@Transaction suspend` 方法收口。**

### 7.2 `SettingsRepository`（DataStore `settings.pb`）

键清单（`Preferences.Key<*>`）：

| key | 类型 | 默认 | 说明 |
|---|---|---|---|
| `server_url` | String | `""` | 带前缀的完整 base URL |
| `pending_server_switch_url` | String? | `null` | 换服迁移未完成标记（非用户设置）：非空=迁移目标址，flip 已落盘而清域可能被截断——由 `PendingServerSwitchResumer` 幂等续做消费（`SettingsRepository.kt:36-42`，§13.1/§14） |
| `audio_quality` | Int | `320000` | `320000`/`192000` → `br` |
| `wifi_only_downloads` | Boolean | `true` | 蜂窝下暂停排队任务 |
| `theme_mode` | String | `"system"` | `system`/`dark`/`light` |
| `playback_speed` | Float | `1.0` | 0.5–3.0 |
| `download_token` | String? | `null` | §4.9 可选写令牌 |
| `qq_logged_in` | Boolean | `false` | `/qq/status` 缓存（冷启兜底） |
| `lyric_font_scale` | Float | `1.0` | 歌词字号 |
| `loop_mode` | String | `"ALL"` | §9.1 循环模式——存 `LoopMode.name` 串（`NONE`/`ALL`/`ONE`）；出厂默认=列表循环，未写/脏值读口兜底 `DEFAULT_LOOP_MODE` |

<!-- 存量缺口（非本改动域，留档待补）：`lyric_display_mode`、`pixel_scanlines`、`pixel_dither`、`theme_id` 已落地未入本表 -->

### 7.3 仓库面

- `PlaylistCacheRepository`：`synced_playlist`/`synced_kv` 的查询与 LWW 应用（`applyRemote(item: SyncItem)`：仅当 `item.updatedAt > 本地 updatedAt`（或相等但服务端 seq 更新——采纳远端）才落库；墓碑：删 `synced_playlist` 行 + 记 `playlist_tombstone`）。
- `SyncRepository`（§12）。
- `LocalFileLocator`（**接口归 U2**，实现归 U4）：`suspend fun audioFile(trackId: String): File?` / `coverFile` / `lyricsFile` / `markComplete`/清单查询——U3 的 `StreamUrlResolver` 依赖此接口做离线优先（实现者 `TrackDownloadManager` 通过 `@Binds` 绑定）。

---

## 8. 播放架构（`core/playback/`，U3）

### 8.1 组件拓扑

```text
UI (Compose) → PlaybackController(MediaController 包装, process 内直接注入)
                     │ bindService
MeowSyncPlaybackService ── ExoPlayer ── ResolvingDataSource → OkHttpDataSource / FileDataSource
                     │                → DefaultDataSource 分流
                     └── QueueManager（@Singleton, 持有 ExoPlayer 引用——服务内注入同实例）
```

- `ExoPlayer` 在 `MeowSyncPlaybackService.onCreate` 中构建（Hilt 注入 `PlaybackModule` 提供的工厂），`onDestroy` 释放。
- `MediaSession`：`MediaSession.Builder(this, player).setId("meowsync-main")`；`getSession()/onGetSession` 返回；`onTaskRemoved` 自定义：`if (!player.playWhenReady) stopSelf()`——用户划卡且未播放时收服务；播放中保留（Android 14+ `mediaPlayback` FGS 由系统托管生命周期）。
- `QueueManager`（§9）是播放队列的唯一事实源，`StateFlow<QueueState>` 供 UI。

### 8.2 ExoPlayer 配置

```kotlin
ExoPlayer.Builder(context)
    .setAudioAttributes(
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
        /* handleAudioFocus= */ true,                  // 电话/其他 app 抢占 → 自动暂停，恢复时续播
    )
    .setHandleAudioBecomingNoisy(true)                 // 耳机拔出/蓝牙断开 → 暂停
    .setWakeMode(C.WAKE_MODE_LOCAL)
    .setMediaSourceFactory(mediaSourceFactory)         // §8.5 ResolvingDataSource
    .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(30_000)
    .setLoadControl(DefaultLoadControl.Builder()
        .setBufferDurationsMs(50_000, 120_000, 2_500, 5_000).build())  // 流媒体前向缓冲加大
    .build()
    .also { it.repeatMode = Player.REPEAT_MODE_OFF; it.shuffleModeEnabled = false }
```

- `setHandleAudioFocus`：`AUDIOFOCUS_LOSS` → 停播；`LOSS_TRANSIENT` → 暂停+恢复；`LOSS_TRANSIENT_CAN_DUCK` → 压音量。
- 蓝牙：媒体按钮由 `MediaSession` 自动分发；蓝牙断开走 `BECOMING_NOISY`（A2DP 断开系统会广播）。
- 通知：`DefaultMediaNotificationProvider`（MediaSessionService 自动托管）——`setSmallIcon`、channel `meowsync_playback`、动作 `prev/playpause/next`；API 33+ 需 `POST_NOTIFICATIONS` 运行时权限（拒绝也能播，只是无通知——MainActivity 首次播放前申请）。
- `repeatMode` 由 `QueueManager.loopMode` 映射：`NONE→OFF / ALL→REPEAT_MODE_ALL / ONE→REPEAT_MODE_ONE`；**shuffleModeEnabled 恒为 false**（队列物理序 = 播放序，§9.2）。
- `playbackParameters.speed` 持久化到 DataStore（§7.2），启动恢复。

### 8.3 `PlaybackController`（UI 侧门面）

`@Singleton class PlaybackController` 持 `MediaController`（`MediaController.Builder(context, sessionToken).buildAsync()` 异步接入——`state: StateFlow<ControllerState>`），暴露：

```kotlin
val queueState: StateFlow<QueueState>          // 直接透传 QueueManager
val playback: StateFlow<PlaybackUiState>       // isPlaying/positionMs/durationMs/bufferedMs/speed/playState
suspend fun togglePlayPause() / play() / pause() / seekTo(ms) / seekToPosition(index)
suspend fun next() / previous() / skipByOffset(offset)
suspend fun setSpeed(speed: Float) / toggleLoop() / toggleShuffle()
suspend fun playQueue(items: List<Track>, startIndex: Int, source: QueueSource)
```

`positionMs` 用 `withContext(Dispatchers.Main) + while(isActive)` 500ms 轮询 `player.currentPosition`（Compose 端 `collectAsState` 驱动进度条；歌词屏用同一流做行高亮）。

### 8.4 `MediaItem` 构建

```kotlin
fun Track.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id)                                          // 曲目 id 原文（"33894312"/"bv_…"）
    .setUri("meowsync://resolve/${Uri.encode(id)}")          // 占位 scheme——真实地址懒解析
    .setMediaMetadata(MediaMetadata.Builder()
        .setTitle(name).setArtist(artistsText)
        .setAlbumTitle(albumOrNull?.name)
        .setArtworkUri(coverUri(192))                        // 封面改写 §8.7
        .build())
    .setRequestMetadata(MediaItem.RequestMetadata.Builder()
        .setExtras(bundleOf(
            "provider" to sourceKind().name,                  // NETEASE/BILIBILI/YOUTUBE/QQ/FILE
            "trackJson" to json.encodeToString(this),
        )).build())
    .build()
```

**`mediaId` 恒等于 track.id**——`ResolvingDataSource` 按它反查 resolver。`extras.provider` 供错误归因与日志。

### 8.5 懒解析：`ResolvingDataSource` 方案（选定）

**两种候选**：

| 方案 | 说明 | 结论 |
|---|---|---|
| A. prepare 前替换 URI | `QueueManager` 在 `setMediaItems` 前为每项 `resolve` 一次，把 URL 写进 `MediaItem.localConfiguration.uri` | 拒绝：URL 时效在歌单下载完数小时后失效；队列快照恢复后全部 URI 是死链；ExoPlayer 重试不会重解析 |
| B. 自定义 `MediaSource.Factory` | 继承 `BaseMediaSource`/包 `ProgressiveMediaSource`，在 `prepareSourceInternal` 里异步解析 | 拒绝：可控度更高（能换 MediaItem），但要自己管 sourceInfoRefresh/placeholder，复杂度远超收益；URI 重写本身 DataSource 层即可 |
| C. `ResolvingDataSource`（Media3 自带，`androidx.media3.datasource.ResolvingDataSource`） | `DataSource.open()` 时调 `Resolver.resolveDataSpec` 把 `meowsync://resolve/<id>` 改写成真实 URI，交给上游 `DefaultDataSource` 分流（`file:`/`content:` → FileDataSource；`http(s)` → OkHttpDataSource） | **选定**：每次 open/重试/续播都重新解析——签名 URL 过期天然自愈；进程恢复后队列 Item 无需重写；ExoPlayer 的 `LoadErrorHandlingPolicy` 重试同样过 resolver |

```kotlin
class StreamResolvingDataSourceFactory @Inject constructor(
    private val upstream: DefaultDataSource.Factory,
    private val resolver: StreamUrlResolver,
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        ResolvingDataSource(upstream.createDataSource()) { spec ->
            runBlocking {   // DataSource.open 在 ExoPlayer loader 线程，runBlocking 安全
                try { spec.withUri(Uri.parse(resolver.resolve(spec.uri).uri)) }
                catch (e: UnplayableException) { throw IOException("unplayable:${e.reason}", e) }
            }
        }
}
```

`spec.uri` = `meowsync://resolve/<trackId>` → `resolver.resolve()` 返回 `ResolvedStream(uri, mimeHint?, headers?)`；`file://` 本地工件直接回给 `DefaultDataSource` 分流到 `FileDataSource`。

`MediaSourceFactory` = `DefaultMediaSourceFactory(context).setDataSourceFactory(streamResolvingFactory)`；`Player` 由此构建。

**错误传播**：resolver 抛 `UnplayableException`（含 reason: `UNLOCK_FAILED`/`TRIAL_ONLY`/`NOT_FOUND`/`VIP`/`NO_NETWORK_LOCAL_ONLY` 等）→ `IOException` 进 ExoPlayer → `Player.Listener.onPlayerError`（`errorCode==ERROR_CODE_IO_*`）→ `QueueManager` 归因并按 §8.8 策略跳下一首。

### 8.6 `StreamUrlResolver`（离线优先 + provider 分支 + 回退链）

```kotlin
@Singleton class StreamUrlResolver @Inject constructor(
    private val api: MeowSyncApi, private val music: MusicRepository,
    private val downloads: LocalFileLocator,            // U2 接口 / U4 实现
    private val settings: SettingsRepository,
    private val connectivity: ConnectivityObserver,
    private val registry: TrackRegistry,                // QueueManager 写入、resolver 只读
    private val baseUrlStore: ServerUrlStore,           // base() = 当前 base URL（含前缀）
) {
    suspend fun resolve(mediaUri: Uri): ResolvedStream {
        val trackId = mediaUri.lastPathSegment?.let(Uri::decode) ?: throw …
        // 0) 离线优先：本地完成件直接 file:// ——任何网络条件先查
        downloads.audioFile(trackId)?.let { return ResolvedStream(Uri.fromFile(it).toString()) }

        val track = registry.get(trackId)               // TrackRegistry（§9.5，@Singleton 共享）
        return when {
            FILE_TRACK_ID_RE.matches(trackId) ->
                ResolvedStream("${base()}/downloads/songs/${Uri.encode(trackId)}/file?playlistId=local_uploads&kind=audio")
            BV_TRACK_ID_RE.matches(trackId) -> {
                val m = BV_TRACK_ID_RE.find(trackId)!!
                val bvid = track?.bilibili?.bvid ?: m.groupValues[1]
                val p = track?.bilibili?.page ?: m.groupValues[2].toIntOrNull() ?: 1
                ResolvedStream("${base()}/bilibili/stream?bvid=$bvid&p=$p&kind=audio")   // 302→vault
            }
            YT_TRACK_ID_RE.matches(trackId) -> {
                val vid = track?.youtube?.videoId ?: YT_TRACK_ID_RE.find(trackId)!!.groupValues[1]
                ResolvedStream("${base()}/youtube/stream?v=$vid&kind=audio")
            }
            QQ_TRACK_ID_RE.matches(trackId) -> {
                val mid = track?.qq?.mid ?: QQ_TRACK_ID_RE.find(trackId)!!.groupValues[1]
                val mmid = track?.qq?.mediaMid?.let { "&mmid=$it" } ?: ""
                ResolvedStream("${base()}/qq/stream?mid=$mid$mmid" + if (bestQuality()) "&prefer=best" else "")
            }
            NETEASE_ID_RE.matches(trackId) -> resolveNetease(trackId, track)
            else -> throw UnplayableException(UNSUPPORTED_ID, trackId)
        }
    }

    private suspend fun resolveNetease(id: String, track: Track?): ResolvedStream {
        val br = settings.audioQuality.first()          // 320000 / 192000
        val items = music.songUrl(listOf(id), br)       // 单曲一调——服务端限流 30/min，禁批量
        val item = items.firstOrNull { it.id == id } ?: throw UnplayableException(NOT_FOUND, id)
        if (item.isPlayable()) return ResolvedStream(absolutize(item.url!!))
        // 回退：同曲其他 provider 凭据（track.bilibili/youtube/qq）→ 对应 stream 端点
        track?.let { providerFallback(it)?.let { u -> return ResolvedStream(u) } }
        // 回退：降档再试一次（高音质缺失时）
        if (br != 192000) {
            val retry = music.songUrl(listOf(id), 192000).firstOrNull { it.id == id }
            if (retry?.isPlayable() == true) return ResolvedStream(absolutize(retry.url!!))
        }
        throw UnplayableException(
            if (item.freeTrialInfo != null) TRIAL_ONLY else UNLOCK_FAILED, id)
    }
}
```

`SongUrlItem.isPlayable()` 实现 §4.5 判定链。`absolutize`：`"/"开头` → `base().toString() + url`；`http(s)` → 原样。**不缓存**——每次 open 走服务端缓存（服务端 60s 内对同 id 有 unlock 缓存）。

`trackRegistry`：`QueueManager` 维护 `Map<trackId, Track>`（队列内曲目 + 已下载曲目映射），resolver 优先取它拿 provider 凭据；缺失时 `bv_/yt_/qq_` 仅凭 id 前缀亦可解析（bvid/videoId/mid 在 id 里）。`file_` 曲不查 registry（端点参数只有 id+固定 playlistId）。

**网络断线行为**：`downloads.audioFile` 命中 → 正常播；未命中且 `connectivity` 无网 → `UnplayableException(NO_NETWORK_LOCAL_ONLY)`；否则照常请求。

### 8.7 封面 URL 归一（Web `songCoverUrl`/`coverSizeUrl` 同口径）

- `file_` 曲：`{base}/downloads/songs/<id>/file?playlistId=local_uploads&kind=cover&v=<coverV>`（`hasCover=true` 才取）。
- 其他：`picUrl ?: al.picUrl ?: album.picUrl`；`http://` → `https://`（混合内容）。
- CDN 缩略（96px 列表档）：`music.126.net` → `?param={w}y{h}`；`*.hdslb.com` → `@{w}w_{h}h_1c.jpg`；`i.ytimg.com` → `mqdefault`；`y.gtimg.cn` → `T002R{w}x{h}`。

Coil 通过共享 OkHttpClient（带 CookieJar）取图——`/downloads/songs/*/file?kind=cover` 是鉴权路由。

### 8.8 播放错误处理

`Player.Listener.onPlayerError(PlaybackException)` 分类：

| 错误 | 处理 |
|---|---|
| `IOException` 包裹 `UnplayableException` | 标记当前 `QueueItem.failedReason`；连续失败 ≥3 次 → 停播 + snackbar；否则 `skipByOffset(1)` 自动跳下一首（记跳过数防死循环；`QueueManager` 记录 `consecutiveFailures`，成功播放归零） |
| `HttpDataSourceException` 403/404 | 同上（vault token/直链失效——重解析已自愈一次，仍失败即跳） |
| `ERROR_CODE_IO_NETWORK_*` | 非终态：指数退避（1s/2s/4s，封顶 3 次；429 带 `Retry-After` 服从其延迟）重试当前项，耗尽按上行规则收口——不留 ERROR 壳 |
| 401 + `x-ms-auth` | `SessionManager.onSessionExpired()`（拦截器已报，双保险） |
| 其他 | 记录 + toast |

**seek 失败**：`player.seekTo` 后 `onPositionDiscontinuity` 未到达 → UI 侧 seekbar 回弹；不特殊处理（ExoPlayer 内部保证一致性）。

**当前项被移除/队列清空**：`onMediaItemTransition`/队列状态发射——`QueueManager` 负责一致性（§9）。

**错误文案出口（实线——snackbar 泵）**：`playback` 流上的 `state.error` 统一由 `AppScaffold` 错误泵出给 snackbar——`drainPlaybackError` 把「读取 error + `clearError()` 清源」压进同一**无挂起**块（错误发布无法插入其间，展示窗口内后到的错误不被盲清连带抹掉，由 StateFlow 下次发射再次摘取），再非阻塞投 `Channel.UNLIMITED` 交展示端逐条串行 `showSnackbar`（`ui/components/AppScaffold.kt:164-192`、`:510-523`）。采集侧每 collector 一枚 `PlaybackErrorDedup`：与上一条**已入队**文案相同且距其入队 <1s → 清源照做、跳过入队（覆盖 combine 心跳在 `clearError` 写回前的重发射与 PAUSE_NETWORK 退避连发同文案两个重复源，`:524-563`）。

---

## 9. 队列系统 `QueueManager`（`core/playback/`，U3；Finamp 语义移植）

### 9.1 模型

```kotlin
enum class PlaybackOrder { LINEAR, SHUFFLED }        // 播放序 vs 线性序
enum class LoopMode { NONE, ALL, ONE }               // 对应 REPEAT_MODE_OFF/ALL/ONE
enum class QueueItemSourceType { PLAYLIST, ALBUM, ARTIST, SEARCH, QUEUE, HISTORY, SINGLE }
data class QueueSource(val type: QueueItemSourceType, val id: String?, val name: String)

data class QueueItem(
    val queueId: Long,           // 实例唯一键（自增 counter）——同 track 多次入队不混淆
    val seq: Long,               // 插入序列号：unshuffle = items.sortedBy(seq)
    val track: Track,
    val source: QueueSource,
    val failedReason: String? = null,
)

data class QueueState(
    val items: List<QueueItem>,          // **有效播放序**（shuffle 时即乱序后顺序）
    val currentIndex: Int,               // items 下标；空队列 -1
    val nextUpCount: Int,                // NextUp 区段长度：items[currentIndex+1 .. +nextUpCount)
    val order: PlaybackOrder,
    val loopMode: LoopMode,
    val source: QueueSource?,            // 队列创建来源（"来自歌单 xx"）
    val revision: Long,                  // 变更计数（UI 重组锚）
) {
    val previousCount: Int get() = currentIndex.coerceAtLeast(0)
    val current: QueueItem? get() = items.getOrNull(currentIndex)
    val nextUp: List<QueueItem> get() = items.subList(currentIndex+1, (currentIndex+1+nextUpCount).coerceAtMost(items.size))
    val mainQueue: List<QueueItem> get() = items.subList((currentIndex+1+nextUpCount).coerceIn(0, items.size), items.size)
}

data class PlaybackUiState(
    val isPlaying: Boolean, val playWhenReady: Boolean, val playbackState: Int, // Player.STATE_*
    val positionMs: Long, val durationMs: Long, val bufferedMs: Long,
    val speed: Float, val error: String? = null,
)
```

### 9.2 核心不变式（**与 Finamp 的差异点，务必照做**）

- `items` 是**有效播放序**（effective order）：`items[i]` 是「第 i 个播的」。`order==LINEAR` 时它与插入序相同。
- ExoPlayer 的 media item 列表**物理上就是 `items`**（一一对应、同序）。**`shuffleModeEnabled` 恒 false**；`repeatMode` 只承担循环语义。
- 由此**单一索引空间**：`player.currentMediaItemIndex == QueueState.currentIndex`，`seekTo(i)`/`moveMediaItem(i,j)`/`removeMediaItem(i)`/`addMediaItems(i,…)` 全部直接按 `items` 下标操作——不需要 Finamp 的 `shuffleIndices` 双射换算层（那是 just_audio 把乱序存在播放器侧造成的）。
- 乱序/还原是**整列重建**：`player.setMediaItems(newItems, currentIndex, positionMs)`（当前曲目会短暂重载——可接受；优化项见 §9.7）。
- `seq` 单调序列号保留「插入序」信息：unshuffle = `items.sortedBy { it.seq }`；shuffle = §9.4 规则生成。
- 队列容量 **MAX_QUEUE_SIZE = 5000**：写入类操作先校验 `items.size + n ≤ 5000`，超限抛 `QueueFullException`（UI toast「队列已满 5000」）。

### 9.3 公开 API（`QueueManager` 完整签名）

```kotlin
@Singleton
class QueueManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val snapshotDao: QueueSnapshotDao,
    private val json: Json,
) {
    companion object { const val MAX_QUEUE_SIZE = 5000 }

    val queueState: StateFlow<QueueState>          // MutableStateFlow 内部
    val playback: StateFlow<PlaybackUiState>

    // —— 由 MeowSyncPlaybackService 注入实体后调用 ——
    fun attachPlayer(player: ExoPlayer)
    fun detachPlayer()

    // —— 队列建立/替换 ——
    suspend fun playQueue(
        tracks: List<Track>, startIndex: Int = 0, source: QueueSource,
        order: PlaybackOrder = PlaybackOrder.LINEAR, startPositionMs: Long = 0,
        playWhenReady: Boolean = true,
    )
    suspend fun replaceUpcoming(tracks: List<Track>, source: QueueSource)  // 保留 previous+current，清掉 nextUp+main，追加新曲目（linear 追加在尾；shuffled 追加在尾位）
    suspend fun clearAll()

    // —— 追加/插入 ——
    suspend fun addNext(track: Track)                     // = addNext(listOf(track))
    suspend fun addNext(tracks: List<Track>)              // 插到 currentIndex+1（成为 NextUp 头部）
    suspend fun appendToNextUp(tracks: List<Track>)       // 插到 currentIndex+1+nextUpCount（NextUp 尾部）
    suspend fun addToQueue(tracks: List<Track>)           // 追加到末尾（Main queue 尾）

    // —— 导航 ——
    suspend fun playAt(index: Int, positionMs: Long = 0)
    suspend fun skipToNext()      // = skipByOffset(1)——不走 player.seekToNext（loop ONE 下原生 next 语义漂移）
    suspend fun skipToPrevious()  // = skipByOffset(-1)
    suspend fun skipByOffset(offset: Int)                 // §9.4 边界语义
    suspend fun seekTo(positionMs: Long)
    suspend fun setSpeed(speed: Float)

    // —— 结构编辑 ——
    suspend fun moveQueueItem(fromIndex: Int, toIndex: Int)
    suspend fun removeQueueItem(index: Int)               // 允许移除非当前项；index==currentIndex 时播下一项
    suspend fun clearNextUp()
    suspend fun clearUpcoming()                           // nextUp + main 全清

    // —— 模式 ——
    suspend fun setPlaybackOrder(order: PlaybackOrder)
    suspend fun togglePlaybackOrder()
    suspend fun setLoopMode(mode: LoopMode)
    suspend fun toggleLoopMode()                          // NONE→ALL→ONE→NONE（Finamp 次序）

    // —— 播放态 ——
    fun play() / fun pause() / fun togglePlayPause()

    // —— 快照 ——
    suspend fun persistSnapshot()                         // 防抖 500ms 写 queue_snapshot
    suspend fun restoreSnapshot(): Boolean                // 冷启调用；队列非空返回 true
}
```

### 9.4 关键算法语义（全部 JVM 可测）

**shuffle 开启**（`setPlaybackOrder(SHUFFLED)`）：先取 `nextUpIds = queue.nextUp.mapTo(LinkedHashSet()) { it.queueId }`；再取 `nextUpItems = items[currentIndex+1 .. currentIndex+nextUpIds.size]`；新 `items = listOf(current) + nextUpItems + items.minus(current).minus(nextUpItems.toSet()).shuffled()`，`currentIndex := 0`，`nextUpCount := nextUpIds.size`（NextUp 区段保序不打散——与 Finamp `NextUpShuffleOrder` 语义一致：NextUp 是用户明确的「紧接着播」承诺；previous+main 重排）。`player.setQueue(newItems, 0, positionMs)`。

**shuffle 关闭**：先按 `seq` 还原插入序，再按 `queueId` 身份把 NextUp 段整体锚回当前曲之后：`items := QueueOps.anchorNextUp(QueueOps.linearOrder(items), current.queueId, nextUpIds)`，`currentIndex := items.indexOfFirst { it.queueId == current.queueId }`，`nextUpCount := nextUpIds.size`，`player.setQueue(newItems, newIndex, positionMs)`。

**NextUp 身份不变量（`setPlaybackOrder` 两个分支都必须满足）**：整列重排前固定 `nextUpIds`（重排前 `queue.nextUp` 的 `queueId` 集合）；重排后必须同时满足——(a) `nextUpIds` 中所有曲目在 `items` 中**连续紧随** `currentIndex`，且保持入参相对序；(b) `currentIndex` 指向当前曲 `queueId` 所在下标；(c) `nextUpCount == nextUpIds.size`。即「物理序 = 播放序」重排时，NextUp 区段随 `queueId` **身份**保持连续，`nextUpCount` 必须依身份集合**同步重算**而非沿用旧数值——仅按 `seq` 排序会把后点播曲目推到队尾，旧计数便错误指向主队列曲目。实现取证：`QueueManager.kt:497-531`（两分支统一 `nextUpCount = nextUpIds.size`）、`QueueOps.kt:25-67`（`shuffledOrder`/`anchorNextUp`）；回归用例 `QueueManagerTest.kt:257-320`（LINEAR 重排与 SHUFFLED 往返后 NextUp 身份保持）。

**`addNext(tracks)`**：分配新 `queueId/seq`；`items.addAll(currentIndex+1, newItems)`；`player.addMediaItems(currentIndex+1, mediaItems)`；`nextUpCount += tracks.size`。（乱序下同理——插入的是播放序紧跟位，保证「下一首就播」。）

**`appendToNextUp(tracks)`**：插入点 `currentIndex+1+nextUpCount`；`nextUpCount += n`。

**`skipByOffset(offset)`**：

```kotlin
val n = items.size; if (n == 0) return
var target = currentIndex + offset
if (target >= n) {
    if (loopMode == LoopMode.NONE) { /* seek 到当前曲尾让播放器自然结束（Finamp 同款 hack，保事件链） */ player.seekTo(player.duration); return }
    target %= n
}
if (target < 0) {
    if (loopMode == LoopMode.NONE) target = 0 else target = ((target % n) + n) % n
}
player.seekTo(target, 0)
```

**`moveQueueItem(from, to)`**：合法域 `from,to ∈ [currentIndex+1, size)`（previous/current 禁拖——UI 层只给未来区段拖动手柄）。`items.move` + `player.moveMediaItem(from, to)`；`nextUpCount` 依区间交叉重算（拖入/拖出 NextUp 边界）。乱序下语义 = 在播放序中移动（物理序即播放序，天然成立）。

**`removeQueueItem(i)`**：`player.removeMediaItem(i)`；`items.removeAt(i)`；`i < currentIndex → currentIndex--`；`i == currentIndex` → ExoPlayer 自动接下一项（`currentIndex` 不变，值指向原下一项）；NextUp 边界重算。队列空 → `stop+clear`。

**`clearNextUp`**：`player.removeMediaItems(currentIndex+1, nextUpCount)`；`nextUpCount=0`。

**`replaceUpcoming`**：删 `items[currentIndex+1..end)`（nextUp+main）后 `addToQueue(newTracks)`（插入序尾随；乱序时尾随播放序尾）。

**`Player.Listener.onMediaItemTransition`**：`player.currentMediaItemIndex` 回写 `QueueState.currentIndex`（外部拖动/自动连播都走此通道）；`onTimelineChanged`/`onEvents` 后 `persistSnapshot()`。

### 9.5 `TrackRegistry`

`@Singleton` `ConcurrentHashMap<String, Track>`：`QueueManager` 在 `playQueue/addNext/appendToNextUp/addToQueue/replaceUpcoming` 时 `putAll(tracks)`；`removeQueueItem/clearAll` 清孤儿（引用计数不必精确——LRU 到 2×MAX_QUEUE_SIZE 挤 oldest）。`StreamUrlResolver` 经它取 provider 凭据（`bv_/yt_/qq_` id 本身也含最小凭据，registry 命中只是更全）。**队列清空即全清。**

### 9.6 快照持久化与恢复

`QueueSnapshotEntity` 单行 `json`：

```kotlin
@Serializable data class QueueSnapshot(
    // @EncodeDefault(ALWAYS) 强制落盘——JsonUtil 全局 encodeDefaults=false
    // 会吞掉 =VERSION 的默认值，不落盘则下方版本闸失效
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val version: Int = VERSION,
    val savedAt: Long,
    val items: List<SnapshotItem>,          // {queueId, seq, track, source}（track 为完整序列化）
    val currentIndex: Int, val nextUpCount: Int,
    val order: PlaybackOrder, val loopMode: LoopMode,
    val source: QueueSource?, val positionMs: Long,
)
```

- 触发：所有结构变更/暂停/进度停止超 5s/`onTaskRemoved`/`Application onStop`——防抖 500ms 汇聚为一次 `dao.upsert`。
- 恢复：`restoreSnapshot()` 在 `attachPlayer` 后执行：`player.setMediaItems(items.map{toMediaItem}, currentIndex, positionMs)`、`playWhenReady=false`（恢复后不自动播——Finamp 行为）；UI 进 miniplayer「上次队列」态。
- 失败兜底：json 解析失败/版本不符（`snap.version != QueueSnapshot.VERSION`，`QueueManager.kt:803-807`）→ 删行返回 false。`version` 经字段级 `@EncodeDefault(ALWAYS)` 真实落盘（`QueueSnapshot.kt:14-19`；`JsonUtil.json` 全局 `encodeDefaults=false`，`JsonUtil.kt:9-13`），版本闸对异版本载荷真实生效。

### 9.7 性能注意

- `setMediaItems` 整列重建在 5000 项量级为 O(n) binder/对象开销——shuffle toggle/restore 只发生在用户操作点，可接受。进一步优化（可选）：只替换 `items` 变化段 + `moveMediaItem` 微操作；v1 不做。
- `items` 用 `ImmutableList`/`List`（复制写——结构变更全量 copy；5000 项 copy 开销 µs 级）。

---

## 10. 歌词系统（`core/lyrics/`，U3）

### 10.1 `LrcParser`（与 Web 端逐语义对齐）

```kotlin
object LrcParser {
    private val TIME_TAG = Regex("\\[(\\d+):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]")
    private val INLINE_TAG = Regex("<\\d+:\\d{1,2}(?:[.:]\\d{1,3})?>")
    private val OFFSET_TAG = Regex("(?im)^\\s*\\[offset:\\s*([+-]?\\d+)\\s*\\]")

    fun offsetMs(text: String?): Long? = OFFSET_TAG.find(text ?: "")?.groupValues?.get(1)?.toLongOrNull()

    data class Line(val timeMs: Long, val text: String)

    fun parse(text: String?, fallbackOffsetMs: Long? = null): List<Line> {
        if (text.isNullOrBlank()) return emptyList()
        val offset = (offsetMs(text) ?: fallbackOffsetMs ?: 0L)
        val out = ArrayList<Line>(64)
        for (rawLine in text.split('\n')) {
            val tags = TIME_TAG.findAll(rawLine).toList()
            if (tags.isEmpty()) continue
            val body = rawLine.replace(TIME_TAG, "").replace(INLINE_TAG, "").trim()
            if (body.isEmpty()) continue
            for (m in tags) {
                val msFrac = m.groupValues[3].padEnd(3, '0').toLongOrNull() ?: 0L   // .5→500 .25→250 .123→123
                val t = m.groupValues[1].toLong()*60_000 + m.groupValues[2].toLong()*1000 + msFrac - offset
                out += Line(max(0, t), body)
            }
        }
        return out.sortedBy { it.timeMs }    // 稳定排序——多时间戳/重行保序
    }
}
```

要点（单测覆盖）：
- 一行多时间戳展开为多行；行内增强 LRC `<mm:ss.xx>` 剥掉。
- `[offset:±ms]` 行首锚定；正值=整体提前（`显示时间 = 标签时间 - offset`）。
- `fallbackOffsetMs`：翻译词常缺自己 `[offset:]`，用主词 offset 兜底。
- 排序后行集按时序。

### 10.2 翻译合并 `mergeTranslations`（双指针 O(n+m)，±0.5s 窗口）

```kotlin
fun mergeTranslations(primary: List<Line>, trans: List<Line>): List<LyricLine> {
    var j = 0
    return primary.map { p ->
        while (j < trans.size - 1 && abs(trans[j+1].timeMs - p.timeMs) <= abs(trans[j].timeMs - p.timeMs)) j++
        val t = trans.getOrNull(j)?.takeIf { abs(it.timeMs - p.timeMs) < 500 }?.text ?: ""
        LyricLine(p.timeMs, p.text, translation = if (t == p.text) "" else t)   // 同文视为未译
    }
}
```

`LyricLine = {timeMs, text, translation?, romaji?}`；`romalrc` 走同一 merge 作为第三字段。

### 10.3 `LyricsRepository` 取词链

```kotlin
suspend fun fetch(track: Track): LyricsResult = when {
    FILE_TRACK_ID_RE.matches(id) ->
        downloads.lyricsFile(id)?.let { parseLocal(it) } ?:                            // 本地 lrc/txt 工件命中即返
            api: GET /downloads/songs/{id}/file?playlistId=local_uploads&kind=lyrics   // 未命中 → 服务端歌词工件兜底一跳
            → 404/异常/空白原文归一本地退化（对齐 web on-demand 取词语义），不再级联外链
    track.qq != null || QQ_TRACK_ID_RE.matches(id) ->
        api: GET /qq/lyric?mid=<songmid> → {lyric, trans} → parse+merge（base64 服务端已解）
    else -> {
        // 1) GET /lyric?id=<neteaseId>：{lrc.lyric, tlyric.lyric, romalrc.lyric} → parse(lrc) + parse(tlyric, fallback=lrc.offset) + merge
        // 2) lrc 为空 / 无时间戳行 → GET /lyric/external?id=&title=&artist=&duration=<秒>：
        //    {code,lrc,plain?,source,extId,synced}；404 → null；synced=false → 纯文本不分行时间（单行块展示）
        // 3) 仍空 → LyricsResult.Empty
    }
}
```

- `LyricsResult = data class(lines: List<LyricLine>, synced: Boolean, source: String?, extId: String?)`；`synced=false` 时 `lines` 为按 `\n` 分段的纯文本（`timeMs=-1` 哨兵）。
- `song-meta` 校准（可选 UI）：`GET /song-meta/<id>` 拿 `offsetMs`；歌词屏 ±0.5s 步进调整 → `PUT /song-meta/<id> {offsetMs}`（0=复位）；应用方式 `displayTime = positionMs + offsetMs`。
- 下载场景：解析出的**词源原文**（合并形态 LRC——主词+同戳 roma/trans 层行 `mergeLrcText` 产物，或 external `lrc`/`plain` 原文）落 `<trackId>.<ext>.lrc`（§11）。

---

## 11. 下载系统（`core/download/`，U4）

### 11.1 方案对比与选型

| 方案 | 机制 | 匹配度 |
|---|---|---|
| A. Media3 `DownloadService` + `ProgressiveDownloader` | ExoPlayer 官方下载面：`DownloadManager`+任务调度（`Scheduler`/`PlatformScheduler`=JobScheduler）+ `SimpleCache` 存储 + 前台服务通知全套 | 存储落 `SimpleCache` span 档，**与要求的工件布局不兼容**（§11.3 音频+封面+歌词三件式自定义命名）；`cover/lrc` 件还得另起管线；断点续传由 `SimpleCache` 管理而我们希望文件即播（`file://` 直给 `FileDataSource`）；`ProgressiveDownloader` 面向 manifestless 渐进流但件名由 cache 内部决定。功能过剩、形态不符 |
| B. OkHttp 协程下载器 | `suspend` 函数流式写文件 + Room 状态机 + 自管前台服务 | **选定**：文件布局完全自控；媒体源是普通文件即得 `file://` 播放；`file_` 工件本质也是 HTTP 文件拉取同一条路径；断点续传（Range）与配额检查自行实现可控；代码量小 |

> Finamp 用 `background_downloader`+自有文件目录（非 ExoPlayer cache），同样的取舍逻辑。

### 11.2 组件

```kotlin
// 示意骨架——实线已端口化平移 commonMain（TrackDownloadManager.kt:83-97）：
// okHttp/api/ConnectivityObserver 等宿主依赖换成 DownloadTransport/
// DownloadPlanResolver/DownloadNetworkPort/DownloadServiceController/
// NetworkChangeSignal/DownloadWakeLock 等端口
class TrackDownloadManager(
    private val dao: DownloadDao, private val transport: DownloadTransport,
    private val layout: DownloadLayout, private val settings: SettingsRepository,
    private val scope: CoroutineScope, /* …其余端口/dispatcher/clock 注入 */
) : LocalFileLocator {
    val downloads: Flow<List<DownloadEntity>>          // DAO Flow 直通
    fun enqueue(track: Track, playlistId: String?)     // 幂等：COMPLETED/RUNNING 态直接返回
    fun enqueueAll(tracks: List<Track>, playlistId: String?)
    fun pause(trackId: String) / fun resume(trackId: String)
    fun cancel(trackId: String)                        // 删行+删文件
    fun cancelAll()
    suspend fun retryFailed()
    // LocalFileLocator:
    override suspend fun audioFile(trackId)  = dao.completed(trackId)?.filePath?.let(::File)?.takeIf{it.exists()}
    …
}
```

- 内部 `Channel`/`Mutex` 串行消费（并发度 2——`Dispatchers.IO` bounded parallelism），每任务写 `.part` 文件 → 完成 `rename` 原子落位。
- **传输层实线分平台**：`DownloadTransport` 契约即 `.part`+`Range` 续传口径（206 起偏校验/416·错位清档重试/200 截断重写，`core/download/DownloadTransport.kt:23-48`）——Android actual `OkHttpDownloadTransport` 薄包 `OkHttpDownloader`（`DownloadAdapters.kt:47-82`）；iOS actual `IosUrlSessionDownloadTransport` 凭据分轨双会话（§11.6）。
- Android `DownloadExecutorService`（manifest 已注册，`dataSync` FGS）：活跃任务 >0 时 `startForeground` 挂进度通知，队列清空 `stopSelf`——进程死亡场景的任务在下次冷启动由 `recoverStaleStates`（Room `RUNNING→QUEUED`）续跑；iOS 无 FGS 等价——净荷轨由 NSURLSession daemon 代管、凭据轨走同一条 `RUNNING→QUEUED` 恢复（§11.6）。
- 通知：channel `meowsync_downloads`，聚合进度条（`通知 = "正在下载 x/y"`，点击跳 downloads 路由）。
- Wi-Fi only：`settings.wifiOnly.first()` 为 true 且当前非 unmetered → 任务停留在 `QUEUED`，注册 `NetworkCallback` 监听切 Wi-Fi 恢复。

### 11.3 文件布局与下载流程

```text
filesDir/downloads/<trackId>.<ext>          # 音频
filesDir/downloads/<trackId>.<ext>.cover    # 封面
filesDir/downloads/<trackId>.<ext>.lrc      # 歌词（LRC 或纯文本）
filesDir/downloads/.tmp/<trackId>.part      # 下载中
# iOS 净荷轨追加：.tmp/<safe>.resume（S1B_RESUME_MAGIC 信封 resumeData）、
# .tmp/<safe>.staged.part（daemon 完成物暂存）——均入 reapOrphanParts 清扫面（§11.6）
```

`ext` 来源优先级：响应 `Content-Type`/`Content-Disposition` → URL 尾缀 → `mp3` 兜底。

下载单首完整流程：
1. `enqueue` → `state=QUEUED`。
2. Worker：`RUNNING` → `resolveStream`（复用 §8.6 resolver 的纯 URL 路径——不含本地自检）拿最终 URI；`DownloadTransport.download` 执行（Android `OkHttp` GET `readTimeout=0` 流式；`Range: bytes=<已下载>-` 支持续传，响应 206 时续写 `.part`，200 时重头写；iOS 分轨见 §11.6——凭据轨 `.part`+Range 同口径，净荷轨中断续传走 `.resume` resumeData）。
3. 每 ~256KB 更新 `bytes/progress`（throttle 300ms 落库）。
4. 音频完成后：封面 `coverUrl → .cover`（无封面跳过）、歌词 `LyricsRepository.rawLrc(id) → .lrc`（无词跳过）——两个副工件失败**不置 FAILED**，只记 `error` 备注。
5. `state=COMPLETED, downloadedAt=now`；`filePath` 写相对路径。

### 11.4 失败与状态机

```text
∅ → QUEUED（enqueue 建行/FAILED·PAUSED·幽灵 COMPLETED 重排队）
QUEUED → RUNNING → COMPLETED
       │    ├→ PAUSED（用户暂停/网络断开 error=NETWORK）
       │    ├→ FAILED（IO/4xx/5xx/存储不足；error 记因）
       │    └→ QUEUED（recoverStaleRunning 冷启动残留回队）
       └→ PAUSED（用户暂停）
PAUSED → QUEUED（resume/网络恢复 error=NETWORK 限定）
FAILED → QUEUED（retry/retryFailed——downloadErrorRetryable 过滤确定性败）
COMPLETED → QUEUED（D9 自愈：行在件亡重排队）
任意态 → 物理删行（cancel/cancelAll/purgeForServerSwitch——无 CANCELLED 行态）
```

实线对账（`DownloadState.LIVE_TRANSITIONS` 钉表，10 条活迁移；`CONTRACT_ONLY_TRANSITIONS` 2 条契约保留——`markComplete` 的 PAUSED/FAILED→COMPLETED 无生产调用方）。词表密封为 `DownloadState` 枚举（列仍 TEXT，`DownloadStateConverters` codec，存量未知/死词坍缩 FAILED）。

- **存储不足**：enqueue 前 `StatFs.availableBytes < ContentLength+64MB` → 直接 `FAILED(INSUFFICIENT_STORAGE)` + toast。
- **权限**：app 私有目录无需运行时权限；`filesDir` 写失败（极端 IO）归 `FAILED(IO)`。
- **401+x-ms-auth**：cookie 失效 → 任务 `FAILED(AUTH)` + 会话事件走全局流程。
- 清理孤儿 `.part`：冷启动 `reapOrphanParts()`（>24h 残件删；iOS 侧 `.resume`/`.staged.part` 同入清扫面，§11.6）。

### 11.5 下载管理 UI 契约（U7 消费）

`downloads` Flow 驱动列表：进度条/状态徽标/暂停-继续-删除；顶部「全部重试失败」「仅 Wi-Fi」开关；条目点击若 COMPLETED → 询问播放（构造单曲队列）。

### 11.6 iOS 传输层（NSURLSession 凭据分轨双会话）

iOS 侧 `DownloadTransport` 实线为 `IosUrlSessionDownloadTransport`（`iosMain` `core/download/IosUrlSessionDownloadTransport.kt`，装配与分轨记档 `di/IosModules.kt:485-518`）。**路由谓词即注入谓词**：`serverCredentialHeaders(url)`（`iosMain` `core/network/ServerCredentialHeaders.kt:136-166`——server-host 门控且命中 `/downloads/`、`*/img-proxy`、`*/stream` 等受护段才注入 `Cookie`/`x-download-token`）一次算定兼作分轨判定（`IosUrlSessionDownloadTransport.kt:331-338`）：

- **凭据轨**：返回**非空**（本请求将携带会话凭据）→ 默认（前台）会话 `dataTask`（`sessionFg`，`IosUrlSessionDownloadTransport.kt:184-185`）。`willPerformHTTPRedirection` 只在前台会话逐跳回调——跨域 302 时 `mutableCopy` 摘除 `Cookie`/`x-download-token`/`Authorization` 后放行（`IosUrlSessionDownloadCredentials.kt:68-100`、`SESSION_CREDENTIAL_HEADERS` 定义 `core/network/ServerCredentialHeaders.kt:19`），同域原样放行；续传面 = `.part`+`Range`（与 `OkHttpDownloader` 同口径：206 `Content-Range` 起偏校验/416·错位清档重试一次/200 截断重写）。
- **净荷轨**：返回**空**（外部 provider 直链/免鉴权路径）→ 后台会话 `downloadTask`（`sessionBg`，`backgroundSessionConfigurationWithIdentifier`，`IosUrlSessionDownloadSession.kt:54-64`；生产 identifier `IOS_BACKGROUND_DOWNLOAD_SESSION_ID`，`di/IosBackgroundSessionBridge.kt:15`）。Apple 明文 background 会话恒自动跟跳重定向、不回调凭据门——「daemon 永不持会话凭据」由构造保证：注入表为空，出站再经 `withoutSessionCredentials` 机械摘帽一遍防注入面回归（`IosUrlSessionDownloadCredentials.kt:28-44`）。`backgroundSessionIdentifier` 缺位（非生产注入）则无净荷轨，全部走凭据轨。
- **挂起代管边界**：凭据轨挂起后**不由 daemon 代管**——按失败收口：引擎仅断网态记 `PAUSED`（`!connectivity.isOnlineNow()`，`TrackDownloadManager.kt:738-743`），在线态挂起归 `FAILED`；两态 `.part` 续传凭据均保留（FAILED 行 `.part` 在 `protectedNames` 内，`TrackDownloadManager.kt:174-193`），`.part`+Range 续传口径不变（=启用后台会话前的既有语义，与 Android 现行口径对齐）；净荷轨挂起/杀进程由 daemon 代管，事件回放经 `handleEventsForBackgroundSession`（`IosUrlSessionDownloadTransport.kt:253-254`、`IosUrlSessionDownloadEvents.kt:59-97`）+ Swift 壳 `handleEventsForBackgroundURLSession`（`IosBackgroundSessionBridge.kt:45-65`、`iosApp/iOSApp.swift:27-36`）收口。两轨 delegate 事件按会话分表（`taskIdentifier` 仅会话内唯一，`IosUrlSessionDownloadTransport.kt:197-213`）。
- **续传凭据分件**：凭据轨 `.part`+Range 原口径（无 resumeData 机制）；净荷轨 `.part` 只在成功收口时产出，中断续传由 resumeData 承载——捕获走 `cancelByProducingResumeData`/`didCompleteWithError` 的 `NSURLSessionDownloadTaskResumeData` userInfo（`IosUrlSessionDownloadTransport.kt:418-425`、`IosUrlSessionDownloadTransport.kt:536-544`），原子落盘 `.tmp/<safe>.resume` 且带 `S1B_RESUME_MAGIC` 信封前缀（`IosUrlSessionDownloadArtifacts.kt:108-134`、魔数定义 `IosUrlSessionDownloadArtifacts.kt:76`）；消费侧信封门——无魔数的旧版件按死信删除整下，不把内嵌凭据的旧请求喂回自动跟跳的 daemon（`IosUrlSessionDownloadArtifacts.kt:87-95,146-161`）。`.resume`（`<part 名去 .part>.resume`，`resumePathFor`）纳入 `reapOrphanParts` 清扫面且非终态行同名件受 `protectedNames` 保护；`.staged.part` 以 `.part` 后缀入同一清扫面但刻意不入 protectedNames（中止残留按孤儿超龄清——`IosUrlSessionDownloadArtifacts.kt:30-55`、`commonMain` `core/download/DownloadLayout.kt:64-78,112-134`、`TrackDownloadManager.kt:174-193`）。
- **杀进程兜底**：净荷轨 daemon 事件回放入空表早返（daemon tmp 被弃）——已捕获 `.resume` 的走 `downloadTaskWithResumeData` byte 级续传，未捕获窗口由引擎 DB 行 `RUNNING→QUEUED` 恢复兜底全量重下；凭据轨与 Android 同走 `.part`+Range 兜底。裸 NSURLSession 不经 ktor 插件链，server host:port 应答/IO 失败由传输层自行回灌 `ServerReachability.noteContact`/`noteFailure`（`ServerContactInterceptor` 等价口径——任意 HTTP 应答证活、非取消传输层错误记账，`IosUrlSessionDownloadReachability.kt:18-53`）。

---

## 12. 同步系统 `SyncRepository`（`core/data/`，U2）

### 12.1 目标与边界

- **拉全量/增量**：`GET /sync/pull?since=<seq>`，应用进 Room。
- **只推**：`playlist:<id>` **墓碑**（本地删除用户歌单时）、`lib:index`（本地删除/改名后 index 文档更新）与**白名单 `doc:*`**——`doc:meowsync-play-history`/`doc:meowsync-playlist-history` 两个播放历史整文档（`PlayHistoryWriter` 本端播放写库回推，与 Web `useHomeFeed` 同 slimTrack/prepend-去重-20 条口径；wire 上 value 是 JSON 字符串原语）。**其余 `doc:*` 仍禁推**——Web 端 doc 是 localStorage 原始串全量覆盖语义，非白名单 doc 本端无写侧口径，推了只会制造冲突。
- Android 本地对 `playlist:` 的写仅限「删除」与「元数据修改（lib:index 字段）」——不创建/编辑歌单内容（Web 端职责）。用户歌单里的曲目在本端**只读**。

### 12.2 拉取流程

```kotlin
suspend fun pullAll() = withContext(Dispatchers.IO) {
    var since = syncMeta.getSince()               // 持久水位线
    var hasMore: Boolean
    do {
        val page = api.syncPull(since)
        if (page.reset == true) resetLocalTables()        // 水位越顶自愈：清空三张表
        db.withTransaction {
            page.items.forEach { applyItem(it) }
            page.items.maxOfOrNull { it.seq }?.let { syncMeta.setSince(it) }
        }
        since = syncMeta.getSince()
        hasMore = page.hasMore == true
    } while (hasMore)
    syncMeta.set("lastPullAt", now())
}
```

- `applyItem`：key 前缀路由——`playlist:` → `SyncedPlaylistEntity`（`rawJson=value.toString()`，`deleted` 时删行+记 `playlist_tombstone(pushed=true)`——远端墓碑即权威删除）；`doc:`/`lib:` → `SyncedKvEntity`；**墓碑（value=null）正常落库**（deleted=1）。
- LWW：`item.updatedAt > local.updatedAt` 才覆盖；相等取远端（服务端已裁决）。
- `seq` 只进不出——**禁止**把它当 updatedAt 用、`serverTime` 禁止喂回 `since`。

### 12.3 推送流程

```kotlin
suspend fun pushPending() {
    val tombs = dao.tombstones(pushed=false)                  // 本地删单产生的未推墓碑
    val dirtyKvs = dao.kvDirty()                              // localDirty=1 行（lib:index + 白名单 doc:*）
    val changes = tombs.map { SyncChange("playlist:${it.playlistId}", null, it.deletedAt, deleted=true) } +
                  dirtyKvs.mapNotNull { kv ->                 // lib:index→对象值；doc:*→JsonPrimitive(原文串)
                      when {                                  // updatedAt=行存写时刻戳（Web metaTs 同口径），非发送时刻
                          kv.key == "lib:index" -> SyncChange(kv.key, json.parseToJsonElement(kv.valueJson!!), kv.updatedAt, kv.deleted)
                          kv.key in PUSHABLE_DOC_KEYS -> SyncChange(kv.key, kv.valueJson?.let { JsonPrimitive(it) }, kv.updatedAt, kv.deleted)
                          else -> null
                      }
                  }
    if (changes.isEmpty()) return
    val resp = api.syncPush(SyncPushRequest(changes))
    dao.withTransaction {
        // 实线形态：conflicts 是 {key, item:SyncItem} 嵌套行——外层 key 权威铺平 item
        resp.conflicts.forEach { c -> applyItem(c.item.copy(key = c.key)) }
        // 实线形态：applied 是 key 字符串数组
        resp.applied.forEach { key ->
            if (key.startsWith("playlist:")) dao.markTombstonePushed(key.substringAfter(':'))
            else dao.clearLocalDirty(key)                     // kv applied（lib:index/白名单 doc:*）统一清脏
        }
        // rejected：记录日志；invalid key/future-ts 是客户端 bug——不应静默重试
    }
}
```

> 实线取证：`SyncRepository.kt:262-283`（`for (c in resp.conflicts) applier.applyItem(store, c.item.copy(key = c.key))` / `for (key in resp.applied)`）；模型见 `core/model/Sync.kt:42-55`。**旧稿的 `resp.conflicts.forEach { applyItem(it) }` 与 `applied.key` 形态已废弃**——`applied` 无 `.key` 属性（元素即 key 字符串）。

- 本地删除歌单：`deleteSyncedPlaylist(id)` = 删行 + `playlist_tombstone(id, deletedAt=now, pushed=false)` → 调度 push（防抖 1.5s 汇聚，失败指数退避 2s→60s）。
- `lib:index` 在「本地删除歌单/重排」后按当前 `synced_playlist` 存活集重建（保留远端文档中我们不认识的字段——**读改写**而非整建）。
- 触发点：应用启动一次、回前台（>60s）一次、本地删除后防抖、播放历史写入（`PlayHistoryWriter` → `updatePushableDoc`）后防抖、网络恢复回调。

### 12.4 持久墓碑表

`playlist_tombstone` 作用等价 Web `plTomb`：pull 到「本端已删但远端滞后回旧值」的歌单时——若 `tombstone.deletedAt > item.updatedAt` **拒收**（防止删除复活）并重新标 `pushed=false` 回推墓碑；`item.updatedAt ≥ tombstone` 则远端真改过 → 复活合法，表项作废。表有界：cap **512**，超出挤最旧戳（与 Web 端 `PL_TOMB_CAP` 同口径）。

### 12.5 用户歌单展现

`Library tab` 数据源 = `lib:index`（索引）+ `synced_playlist` 行。点击进入 `playlist/{id}` 路由（`lib:` 前缀变体），屏幕按 `rawJson` 展开 `tracks` 渲染。`doc:meowsync-play-history`/`doc:meowsync-playlist-history` → History 屏（§13.6）。

---

## 13. UI 架构与导航（Compose Material3）

### 13.1 路由表

| Route | 用途 | owner |
|---|---|---|
| `onboarding` | 首次配置 server URL + ping 验证 | U7 |
| `login` | 登录 / setup 双模（`?setup=true`） | U7 |
| `home` | 双 Tab：**library**（同步下来的用户歌单 + 下载伪单）/ **archives**（`/playlists` 服务端歌单） | U5 |
| `playlist/{id}` | 歌单详情。`id` 编码：`<scope>_<raw>`——`lib_<webId>`（同步用户歌单）、`srv_<dbId>`（服务端歌单）、`nc_<neteaseId>`（远端未导入网易云歌单）；`upl` = local_uploads（实为 `srv_<local_uploads行id>`，从 archives 列表带过来） | U5 |
| `search` | 搜索页：suggest/hot/结果 | U5 |
| `player` | 全屏播放页 | U6 |
| `queue` | 队列页（Previous/NextUp/Queue 三区段+编辑） | U6 |
| `lyrics` | 歌词页（滚动同步+翻译+可选 offset 校准） | U6 |
| `downloads` | 下载管理 | U7 |
| `settings` | 设置 | U7 |
| `history` | 播放历史（`doc:` 同步数据） | U5 |

启动路由决策：**先消费换服迁移滞留标记**——`pending_server_switch_url` 非空（上次迁移 flip 落盘后清域被截断）→ `PendingServerSwitchResumer.resumePendingServerSwitch()` 幂等重放「flip 写标记目标址+清 CookieJar → `ServerSwitchJanitor` 全量清域 → 清标记」（唯一实现三处共用：`OnboardingViewModel.init`、Android `MainActivity.onCreate`、iOS `MainViewController`——`core/data/PendingServerSwitchResumer.kt:57-96`、`MainActivity.kt:107-117`、`MainViewController.kt:156-169`；读标记 5s 上限超时按「无标记」降级，非 URL 脏标记经 `serverSwitchKey` 卫句告警+丢弃，`PendingServerSwitchResumer.kt:65-76`、`PendingServerSwitchResumer.kt:98-128`）；然后 `serverUrl` 空 → `onboarding`；否则 `/auth/status` → `setupRequired` → `login?setup=true`；`!authenticated && authEnabled` → `login`；否则 → `home`。

### 13.2 壳层与 MiniPlayer

```kotlin
// AppScaffold 用槽位接 MiniPlayer——U5 声明槽，MainActivity 注入 U6 的 MiniPlayer()（见 §17.5 契约）
Scaffold(
    bottomBar = {
        Column {
            miniPlayerSlot()      // 内部按 currentRoute 判显隐 + queueState.current 判空
            if (currentRoute == "home") HomeTabBar(...)   // 仅 home 用 tab 条；其他页 TopAppBar 返回键
        }
    }
) { padding -> NavHost(modifier = Modifier.padding(padding)) { … } }
```

- MiniPlayer 出现在除 `player`/`queue`/`lyrics`/`onboarding`/`login` 外所有页面；`queueState.current != null` 才显示。
- MiniPlayer 内容：封面缩略（Coil）、标题/艺人、播放暂停/下一首、进度细条；点击扩到 `player`；长按显示 track menu（可选）。

### 13.3 主题

- `MeowSyncTheme`：Material3 `darkColorScheme` 基线 + **荧光绿 accent**（呼应 Web 端绿色霓虹风）：`primary = Color(0xFF7CFC4E)` 系（Pixel 系圆角、不用像素字体——M3 默认字体 + `labelLarge` 收紧字距即可）；支持 `theme_mode` 三态。
- 空/载/错三态组件：`EmptyState(icon, title, subtitle?)` / `LoadingBox` / `ErrorState(message, onRetry)`——`ui/components/` 公共件。

### 13.4 分屏要点

- **home/library tab**：`LazyColumn` 歌单卡（封面+名+trackCount+「已下载 x」徽标）；顶部「最近播放」横排（来自 `doc:meowsync-play-history`）；下拉刷新触发 sync pull。
- **home/archives tab**：`/playlists` 列表 + 「从网易云 ID 导入」FAB/输入框 + 每行「刷新/删除」菜单 + 「下载整单」按钮。
- **playlist/{id}**：头部封面+标题+「播放/乱序播放/下载」FAB 行；曲目 `LazyColumn`（**keyed by index+id**；千曲单按需渲染——`LazyColumn` 天然虚拟化，但注意**不要**在列表项持对象引用做重型操作；封面走 §8.7 缩略 URL）；VIP 徽标；`file_`/`bv_`/`yt_`/`qq_` 来源小牌；点击 → `playQueue(tracks, i, source)`。
- **search**：`SearchBar` + suggest 下拉 + hot 标签云 + 结果双 Tab（单曲 cloudsearch / 歌单 search）；单曲行可「播/下一首播/加队列/下载」菜单；歌单跳 `playlist/nc_<id>`。
- **player**：封面大图（十字交叉渐隐）、进度条（可拖）、主控（prev/play/next）、模式控（shuffle/loop/speed 弹出）、副控（queue/lyrics/download 按钮）、下拉关闭手势。
- **queue**：三区段标题（「之前的播放」「Next Up」「队列」）+ 拖动排序（`reorderable` 手写或 `org.burnoutcrew` 系——**自实现** LazyColumn drag：长按进入编辑模式；依赖最小化）+ 左滑删除 + `clearNextUp` 按钮 + 底部「共 n 首」。
- **lyrics**：逐行高亮滚动（`LazyColumn` + `animateScrollToItem(currentLine)`；`currentLine = lines.lastIndexWhere { timeMs <= pos+offsetMs }`）；翻译行小字；`synced=false` 走居中静态文本；offset ±0.5s 校准按钮（可选）。
- **downloads**：见 §11.5。
- **history**：两个列表（最近曲目/最近歌单）来自 `synced_kv`。
- **settings**：§14。

### 13.5 状态约定

ViewModel 统一暴露 `StateFlow<ScreenState<T>>`：

```kotlin
sealed interface ScreenState<out T> {
    data object Loading : ScreenState<Nothing>
    data class Ready<T>(val data: T) : ScreenState<T>
    data class Error(val message: String, val retryable: Boolean = true) : ScreenState<Nothing>
}
```

加载→骨架屏/Spinner；错误→`ErrorState`+重试；空数据→`EmptyState`。

### 13.6 界面→数据依赖映射

| 屏 | 数据源 |
|---|---|
| library tab | `synced_playlist` + `lib:index`（Room Flow）|
| archives tab | `GET /playlists`（网络）+ 下载进度 join |
| playlist srv_ | `GET /playlists/:id` |
| playlist lib_ | `synced_playlist.rawJson.tracks` |
| playlist nc_ | `playlist_detail` + `playlist_track_all`（网络）|
| player/queue/lyrics | `QueueManager.queueState`/`playback` + `LyricsRepository` |
| history | `synced_kv`（doc:meowsync-play-*）|
| downloads | `downloads` Flow |
| settings | `SettingsRepository` + `SessionManager.state` |

---

## 14. 设置项（settings 屏）

| 项 | 类型 | 行为 |
|---|---|---|
| 服务器地址 | 文本 + 「测试连接」 | 保存前 ping 验证（§4.3）；改地址判等用 `serverSwitchKey` 请求口径归一键（scheme/host 小写+默认端口折叠+尾斜杠折叠一档，`core/data/ServerSwitchKeys.kt:22-36`——resumer 脏标记卫句与 submit 判等共用同一实现）——**异址或存在滞留 `pending_server_switch_url` 标记**（同址/首配提交也先消费滞留标记，防冷启续做把地址翻回旧目标，`OnboardingViewModel.kt:234-237`）→ `ServerSwitchJanitor.migrate` 在 `serverSwitchMigrationMutex` 临界区内「落迁移标记 → flip（写 server_url+清 CookieJar）→ 全量清域（download_token/qq 态/同步四表/队列快照+内存队列/下载行/歌词缓存/会话态复位）→ 清标记」（`ServerSwitchJanitor.kt:73-86`、`OnboardingViewModel.kt:246-269`；清标记委托续做器唯一实现 `PendingServerSwitchResumer.kt:130-143`/`OnboardingViewModel.kt:181-182`）；截断由 §13.1 启动钩子幂等续做，之后提示重新登录 |
| 账号 | 信息行 + 「退出登录」 | 显示 `auth/me` username；`logout` → 回 login；开放部署显示「未启用鉴权」 |
| 默认音质 | 单选 | `320000`（高音质）/`192000`（标准）→ `br` 参数与 `prefer=best` 映射 |
| 仅 Wi-Fi 下载 | 开关 | §11.2 |
| 主题 | 三态 | system/dark/light |
| 清除缓存 | 按钮 | Coil memory+disk cache + OkHttp 缓存目录清空（不下歌、不登出） |
| 下载令牌（高级） | 密码输入 | §4.9 `x-download-token`（部署启用 DOWNLOAD_TOKEN 时填） |
| 退出登录 | 按钮 | `POST /auth/logout` + CookieJar.clear + 回 login |
| 关于 | 行 | 版本号、构建、源码链接、`/ping` 结果 |

---

## 15. 单元测试计划（JVM，`./gradlew testDebugUnitTest`）

全部纯 JVM（不依赖 Android 框架类；`QueueManager` 测试用 fake `Player` 接口——`QueueManager` 依赖注入参数改为可替身接口 `QueuePlayer`（薄封装 ExoPlayer：`setMediaItems/addMediaItems/removeMediaItem/moveMediaItem/seekTo/repeatMode/…`），测试用 `FakePlayer` 记录调用序列）。文件放 `app/src/test/java/io/github/aimkiray/meowsync/`。

| 测试类 | 覆盖点 | 关键用例 |
|---|---|---|
| `LrcParserTest` | §10.1 | ① 单行多时间戳展开；② `[offset:+500]` 正值提前；③ 行内 `<mm:ss.xx>` 剥除；④ `.5`/`.25`/`.123` 毫秒分位 padEnd 语义；⑤ 无时间戳行剔除；⑥ fallbackOffsetMs 生效；⑦ 乱序输入排序 |
| `LyricMergeTest` | §10.2 | ① ±0.5s 边界（0.49 中，0.51 不中）；② 最近邻双指针推进；③ 同文译文压空；④ 译文缺时间戳用主词 offset 后仍能对齐 |
| `QueueManagerTest` | §9.4 | ① `addNext` 落 `currentIndex+1`；② `appendToNextUp` 落 `cur+1+nextUpCount`；③ `skipByOffset` 三 loop 态边界（越界 wrap / NONE 越界走 seek-to-end）；④ shuffle 开：当前曲锚定 index 0、其余重排、`nextUpCount` 保序；⑤ shuffle 关：`sortedBy(seq)` 还原；⑥ `moveQueueItem` 区间限 + nextUpCount 重算；⑦ `removeQueueItem` 当前项/前项；⑧ `clearNextUp`；⑨ `MAX_QUEUE_SIZE` 溢出拒绝；⑩ 快照 round-trip（序列化→恢复同序同位） |
| `StreamUrlResolverTest` | §8.6 | ① `file_` → `/downloads/…/file`；② `bv_xxx_p2` → `/bilibili/stream?bvid=&p=2&kind=audio`；③ `yt_` → `/youtube/stream?v=`；④ `qq_` → `/qq/stream?mid=`（+`prefer=best` 映射）；⑤ 数字 id → `song_url` `url:null`/`freeTrialInfo`/`unlockFailed` 三路不可播归因；⑥ 试听时长启发式（`time≤60000 && fee>0`）；⑦ `/audio-proxy` 相对路径拼 base；⑧ 本地 completed 下载优先于网络；⑨ br 降档重试 |
| `SyncRepositoryTest` | §12 | ① `since` 水位续拉（hasMore 翻页累加）；② LWW：`updatedAt` 小不盖大；③ 墓碑：pull deleted 行→删本地+记 tombstone；④ 本地删单 → push 仅 `playlist:` 墓碑 + `lib:index` + 白名单 `doc:`（**断言无白名单外 `doc:`**）；⑤ `conflicts` 回包采纳；⑥ `reset=true` 清表全量；⑦ tombstone 拒收滞后复活 |
| `ApiContractTest`（MockWebServer） | §4/§6 | ① `{code:500,message}` → `ApiException(code=500,httpStatus=200)`；② HTTP 401+`x-ms-auth: required` → `SessionExpired` 事件 + cookie 清；③ 裸 401 无头不触发；④ `_t` 注入在 API GET、不注入 `/audio-proxy`；⑤ `User-Agent` 头存在；⑥ CookieJar save/load roundtrip；⑦ `unwrap200` code!=200 抛 |
| `TimeoutInterceptorTest` | §6.4 | 路径匹配矩阵抽查（`/playlist_detail`→120s、`/lyric/external`→80s、默认 30s） |

Mock 策略：`MeowSyncApi` 由 `MockWebServer`+Retrofit 真实装配（验证拦截器链）；`LocalFileLocator`/`SettingsRepository` 用 fake。

---

## 16. 构建与验收

```bash
# 生成 wrapper（本机已有 brew gradle 9.8；AGP8.13 需要 Gradle 8.13+，锁定 8.14.3）
cd /Users/meow/Code/meowsync-android
gradle wrapper --gradle-version 8.14.3 --distribution-type bin

# 编译
./gradlew assembleDebug

# 单元测试（全部 JVM）
./gradlew testDebugUnitTest        # 与 ./gradlew test 等价（单模块）

# lint：首跑生成 baseline 后提交，后续跑以 baseline 为准（新增告警才 fail）
./gradlew lintDebug                # lint-baseline.xml 已存在则按基线校验
```

- `lint-baseline.xml` 在首次 `lintDebug` 产出后入库（`lint { baseline = file("../lint-baseline.xml") }`）；CI 口径「baseline 内告警豁免，新告警阻断」。
- 真机验收路径：onboarding 配 `http://<LAN-IP>:3101` → login → home 三 tab 浏览 → 歌单播放 → 通知/蓝牙 → shuffle/loop → 下载整单 → 关网播放已下载 → sync pull 看到 Web 端歌单。

---

## 17. 实现单元切分（U1–U7，文件域互不重叠）

**总约束**：所有实现都在单 `app` 模块同一源码集；「单元」是文件所有权 + 交付边界划分，可并行开发。跨单元只经接口/模型文件交互；**公共接口与模型文件整体归 U1/U2**，其他单元不得新增/修改共享文件（变更需协调）。

### 17.0 共享文件归口总表

| 文件 | owner | 内容 |
|---|---|---|
| `MeowSyncApp.kt`、`di/AppModule.kt`、`di/NetworkModule.kt` | U1 | 应用类、OkHttp/Retrofit/Json 提供 |
| `core/network/*`、`core/model/*`、`core/util/*` | U1 | 接口 + DTO + 序列化器 + 谓词 |
| `di/DatabaseModule.kt`、`core/data/*`（含 `LocalFileLocator` 接口、`QueueSnapshotDao`） | U2 | Room + DataStore + Sync |
| `di/PlaybackModule.kt`、`core/playback/*`、`core/lyrics/*` | U3 | 播放器与队列 |
| `core/download/*` | U4 | 下载 |
| `MainActivity.kt`、`ui/theme/*`、`ui/nav/*`、`ui/components/*`、`feature/home|playlist|search|history/*` | U5 | 壳与内容屏 |
| `feature/player/*`（Player/Queue/Lyrics/MiniPlayer + VM） | U6 | 播放 UI |
| `feature/onboarding|login|settings|downloads/*` | U7 | 鉴权/设置/下载管理 |

### 17.1 U1 —— 基础/网络/模型

**交付文件**：

```text
MeowSyncApp.kt
di/AppModule.kt                 # Json、SharedPreferences、@ApplicationScope scope
di/NetworkModule.kt             # OkHttpClient/Retrofit/MeowSyncApi/SessionCookieJar/providers
core/network/MeowSyncApi.kt
core/network/ApiException.kt
core/network/SessionCookieJar.kt
core/network/Interceptors.kt    # UA + AntiCache + TimeoutOverride + SessionExpiry
core/network/BaseUrl.kt         # ServerUrlStore + BaseUrlInterceptor（host 重写+前缀拼接）
core/network/SessionManager.kt  # events/state 总线（logout/onSessionExpired/applyStatus）
core/network/MusicRepository.kt # neteaseApi 封装 + ALLOWED 校验 + unwrap200
core/network/PingRepository.kt
core/model/Track.kt Artist.kt Album.kt …（§5 全部模型 + TrackMapper）
core/model/Auth.kt SongUrl.kt Lyrics.kt Playlists.kt Search.kt Sync.kt Misc.kt
core/util/IdPrefixes.kt JsonUtil.kt Serializers.kt（FlexibleStringIdSerializer/ArtistListSerializer）
core/util/CoverUrls.kt          # §8.7 归一+缩略
```

**依赖**：无（最底层）。**验收**：`ApiContractTest`/`TimeoutInterceptorTest` 全绿；`MusicRepository` 白名单越界调用抛 `IllegalArgumentException`；`SessionCookieJar` SP roundtrip；`FlexibleStringIdSerializer` 数字/字符串双形。

### 17.2 U2 —— 持久化/同步

```text
di/DatabaseModule.kt
core/data/AppDatabase.kt Entities.kt Daos.kt
core/data/SettingsRepository.kt
core/data/PlaylistCacheRepository.kt
core/data/SyncRepository.kt SyncApplier.kt
core/data/LocalFileLocator.kt      # 接口（U4 实现）
core/data/ConnectivityObserver.kt  # NetworkCallback 包装（U3/U4 消费）
```

**依赖**：U1。**验收**：`SyncRepositoryTest` 全绿；DB 迁移 smoke（`Room.inMemoryDatabaseBuilder` JVM 可测的 DAO 逻辑单测覆盖 LWW/tombstone 分支）；`synced_kv`/`synced_playlist`/`playlist_tombstone`/`queue_snapshot`/`downloads`/`sync_meta` 六表 DDL 与设计一致；**推送只含 `playlist:` 墓碑、`lib:index` 与白名单 `doc:*`**（静态检查断言无白名单外 `doc:` push 路径）。

### 17.3 U3 —— 队列/播放/歌词

```text
di/PlaybackModule.kt               # ExoPlayer/DataSourceFactory/MediaSourceFactory providers
core/playback/MeowSyncPlaybackService.kt
core/playback/QueuePlayer.kt       # ExoPlayer 薄封装接口（可测替身点）
core/playback/QueueManager.kt QueueState.kt QueueItem.kt QueueSource.kt
core/playback/QueueSnapshot.kt     # 快照序列化
core/playback/TrackRegistry.kt
core/playback/StreamUrlResolver.kt ResolvedStream.kt UnplayableException.kt
core/playback/StreamResolvingDataSourceFactory.kt
core/playback/PlaybackController.kt PlaybackUiState.kt
core/playback/MediaItemMapper.kt   # Track→MediaItem（extras provider）
core/playback/PlaybackErrorHandler.kt
core/lyrics/LrcParser.kt LyricsRepository.kt LyricLine.kt
```

**依赖**：U1（api/models）、U2（`LocalFileLocator`/`QueueSnapshotDao`/`SettingsRepository`/`ConnectivityObserver`）。**验收**：`QueueManagerTest`/`LrcParserTest`/`LyricMergeTest`/`StreamUrlResolverTest` 全绿；`MediaSessionService` 冷启→`attachPlayer`→`restoreSnapshot` 成功（集成项允许人工验证）；`meowsync://resolve/<id>` URI 经 `ResolvingDataSource` 解析为 http/file 终链（单测 fake resolver + Robolectric-free——resolver 纯逻辑部分单测，DataSource 集成段在 assembleDebug + 真机清单项）。

### 17.4 U4 —— 下载

```text
core/download/TrackDownloadManager.kt   # @Binds LocalFileLocator
core/download/DownloadLayout.kt         # 文件命名/StatFs
core/download/DownloadExecutorService.kt
core/download/DownloadNotifier.kt
core/download/OkHttpDownloader.kt       # Range 续传 + progress 回调
di/DownloadModule.kt
```

**依赖**：U1、U2（`DownloadDao`/`SettingsRepository`）。**验收**：`downloads` 表字段齐 §7.1；三件式落位 §11.3；`audioFile` 命中规则（COMPLETED+文件存在）；Wi-Fi 开关语义；`.part` 清理；`enqueue` 幂等。测试：`DownloadLayoutTest`/`DownloadStateMachineTest`（JVM）。

### 17.5 U5 —— 壳/歌单库/搜索 UI

```text
MainActivity.kt
ui/theme/Theme.kt Color.kt
ui/nav/Routes.kt MeowSyncNavHost.kt
ui/components/EmptyState.kt LoadingBox.kt ErrorState.kt TrackRow.kt CoverImage.kt
                 AppScaffold.kt MiniPlayerSlot.kt（签名见跨单元契约）
ui/components/ScreenState.kt
feature/home/HomeScreen.kt LibraryTab.kt ArchivesTab.kt HomeViewModel.kt
feature/playlist/PlaylistScreen.kt PlaylistViewModel.kt PlaylistIdCodec.kt
feature/search/SearchScreen.kt SearchViewModel.kt
feature/history/HistoryScreen.kt HistoryViewModel.kt
```

**依赖**：U1/U2/U3/U4。**跨单元契约**：`MiniPlayerSlot` 声明 `@Composable fun MiniPlayerSlot(currentRoute: String?, onExpand: () -> Unit)`——U5 调、U6 实现（`feature/player/MiniPlayer.kt` 提供 `MiniPlayer` composable，`MainActivity` 组合两者；U5 单元开发期先用 stub）。**验收**：路由全通（Navigation 测试可选，人工清单验收）；千曲歌单 LazyColumn 滚动无 ANR；VIP/来源徽标；`srv_/lib_/nc_` 三种 playlist id 都能渲染。

### 17.6 U6 —— 播放/队列/歌词 UI

```text
feature/player/PlayerScreen.kt PlayerViewModel.kt MiniPlayer.kt
feature/player/QueueScreen.kt QueueViewModel.kt（三区段+拖拽+左滑删+clearNextUp）
feature/player/LyricsScreen.kt LyricsViewModel.kt（滚动同步+翻译+offset 校准）
feature/player/SpeedSheet.kt QualitySheet.kt
ui/components/TrackMenuSheet.kt
```

**依赖**：U3（`PlaybackController`/`QueueManager` StateFlow）、U1。**验收**：`skipToNext/Previous`/`skipByOffset` 按钮链路与 `QueueManager` 语义一致（loop ONE 下仍跳下一首）；三区段渲染 `previousCount/current/nextUp/mainQueue` 派生属性正确；歌词行高亮延迟 <200ms；`player`/`queue`/`lyrics` 三屏间导航往返不丢状态。

### 17.7 U7 —— 设置/下载管理/鉴权 UI

```text
feature/onboarding/OnboardingScreen.kt OnboardingViewModel.kt   # URL 输入+ping+保存
feature/login/LoginScreen.kt LoginViewModel.kt                  # setup/login 双模+429/401 提示
feature/settings/SettingsScreen.kt SettingsViewModel.kt AboutSheet.kt
feature/downloads/DownloadsScreen.kt DownloadsViewModel.kt      # §11.5
```

**依赖**：U1（`SessionManager`/`PingRepository`/`SettingsRepository`）、U2、U4。**验收**：onboarding→login→home 决策流按 §13.1；`authEnabled=false` 直达 home；429/401 错误文案；`x-download-token` 注入所有写请求（拦截器在 U1 提供 header provider 钩子，U7 只写 DataStore）；下载管理列表操作生效。

### 17.8 依赖图与并行性

```text
U1 ─→ U2 ─→ U3 ─→ U5
 │      │      ↘    ↑
 │      └─→ U4 ─→ U7
 │           └────────→ U5（歌单页下载按钮）
 └─────────────→ U7
```

完整边集：U5→{U1,U2,U3,U4}；U6→{U1,U3}；U7→{U1,U2,U4}；U3→{U1,U2}；U4→{U1,U2}；U2→{U1}。

- 严格并行段：U1 先行（接口冻结后 U2/U3/U4 并行）；U5/U6/U7 在各自依赖冻结后并行。
- 接口先行交付：U1 交付 `MeowSyncApi`/models/`SessionManager`/`MusicRepository`；U2 交付 DAO/`LocalFileLocator`/`SettingsRepository`；U3 交付 `QueueManager`/`PlaybackController`——UI 三单元拿到这些即可开工（fake 数据开发）。

---

## 18. 风险登记

| 风险 | 影响 | 缓解 |
|---|---|---|
| 明文 HTTP（`usesCleartextTraffic`） | 自建服务常见 `http://LAN`——Android 9+ 默认禁明文 | `network_security_config` 全开明文 + 文档提示；敏感部署自建议反代 HTTPS（cookie 带 `Secure` 也无碍）。iOS 侧有意收窄——`Info.plist` 仅 `NSAllowsLocalNetworking`，公网 `http://` 被 ATS 拒（-1022 → `CleartextBlocked` 引导文案，§4.3） |
| 签名/vault URL 过期 | 持久化的 URL 变死链 | 全程懒解析（§8.5）+ 不缓存 `song_url`；`bv_/yt_/qq_` 流走 302 重解析 |
| 千曲歌单 | 列表渲染/内存 | `LazyColumn` 虚拟化 + slimTrack 投影 + 封面缩略 URL；`playlist_track_all` 一次性加载内存约 ~3MB/千曲可接受 |
| `applicationId`/`app` 目录 | 独立仓库首次初始化 | §3 骨架照抄即生效 |
| 服务端超时口径 | 长任务（import/refresh/unlock）客户端先超时 | §6.4 超时矩阵按服务端内部上限对齐；UI 长任务用不确定进度条 |
| 裸 401 误判登出 | 登录页密码错误被当会话失效 | `x-ms-auth: required` 头才触发（§4.2） |
| `DOWNLOAD_TOKEN` 部署写拒 | sync push/playlist 删除 401 | 设置页可选令牌（§4.9） |
| CookieJar 只认 `ms_session` | 未来新增 cookie 语义失效 | 白名单字段数组化，扩展点注释 |
| `ResolvingDataSource` 在 loader 线程 runBlocking | 解析延迟阻塞加载 | 解析本身是网络调用必然阻塞；给 `withTimeout(30s)` 上限防死 |
| ExoPlayer `setMediaItems` 整列重建 | shuffle toggle/恢复时当前曲短促重载 | 接受 v1（§9.7 优化项）；保 `positionMs` 续点 |
| 系统杀后台 | FGS 播放保活 OK；下载服务被杀 → 重启恢复 | `recoverStaleStates` + 前台服务 |
| QQ/B站/YouTube 源凭据配置缺失 | `qq` 曲/解锁链不可用 | 服务端侧负责；客户端按 `qq/status` 显示 |
| AGP8.13×Gradle9.8 混搭 | `gradle wrapper` 生成后 wrapper 锁 8.14.3 自洽 | 验收命令含 wrapper 生成步骤 |
| `license` 等 AAR META-INF 冲突 | packaging merge 冲突 | §3.4 excludes 已含 |

---

## 19. 附录 A：契约核查差异（实现按本文档为准）

| # | 任务书/预期 | 服务端实现 | 规格处置 |
|---|---|---|---|
| 1 | 「`bv/yt/qq` stream 返回 `{code,url}` JSON，url 可能是 vault 相对路径」 | `/bilibili/stream`、`/youtube/stream`、`/qq/stream` 实际回 **HTTP 302 → `/audio-proxy/t/<token>`**；错误才回 JSON | §4.6：客户端把 stream 端点本身当播放 URI（HTTP 栈自动跟随 302）——懒解析更稳 |
| 2 | 「song_url 的 url 也可能是相对路径 `/audio-proxy/t/<token>`」 | 服务端 `song_url` 的解锁回链是**绝对 URL** `${requestOrigin}/audio-proxy/t/<token>` | §4.5：解析器同时兼容绝对/相对 |
| 3 | `ServerPlaylist` 有 `creatorNickname` 字段 | 实际为嵌套 `creator:{nickname}` | §4.8/§5.3 模型照嵌套建 |
| 4 | `x-ms-auth` 小写 | 服务端发 `X-Ms-Auth` | HTTP 头大小写不敏感，拦截器 case-insensitive 比对 |
| 5 | 「必要时 `GET /auth/me`」 | 实际响应 `{code,data:{username,role}}`；而 `login`/`setup` 只回 `{code,data:{username}}`（无 role） | §4.2/§5.6：`AuthUser.role` 建为可空 |
| 6 | `song_url` 未提的字段 | 响应项另有 `unblocked/unblockedSource/unblockedBr/usedAudioProxy/type/size/time` | §4.5 全建模 |
| 7 | sync `applied`/`conflicts` 形态 | `applied` 是 **key 字符串数组**（`["playlist:a","lib:index"]`）；`conflicts` 是 **`{key, item:{key,value,updatedAt,deleted,seq}}` 嵌套行**（服务端 `syncItems.js` 与 Web `sync.js` 双向证实） | §4.11/§5.6/§12.3 按实线建模：`SyncPushResponse.applied: List<String>`、`conflicts: List<PushConflict>`（`core/model/Sync.kt:42-55`）；JVM 探针实测按旧 `List<SyncItem>` 平铺形态解析必抛 |
| 8 | 「lib:index」结构 | Web 端字段是自由 JSON（`{playlists:[…]}`+杂项） | §12.5：客户端只读透传，提取渲染所需字段 |
| 9 | `local_uploads` | 是 `playlists` 表的普通行（`neteasePlaylistId='local_uploads'`），会在 `GET /playlists` 出现 | §4.8 按普通 archives 处理；DELETE 会 400 |
| 10 | `/ping` | 服务端在根级豁免（不随 base-path 前缀） | §4.3：ping 用 host 根路径探测，API 用带前缀 base |
| 11 | `file_` 歌词工件 | `kind=lyrics`（lrc/txt 原文）；`kind=cover`（任意图片扩展名）；`kind=video` | §8.6/§10.3/§11.3 |
| 12 | 歌词合并口径 | `mergeTranslations` 采用「最近邻推进 + <0.5s 附着 + 同文压空」 | §10.2 逐行对齐 |
| 13 | 解锁批量上限 | 服务端单次 `song_url` 中需解锁项 >20 截断置 `unlockFailed` | §4.5：客户端逐曲懒请求天然规避 |

---

## 20. 附录 B：速查

- **队列语义最简模型**：`items`(播放序) + `currentIndex` + `nextUpCount` + `seq`(插入序戳)；乱序 = 整列重排，恢复线性 = `sortedBy(seq)`；所有 ExoPlayer 索引即 `items` 下标。
- **播放地址唯一入口**：`StreamUrlResolver.resolve(meowsync://resolve/<id>)`，`ResolvingDataSource` 每次 open 调它。
- **401+x-ms-auth ⇒ 会话失效**，其余 401 不算。
- **doc: 白名单（两历史 doc）可推，其余只拉不推**；`seq` 只进不出；`serverTime` 不回喂。
- **设置=DataStore；cookie=SharedPreferences；同步/下载/队列=Room**。
- **验收命令**：`./gradlew assembleDebug`、`./gradlew test`（=`testDebugUnitTest`）、`./gradlew lintDebug`（baseline）。
