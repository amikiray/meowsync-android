# MeowSync iOS 适配规格

- **状态**：已定稿规格（经双候选择优选定）
- **输入**：`meowsync-android`（Kotlin 单模块实现，已上线自检）、`meowsync`（Hono Node 服务端）、`meowsync-android/docs/SPEC.md`（Spec A，Android 侧唯一权威契约描述）、Finamp（行为参照，非代码来源）
- **目标读者**：后续实施工程师 + CTO。本文件自包含；引用 Android 代码时给出 `文件路径:行号` 锚点
- **语言约定**：字段/接口/路径/API 名用英文原文，叙述用中文

---

## 1. 目标与范围

### 1.1 目标

在**不重写服务端**的前提下交付 iOS 上的 MeowSync 客户端，功能对齐 Android v1 的每日可用子集：

1. 配置 base URL（含子路径前缀）→ ping 验证 → 登录 / setup / 开放部署免登录。
2. 浏览 library / archives / 搜索 / 播放，**队列语义与 Android 完全一致**（Finamp 语义：单一有效播放序、NextUp 区段、乱序整列重建、`seq` 保插入序、`MAX_QUEUE_SIZE=5000`）。
3. 后台播放 + 锁屏控制 + 音频会话（打断恢复）。
4. 下载三件式工件（音频 + 封面 + 歌词）到本地，离线优先播放。
5. sync 协议全等实现：`/sync/pull`（seq 水位）+ `/sync/push`（LWW 墓碑 + `lib:index`），历史/进度走 `doc:` KV——与 Android/Web 端同库同语义。
6. 行为可回归：Android 侧 9,670 行测试中不依赖 Android API 的部分作为行为对拍基线。

### 1.2 Non-goals（v1 明确不做）

**继承 Android Spec A §1.2 的裁切**（SPEC.md:40-45 原文口径）：WS `/remote` 遥控、上传（`/uploads` POST/DELETE）、import UI（bilibili/yt 收藏导入入口）、QQ 搜索/歌单导入（`/qq/search`、`/qq/playlist`）、AI 面、服务端下载队列管理（`/downloads` POST/队列路由）。

**显式保留（非裁切，本条为避免误读单列）**：`local_uploads` 歌单的**读取与 `file_` 曲目播放在 v1 范围内**——这是 Android v1 的既有播放面（Spec A §1.2 括注原文「`local_uploads` 歌单的读取与播放要做」「既有曲目的 provider 播放要支持……`bv_`/`yt_`/`qq_`/`file_` 曲目可播」）；`file_` 取流走 `GET /downloads/songs/<id>/file` 受门控直链，凭据注入要求见 §6 Phase 0 S2 与 §8 R-1。

**另加 iOS 特有裁切**：

- CarPlay（需 Apple entitlement 审批 + SceneDelegate 改造——Finamp 实证周期长；留 P3 之后再议）
- Siri media intent / App Shortcuts、AirPlay 专属 UI、SharePlay、HomePod 适配
- iPad 专属布局 / 分屏多窗（Stage Manager 下跑得动即可，不优化）
- watchOS / macOS Catalyst / visionOS
- 桌面歌词、灵动岛 Live Activity、锁屏 Widget
- 歌词偏移校准 UI（`/song-meta` PUT 端点仍在白名单内，界面后置）
- iOS 无「通知栏下载」形态——下载管理只以 App 内界面呈现，不做系统级下载通知

### 1.3 成功判据

- 在「仅局域网 HTTP 服务端 + 登录态」下，iPhone 真机完成 onboarding→播放→锁屏控制→杀进程恢复队列快照全链路。
- sync 拉推与 Android 端互操作验证通过（同一账号双端改歌单，互拉一致）。
- App Store 或 TestFlight 渠道至少一条跑通（见 §7.8 审核风险）。

---

## 2. 现状锚点

### 2.1 Android 资产盘点（`meowsync-android`，已逐一复核）

| 层 | 位置 | 规模 | 平台耦合 |
|---|---|---|---|
| 功能全貌 | `app/src/main` 130 个 .kt | **22,130 行** | 单模块 `:app`，minSdk 26 / target 35 |
| 测试 | `app/src/test` 47 个 .kt | **9,670 行** | 仅 5 个文件 import Robolectric/Android API；9 个用 MockWebServer |
| API 契约 | `core/network/MeowSyncApi.kt` | 83 行 | **19 个 suspend 端点**（auth×5 / neteaseApi 动态 / lyric×1 / ai×2 / playlists×5 / song-meta×2 / sync×2 / qq×1）；`/ping` 走 PingRepository 裸 OkHttp |
| 网络策略 | `core/network/Interceptors.kt` | 194 行 | **7 环拦截器链**（Interceptors.kt 内 6 个：UserAgent/AntiCache/TimeoutOverride/SessionExpiry/DownloadToken/ServerContact，另 `BaseUrlInterceptor` 在 BaseUrl.kt；装配序 NetworkModule.kt:113-122）+ CookieJar；**判定逻辑全部抽成 companion 纯函数**（`isMediaPath`/`timeoutForPath`/`needsToken`/`toReachable`） |
| 会话 | `core/network/SessionCookieJar.kt` | 104 行 | 只持久化 `ms_session`，`CookieStore` 接口已抽象（SharedPreferences 同步读契约） |
| base URL | `core/network/BaseUrl.kt` | 81 行 | `ServerUrlStore`/`DownloadTokenStore` 接口已隔离；`server_url`/`download_token` 双写 SharedPreferences 供拦截器同步读 |
| 可达性 | `core/network/ServerReachability.kt` | 205 行 | 「离线=服务器不可达」语义（非系统 VALIDATED）；看门狗纯协程 |
| 播放内核 | `core/playback/QueueManager.kt` 661 行 + `QueueOps.kt` 110 行 | 771 行 | **零 `android.*`/`media3` import**（已 grep 验证）；`javax.inject`+协程+serialization |
| 播放器接缝 | `core/playback/QueuePlayer.kt` | 180 行 | `QueuePlayer` 接口为纯 Kotlin 类型（10 属性 + 12 方法，常量为 Int）；同文件内 `ExoQueuePlayer` 是 media3 实现 |
| media3 直耦 | 全库 grep | **7 文件 748 行**（.kt 口径；`AndroidManifest.xml` 另含 media3 字符串：MediaSessionService action 声明） | MediaItemMapper 37 / MeowSyncPlaybackService 120 / PlaybackController 133 / PlaybackErrorHandler 120 / QueuePlayer 180 / StreamResolvingDataSourceFactory 65 / PlaybackModule 93 |
| 流解析 | `StreamUrlResolver.kt` + `StreamPrefetcher.kt` + `ResolvedStream.kt` | ~500 行 | 懒解析 + 60s 正缓存 + `Range:0-0` 首字节预热 + **302 终链捕获回写 vault URL**（StreamPrefetcher.kt:127-156） |
| 下载 | `core/download/TrackDownloadManager.kt` 1072 行 + `OkHttpDownloader.kt` 168 行 | ~1,600 行 | 协程状态机 + opLock Mutex stripes（TrackDownloadManager.kt:135-137）；`.part`+`Range` 续传（206 校验 Content-Range 起始偏移 / 416 清档重试一次）；FGS `dataSync` 宿主在 `DownloadExecutorService`/`DownloadNotifier`（Android-only）；**未用 WorkManager** |
| 持久层 | `core/data/AppDatabase.kt` | 45 行 | Room **v2，六表**：synced_playlist / synced_kv / playlist_tombstone / queue_snapshot / downloads / sync_meta；`MIGRATION_1_2` 增 downloads title/artist |
| 路由 | `ui/nav/Routes.kt` | 76 行 | Navigation 2.9 typed routes ×**11**：onboarding/login?setup/home/playlist{id}/search/player/queue/lyrics/downloads/settings/history |
| 像素 UI | `ui/pixel/` 11 文件 | **2,728 行**，≈60 个 ImageVector path 图标 | **Android 钩子仅 3 处**：`PixelEffects.kt` 的 `Settings.Global.ANIMATOR_DURATION_SCALE`（:63）与 `createBitmap`/`BitmapShader`（:145-155）；`PixelType.kt` 的 `Typeface.CustomFallbackBuilder` 字体链（:53-72） |
| 字体资产 | `app/src/main/res/font/` | 3 个 ttf | fusion_pixel_12（GB2312 子集 CJK 主力）+ silkscreen_regular/bold（拉丁街机字）；`tools/subset_font.sh` 已有子集化工具链 |
| Feature 层 | `feature/**` 32 文件 | 9,693 行 | Compose Screen + ViewModel 对为主（另含 HistoryDocCodec/PlaylistDoc/PlaylistIdCodec 等非 Screen/VM 编解码与工具件）；Android 触碰点集中在 Settings/PendingIntent/Context |
| DI | `di/` 5 文件 | ~350 行 | Hilt（**43** 个文件有 `javax.inject`/`dagger` 引用——grep 实测口径；构造注入为主，`@Inject` 注解面大但机制浅） |

**结构性结论（本规格立论基础）**：

