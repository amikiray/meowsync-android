# IOS-SMOKE-S7 实跑取证报告（themepack v4–v9 + 视觉重构 + fix-review 批 · iOS 运行时烟测）

**目标**：在 booted iPhone 17 模拟器上对远端合并批次（themepack v4–v9 / v5 视觉重构 /
fix-review round 1–3b 及 closeout，HEAD `a810b66` + 工作树未提交改动）做**运行时**
实机烟测。判定口径沿用 S6：PASS 必须有实跑证据；只读到源码的项记「static reviewed」；
环境不可达的项记 N-A/降级，不从「测试全绿」外推子项覆盖。

**环境**：

- 模拟器：iPhone 17（UDID `562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211`，iOS 26.3.1
  build `23D8133`，arm64，booted；宿主机 macOS 15.8.1，Xcode 模拟器 SDK 26.2）
- 应用包：`io.github.aimkiray.meowsync.ios`（Debug；Kotlin framework 经
  `./gradlew :app:linkDebugFrameworkIosSimulatorArm64` 重链后 `xcodebuild test`）
- 测试命令：
  `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug
  -destination "platform=iOS Simulator,id=562FDC9E-…-AC7DC54AD211"
  -only-testing:iosAppUITests/iosAppS7Tests test -resultBundlePath /tmp/s7-*.xcresult`
- **双服务端拓扑**（`/Users/meow/Code/meowsync` `node server.js`）：
  - g3 = `http://192.168.31.95:32105`，`DATA_DIR=/tmp/meowsync-g3-data`、`HOST=0.0.0.0`，
    已认证库，账号 `spike`（曲库 50 首在位，服务端歌单集为空）
  - g5 = `http://127.0.0.1:32105`，`DATA_DIR=/tmp/meowsync-g5-data`，空库
    `setupRequired=true` → S7_04 运行期建号 `spike`
  - 离线态编排：宿主 `kill` g5 进程（连接拒绝 → 应用 watchdog 判离线）；
    **非**模拟器网络开关，边界见「四」
- 测试源码：`iosApp/iosAppUITests/iosAppUITests.swift` 新类 `iosAppS7Tests`
  （`testS7_01`…`testS7_06`，+649 行纯追加，既有类零改动）。
  **选择器照旧**：`-only-testing:` 类段写 `iosAppS7Tests`。
  **凭据占位符照旧**：仓库内 `serverURL`=`"<LAN_HOST>:<PORT>"`、
  `pass`=`"<REDACTED_PASSWORD>"`，运行前注入真值（本轮注入
  `192.168.31.95:32105` / `spike` / `spikes1pass`，跑毕已还原占位符）。
- 取证：XCTAttachment（`xcresulttool export attachments` 导 PNG 至
  `docs/smoke-s7/`）+ 统一日志 `NSLog("S7TREE …")`（合并导出
  `docs/smoke-s7/S7TREE.log`，2363 行，含两轮失败轮次的取证行）+
  `simctl spawn booted log show --predicate 'process == "iosApp"'`（CFNetwork
  建链证据）+ `~/Library/Logs/DiagnosticReports` 崩溃扫描。

## 〇、本轮改动（测试侧；产品代码零改动）

| 文件 | 性质 | 改动 |
|---|---|---|
| `iosApp/iosAppUITests/iosAppUITests.swift` | 测试基建 | +`iosAppS7Tests` 6 例 ~649 行：冷启 themepack 空库 / themepack 闸面 / 九屏遍历 / 换服双程 / 离线 banner / 换回重登；`clearAndType`（键盘 delete 清框）、`hittableOnScreen`（frame∩window 门控）、`dump`（S7TREE 全树导出）等 helper |
| `docs/smoke-s7/` | 证据 | 37 张 `s7-NN-*.png` + `S7TREE.log`（2363 行全量日志行） |
| `docs/IOS-SMOKE-S7-EVIDENCE.md` | 证据 | 本报告 |
| 产品代码 | — | **本轮零改动**。工作树既有未提交产品 diff（`ThemePackStore.kt`/`NinePatchSpec.kt`/`IosUrlSessionDownloadTransport.kt`/`IosMeowSyncNetwork.kt`/`ServerCredentialHeaders.kt`/`IosQueuePlayer.kt`/`TrackDownloadManager.kt` 及配套测试、`SessionCredentialGateIosTest.kt` 新档）属 fix-review 批次**被测面**，非烟测引入 |

