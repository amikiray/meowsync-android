# 屏级修复规格（SPEC-screens）

> 屏级缺陷修复定案文档。锚点 `file:line` 以 `b47a1fc`（2026-10-16）为准逐一核对；实施前先 rebase 核对锚点。
> 组件级 API 与几何失衡（`PixelTextField` trailing 槽、`PixelDialog` destructive、`PixelButton` loading/active、`PixelSegmented`）归属 **SPEC-components**，本文档仅写死屏侧调用方式与不变量；建议签名随条目给出，最终以组件规格为准。
> 文案一律中文、定稿即冻结；改动仅限本文档列出的点位，禁止顺手重构。

| 编号 | 屏域 | 涉及文件（锚点目录） |
|---|---|---|
| S-01 | Onboarding + Login | `feature/onboarding/OnboardingScreen.kt`、`feature/login/LoginScreen.kt`、`feature/login/LoginViewModel.kt` |
| S-02 | Home | `feature/home/HomeScreen.kt`、`feature/home/HomeViewModel.kt`、`feature/home/LibraryTab.kt`、`feature/home/ArchivesTab.kt` |
| S-03 | Playlist | `feature/playlist/PlaylistScreen.kt` |
| S-04 | Search | `feature/search/SearchScreen.kt`、`feature/search/SearchViewModel.kt` |
| S-05 | Player | `feature/player/PlayerScreen.kt`、`feature/player/PlayerViewModel.kt` |
| S-06 | Lyrics | `feature/player/LyricsScreen.kt`、`feature/player/LyricsViewModel.kt` |
| S-07 | Queue | `feature/player/QueueScreen.kt` |
| S-08 | Downloads | `feature/downloads/DownloadsScreen.kt`、`feature/downloads/DownloadsViewModel.kt` |
| S-09 | History + Settings | `feature/history/HistoryScreen.kt`、`feature/history/HistoryViewModel.kt`、`feature/settings/SettingsScreen.kt`、`feature/settings/AboutSheet.kt` |

---

## S-01 Onboarding + Login：密码框 eye 外叠、确认码无提示、loading 插行跳版

### 现状

- `feature/login/LoginScreen.kt:185-231`（密码框）、`232-270`（确认框）：eye 图标以**外层 `Box` + `BottomEnd` 对齐**叠在 `PixelTextField` 上（图标对齐点见 `225`/`264`）。
  - `PixelTextField` 内部 `BasicTextField` 占满全宽（`ui/pixel/PixelControls.kt:119-131`，end padding 12dp），长密码文本会钻进图标下方。
  - 图标对齐的是整列（label+输入框+supporting）的 `BottomEnd`：确认框一旦补 supporting 行，图标会落到提示文字行而非框内。
  - 保留该叠法的理由写在 `LoginScreen.kt:216-218` 注释：外层 `semantics(mergeDescendants)`（autofill `contentType` 用，`171-172`/`191-192`/`238-239`）会把框内内容并进输入节点，eye 钮须作 sibling 才独立可达——**本规格以「组件内 trailing 槽 + merge 域收窄」正面解决该矛盾，外叠不再必要**。
- `LoginScreen.kt:249-250`：confirm 失配仅 `isError` 红框，无文字说明。
- `LoginScreen.kt:297-298`：提交钮 enabled 未含 `confirm == password`，setup 模式下确认码不一致仍可点提交，错误依赖 `LoginViewModel.kt:153-155` 提交后回填。
- `LoginScreen.kt:306-309`：`submitting` 时在按钮下**插入** `Spacer(12)+PixelLoader` 行；`OnboardingScreen.kt:220-227`：`checking` 时同一槽位由提示文**换成** `PixelLoader`（行高随件变化）。两屏表单列均为 `Arrangement.Center`（`LoginScreen.kt:139`、`OnboardingScreen.kt:142`），条件行的插入/换件会令整列重心上跳。

### 定案

1. **`PixelTextField` 新增 trailing 槽**（组件规格归口，建议签名 `trailing: (@Composable () -> Unit)? = null`）：
   - trailing 渲染于输入框**视觉**右端（像素框内）、垂直居中于框高（不含 label/supporting）；
   - 文本输入区在 trailing 非空时 end 内边距扩至 ~48dp，文本不再穿到图标下；
   - **trailing 必须位于 `mergeDescendants` 合并域之外**——即「视觉在框内、结构在 merge 子树外」：组件须改布局为「框视觉包输入区+trailing，merge 域仅包 label+输入节点(+supporting)」，trailing 保持独立 TalkBack 节点（合并会把子节点点击动作并进输入节点，TalkBack 激活输入框会误触显隐）。为此调用方 `LoginScreen.kt:171-172`/`191-192`/`238-239` 的外层 `Modifier.semantics(mergeDescendants=true)` 亦须撤除（外层 merge 会把整个字段含 trailing 一并并入），autofill `contentType` 改由组件新参数（建议 `contentType: ContentType? = null`）透传进输入节点。
   - Login 密码框/确认框、`SettingsScreen` TokenDialog（S-09 同口径）统一改走该槽：`trailing = { PixelIconButton(icon = 显隐图标, contentDescription = 显隐文案, boxed = false, onClick = 切换) }`。
2. **确认框 supporting**：`isError` 条件维持 `isSetup && uiState.confirm.isNotEmpty() && uiState.confirm != uiState.password`（`LoginScreen.kt:249-250`），补 `supporting = "两次输入的密码不一致"`（与 `LoginViewModel.kt:154` 提交侧文案逐字一致）。
3. **提交钮 enabled（仅 isSetup）**：`enabled = !uiState.submitting && uiState.username.isNotBlank() && uiState.password.isNotEmpty() && (!isSetup || uiState.confirm == uiState.password)`。`confirm == password` 且 password 非空 ⇒ confirm 必然非空，无需另加 `isNotEmpty()`。
4. **loading 态写死【按钮内 loading，按钮外零插槽】**（选 A，弃 B 预留固定高槽——常设 ~52dp 死空间）：
   - 屏级不变量：submitting/checking 期间**不插入、不移除、不换件任何行**；busy 反馈只发生在按钮边界内。
   - `LoginScreen.kt:306-309` 整块删除；按钮 label（`295`）改为 `if (uiState.submitting) (if (isSetup) "创建中…" else "登录中…") else (if (isSetup) "创建并登录" else "登录")`，`enabled` 已含 `!submitting`。
   - `OnboardingScreen.kt:221-227` 删 `if (uiState.checking) PixelLoader` 分支，**恒渲染**提示文本「连接成功后将保存地址并进入下一步」（`Spacer(12)` 保留）；label 换写「正在连接…」保留（`210` 已如此）。
   - 若 SPEC-components 交付 `PixelButton(loading: Boolean)` 槽（按钮内步进菊花），可升级为 `loading=true` + label 不变——屏级不变量（按钮外零插槽）不受影响，本规格不强依赖该 API。

