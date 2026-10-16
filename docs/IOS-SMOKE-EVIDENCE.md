# IOS-SMOKE 实跑取证报告（远端合并 14 提交 · iOS 深度功能烟测）

**目标**：在 iPhone 17 模拟器上对远端合并（`e245131` 起 14 提交）新增功能面做 iOS 实跑
烟测——自适应布局、出处徽标、nc_ 导入、歌词链、方向感知 seek、下拉刷新/删除确认、
最近播放入口、img-proxy 封面、转场 chrome 门、歌词运输钮，以及主线回归（冷启链/点播/
下载/离线/屏遍历）。

**环境**：

- 模拟器：iPhone 17（UDID `562FDC9E-CEEA-4F4F-BE8E-AC7DC54AD211`，iOS 26.3，arm64，booted）
- 应用包：`io.github.aimkiray.meowsync.ios`（注意：任务简报中的 `io.github.aimkiray.meowsync.iosapp` 有误）
- 构建：`./gradlew :app:linkDebugFrameworkIosSimulatorArm64` →
  `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug
  -destination 'platform=iOS Simulator,id=562FDC9E-…' -only-testing:iosAppUITests/iosAppS5Tests/… test`
- 服务端：`/Users/meow/Code/meowsync` `node server.js`，
  `DATA_DIR=/tmp/meowsync-g3-data API_PORT=32105`，LAN `http://192.168.31.95:32105`，
  账号 `spike`
  - **数据面备忘**：任务指定的 `/tmp/meowsync-g5-data` 与实测在跑进程不一致——活动
    listener 为 g3 库（`lsof` 实证 `DATA_DIR=/tmp/meowsync-g3-data`）。g5 库存在但未被
    挂载；本报告全部服务端断言（歌单/落单）针对 g3 库。
- 取证：`xcodebuild test` + XCTAttachment 截图（`xcresulttool export attachments`）；
  `simctl spawn … log show` 捞 `iosApp`/`iosAppUITests-Runner` 统一日志（NSLog 前缀
  `S5TREE`）；`simctl get_app_container` + `sqlite3` 直读容器库（`Library/Application
  Support/meowsync.db`）与 `Documents/downloads/`。
- 测试源码：`iosApp/iosAppUITests/iosAppUITests.swift` 新类 `iosAppS5Tests`
  （testS5_01…testS5_08）。**注意选择器**：`-only-testing:` 的类段必须写
  `iosAppS5Tests`——写 `iosAppUITests` 会静默 0 用例跑空（两轮空跑已踩过）。
- **增量构建坑**：Xcode 工程不跟踪 Gradle 侧 Kotlin framework 二进制为链接输入——
  只改 iosMain 再跑 `xcodebuild test` 不会重链 app，得删
  `DerivedData/Build/Products/Debug-iphonesimulator/iosApp.app` 或手动
  `simctl install` 新产物（本轮两轮「修了没生效」即此坑）。

## 〇、本轮改动

| 文件 | 性质 | 改动 |
|---|---|---|
| `app/src/iosMain/…/network/ServerCredentialHeaders.kt` | **产品缺陷修复** | 凭据门控段表补 `path.endsWith("/img-proxy")`——见「三」 |
| `iosApp/iosAppUITests/iosAppUITests.swift` | 测试基建 | +`iosAppS5Tests` 8 例（见下）；`testS5_05RecentToPlayer` 用例首轮误中「切换为网格视图」钮，已修正为「最近播放」头下方卡区（y∈[header.maxY, +240)，宽<240，label 含 `, `）且进页判定只认 player 专有钮「播放队列」/「歌词」（MiniPlayer 的「播放/暂停」会假阳） |
| `docs/spikes/assets/s5/*.png` | 证据 | 50 张 s5-NN-* 截图（xcresult attachments 导出重命名） |

## 一、场景纪年（2026-10-13 21:54–22:20，+0800）

| 时刻 | 事件 | 结果 |
|---|---|---|
| 21:56:34 | 下载 `如愿`（1888381008）音频完→cover.part GET | **HTTP 401**（缺陷逮获） |
| 22:03:30 | 首修 `contains("/img-proxy/")` 后重跑 | 仍 401——**路径即 `/img-proxy` 尾段，无下级子段，`contains("/img-proxy/")` 恒假**；另查出该轮测试产物未重链（增量坑） |
| 22:13:17 | `endsWith` 版修复 + 临时 `credKeys` 插桩重跑 | `img-proxy credKeys=Cookie` → `完成 cover.part bytes=127713`——修复闭环 |
| 22:13:39 | `testS5_06DownloadRegression` 单独复跑 | PASS（诊断行随后摘除） |
| 22:14:59–22:20:43 | 正式套件 7 例连跑（S5_01→_06+_08，去诊断新二进制） | **7/7 PASS，335.7s**；22:19:26 cover.part `完成 bytes=127713`（无插桩二进制再证） |
| 22:21:2x | 宿主 `kill` 服务端（PID 36714，`*:32105`）→ testS5_07 | banner=1 / 已下载曲离线播放=1 / MiniPlayer 在场=1 → PASS |
| 22:23 | 服务端 g3 按原 env 重启 | `/ping` 200 |

