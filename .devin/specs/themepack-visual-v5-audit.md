# v5 真机视觉审计报告（规格输入）

> 审计环境：小米 MIX Flip（adb serial `<DEVICE_ID>`），内屏 1080×2340 px，density=3.25，逻辑视口 **332.3dp × 720dp**，激活主题包 `QQ 皮肤 #10006048`，构建版本 = `b1f3a91`（v4 已推送态）。
> 源码权威根：`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/`（下文相对此根给路径）。
> 本文件为 v5 修复批次的**问题清单权威输入**，实施规格须逐项给出修法与验收标准。

---

## #1 MiniPlayer 胶囊：方形封面捅破左半圆 + 内容整体垂直下偏 3.5dp

- 文件：`ui/components/MiniPlayerSlot.kt`、`feature/player/MiniPlayer.kt`
- 现象 A（垂直中心偏下 3.5dp）：`MiniPlayerSlot` 总高 63dp（实测 205px）。胶囊底图 `Spacer` 对外层 Box 应用 `.padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(percent = 50))` → 胶囊区 y=4..59dp（高 55dp，**中心 y=31.5**）。但 `MiniPlayer.kt` 的 56dp 内容 Box 排在顶部 7dp 进度条**下方**（y=7..63dp，**中心 y=35**）。封面/曲名/播放钮相对胶囊背景整体下沉 3.5dp（11.4px）——实测封面距胶囊顶缘 11dp、距底缘仅 4dp。
- 现象 B（方封面捅出左半圆）：v4 将 `TrackCover` 改 `steps = 0`（直角正方形 40×40dp，实测 x=12..52, y=15..55），内容 Row 仅 `padding(horizontal = 12.dp)` 且未随胶囊裁剪。胶囊左半圆圆心 (35.5, 31.5)、半径 R=27.5dp；封面左上角到圆心距离 28.71dp > R、左下角 33.23dp > R → 左上下角（尤其左下角）明显刺出圆弧外。

## #2 首页空状态：副标题被腰斩剩 2px + 滚后「立即同步」按钮被压扁成 8.4dp

- 文件：`feature/home/LibraryTab.kt`、`feature/home/ArchivesTab.kt`（`ui/pixel/PixelText.kt` 内 `PixelEmptyState` 布局亦可动）
- 现象 A：MIX Flip 上 `LazyColumn` 视口 y=576..1886（高 403.08dp）。有「最近播放」时上方占 284.3dp，仅剩 118.8dp；首屏未滚时副标题实测 bounds=[294,1892][786,1894] 只剩 **2px** 高，「立即同步」掉出视口。
- 现象 B（v4 新引入）：`.fillParentMaxHeight(0.46f)` 把空态 item 锁死 185.4dp；而 `PixelEmptyState` 内部 padding 32×2 + 图标 48 + Spacer16 + 标题16 + Spacer6 + 副标题11 + Spacer16 已占 **177dp**，留给按钮只剩 **8.4dp**——滚到底时按钮实测 bounds=[423,1737][657,1764]，被压扁成横穿文字的细缝。
- `ArchivesTab.kt` 同病：`.fillParentMaxHeight(0.5f)` 在视口高 <434dp 设备上同样压扁按钮。
- 修法方向：去掉硬锁高度的 `fillParentMaxHeight(fraction)`，改 `heightIn(min=...)` 或自然高度 + 底部安全间距。

## #3 PlayerScreen/LyricsScreen：顶栏与底栏手势区露底，形成上下全宽壁纸断层

- 文件：`ui/components/AppScaffold.kt`、`feature/player/PlayerScreen.kt`、`feature/player/LyricsScreen.kt`、`feature/player/QueueScreen.kt`
- 现象：Player/Lyrics 内部 Box 实测 bounds=[0,220][1080,2288]，背景为深色 `player_theme_bg`。
  - **顶部断层 y=0..220**：`AppScaffold` 状态栏区（0..105）+ `OfflineBanner`（105..220）在 NavHost 之外、Player/Lyrics 激活时不隐藏不延伸，透出底层亮紫 `main_bg`，在 y=220 形成全宽水平硬切线。
  - **底部断层 y=2288..2340（52px）**：`bottomBarEmpty` 时虽隐藏 MiniPlayerSlot/HomeTabBar 且 Column 透明，但外层 Column **仍保留 `.navigationBarsPadding()`（52px）** → Scaffold 从 NavHost 底部扣 52px，该区域透出 `main_bg` 底部粉色心形波浪，在深色播放页底部形成亮色花边断层。
  - **sheetChrome 释放**：`LyricsScreen`/`QueueScreen` 未调用 `SuppressSheetChrome()`，从 Player 推入 Lyrics 时 `sheetChromeSuppressed` 释放，底栏 `AnimatedVisibility(visible = !sheetActive)` 重新入场（实测底部出现 bounds=[0,2210][1080,2340] 空槽节点）。

