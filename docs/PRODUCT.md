# MeowSync Android — Product Context

> 配套文档：`DESIGN.md`（像素复古设计系统规格）、`REDESIGN-SPEC.md`（实施计划）。
> 本文件只提供产品与约束背景，不重复设计细节。

## 产品是什么

MeowSync Android 是**自托管 MeowSync 音乐服务的 Android 客户端**：手机连上自己部署的
MeowSync 服务端（默认端口 3101），即可播放网易/B站/YouTube/QQ/本地文件五类来源的曲目，
并把 Web 端收藏的歌单同步到手机收听，支持整单/单曲离线下载。

- **服务端契约**：`docs/SPEC.md`（Spec A，唯一权威）；客户端通过 Retrofit 调 `/{apiName}`
  动态网易代理、`/playlists`、`/sync`、`song_url`、`/audio-proxy` 等端点。
- **本地技术栈**：Kotlin + Jetpack Compose (Material3) + Hilt + Room + ExoPlayer (media3)
  + Coil3。Compose BOM `2025.09.00`，minSdk 26，targetSdk 35。单 module `:app`。
- **播放核心**：`QueueManager`（Finamp 队列语义移植：previous / current / NextUp / queue
  四区段）、`StreamUrlResolver`（离线优先 + provider 分支 + 降档回退）、`LrcParser`
  （与 Web 端逐语义对齐的逐行歌词）。

## 受众

- 中文优先用户（UI 文案全部简体中文，CJK 文本是主战场，不是边缘情况）。
- 已有/愿意自建服务器的音乐玩家——Web 端歌单是源，App 是随身听。
- 目标设备含**折叠机**：内屏常规手机尺寸，外屏极小（约 **372×428dp**），
  小屏可读性是一等约束。

## 界面清单（本次重设计全部覆盖）

| 路由 | 文件 | 说明 |
|---|---|---|
| `onboarding` | `feature/onboarding/OnboardingScreen.kt` | 首配 server URL + ping 验证 |
| `login?setup=` | `feature/login/LoginScreen.kt` | 登录 / 首建管理员双模 |
| `home` | `feature/home/HomeScreen.kt` + `LibraryTab.kt` + `ArchivesTab.kt` | 双 Tab：歌单库 / 服务端歌单 |
| `playlist/{id}` | `feature/playlist/PlaylistScreen.kt` | 歌单详情 + 曲目列表 |
| `search` | `feature/search/SearchScreen.kt` | suggest / hot / 结果双 Tab |
| `player` | `feature/player/PlayerScreen.kt` | 全屏播放页 |
| `queue` | `feature/player/QueueScreen.kt` | 四区段队列 + 拖拽排序 |
| `lyrics` | `feature/player/LyricsScreen.kt` | 逐行高亮歌词 + offset 校准 |
| `downloads` | `feature/downloads/DownloadsScreen.kt` | 下载管理 |
| `history` | `feature/history/HistoryScreen.kt` | 最近歌单 / 最近曲目 |
| `settings` | `feature/settings/SettingsScreen.kt` + `AboutSheet.kt` | 设置 + 关于面板 |
| — | `feature/player/{MiniPlayer,QualitySheet,SpeedSheet,TrackMenuSheet}.kt` | 迷你条 + 三个弹出层 |
| — | `ui/components/{AppScaffold,TrackRow,CoverImage,MiniPlayerSlot,EmptyState,ErrorState,LoadingBox,AppNotices,ScreenState}.kt` | 共享组件与状态三态 |
| — | `ui/nav/MeowSyncNavHost.kt`、`ui/theme/{Color,Theme,Type}.kt` | 壳层导航与主题 |

## 品牌基线

- **主色 neon green `#7CFC4E`（MeowGreen）**，近黑背景 `#0B0F0B` —— 呼应 Web 端绿色霓虹风。
- 重设计方向：**8-bit 像素复古**——像素字体、硬边色块、阶梯切角边框、有限调色板、
  可选 CRT 扫描线；结构布局对齐 **Finamp**（参考实现 `C:\Users\laevatain\finamp-ref`，
  Flutter/Jellyfin 客户端）：模糊专辑底衬播放页、顶部进度条迷你播放条、长标题 marquee、
  播放器特性 chips、网格/列表切换、排序筛选行、CTA 尺寸阶梯。取其结构与交互，
  **不取 Material 外观**——全部翻译成像素语汇。

## 硬约束（不可破坏）

| 约束 | 出处 | 内容 |
|---|---|---|
| D-6 | `PlayerScreen.kt:284-287` | 播放页整列 `verticalScroll`——小屏内容可滚出，布局不得改死高度 |
| D-7/8 | `OnboardingScreen.kt:86`、`LoginScreen.kt:77` | 输入屏 `.imePadding()` + `verticalScroll`——键盘顶起内容 |
| D-9 | 各屏 `TopAppBar` | `windowInsets = WindowInsets()` 显式置空（edge-to-edge 自管） |
| D-10 | `ui/nav/PendingNavigation.kt`、`NavTrampolineActivity.kt`、`AppScaffold.kt:81-92`、`MainActivity.kt` | 通知落地导航：PendingIntent → 透明跳板 → `navigate_to=downloads|player`；恢复栈遮蔽处理不可动 |
| 状态层 | 全部 ViewModel / `core/` | 本次为**纯视觉重设计**：VM、仓库、网络、播放、下载代码零改动 |
| 显隐契约 | `MiniPlayer.kt:58` | `MINI_PLAYER_HIDDEN_ROUTES = player/queue/lyrics/onboarding/login` 且 `queueState.current != null` 才渲染 |
| 可访问性 | 全屏 | `contentDescription` 全量保留；最小触控 48dp；TalkBack 语义不降级 |
| 小屏 | 372×428dp 外屏 | 正文有效字号 ≥ ~10-12sp；触控仍 48dp；播放页封面允许按高收缩；次级调校控件放宽先例存在（`PixelChip` 24dp / `PixelStepper` 28dp） |

## 验收口径

`./gradlew assembleDebug` 编译通过；`./gradlew lintDebug` 不新增 baseline 外告警；
`./gradlew testDebugUnitTest` 全部 JVM 测试通过（视觉层不新增测试破坏点）；
每屏在正常宽屏 + 372×428dp 外屏两种视口截图核对。