## 二、逐项判定表

| # | 项 | 判定 | 关键证据 |
|---|---|---|---|
| A1 | 自适应布局（Compact 底 tab「本地歌单/云端歌单」+ 贴屏底） | **PASS** | `S5TREE tab lib=1 y=793 \| arc=1 y=793`（屏高 874pt，tab 贴底）；s5-06-home |
| A2 | 出处徽标（ArchivesTab 行徽标） | **PASS(部分降级)** | `provenance-tags=7`：「网易云导入」×N、「上传资产」、「云端歌单」三类实跑命中；**Mirror 类服务端无镜像歌单数据，未跑**（s5-10/11） |
| A3 | nc_ 导入流（详情 ⋮→导入→服务端落单→回进详情） | **PASS** | 搜索「周杰伦」→歌单段→`nc row tap 周杰伦-Jay 『网易云精选』`→`import-item=1`；服务端库新增 `6792103822 / 周杰伦-Jay / 143首 / source=netease`；archives 行出现「周杰伦-Jay 『网易云精选』, 网易云导入, 143 首 · Buradarrr」（s5-21→26, s5-84）。snackbar 文本 `import-snackbar=0` 未捕获（时序），落单证据在服务端 DB |
| A4 | UGC 歌词匹配面 | **DEGRADED（面缺失记录）** | iOS/commonMain Lyrics 面**无「手动匹配」入口**，`matchState`/`retryMatch` 不在 UI 面（实为 LyricsViewModel 自动 `rematchUnbound` 链）；实测面=歌词自动加载+显示模式+偏移校准全通（网易曲 `普通朋友` 双语滚动词渲染，s5-41）；yt_/bv_ UGC 源服务端无曲可跑，bd03587 链未验 |
| A5 | 方向感知 seek（松手不回跳） | **PASS** | `pos0=0:18` → 前拖到 ~70% `pos=2:56`，+2s `2:58`（自然前进，无回冲）；再后拖到 ~15% `pos=0:38`，+2s `0:40`（钉落点，旧 bug 会弹回 2:5x）（s5-37→40） |
| A6 | 下拉刷新 + 删除确认双文案 | **PASS(部分降级)** | PullToRefreshBox 下拉手势执行+截图链（s5-12/13）；删除确认文案命中 **「云端歌单及服务器上对应的已下载文件」**（`delete-dialog mirror=0 cloud=1`，archives 行与 srv_ 详情两处同验）；**「镜像及其已下载文件」分支无镜像数据未跑** |
| A7 | 最近播放 → 播放页 | **PASS** | `recent-header=1`；卡「讨厌红楼梦, 陶喆」点击 → `recent-to-player=1`（player 专有钮判定，s5-50/51） |
| A8 | img-proxy 封面（代取+凭据） | **PASS（修复后）** | 浏览面 CFNetwork 连接日志大量 `url:…/img-proxy`（21:54–21:56+，Coil 取图链）；下载侧车 `GET cover.part url=…/img-proxy?url=p*.music.126.net…` 修复后 200、`cover.part bytes=127713` 落盘 `.cover`（三、） |
| A9 | 转场 chrome 门（展开期 tab 不闪） | **PASS** | MiniPlayer tap 展开连拍 3 帧（s5-33/34/35）+ 转场期 12 次轮询 `tabbar-during-expand=0` |
| A10 | 歌词页底栏运输钮 | **PASS** | `lyrics-transport prev=1 play=1 next=1`（上一首/暂停/下一首 y=792 圆钮行）；`下一首` tap 后播放器切曲（s5-42/43） |
| B1 | 冷启链（onboarding→登录→home） | **PASS** | `onboarding=1`→服务器地址输入→「连接并保存」→登录→home；期间系统「NotificationShortLookView」横幅中断被 XCTest 监视器自动消化（s5-01→06） |
| B2 | 点播链（搜索→播放→MiniPlayer→进度前进） | **PASS(降级)** | `song row=普通朋友, VIP, 4:15` tap→`miniplayer-row y=748`→player 时间文本 `0:47 / 4:15` 实播；**锁屏/Now Playing 模拟器不可验** |
| B3 | 下载链（入队→进度→COMPLETED→库盘对账） | **PASS（修复后）** | `enqueued=1`→`dl[]=如愿, 王菲 · 48.1 MB / 48.1 MB`；DB `1888381008 COMPLETED error=NULL coverPath/lyricsPath 落位`；盘 `.mp3 50,488,096B + .cover 127,713B + .lrc 2,965B`；无 `.part` 残留（s5-60→63） |
| B4 | 离线（banner→已下载可播） | **PASS** | 宿主 kill 服务端后 `offline-banner=1`「网络已断开——展示本地缓存内容」；下载屏已下载行→播放 `offline-play-tapped=1`→`offline-miniplayer=1`（s5-70→72） |
| B5 | 屏遍历（设置/历史/下载/搜索/歌单详情） | **PASS** | 全屏可达无崩；srv_ 详情+删除确认（s5-80→86） |