### 实现要点

- `LoginScreen.kt`：`showPassword`/`showConfirm` 状态与 `PasswordVisualTransformation` 切换逻辑（`201`/`247` 附近）不变，仅 eye 钮从外层 `Box`/`BottomEnd` 迁入 `trailing` 参数；两外层 `Box(Modifier.fillMaxWidth())`（`185`/`232`）包装删除。
- `contentDescription` 维持现有「显示密码 / 隐藏密码」逐字。
- Onboarding 地址框无 trailing 需求，亦未自挂外层 merge——组件内部结构调整对其零影响，改动仅限 `221-227` 槽位。

### 验收

- 输入超长密码（>32 字符），文本不进入 eye 图标 48dp 热区；图标始终居中于输入框（存在 supporting 行时亦居中于框而非整列）。
- TalkBack：「显示密码/隐藏密码」为**独立可达节点**且激活仅切显隐、不触发输入焦点（回归 `LoginScreen.kt:216-218` 注释所保护的行为）。
- setup 模式输入两码不一致 → 确认框红框 + 下方红字「两次输入的密码不一致」，提交钮置灰；改一致 → 红字消失、按钮可点。
- 点击「登录」/「连接并保存」进入 busy：按钮文案换「登录中…」/「正在连接…」并置灰，**表单无任何位移**（截图对比 busy 前后表单中心 Y 坐标不变）。

### 风险

- merge 域收窄属组件内部结构调整：autofill 关联须由 `contentType` 参数承接，若组件未交付新参数而屏侧先撤外层 merge，密码 autofill 会断 —— 实施顺序以组件规格落地为先。
- `PixelTextField` 改签名影响全部调用点（login×3、onboarding×2、settings×2 等），`trailing`/`contentType` 均给默认值则源码兼容；merge 结构变化须逐屏 TalkBack 回归。
- 「按钮内 loading」依赖按钮置灰+换文案即足反馈的共识；若评审要求必须有旋转菊花，退回组件 `loading` 槽方案（仍为按钮内，不变量不破）。

---

## S-02 Home：快捷卡命名撞 tab、Library 空态无动作、uploads 伪单空菜单

### 现状

- `HomeScreen.kt:117` 挂 `QuickActionsRow`（def `172-197`），两卡 label 为 `downloadsQuickLabel(downloadedTotal)` 与「播放历史」（`183-196`）；`downloadsQuickLabel` 在 `HomeScreen.kt:164-165`：`"下载 · N"`（N>0）/`"下载"`。「下载」与底栏「已下载」tab 语义相撞（前者=本机文件管理，后者=服务端已下载歌单）；`QuickActionCard`（def `199-`）为 icon 在上、label 居下的大卡，信息密度低。
- `LibraryTab.kt:195-201`（列表态）、`273-281`（网格态）：空态 `EmptyState`（`ui/components/EmptyState.kt:15-26`——纯转发 `PixelEmptyState`，**无 action 参数**）无动作出口，只能下拉刷。「同步我的歌单」动作（`onRefresh` 参数，`LibraryTab.kt:88`）在 Empty 分支可达性弱。
- `ArchivesTab.kt:309-366` `RowMenu`：「下载到本机」恒挂（`342-346`），「重新拉取」按 `refreshableByUpstream()` 挂（`337-341`），「删除歌单」按 `!isUploads` 挂（`347-360`）；uploads 伪单 = `provenance() == ServerProvenance.Uploads`（`318`，判定在 `core/util/ServerProvenance.kt:28-29`：`neteasePlaylistId == "local_uploads"`）。对 **0 首的 uploads**，菜单只剩唯一项「下载到本机」——点了经 `HomeViewModel.downloadServerPlaylist`（`HomeViewModel.kt:431-461`）走 detail 预拉后只弹「歌单为空」（`447-448`），是死入口。

### 定案

1. **快捷卡改名 + 紧凑条卡**：
   - 左卡 label：`"本机下载 · $N"`（`downloadedTotal > 0`）/ `"本机下载"`（=0）；右卡 label：`"播放历史"`。
   - `downloadsQuickLabel`（`HomeScreen.kt:164-165`，internal 测试钩子）同步改为返回上述两串。
   - 几何写死：卡片高 **40dp**，行内布局 = `Row`：左 18dp 图标（`pxPrimary`）+ 8dp 间距 + `bodySm`/`pxText` label（单行 ellipsis）；`PixelCard` 外框保留，内 padding 水平 12dp；两卡仍 `weight(1f)` ×2、`spacedBy(8)`、外容器 padding 不变。
   - 语义消歧：「本机下载」点明目的地=下载管理（本机文件），与底栏「已下载」（服务端歌单）分域；「播放历史」与 `HistoryScreen.kt:75` 顶栏标题逐字一致。
2. **Library 空态动作**：两处 Empty 分支（`195-201`/`273-281`）改直调 `PixelEmptyState`（`ui/pixel/PixelText.kt:183-237` 支持 `actionLabel`/`onAction`；`ArchivesTab.kt:151-160` 已有直调先例），加 `actionLabel = "立即同步"`、`onAction = onRefresh`——复用「同步我的歌单」同一路径，不新增语义。
3. **uploads 空菜单**：「下载到本机」仅当 `playlist.trackCount > 0` 挂载；三项全不挂（即 uploads 伪单 0 首）时 `RowMenu` 提前 return 不渲染 `⋮`。选「隐藏」而非「禁用」：0 首无可下载对象，该操作对本行**无意义**（不是暂不可用），disabled 反而暗示合法操作被挡住；空菜单本身是死入口，隐 `⋮` 一并消除。

### 实现要点