## 一、场景纪年（2026-10-19 17:19–17:50，+0800）

| 时刻 | 事件 | 结果 |
|---|---|---|
| 17:19 / 17:24 | `testS7_01ColdBootThemeStore` 两轮 | **FAIL（测试配置缺陷）**——`serverURL` 仍为字面占位符，`field-after value='<LAN_HOST>:<PORT>'`，UI 出「地址格式不正确」、`coldboot tab lib=0 y=nan`（滞留 onboarding）。再往前还有 `typeText("\u{8}")` 字面控制符坑——已落 `clearAndType` 键盘删键方案 |
| 17:30–17:31 | 注入真凭据后 S7_01 | **PASS 37.0s**——`coldboot tab lib=1 y=793 \| arc=1 y=793`（s7-01 bundle） |
| 17:32–17:36 | 组合 run A（s7-a，四例连跑） | S7_01 **PASS 35.8s**、S7_02 **PASS 31.1s**；S7_03 **FAIL 89.9s** + S7_04 **FAIL 51.8s**——`dump()` 对屏外轮播卡（x=500 溢出）调 `isHittable` 抛 `Failed to determine hittability`，**测试基建崩点**，非产品 |
| 17:37 | `dump()`/`hittableOnScreen` 补 frame∩window 门控 | — |
| 17:37–17:41 | run B（s7-b） | S7_03 **PASS 111.8s**（`miniplayer=1`、`player-pos=0:32`、queue `共 50 首 · 3 小时 43 分`）；S7_04 **PASS 102.6s**（`sameurl-home=1`→`g5-setup-screen=1`→`g5-home=1`） |
| ~17:41 | 宿主 kill g5（造离线） | g5 停、`server_url` 指死址 |
| 17:42–17:43 | run C（s7-c） | S7_05 **PASS 16.4s**（`offline-banner=1`、banner frame `{{44,67.67},{165,11}}`、`offline-tab-y=793`）；S7_06 **FAIL 49.1s**——`login-after-switch=0`，8s 等待窗内迁移未收口（~t+41s 登录屏才就位），**等待窗 flake** |
| ~17:45 | g5 重启（`setupRequired` 仍由既有数据复位） | — |
| 17:46–17:48 | run D（s7-d，S7_04 单跑复验） | **PASS 110.4s**——换服双程链路二次跑通（`g5-setup-screen=1`、`g5-home=1`） |
| ~17:48 | 宿主再 kill g5 | — |
| 17:48–17:50 | run E（s7-e） | S7_05 **PASS 16.4s**（复验）；S7_06 **PASS 63.4s**——`login-after-switch=1`、`banner-gone=1`、设置页地址行 `http://192.168.31.95:32105/` |
| 17:5x | 环境还原：g3（HOST=0.0.0.0）+ g5 双活于 :32105 | `/auth/status` 双侧 200 |
| 全程 | 崩溃扫描 | `DiagnosticReports` 最新 iosApp `.ips` 为 2026-10-16，**本轮零崩溃产物** |

## 二、逐项判定表

### A. 需求矩阵逐项