## #4 LyricsScreen：v4 新增 pxBg@85% 渐隐带在深色壁纸上形成刺眼亮紫横幅

- 文件：`feature/player/LyricsScreen.kt`
- 现象：v4 挂载顶缘 36dp（bounds=[0,383][1080,539]）与底缘 24dp（bounds=[0,2005][1080,2161]）两个 `pxBg.copy(alpha=0.85f) → Transparent` 渐变 Spacer。qq10006048 下 `pxBg=#F1EDF8` 亮浅紫，而 `lyricsBg`（player_theme_bg + 50% 染层）合成后是深灰 `#8C868F`；顶栏/底栏均透明 → 在 y=402 与 y=2122 处深灰背景突然跳变到 85% 亮浅紫 `#E2DCEB`，形成两条极刺眼的亮色横幅与硬分界线。
- 修法方向：必须对**歌词列表自身**做 alpha 渐隐（`graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)` + `drawWithContent` + `BlendMode.DstIn` 画竖向透明→黑渐变），不得在壁纸上画 pxBg 色带。

## #5 PlayerTopBar：左关闭钮与标题块垂直中心错位 7dp + 主副标题 0dp 行距

- 文件：`feature/player/PlayerScreen.kt`
- 现象：`PlayerTopBar` 高 56dp（y=220..402，中心 y=311）。左侧 ChevronDown `CenterStart`（bounds=[13,233][169,389]，中心 311）。中央 Column `Center` 但文字上方塞 24×4dp 拖柄 + Spacer(10dp)（共 46px），把「正在播放」(y=300..336) 与「最近播放」(y=336..368) 整体下推 → 文字块中心 334，比左箭头低 **7dp（23px）**。且「正在播放」底 336 与「最近播放」顶 336 行距 **0dp**。

## #6 播放页进度条：轨道右端比时间标签短缺 ~20dp，左右不对称

- 文件：`ui/pixel/PixelControls.kt`（PixelSlider）、`ui/pixel/PixelBars.kt`（PixelProgressBar）、`feature/player/PlayerScreen.kt`（点按寻址）
- 现象：时间行 "0:04"(x=91..175) / "4:20"(x=905..989) 左右对齐内容列 x=91..989。当 28dp `seek_thumb` 装饰图激活时，M3 Slider 内部 track 左右各内缩 `thumbWidth/2 = 14dp`；`PixelBars.kt` 的 `totalSegments = max(1, (size.width / stepPx).toInt())` 向下取整再丢末尾余量。
  - 视觉结果：轨道右端在 x≈924 戛然而止，比 "4:20" 右缘 989 **短 ~65px（20dp）**；LyricsScreen 底部全宽 PixelProgressBar 右端同样留白。
  - `PlayerScreen.kt` 点击跳转手势直接 `up.position.x / size.width`（全宽 x=58..1022），未扣 thumb 半径内缩 → 两端定位偏差。

## #7 PlayerTransportRow：5 按钮总宽 280dp 超出内容列 276.3dp → 重叠越界

- 文件：`feature/player/PlayerScreen.kt`
- 现象：MIX Flip 逻辑宽 332.3dp，`CONTENT_H_PADDING=28dp` ×2 → 内容列 **276.3dp（x=91..989）**。运输行固定宽：乱序 48（sizeIn minWidth 放大）+ 上一首 56 + 播放 72 + 下一首 56 + 循环 48 = **280dp > 276.3dp**。`Arrangement.SpaceEvenly` 算出负间距：实测乱序 [91,1800][247,1956]、上一首 [247,1787][429,1969]、播放 [429,1761][663,1995]、下一首 [663,1787][845,1969]、循环 [839,1800][995,1956]——循环与下一首**水平重叠 6px**，右缘 995 **溢出内容列右边界 989 达 6px**。

## #8 主题包公版兜底资产被无差别激活 + 圆形黑胶盘被方形像素切角框裁边

