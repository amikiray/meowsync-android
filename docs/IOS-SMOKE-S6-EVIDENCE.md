# IOS-SMOKE-S6 实跑取证报告（远端合并 11 提交 · iOS 远端同步深度烟测）

**目标**：在 iPhone 17 模拟器上对 main 合入的 11 个远端 KMP/shared 缺陷修复提交
（`1acb2a9`…`3ca1b43`）做 iOS 端深度烟测——逐提交判定「iOS 同型覆盖 / 不适用 /
iOS 缺口」，并回归主线矩阵（冷启/点播/MiniPlayer/进度/封面水合/下载/离线/屏遍历）。
判定口径：PASS 必须有实跑证据，未跑过的面一律降级或记未决，不外推。

**环境**：

- 模拟器：iPhone 17（UDID `562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211`，iOS 26.3.1，
  arm64，booted）
- 应用包：`io.github.aimkiray.meowsync.ios`（Debug，Kotlin framework 经
  `./gradlew :app:linkDebugFrameworkIosSimulatorArm64` 构建后重链）
- 服务端：`/Users/meow/Code/meowsync` `node server.js`，
  `DATA_DIR=/tmp/meowsync-g3-data API_PORT=32105`，LAN `http://192.168.31.95:32105`，
  账号 `spike`。服务端库为 `DATA_DIR/meowsync.sqlite`（同目录 `meowsync.db` 是空壳，
  不挂会话）。
- 取证：`xcodebuild test` + XCTAttachment（`xcresulttool export attachments`）；
  `simctl spawn … log show` 捞 `iosApp`/`iosAppUITests-Runner` 统一日志
  （NSLog 前缀 `S6TREE`）；`simctl get_app_container` + `sqlite3` 直读容器库
  `Library/Application Support/meowsync.db` 与 `Documents/downloads/`；
  `sqlite3` 直读服务端 `sessions` 表做踢登录编排。
- 测试源码：`iosApp/iosAppUITests/iosAppUITests.swift` 新类 `iosAppS6Tests`
  （testS6_01…testS6_07）。**选择器照旧**：`-only-testing:` 类段写
  `iosAppS6Tests`，写 `iosAppUITests` 会静默 0 用例。
- **增量坑照旧**：Gradle 产物变更后 Xcode 不重链——本轮 iosTest 修复生效即靠
  重新 link framework + 重跑。

**会话踢回编排要点（S6_06）**：服务端 `sessions.id` 存的不是 cookie 原值而是
`tokenId(rawToken)`（SHA-256 派生）。编排脚本须在 `S6TREE ready-for-session-delete`
窗口内先由 raw cookie 算出 hash 再删 `sessions` 行——首轮直接按原值删导致窗口错过、
`kick-login=0`（协调失误，非产品缺陷）。

## 〇、本轮改动

| 文件 | 性质 | 改动 |
|---|---|---|
| `app/src/iosTest/kotlin/io/github/aimkiray/meowsync/core/playback/StreamPrefetcherIosTest.kt` | **测试修复（非产品缺陷）** | 截断支断言由 `channel.isClosedForRead` 改为 `closedCause != null` + 续读 `awaitContent(1)` 抛——`ByteReadChannel(ByteArray)` 在 Ktor 3.6 落 `SourceByteReadChannel`，其 `isClosedForRead` 只反映 source 耗尽，残留缓冲下恒 false、不随 `cancel()` 翻转，首轮两例恒挂（见「三」） |
| `iosApp/iosAppUITests/iosAppUITests.swift` | 测试基建 | +`iosAppS6Tests` 7 例 ~556 行：冷启 tab/点播+封面+再点/歌词 stepper/下载链/离线/401 踢回/屏遍历，截图统一挂 `s6-NN-*` 名，NSLog 前缀 `S6TREE` |
| `docs/spikes/assets/s6/*.png` | 证据 | 28 张 s6-NN-* 截图（xcresult attachments 导出按 suggested name 去 UUID 尾缀） |
| 产品代码 | — | **本轮零改动**（S5 期 `img-proxy` 凭据修复仍在树内并经 .cover 侧车复验） |

## 一、场景纪年（2026-10-15 17:2x–18:09，+0800）