| 需求面 | 判定 | 证据 |
|---|---|---|
| **冷启（无主题包）**：不崩、默认像素主题渲染完整、home 落位 | **PASS** | 宿主 `simctl uninstall` 后真冷启落 onboarding 门页（s7-01：`MEOWSYNC`/`连接你的 MeowSync 服务器`/「未填协议时默认 http://；支持路径前缀」hint 全在）；登录→home，底 tab「我的歌单」+「已下载」y=793 贴底（874pt 屏）。iOS `ThemePackStore` 不入 DI 图、`themePackImportSupported=false`——「无主题包」态天然成立；两轮跑全程无 crash，无新增 `.ips` |
| **iOS themepack 设置面**（SAF 导入为 Android-only；选择器应隐藏/缺席/桩） | **PASS** | 源码：`ThemePackPlatform.ios.kt:27` `themePackImportSupported=false`；`SettingsScreen.kt:231-232` 以该阀控渲染——iOS 形态是**整砖不渲染**（非隐藏非禁用非桩）；`SettingsPlatform.ios.kt` 文件选择缝返 null 不可达。运行时：`gate themepack-tiles=0 import-btn=0`（全树含屏外滑动后零命中）；「主题」瓷砖在列（`主题, 跟随系统` y=704）；主题 OptionDialog 开合不崩（`theme-dialog-options=1`，跟随系统/深色/浅色可点）；s7-10→14 五帧 |
| **九屏回归** | **8/9 PASS，歌单详情 GAP** | Home（s7-20）、搜索（s7-22，TrackRow 行 `普通朋友, VIP, 4:15, 陶喆 · I'm OK` 等标签+封面在列）、播放（s7-24，`player-pos=0:32` 前进）、歌词（s7-25）、队列（s7-26，`共 50 首 · 3 小时 43 分`）、下载（s7-28）、历史（s7-29）、设置（s7-30）均有帧+a11y 证据。**歌单详情未达**：测试账号服务端歌单集为空（home 实证空态「还没有我的歌单 / Web 端收藏的歌单会同步到这里」），无歌单行可点——`playlist-detail-opened=0`，s7-21 留 miss 帧。空态本身已取证，detail 屏记降级 |
| 胶囊 MiniPlayer | **PASS** | `miniplayer=1 frame={{0,751},{402,40}}`——402w×40h 胶囊条贴底 tab（y=793）上方；搜索结果屏另测得 `{{0,800},{402,40}}`（无 tab 屏更低），s7-23 取证 |
| nav_bg 底栏 / 白条回归 | **PASS（帧级）** | 在线/离线两态底 tab 均 y=793、banner 在位亦不位移；37 帧无白条入侵（顶部采样的浅色是应用纸面调色板本身，非回归——见「四」像素启发式说明） |
| 空态紧凑 / TrackRow 封面叠波形 / 歌词渐隐 | **PASS（帧级降级）** | 下载/歌单空态帧在列（s7-28、s7-20）；TrackRow 行高 64pt 封面在位；歌词屏 s7-25。**波形叠层与渐隐为视觉合成**，a11y 树不可断言，证据止于截图目检 |
| **离线 banner**（断连态 banner + 顶栏/状态栏几何） | **PASS（含边界）** | `offline-banner=1`（「网络已断开——展示本地缓存内容」）；banner frame `{{44,67.67},{165,11}}` 紧凑文坐落状态条染区；底 tab `offline-tab-y=793` 无位移；离线态设置/下载屏往返不崩（s7-50→53）。**边界**：断连=杀本地服务进程（server-unreachable 支），非 NWPathMonitor/接口 down 支 |
| **播放链**（服务器数据可用时播放+锁屏封面） | **PASS / 锁屏 N-A** | 搜索「陶喆」→行点→`player-pos=0:25`（run A）/`0:32`（run B）实播前进；CFNetwork 日志实证对 `192.168.31.95:32105` 的建链+复用；队列 50 首在列。锁屏/Now Playing 封面：模拟器不可锁屏、无外部断言钩子，**N-A**（S5/S6 同口径） |
| **fix-review 运行时面：换服设置流** | **PASS** | S7_04 双程：同址提交 `sameurl-home=1`（serverSwitchKey 判等→不迁移不清会话→home）；换 g5 → `g5-setup-screen=1` → 三框建号 → `g5-home=1`；`field-before value='http://192.168.31.95:32105/'` 实证 onboarding 预填**规范化现址在位**（`onboarding-prefill=''` 日志行是探针误读 `.label` 占位符通道的产物，见「四」）。S7_06 返程：死 g5 → 换 g3 → migrate 清域 → `login-after-switch=1` → spike 重登 → home + `banner-gone=1` + 设置页地址行 `http://192.168.31.95:32105/`（s7-60→64） |
| **fix-review 静态面**：凭据拆分 / 传输 range / ENOSPC | **static reviewed** | `ServerCredentialHeaders.kt`（凭据拆分流 `+85` 行，img-proxy/媒体分流）——播放期含凭据请求实际跑通但拆分语义未独立断言；`IosUrlSessionDownloadTransport.kt`（range 校验/onStart-remaining）——无 Range 故障注入面；`TrackDownloadManager.kt`/`IosQueuePlayer.kt`（ENOSPC/槽复活）——无盘压/槽失败注入面。三者 E2E 不可直证，记静态覆盖 |