- 文件：`core/themepack/ThemePackParser.kt`、`feature/player/PlayerScreen.kt`
- 现象：`qq10006048` 的 `player_btn_play/pause/pre/next.png`（QQ 默认荧光绿 `#22D59C` 圆钮）、`player_theme_bg.jpg`（深灰模糊图）、`player_cover_default.png`（深灰黑胶圆盘）是皮肤打包工具未替换的**公版模板文件**。v4 全部挂载后：
  - 浅紫库洛米主题下，中间 3 个平滑抗锯齿荧光绿按钮与两侧深紫像素风乱序/循环钮**风格完全割裂**；
  - `PlayerCover` 展示圆形黑胶盘 `player_cover_default.png` 时仍套方形 `PixelCornerShape(steps=3, step=2.dp)` 阶梯描边+硬阴影，圆盘四边紧贴方形框内壁被局部裁切 → 「方形像素阶梯框包着模糊抗锯齿圆盘」冲突。
- 修法方向（供参考，规格可择优）：对已知 QQ 公版模板资源做 **SHA-256 指纹闸**——解析时对候选资产计算摘要，命中已知模板指纹（可从 6048/6190 两包取证：两包字节相同的资产即公版）则跳过该槽并记入 skippedAssets；封面兜底则回落到像素默认封面（无黑胶盘即无圆方冲突）。若保留装饰封面路径，非模板资产仍应正常工作。

## #9 TrackRow：仅当前行挂 28dp 前置槽 → 当前行封面与标题整体右移 28dp

- 文件：`ui/components/TrackRow.kt`（`feature/history/HistoryScreen.kt`、`feature/search/SearchScreen.kt` 传 index=null 的调用方不改或在域 D 微调）
- 现象：`TrackRow` 写法 `if (isCurrent || index != null) { Box(Modifier.width(28.dp), ...) }`。传 index 的页（PlaylistScreen）每行都有 28dp 槽、对齐一致；**index==null 的页（HistoryScreen、SearchScreen 单曲结果）仅 isCurrent 行有槽**：
  - 第1行（雨爱，isCurrent）：封面 x=38dp、曲名 x=96dp；
  - 第2~8行：封面 x=10dp、曲名 x=68dp。
  - 当前行整体右突 **28dp（91px）**，整列左对齐被破坏。

## #10 QueueScreen：透明化停留表面（行/节头/底栏仍不透明）+ 左列不对齐

- 文件：`feature/player/QueueScreen.kt`
- 现象 A（斑马透底）：v4 已把容器改 `Color.Transparent`，但 ①吸顶 `SectionHeader` 仍画 100% `pxBg`；②非当前 `QueueRow` 仍画 100% `pxSurface`；③`QueueFooter` 仍画 100% `pxSurface`；唯独顶栏、isCurrent 行（pxPrimary@8%）、最底 52px 手势区透明 → 只有这三处透出 main_bg，其余全是纯色块。
- 现象 B（左列错位）：`SectionHeader` 标题与 `QueueFooter` 图标 `padding(horizontal=16.dp)` → 左缘 x=52px；`QueueRow` 用 `padding(horizontal=12.dp)` + 20dp 宽居中容器装 14dp 图标 → 图标左缘 x=49px、封面左缘 x=117px，与节头/底栏不共线。

## #11 SearchScreen + PixelTextField：光标劈开占位首字 + 右边距不对称 + imePadding 双重扣高

- 文件：`ui/pixel/PixelControls.kt`（PixelTextField）、`feature/search/SearchScreen.kt`、`ui/components/AppScaffold.kt`（insets 消费）
- 现象 A（光标劈字）：`PixelTextField` 中 `value.isEmpty()` 时占位 `PixelText("搜索歌曲或歌单")` 与 `innerTextField()` 叠在同一 Box (0,0) 起点。自动聚焦时 x=195 的 2dp 紫色光标直接画在「搜」字左偏旁上。
- 现象 B：`SearchInputBar` `padding(end = 4.dp)` → 输入框右缘 x=1067（距屏缘 13px），与上方离线横幅右缘 x=1041（12dp）及下方「热门搜索」左缘 x=52（16dp）均不对齐。
- 现象 C（imePadding 双扣）：`AppScaffold` 底部 MiniPlayerSlot+navigationBarsPadding 已占屏幕底部 257px（y=2083..2340），但未向子 NavHost 下发已消费 insets。键盘弹出（顶缘 y=1381，IME 高 959px）时 `SearchScreen` 的 `.imePadding()` 在 y=2083 基础上又全额减 959 → LazyColumn 底被顶到 **y=1124**（比键盘顶缘还高 257px），LazyColumn 仅剩 722px，空态图标与「输入关键词搜索」被挤压截断。
- 修法方向：AppScaffold 对 NavHost 区域 `consumeWindowInsets`（扣掉 bottomBar 高度），使下游 `imePadding` 只补真实差值（959-257=702）。

