# INIT-FLOW-HARDENING-SPEC — 初始化/鉴权/换服链路加固批次

三路只读审计（A 路由链 / B 数据域隔离 / C UX 流程）发现问题的修复规格。
核心命题：**「server-scope 数据隔离」从未规约**——换址只清 cookieJar，
token/同步域/下载任务/队列/歌词缓存全部跨服裸奔。

## 单元划分（文件域互斥，可并行）

### 单元 A —— 换服迁移收口（P0，最优先）

**新增 `core/data/ServerSwitchJanitor.kt`**（@Singleton）：
`suspend fun migrate()`——在 `SyncRepository.syncMutex` 临界区内执行：
1. `settings.setDownloadToken(null)`——S1-1 部署写密钥不得发往新服
2. `settings.setQqLoggedIn(false)`——服务端凭据态缓存
3. 同步域四表全清：`syncedPlaylistDao.clear()` + `syncedKvDao.clear()`（全清含 dirty，非 clearPristine）+ `playlistTombstoneDao.clear()` + `syncMetaDao` 全键删除——S1-2 防止旧水位/墓碑/lib:index 写污染新服
4. `queueSnapshotDao.clear()` + `queueManager.clearAll()`（S3-2/3-5，含 TrackRegistry）
5. `downloadManager.purgeForServerSwitch()`——S2-3：
   - `file_` 前缀 trackId 行 + 工件全删（`FILE_TRACK_ID_RE`，复用 `cancel(trackId)` 删行+删三件+.part 的既有实现）
   - 非终态行（QUEUED/RUNNING/PAUSED/FAILED）全清——防对 B 自动续跑
   - provider-id COMPLETED 行保留（内容寻址离线可用）但 `playlistId` 列置空（防 srv_/lib_ 编码错接新服歌单）
6. `lyricsRepository.clearSessionCaches()`（新增）——S3-4 aiEnabled/translation/bundle 三缓存（裸 trackId 键）
7. `sessionManager.resetToUnknown()`（新增）——S3-3 消除 LOGGED_IN 残留窗口

**`SyncRepository.kt`**：`internal suspend fun <T> withSyncLock(block)` 包 `syncMutex.withLock`（隔离在途 pull/push）。

**`OnboardingViewModel.submit()`** 换址分支（评审 A-S1 修订——flip 搬进锁内）：
```kotlin
if (previous.isNotBlank() && normalizeServerUrl(previous).url != url) {
    janitor.migrate {                    // flip 与清域同锁：获锁→翻址→清域→释锁
        settings.setServerUrl(url)       // SP 提交即刻对拦截器可见——锁外先翻
        cookieJar.clear()                // 址会在 [翻址→获锁] 窗口放进在途 sync，
    }                                    // 携旧墓碑/dirty lib:index/旧 token 打向新服
}
// SessionExpired×submit 竞态：发 NavTarget 前重读 session 态——
// LOGGED_OUT 时压制 home 路由改发 login（A-③）
// status==null（ping 过但 /auth/status 拉取失败）：resetToUnknown()——
// logout 会向新服发无谓 POST 且落 LOGGED_OUT 被 state 门槛当过期踢回 login（评审 A-S2）
```

> **实线修订（落地形态，与上方示意稿的差异）**：
> - 判等键改 `serverSwitchKey`——请求口径归一（scheme/host 小写、默认端口折叠、base path 去一个尾斜杠），非 `normalizeServerUrl` 序列化串逐字比较；实现归 `core/data/ServerSwitchKeys.kt:22-36`（resumer 脏标记卫句与 submit 判等共用，feature 侧不再被 core 反向引用）；
> - flip 前先落 `pending_server_switch_url` 迁移标记、清域完成后才清标记（`submit` 临界区 `OnboardingViewModel.kt:246-254`）——[flip→清域] 被截断时供续做幂等重放；
> - **同址/首配提交也会先消费滞留标记**：判等前先读 `pending_server_switch`——非空即无条件走 migrate 径（`OnboardingViewModel.kt:234-237`），否则裸 `setServerUrl` 不清标记会让下次冷启续做把地址翻回旧目标；
> - 截断续做收口为 `PendingServerSwitchResumer`（`core/data/PendingServerSwitchResumer.kt:57-96`——读标记 5s 上限落 IO、`janitor.migrate` 落主线程；非 URL 脏标记经 `serverSwitchKey` 卫句告警+丢弃，`PendingServerSwitchResumer.kt:65-76`），由 `OnboardingViewModel.init`/`MainActivity.onCreate`/`MainViewController` 三处共用；标记清为 resumer 侧 internal 唯一实现、submit 路径经委托复用（`PendingServerSwitchResumer.kt:130-143`、`OnboardingViewModel.kt:181-182`），进程级互斥锁 `serverSwitchMigrationMutex`（`PendingServerSwitchResumer.kt:20`——覆盖「读标记→flip+清域→清标记」全程，与 janitor 内部 `syncMutex` 各司其职）。

并发考虑：migrate 内 DB 操作多——可容忍顺序执行（换址是低频操作）。

**测试**：`ServerSwitchJanitorTest`（fake DAO/settings/manager 断言调用序与清除面）+ `OnboardingViewModelTest` 补「换址触发 janitor」「同址不触发」「submit 竞态重读」用例。

### 单元 B —— 鉴权收口 + 通知门槛 + 离线指示（P1）