- `QuickActionCard` 由 Column 大卡改 Row 条卡；图标 `PixelIcons.Download`/`History` 保留，点击语义（`onOpenDownloads`/`onOpenHistory`）不变。
- `RowMenu` 最小改动：给「下载到本机」`DropdownMenuItem` 套 `if (playlist.trackCount > 0)`；`Box` 前置守卫 `if (!playlist.refreshableByUpstream() && playlist.trackCount <= 0 && isUploads) return`——三项全空即 uploads+0 首组合（`!isUploads` 时「删除歌单」恒挂兜底）。
- `downloadServerPlaylist` 不改：非 uploads 的 0 首行「⋮」仍保留（「删除歌单」有效），其「歌单为空」toast 兜底语义不变。

### 验收

- 首页截图：两快捷卡为 40dp 横排条卡，左卡显示「本机下载 · 12」（有下载）或「本机下载」，右卡「播放历史」；不再出现孤立「下载」字样。
- 空曲库态截图（列表+网格两分支）：空态文案下方出现「立即同步」Ghost 钮，点击触发与刷新同路的同步。
- uploads 伪单 0 首 → 行尾无 `⋮`；有曲 uploads → `⋮` 内仅「下载到本机」；非 uploads 0 首歌单 → `⋮` 内无「下载到本机」，「删除歌单」等其余项不受影响。

### 风险

- 「本机下载 · N」较原串更长，40dp 条卡在极窄屏（<320dp）label 可能截断——`maxLines=1` + `TextOverflow.Ellipsis` 兜底，且数字在尾，截断损失可接受。
- 隐藏 `⋮` 会让「为什么这行没菜单」成为疑问：uploads 伪单已有「上传资产」出处徽标（`ServerProvenance.kt:17`）标识特殊身份，风险可控。
- `downloadsQuickLabel` 为 internal 测试钩子，改返回值需同步 JVM 断言（若现网无断言则为纯改动）。

---

## S-03 Playlist：双标题打架、下载钮丢图标、删除确认不标红

### 现状

- `PlaylistScreen.kt:127`：`val title = detail?.title ?: "歌单"` 喂 `PixelTopBar`（`150-151`）；列表内 `item(key = "header")`（`344`）的 `PlaylistMeta` 又大标题渲染同一歌单名——header 在视口内时同屏双份；上滚后 header 滚走，顶栏才接管。
- `PlaylistScreen.kt:526`：`showDownloadIcon = maxWidth >= DOWNLOAD_LABEL_MIN_ROW`（常量 `653`，说明注释 `513-515`/`651`）——行宽 <376dp 时下载钮丢 `Download` 图标只留「下载到本机」（`550`）；侧栏 `PlaylistSidePane`（def `564`，下载钮 label `598`）同样恒「下载到本机」。
- `PlaylistScreen.kt:376-390`（「删除歌单」`PixelDialog`，`confirmLabel="删除"` 在 `379`）、`391-`（「从曲库移除」，`confirmLabel="移除"` 在 `394`）：确认钮恒为 Filled 主色（`PixelOverlays.kt:124-132`），destructive 与「确定」同皮；三段正文（`658-665`）已有警示文案但视觉不标红。

### 定案

1. **标题归属机制（不拆两处，改显隐规则）**：顶栏标题派生自 `listState`（`140`）header 可见性——
   - `headerVisible = headerSpec.twoPane || listState.layoutInfo.visibleItemsInfo.any { it.key == "header" }`（`derivedStateOf` 包裹）；
   - header 可见 → 顶栏显示**静态 scope 标题**；header 滚出 → 顶栏显示 `detail.title`；
   - `twoPane`（`playlistHeaderSpec` 判定 `280`，分支 `298-309`，`PlaylistSidePane` 承载 meta）下 header 不在 LazyColumn 里而是恒驻侧栏 → 恒静态标题，故须直接并入判定（如上式）；
   - 首帧守卫：`layoutInfo.totalItemsCount == 0`（预布局空窗）→ 视为 header 可见，防闪歌单名；
   - 静态标题按 scope（`detail?.scope`，`128`；`Scope` 枚举在 `feature/playlist/PlaylistIdCodec.kt:15-16`）：`LIB → "我的歌单"`、`SRV → "已下载歌单"`（uploads 伪单同）、`NC → "网易云歌单"`、`detail == null` → `"歌单"`。
2. **下载钮**：label 定死 **「下载」**，`PixelIcons.Download` **恒挂**——删除 `showDownloadIcon` 分支与 `DOWNLOAD_LABEL_MIN_ROW`（361dp 行宽三钮等分 ~120dp/钮，「下载」2 字 + 18dp 图标 ~84dp，恒放得下）。`ActionRow` 内（`550`）与 `PlaylistSidePane`（`598`）两处统一。
3. **destructive 确认钮**：`PixelDialog` 新增 `confirmDestructive: Boolean = false`（组件规格归口，建议名）；`true` 时确认钮 = `bg = pxError`、`fg = pxOnPrimary`、保留 Filled 落影。本屏两处置位：`PlaylistScreen.kt:376-390`（删除歌单）、`391-`（从曲库移除）。确认文案「删除」/「移除」、dismiss「取消」、三段正文（`658-665`）**逐字不动**。
   - **同口径顺带点位**（同批改，逐一列档）：`ArchivesTab.kt:195-202`（删除歌单，`confirmLabel="删除"` 于 `199`）、`DownloadsScreen.kt:175-184`（全部取消，`179`）、`202-212`（删除下载任务，`207`）、`SettingsScreen.kt:299-310`（退出登录，`303`）、`311-`（清除缓存，`315`，见 S-09）。

### 实现要点

- `headerVisible` 派生须包 `derivedStateOf`（`layoutInfo` 每帧变，直接读会过度重组）；twoPane 时 LazyColumn 无 `key="header"` 项，`headerSpec.twoPane ||` 前件不可省。
- detail 未载时 `scope == null` → 静态标题回落「歌单」；不必从路由 `playlistId` 反解（`PlaylistIdCodec.decode` 返回 `Ref?`，`PlaylistIdCodec.kt:31`，decode 失败无兜底）。
- 「删除歌单」Dialog `confirmLabel="删除"`、「从曲库移除」`confirmLabel="移除"`：destructive 仅改色不改文案。

### 验收