- 播放内核（QueueManager/QueueOps/QueueState/QueueItem/QueueSource/PlaybackUiState/UnplayableException）已是**纯 Kotlin 资产**，`QueuePlayer` 是设计好的替换接缝，Android 侧测试用 `FakeQueuePlayer`（`app/src/test/.../PlaybackFakes.kt`）已在跑。
- 网络层的「业务判定」与「传输实现」已分离：拦截器 companion 纯函数可直接 commonMain，`OkHttp→Ktor` 只换传输。
- UI 全部自绘（不走 Material3 系统依赖的控件语义），移植面是 Compose 代码本身而非平台控件映射。

### 2.2 服务端契约摘要（`meowsync`，已复核）

- Hono Node HTTP 服务，根级挂路由**无 `/api` 前缀**；`BASE_PATH` 前缀在 `netease-api-server.js` fetch 入口剥离（:40-50），不是 Hono `basePath()`。
- 鉴权大门 `src/server/lib/auth-gate.js`：`ms_session` cookie 优先 → `x-download-token` 全量 API 旁路 → **users 表空=开放模式全放行**；`PUBLIC_PREFIXES=[/auth,/ping,/healthz]`，`PUBLIC_GET_PREFIXES=[/audio-proxy/t/]`（vault token 即能力凭证，GET/HEAD 免鉴权）；401 携带 `X-Ms-Auth: required` 踢门头；非 GET 会话请求要过 CSRF origin 校验。
- 播放链：provider 流 `song_url`/`<provider>/stream`（**302**）→ `/audio-proxy/t/<token>` vault URL；`stream-vault.js` 滑动 TTL **2h** / 绝对上限 **24h**（:12-13），内存表（**进程重启全表作废**），支持 Range/seek；过期重取即重走 resolve。**`file_` 曲不经此链**：`GET /downloads/songs/<id>/file` 是受门控直取端点（`/downloads` 属 `api-path.js` API 前缀、`PUBLIC_GET_PREFIXES` 仅 `/audio-proxy/t/`——登录态裸 GET=401，无 302、不进 vault），凭据注入要求见 §8 R-1。
- 无转码：容器随上游——网易 mp3/flac、YT 默认 mp4a、bilibili m4a/flac、QQ m4a/flac、**上传可含 opus/webm/ogg**（iOS 兼容性缺口，见 §6 Phase 0 与 §8 R-4）。
- 封面 `/img-proxy` 白名单；历史/进度无独立端点，全走 sync `doc:` KV；`/sync/pull?since=` seq 水位 + `/sync/push` LWW 墓碑；`/downloads/queues*` 服务端下载队列全异步+轮询（v1 不接入）；WS 仅 `/remote` 遥控（不接入）。
- 响应信封 `{code,message}`，HTTP 状态与 code 同步；id 字段可数字可字符串，客户端一律 String 解码（`FlexibleStringIdSerializer` 已测）。
- **零 Android 特有假设**：本规格服务端改动默认=0；例外项单列 §10「服务端配套项」。

### 2.3 参照物：Finamp 可复用的知识（非代码）

Finamp（Flutter/Jellyfin，MPL-2.0+Exhibit B 文件级弱 copyleft——**架构/UX/行为可参照，代码文件不可照抄**）：

- 已上架 App Store（id1574922594，个人开发者 $99/年账号可行实证）；main 0.6.27 维护态，redesign 最新公开发布 0.9.24-beta（2026-06；其后版本号调整为 1.0.1-beta——具体以仓库 releases 页为准）。
- iOS 集成面实证：`UIBackgroundModes audio`、`NSAllowsArbitraryLoads`、下载目录 `isExcludedFromBackup`、iOS14+ 本地网络授权拒绝=errno 65、`UIFileSharingEnabled`+`LSSupportsOpeningDocumentsInPlace`。
- 教训可直接吸收：`flutter_downloader` iOS 烂尾→换 URLSession 后台托管类方案（`background_downloader`）；**存绝对路径被 iOS container UUID 坑过**（应存相对路径/Bookmark）；Isar iPad 崩溃史；just_audio 头注入坑（`useProxyForRequestHeaders` 绕行）；TestFlight 90 天过期倒逼发版节奏。

---

## 3. 三路线对比

### 3.1 路线 A：KMP + Compose Multiplatform（Kotlin/Native iOS target）

**做法**：`:app` 改造为 KMP 模块（`androidTarget()`+`iosX64/iosArm64/iosSimulatorArm64`），按 §5 表做 commonMain/androidMain/iosMain 分层；iOS 壳 = `iosApp` Xcode 工程嵌 `ComposeUIViewController`；播放/下载/平台服务走 expect/actual。

**本项目特定优势**：

- **播放接缝是现成的**：`QueuePlayer` 接口（QueuePlayer.kt:15-54）已是纯 Kotlin，QueueManager/QueueOps 零 Android import——iOS actual 只需写一个 `AVPlayer` 版实现（对照 `ExoQueuePlayer` 180 行规模），队列语义/乱序/NextUp/快照防抖一行不用重推。AVQueuePlayer 队列模型不对称（advance 即弹出、无按索引 seek/move）→ 不自用其队列，按「单 AVPlayer + List<AVPlayerItem> + replaceCurrentItem + AVPlayerItemDidPlayToEndTime 通知」实现 `setQueue/seekToIndex/moveItem`——队列权威本就在 commonMain 的 QueueManager。
- **契约层体量最大、最易错的部分全是 Kotlin**：19 端点信封、`x-ms-auth` 踢门、`needsToken`/`isMediaPath`/超时矩阵、cookie 持久化、sync 水位——这些是「和这台服务端对话」的知识，重写即重新踩坑。拦截器判定逻辑已被作者刻意抽成 companion 纯函数，commonMain 化成本极低。
- **像素 UI 是自绘 Compose**（2,728 行 + ≈60 个 path 图标），CMP 直接承载；Flutter 要拿 CustomPaint 重画一遍、Swift 要用 SwiftUI/Canvas 重画一遍，资产全部作废。
- **测试资产可对拍**：42/47 测试文件纯 JVM（仅 5 个碰 Robolectric），QueueManagerTest 463 行 / QueueOpsTest 181 行 / SyncApplierTest 270 行等直接迁 commonTest；MockWebServer 的 9 个文件留在 androidTest 或改 Ktor MockEngine。
- **依赖映射全部有官方/成熟答案**：Room KMP stable（2.7.x）、DataStore KMP stable、Ktor 3.x Darwin、Coil3 本就是 KMP、Navigation/Lifecycle/ViewModel 官方 KMP、kotlinx.serialization/coroutines 直通；Hilt→Koin 或 kotlin-inject（编译期 KSP）。

**本项目特定代价/风险**：

- **版本升级先行**：CMP ≥1.11 的 native target 要求 Kotlin ≥2.3（CHANGELOG #2755；1.11.1 native 特性要 2.3.10）。Kotlin 2.3.x KMP 插件支持 AGP ≤8.13.0——项目 AGP 8.13.0 恰在边界内。**S0 已完成**：基线升 Kotlin 2.3.21 + KSP 2.3.12，Android 全量回归 500 tests 绿；代价是 Hilt 版本死锁（≤2.57.x 读不了 2.3 metadata、≥2.59 强制 AGP 9）以 `-Xmetadata-version=2.2.0` 解开——存续期禁用 Kotlin 2.3-only 语言特性，解除路径见 `app/build.gradle.kts` 注释（升 Hilt 2.58 或 Phase 1 DI 迁移）。
- **媒体 cookie/头注入**：AVPlayer 不经客户端 HTTP 栈。provider 流（netease/qq/bilibili/yt）有独有缓解——`/audio-proxy/t/` 是 `PUBLIC_GET_PREFIXES`，**resolve 追 302 拿到 vault 终链后给 AVPlayer，无需任何头注入**（StreamPrefetcher 已验证 302 捕获路径）。**但凭据注入并非残留边角而是必需项**：`file_` 曲终链 `/downloads/songs/<id>/file` 是受门控 GET（无 302、不进 vault，登录态裸播必 401），DOWNLOAD_TOKEN 部署下 `qq/stream`、`bilibili/stream` GET 同理——候选：`AVURLAssetHTTPHeaderFieldsKey`（未文档化 key，业界广用含 JW Player 文档，有审核/失效风险）→ `AVAssetResourceLoaderDelegate`（官方合规，工作量大）。必须 spike 定案。
- **CJK 字体回退**：Android 靠 `Typeface.CustomFallbackBuilder` 串 Silkscreen→Fusion Pixel→系统；Compose `FontFamily` 列表本身不做缺字回退（PixelType.kt 注释自述）。iOS 需 CoreText cascade 方案或**构建期合并字体**（`tools/subset_font.sh` 已有子集化先例，fontTools 合并为单 ttf 最稳）——spike 项。
- **构建链**：K/N Apple target 只能 macOS 构建。免费路径存在：Codemagic 个人账号 500 分钟/月 M2（超出 $0.095/min）、GH Actions macos $0.062/min、Xcode Cloud 25h/月随付费账号。Spike 之前要先有 mac 环境。
- **新栈未知数**：CMP iOS stable 自 1.8.0（2025-05）尚年轻；Skiko 渲染性能、interop 样板量、调试体验是单人维护者的持续税。
- 下载 `java.io.File`/`File` 面要换 okio（`import java.io.*`/`java.net.*` 共 **12 文件**、含 `java.util.*` 计 **20 文件**，需逐个收口）；**比 File 面更易漏的是 `java.util.concurrent`**——`ConcurrentHashMap`（StreamPrefetcher/SessionCookieJar/TrackDownloadManager）与 `AtomicBoolean`/`AtomicLong`/`AtomicReference`（SessionManager/PendingNavigation/SyncRepository/StreamPrefetcher）在 K/N 不存在，需换 `kotlin.concurrent`/atomicfu 或重构为协程原语。