## 三、逮获并修复的真缺陷：iOS 封面侧车 img-proxy 无凭据（HTTP 401）

**症状**：`testS5_06` 首跑——音频 48.1MB `COMPLETED`、`.lrc` 落盘，但行注记
`cover:HTTP 401: unauthorized`，无 `.cover` 文件（UI/DB 双重留痕）。

**根因（两段）**：
`IosUrlSessionDownloadTransport.buildRequest` 经共享 `serverCredentialHeaders` 手工注入
`Cookie: ms_session`/`x-download-token`，但门控段表只有 `/downloads/`、
`/audio-proxy/`、`*/stream`、`needsToken`——`/img-proxy` 缺席，裸访服务端 401。
**首修仍错**：写成 `path.contains("/img-proxy/")`——`proxiedCoverUrl` 产出
`{base}/img-proxy?url=…`，encodedPath 恰为 `/img-proxy` 尾段、无下级子段，
`contains("/img-proxy/")` 恒假 → 401 依旧。再辅以「Xcode 增量不重链」干扰项
（Gradle 新 framework 未进包，见上）拖长了定位。

**修复**（最小一行）：

```kotlin
// ServerCredentialHeaders.kt:39
val gated = path.contains("/downloads/") ||
    path.contains("/audio-proxy/") ||
    path.endsWith("/img-proxy") ||      // ← 新增（尾段判，与 endsWith("/stream") 同式）
    path.endsWith("/stream") ||
```

**对拍证据（统一日志 DLTransport 行）**：

- 21:56:34 / 22:03:30（修复前）：`GET … cover.part url=…img-proxy…` → `HTTP 401`
- 22:13:17（修复+临时插桩）：`img-proxy credKeys=Cookie` → `完成 cover.part bytes=127713`
- 22:19:26（摘除插桩的正式套件轮）：`GET … cover.part` → `完成 bytes=127713`；
  DB `coverPath=downloads/1888381008-…mp3.cover`，盘存 127,713B

**安全口径复核**：门控仍先过 host==本服务端闸——`endsWith("/img-proxy")` 只在
同源受护段生效，外部 provider 直链不注入凭据（`url.host != base.host → emptyMap()`
先决未动）。

## 四、遗留/降级项

1. **A4 手动匹配面**：`matchState`/`retryMatch` API 与 repo 机制在 commonMain 俱在
   且自动运行（`MeowSyncApi.matchState`/`retryMatch`、`LyricsRepository.rematchUnbound`
   经 `LyricsViewModel` 后台链触发）；缺的只是手动匹配 UI 触发口——iOS/Android 双端
   对 web 的产品缺口。若产品侧规划对齐，需另立条目。UGC（yt_/bv_/qq_）源歌词链服务端
   无数据可跑。
2. **Mirror 出处类**：服务端 playlists 无镜像源行（现有 `local_uploads`/`netease`），
   「镜像及其已下载文件」删除文案分支与镜像徽标未跑——非缺陷，数据限制。
3. **B2 锁屏/Now Playing**：模拟器不暴露控制中心和锁屏面板，MPNowPlayingInfoCenter
   无法 XCTest 断言——未验项。
4. **A8 浏览面图片 200 确认**：CFNetwork 连接日志只记 start/cancel（成功响应后正常
   断开），无状态码面；下载侧车 127,713B 落盘已是 img-proxy 端到端 200 的硬证据，
   浏览面封面渲染以截图（s5-10/21/23 等含封面位）辅证。
5. **服务端数据面**：实测进程挂载 `/tmp/meowsync-g3-data`（非任务简报的 g5）；g3 库
   含 1267 曲网易歌单与新落单的 nc_ 导入歌单，覆盖面足够，但证据指向 g3 库。

## 五、截图索引（`docs/spikes/assets/s5/`）

- 冷启链：`s5-01-boot` … `s5-06-home`
- 出处徽标/刷新/删除：`s5-10-archives` `s5-11-provenance-tags` `s5-12/13-pull` `s5-14/15-dialog`
- nc_ 导入：`s5-20`…`s5-26`（详情/菜单/落单后 archives）
- 点播/seek/歌词：`s5-30`…`s5-44`（展开三连拍、seek 前后对拍、歌词运输行）
- 最近播放：`s5-50`/`s5-51`
- 下载回归：`s5-60`…`s5-63`
- 离线：`s5-70`…`s5-72`
- 屏遍历：`s5-80`…`s5-86`