- 进入任一歌单：header 可见时顶栏显示「我的歌单 / 已下载歌单 / 网易云歌单」（按入口 scope），上滚 header 离屏瞬间顶栏切歌单名，回滚复归——无同屏双份，无首帧闪变；宽屏 twoPane 恒显静态标题。
- 窄屏（≤361dp 行宽）截图：「随机 / 下载 / 顺序」三钮均带图标，「下载」label+Download 图标。
- 删除确认截图：确认钮为 `pxError` 红底白字，与普通「确定」明确区分；正文三段逐字不变。

### 风险

- scope 静态标题与歌单名切换依赖 `visibleItemsInfo` 的 `key`——`key="header"` 为屏内私有键（`344`），改名需同步；stickyHeader 类项不参与本判定。
- destructive 色变体依赖组件交付；过渡期若先落屏侧，可用 `confirmLabel` 文案加重（如「永久删除」）——但文案非本规格改动项，仅作降级预案记录。
- 底栏「已下载」tab 与静态标题「已下载歌单」用词相近：同域（服务端下载歌单）不构成新歧义。

---

## S-04 Search：无自动聚焦、结果行不高亮当前曲、Segmented 失衡

### 现状

- `SearchScreen.kt:91-94`：`query`/`searched` 已收集；`barExpanded`（`98`）由 `SearchBarRow` 内 `onFocusChanged`（`214`）驱动。搜索框无 `FocusRequester`，进屏须手点。
- `SearchScreen.kt:150-155`：结果区 `when`：`barExpanded -> SuggestList`、`!searched -> HotSection`、else 结果列。聚焦即展开，而空查询下 `SuggestList`（def `236`）无内容——自动聚焦会出空白区，须一并治理（见定案）。
- `SearchScreen.kt:367-377`：结果行 `TrackRow` 未传 `isCurrent`/`isPlaying`——`TrackRow` 两参已备（`ui/components/TrackRow.kt:53-55`，current 行 = 左主色条 + Waveform 顶替序号，`isPlaying` 门控闪烁）。
- `SearchViewModel.kt:41-47`：`controller`（`43`）/`queueManager`（`44`）已注入但屏侧未消费 queueState；`query`（`49`）/`searched`（`59-61`）可用于首帧判定。
- `PixelSegmented`（`SearchScreen.kt:349`）比重/对齐失衡为组件级缺陷，归 SPEC-components。

### 定案

1. **首帧自动聚焦**：`SearchBarRow` 的 `PixelTextField`（`204`）挂 `Modifier.focusRequester(fr)`；`SearchScreen` 加 `LaunchedEffect(Unit) { if (query.isEmpty() && !searched) fr.requestFocus() }`——**仅「空查询且未搜过」的纯进场**聚焦弹键盘；回退重返（query 已非空或已搜）不抢焦。
   - 连带守卫：结果区分支（`150-155`）首条件改 `barExpanded && query.isNotBlank() -> SuggestList`——空查询展开态回落 `HotSection`（视觉与未展开一致，IME 已弹起正好直输），防聚焦出空白区。
   - `collapseBar()`（`107-114`）、`BackHandler`（`114`）逻辑不动。
2. **当前曲高亮**：VM 透传 `val queueState = controller.queueState`（`PlayerViewModel.kt:45` 同式）+ `val isPlaying = queueManager.playback.map { it.isPlaying }.stateIn(viewModelScope, SharingStarted.Eagerly, false)`（`QueueViewModel.kt:38-40` 同式）；屏侧 `val currentId = queueState.collect…().value.current?.track?.id`，结果行 `TrackRow(isCurrent = track.id == currentId, isPlaying = isPlaying)`——`isPlaying` 透传即可（非 current 行该参不生效，`TrackRow` 内以 `isCurrent && isPlaying` 为闪烁条件）。
3. **PixelSegmented**：本屏不单独修，以 SPEC-components 组件定案为准（引用，不重复规格）。

### 实现要点

- `FocusRequester` 在 `SearchScreen` 顶层 `remember` 声明，`SearchBarRow` 增参 `focusRequester: FocusRequester`（或 `modifier: Modifier` 由屏侧拼接——后者签名不变，建议后者）。
- 首帧聚焦用 `LaunchedEffect(Unit)` 快照判定（读 `query.value`/`searched.value`）；不需要 `snapshotFlow` 等待——「空查询且未搜过」即用户未输入。
- `queueState` 热流直传、`isPlaying` `Eagerly` 起收（与 `QueueViewModel` 同式），避免冷流延迟丢首拍。

### 验收

- 冷进搜索页（未搜过）：键盘自动弹起、光标在框内、下方热门区正常渲染（非空白）。
- 搜索后返回再进（或从结果进详情返回）：不自动抢焦、键盘不弹，结果保留。
- 播放中打开搜索并命中当前曲：该行出现当前曲样式（左主色条+波形图标），暂停时波形停闪；其余行无样式。
- UI 断言：`TrackRow` 收到 `isCurrent=true` 当且仅当 `track.id == queueState.current?.track?.id`。

### 风险

- 自动弹键盘会挡下方热门区：空查询分支回落 HotSection 已解决；IME 动画慢时首帧短暂显热门区再被键盘顶起——属正常转场，不另治理。
- `barExpanded` 由聚焦触发，用户收键盘（返回键）`barExpanded` 仍真、`query.isNotBlank()` 前件正确回落——无悬挂态。
- `FocusRequester.requestFocus` 于未挂载节点会抛——`LaunchedEffect` 在首帧组合后执行，节点已存在；若首帧布局延后（Nav 转场），用 `awaitFrame`/重组安全网兜底（组件层默认可靠）。

---

## S-05 Player：播放大钮白边、顶栏大片空白、「已下载」可重复点

### 现状

- `PlayerScreen.kt:1259`：`PlayTransportButton`（def `1221`）`borderColor = pxOnPrimary`——`pxOnPrimary` 亮主题为近白 `#F4FCEB`（`PixelColors.kt:73`），亮主题下主按钮出现一圈白框；暗主题 `#06240A`（`54`）为深描边（正确效果的偶然成立）。
- `PlayerScreen.kt:506-522`：`PlayerTopBar` 仅左角 ChevronDown 关闭钮（`Box 56dp` + `CenterStart`），横条中央大片空白，既无标题也无 sheet 语义；调用点 `302`。
- `PlayerScreen.kt:992-1033`：`PlayerSecondaryActions` 已下载分支（`isDownloaded` → Check + 「已下载」，`1022-1028`）`onClick` 仍走 `onDownloadClick` → `vm.download(item.track)`（调用点 `338`）→ 队列层 `ALREADY_DOWNLOADED` toast「已下载」或幽灵行重排——终态入口语义错误。未下载分支 label 「下载到本机」（`1030-1033`）不动。

