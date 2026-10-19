# IOS-G3 实跑取证报告

**目标**：iOS 壳（MainViewController → AppScaffold → MeowSyncNavHost）+ 全 DI 图在真模拟器上对 Android 行为契约逐屏取证。
**环境**：iPhone 17 模拟器（UDID `562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211`，iOS 26，arm64），worktree `/Users/meow/.wt/p3g3`（base `9ce1b41`），服务端 `meowsync` 本地实例 `npm run dev -- --port 32105`（LAN `http://<LAN_HOST>:32105`，账号 `spike/<REDACTED_PASSWORD>`，authEnabled=true、setupRequired=false）。
**方法**：`xcodebuild test` 驱动 XCUITest（仿 `spikes/cmp-smoke` S3 先例——`simctl` 无 tap 能力）；逐步截图落 XCTAttachment；`simctl spawn log show/stream` 捞 `iosApp` 进程统一日志与 CFNetwork 流量。

## 一、运行期缺陷修复（实跑暴露，两例均为 iOS 特有）

### F1 `NSLog("%@", kotlinString)` → EXC_CRASH(SIGABRT)

- **现象**：seeded `server_url` 冷启在探针路径崩溃（ips `iosApp-2026-10-13-142014.ips`：栈顶 `objc_opt_respondsToSelector` ← `NSLog` ← `transportConfig$4.invoke`）。
- **根因**：K/N `String` 经 C varargs 落 `char*`（UTF-8），`%@` 把指针当 ObjC `id` 发 `respondsToSelector` → abort。任一非 2xx 走 `onHttpError` 即崩。
- **修复**：`core/util/PlatformLog.ios.kt` 新增 `iosNsLog(message) = NSLog("%s", message)`；iosMain 全域 NSLog 调用点收口（`IosModules.onHttpError`、`MainViewController` 壳装配、`PlayerPlatform` toast、`IosDownloadPorts` logger、`IosAudioSessionCenter`）。`as NSString` 桥已证不可行（K/N 编译期 "cast can never succeed"）。

### F2 `PingResult.Ok is PingResult.Fail` → true（K/N 嵌套 sealed interface `is` 塌缩）

- **现象**：onboarding「连接并保存」后进程消失（ips `142554`：StandaloneCoroutine unhandled → `kotlin.NoWhenBranchMatchedException`）。
- **取证路径**：submit 协程体加 try/catch + `platformLogWarn`（NSLog 留证）→ `log show` 捞得 `ping fail class=Ok value=Ok` —— **`Ok` 实例通过了 `is Fail` 检查**，落进 `pingErrorMessage(fail)` 的 Fail 分支表抛 `NoWhenBranchMatched`。
- **根因**：K/N 对**两层嵌套 sealed interface**（`sealed interface PingResult { object Ok; sealed interface Fail {…} }`）的中间接口做 `is` 判时疑似塌缩到根接口表——`is Fail` 实为 `is PingResult`。clean 重建后复现一致，排除增量 klib 陈腐。
- **审计结论**：全仓唯一两层嵌套 sealed interface 即 `PingResult.Fail`；其余 `is PingResult` 用点（`SettingsViewModel` ping 结果 `when`、`ServerReachability.toReachable`）都是 `Ok` 等值分支在前/`is Fail.Http` 叶子类型在后，天然免疫。
- **修复**：`OnboardingViewModel.submit` 改 `ping !== PingResult.Ok` 恒等判优先；`pingErrorMessage` 分支全改 `is` 类型判 + `else` 兜底文案（不再 throw）。

### F3 ATS：局域网明文 HTTP

- `iosApp/Info.plist` 加 `NSAppTransportSecurity → NSAllowsLocalNetworking=YES`（S2 报告已预警；不加则 IP-literal `http://192.168.x.x` 在真 app 包被 ATS 拦）。

### 诊断仪表（保留）