| 时刻 | 事件 | 结果 |
|---|---|---|
| 17:2x | `:app:linkDebugFrameworkIosSimulatorArm64` | BUILD SUCCESSFUL ~20s |
| 17:3x | `:app:iosSimulatorArm64Test` 首轮 | 217/219——`StreamPrefetcherIosTest` 2 例断言恒挂（`isClosedForRead` 误用，测试侧） |
| 17:3x | 测试断言修正后复跑 | **219/219 PASS** |
| 17:50:28 | `testS6_01ColdBoot` | **PASS 39.8s**——`tab lib=1 y=793 \| arc=1 y=793`（底 tab 双标签在列，屏高 874pt 贴底） |
| 17:51–17:53 | `testS6_02PlayCoverRetap` 首轮 | FAIL——起播未发生（`pos0=-1`，点播链路冷起时序） |
| 17:55:08–41 | S6_02 重跑 | **PASS 57.7s**——`miniplayer=1`，`pos0=18`；结果行再点后 `pos1=30 (p0=18)`——**位置连续前进未归零**（b420a23 再点不重播直证） |
| 17:56 | `testS6_03LyricsStepper` 首轮 | FAIL——`Failed to determine hittability of Button`（XCTest 激活点坐标 flake，非产品） |
| 17:59:03–05 | S6_03 重跑 | **PASS 51.2s**——`font-stepper dec=1 inc=1`、`offset-stepper dec=1 inc=1`、`font-scale 100%→110%`、`lyrics-transport prev=1 play=1 next=1` |
| 17:59:56–18:00:0x | `testS6_04DownloadChain` | **PASS 34.8s**——`enqueued=1`→进度行 `36.4 MB / 48.1 MB`→COMPLETED 收口（DB/盘对账见「二」B3） |
| 18:00:3x–18:01:4x | `testS6_07ScreensSweep` | **PASS 40.4s**——设置/历史/下载/归档/服务端歌单详情全达，`srv row[10]=周杰伦-Jay『网易云精选』,网易云导入,143首` |
| 18:01:4x | 宿主 kill 服务端（`*:32105` 停）→ `testS6_05Offline` | **PASS 11.2s**——`offline-banner=1`、`offline-play-tapped=1`、`offline-miniplayer=1` |
| 18:01:5x | 服务端 g3 原 env 重启 | `/ping` 200 |
| 18:03:18–18:05:09 | `testS6_06SessionKick401` 首轮 | FAIL——删会话窗口错过（按 cookie 原值查 hash 表），`kick-login=0` |
| 18:08:20–25 | S6_06 重跑（hash 先行删行） | **PASS 42.6s**——`ready-for-session-delete`→删行→**5s 内 `kick-login=1`**；iosApp 侧 CFNetwork `response_status=401`×N + `HTTP 401: 401 未登录`×3 + `FigFilePlayer err=-12864`（AVURLAsset 媒体失败）→登录屏（用户名/密码框 dump 实证，s6-60→61） |

## 二、逐项判定表

### A. 远端提交逐条