### 定案

1. **主钮描边**：`borderColor` 改 **`PixelColors.pxShadow`**——两主题均为「比底色更深的缘」（暗 `#000000` / 亮 `#4D1A2415` 半透明深绿黑，`PixelColors.kt:63`/`82`），与 4dp 落影同族色，恢复暗缘本意且亮主题不再白框。（弃 `pxBorder`：亮主题 `#8FA184` 与 `#2E7D18` 底对比弱，描边糊。）
2. **顶栏**：左 ChevronDown 保留；中央补「拖柄+标题+来源副标」——
   - 拖柄：`Box(24dp×4dp, background = pxBorderHi)` 居中（`PixelBottomSheet` 同形）；
   - 标题：「**正在播放**」`bodySm`/`pxText`，单行居中；
   - 副标：来源名 `queue.source?.name`（`QueueSource.name`，`core/playback/QueueSource.kt:13`；`queue` 在屏顶 `161` 已收集、`PlayerContent` 参数 `324` 已透传），`caption`/`pxTextDim`，单行 ellipsis，`null` 时该行不挂；
   - 三段垂直堆叠在 56dp 内（柄 4+间距+16 标题+14 副标 ≈ 46dp），副标缺席时柄+标题居中；
   - `PlayerTopBar` 签名加 `sourceName: String?`（调用点 `302` 传 `queue.source?.name`）；
   - **不复读曲名**：顶栏不出现 `playback.title`（封面下已有大标题）。
3. **「已下载」终态**：点按 → **跳转下载管理页**（`nav.navigate("downloads")`），不再走 `vm.download`。
   - `PlayerContent` 加 `onDownloadedClick: () -> Unit`（调用点传 `{ nav.navigate("downloads") }`，与 `336-337` 的 queue/lyrics 字符串路由同径，`Routes.Downloads` 已挂载 `MeowSyncNavHost.kt:141`）；
   - `PlayerSecondaryActions` 签名拆 `onDownloadClick`（未下载态）与 `onDownloadedClick`（已下载态）；已下载分支 `onClick = onDownloadedClick`；「下载中」`enabled=false` 分支（`1016-1021`）不变；
   - 语义：`contentDescription = "已下载，点击查看下载管理"`（PlayerAction 若只读 label 语义则依赖文本即可——写死前者，明确可点）。

### 实现要点

- `PlayTransportButton` 其余参数（Filled、Play/Pause 图标、落影）不动，仅 `1259` 一行色换。
- `queue.source` 在 `PlayerContent`/`PlayerScreen` 均已在手（`queue` StateFlow 透传链 `161`→`324`→各布局分支 `705`/`758`/`842`），无新增状态。
- 「已下载」点击跳 downloads 后 player 仍在栈中，返回键回 player——天然 sheet 行为。

### 验收

- 亮/暗主题各截图：主播放钮边缘为深描边，亮主题无白框。
- player 顶栏截图：居中显示拖柄+「正在播放」+来源（如「搜索：lava」「最近播放」），无来源时仅拖柄+标题；曲名不出现在顶栏。
- 已下载曲点「已下载」→ 进入下载管理页；未下载曲点「下载到本机」→ 仍走原 `vm.download` 入队路径。

### 风险

- `pxShadow` 亮主题为半透明色，叠在 `pxPrimary` 上呈深绿缘——像素风下为可接受暗缘；若评审坚持不透明缘，回退 `pxText`（亮主题深绿黑）——首选 `pxShadow` 因其与落影同族、暗主题天然纯黑。
- 顶栏三段内容须校 56dp 不溢出；来源名长时 ellipsis 单行。
- `PlayerSecondaryActions` 签名拆分涉及 3 处调用点（`672`/`774`/`858` 布局分支），均同屏私有，无兼容负担。

---

## S-06 Lyrics：换词源入口无标签、底调整栏透视穿字

### 现状

- `LyricsScreen.kt:360-366`：手动选词入口是 `showPickerEntry` 门内的裸 `PixelIconButton(BadgeCaptions)`（cd「手动选择歌词」于 `364`）——无 label，不可识、不可测。其左侧已有 Ghost Small `PixelButton` 范式（显示模式切换钮，`349-358`）。
- `LyricsScreen.kt:158-175`：`bottomBar` 的 `Column`（`160`）**无背景**——`LyricAdjustBar`（def `658-712`，offset 校准 + 字号 `PixelStepper`）与迷你播放条背后透出歌词行；`PixelDivider(1.dp)`（`175`）仅分隔调整条与播放条。

### 定案

1. **手选入口改带标 Ghost 小钮**：`PixelButton(label = "换词", variant = Ghost, size = Small, onClick = onOpenPicker)`——与同排模式钮（`349-358`）同款；Small 档不渲 icon（`PixelButton.kt:161` 附近 `size != PixelButtonSize.Small` 门），故不挂 icon。
   - **绑定态提示**：VM 在 `LyricsUiState`（`LyricsViewModel.kt:56`）加 `manualBound: Boolean`——`load()` 的 `_ui.update` 写 `lyrics=` 处（`255-263`）同写 `manualBound = lyrics.hasManualBinding(track.id)`（`LyricsRepository.kt:348` 同步探针，`LyricsViewModel.kt:275` 已有同探针消费先例）。
   - 绑定态视觉：Ghost 钮 label 着 `pxPrimary`。`PixelButton` 现无 active/contentColor 参数 → 组件规格新增（建议 `active: Boolean = false`，Ghost 态 `active` 时 label 色 = `pxPrimary`）；交付前屏侧兜底可用 `PixelIconButton(active=)`——**以组件 active 参数为正案**，「绑定态 = pxPrimary 可辨」为不变量。
   - 语义：`Modifier.semantics { stateDescription = if (manualBound) "已手动选定词源" else "自动匹配词源" }`；原 cd「手动选择歌词」改为按钮语义（label「换词」自足 + stateDescription）。