- `OnboardingViewModel.submit` 协程体 try/catch → `platformLogWarn` + 重抛（K/N 无 JVM 默认 handler，漏网异常即 terminate；留证后维持原崩溃语义）。
- `OnboardingScreen` nav collector `navigateTo` 同构包装。
- 两者对 Android 零行为差（`platformLogWarn` android actual=`Log.w`）。
- `PlatformLog.android.kt` 的 `Log.w` 加 `runCatching` 兜底：JVM 单测无 Robolectric 时 `android.util.Log` 是 not-mocked 空桩会抛——告警日志不应成为被测路径失败源（`OnboardingViewModelTest` 两个 Turbine 超时即此所致，修复后 15/15 绿）；真机行为不变。

## 二、构建与运行

```bash
./gradlew :app:linkDebugFrameworkIosSimulatorArm64 -q   # OK（clean 后亦 OK）
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug \
  -destination 'id=562FDC9E-...' build                  # BUILD SUCCEEDED
xcodebuild … -resultBundlePath /tmp/g3-*.xcresult test  # testA/B/C 全 SUCCEEDED
```

新增 `iosAppUITests` target（pbxproj 手工接线 + scheme `TestableReference`），驱动文件 `iosApp/iosAppUITests/iosAppUITests.swift`：
`testAG3Chain`（onboarding→login→home）/ `testBG3Screens`（settings/downloads/search/history/archives tab）/ `testCG3Playback`（搜索→点播→MiniPlayer→player→queue）。

**最终验收**：`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileKotlinIosSimulatorArm64` —— 544 JVM 单测全绿 + Android debug APK + iOS framework 编译，BUILD SUCCESSFUL。

## 三、屏级证据（截图在 `docs/spikes/assets/`）

| 截图 | 内容 | 对照 Android 契约 |
|---|---|---|
| g3-00-cold-boot | 首装冷启探针屏（像素字 GameBoy 皮肤正常） | LoadingBox+底色一致 |
| g3-01-seeded-login | `server_url` 已配冷启 → 直落 login（含"当前服务器：…"） | decideStartDestination 三态一致 |
| g3-10-boot | onboarding（服务器地址框+连接并保存） | 首装 startDestination |
| g3-11-server-typed | 键入 `<LAN_HOST>:32105`（无 scheme 补 `http://` 预览） | normalizeServerUrl 同口径 |
| g3-12-after-connect | ping 200 → **login 屏**（用户名/密码/显示密码/更换服务器） | ping→authStatus→login 链通 |
| g3-13-login-filled | 凭据已填 | — |
| g3-14-after-login | `/auth/login` 200 → **home**（歌单库/服务端歌单双 tab、搜索/下载/历史快捷入口、本地下载伪单） | 登录态 + 清栈 |
| g3-20-home | 二次冷启：session cookie 持久 → 直落 home | CookieStore `session_cookies` NSUserDefaults 持久 |
| g3-21-settings | 设置全屏（服务器/账号 spike·admin/音质/WiFi-only/令牌/主题/CRT/抖动/关于/退出登录/更换服务器） | 设置条目全集 |
| g3-22-downloads | 下载管理屏 | — |
| g3-23-search | 热门搜索标签云（真实 `/search_hot` 数据） | — |
| g3-24-history | 播放历史屏 | — |
| g3-25-archives-tab | 服务端歌单 tab（本实例空表 → 空态） | — |
| g3-26-home-final | 返回 home | tab 切换 |
| g3-30-search-open | 搜索屏 | — |
| g3-31-search-results | `cloudsearch` 真实单曲结果（陶喆：普通朋友/爱我还是他/Melody…） | 单曲/歌单双 tab |
| g3-32-after-play-tap | 点播「普通朋友」后（行 click=就地播不换页） | §13.4 同契约 |
| g3-33-home-miniplayer | **MiniPlayer 出槽**：歌名+暂停+下一首 | queueState.current!=null → 槽可见 |
| g3-34-player | 全屏播放页：进度 0:10/4:15 实走时（AVPlayer 真在播）、队列/歌词/下载/更多/HQ/倍速/乱序/上下首/循环 | IosQueuePlayer 链通 |
| g3-35-queue | 播放队列屏：正在播放行+后续曲目 | — |