### 3.2 路线 B：Flutter 全量重写

**做法**：参照 Finamp 栈（just_audio+audio_service+audio_session、chopper/dio、riverpod、hive/isar），22k Kotlin 行为全部 Dart 重写。

- **优势**：iOS 集成面被 Finamp 完整趟过（后台音频、后台下载、ATS、审核、上架全通——确定性最高）；单语言双端理论上一套代码也能反哺 Android。
- **本项目特定劣势**：Finamp 是 Jellyfin 协议 + Jellyfin 队列语义的实现，**meowsync 契约一个字都复用不了**（cookie 会话、vault 302、seq 水位、墓碑 LWW、动态 `/{apiName}` 代理——全要新写）；22,130 行 Kotlin 资产（含 9,670 行测试表达的边界知识）全部重推；像素 UI 用 CustomPaint 重画；Android 端不会因此获得任何收益（现存 Android 实现已够用，不会迁 Flutter）——**结果仍是两套代码库，只是第二套从 Kotlin 变成 Dart**。单人维护成本 = 契约变更 ×2、测试 ×2、语言心智 ×2。

### 3.3 路线 C：原生 Swift（SwiftUI + AVFoundation + GRDB/CoreData）

- **优势**：平台集成最深（CarPlay/Siri/Live Activity 零税）、性能天花板、招聘/社区常规资产。
- **本项目特定劣势**：全部契约与 22k 行行为重推为 Swift（比 Dart 更贵——连跨端共享幻想都不存在）；像素 UI 用 SwiftUI Canvas/Path 重画；之后**每个服务端契约演进要改三个地方**（Web/Android/iOS-Swift）。除非目标是做 iOS 最佳客户端而非「meowsync 在 iOS 可用」，与单人维护现实不匹配。

### 3.4 对比矩阵

| 维度 | A: KMP-CMP | B: Flutter | C: Swift |
|---|---|---|---|
| 契约层复用 | **19 端点逻辑直接复用** | 全重写 | 全重写 |
| 播放内核复用 | **QueuePlayer 接缝现成，~180 行 actual** | 重写为 just_audio 插件层 | 重写 |
| 像素 UI | **几乎整搬（3 个钩子）** | CustomPaint 重画 | SwiftUI 重画 |
| 测试资产 | **42/47 可迁 commonTest** | 重推 | 重推 |
| 服务端契约演进成本 | ×1（commonMain） | ×2 | ×2 |
| iOS 平台集成确定性 | 中（需 spike） | **高（Finamp 实证）** | 高 |
| 单人长期维护 | **单语言单 repo** | 双语双 repo | 双语双 repo |
| 新栈未知风险 | 中（CMP 年轻 + K/N） | 低-中 | 低 |
| 到达「可用」预期成本 | 中 | 高 | 最高 |

---

## 4. 推荐结论

**推荐路线 A：KMP + CMP，且以「分阶段、每阶段有止损回退」的方式执行（§6 决策树）。**

理由全部绑定本项目事实：

1. `QueuePlayer` 是为替换而生的接缝（接口纯 Kotlin、`FakeQueuePlayer` 已在生产测试里跑），media3 直耦只有 748 行——播放栈迁移是**有界工作**，不是重写。
2. 服务端契约的复杂度（cookie+token 双凭据、vault 302、seq 水位、墓碑 LWW、超时矩阵、`x-ms-auth` 语义）已在 Kotlin 里**实现且被 9,670 行测试钉死**；任何重写路线都要重新推导这些边界，而它们恰是最易错的部分。KMP 是唯一让这些知识原地复用的路线。
3. 2,728 行像素自绘 UI + 3 个 ttf 是产品辨识度资产；CMP 让它以最小成本（3 个 Android 钩子）跨端，其余路线等于推倒重画。
4. 单人维护：KMP 后契约演进仍改一处；B/C 永久 ×2。
5. 最大不确定性（AVPlayer 取流、CJK 字体、CMP 冒烟）全部可 spike 前置——§6 Phase 0 就是为「在重投入前先证伪」设计的，证伪则转路线 B 的损失只是一次 spike。

---

## 5. 目标架构（KMP 落地形态）

### 5.1 模块与源码集布局

保持单模块风格，`:app` 原地改造为 CMP `composeApp` 模块 + `iosApp/` Xcode 工程（SwiftUI 壳仅做 `ComposeUIViewController` 托管、远程控制/会话挂接、下载 delegate 桥——Swift 代码压到最少，逻辑全在 iosMain Kotlin）。

```
composeApp/
  commonMain/   ← 全部契约+内核+UI
  commonTest/   ← JVM 可跑测试平移（见 §9）
  androidMain/  ← ExoQueuePlayer/Media3 服务/FGS/SharedPreferences 实现
  iosMain/      ← AVPlayer 实现/NSURLSession 下载/锁屏三件套/NSUserDefaults·Keychain
iosApp/         ← Xcode 工程（Info.plist、entitlements、图标、启动屏）
```

### 5.2 commonMain 化清单（逐源码域）

| 域 | 现状 | 处置 |
|---|---|---|
| `core/model/**`（12 文件：11 个 DTO 文件全 @Serializable + TrackMapper 映射器无序列化注解）+ `core/util`（JsonUtil/Serializers/IdPrefixes/CoverUrls） | 纯 Kotlin | **直接搬入 commonMain** |
| `core/lyrics`（LrcParser/LyricLine/LyricsRepository） | 解析纯 Kotlin，repo 依 API | parser→commonMain；repo 随网络层迁 |
| `core/network` | OkHttp/Retrofit | **传输层换 Ktor 3.x Darwin**；19 端点手写 client 或 Ktorfit；**拦截器 companion 纯函数原样搬**（isMediaPath/timeoutForPath/needsToken/toReachable）；`SessionCookieJar`/`ServerUrlStore`/`DownloadTokenStore` 接口保留、存储 actual；`SessionManager`（`x-ms-auth` 踢门→登出导航的状态机，SessionState 枚举+主动登出沿语义）随层迁；`ServerReachability` 协程逻辑搬，`ConnectivityObserver` expect（源文件在 `core/data/ConnectivityObserver.kt`；iOS 用 `NWPathMonitor` 或可达性简化——见 §7.5）；`PingRepository`→Ktor |
| `core/data` | Room 2.7.2 + DataStore + SharedPreferences | Room **KMP 官方支持**（同 schema v2 起步，iOS 新装无迁移包袱，但要保留 MIGRATION_1_2 以对齐演进）；DataStore KMP；SharedPreferences 三处（cookies/server_url/download_token）→ expect `KeyValueStore`（actual=NSUserDefaults，凭证类可升级 Keychain）；`LocalFileLocator`→okio `FileSystem` expect；**sync/数据域点名整搬**：`SyncRepository`（启动首拉+回前台补拉节拍）、`SyncApplier`、`PlaylistCacheRepository`、`ServerSwitchJanitor`（换服迁移：获 syncMutex→翻址→清域→释锁的顺序不变量，core/data/ServerSwitchJanitor.kt）；doc 编解码 `HistoryDocCodec`/`PlaylistDoc`/`PlaylistIdCodec`（源码在 `feature/` 下，逻辑属 sync 数据面，一并 commonMain 化） |
| `core/playback` 内核 | QueueManager/QueueOps/QueueState/QueueItem/QueueSource/QueueSnapshot/PlaybackUiState/UnplayableException/TrackRegistry | **直接搬**（已零 Android import）；`QueuePlayer` 接口上 commonMain（现与实现同文件，拆文件） |
| `core/playback` 引擎 | ExoQueuePlayer/MediaItemMapper/MeowSyncPlaybackService/PlaybackController/PlaybackErrorHandler/StreamResolvingDataSourceFactory/PlaybackModule | **androidMain 保留原样**；iosMain 新写：`IosQueuePlayer`（单 AVPlayer + item 列表 + replaceCurrentItem）、`IosPlaybackHost`（AVAudioSession+MPNowPlayingInfoCenter+MPRemoteCommandCenter，K/N 预导入绑定直接写）、错误归因对照表（PlaybackErrorHandler 的瞬时 IO/PAUSE_NETWORK 语义→NSError 域判定）；`PlaybackController` 门面在 iOS 退化为 commonMain 直连 QueueManager（无 IPC 边界） |
| `core/playback` 解析 | StreamUrlResolver/StreamPrefetcher/ResolvedStream | 逻辑搬 commonMain（OkHttp→Ktor 化）；**302 终链捕获策略升级为 provider 流（netease/qq/bilibili/yt）iOS 取流主路径**（§6 Phase 0 S2）；`file_` 曲终链 `/downloads/songs/<id>/file` 是受门控直链（无 302/vault），须经 §8 R-1 凭据注入通道取流 |
| `core/download` | TrackDownloadManager 1072 行 | 状态机/三段工件/opLock/断点语义→commonMain；`OkHttpDownloader` 抽象为 expect `Downloader`（androidMain 保留；iosMain = `NSURLSession` backgroundConfiguration + delegate 桥，`completionHandler` 语义在 Swift 壳配合）；`DownloadExecutorService`/`DownloadNotifier`/`DownloadWakeLock` Android-only；`DownloadLayout` 纯逻辑搬 |
| `feature/**` ViewModels | 9,693 行含 screens | ViewModel→commonMain（lifecycle-viewmodel KMP）；`@ApplicationScope`/`@Singleton` 语义换 Koin scope |
| `feature/**` Screens + `ui/**` | Compose | commonMain；Android 触碰点收口为 expect：`LocalContext` 用途、PendingIntent 跳转（iOS 无此概念→导航直调）、`Settings.Global.ANIMATOR_DURATION_SCALE`→`UIAccessibilityIsReduceMotionEnabled()` expect |
| `ui/pixel` | 2,728 行 | 除 PixelType/PixelEffects 两处外纯 Compose 直接搬；字体链见 §6 Phase 0 S3；`createBitmap`/`BitmapShader`→CMP 等价（Skiko `ImageBitmap`/`Shader`，CMP 1.11 起非 Android Shader 有独立包装类型需适配） |
| `ui/nav` Routes | 11 条 typed routes | Navigation KMP 直接支持 `@Serializable` 路由 |
| `di/` | Hilt 5 文件 | **Koin（推荐，spike 期验证）或 kotlin-inject**；构造注入面 43 文件，机制浅、换注解+module 声明为主 |
| `MainActivity`/`MeowSyncApp`/`NavTrampolineActivity` | Android 壳 | androidMain 保留；iOS 壳在 iosApp |