2. **底调整栏不透明化**：`bottomBar` 的 `Column`（`158-159`）加 `Modifier.background(PixelColors.pxSurface)`，首子插 `PixelDivider(thickness = 2.dp, color = pxBorder)`（`QueueFooter` `QueueScreen.kt:774-777` 同口径：pxSurface 底 + 2dp 顶线）；既有 `PixelDivider(1.dp)`（`175`）保留作调整条/播放条间分隔。
   - 层级：背景包整个 Column（含 LyricAdjustBar + 1dp 分隔 + 迷你播放条），内部结构不动。

### 实现要点

- `LyricsUiState` 加 `manualBound = false` 默认；`load()` 是唯一写 `lyrics=` 的口，单点注入即覆盖 `setOffsetMs`→重载链。
- 「换词」钮放原 icon 位（`360-366`），仍在 `showPickerEntry` 门内；Ghost Small 与模式钮同形，不改行高。
- bottomBar 的 2dp 顶线须为 Column **首子**（LyricAdjustBar 之上），保证不透明块顶缘有像素描边。

### 验收

- 无绑定态：副标行显「换词」Ghost 小钮；手选绑定后同位置钮 label 变 `pxPrimary`。
- TalkBack：「换词」钮可读；绑定态 stateDescription 报「已手动选定词源」。
- 滚动歌词至底部：调整栏+迷你播放条区域**不透出**歌词字符（pxSurface 实底 + 2dp 顶线），暗/亮两主题截图验证。

### 风险

- `hasManualBinding` 为同步 in-memory 探针，`load()` 内读点在 `manualHitOrNull`/resolve 之后——现顺序天然满足，改动只加一个读字段。
- Ghost Small 钮视觉比重弱于裸图标：Ghost 档本就 `pxTextDim` 描边，与模式钮同排不抢戏；绑定态 `pxPrimary` 提示足够。
- bottomBar 加实底后调整条与播放条连为整体实底块——目标效果（与 QueueFooter 同范式），无新增风险。

---

## S-07 Queue：进场不定位当前曲、「Next Up」中英混、拖动手柄留白

### 现状

- `QueueScreen.kt:137-141`：`currentRowLazyIndex` 已算出但仅服务「回到当前曲」按钮显隐（`showJumpToCurrent`，`143-147`；按钮 `195-203`，点击 `scrollToItem(currentRowLazyIndex)` 于 `198`）——进场列表停在顶，当前曲深埋时不自定位。
- `QueueScreen.kt:441-442`：`SectionHeader(title = "Next Up")`（def `516`）——全中文 UI 中孤立的英文区段；同列其余节头「之前的播放」（`391`）/「正在播放」（`417`）/「队列」（`479`）均中文。
- `QueueScreen.kt:699-712`：「前置指示槽」`Box(20dp)` 仅 current 行渲 Waveform（`isCurrent` 分支），非 current 行槽位恒空——拖动 affordance 位留而未用；`draggable` 行（nextUp `463`、main `490`；prev `401`/current `424` 为 false）有长按拖手势但无视觉提示。

### 定案

1. **进场直跳当前曲**：`var autoPositioned by rememberSaveable { mutableStateOf(false) }` + `LaunchedEffect(queue.items.isNotEmpty())`——**首个** items 非空且 `!autoPositioned` 且 `currentRowLazyIndex >= 0` → `listState.scrollToItem(currentRowLazyIndex)`，置 `autoPositioned=true`。
   - `scrollToItem` 在列表首布局前调用安全（LazyListState 直接记位）；key 于 `queue.items.isNotEmpty` 等首帧数据到位。
   - `rememberSaveable` 保旋屏/重组不重跳（保留用户手滚位）；导航新建本屏 entry 时 flag 天然重置（进场一次语义）。
   - 仅成功跳过才置位：items 非空但 `currentRowLazyIndex == -1`（current null）时不执行也不置位——`LaunchedEffect` key 不变重启语义下，后续 current 出现仍补跳一次（同「进场定位」语义延展，可接受且一致）。
   - 与 FAB 共存：直跳后 current 行在视口 → `showJumpToCurrent=false`（`143-147` derived 零改动）；用户滚离后按钮照旧浮出。
2. **「Next Up」→「待播」**：`SectionHeader` 文本（`442`）定死「待播」。依据：区段语义 = 经「下一首播放」插入的优先批；`QueueViewModel.kt:26` 注释已用「清空待播」中文术语；两字与「队列」节头对仗。最终节头序列：之前的播放 / 正在播放 / **待播** / 队列。
3. **拖柄填空**：指示槽 `Box(20dp)`（`701-712`）内 `isCurrent` 分支不变，`else if (draggable)` 补渲 `PixelIcons.DragDrop`（`PixelIcons.kt:82-84`）——14dp，`tint = pxTextDim.copy(alpha = 0.35f)`，`contentDescription = null`（纯提示，长按手势另行）。prev/current 段 `draggable=false` 恒空槽不变。

### 实现要点

- `autoPositioned`/`LaunchedEffect` 放 `QueueScreen` 顶层（`listState`/`queue` 同作用域，`140` 附近）。
- DragDrop 条件 `!isCurrent && draggable`——current 行左槽被 Waveform/色条占用（`drawBehind` 3dp 主色条，`652-655` 附近），不叠图标。
- 「待播」换词仅 `442` 一处；`SectionHeader` 另有 trailing「清空待播」动作钮（`191` `onClearNextUp`）已中文。

### 验收

- 播放队列中部曲目进屏：列表直接定位到当前曲行（无滚动动画，瞬移），FAB 不显；滚离后 FAB 浮出、点击回当前位（既有行为回归）。
- 节头截图：「待播」中文字样，TalkBack 读「待播」。
- `nextUp`/`main` 各行左侧 20dp 槽内见淡色拖柄图标；prev 行无；current 行 Waveform 不受占。

### 风险

- `scrollToItem` 瞬移：进场定位用瞬移正确（动画滚动会闪首屏）。
- `rememberSaveable` 跨配置保位：旋转后不重跳正确；进程重建 items 先空后满，`LaunchedEffect` 触发时 `autoPositioned` 恢复为 true → 不跳——符合「不打扰已交互用户」。
- DragDrop 淡显可能被误读为可点图标——0.35 透明度 + 无独立语义节点，表达「提示性」非控件；拖动本身仍走行级长按手势（`658-687`）。

---

## S-08 Downloads：完播要二次确认、行封面灰块、「重试失败」恒挂

### 现状