## #12 DownloadsScreen：无进行中下载时「全部取消」行仍渲染 → 撑出 106px 空白洞

- 文件：`feature/downloads/DownloadsScreen.kt`
- 现象：`inFlightCount==0`（「已下载 1 首 · 8.6 MB」）时，`PixelProgressBar` 已隐藏，但含红色「全部取消」按钮的第二行 Row **未按 inFlightCount>0 门控**。且 `PixelButton` 强制 `.sizeIn(minWidth=48.dp, minHeight=48.dp)`（156px）→ BatchHeader 卡片（bounds=[39,633][1041,927]）下半部被撑高 156px，文字行下方留出大片空白+一行无意义的「全部取消」。

## #13 底栏装饰图 nav_bg：缩放裁切失真、子页半截蕾丝、HomeTabBar 卸载滞后

- 文件：`ui/components/AppScaffold.kt`、`ui/pixel/PixelEffects.kt`（drawDecorCover）、`ui/nav/MeowSyncNavHost.kt`（卸载时机）
- 现象 A（主页放大过度+锚点失效+撞字）：主页底栏总高 446px（MiniPlayerSlot 205 + HomeTabBar 189 + navBars 52），`nav_bg.png` 750×253。`drawDecorCover` 纵比 446/253=1.763 > 横比 1080/750=1.44 → 按高缩放后 `Alignment.BottomCenter` 在纵向是 **no-op**，左右各裁掉 121px；底部心形波浪正好顶在「我的歌单/已下载」文字（y=2236..2268）与手势条正下方 → 浅底上紫字可读性下降。
- 现象 B（子页蕾丝腰斩）：子页 HomeTabBar 卸载后底栏 257px；`nav_bg` 按宽 1.44× 缩后高 364px，BottomCenter 顶部裁 107px → 正好切在上半部蕾丝花边正中，MiniPlayer 胶囊上方露一截残缺蕾丝锯齿。
- 现象 C（TabBar 卸载滞后遮挡）：`appliedDeltaChrome` 延迟到新页 `RESUMED && navIdle` 后才触发 150ms 退场 → 实测进入 Downloads/Settings 时子页已渲染但 HomeTabBar 仍停留并把子页底部截断（如 Settings「仅 Wi-Fi 下载」在 y=1894 被腰斩）。
- 修法方向（供参考）：nav_bg 改 `ContentScale.FillWidth` + `Alignment.BottomCenter`（按宽缩放，底部蕾丝锚定屏底；主页超高部分顶部透明透出壁纸，属可接受/期望效果）；TabBar 卸载时机改为按目标 route 立即判定，不等 navIdle。

## #14 容器透明化引发转场重影、吸顶色带割裂、全宽分割线穿图

- 文件：`ui/nav/MeowSyncNavHost.kt`、`feature/history/HistoryScreen.kt`、`feature/settings/SettingsScreen.kt`、`feature/downloads/DownloadsScreen.kt`（以及其它子页全宽 PixelDivider 处）
- 现象 ①（转场双影）：子页 `Scaffold(Transparent)` 后，`fadeIn+fadeOut` 交叉淡化期间新旧两页文字/卡片在透明底上叠印（HistoryScreen 截图实锤）。
- 现象 ②（HistoryScreen 吸顶节头色带）：`SectionHeader("今天")` 仍 `.background(pxBg)` 实心+全宽 `PixelDivider` → 在透明页壁纸上切出 y=402..470 纯色遮挡带。
- 现象 ③（全宽分割线穿插画）：Settings/Downloads 等列表中多条 x=0..1080 全宽 1dp `PixelDivider` 直接横穿 main_bg 插画图案。
- 修法方向：转场改「滑入覆盖式」（slideInHorizontally + fadeIn 短时长，新页盖旧页而非原地双淡）；吸顶节头与底栏改透明/半透处理；全宽分割线统一加 startIndent 或在壁纸态弱化。

## #15 全局水平边距（16/12/8dp 混用）与双行文本 0dp 行距系统性不对齐

