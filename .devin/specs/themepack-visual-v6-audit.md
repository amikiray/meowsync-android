# MeowSync v6 视觉巡检报告（真机采集）

设备：Xiaomi MIX Flip `<DEVICE_ID>`（1080×2340，density 3.25，屏宽 332.3dp）
基线：`b631e2d`（v5 全部收口 + OfflineBanner 两次修复后）
覆盖：默认像素主题 / QQ 皮肤 #10006048 / QQ 皮肤 #10006190 全页面逐屏截图 + uiautomator 布局树复核。

## 前次 15 项问题的修复核验结果（参考）

| 编号 | 问题简述 | 状态 | 实机核验结论 |
|---|---|---|---|
| #1 | MiniPlayer 内容偏下、左角探出胶囊、全屏页底栏残留白边 | ⚠️ 部分修复（有回归） | 槽高 63→56dp 内容已垂直居中，全屏 Sheet 页底部 16dp 白边已消除；但 `start = 20.dp` 未门控导致像素主题下左偏 8dp，且底栏 `nav_bg` 改动引入严重回归（问题 2）。 |
| #2 | HomeScreen 空状态高度坍缩压扁「立即同步」按钮 | ⚠️ 部分修复 | `.heightIn(min = 200.dp)` 修复了按钮被压成 55px 细条的问题；但首屏未滚动时按钮仍卡在 y=1917 底栏边界被截断（问题 8）。 |
| #3 | OfflineBanner 叠层遮挡顶栏与状态栏 | ⚠️ 部分修复（有回归） | 改流内 Column 后不再遮挡普通页 PixelTopBar；但在全屏播放页/歌词页未隐藏，导致深灰模糊背景上方顶着 220px 亮色壁纸块，且状态栏未染色（问题 3）。 |
| #4 | LyricsScreen 上下遮罩在亮色主题包下呈紫色雾带 | ✅ 已修复 | Offscreen + DstIn 擦除 alpha，紫雾消除。 |
| #5 | PlayerTopBar 拖拽条把「正在播放」下推，与左箭头不居中 | ✅ 已修复 | 顶锚拖拽条拆分后中心误差仅 0.5px。 |
| #6 | PixelSlider 圆形 seek_thumb 上下被裁成扁桶且间距失衡 | ✅ 已修复 | 移除 `.height(22.dp)` 并补 4dp 间距，圆球完整。 |
| #7 | PlayerTransportRow 五键总宽超窄屏宽导致负间距重叠 | ✅ 已修复 | 268dp ≤ 276.3dp，间距为正。 |
| #8 | 含 mini_pendant 主题包下 MiniPlayer 左边缘被裁 12dp | ✅ 已修复 | 移除左内缩后胶囊完整对称。 |
| #9 | TrackRow 在 `index == null` 且播放中时右跳 28dp | ⚠️ 部分修复（有副作用） | 常设 28dp 槽消除了同行跳动，但在无序号页造成 28dp 空白缩进（问题 6）。 |
| #10 | QueueScreen 实心底块挡壁纸、12/16dp 混用、图标右偏 3dp | ❌ 引入严重回归 | 非当前行改 Transparent 后透出 SwipeToDismissBox 红色底衬与垃圾桶图标，与紫色 ⋮ 重叠（问题 1）。 |
| #11 | SearchScreen 键盘弹出时 MiniPlayer 遮挡 + 光标压字 + 16dp 左偏 | ✅ 已修复 | IME 收起 MiniPlayer、占位字让位、左缘 12dp。 |
| #12 | DownloadsScreen 汇总卡 48dp 空洞与「全部取消」常亮 | ✅ 已修复 | 按需渲染操作行。 |
| #13 | SettingsScreen/DownloadsScreen PixelSwitch 右边距 16dp | ✅ 已修复 | 统一 12dp。 |
| #14 | HistoryScreen/AboutSheet 左边距 16dp vs 12dp | ✅ 已修复 | 统一 12dp。 |
| #15 | ThemePackSheet 单选框左缘 3dp vs 标题 16dp | ✅ 已修复 | 对齐 16dp。 |

---

## v6 问题清单（9 项，P0×2 / P1×3 / P2×3 / P3×1）