- `DownloadsScreen.kt:162`：完成行 `onClick = { playCandidate = row.trackId }`（`clickEnabled = state == COMPLETED`，`163`）；`playCandidate`（`88`）弹「播放已下载曲目」确认框（`186-199`）再调 `viewModel.playDownloaded`（`193-194`）——本地文件已落盘仍二次确认，多余一跳。
- `DownloadsScreen.kt:320-337`：`DownloadRow`（def `297`）封面槽恒 `pixelFrame(pxSurfaceHi)` 占位块 + Download 图标（注释 `320`：「下载任务无封面 URL」）——已下载 `.cover` 工件未接。
- `DownloadsScreen.kt:268-287`：汇总卡尾行「重试失败」`GhostTextAction`（`275-279`）**恒挂**——`retryEnabled = uiState.hasFailed`（`149`）只置 `enabled=false`，无失败项时灰显占位（`hasFailed` 派生 `DownloadsViewModel.kt:233`）。

### 定案

1. **完成行即点即播**：`onClick` 直调 `viewModel.playDownloaded(row)`；删 `playCandidate` state（`88`）与整块确认 `PixelDialog`（`186-199`）。`clickEnabled` 判定不变。不发成功 snackbar——起播反馈 = MiniPlayer 现身 + player 可入；失败路径 `playDownloaded` 内 AppNotices 已收口（`DownloadsViewModel.kt:296-328`：「下载文件已被删除」「播放失败」）。
2. **行封面接本机工件**：`val cover = LocalDownloadedCovers.current?.coverUri(row.trackId)`（`ui/components/CoverImage.kt:51` CompositionLocal）→ `CoverImage(url = cover, size = 48.dp, steps = 2, contentDescription = null)`；`cover == null` → 现状占位块（`320-337`）原样兜底。单 `DownloadRow` 一处接。
3. **「重试失败」仅失败时挂**：`275-279` 钮套 `if (uiState.hasFailed)`（或经 `DownloadsSummary` 参数改为 `showRetry: Boolean`——签名内改，调用点 `149` 改传 `uiState.hasFailed` 同名）；「全部取消」（`280-285`）`enabled = cancelAllEnabled` 恒挂不变。

### 实现要点

- `playCandidate` 及其 dialog 相关 import/状态清理随块删。
- `LocalDownloadedCovers` 在 `DownloadRow` 内读 `current`（`CoverImage` 自带 `LocalDownloadedCovers` 链首——`CoverImage.kt:149` 注释所示；屏侧直读 CompositionLocal 亦可，两径同果，择屏侧直读因占位形态自定义需前置判空）。
- 「重试失败」隐藏后尾行仅剩「全部取消」——Row `spacedBy(4)` 自适应，布局不破。

### 验收

- 完成行单击 → 直接起播（入队+play），无任何确认弹窗；文件被删行点击 → toast「下载文件已被删除，请重新下载」。
- 有 `.cover` 工件行 → 48dp 像素封面图；无工件 → 灰块占位（视觉与现状一致）。
- 无失败项 → 尾行仅「全部取消」；含 FAILED 行 → 「重试失败」再现且可点。

### 风险

- 即点即播撤掉「播放已下载曲目」确认：`playDownloaded` 语义=本地文件播放，用户预期即「点了就播」，撤确认无回归；若评审要保留轻提示，可选 toast——本规格定案**不发**。
- `LocalDownloadedCovers` CompositionLocal 未注入环境（预览/测试）→ `current` 为 null → 走占位兜底，无崩溃风险。
- 「重试失败」由「disabled 灰显」改「不挂」：无失败项时用户失入口属目标效果（无可重试对象），失败项出现时入口即回。

---

## S-09 History + Settings：历史不高亮、About 文案错、令牌无明文钮、确认钮满屏绿

### 现状

- `HistoryScreen.kt:116-125`：`TrackRow` 未传 `isCurrent`/`isPlaying`；`HistoryViewModel` 持 `controller`（`37`）与 `queueManager`（`38`）但未暴露 queueState/播放态。
- `AboutSheet.kt:53`：副标「自托管 MeowSync 服务的 Android 客户端」——「Android 客户端」在 KMP 工程里已不准确。
- `SettingsScreen.kt:556-614`：`TokenDialog` 密码框恒 `PasswordVisualTransformation()`（`603`），无显隐切换——下载令牌只能盲输。
- `SettingsScreen.kt:518-547`：`OptionDialog` 用 `confirmLabel = "关闭"`（`528`）→ Filled 主色钮（`PixelDialog` confirm 恒 Filled，`PixelOverlays.kt:124-132`）——非确认语义的出口按钮不该是主色实心。
- `SettingsScreen.kt:299-310`（退出登录，`confirmLabel="退出登录"` 于 `303`）、`311-`（清除缓存，`confirmLabel="清除"` 于 `315`）：确认钮同为 Filled 绿，destructive 不标红（与 S-03 同缺陷）；入口已是红色（`GhostTextAction(pxError)` `481-484` 退出登录、`DangerTile` 调用 `240-241` 清除缓存/def `388`），首尾不闭环。

### 定案

1. **History 当前曲高亮**：与 S-04 同范式——`HistoryViewModel` 透传 `val queueState = controller.queueState` + `val isPlaying = queueManager.playback.map { it.isPlaying }.stateIn(viewModelScope, SharingStarted.Eagerly, false)`；屏侧收集，`TrackRow(isCurrent = track.id == currentId, isPlaying = isPlaying)`（`116-125`）。
2. **About 副标**：`AboutSheet.kt:53` 改 **`"自托管 MeowSync 音乐服务客户端"`**（去「Android」限定+补「音乐」定语；KMP 多端语义）。
3. **令牌显隐**：`TokenDialog` 的 `PixelTextField`（`598-610`）走 S-01 同款 trailing 槽——`var tokenVisible by rememberSaveable { mutableStateOf(false) }`（与 `draft`/`error` 同列）；`visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation()`；`trailing = { PixelIconButton(Eye/EyeOff, cd = "显示令牌"/"隐藏令牌", boxed = false, onClick = 切换) }`。label「令牌」、既有参数不动。
4. **OptionDialog 出口钮**：改 `PixelDialog(title = , onDismiss = onDismiss, dismissLabel = "取消", onDismissClick = onDismiss)`，**不传** `confirmLabel`/`onConfirm`——Filled 主色钮消失，单 Ghost「取消」收尾（Ghost dismiss 是 `PixelDialog` 既有变体，`PixelOverlays.kt:117-123`）。dialog 内容块不变。
5. **destructive 确认**：`SettingsScreen.kt:299-310`（退出登录）、`311-`（清除缓存）`confirmDestructive = true`（同 S-03 组件参数）；确认文案「退出登录」「清除」逐字不动，仅标红——入口已红（`481-484`/`240-241`），确认钮标红完成首尾一致。