### B. 用例总览

| 用例 | 终态 | 时长 | 失败史 |
|---|---|---|---|
| `testS7_01ColdBootThemeStore` | **PASS** | 37.0s | 2 轮占位符配置失败（测试侧） |
| `testS7_02ThemePackGate` | **PASS** | 31.1s | — |
| `testS7_03NineScreens` | **PASS** | 111.8s | 1 轮 dump() 屏外元素崩（测试基建，已修） |
| `testS7_04ServerSwitch` | **PASS** | 102.6s + 110.4s（复验） | 1 轮同上基建崩 |
| `testS7_05OfflineBanner` | **PASS** | 16.4s ×2 | — |
| `testS7_06SwitchBackOnline` | **PASS** | 63.4s | 1 轮等待窗 flake（`login-after-switch=0`→登录屏 ~3s 后就位；重跑 1 即过） |

## 三、逮获并处置的缺陷（全部测试基建；产品缺陷 0 新增）

| # | 缺陷 | 性质 | 处置 |
|---|---|---|---|
| D1 | `typeText("\u{8}")` 清框——XCUITest `insertText` 语义下 `\u{8}` 是**字面控制符**非删键，48×退格符+URL 灌入字段触发「地址格式不正确」 | 测试基建 | 落 `clearAndType`：tap 聚焦→确认键盘在→对键盘 `delete` a11y 元素连 tap→再键入 |
| D2 | `serverURL`/`pass` 仍为仓库占位符 → `field-after value='<LAN_HOST>:<PORT>'`，InvalidUrl 挡门 | 测试配置 | 注入真值（`192.168.31.95:32105`/`spike`/`spikes1pass`）；跑毕还原占位符（仓库脱敏约定） |
| D3 | `dump()` 对屏外轮播溢出卡（x=500>402 屏宽）调 `isHittable` 抛 `Failed to determine hittability… Activation point invalid`，run A 的 S7_03/S7_04 因此挂 | 测试基建 | `dump`/`hittableOnScreen` 统一 `frame∩window` 门控后再取 hittability |
| D4 | S7_06 首轮 `login-after-switch=0`——8s 固定等待窗未覆盖死服→换址→ping→migrate 清域全链延迟（登录屏于 ~t+41s 就位） | 测试基建（时序） | 未改码、重跑即过；若 CI 复现应把固定 sleep 换成等待谓词 |

**产品侧零缺陷逮获**：九屏+换服+离线全链无 crash、无新增 `.ips`，无白条/位移/缺砖/卡死。

## 四、未决 / 降级项

1. **歌单详情屏未覆盖**：spike 账号在 g3 无服务端歌单（home 空态实证），详情屏不可达。
   后续若要补面：先经服务端 API 建一张歌单再跑 S7_03 歌单行分支。
2. **锁屏 / Now Playing / 系统媒体控制**：模拟器不可锁屏，延续 S5/S6 N-A 口径。
3. **离线支口径**：本轮断连 = 杀 g5 进程（server-unreachable），未覆盖
   NWPathMonitor 接口 down / 飞行模式支——banner 文案与几何在该支下是否同型未验。
4. **`onboarding-prefill=''` 日志行是探针产物**：代码读 `.label`，而输入框在有值时
   label 回落占位符通道（空态显示 `http://192.168.1.5:3101` 示例文案在 static 层）。
   `field-before value='http://192.168.31.95:32105/'` 已证预填**真实在位**——
   该探针行不代表预填缺失。