### 问题 1 [P0 严重回归]：QueueScreen 非当前行 Transparent 透出 SwipeToDismissBox 红色底衬与垃圾桶图标，与紫色 ⋮ 完全重叠
- **文件**：`feature/player/QueueScreen.kt:696-728`
- **现象**：「队列」分节下所有非当前行背景染成半透明暗红 `pxError@0.18`；每行右侧紫色 MoreVertical `⋮` 底下叠印鲜红 Trash 图标，两图标压在一起。
- **根因**：`SwipeToDismissBox.backgroundContent`（L699-713）只要 `!isCurrent` 就无条件渲染红底+Trash；v5 把非当前行前景改 `Color.Transparent`（L726）后，静止未滑动时底层红底垃圾桶直接透出。
- **建议**：backgroundContent 加滑动激活门控——仅当 `dismissState.dismissDirection != Settled || dismissState.targetValue != Settled` 时渲染。

### 问题 2 [P0 严重回归]：外层底栏 Column 用 fitWidth+BottomCenter 渲 nav_bg，首页蕾丝边横穿 MiniPlayer/TabBar 交界，非首页子页 nav_bg 被腰斩
- **文件**：`ui/components/AppScaffold.kt:306-376`、`ui/components/MiniPlayerSlot.kt:80-101`
- **现象**：
  1. 首页（MiniPlayer+HomeTabBar 同场，底栏总高 130dp/423px，y=1917..2340）：6048 的 `skin_tabbar_bg` 按宽缩放到 ~260px 高、BottomCenter 锚底边后，顶部白色波浪蕾丝边恰停在 y≈2080——撞上 MiniPlayer 胶囊下沿又横穿库洛米 Tab 图标顶部。
  2. 非首页子页（无 HomeTabBar，底栏 72dp/234px）：外层 Column 仍绘制 TabBar 专用 nav_bg——6048 下 260px 高的图在 y=2106 被 clipToBounds 削掉顶部 ~26px 蕾丝且 MiniPlayer 叠在 TabBar 心形底图上；6190 下形成横贯全屏深粉硬切边，并把 MiniPlayer 右上角探出的 mini_pendant（bounds=[774,2061][1034,2217]）在 y=2106 拦腰切成上下两种背景色。
- **根因**：QQ `skin_tabbar_bg` 语义=底部 TabBar 栏背景；MiniPlayer 是悬浮在 main_bg 上的独立胶囊。
- **建议**：
  1. nav_bg 从包 MiniPlayerSlot+HomeTabBar 的外层 Column 下移到 HomeTabBar 区域（或仅 `appliedDeltaChrome` 显示 TabBar 时绘制），MiniPlayerSlot 在 capsule!=null 时背部透明透出 main_bg（pendant 上探与胶囊圆角外围同一张壁纸、零色差零截断）；
  2. HomeTabBar 含手势区高 58+16=74dp(240px)，nav_bg 按宽缩放略高（~80dp）——不应 clipToBounds 腰斩顶部蕾丝，允许透明蕾丝边自然向上溢出或对该区用 ContentScale.FillBounds。

### 问题 3 [P1 回归/未修彻底]：OfflineBanner 在全屏 Sheet 页未隐藏致 220px 亮壁纸块割裂；普通页状态栏未染底色
- **文件**：`AppScaffold.kt:423-449`、`AppScaffold.kt:520-528`
- **现象**：
  1. 全屏 Sheet（Player/Lyrics）：离线时 banner 占 y=0..220（状态栏 0..105+横幅 105..220）把 NavHost 推到 y=220..2340；屏顶 0..220 露出壳层浅紫亮 main_bg，与 Player/Lyrics 深灰模糊封面背景在 y=220 形成刺眼亮暗断层（还可见被截断的半颗壁纸心形）。
  2. 普通页状态栏分色：`statusBarsPadding` 写在 banner 外部（warn bg 之前），导致状态栏 0..105 无底色、105..220 琥珀条、220..402 顶栏——深色主题下形成「黑绿扫描线→琥珀条→深绿顶栏」三层夹心。
- **建议**：
  1. banner 挂载与 consume 门控改 `if (!reachable && !sheetActive)`——Sheet 页在场时不挂壳层 banner，播放页/歌词页背景铺满整屏；
  2. `.statusBarsPadding()` 移入 OfflineBanner 内部 `.background(pxWarn@0.10)` 之后、`.padding(12,6)` 之前——状态栏与提示条共享统一底色。