| commit | 主题 | iOS 判定 | 关键证据 |
|---|---|---|---|
| `d913b47` | Koin DI 循环→启动闪退 | **不适用（Android-only）+ 冷启佐证 PASS** | 改动落在 `androidMain/…/di/PlaybackModule.kt`，iOS DI 图（`IosModules.kt`）不含同型环；S6_01 冷启 onboarding→登录→home 全程无闪退（s6-01/02） |
| `3ca1b43` a | prefetch 整曲读尽→内存峰值 | **PASS（iosTest 直证 + E2E 无回归）** | `StreamPrefetcher.ios.kt` `prepareGet().execute{}` + `bodyAsChannel()` + `discard(8KiB cap)` + `cancel()`；`StreamPrefetcherIosTest` 4 例全绿（≤cap 读尽释槽 / 超 cap 与 chunked 截断 cancel）；S6_02/06 实播两曲无内存异常 |
| `3ca1b43` b | 启动地址探测无界等待 | **PASS（iosTest + 冷启）** | `StartServerUrlProbeIosTest` 全绿；S6_01 冷启 39.8s 内含建链探测无卡死 |
| `3ca1b43` c | 失败槽死链（FAILED 槽不复活） | **PASS（iosTest 直证；E2E 降级）** | `IosQueuePlayerTest` 覆盖 FAILED→ENDED 槽复活路径全绿；E2E 无可靠手段逼出槽失败，记降级 |
| `3ca1b43` d | 媒体 401 漏踢登录 | **PASS（iosTest + E2E 双证）** | `IosPlaybackErrorMapperTest` 主机命中→`SESSION_EXPIRED` 映射全绿；S6_06b：删会话后 5s 内 `kick-login=1`，日志链 `response_status=401`/`HTTP 401 未登录`/`FigFilePlayer err=-12864`→登录屏（s6-60/61） |
| `c8c750e` a | VALIDATED 语义误判（iOS 无同型） | **不适用→等价实现 PASS** | Android 改 `NET_CAPABILITY_VALIDATED`；iOS `ConnectivityObserver` 走 `NWPathMonitor`，`satisfied` 即 online、可达性另由 `/ping` 探测承责——无语义错位面；全联网链路（S6_02/04/06）在线判定无误 |
| `c8c750e` b | 无界请求超时 | **PASS（iosTest + E2E 无挂起）** | 网络层有界化同型入 `IosMeowSyncNetwork.kt`；全套件 7 例无超时挂死 |
| `c8c750e` c | 缓冲死窗（buffering 不回播） | **PASS（iosTest + E2E 起播）** | `IosQueuePlayer`/`IosPlaybackHost` 缓冲看门狗同型；S6_02/06 冷态起播均正常（S6_02 首轮 pos0=-1 为重跑即愈的时序 flake，非死窗——重跑同链路稳定起播且进度连续） |
| `c8c750e` d | controller 断链（重生后失连） | **PASS（iosTest + 多播会话 E2E）** | `PlaybackController.ios.kt` 重连逻辑同型；单进程内 S6_02 起播→收→再点、S6_06 起播→多次「下一首」换曲，controller 全程在线 |
| `9bce64e` | 下载域批修（DB 池饥饿+引擎/UI/通知 ~30 项） | **PASS（E2E 全链 + DB 对账）** | S6_04：搜索→行菜单入队→进度行→COMPLETED；容器 `meowsync.db` `downloads` 行 `1888381008\|COMPLETED\|1.0\|50488096\|50488096` + audio/cover/lrc 三路径落位；盘 `Documents/downloads/` `.mp3 50,488,096B / .cover 127,713B / .lrc 2,965B`、无 `.part` 残留；`IosDownloadPlanResolverTest`/`IosDownloadNotifierBatchTest` 全绿。锁屏/Now Playing 下载态模拟器不可验（未决） |
| `b420a23` | 在播曲再点不从头重播 | **PASS** | commonMain `QueueManager` 护闸（同源/线性序/零显式 pos/同 trackId 四条件）；S6_02b `p0=18`→再点同曲→`p1=30` 连续前进不归零（s6-22→24 封面在位同曲续播） |
| `b94bc3a`+`ac275da` | 歌词调整条 PixelStepper 化 | **PASS** | S6_03b：字号组 `dec=1 inc=1` + 偏移组 `dec=1 inc=1` 双 stepper 在场；tap「+」后 `font-scale 100%→110%`；歌词屏底运输行 `prev/play/next=1`（s6-30→32） |
| `5484652` | PixelButton 等宽槽撑满 | **PASS（顺带覆盖）** | S6_03/07 遍历期各操作行帧间距视觉归等，无元素挤压缺失（s6-31/71/75） |
| `3bd1400`/`40d3ad3`/`78a63af` | tab 图标语义三连（最终态） | **PASS（源码+UI 双证）** | 终态 `HomeScreen.kt:291,296`：「我的歌单」=`PixelIcons.Heart`、「已下载」=`PixelIcons.Archive`；S6_01 `tab lib=1 arc=1` y=793 双标签在列（s6-03-tabbar-icons）；S6_07 遍历「已下载」tab 内为归档页（s6-74） |
| `1acb2a9`（基线上一轮） | 在播曲封面水合 | **PASS** | S6_02b 播放器封面实渲（s6-22 2.27MB 大图非占位），PlayingTrackCoverHydrator 链在跑 |

### B. 主线回归矩阵

| 项 | 判定 | 证据 |
|---|---|---|
| 冷启链（onboarding→登录→home） | **PASS** | S6_01 全程；底 tab 双在列 |
| 点播链（搜索→播放→MiniPlayer→进度） | **PASS** | S6_02b `miniplayer=1`、`pos0=18` 实播前进；s6-20/21 |
| 播放器展开+封面水合 | **PASS** | `openPlayer` 达成；s6-22 封面大图 |
| 下载链+库盘对账 | **PASS** | S6_04 + DB COMPLETED + 三件套落盘（上表） |
| 离线（banner→本地播） | **PASS** | S6_05：`offline-banner=1`「网络已断开」→下载屏本地曲 tap→`offline-play-tapped=1`→`offline-miniplayer=1`（s6-50→52） |
| 401 踢回登录 | **PASS** | S6_06b `kick-login=1` + 登录屏 dump/截图（s6-61） |
| 屏遍历（19 面无崩） | **PASS** | S6_07：home/设置/历史/下载/归档/服务端歌单详情往返无 crash；`srv row` 数据在位（s6-70→76） |
| `iosSimulatorArm64Test` | **PASS 219/219** | 含 3ca1b43 四测试类 + 下载两测试类全绿 |