## 四、真实流量证据（`log show` CFNetwork/nsurl 通道）

- `POST /auth/login` ×3（三次测试轮次各一）、`GET /ping` ×N（onboarding 探活 + ServerReachability 看门狗）、`GET /sync/pull`、`GET /qq/status`、`GET /cloudsearch?keywords=…`、`GET /search_hot` —— 均 200。
- `/ping` 根级豁免验证：请求 `url: http://…/ping` 不带 base-path，剥离路径前缀正确。
- 无 ATS 阻断日志；`NSAllowsLocalNetworking` 生效。
- 播放器进度真实推进（player 屏 0:10/4:15 动态），说明 `IosQueuePlayer` 流 URL 解析 + AVPlayer 通路成立（非仅 UI 假态）。

## 五、与 Android 契约对照（§13.1/§13.4）

| 契约点 | iOS 实测 |
|---|---|
| serverUrl 空→onboarding | ✅ g3-10 |
| 已配置→authStatus 探针→login/setup/home 三态 | ✅ g3-01（login）/ g3-20（home，含已认证会话持久） |
| onboarding ping→保存→authStatus→导航 | ✅ g3-10→14（修复 F2 后） |
| 探针失败保守进 home | ✅（`defaults delete` 制造 DS/KV 不一致态时实测落 home） |
| 登录成功→home 清栈 | ✅ g3-14 |
| home 双 tab + 快捷入口 + MiniPlayer 槽 | ✅ g3-14/20/33 |
| 搜索 suggest/hot/结果点播 | ✅ g3-23/30/31/32 |
| MiniPlayer→player→queue | ✅ g3-33/34/35 |
| settings 全集 + 退出登录/换服入口 | ✅ g3-21 |
| 401→sessionManager LOGGED_OUT→踢回 login | 未实测（本实例无 401 场景） |
| 离线横幅（ServerReachability 不可达） | 未实测（断网场景未演） |

## 六、已知缺口 / 真机待办

1. **真机签名与部署**：Debug 构建仅模拟器；真机需 development team + provisioning。
2. **深链/通知接线**：`PendingNavigation.dispatchTarget` Kotlin 侧就绪，Swift 壳 `UNUserNotificationCenterDelegate`/`open url` 未挂（MainViewController.kt 已记档）。
3. **iOS UITest a11y 细节**：密码框 `PasswordVisualTransformation` 落 `textViews` 而非 `secureTextFields`；按钮 label 为「contentDescription, 内部文本」双拼——测试已按实测适配（前缀匹配 + 序位索引）。
4. **K/N `is` 塌缩**：`PingResult.Fail`（嵌套 sealed interface）`is` 判在 K/N 误判为根接口检查——已用 `===`/`is`+else 规避并留注；上游疑似编译器缺陷，值得最小复现上报 JetBrains。
5. **DS/KV 双源不一致**：`defaults delete` 只清 NSUserDefaults，DataStore `settings.preferences_pb` 残留——`serverUrl` 读口 DS 优先导致测试侧"伪未配置"假象；非产品缺陷但写测试/排障脚本注意。
6. **未覆盖屏**：playlist 详情/歌词页/历史详情（服务端实例歌单空、歌词需真实曲目）；401 踢出、离线横幅、下载真实落盘未演。

## 七、复现命令

```bash
cd /Users/meow/.wt/p3g3
export PATH=/opt/homebrew/bin:$PATH JAVA_HOME=/opt/homebrew/opt/openjdk@17 \
  DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
./gradlew :app:linkDebugFrameworkIosSimulatorArm64 --console=plain -q
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug \
  -destination 'id=562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211' \
  -resultBundlePath /tmp/g3.xcresult test
xcrun xcresulttool export attachments --path /tmp/g3.xcresult --output-path out/
```