### 实现要点

- History VM 透传写法同 S-04；屏内 `currentId` 派生 `queueState.value.current?.track?.id`。
- `AboutSheet` 为内联文案，单行串改。
- `TokenDialog` `rememberSaveable` 放 Composable 顶（与 `draft`/`error` 同列，`557-558` 附近）；`hasLegacyToken` 预填场景下 eye 钮同样可用——显隐切换只看 `tokenVisible`，不受 isSet 影响。
- OptionDialog 改 dismiss 路由后，`onConfirm = onDismiss` 死参数清除；「关闭」字样从此屏消失。

### 验收

- 历史中当前曲行显当前曲样式+播放中波形闪烁（暂停停闪）。
- About 弹层副标显示「自托管 MeowSync 音乐服务客户端」。
- 令牌弹窗：eye 钮切换明文/密文，明文态显示完整 token；TalkBack 播报「显示令牌/隐藏令牌」独立节点。
- OptionDialog 弹层底部仅 Ghost「取消」，无实心「关闭」。
- 退出登录/清除缓存确认：确认钮红底白字。

### 风险

- `OptionDialog` 改 dismiss 钮后弹层少一个 Filled 焦点钮——Ghost「取消」语义正确（选项即点即生效，出口即关闭），无功能损失。
- About 串变长（+2 字），`PixelDialog` 内 maxWidth 放得下。
- TokenDialog trailing 依赖 S-01 组件槽交付；若组件未就绪先叠旧法修对齐——本规格以组件槽为正案，与 S-01 同批实施。
- History `isPlaying` Eagerly 收集：与 `QueueViewModel` 同式，热流零成本。

---

## 非目标（明确不做）

1. **组件级 API/几何**：`PixelTextField` trailing/contentType、`PixelDialog` destructive、`PixelButton` loading/active、`PixelSegmented` 比重失衡、`EmptyState` 包装函数扩参——归 SPEC-components 定义与实现，本文档只写屏侧调用与不变量。
2. **MiniPlayer / AppScaffold / TrackMenuSheet / PlayerScaffold chrome** 的结构与视觉改动。
3. **导航/路由结构**：不新增/调整路由表条目（S-05 复用既有 `Routes.Downloads`）。
4. **播放/下载/同步业务语义**：S-08 复用既有 `playDownloaded`；S-02 不改 `downloadServerPlaylist` 行为；队列语义、同步策略不动。
5. **Web/iOS 端文案对齐**：文案表仅约束本端。
6. **国际化框架**（string resource 外置）：本工程串仍内联，不引入资源迁移。
7. **非列出屏域**：迷你播放条视觉、谱面/均衡器等未列屏不进本规格。

## 文案定案总表

| 位置 | 旧文案 | 定案文案 |
|---|---|---|
| LoginScreen 提交钮（busy，login） | （插行菊花，`306-309`） | `登录中…`（按钮 label 换写） |
| LoginScreen 提交钮（busy，setup） | （插行菊花） | `创建中…` |
| LoginScreen 确认框 supporting | （无） | `两次输入的密码不一致` |
| OnboardingScreen 提示位（checking） | PixelLoader 替换提示文（`221-227`） | `连接成功后将保存地址并进入下一步`（恒显，删 loader） |
| HomeScreen 快捷卡（`164-165`） | `下载` / `下载 · N` | `本机下载` / `本机下载 · N` |
| HomeScreen 快捷卡 | `播放历史` | `播放历史`（不变，与 HistoryScreen 顶栏对齐） |
| LibraryTab 空态动作 | （无） | `立即同步` |
| PlaylistScreen 顶栏静态标题（`127`/`151`） | `detail?.title ?: "歌单"`（恒显歌单名） | header 可见期：`我的歌单` / `已下载歌单` / `网易云歌单` / `歌单` |
| PlaylistScreen 下载钮（`550`/`598`） | `下载到本机`（可丢图标） | `下载`（图标恒挂；侧栏同） |
| QueueScreen 区段头（`442`） | `Next Up` | `待播` |
| PlayerScreen 顶栏（`506-522`） | （空白） | `正在播放` + 来源副标（`queue.source?.name`） |
| PlayerScreen 已下载钮（`1022-1028`） | `已下载`（走下载回调） | `已下载`（跳下载管理页；cd `已下载，点击查看下载管理`） |
| LyricsScreen 换词源入口（`360-366`） | 裸 BadgeCaptions 图标（cd `手动选择歌词`） | `换词`（Ghost Small；绑定态 pxPrimary + stateDescription） |
| DownloadsScreen 完成行点击（`162`/`186-199`） | `播放已下载曲目` 确认弹窗 | 即点即播（删弹窗） |
| AboutSheet 副标（`53`） | `自托管 MeowSync 服务的 Android 客户端` | `自托管 MeowSync 音乐服务客户端` |
| SettingsScreen TokenDialog（`603`） | 无明文切换 | `显示令牌` / `隐藏令牌`（eye 钮 contentDescription） |
| SettingsScreen OptionDialog（`528`） | `关闭`（Filled confirm） | `取消`（Ghost dismiss） |
| SettingsScreen 退出登录确认（`303`） | `退出登录`（Filled 绿） | `退出登录`（文案不变，`confirmDestructive` 红） |
| SettingsScreen 清除缓存确认（`315`） | `清除`（Filled 绿） | `清除`（文案不变，`confirmDestructive` 红） |
| PlaylistScreen 删除/移除确认（`379`/`394`） | `删除` / `移除`（Filled 绿） | `删除` / `移除`（文案不变，`confirmDestructive` 红） |
| DownloadsScreen 删除确认（`207`） | `删除`（Filled 绿） | `删除`（文案不变，`confirmDestructive` 红） |
| DownloadsScreen 全部取消确认（`179`） | `全部取消`（Filled 绿） | `全部取消`（文案不变，`confirmDestructive` 红） |
| ArchivesTab 删除歌单确认（`199`） | `删除`（Filled 绿） | `删除`（文案不变，`confirmDestructive` 红） |