### 5.3 expect/actual 接缝表

| expect（commonMain） | androidMain | iosMain |
|---|---|---|
| `QueuePlayer` | `ExoQueuePlayer`（现成） | `IosQueuePlayer`（AVPlayer） |
| `KeyValueStore`（同步读契约） | SharedPreferences | NSUserDefaults（+Keychain 凭证档） |
| `PlatformFileSystem`/`LocalFileLocator` | java.io.File | okio + NSFileManager，`NSURLIsExcludedFromBackupKey` |
| `Downloader` | OkHttpDownloader | NSURLSession background delegate（净荷轨；凭据轨走前台 dataTask——分轨实线见 §7.5/SPEC §11.6） |
| `ConnectivityObserver` | ConnectivityManager VALIDATED | NWPathMonitor（语义差异见 §7.5） |
| `PlatformNotifier`（下载完成/失败） | NotificationManager | UNUserNotificationCenter（本地通知） |
| `ReducedMotionProvider` | Settings.Global | UIAccessibilityIsReduceMotionEnabled |
| `LockScreenBridge`（now playing/remote cmd） | MediaSession（media3 托管） | MPNowPlayingInfoCenter + MPRemoteCommandCenter |
| `AudioSession`（类别/打断/焦点） | ExoPlayer 内建音频焦点 | AVAudioSession setCategory(playback) + interruption/route-change 通知 |
| `BitmapShaderFactory`（扫描线 tile） | android.graphics.BitmapShader | CMP/Skiko Shader |
| `ConnectivityObserver.isUnmeteredNow`（wifi_only 下载调度输入，ConnectivityObserver.kt:27） | ConnectivityManager `NET_CAPABILITY_NOT_METERED` | NWPathMonitor `isExpensive`（+`isConstrained`）——path-change 边沿唤醒重估，对齐「系统信号只当重估触发」语义（§7.5） |
| `ImageLoader`（Coil3 封面加载） | Coil3 + 注入式 OkHttp client | Coil3 KMP **必须共享带凭据的 Ktor client**——`/img-proxy` 与 `file_` `kind=cover` 均为受门控 GET，裸 client 全 401（bug 级漏项） |
| `PositionTicker`（500ms 播放位置轮询生产者，PlaybackController.kt:129 `POSITION_POLL_MS`，playback/queueState 流） | 协程 `delay(500)` 轮询 MediaController | `AVPlayer.addPeriodicTimeObserver`（0.5s）或 iosMain 轮询 `IosQueuePlayer`——流语义对拍不变 |
| `PendingNavigation`（通知点击→页面跳转，ui/nav） | PendingIntent + `NavTrampolineActivity` | 无 PendingIntent——`UNUserNotificationCenter` 响应回调直调导航；其对 `DownloadNotifier` 常量（`EXTRA_NAVIGATE_TO`/`ROUTE_DOWNLOADS`，PendingNavigation.kt:38）的引用须先把路由常量解耦到 commonMain 可见层 |

---

## 6. 分阶段计划（阶段门 + 回退/止损决策树）

**总原则**：每阶段有入口条件（前置已验）与退出验收门；**门不过 ≠ 硬闯**——每门给出三条路：转路线、缩范围、搁置。Phase 0 是 spike/PoC，**最大不确定项全部前置**：播放栈 cookie 注入、像素字体 CJK 回退、CMP 冒烟。

### Phase 0 — Spike：证伪三项最大不确定性（唯一允许「不写产品代码」的阶段）

**入口条件**：有 macOS 构建环境（自有机或 Codemagic/GH Actions 开通）；Kotlin 2.3.x 升级方案评估完成（可本阶段内做）。

| 任务 | 内容 | 验收 |
|---|---|---|
| S0 版本基线 | `meowsync-android` 升 Kotlin 2.3.10+（KSP/serialization 联动），AGP 8.13 保持；Android 全量回归 `typecheck + test + build` 绿 | Android 无回归即合入主干（独立提交，不带 iOS） |
| S1 CMP 冒烟 | 新建 CMP 骨架：单屏 app，Ktor Darwin 打真服务端 `/ping`+`auth/login`+`song_url`；iOS Simulator 跑通 | 真机/模拟器 GET 三端点成功，cookie 持久化存活跨进程重启 |
| S2 取流证伪（**最重**） | 顺序试：①给 AVPlayer 直接喂 `<provider>/stream` URL 看 302 跟随与 Range seek；②resolver 侧先追 302 拿 vault URL 喂 AVPlayer（provider 流优选路径，`/audio-proxy/t/` 免注入）；③`AVURLAssetHTTPHeaderFieldsKey` 注入 `Cookie`/`x-download-token`；④评估 `AVAssetResourceLoaderDelegate` 成本。**必测矩阵显式含**：`file_` 曲目 `/downloads/songs/<id>/file?playlistId=local_uploads&kind=audio` 登录态播放（受门控 GET、无 302、不进 vault——①②路径不适用，只能 ③/④）；DOWNLOAD_TOKEN 部署下 `qq/stream`、`bilibili/stream` GET 同走注入 | 在「登录态 + DOWNLOAD_TOKEN 配置 + IP 字面量 HTTP」最坏组合下，拿到可播放、可 seek 的 URL 路径并录下定案：provider 流=vault 免注入（②为优选）；**`file_` 与 token 门控路径=凭据注入（③首选实测 / ④官方兜底）——必需项而非残留边角**；provider 流若 ① 即通则 ② 只做可行性登记，但 ③/④ 仍须对 `file_` 实测通过（不可省） |
| S3 字体证伪 | Fusion Pixel + Silkscreen 打进 CMP 资源；验证 ①CMP FontFamily 是否走系统级缺字回退（拉丁 Silkscreen、CJK 自动落 Fusion Pixel 之外的系统字——即 Android API<29 的降级形态，**可接受**）；②若要严格 Silkscreen→FusionPixel 链：CTFontDescriptor cascade 或构建期 fontTools 合并单 ttf | 三选一结论记录：接受系统回退 / cascade / 合并字体；CJK 渲染在真机截图对拍 Android |
| S4 DI/DB 探针 | Koin（或 kotlin-inject）在 iosMain 装配最小图；Room KMP 六表建库 | 编译过、DbCallback 建表成功 |

**退出门 G0**：S2 有可行路径 + S3 有结论 + S1 冒烟绿。

**G0 不过怎么办**：
- S2 全灭（含 ResourceLoaderDelegate 评估为不可行/成本不可接受）→ **转路线 B**（Flutter）；Phase 0 的契约探针与 S2 记录仍有效，沉没成本≈一次 spike。
- S2 通但需 ResourceLoaderDelegate → 继续，但在 Phase 2 排独立子任务并把「流媒体取流层」列为高风险预算。
- S3 仅系统回退可行 → **缩范围**：接受 CJK 落系统字体（Android API<29 已是此形态，非功能缺失），登记为 polish 项。
- Kotlin 2.3 升级翻车 → **搁置** iOS 路线一个月度窗口，先修 Android 基线。

### Phase 1 — commonMain 化（纯重构，Android 行为零变化为硬约束）

**入口条件**：G0 通过；Android 主干绿。