- 明细：
  1. **首页 HomeSectionHeader**：`feature/home/HomeScreen.kt`「我的歌单」标题（y=1375..1427）与副标题（y=1427..1459）在 y=1427 处 **0dp 紧贴**；右侧按钮越界；标题左缘 x=52（16dp）而下方列表行封面左缘 x=39（12dp）错位 4dp。
  2. **ArchivesTab「导入」按钮**：`feature/home/ArchivesTab.kt` `padding(end=8.dp)` → 右缘 x=1047，比 QuickActionsRow 右缘（padding 16dp → x=1028）外突 **6dp（19px）**。
  3. **AboutSheet**：`feature/settings/AboutSheet.kt` 标题/副标题/分组标题 `padding(horizontal=16.dp)`（左缘 x=52），下方无前置图标 `PixelSettingTile` 用 `padding(horizontal=12.dp)`（左缘 x=39）→ 条目比标题左突 **4dp**。
  4. **ThemePackSheet**：`feature/settings/ThemePackSheet.kt` 标题/说明/「导入主题包」按钮左缘 x=52（16dp）；`ThemePackRow` `padding(horizontal=8.dp)` + 48dp 触控盒内居中 18dp PixelRadio → 单选框左缘 x=75（23dp），比标题右缩 **7dp**。
  5. **双行文本 0dp 行距**：`LyricsScreen.kt` LyricsTopBar「雨爱」(y=270..320)/「杨丞琳」(y=320..352) 行距 0；`MiniPlayer.kt`、`TrackRow.kt`、`QueueScreen.kt` QueueRow 曲名/艺人同样未加 `Spacer(2.dp)`。

---

## 附录：#8 公版资产取证（CTO 实测，已核实）

对 `%TEMP%/qqmusic-theme/10006048.zip` 与 `10006190.zip` 解包（外层 zip 套内层 `skin.zip`，资产在 `res/drawable-xhdpi/`）逐字节 SHA-256 比对：

**跨包字节完全相同（公版模板实锤，建议入闸）：**

| 资产 | SHA-256（全量） |
|---|---|
| player_btn_play_normal.png | `af44a94c6fc6cd366c9880735080e04ead99a2618fa4e4afd0274ad6fc70b6fa` |
| player_btn_pause_normal.png | `ea07465324639b3ee0afd0b4d47222d543f7251ad409249f7d42ec10d3a8f867` |
| player_btn_pre_normal.png | `235dc2d6ffe3cee3572ec00c144ed97af9ae9b1672cc8d74c98f29cc420d60cc` |
| player_btn_pre_pressed.png | `62f20c212f116f19d0065a03f0eb051bbd342c633a26d54b9a8fa9649b59ae5f` |
| player_btn_next_normal.png | `b3e1a29cafd13217c5663d5b264b50ab0eb868be9e8073d1ac800312651d8955` |
| player_btn_next_pressed.png | `c9efbe6d7cd361ab0ffead8b9926fd97c91abb5956ed61f30e97012b47934a3b` |
| player_progress_thumb.png | `a2c7804f0fcf73a289cc4e3561bb9adb73f1d1bd7c6c811ddd2c7abdb8003c52` |
| player_albumcover_default.png | `da3490f40f69f850765bf3cb49aca86d365591e4b99ebae3f135c73af848cf59` |
| player_albumcover_bg.png | `358604390fe0ab694a4e017b877848b1833305f1d8d4321145998d7f0d469d4b` |
| player_theme_bg.jpg | `1135eab4596d1d4a00beec66797ccfc60563074ef43b5684a829d0cf35d213c0` |
| player_theme_lyric_bg.jpg | `1022f28fad99b0751494692dd799741a38b9bd08f082d08ea30ace391aeadb30` |

**跨包不同（真定制资产，不得误闸）：** `main_bg.png`、`skin_mini_player_bg.9.png`、`skin_minibar_bg.9.png`、`minibar_album_default.png`、`player_seekbar_playback_thumb.png`（6048/6190 各异且每包内还有两个密度副本指纹不同——`player_seekbar_thumb` 槽务必保留）。

**裁决建议**：`player_btn_*`（normal+pressed 全形态）、`player_progress_thumb`、`player_albumcover_*` 入闸（视觉割裂实害）；`player_theme_bg`/`player_theme_lyric_bg` **不入闸**——中性深灰模糊底是 QQ 未定制时的通用兜底（观感正常），闸掉会退回封面马赛克（v3 之前旧行为）。规格工程师可复核此裁决。

## 全局约束（v4 教训沿用）

- 禁用 `Modifier.paint` 做装饰（曾致测量回归）；装饰只走 `clip` / `drawBehind` / `clipToBounds` / `drawWithContent` 路径。
- 所有皮肤资产消费必须 `AsyncImagePainter.State.Success` 门控，缺失/加载中/出错一律回落既有像素样式。
- commonMain 为 Android/iOS 共享代码，不得引入 Android-only API。
- 触控目标 ≥48dp；语义（Role/contentDescription）不可丢。
- 任何尺寸假设不得绑定单一机型——332.3dp 是窄机代表，修法须对更宽屏同样成立。