**`AppScaffold.kt`**：
- `sessionEvents` collect → 改收集 `sessionManager.state` 派生：`LOGGED_OUT` 且当前路由基名 ∉ {login,onboarding} → `navigate(Login){popUpTo(0)}`——修 S2-1（无 collector 窗口丢事件后永久卡 home）。订阅即判存量态；snackbar「登录已过期」仅在 `LOGGED_OUT` 转换沿且当前非 login 路由时弹（兼修「已在 login 页仍弹过期提示」）。`sessionEvents` 参数可移除或保留兼容，MainActivity 传 sessionManager。
- 新增离线横幅：`ConnectivityObserver.isOnline == false` → 顶部（statusBar 下）`pxWarn` 细条「网络已断开——展示本地缓存内容」。像素风（参照 HTTP 警告行样式：PixelBadge+bodySm）。
- PendingNavigation emit/drain 两处均走 `shouldDeliverPending(state, restoredDestination)` 门槛：`OPEN/LOGGED_IN` 放行；`LOGGED_OUT/SETUP_REQUIRED` 丢弃；`UNKNOWN` 仅当 restoredDestination ∉ {login,onboarding} 时放行——与 icicle 门槛 L100-107 同义（评审 B-S2：drain 缺 restoredDest 腿会吞掉冷启通知落地）。`SessionManager.voluntaryLogoutEdge` 原子标记主动登出沿——AppScaffold 消费后跳过「登录已过期」snackbar（导航照常），修主动登出误弹提示。

**`PendingNavigation.kt`**：`tryEmit` 失败 fallback `holdForRestore`（info-③ TOCTOU 修补）。

**`MainActivity.kt`**：
- `decodeDestination` 抽取为 `ui/nav/StartDestinationCodec`（JVM 可测）；login 判定收窄为 `raw == "login" || raw.startsWith("login?")`——`loginxyz` 类前缀不再误中（评审 B-S3），未知串默认 `Home`（Q6）。
- `decideStartDestination` else 分支（L237）补 `pendingNavigateTo = null`（Q1 死写对齐）。
- LoadingBox >2.5s 未决时补「正在连接服务器…」小字（Q8 轻量版——不加快捷跳过）。

**测试**：`PendingNavigationTest`（JVM：dispatch/hold/consumeHeld/gate 纯逻辑——gate 判定抽成纯函数 `shouldDeliverPending(state, restoredDestination)` 可测）+ `StartDestinationCodecTest`（把 encode/decode 抽为 `ui/nav/StartDestinationCodec` 内部对象，MainActivity 委托，JVM 可测）——顺带补审计 A-⑤ 指出的编排层测试盲区。

### 单元 C —— 体验批次（P2）

- **返回兜底**（Q5/S2-4）：`PlayerScreen`/`QueueScreen`/`LyricsScreen` 的返回/关闭 → `if (!nav.popBackStack()) nav.navigateTo(NavTarget("home", clearBackStack = true))`（复刻 DownloadsScreen.kt:87-92 范式）。
- **`PixelSurface.kt`**：`PixelListItem` supporting 加 `maxLines` 参数（默认 1）；`SettingsScreen` 服务器行 ping 结果与 `AboutSheet` 连通性行传 3（S2-5）。
- **`SettingsScreen.kt`**：「测试连接」在飞期间 disabled/loading 可视（`enabled = !pingInFlight` 或行内 Spin）。
- **`LoginScreen.kt`**：
  - 密码/确认框 trailing Eye 切换（`PixelIcons.Eye/EyeOff` 已在库，PasswordVisualTransformation↔None）
  - URL 行 CD：`if (url.isBlank()) "未配置服务器" else "当前服务器：$url"`（S3-2）
  - 条件返回钮：复刻 OnboardingScreen `canGoBack` + 顶左 `PixelIconButton(ArrowLeft)`（S3-1）
- **`PixelControls.kt` PixelTextField**：label 与输入框语义关联；`isError` 挂 `semantics { error("输入有误") }`（API 不可用则改 contentDescription 兜底）。
- **对话框 IME**：`SettingsScreen` TokenDialog + `HomeScreen` ImportPlaylistDialog 输入框补 `KeyboardOptions(imeAction=Done)` + `KeyboardActions(onDone=提交)`。
- **文案归一**：`ScreenState.userMessage`「网络错误，请检查服务器连接」→ 与 loginErrorMessage 统一为「网络错误：无法连接服务器」。
- **`PixelBars.kt`**：snackbar 动作区 `sizeIn(minHeight=48.dp)`（S3-9 触控 <48dp）。
- **`SettingsViewModel.testConnection`**（评审 C-S2）：`try/finally` 双重复位（原子在飞标记 + UI `pingInFlight`），`CancellationException` 透传；`pingedUrl` 记录结果归属地址——URL 已变更的旧结果不外显（防串址假阴性/假阳性）。

## 明确不修（本轮）

- `[login,onboarding,login]` 栈冗余重构（NavTarget popUpToRoute 语义扩展——留待下次导航层专项）
- SavedStateHandle 输入态、auth submit 超时收紧、subscriptionCount TOCTOU 以外微窗
- 「服务器不可达但网络在线」指示（ConnectivityObserver 仅覆盖真离线；服务端 down 由各屏 Error 态+测试连接承担——如实记录边界）
- 多服务器快速切换/LAN 发现（远期 nice-to-have）

## 验收

- 全量 JVM 单测绿（新增用例含 janitor 调用序、PendingNavigation、codec）
- `compileDebugKotlinAndroid` + `lintDebug` 绿
- 真机：<LAN_HOST> ↔ <LAN_HOST>:32100 双向换址，验证 token/四表/队列/下载行清理、落点正确；离线横幅飞行模式实测；Player 空栈兜底可用深链验证