| 任务 | 内容 |
|---|---|
| T1 源码集切分 | `:app`→KMP；`core/model`、`core/util`、QueueOps、QueueState/QueueItem/QueueSource/PlaybackUiState/UnplayableException、DownloadLayout、LrcParser、拦截器纯函数 companion → commonMain；`QueuePlayer` 接口与 `ExoQueuePlayer` 拆文件（接口上 common，实现留 androidMain） |
| T2 传输层 | OkHttp+Retrofit→Ktor client + expect 引擎；`SessionCookieJar`→`CookieStore` expect 实现；19 端点逐一映射（手写 Ktor 或 Ktorfit，决策记录）；**超时矩阵/`x-ms-auth`/`needsToken`/`_t` 注入/ServerContact 记账逐一复刻**——以 `ApiContractTest`(301 行)+`TimeoutInterceptorTest`+`SessionCookieJarTest`+`BaseUrlInterceptorTest` 为验收对拍 |
| T3 持久层 | Room KMP + DataStore KMP 上 commonMain；`KeyValueStore` expect 落 NSUserDefaults/SharedPreferences；`LocalFileLocator`→okio |
| T4 下载内核 | `TrackDownloadManager`/`OkHttpDownloader` 拆「状态机+策略」（common）与「传输+宿主」（expect/actual）；Android 端以现有 `DownloadStateMachineTest`(793 行)+`OkHttpDownloaderTest` 为对拍 |
| T5 DI 换血 | Hilt→Koin（或 kotlin-inject）全量切换，Android 回归 |
| T6 ViewModel/UI commonMain 化 | feature ViewModels + ui/pixel + screens 迁 commonMain；Android 触碰点逐一 expect 化 |

**退出门 G1**：Android 端 `typecheck`/`test`(9,670 行基线全绿)/`build` 全绿 + iOS 壳能起一个渲染像素主题的空屏。

**G1 不过怎么办**：
- Room KMP 或 DataStore KMP 翻车 → **缩范围**：持久层改 expect/actual（iOS 用 SQLDelight 或 NSUserDefaults+JSON 文件），共同层只留逻辑；不放弃 KMP。
- Ktor 迁移出行为回归（cookie/超时矩阵对拍失败）→ **缩范围**：网络层按域灰度（先 sync/auth，再动态 `/{apiName}`），不一次切。
- 工作量失控（commonMain 化>预期）→ **缩范围**：iOS v1 只 common 化 `model/network/playback 内核/download 内核 + 最小 UI 子集`，feature 层屏幕按优先级逐个迁；Android 不变。

### Phase 2 — iOS 播放栈与平台服务

**入口条件**：G1；S2 取流方案已定。

| 任务 | 内容 |
|---|---|
| P1 `IosQueuePlayer` | 单 `AVPlayer` + `List<AVPlayerItem>` 权威表（对齐 `ExoQueuePlayer` 语义）：`setQueue`（列表+startIndex+positionMs）、`insertItems/removeItems/moveItem`（列表操作+当前项保护）、`seekToIndex`（replaceCurrentItem+seek）、`seekCurrentToEnd`（Spec A §9.4 hack 同构）、`AVPlayerItemDidPlayToEndTime`→`onItemTransition`、rate→speed；**结束推进=本类职责**（无 AVQueuePlayer——其 advance-即弹出模型与 move/按索引 seek 不兼容） |
| P2 流取流层 iosMain | 按 S2 定案实现：provider 流=vault 终链免注入；**`file_` 终链与 token 门控端点走 S2 选定的凭据注入通道**——`IosQueuePlayer` 对 file_ 终链不得裸喂 AVPlayer（必 401）；复用 commonMain `StreamUrlResolver`+prefetch 缓存；`meowsync://resolve/<id>` 占位 scheme 语义保留（IosQueuePlayer 在 setQueue/seek 边界解析，替代 Android 的 DataSource open 时点） |
| P3 锁屏三件套 | `MPNowPlayingInfoCenter`（标题/艺术家/封面/时长/进度）+ `MPRemoteCommandCenter`（play/pause/next/prev/seek/changePlaybackPosition）+ `AVAudioSession` category `.playback`、interruption/routeChange 处理（对照 Android 音频焦点语义） |
| P4 `IosPlaybackHost` | app 级宿主对齐 `MeowSyncPlaybackService` 生命周期职责：attachPlayer、快照恢复不自动播、倍速持久化恢复；iOS 无 FGS 概念——`UIBackgroundModes=audio` + active audio session 即保活 |
| P5 错误归因 | `PlaybackErrorHandler` 语义表 → NSError/NSURLError 域映射（unplayable reason 透传、瞬时 IO→PAUSE_NETWORK 等价） |
| P6 终链过期自愈 | vault token 滑动 2h/绝对 24h、**进程重启全表作废**——AVPlayerItem 烤死 URL 后无重解析点（「暂停隔夜→恢复即跳曲」）：①`AVPlayerItemFailedToPlay`/HTTP 403·404 → 经 commonMain `StreamUrlResolver` 重解析并重建 item（恢复 positionMs，**只重试一次防环**）；②`play()` 恢复路径对超龄终链（age 接近滑动 TTL）强制刷新。对齐 Android `StreamResolvingDataSourceFactory` open 时重解析 + `PlaybackErrorHandler` 403/404→跳曲的自愈语义 |

**退出门 G2**：真机完成「建队列→播放→锁屏控制→打断（来电模拟）→杀进程恢复快照」全链路；QueueManagerTest/QueueOpsTest 在 commonTest 绿 + `IosQueuePlayer` 新增行为测试绿。

**G2 不过怎么办**：
- AVPlayer 队列语义对不齐（如 moveItem 期间当前项抖动）→ **缩范围**：move/remove 时当前项重载（对齐 shuffle 整列重建的既有代价，Spec A §9.7 已认可此代价）；不追求完美 gapless。
- 锁屏/会话联动怪异 → **缩范围**：v1 最小锁屏（播放/暂停/上下曲），seek 进度条后置。
- 证明 AVPlayer 路径整体不可行 → **转路线 C 混合**：仅播放栈用 Swift 写 AVPlayer 封装（经 expect 接口仍被 commonMain 驱动），其余 KMP 不变——成本局部可控，不整体翻船。

### Phase 3 — UI 迁移与功能对等

**入口条件**：G2。

| 任务 | 内容 |
|---|---|
| U1 像素 UI | PixelType 按 S3 结论落地；`createBitmap`/shader → CMP 等价物；ReducedMotion expect |
| U2 屏幕迁移 | 按路由表 11 条逐个迁：onboarding→login→home(library/archives)→playlist→player→queue→lyrics→search→downloads→settings→history；每屏以 Android 截图+行为清单对拍 |
| U3 导航 | `MeowSyncNavHost`/`PendingNavigation`/`StartDestinationCodec` commonMain 化；iOS 侧深链/通知跳转=直接导航调用（无 PendingIntent 概念） |
| U4 缺口替换 | Coil 封面（`/img-proxy`）→Coil3 KMP 直接可用（须共享带凭据的 Ktor client，§5.3）；`CoverImage` 尺寸归一逻辑已在 commonMain（CoverUrls） |

**退出门 G3**：11 屏功能齐 + 像素视觉对拍通过 + 无功能回退的 UI 走查清单全过。

**G3 不过怎么办**：
- CMP 渲染/性能问题局部存在 → **缩范围**：问题屏降级实现（简化动画/关 scanlines/dither 位）；不阻塞其余屏。
- 系统性 CMP 缺陷（帧率/手势/键盘不可接受）→ **转路线 B**：Flutter 只重写 UI 层的评估——但此时 commonMain 契约层不浪费，可经 KMP→Swift/FFI 或独立 Dart 层复用逻辑（成本评估后定）；更现实的止损是 **搁置 iOS UI**，把已完成的 commonMain 作为 Android 单体净化收益收口。
- 迁移量失控 → **缩范围**：v1 屏幕集裁为 onboarding/login/home/playlist/player/queue/settings/downloads 八屏（lyrics/history/search 后置）。

### Phase 4 — 下载与离线闭环

**入口条件**：G3（可与 G3 部分并行——下载内核 T4 已就绪）。

| 任务 | 内容 |
|---|---|
| D1 iosMain Downloader | `NSURLSession` `backgroundConfiguration`（identifier 稳定）+ delegate 桥接 iosMain 回调；`.part`+Range 续传语义逐条复刻（206 Content-Range 校验/416 清档重试一次/200 重写）；App 重进后台任务事件回放（`handleEventsForBackgroundURLSession` → 完成事件喂回状态机） |
| D2 文件与备份 | 下载目录 `NSURLIsExcludedFromBackupKey`；**相对路径存储**（禁绝对路径——iOS container UUID 每次安装/迁移会变，Finamp 教训直录）；`UIFileSharingEnabled`+`LSSupportsOpeningDocumentsInPlace` 供 Files.app 可见（可选项，对齐 Finamp） |
| D3 离线语义 | `ServerReachability` iOS actual（NWPathMonitor→ConnectivityObserver expect）；「离线=服务器不可达」语义与 banner 行为对拍 |

> **实线修订（D1 落地形态）**：单 background 会话设计收窄为**凭据分轨双会话**——background `downloadTask` 只接零凭据净荷轨（daemon 自动跟跳重定向、构造上永不持凭据）；携 `Cookie`/`x-download-token` 的请求走前台 `dataTask` 凭据轨（跨域重定向摘帽门 live，挂起不由 daemon 代管，`.part`+Range 续传与 Android 同口径）。下方「前台下载降级」止损路径实线未触发。全貌见 §7.5 实线收敛注与 SPEC §11.6。

**退出门 G4**：后台下载杀进程续传验证通过（净荷轨 `.resume` resumeData/DB `RUNNING→QUEUED` 兜底，凭据轨 `.part` 断点恢复——§7.5/SPEC §11.6 分轨口径）；离线播放整链通；三件式工件齐。