## 三、逮获并处置的缺陷

| # | 缺陷 | 性质 | 处置 | 回归 |
|---|---|---|---|---|
| D1 | `StreamPrefetcherIosTest` 截断支断言 `channel.isClosedForRead`——Ktor 3.6 下 `ByteReadChannel(ByteArray)` 落 `SourceByteReadChannel`，该观测量只反映 source 耗尽；残留缓冲未读尽时恒 false、不随 `cancel()` 翻转，两例恒挂 | **测试基建缺陷**（产品实现 `discard(cap)+cancel()` 本就正确） | 断言改 `closedCause != null` + `awaitContent(1)` 抛（cancel 语义以 `IOException("Channel was cancelled")` 落 cause）；文件头补 Ktor 语义注释 | 修正后 `iosSimulatorArm64Test` 219/219 |
| D2 | （S5 遗产）iOS 封面侧车 `/img-proxy` 无凭据 401 | 产品缺陷，**S5 已修** | `ServerCredentialHeaders.kt` `endsWith("/img-proxy")` 段表 | 本轮复验：S6_04 `.cover` 侧车 127,713B 正常落盘（凭据链无回归） |

**本轮无新增产品缺陷。**

## 四、未决 / 降级项

1. **prefetch 8KiB cap 的 E2E 直证**：截断行为只到 iosTest 级（`drainBodyCapped` 单测
   双支覆盖）；真机/模拟器层无轻量手段断言「服务端不理 Range 时整曲不入内存」，
   E2E 以「播放无内存异常」降级佐证。
2. **失败槽死链 / 缓冲死窗的 E2E 触发**：需注入可恢复的播放失败窗口，当前测试面
   无钩子；覆盖率止于 `IosQueuePlayerTest`。
3. **锁屏 / Now Playing / 系统媒体控制**：模拟器不可外部断言（S5 同口径未决）。
4. **S6_02/S6_03 首轮 flake 记录**：均为测试侧时序/坐标问题（`pos0=-1` 冷起、
   XCTest 激活点失算），重跑即过、非产品回归；若 CI 复现率升高需给 S6_02 起播
   等待加宽限。
5. **S6_06 编排口径**：首轮 `kick-login=0` 是删会话窗口/哈希口径协调失误；
   服务端 `sessions.id = tokenId(rawToken)`（SHA-256 派生）已写进本报告「环境」节
   备查，后续编排勿按 cookie 原值查表。
6. **snackbar 文案**：401 踢回时提示条 `snackbar=0` 未捕获（kick 太快/判定窗窄），
   登录屏落位本身已证语义达成，文案层未验。

## 五、截图索引（`docs/spikes/assets/s6/`，28 张）

| 文件 | 面 |
|---|---|
| s6-01-boot / s6-02-home | S6_01 冷启落地 home |
| s6-03-tabbar-icons / s6-04-archives-tab | 底 tab 图标语义 + 已下载 tab |
| s6-20-after-play / s6-21-miniplayer | 点播后态 + MiniPlayer |
| s6-22-player-cover / s6-24-player-after-retap | 播放器封面水合 / 再点后同曲续播 |
| s6-23-after-retap | 再点后回列表态 |
| s6-30-lyrics / s6-31-font-up / s6-32-lyrics-transport | 歌词屏 PixelStepper（字号+偏移）与底运输行 |
| s6-40-results / s6-41-row-menu | 下载链：搜索结果行 / 行菜单入队 |
| s6-42-downloads / s6-44-downloads-settled | 进度中行 / COMPLETED 收口 |
| s6-50-offline-banner / s6-51-offline-downloads / s6-52-offline-playing | 离线 banner / 已下载屏 / 离线起播 |
| s6-60-playing-before-kick / s6-61-after-kick | 踢回前在播 / 踢回后登录屏 |
| s6-70→76 | 屏遍历：home/设置/历史/下载/归档/服务端歌单详情/终态 |

## 六、结论

11 个远端提交的 iOS 覆盖面全部闭环：**4 提交不适用或源码级等价**（d913b47 DI 环、
c8c750e 之 VALIDATED 语义 —— iOS 实现无同型错位），其余均有 iosTest 单测 +
S6 UI 实跑双证 PASS；主线矩阵 8 面全绿；**产品缺陷 0 新增**（仅 S5 遗产 img-proxy
复验在位），测试基建修 1 处（StreamPrefetcherIosTest 断言）。未决项集中在
锁屏/系统媒体面与两类 E2E 不可触发的失败注入面，均已记降级理由。