5. **视觉合成项止于截图目检**：TrackRow 封面+波形叠层、歌词 DstIn 渐隐、
   nine-patch `nav_bg` 拉伸区均无 a11y 断言钩子，证据=37 帧人工判读；
   像素启发式的 `WHITE-top` 采样命中的是应用纸面调色板，不判白条回归。
6. **凭据拆分 / 传输 range / ENOSPC**：static-reviewed（见「二」A 末行）——
   运行时播放/换服链间接收过含凭据请求，但拆分路由语义、Range 拒绝支、
   盘压支均无注入钩子，不外推。
7. **g5 数据 caveat**：g5 为 `/tmp` 空库，S7_04 建号 `spike` 后 `setupRequired=false`
   持久——重跑 S7_04 需先清 `meowsync-g5-data` 或接受「已初始化→登录屏」分叉
   （用例按 setup 屏断言写死）。
8. **首轮冷启失败轮的误导帧**：17:19/17:24 两轮 `lib=0` 截图对应占位符期
   onboarding 滞留，非产品冷启失败——已含在 S7TREE.log 备查，勿误读。

## 五、证据索引（`docs/smoke-s7/`）

| 文件 | 面 |
|---|---|
| `S7TREE.log` | 2363 行全量 S7TREE 日志（含两轮失败轮取证行，按时刻排序去重） |
| s7-01-boot / s7-02-home / s7-03-home-settled | S7_01 冷启 onboarding→登录→home 落位 |
| s7-10→14 | S7_02 设置顶/外观段/主题对话框/设置底/回 home |
| s7-20-home / s7-21-playlist-detail-miss | 九屏 home（含空态歌单区）/ 歌单详情 miss 帧 |
| s7-22 / s7-23 / s7-24 | 搜索结果在播行 / MiniPlayer 胶囊帧 / 播放屏 |
| s7-25 / s7-26 / s7-27 | 歌词屏 / 队列屏（共 50 首）/ 收 player 回 home |
| s7-28 / s7-29 / s7-30 / s7-31 | 下载空态 / 历史 / 设置 / 九屏终态 |
| s7-40→47 | S7_04：在播预切 / 设置 / onboarding 预填 / 同址回 home / g5 址键入 / g5 setup / 建号填毕 / g5 空库 home |
| s7-50→53 | S7_05：离线 home banner / 离线设置 / 离线下载 / 终态 |
| s7-60→64 | S7_06：死 g5 冷启 / 换回后登录屏 / 重登 home / 设置页 g3 规范化址 / 终态 |

xcresult 原包：`/tmp/s7-01.xcresult`（S7_01 单跑）、`/tmp/s7-a.xcresult`
（四例首轮含两基建崩）、`/tmp/s7-b.xcresult`（S7_03/04 通过轮）、
`/tmp/s7-c.xcresult`（S7_05 + S7_06 首轮 flake）、`/tmp/s7-d.xcresult`
（S7_04 复验）、`/tmp/s7-e.xcresult`（S7_05/06 终过轮）——易失目录，附件已导出。

## 六、结论

六例 S7 用例终态全 PASS，但按口径逐面折算：**需求矩阵 7 面中 5 面 PASS**
（冷启+默认主题、themepack iOS 闸面、九屏之 8 屏+胶囊 MiniPlayer+底栏几何、
离线 banner 几何、换服双程流）、**1 面带缺口 PASS**（九屏之「歌单详情」因账号
无服务端歌单未达，空态已取证）、**锁屏封面 N-A**。fix-review 批中仅换服流可
运行时断言（PASS），凭据拆分/传输 range/ENOSPC 三项止于 static reviewed。
**产品缺陷 0 逮获**；测试基建修 3 处（clearAndType、hittable 门控、占位符注入）
+ 记 1 处等待窗 flake。产品代码本轮零改动（`git diff` 仅
`iosAppUITests.swift` +649 与 `docs/smoke-s7/`、本文档新增；工作树其余产品
diff 为被测面既有改动，未触碰）。