**G4 不过怎么办**：
- NSURLSession 后台语义难对齐（completionHandler 时限/事件回放窗口）→ **缩范围**：v1 只做前台下载 + `idleTimerDisabled` 防屏锁提示，后台续传后置 v1.1。
- 断点续传对拍失败 → 保留状态机、把传输简化为「整下或失败重试」（丢 Range 优化），登记技术债。

### Phase 5 — 发布通道

**入口条件**：G4；TestFlight 前需 $99 个人开发者账号（Finamp 实证可上架）。

| 任务 | 内容 |
|---|---|
| R1 构建管线 | Codemagic（个人 500 min/月 M2 免费档）或 GH Actions macos（$0.062/min）：KMP framework 构建 + Xcode archive + fastlane 或手动上传 |
| R2 签名与清单 | Info.plist 全项（§7）；ITSAppUsesNonExemptEncryption=false；隐私清单 `PrivacyInfo.xcprivacy`（UserDefaults API 声明 required reason） |
| R3 TestFlight | 内部测试先行；**注意 90 天过期节奏**（Finamp 教训——倒逼定期发版而非一次性） |
| R4 App Store 提交 | Guideline 2.1 预案：demo 模式或公网测试服账号（见 §7.8 与 §10） |

**退出门 G5**：TestFlight 外部测试可装 + 审核提交完成（被拒按 §7.8 处置也算过门——形成结论）。

**G5 不过怎么办**：
- 审核因 LAN/自托管被拒且 demo 预案失效 → **转渠道**：TestFlight 长期分发（接受 90 天续期成本）或 AltStore/sideload 文档化；不算产品失败，算分发降级。
- 签名/CI 成本不可承受 → **缩范围**：本地 archive + 手动上传，CI 只做 K/N framework 编译检查。

### 决策树总览

```
G0 败 → (S2死) 转路线B / (S3弱) 缩范围接受系统回退 / (升级翻车) 搁置
G1 败 → (DB KMP翻车) expect/actual降级 / (传输回归) 分域灰度 / (量失控) common子集化
G2 败 → (队列语义) 缩范围接受重载 / (锁屏) 最小集 / (AVPlayer死) 混合Swift播放栈
G3 败 → (局部) 降级实现 / (系统缺陷) 转B或搁置UI / (量) 裁屏
G4 败 → (后台语义) 前台下载 / (续传) 简化传输
G5 败 → (审核) TestFlight/sideload / (CI成本) 手动发布
全程：任何「转路线B」决策点，已完成的 commonMain 契约层与 spike 记录均不浪费。
```

---

## 7. iOS 平台集成清单

### 7.1 ATS（App Transport Security）

服务端典型形态 `http://192.168.x.x:3101`（IP 字面量 LAN）。Info.plist：

- `NSAppTransportSecurity` → `NSAllowsLocalNetworking=YES`（iOS 14+，覆盖 IP 字面量与本地域名的 HTTP——比 Finamp 的 `NSAllowsArbitraryLoads` 全局放行更窄，审核口径更稳）
- 若服务端部署于公网 HTTP 域名（不推荐但存在）→ 补 `NSExceptionDomains` 按域放行；**不推荐**直接抄 Finamp 的 ArbitraryLoads（审核解释成本高）
- 与 `ServerUrlStore` 的任意用户输入 base URL 配合：local networking key 覆盖 LAN 场景；公网 HTTPS 服务端零配置

> **实线定案（Phase-5 R2 有意收窄）**：`Info.plist` 仅 `NSAllowsLocalNetworking`（`iosApp/iosApp/Info.plist:37-44`）——**未加 `NSExceptionDomains`**；公网明文 `http://` 由 ATS 拒（-1022），ping 归因 `PingResult.Fail.CleartextBlocked` → 引导文案「公网明文 http 被 iOS 安全策略拒绝——请改用 https:// 或局域网地址」（`NetworkPlatform.ios.kt:40-42`、`PingRepository.ios.kt:74-90`、`OnboardingViewModel.kt:54-55`，SPEC §4.3）。

### 7.2 本地网络授权（iOS 14+）

- `NSLocalNetworkUsageDescription`（说明「连接局域网内的 MeowSync 服务端」）
- Finamp 实证：用户拒绝后 LAN 请求报 **errno 65**——onboarding ping 失败路径要识别该错误并引导跳系统设置（对照 Android `OnboardingUrlNormalizationTest` 的错误面）
- 若做 Bonjour 服务端发现（可选增强）：`NSBonjourServices` 声明 `_http._tcp`

### 7.3 后台音频

- `UIBackgroundModes` = `audio`
- `AVAudioSession.sharedInstance().setCategory(.playback)` + `setActive(true)`；interruption（来电/Siri）与 routeChange（拔耳机→pause，对齐 Android becoming-noisy 语义）通知接 `QueueManager.pause`
- 后台无「服务进程」概念：KMP 对象图常驻 App 进程，`IosPlaybackHost` 即宿主

### 7.4 锁屏控制

- `MPNowPlayingInfoCenter.nowPlayingInfo`：title/artist/album/artwork（封面经 `/img-proxy` 拉取，已 commonMain）/duration/elapsedTime/playbackRate
- `MPRemoteCommandCenter`：play/pause/nextTrack/previousTrack/changePlaybackPosition（seek）/skipForward skipBackward（回退 10s / 前进 30s——对齐 Android `PlaybackModule.kt:80-81` 的 `setSeekBackIncrementMs(10_000)`/`setSeekForwardIncrementMs(30_000)`）；按 `QueuePlayer` 状态刷新 `isEnabled`
- 进度推送节拍对齐 Android `playback` 流防抖

### 7.5 后台下载

- `NSURLSessionConfiguration.background(withIdentifier:)`（非 `ephemeral`）+ `NSURLSessionDownloadDelegate`；下载 URL 与 `.part` 续传语义在 commonMain 状态机内，iosMain 只做传输与事件回放
- App 重启后 `handleEventsForBackgroundURLSession` 取回完成事件→喂 `TrackDownloadManager`（对齐 Android FGS 重启语义）
- `ConnectivityObserver` expect：iOS `NWPathMonitor` 没有 `VALIDATED` 等价——提供「有可用路径」信号即可，**可达性裁决始终由 `ServerReachability` 的 /ping 证活完成**（Android 侧本来就只把系统信号当「该重估了」的边沿，ServerReachability.kt:58-63——iOS 移植语义无损）
- 后台下载对 Wi-Fi/蜂窝策略、 discretionary 标志与系统预算：如实暴露「iOS 托管调度」差异（Android FGS 是立即跑）

> **实线收敛（凭据分轨双会话）**：实线落地为 `IosUrlSessionDownloadTransport` 双会话——background 会话（`sessionBg` downloadTask）**只接零凭据请求**（净荷轨；daemon 自动跟跳重定向不回调凭据门，注入表为空+出站机械摘帽双保险）；将注入 `Cookie`/`x-download-token` 的请求走默认前台会话 `dataTask`（凭据轨，`willPerformHTTPRedirection` 跨域摘帽门 live，`.part`+Range 续传，挂起后不由 daemon 代管）。净荷轨中断续传由带 `S1B_RESUME_MAGIC` 信封的 `.tmp/<safe>.resume` resumeData 承载。全貌与锚点见 SPEC §11.6。

### 7.6 Cookie 与凭据存储

- `ms_session`：不走 `HTTPCookieStorage`（AVPlayer/媒体栈不共享且语义不符）——沿用 `CookieStore` expect：内存缓存 + 持久化 actual。持久化推荐 **Keychain（kSecClassGenericPassword）**（凭证语义+备份策略可控）；`NSUserDefaults` 也可（对照 SharedPreferences 档位）
- **同步读契约**：Ktor 拦截器/媒体头注入点都可能同步读 → actual 实现内存态 + 落盘异步（对齐 `SharedPrefsCookieStore` 的「读同步、写 apply」语义）
- `server_url`/`download_token`：NSUserDefaults actual；写路径双写语义由 commonMain `SettingsRepository` 保留

### 7.7 文件、Files.app、iCloud 备份

- 根目录 `Application Support/MeowSync/`（或 Documents 若开 UIFileSharing）；下载目录打 `NSURLIsExcludedFromBackupKey`（对照 Android 工件不落备份语义；防 iCloud 把 FLAC 库算进配额）
- **存相对路径/bookmark 数据，禁存绝对路径**（container UUID 变，Finamp 被坑过；`LocalFileLocator` 的契约正好天然适配——它本来就只按 trackId 推导路径）
- `UIFileSharingEnabled` + `LSSupportsOpeningDocumentsInPlace`（可选）：让用户能经 Files.app 取走下载音频

### 7.8 发布渠道与审核风险

- Apple Developer Program **$99/年个人账号可上架**（Finamp 实证 id1574922594）
- **LAN app 审核风险真实存在**（Guideline 2.1 Information Needed——审核员连不到你的 NAS）：预案三选一——①demo 模式内置只读演示数据；②公网测试实例 + 审核备注提供测试账号；③随附录屏+说明。推荐 ② 或 ①，Finamp 类自托管应用通行做法
- TestFlight：内部免费、外部要 Beta 审核（轻）；**90 天过期**——建立周期性发版节奏而非一次冲刺
- `PrivacyInfo.xcprivacy`：UserDefaults 访问需声明 required reason（CA92.1 或合适类目）；无追踪 SDK→`NSPrivacyTracking=false`
- 加密申报：`ITSAppUsesNonExemptEncryption=false`（仅系统 TLS/无自研加密）

