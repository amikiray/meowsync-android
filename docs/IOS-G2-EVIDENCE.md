# iOS Phase 2 G2 证据——播放栈落地

- **证据平台标注**：编译/单测 = macOS 15.8.1 + Xcode 26.3 + Kotlin 2.3.21；`iosSimulatorArm64Test` 实测 = iPhone 17 Simulator, iOS 26.3.1。
- **真机缺口如实登记**：G2 原文要求真机完成「建队列→播放→锁屏控制→打断→杀进程恢复快照」全链路——本机无 iOS 真机，该链路全部标注「待真机复验」，以 iosSimulatorArm64Test + 逐环对拍 android 语义代偿。

## G2 门核验

| 门项 | 状态 | 证据 |
|---|---|---|
| QueueManagerTest/QueueOpsTest 在 commonTest 绿 | ✅ | `app/src/commonTest/.../`（git mv 保历史），kotlin.test 化；JVM 侧经 androidUnitTest 跑绿、iOS 原生 `iosSimulatorArm64Test` 同跑绿（29+15 用例） |
| IosQueuePlayer 新增行为测试绿 | ✅ | `app/src/iosTest/.../IosQueuePlayerTest.kt` 10 用例 54/54 套件绿（file:// 物化链/槽位簿记/索引/意图位/失败对账/repeatMode） |
| 真机全链路 | ⚠ 待真机 | 无设备；见「待真机复验清单」 |

## P1–P6 落地对账

| 任务 | 交付 | 验证 |
|---|---|---|
| P1 IosQueuePlayer | 单 AVPlayer + `List<AVPlayerItem>` 权威表（不取 AVQueuePlayer）；槽位激活边界 resolve；当前项保护/索引簿记/REPEAT_* 语义对拍 ExoQueuePlayer | iosTest 10 用例 + 评审逐环对拍 |
| P2 取流层 | StreamUrlResolver/ResolvedStream→common（HttpUrlBuilder/PlatformClock expect，android 保 byte-level/单调语义）；StreamPrefetcher expect+双 actual（ios=ktor-darwin，`followRedirects=false` 专用 client 保 302 Location 捕获）；凭据注入 `AVURLAssetHTTPHeaderFieldsKey`（K/N 未导出常量→字面量，值同形） | 541→544 JVM 绿 + 对拍 |
| P3 锁屏三件套 | IosLockScreenBridge（NowPlaying 双流推送+1s elapsed ticker+RemoteCommand 绑定走 QueueManager 直调）+ IosAudioSessionCenter（打断/路由处理）+ enablement 挂 playback 流修复 | 评审+复验闭环 |
| P4 IosPlaybackHost | attach/detach 生命周期对齐 service；快照恢复不自动播；倍速恢复；会话激活**延迟到首次播放意图**（android handleAudioFocus 等价，不抢占其他 app 音频）；detach 补 release() 防观测泄漏 | 评审+复验闭环 |
| P5 错误归因 | classifyPlaybackError 六环表上 common（errorCode 拆三布尔标记喂入）；android 委托零行为变；IosPlaybackErrorMapper（errorLog 主源+NSError underlying 回退 -1100→404/-1012/-1013→401；UnplayableReason 三通道） | 评审+复验闭环 |
| P6 终链自愈 | 403/404/401 死信→forceRefresh 重解析一次→同一凭据链重建→失败位续播；每链 linkHealed 预算防环+`!slot.failed` 门防复活；play() 恢复链龄≥90min 后台 stage 刷新不换装；resolve(forceRefresh) 默认参 android 零变 | iosTest 失败对账用例 + 3 新 JVM 测试 |

## 集成件

- `PlaybackController.ios` 真实现（500ms 轮询+命令经 onPlayerThread(Main) 逐字委派 QueueManager）
- `di/IosModules.kt` 四模块（app/data/network/playback）+ `startIosKoin()` 幂等
- `MainViewController` 启动序 + `Info.plist UIBackgroundModes=audio`
- 附产：`IosConnectivityObserver`(NWPathMonitor)/`IosLocalFileLocator`/`IosKvStores`

## iosSimulatorArm64Test 实证逮出并修复的真实缺陷

1. **K/N ObjC 包装坑**：`player.currentItem` 等跨边界取值每次产新 Kotlin 包装 → 4 处 `===`/`!==` 同例判定失效（DidPlayToEnd/FailedToPlayToEnd 被静默吞没，P0 级）→ 全部改 `==`/`!=`（isEqual→指针相等），并留防坑注释。
2. **KVO 三途实证全堵**：匿名成员 selector `NSInternalInconsistencyException`、block-KVO 未进 K/N Foundation lib → 换 100ms `dispatch_after` 主队列自续轮询 `reconcileAndEmit`（幂等边沿节流；500ms periodic observer 保留兜底；DidPlayToEnd 仍走 NSNotification 直收）。

## 回归面

- `testDebugUnitTest` **544/544**（541+P6 新增 3）；`iosSimulatorArm64Test` **54/54**
- `assembleDebug` / `compileKotlinIos{Simulator,}Arm64` / `linkDebugFrameworkIosSimulatorArm64` / `lintDebug` 全绿
- androidMain 播放链调用面零变（resolver forceRefresh 为默认参扩展）

## 待真机复验清单（G2 缺口）

- AVPlayer ReadyToPlay/自然推进/DidPlayToEnd（裸 test 二进制 -12746 环境受限，.app 宿主未验）
- 锁屏控制实按（播放/暂停/上下曲/seek/skip±）与 NowPlaying 显示
- 来电打断→暂停→恢复、拔耳机→暂停、后台保活
- vault 过期自愈续位、暂停>90min 恢复的后台刷新
- 冷启不抢占其他 app 音频（playWhenReady 延迟激活生效）
- Keychain/KeyValueStore 值面（S4 遗留）

## 已知取舍登记

- `systemUptime` 深睡停走→隔夜暂停的链龄预判漏触发→失败自愈兜底（保守方向，代码注释登记）
- 媒体 401+x-ms-auth→SESSION_EXPIRED 在原生 AVPlayer 路径不可达（无 ResourceLoader 拦截面，responseHeaders 恒 null）——重登录引导靠 transport 层 401 单保险，与 android 结构一致
- `AVURLAssetHTTPHeaderFieldsKey` 字面量（K/N 常量未导出）；Darwin 引擎 connectTimeoutMillis 落空（socket/request 有效）
- `IosLocalFileLocator` 下载表 iOS 恒空（Phase 4 D1-D3）；`ServerReachability` ios actual 已落地真实现（NWPathMonitor 连通边沿 + 看门狗 /ping，机制镜像 android）
- `AVPlayer` 流媒体走 AVFoundation 原生网络栈、不经 ktor `HttpClient` → 播放流量不产生 `ServerReachability` 接触证据（android ExoPlayer 经 `OkHttpDataSource` 共享 client、`ServerContactInterceptor` 记账）——可达性裁决靠看门狗 /ping cadence 兜底，架构差分记档