### 问题 4 [P1 视觉缺陷]：PlayerScreen 曲目无专辑名时副标题末尾残留悬空 " · "
- **文件**：`feature/player/PlayerScreen.kt:992`
- **现象**：`"DYYL. · "` 末尾悬空中点，艺人名视觉重心偏左。
- **修复**：`track.artistsText + (track.albumName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")`（对齐 TrackRow.kt:60 的 takeIf{isNotBlank} 过滤）。

### 问题 5 [P1 对齐与视觉缺陷]：MiniPlayer 6190 下顶部进度条在屏中 x≈586px 断头，与挂件间留 ~77dp 空白
- **文件**：`feature/player/MiniPlayer.kt:172-185`、`MiniPlayer.kt:222-233`
- **现象**：胶囊顶部分段进度条从 x=124px 起仅画到 x≈586px 截断；mini_pendant 可见图案（音符/星星/兔子）从 x≈835px 才开始——x=586..835 约 250px/77dp 胶囊平顶区空无一物，像进度条坏了一半。
- **根因**：`skin_mini_player_pendant.png` 源图 260×40 但左半幅全透明；L178 按完整画布宽高比算出 pendantWidthDp=130dp → pendantEnd=14+130+8=152dp(494px)，砍掉右半条进度线。挂件 Image（L420）在 Box 末子天然绘于进度条之上。
- **建议**：PixelProgressBar 右侧内缩恢复与左侧对称 38dp（或仅让实际可见图案宽 ~76dp），消中部断档。

### 问题 6 [P2 对齐缺陷]：TrackRow 无条件常设 28dp 前置槽，index==null 的无序号列表全列封面相对节头右缩 28dp
- **文件**：`ui/components/TrackRow.kt:70-89`
- **现象**：HistoryScreen/SearchScreen 所有行 index 恒 null，常设 28dp 槽使封面左缘退到 x=124px(40dp)，与节头 x=39px(12dp) 间产生 91px 空白槽。
- **建议**：仅 `index != null` 时渲染 28dp 前置槽（isCurrent 替序号，零跳动）；`index == null` 时不设槽（封面贴齐 12dp），isCurrent 时 Waveform 指示器叠绘在 TrackCover 中心（半透暗罩+波形图标）或置标题左侧/行尾。

### 问题 7 [P2 对齐缺陷]：MiniPlayer `start = 20.dp` 未按 capsuleActive 门控，像素主题下封面左缘比全站 12dp 基准右偏 8dp
- **文件**：`MiniPlayer.kt:255`
- **现象**：内置像素主题（capsuleActive==false）下通栏矩形仍 `padding(start=20, end=12)`，封面左缘 65px vs 页面 39px，左右内边距不对称。
- **修复**：`.padding(start = if (capsuleActive) 20.dp else 12.dp, end = 12.dp)`。

### 问题 8 [P2 首屏布局缺陷]：HomeScreen(LibraryTab) 首屏未滚动时 EmptyState「立即同步」按钮仍被底栏截断（像素主题下完全掉出首屏）
- **文件**：`feature/home/LibraryTab.kt:197-207`、`ui/pixel/PixelSurface.kt:183-232`
- **现象**：LibraryTab 上半部占 y=402..1495(336dp)，空态首屏剩余高仅 422px(130dp)；EmptyState 总高约 220dp(715px)，按钮 y=1784..1940 跨底栏上沿被削底框；像素主题下 SyncControlStrip 多一行警告使按钮完全掉到 y=1917 下不可见。
- **建议**：EmptyState padding `vertical 32→12.dp`，内部图标/按钮前 16/20dp 间距收紧 8/12dp；LibraryTab L206 `heightIn(min=200.dp)` 下调 140dp 或移除固定下限。

### 问题 9 [P3 细节排版]：三处双行列表项主副标题 0dp 紧贴，未对齐 2dp 行距规范
- **文件**：
  1. `ThemePackSheet.kt:153-180` ThemePackRow 主副标题 0px；
  2. `DownloadsScreen.kt:346-361` DownloadRow 曲名与艺人/大小 0px；
  3. `PixelSurface.kt:107-132` PixelSettingTile 副标题换行时 0px。
- **建议**：三处 Column 主副标题间统一 `Spacer(Modifier.height(2.dp))`（对齐 v5 C-11 PixelListItem/QueueRow）。