### 7.9 部署基线与版本标识

- **最低 iOS 版本（deployment target）**：CMP 1.12.x 底线 iOS 14；建议定档 **iOS 15+** 收敛测试面（iOS 14 的本地网络授权/ATS 差异面 §7.1/§7.2 已覆盖，定档越高差异越小）——Phase 0 S1 冒烟用最低档模拟器核一次后锁定。
- **device family**：`TARGETED_DEVICE_FAMILY=1`（iPhone-only）——对齐 §1.2 iPad 不优化裁切与开放问题 5；若日后改 universal（1,2）仅保「跑得动」，不投入适配。
- **User-Agent 与版本号源**：Android 形态 `MeowSync-Android/<ver> (Android <sdk>)`（NetworkModule.kt:75，`BuildConfig.VERSION_NAME`）；iOS 约定 `MeowSync-iOS/<ver> (iOS <build>)`，版本号统一取 `CFBundleShortVersionString`，commonMain 侧经 expect `AppVersionProvider` 读取——服务端虽不强校验 UA，日志/排障口径需可区分端。

---

## 8. 风险登记册

| # | 风险 | 等级 | 缓解 |
|---|---|---|---|
| R-1 | `AVURLAssetHTTPHeaderFieldsKey` 未文档化 key 未来失效/审核敏感 | 高 | vault 免注入只覆盖 provider 流（netease/qq/bilibili/yt 追 302→`/audio-proxy/t/` PUBLIC_GET，**无需注入**）；**`file_`（`/downloads/songs/<id>/file`）与 token 门控端点（DOWNLOAD_TOKEN 部署下 `qq/stream`/`bilibili/stream` GET）必须注入凭据**——`AVURLAssetHTTPHeaderFieldsKey` 首选实测、`AVAssetResourceLoaderDelegate` 官方兜底；S2 实测定案 |
| R-2 | CMP 对 Silkscreen→FusionPixel→CJK 的字体链无对应机制 | 高 | S3 三选一定案；最坏=系统回退（与 Android API<29 等价，已有降级先例）；最好=构建期 fontTools 合并（`tools/subset_font.sh` 已有子集化管线可复用） |
| R-3 | Kotlin 2.3 + Compose 大版本跳破坏 Android 基线（AGP 8.13 恰在 2.3.0 支持边界；KSP 2.2.21-2.0.4 需联动升；**CMP 1.12 对应 Jetpack Compose 较现 Compose BOM 2025.09/JC 1.9.x 是大版本跳，UI 行为面有回归风险**） | 中 | S0 独立提交先做（Compose 联动升级同批，Android 全量回归含 UI 走查）；翻车即回退，iOS 阶段整体顺延不带病上路 |
| R-4 | 上传曲可含 **opus/webm/ogg**——AVPlayer 原生不支持（iOS 17+ 仅 CAF 容器 opus） | 中 | 客户端检测容器→`UnplayableException` 等价物标记不可播（Android 侧本来就有不可播归因通道）；配套项 §10 列可选服务端转码；**不引入 VLCKit**（依赖体积与审核面不值） |
| R-5 | NSURLSession 后台下载语义与「协程状态机」不完全对齐（系统调度时机、completionHandler 30s 窗口） | 中 | D1 设计时把「事件回放」当一等公民；G4 止损=前台下载降级，不阻塞发布 |
| R-6 | Room/DataStore KMP 在实际工程里踩坑（KSP、sqlite 绑定、iOS 文件路径） | 中 | S4 探针前置；备选 expect/actual 持久层，逻辑层不受影响 |
| R-7 | LAN/自托管 App Store 审核被拒 | 中 | §7.8 三预案；TestFlight/sideload 降级渠道保底——**不构成产品死刑** |
| R-8 | CMP iOS 渲染性能/手势细节缺陷（Skiko 栈年轻） | 中 | G3 降级实现路径；像素 UI 自绘控件少系统依赖，风险面比 Material 应用小 |
| R-9 | 单人维护双平台后，契约演进漏改 iOS | 中 | KMP commonMain 单点承载契约；§9 对拍测试在两端 CI 同跑；sync/信封契约测试以 MockEngine 服务端夹具共享 |
| R-10 | K/N interop 与协程线程模型在播放器回调上踩坑（MPRemoteCommandCenter 回调线程/冻结） | 中 | `IosQueuePlayer` 回调统一 `Dispatchers.Main` 语义（对齐 ExoPlayer 应用 looper 约定，QueuePlayer.kt:13）；K/N 新内存模型下对象图无需冻结，但回调入口标记 `@ObjCAction`/线程断言 |
| R-11 | 本地网络授权被拒=errno 65，用户无引导 | 低 | onboarding 错误面识别 + 设置跳转引导（§7.2） |
| R-12 | CMP/依赖版本组合漂移（Room KMP、Navigation KMP 各自版本节奏） | 低 | 版本矩阵锁死在 gradle catalog；升级跟随 CMP 发布说明逐条核 |
| R-13 | TestFlight 90 天过期导致用户流失感 | 低 | 周期发版节奏 + 内购无（纯免费）——与 Finamp 同处境，可接受 |
| R-14 | 绝对路径存储被 container UUID 坑 | 低 | §7.7 相对路径/bookmark 约束写入实现约定，`LocalFileLocator` 天然合规 |
| R-15 | vault 终链过期/服务端重启（滑动 2h、绝对 24h、进程重启全表作废）——AVPlayerItem 烤死 URL 无重解析点，「暂停隔夜→恢复即跳曲」 | 中 | Phase 2 P6 自愈语义：`AVPlayerItemFailedToPlay`/403·404→`StreamUrlResolver` 重解析重建 item（恢复 positionMs、单次重试防环）+ `play()` 恢复路径对超龄终链强制刷新；与 Android `PlaybackErrorHandler` 跳曲语义对拍 |
| R-16 | CMP `BasicTextField`/TextField 在 iOS 的中文输入法风险：组字串显示、候选窗定位、键盘联动（搜索/login/onboarding/settings 为 IME 重度面；CMP 1.11+ 有原生 UITextInput 可选项） | 中-高 | Phase 3 搜索页真机实测前置验证；不通过→启原生 text input 选项或 expect/actual 包 `UITextField` |

---

## 9. 验证与对齐策略

### 9.1 测试资产分层复用（9,670 行基线）

| 测试层 | 现状 | KMP 后去向 | 对拍用途 |
|---|---|---|---|
| 纯 JVM 逻辑（42/47 文件） | coroutines-test + turbine + junit | **commonTest 平移**（QueueManagerTest 463 / QueueOpsTest 181 / LrcParserTest / HistoryDocCodecTest / SyncApplierTest / SerializersTest / IdPrefixesTest / PlaylistIdCodecTest / ServerReachabilityTest 的逻辑面；**DownloadStateMachineTest 793 行不在此列**——import `android.content.SharedPreferences`，属 Android 绑定文件） | 两平台同跑同一行为契约——**iOS 行为正确性=与 Android 同一份断言** |
| MockWebServer 9 文件 | JVM-only 依赖 | 留 androidTest 或改 **Ktor MockEngine**（ApiContractTest 301 行是信封/拦截器对拍核心，优先 MockEngine 化以进 commonTest） | 传输层行为对拍 |
| Robolectric 5 文件 | Android 绑定 | 留 androidTest（含 `DownloadStateMachineTest`——`SharedPreferences` 绑定，Phase 1 T4 对拍即在 Android 侧跑；欲迁 commonTest 须先解耦 SP 依赖） | Android-only 面不回迁 |

新增 iOS 行为测试：`IosQueuePlayer` 对 `ExoQueuePlayer` 的**方法级语义对拍表**（setQueue/insertItems/removeItems/moveItem/seekToIndex/seekCurrentToEnd 的边界用例两实现同断言——可用 `FakeQueuePlayer` 的断言骨架生成参数化用例）。

### 9.2 契约级对拍

- **信封与错误面**：`{code,message}`、`x-ms-auth: required`、超时矩阵、`needsToken` 白名单——以 `ApiContractTest` 为蓝本在 commonTest 用 MockEngine 复刻断言；iOS 真服务端联调用 docker `meowsync` 本地实例（repo 有 Dockerfile/docker-compose.yml）。
- **sync 语义**：seq 水位推进、墓碑 LWW、`doc:` KV——同一账号 Android/iOS/Web 三端互拉互推交叉验证（手工验收脚本固化）。
- **播放链**：`song_url`→302→vault→Range seek 每步在 iOS 真机记录 trace，对照 Android `StreamPrefetcher`/`StreamUrlResolverTest` 的缓存与回退断言；`file_` 受门控 GET（`kind=audio`/`cover`）的凭据注入路径单列对拍用例。
- **像素视觉**：关键屏 Android/iOS 截图并排走查（字体、1px 线、scanlines、抖动位），CJK 混排为必查项。

### 9.3 工程门禁

- Android 侧既有门槛不动：`lint abortOnError` + 全量 `test`；新增 `commonTest` 双 target 跑（JVM+iosSimulator 或至少 JVM——K/N 单测执行环境评估后记）。
- 每阶段门产物：对拍报告 + 决策记录（含未选方案与理由），供下一轮子代理/人审。

---

## 10. 服务端配套项（默认零改动；以下为可选/条件项）

**判断依据**：服务端无任何 Android 特有假设——播放链（302+vault+Range）、鉴权（cookie/token 双凭据、开放模式）、sync（seq+LWW）、封面代理均为通用 HTTP 契约，iOS 客户端可全等接入。**v1 服务端零改动。**

条件性配套（不阻塞 v1，独立评估）：

1. **HTTPS 反代建议（部署侧）**：公网暴露实例建议 nginx/Caddy 反代终结 TLS + `TRUST_PROXY` 配置——纯部署文档事项，非代码改动；可消除公网 HTTP 的 ATS 例外面。
2. **格式兜底（R-4 可选）**：若上传库含较多 opus/webm/ogg，服务端可加「容器探测→转码兜底端点」（ffmpeg 离线批转或按需 transcode）；客户端侧先以不可播标记规避，需求实锤后再议。
3. **审核用演示实例（R-7 条件项）**：若走「公网测试服」预案，需要一份可公开访问的演示部署+只读账号——运维事项，非代码。

---

## 11. 开放问题清单

1. **DI 选型**：Koin（运行期、上手快）vs kotlin-inject（编译期、KSP）——Phase 0 S4 探针后定；Hilt 注解面 43 文件，机制浅，两者均可行。
2. **AVPlayer 预取下曲**：Android `StreamPrefetcher` 已把「resolve+首字节」做掉，iOS 是否需要 `AVPlayerItem` 预建/preload 以保切歌延迟？Phase 2 实测决定（vault URL 已热的场景 AVPlayer 冷启成本未知）。
3. **iOS 无等价 media session 概念下的 `PlaybackController`**：门面是保留 commonMain 薄层还是直接 QueueManager？倾向后者（无 IPC），Phase 3 U2/U3 迁移时定。
4. **歌词偏移校准 UI**：`/song-meta` PUT 在契约白名单，界面要不要随 lyrics 屏一起迁？建议后置 v1.1。
5. **iPad/大屏**：是否接受 iPhone 布局放大运行？默认接受，不投入。
6. **本地网络权限被拒后的引导深度**：只做 toast+设置跳转，还是 onboarding 内置权限请求预热页？Phase 3 定。
7. **downloads 三件式工件的 Files.app 可见性**：开 `UIFileSharingEnabled` 是否带来「用户误删工件」的支持成本？Finamp 开了；建议 v1 开但下载目录独立子文件夹隔离。
8. **CarPlay 排期**：entitlement 审批周期不可控——v1 明确不做，但 `QueueSource`/now playing 信息结构预留接入点不堵死。
9. **K/N 单测执行环境**：commonTest 在 iosSimulator target 跑测试的稳定性（JB 官方支持但生态案例少）；保底=JVM target 跑逻辑测试 + iOS 侧只做集成验收。
10. **server_url 输入域名校验**：iOS 本地网络授权只对「local」生效，用户输入公网域名 HTTP 时 ATS 例外不覆盖——是否强制公网必须 HTTPS？建议：校验时警告不阻断（对齐 Android 现状），文档说明。

---

## 12. 附录：已核查事实清单

### 亲自验证（仓库/代码）

| # | 事实 | 证据 |
|---|---|---|
| V1 | main 130 .kt / 22,130 行；test 47 .kt / 9,670 行 | `find+wc` 实测 |
| V2 | `QueuePlayer` 接口纯 Kotlin（10 属性+12 方法），`ExoQueuePlayer` 实现 180 行同文件 | `core/playback/QueuePlayer.kt:15-180` |
| V3 | `QueueManager`(661)/`QueueOps`(110) 零 `android.*`/media3 import | grep -c=0 实测 |
| V4 | media3 直耦 7 文件 748 行 | grep -rl androidx.media3 + wc |
| V5 | `MeowSyncApi` 19 个 suspend 端点；`/ping` 不在接口内 | `MeowSyncApi.kt:38-83` 数行 |
| V6 | 拦截器纯函数化：isMediaPath/timeoutForPath/needsToken/toReachable | `Interceptors.kt:40-44,57-75,141-148`；`ServerReachability.kt:201-205` |
| V7 | `ms_session` 唯一持久化 cookie、按 host 隔离、`CookieStore` 同步读抽象 | `SessionCookieJar.kt:17-30,56,103` |
| V8 | `server_url`/`download_token` 双写 SharedPreferences 供同步读 | `BaseUrl.kt:15-45`；`SettingsRepository.kt:30-42` |
| V9 | ServerReachability「离线=服务器不可达」、contact 记账、看门狗节奏 | `ServerReachability.kt:36-63` |
| V10 | Room 六表 v2 + MIGRATION_1_2 | `AppDatabase.kt:9-24,38-43`；`Entities.kt` @Entity×6 |
| V11 | 11 条 typed routes | `Routes.kt:14-69` |
| V12 | ui/pixel 11 文件 2,728 行；Android 钩子=ANIMATOR_DURATION_SCALE(PixelEffects.kt:63)+createBitmap/BitmapShader(:145-155)+CustomFallbackBuilder 字体链(PixelType.kt:53-72) | wc+grep+read |
| V13 | 字体资产 fusion_pixel_12 + silkscreen×2；`tools/subset_font.sh` 存在 | `res/font/` ls |
| V14 | 下载=协程状态机+opLock stripes+`.part`+Range（206 校验/416 重试）+FGS dataSync；无 WorkManager | `TrackDownloadManager.kt:135-137`；`OkHttpDownloader.kt:46-84`；`DownloadExecutorService.kt:96-101`；grep WorkManager=0 |
| V15 | `meowsync://resolve/<id>` 占位 scheme + ResolvingDataSource 懒解析 + 30s 上限 | `MediaItemMapper.kt:33-35`；`StreamResolvingDataSourceFactory.kt:18-64` |
| V16 | StreamPrefetcher 302 终链捕获回写 vault URL（`/audio-proxy/t/` 终链入正缓存） | `StreamPrefetcher.kt:124-161` |
| V17 | `ResolvedStream.headers` 预留但 v1 终链无需附加头 | `ResolvedStream.kt:5-11` |
| V18 | `FakeQueuePlayer` 在测试中真实使用 | `test/.../PlaybackFakes.kt`、`QueueManagerTest.kt` |
| V19 | Kotlin 2.2.21 / AGP 8.13.0 / media3 1.8.0 / Room 2.7.2 / DataStore 1.1.7 / Retrofit 3.0.0 / OkHttp 4.12.0 / Coil 3.2.0 / Navigation 2.9.4 / Hilt 2.57.2 / coroutines 1.10.2 / serialization 1.9.0 / Gradle 8.14.3 | `libs.versions.toml`；`gradle-wrapper.properties` |
| V20 | 服务端：无 /api 前缀、BASE_PATH fetch 入口剥离、auth-gate 三态（cookie/token/开放）、`/audio-proxy/t/` PUBLIC_GET、`X-Ms-Auth` 踢门、vault 2h 滑动/24h 封顶、`/downloads/queues` 异步+轮询、`/remote` WS、{code,message} 信封 | `netease-api-server.js:40-203`；`auth-gate.js`；`stream-vault.js:12-53`；`api-path.js`；`routes/downloads.js:57-121` |
| V21 | CMP 版本矩阵：最新 1.12.1；**CMP 1.11+ native/web 要求 Kotlin ≥2.3**（CHANGELOG #2755；1.11.1 native 特性需 2.3.10）；Kotlin 2.3.0 KMP 插件 AGP 范围 8.2.2–8.13.0（本项目 8.13 恰在界内）、2.3.10+ 到 AGP 9.0 | kotlinlang.org 兼容表 + CMP changelog |
| V22 | Codemagic 个人 500 min/月 M2 免费（超 $0.095/min）；GH Actions macOS $0.062/min | codemagic.io 定价页 |
| V23 | 测试分布：42/47 纯 JVM，5 文件 Robolectric/Android，9 文件 MockWebServer | grep 实测 |

### 采信 CTO 简报（未独立复核）

| # | 事实 | 说明 |
|---|---|---|
| A1 | Finamp 版本/分支/App Store id/许可证细节（MPL-2.0+Exhibit B）、TestFlight 90 天、errno 65、container UUID 坑、flutter_downloader 弃用史、Isar iPad 崩溃、CarPlay entitlement 流程 | 本地无 Finamp 仓库可复核；方向与公开常识一致，风险等级低 |
| A2 | Koin/kotlin-inject、Ktorfit、kmpworkmanager 生态状态 | 未逐版本核实；S4 探针会实锤 DI 项 |
| A3 | `AVURLAssetHTTPHeaderFieldsKey` 业界使用广度（JW Player 文档） | 未文档化 key 的「存在且被用」可信；S2 实测为本规格自己的裁决依据 |
| A4 | Xcode Cloud 25h/月含付费账号 | 苹果官方档位，低敏感 |
| A5 | 「CMP iOS stable 自 1.8.0(2025-05)」 | 与官方时间线一致 |
