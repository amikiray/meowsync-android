# 规格：主题包视觉修复 v5（15 项真机审计缺陷收口）

状态：实施规格（候选稿 B）。输入权威 = `.devin/specs/themepack-visual-v5-audit.md`
（MIX Flip 1080×2340、density=3.25、逻辑视口 332.3×720dp、激活包 qq10006048 实测）。
与 v4/v3 冲突处以本文为裁决。全部改动在 commonMain，iOS 零接线跟随。

**锚点约定**：所有落点以「文件 + 符号/注释锚」定位（内容锚），不给行号。
实现时以锚文本在文件内搜索定位；同一文件内同名符号不止一处时用上下文区分。

**沿用纪律**（v4 教训）：
- 禁用 `Modifier.paint`；装饰绘制只走 `clip` / `clipToBounds().drawBehind` / `drawWithContent`。
- 所有皮肤资产消费恒 `AsyncImagePainter.State.Success` 门控；路径存在 ≠ 激活。
- 触控目标 ≥48dp；Role/contentDescription 不丢；commonMain 不引 Android-only API。
- 尺寸假设不绑定单一机型（332.3dp 仅为窄机代表）。

---

## 0. 缺陷→修复对照（编号 = 审计报告）

| # | 缺陷 | 修复决策 | 落点域 |
|---|---|---|---|
| 1 | MiniPlayer 内容整体低 3.5dp（进度条 7dp 在流内下推内容）+ 方封面左角捅出胶囊左半圆 | 进度条移出 Column 流改 Box 顶层叠加；内容 Box `.align(Center)`（槽高 63→56，中心对齐 28dp）；内容行 `padding(horizontal=12)` → `padding(start=18, end=12)`（圆弦数学：帽心 (35.5,28) R=27.5，封面 y=8..48 → dy=20 → x_min=16.63，18 留余量） | C（MiniPlayer） |
| 2 | `fillParentMaxHeight(0.46f/0.5f)` 硬锁空态高 → 按钮压成 8.4dp | 删除分数锁高 → `.fillParentMaxWidth().heightIn(min = 200.dp)`（同文件网格分支既有惯例） | E（LibraryTab/ArchivesTab） |
| 3 | 顶 y=0..220 与底 y=2288..2340 亮壁纸断层；lyrics/queue 漏 `SuppressSheetChrome` | **常驻 edge-to-edge（D-9 反转，见 C-1）**：外层 Scaffold `contentWindowInsets=0` 永久置零，inset 所有权下放各条栏自持；底栏 `navigationBarsPadding` 改为 `!sheetActive` 条件；`LocalSheetChromeSuppressed` 改 Set 语义（C-4）；Lyrics/Queue 补 `SuppressSheetChrome()` | B/C/D/E 协同 |
| 4 | lyrics 顶/底 pxBg@85% 渐隐带在深色壁纸上成刺眼亮紫横幅 | 删两条渐变 Spacer；改对**词列表自身**做 DstIn 边缘渐隐（`graphicsLayer(Offscreen)+drawWithContent`） | D |
| 5 | PlayerTopBar 拖柄+Spacer(10) 把文字块压偏中心 7dp；主副题 0dp 行距 | 拖柄移出居中 Column → `align(TopCenter).padding(top=5.dp)` 独立叠加；标题/副题间加 `Spacer(2.dp)` | D |
| 6 | seek 轨道两端比时间标签短 ~20dp（M3 thumb 内缩 + 段数 floor 丢尾）；点按 x/w 未扣内缩 | PixelSlider 重构：thumb 槽发 1dp 占位 → 轨道通栏满宽；可视 thumb 改覆盖层按 `f·(w−thumbW)` 定位（与 M3 自身公式同源）；`resolveSegments` floor→ceil + `drawSegments` 每段右缘 clamp `size.width`。SeekBar 点按公式 `x/w` **不变**（轨道=满宽后即正确） | B（PixelControls） |
| 7 | 运输行 48+56+72+56+48=280 > 内容列 276.3dp → SpaceEvenly 负间距重叠越界 | 收钮尺寸：prev/next 盒 56→52（decor 图 44→40）、play/pause 盒 72→68（decor 图 64→60）→ 合计 268 ≤ 276.3 | D |
| 8 | QQ 公版模板件（荧光绿钮/黑胶盘）被无差别激活；圆盘套方形像素框 | Parser 发射环加 **SHA-256 公版指纹闸**（C-8 指纹表）；命中即整槽不发且记 skippedAssets；旧快照在 Store 载入侧同指纹过滤。封面兜底回落像素 Music 图标（闸掉黑胶盘即消圆方冲突，CoverImage 不改） | A |
| 9 | TrackRow 28dp 前置槽仅当前行挂 → 当前行整体右突 28dp | 槽位常设：`Box(Modifier.width(28.dp))` 无条件挂载，内容仍按 isCurrent/index 取舍 | C |
| 10 | queue 斑马透底（节头/行/底栏不透明）+ 左列三处不对齐 | SectionHeader `pxBg`→`pxBg@0.85` scrim；QueueRow 非当前行 `pxSurface`→`Color.Transparent`；QueueFooter `pxSurface`→`pxSurface@0.85`；行 `padding(horizontal=12)`→`16` 且 20dp 指示槽 `Center`→`CenterStart`（图标左缘=节头/底栏 16dp 约定） | D |
| 11 | 光标劈开占位首字；搜索条右缘不对称；imePadding 双扣 257px | 占位字 `padding(start = if (focused) 2.dp else 0.dp)`；SearchBarRow `padding(end=4)`→`end=12`；AppScaffold 内容 Row 加 `.consumeWindowInsets(padding)`（下游 imePadding 只补真实差值） | B/E/C |
| 12 | inFlight=0 时「全部取消」行仍渲 → 卡内 106px 空洞 | DownloadsSummary 动作行闸 `showRetry \|\| inFlight > 0`；「全部取消」钮闸 `inFlight > 0`（`cancelAllEnabled` 参数删——inFlight>0 蕴含 rows 非空） | E |
| 13 | nav_bg Cover 过裁失真/子页蕾丝腰斩；TabBar 卸载滞后遮子页底 | `paintDecorBackground` 增 `fitWidth`（scale=`dstW/cw`），nav_bg 调用点传 true（底缘锚定、超高顶部透明透壁纸）；`appliedDeltaChrome` 拆语义——卸载即时、挂载仍 navIdle 闸（C-5） | B/C |
| 14 | 透明容器 → 转场双页叠影；吸顶节头纯色带；全宽分割线穿插画 | NavHost 全局转场改滑入覆盖式（enter=slideInHorizontally{it/4}+fadeIn(160)，popExit 对称）——player/queue/lyrics 目的地级覆盖不动；HistoryScreen SectionHeader `pxBg`→`pxBg@0.85`；`PixelDivider` 内建壁纸态弱化（`mainBgPath!=null` → α×0.45，B 域统一收口各屏全宽线） | C/E/B |
| 15 | 全局 16/12/8 横缘混用 + 双行文本 0dp 行距 | 页级内容横缘统一 12dp（HomeSectionHeader 调用点 start16/end8→12/12、QuickActionsRow 16→12、ArchivesTab「导入」end8→12、AboutSheet 16→12）；ThemePackRow `padding(horizontal=8)`→`padding(start=1,end=12)`（48dp 触控盒贴边→字形左缘=16=本 sheet 标题约定）；双行行距：HomeSectionHeader/LyricsTopBar/MiniPlayer/QueueRow 各加 `Spacer(2.dp)`（TrackRow 经 PixelListItem 已带 2dp——审计该项不需改） | E/D/C |

---

## 1. 跨域契约 `[canonical]`（先落地此节，各域照表对齐）

### C-1 常驻 edge-to-edge（D-9 反转）[canonical]

`AppScaffold` 的 `Scaffold` 加 **`contentWindowInsets = WindowInsets(0, 0, 0, 0)`——永久**。
inset 消费不再由壳层包办：各屏顶栏/底栏自持（C-2/C-3）。选此模型而非「按路由门控
insets」，因为门控值在 push/pop 转场首帧翻转 → 两端页面瞬时上下跳变（实测同类
闪变曾由 navIdle 闸修过一次）；常驻 0 无任何翻转点，转场全程位置守恒。

- 底槽 `Column`（锚：`AppScaffold` bottomBar lambda 内 `Modifier.fillMaxWidth().then(when {…}).navigationBarsPadding()` 链尾）：
  `.navigationBarsPadding()` → `.then(if (!sheetActive) Modifier.navigationBarsPadding() else Modifier)`。
  `sheetActive` 变量已在该 lambda 顶部就位（锚：`val sheetActive = sheetChromeSuppressed.value != null`——
  注意按 C-4 改判 `isNotEmpty()`）。sheet 在场时底栏槽裸高≈0 → NavHost 内容直通屏底，
  player/queue/lyrics 壁纸铺满手势区；非 sheet 路由（含「子页 + 空队列」空壳底槽）
  navPadding 保留 = 现状不回归。
- 内容区 `Row`（锚：`Modifier.fillMaxSize().padding(padding)`）追加
  `.consumeWindowInsets(padding)`（import `androidx.compose.foundation.layout.consumeWindowInsets`）
  ——下游 `imePadding`/`navigationBarsPadding` 只补真实差值（#11-C）。
- `OfflineBanner`（锚：内容 `Column` 首子节点 `if (!reachable) OfflineBanner()`）：
  改**叠层**——内层 `Column` 换 `Box(Modifier.weight(1f).fillMaxHeight())`，
  `MeowSyncNavHost(modifier = Modifier.fillMaxSize())`，banner 作
  `Modifier.align(Alignment.TopCenter).fillMaxWidth()` 兄弟叠加、**不加任何
  statusBarsPadding**（28dp 细条盖在各屏顶栏自持的状态栏垫上——系统状态图标画
  在其上可接受；sheet 屏同形覆盖不另门控）。全路由一致、无翻转。

### C-2 顶栏自持 `statusBars` 内边距 [canonical]

外层 inset 置零后，各条栏按「谁的底图谁垫」规则自持：

| 构件/调用点 | 文件 | 改法 |
|---|---|---|
| `PixelTopBar`（默认） | PixelBars.kt（B） | `windowInsets` 默认 `WindowInsets(0,0,0,0)` → `WindowInsets.statusBars`（import `androidx.compose.foundation.layout.statusBars`）；`windowInsetsPadding` 保持在 Row 上——bg 在 Column，状态区仍被 pxSurface/透明底覆盖 |
| HomeScreen `PixelTopBar` 调用点 | HomeScreen.kt（E） | 删显式实参 `windowInsets = WindowInsets(0)`（其余调用点未传参，自动吃新默认） |
| `SearchBarRow` | SearchScreen.kt（E） | 外 Column 链 `.background(…)` 后插 `.statusBarsPadding()` |
| `LyricsTopBar` | LyricsScreen.kt（D） | 外 Column 链 `.background(if (decorActive) Transparent else pxSurface)` 后插 `.statusBarsPadding()` |
| `PlayerTopBar` | PlayerScreen.kt（D） | 外 Box 链 `.fillMaxWidth().statusBarsPadding().height(56.dp)` |
| `PixelNavRail` | PixelBars.kt（B） | Column 链 `.drawBehind{右边线}` 与 `.padding(top=8, end=2)` 之间插 `.statusBarsPadding()` |
| Onboarding/Login 浮动返回钮 | OnboardingScreen.kt、LoginScreen.kt（E） | `PixelIconButton` 的 `.align(TopStart)` 后插 `.statusBarsPadding()`，并把「无需 statusBarsPadding——AppScaffold 已消费」注释改述为「壳层常驻 0-inset，控件自持」 |

### C-3 底栏/底条自持 `navigationBars` 内边距 [canonical]

外层 `consumeWindowInsets(padding)` 后，下游 `navigationBars` 已被底槽消耗——
仅 sheet 路由（底槽空、消耗≈0）下的内层 inset 仍有效：

| 构件 | 文件 | 改法 |
|---|---|---|
| PlayerScreen 内层 `Scaffold` | PlayerScreen.kt（D） | `contentWindowInsets = WindowInsets(0,0,0,0)` → `WindowInsets.navigationBars`（import `navigationBars`）——内容列坐上手势区上缘，外层壁纸仍全出血 |
| LyricsScreen `bottomBar` Column | LyricsScreen.kt（D） | `.background(…)` 后链尾加 `.navigationBarsPadding()`（bg 覆盖手势区=QQ 同款） |
| `QueueFooter` Column | QueueScreen.kt（D） | `.background(pxSurface@0.85)` 后链尾加 `.navigationBarsPadding()` |
| `PixelSnackbarHost` | PixelBars.kt（B） | `modifier.padding(12.dp)` → `modifier.navigationBarsPadding().padding(12.dp)`（非 sheet 路由下游 navBars 已被消耗=0，天然不双垫；sheet 路由上浮手势区之上。AppScaffold 顶层 snackbar 会额外浮高 52px——接受，QA 复核观感） |

### C-4 `LocalSheetChromeSuppressed` 改集合语义 [canonical]

现状令牌 `MutableState<Any?>` 是单持有者——嵌套 sheet 场景（player 上再压
queue/lyrics，且 queue/lyrics 退场时 player 已重组回来）会丢旧持有者。
改 **`MutableState<Set<Any>>`**：

```kotlin
internal val LocalSheetChromeSuppressed =
    compositionLocalOf<MutableState<Set<Any>>?> { null }

// AppScaffold：val sheetChromeSuppressed = remember { mutableStateOf(emptySet<Any>()) }
// sheetActive = sheetChromeSuppressed.value.isNotEmpty()   // 两处（bottomBar lambda + content lambda）

@Composable
internal fun SuppressSheetChrome() {
    val chromeSuppressed = LocalSheetChromeSuppressed.current
    val token = remember { Any() }
    DisposableEffect(chromeSuppressed, token) {
        chromeSuppressed?.value = chromeSuppressed.value + token
        onDispose { chromeSuppressed?.value = chromeSuppressed.value - token }
    }
}
```

`LyricsScreen`（锚：`BackHandler { nav.popOrHome() }` 附近）与 `QueueScreen`（同位）
各补一行 `SuppressSheetChrome()`（import `…ui.components.SuppressSheetChrome`）——
KDoc 同步改述集合语义。

### C-5 `appliedDeltaChrome` 拆分语义（卸载即时/挂载延迟）[canonical]

锚：`LaunchedEffect(wantDeltaChrome, navIdle) { if (navIdle && …RESUMED) appliedDeltaChrome = wantDeltaChrome }`。
改为：

```kotlin
LaunchedEffect(wantDeltaChrome, navIdle) {
    val resumed = navIdle &&
        backStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
    appliedDeltaChrome =
        (wantDeltaChrome.first && resumed) to (wantDeltaChrome.second && resumed)
}
```

卸载（want→false）**当帧生效**——TabBar/NavRail 的 150ms shrink 与导航滑入并行
跑完，不再等 RESUMED（修 #13-C 遮挡）；挂载仍等 RESUMED（保住当初防骤变收益）。
进入子页时 MiniPlayer 保持顶锚、TabBar 收缩平滑下沉，无单帧跳变。

### C-6 `paintDecorBackground` / `drawDecorCover` 增 `fitWidth` [canonical]

`PixelEffects.kt`（B）：

```kotlin
fun Modifier.paintDecorBackground(
    painter: Painter,
    anchor: Alignment = Alignment.Center,
    ninePatch: Boolean = false,
    fitWidth: Boolean = false,          // 新增：true → 按宽缩放（高随纵横比），
                                        // false → 原 Cover（max 比例）
): Modifier

// drawDecorCover 内：
val scale = if (fitWidth) size.width / cw
            else maxOf(size.width / cw, size.height / ch)
```

其余（anchor 落位、contentInset 剥 .9 引导环、内禀非有限兜底 `painter.draw(size)`）
不变。`fitWidth` 下图像矮于目标时顶缘留空——由调用方底色兜底。

AppScaffold 调用点（锚：bottomBar Column `navBg != null ->` 分支）：nav_bg 传
`anchor = Alignment.BottomCenter, fitWidth = true`——750×253 按宽 1.44× 缩至
1080×364：主页底槽 446px 时顶部 82px 透明透壁纸（期望效果），子页 257px 时
只裁图顶缘 107px（蕾丝底缘锚定屏底不腰斩）。胶囊槽（`mini_player_bg`）不传、
仍走 Cover。

### C-7 `PixelSlider` 零宽 thumb + 覆盖层 thumb [canonical]

`PixelControls.kt`（B）。M3 Slider 的 thumb 槽内缩轨道 `thumbW/2` 是 #6 根因——
占位 thumb 后轨道=满宽、分段轨与时间标签行端点对齐：

```kotlin
Box(modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
    val thumbPainter = …seekThumbPath 预筛 Success…（逻辑原样搬入）
    val thumbW = if (thumbActive) 22.dp else 10.dp
    Slider(
        …参数原样…,
        modifier = Modifier.fillMaxWidth(),
        thumb = { Spacer(Modifier.size(1.dp)) },        // 1px 占位 → 轨道≈满宽
        track = { state -> Canvas(…分段轨原样…) },       // 仅受益于 C-8 clamp
    )
    // 覆盖层可视 thumb：与 M3 内部 thumbCenter = f·(w−t)+t/2 同公式
    BoxWithConstraints(Modifier.matchParentSize()) {
        val x = with(LocalDensity) { ((maxWidth - thumbW).toPx() * f).roundToInt() }
        Box(Modifier.offset { IntOffset(x, 0) }.size(thumbW, 22.dp)) {
            thumbActive → Image(22dp, Fit)；否则 10×22 pixelFrame 块（原两分支原样）
        }
    }
}
```

- `f = (value − valueRange.start) / (endInclusive − start)` coerce 0..1（与 track lambda 内现式同口径）。
- ≥48dp 触控由外层 `heightIn(min = 48.dp)` 兜底（M3 minInteractive 防御双保险）。
- `SeekBar` 点按公式 `up.position.x / size.width` **保持不动**——轨道满宽后即正确。
- 手势/语义/无障碍全继承 M3 Slider 本体，覆盖层 thumb 纯视觉（`contentDescription=null`）。

### C-8 `resolveSegments`/`drawSegments` 右缘收口 [canonical]

`PixelControls.kt`（B）：

- `resolveSegments`：`floor((widthPx + 2f) / pitchPx)` → **`ceil((widthPx + 2f) / pitchPx)`**
  （import `kotlin.math.ceil`；explicit 分支不动）。
- `drawSegments`：轨道段与填充段右缘统一 clamp——段实宽 `segW` 改
  `min(segW, size.width − i*pitch)`，≤0 跳过（末段窄化不越界）。
- 两处的 `filled = f * n` 语义不变（n 至多 +1，末段天然窄段）。

### C-9 公版模板 SHA-256 指纹闸 [canonical]

`ThemePackParser.kt`（A）。新增伴生常量：

```kotlin
/** 审计附录实锤的 QQ 公版模板件指纹（跨包字节相同）；命中即整槽不发。 */
private val GENERIC_TEMPLATE_SHA256 = setOf(
    "af44a94c6fc6cd366c9880735080e04ead99a2618fa4e4afd0274ad6fc70b6fa", // player_btn_play_normal
    "ea07465324639b3ee0afd0b4d47222d543f7251ad409249f7d42ec10d3a8f867", // player_btn_pause_normal
    "235dc2d6ffe3cee3572ec00c144ed97af9ae9b1672cc8d74c98f29cc420d60cc", // player_btn_pre_normal
    "62f20c212f116f19d0065a03f0eb051bbd342c633a26d54b9a8fa9649b59ae5f", // player_btn_pre_pressed
    "b3e1a29cafd13217c5663d5b264b50ab0eb868be9e8073d1ac800312651d8955", // player_btn_next_normal
    "c9efbe6d7cd361ab0ffead8b9926fd97c91abb5956ed61f30e97012b47934a3b", // player_btn_next_pressed
    "a2c7804f0fcf73a289cc4e3561bb9adb73f1d1bd7c6c811ddd2c7abdb8003c52", // player_progress_thumb
    "da3490f40f69f850765bf3cb49aca86d365591e4b99ebae3f135c73af848cf59", // player_albumcover_default
    "358604390fe0ab694a4e017b877848b1833305f1d8d4321145998d7f0d469d4b", // player_albumcover_bg
)
```

**闸点**：发射环（锚：`unitLoop@ for (unit in units) {…}`）。`loaded` 三元组化
`(key, entry, asset)`；bytes 读齐后、commit 前执行
`loaded.removeAll { it.asset.bytes.sha256().hex() in GENERIC_TEMPLATE_SHA256 }`
（okio `ByteString.sha256()` 已可用）；被闸件的 `entry` **不进 `emitted`** →
自动落 `skippedAssets`（审计要求「跳过并记账」）。`decor` 只 commit 幸存键。
链式语义注意：闸按**胜出件**判定——胜出件命中指纹即整槽不发、不续探链尾
（链尾同为公版件概率 ≫ 定制件；accepted trade-off 写进 KDoc）。

**不入闸**（裁决确认）：`player_theme_bg`/`player_theme_lyric_bg`（1135…/1022…
指纹**不收入本表**）——中性深灰模糊底是 QQ 未定制时的通用兜底，闸掉会退回
封面马赛克；`seek_thumb` 链（`player_seekbar_playback_thumb`/`player_seekbar_thumb`
各包定制）**必须保留**；`tab_*` 成对槽不动。

**实施期补录**：`player_btn_play/pause/pre/next.png` 无后缀形态（链首优先级高于
`_normal`）审计未取证。实施时先解包 6048/6190 的 `res/drawable-xhdpi/`
`player_btn_{play,pause,pre,next}.png`——与 `_normal` 字节相同则上表已覆盖；
不同则把无后缀形态指纹追加进 `GENERIC_TEMPLATE_SHA256`（若 6190 同名件与 6048
不同即非模板，不追加）。

**Store 侧迁移**（`ThemePackStore.kt`，A）：老快照 manifest.decor 仍持旧闸前键。
锚 `val decorPaths = manifest.decor…` 过滤处：对 5 个受影响键（`player_play`、
`player_pause`、`player_prev`、`player_next`、`player_cover_default`——`mini_cover`
链首是定制件不受影响，但列表含它更稳）读落盘件 `bytes.sha256().hex()` 命中指纹
→ 剔除该键（文件留盘无害）。读失败/缺件维持原有剔除口径。

**PlayerCover 零改动**：闸后 `playerCoverDefaultPath=null` → `PlayerCoverPlaceholder`
自动回落 72dp Music 图标，圆盘套方框冲突随之消失（#8 现象 B 由闸消解）。

### C-10 `PixelDivider` 壁纸态弱化 [canonical]

`PixelSurface.kt`（B）。`PixelDivider` 内部首行：

```kotlin
val dashColor = if (LocalPixelDecor.current.mainBgPath != null) {
    color.copy(alpha = color.alpha * 0.45f)
} else color
```

判定沿用「槽位存在性」口径（与 PixelTopBar/SearchBarRow 同），一处收口全部
全宽分割线穿插画问题（#14③）；非壁纸包零变化。调用点签名不改。

### C-11 双行文本行距 = `Spacer(2.dp)` [canonical]

凡「标题/副题」两行 Column 一律在两行间插 `Spacer(Modifier.height(2.dp))`：
`HomeSectionHeader`（HomeScreen.kt，Column 内 title 与 caption 之间）、
`LyricsTopBar` 标题 Column、`MiniPlayer` 曲名/艺人 Column、`QueueRow` 曲名/艺人
Column、`PlayerTopBar` 标题 Column。
`PixelListItem`/`PixelSettingTile`/`TrackRow` 已带（审计列 TrackRow 为误报——
其 supporting 分支已有 `Spacer(Modifier.height(2.dp))`，不改）。

### C-12 页级内容横缘 = 12dp [canonical]

列表行/区块头/操作钮的左右缘统一 12dp 约定（`PixelListItem` 既有 12dp 行垫为基准）：
- HomeScreen `QuickActionsRow`：`padding(horizontal = 16.dp)` → `12.dp`；
- LibraryTab 两处 `HomeSectionHeader`/`LibrarySectionHeader` 调用点
  `padding(start = 16, end = 8)` → `start = 12, end = 12`（网格分支无横垫不动——
  网格 `contentPadding` 已供 inset；若该值 ≠12 同步改 12）；
- ArchivesTab `HomeSectionHeader` 调用点 `padding(start=16+side, end=8+side)` →
  `12+side / 12+side`；
- `RecentTracksRow` 调用点 `contentPadding = PaddingValues(horizontal = 16.dp)` → `12.dp`；
- AboutSheet 标题/副标题/分组头 `padding(horizontal = 16.dp)` → `12.dp`
  （对齐 `PixelSettingTile` 的 PixelListItem 12dp 行垫）。
- **例外**：ThemePackSheet 标题/说明/按钮保持 16dp（对齐单选字形左缘，见 §0#15）。

### C-13 NavHost 全局转场改滑入覆盖式 [canonical]

`MeowSyncNavHost.kt`（C），NavHost 级默认四参（目的地级覆盖——player 四段、
queue/lyrics 两段——**一律不动**）：

```kotlin
enterTransition = {
    slideInHorizontally(tween(260, easing = LinearOutSlowInEasing)) { it / 4 } +
        fadeIn(tween(160))
}
exitTransition = { fadeOut(tween(160)) }
popEnterTransition = {
    if (routeBase(initialState.destination.route) == "player") EnterTransition.None
    else fadeIn(tween(160))
}
popExitTransition = {
    slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { it / 4 } +
        fadeOut(tween(200))
}
```

新页右滑覆盖旧页、旧页 160ms 淡出——透明页面上不再有双文字原地叠印；
`sizeTransform`（snap + clip=false）与 player 弹层语义注释原样保留。
imports：`slideInHorizontally`/`slideOutHorizontally`。

---

## 2. 文件域划分（互不重叠，可并行派工）

| 域 | 文件（`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/` 下相对路径；测试另注） | 覆盖审计项 |
|---|---|---|
| **A** core/themepack+测试 | `core/themepack/ThemePackParser.kt`、`core/themepack/ThemePackStore.kt`、`commonTest/.../core/themepack/ThemePackParserTest.kt`、`commonTest/.../core/themepack/ThemePackStoreTest.kt`、`src/test/java/.../core/themepack/RealPackSmokeTest.kt` | #8 |
| **B** pixel 构件 | `ui/pixel/PixelControls.kt`、`ui/pixel/PixelSurface.kt`、`ui/pixel/PixelEffects.kt`、`ui/pixel/PixelBars.kt` | #6、#11-A、#13-A/B、#14③、C-2/C-3 中 PixelTopBar/NavRail/SnackbarHost |
| **C** 壳层/导航/共享件 | `ui/components/AppScaffold.kt`、`ui/components/TrackRow.kt`、`ui/nav/MeowSyncNavHost.kt`、`feature/player/MiniPlayer.kt` | #1、#3 壳层半、#9、#11-C、#13-C、#14①、#15.5（MiniPlayer） |
| **D** player 家族 | `feature/player/PlayerScreen.kt`、`feature/player/LyricsScreen.kt`、`feature/player/QueueScreen.kt` | #3 三屏侧、#4、#5、#7、#10、#15.5（LyricsTopBar/QueueRow） |
| **E** 首页/子页/设置面板 | `feature/home/HomeScreen.kt`、`feature/home/LibraryTab.kt`、`feature/home/ArchivesTab.kt`、`feature/downloads/DownloadsScreen.kt`、`feature/history/HistoryScreen.kt`、`feature/search/SearchScreen.kt`、`feature/settings/AboutSheet.kt`、`feature/settings/ThemePackSheet.kt`、`feature/onboarding/OnboardingScreen.kt`、`feature/login/LoginScreen.kt` | #2、#11-B、#12、#14②、#15.1–15.4、C-2 中 Home/Search/Onboarding/Login |

`ui/components/MiniPlayerSlot.kt`、`ui/components/CoverImage.kt`、
`feature/player/MiniPlayer.kt` 以外 mini 相关文件：**只读参照、不改**
（#1 全部落在 MiniPlayer 布局结构；胶囊 Spacer 的 clip+padding 链不动）。

依赖序：A（契约最稳）与 B/C/D/E 可并行；**C 依赖 B 的 `fitWidth` 签名与
PixelTopBar 新默认值**（编译期耦合）；D 的 `SuppressSheetChrome` 调用依赖 C 的
集合语义 local——建议 B、C 先行收尾，D、E 随后，A 独立。

---

## 3. 逐域实施明细

### 单元 A — `ThemePackParser.kt` / `ThemePackStore.kt` / 测试

1. `ThemePackParser` 伴生对象加 `GENERIC_TEMPLATE_SHA256`（C-9 表）+ import
   `kotlin.math`…（sha256 走 okio `ByteString.sha256().hex()`，无新依赖）。
2. 发射环（锚：`unitLoop@ for (unit in units)`）：`loaded` 记三元组
   `(key, entry, asset)`；读齐后 `loaded.removeAll { asset.sha256 命中 }`；
   `decor` commit 幸存键；`emitted` 只加幸存 entry（闸件落 `skippedAssets`）。
   成对槽无指纹命中风险——逻辑同源天然正确。
3. `ThemePackStore`（锚：`val decorPaths = manifest.decor …` 过滤块）：对
   `{player_play, player_pause, player_prev, player_next, player_cover_default, mini_cover}`
   键的落盘件读 bytes → `sha256().hex()` 命中指纹 → 该键从 decorPaths 剔除。
4. `ThemePackParserTest`（commonTest）：新增——构造 zip 使 `player_btn_play_normal.png`
   字节 = 已知公版内容（断言 `decor` 无 `player_play` 且 `skippedAssets` 含该路径）；
   对照组自定义字节 → `player_play` 在册。旧断言/计数同步更新。
5. `RealPackSmokeTest`（`app/src/test/java`）：6048 真包期望键集 17 → **12**
   （去 `player_play/pause/prev/next/player_cover_default`；若实施期发现无后缀
   `player_btn_*` 与 `_normal` 字节不同且不在指纹表 → 相应键仍在，测试如实记录
   并在提交说明里注明）；`skippedAssets` 断言同步。
   注意 `ThemePackStoreTest` 若有 decor 相关断言一并核。

### 单元 B — `ui/pixel/`

1. `PixelControls.kt`：
   - `PixelTextField`（锚：`if (value.isEmpty() && placeholder != null)` 的
     `PixelText`）加 `modifier = Modifier.padding(start = if (focused) 2.dp else 0.dp)`
     （`focused` 已就位，光标 2dp 宽在 12dp 内垫起点，占位字让到 14dp）。
   - `PixelSlider` 按 C-7 重构（imports：`BoxWithConstraints`、`offset`、`IntOffset`、
     `LocalDensity`、`roundToInt`、`heightIn`、`matchParentSize`）。
   - `resolveSegments` floor→ceil、`drawSegments` 右缘 clamp（C-8）。
2. `PixelSurface.kt`：`PixelDivider` 加 C-10 弱化。
3. `PixelEffects.kt`：`paintDecorBackground`/`drawDecorCover` 加 `fitWidth`（C-6）。
4. `PixelBars.kt`：`PixelTopBar` 默认 `windowInsets = WindowInsets.statusBars`
   （KDoc 的「D-9 置空约定」段改述为「自持 statusBars」）；`PixelNavRail` Column 链
   `.statusBarsPadding()`；`PixelSnackbarHost` `.navigationBarsPadding()`。

### 单元 C — `ui/components` + `ui/nav` + `feature/player/MiniPlayer.kt`

1. `AppScaffold.kt`：
   - Scaffold 加 `contentWindowInsets = WindowInsets(0, 0, 0, 0)`；
   - `sheetChromeSuppressed` → `mutableStateOf(emptySet<Any>())`，两处 `sheetActive`
     判定改 `.isNotEmpty()`；`LocalSheetChromeSuppressed`/`SuppressSheetChrome` 改 C-4；
   - bottomBar Column 的 `.navigationBarsPadding()` → `!sheetActive` 条件化；
   - navBg 分支 `paintDecorBackground(…, fitWidth = true)`（C-6）；
   - `appliedDeltaChrome` LaunchedEffect 改 C-5；
   - 内容 Row `.padding(padding)` 后追加 `.consumeWindowInsets(padding)`；
   - 内层 Column → Box：`MeowSyncNavHost(Modifier.fillMaxSize())` + `OfflineBanner`
     TopCenter 叠层（`if (!reachable)` 条件保留）。
   - KDoc「insets 仍由 Scaffold 单层消费（D-9）」句改述新模型。
   - imports：`statusBarsPadding`（OfflineBanner 不需要——叠层裸贴顶）、
     `consumeWindowInsets`、`androidx.compose.foundation.layout.WindowInsets`。
2. `TrackRow.kt`：`if (isCurrent || index != null)` 条件删除——28dp `Box` 常设，
   内部 `if (isCurrent) … else if (index != null) …`（两皆否 → 空槽占位）。
3. `MeowSyncNavHost.kt`：C-13 四参（player/queue/lyrics 目的地级覆盖与
   `sizeTransform`/`contentAlignment` 注释一律不动）。
4. `MiniPlayer.kt`：
   - `MiniPlayerBody` 外层 Box 内 `Column { PixelProgressBar; Box(56dp 内容) }` →
     兄弟结构：进度条原位顶部 + 内容 Box `Modifier.align(Alignment.Center)`
     （槽总高 63→56，内容中心=胶囊中心=28dp——修 3.5dp 下偏；进度条骑胶囊
     上缘语义不变）。
   - 内容行 `padding(horizontal = 12.dp)` → `padding(start = 18.dp, end = 12.dp)`
     （左帽弦约束 x_min=16.63dp）。
   - 曲名 `PixelMarquee` 与艺人 `PixelText` 间加 `Spacer(Modifier.height(2.dp))`（C-11）。

### 单元 D — `feature/player/{PlayerScreen,LyricsScreen,QueueScreen}.kt`

1. `PlayerScreen.kt`：
   - `SuppressSheetChrome()` 已有——不动；内层 Scaffold
     `contentWindowInsets` → `WindowInsets.navigationBars`；
   - `PlayerTopBar`：外层 Box `.statusBarsPadding()`；拖柄 `Box(24×4 pxBorderHi)`
     移出居中 Column → 同级 `Modifier.align(Alignment.TopCenter).padding(top = 5.dp)`；
     「正在播放」与 `sourceName` 间加 `Spacer(Modifier.height(2.dp))`；
   - `PlayerTransportRow`/`PlayTransportButton`/`DecorTransportButton` 尺寸：
     prev/next `size`/`boxSize` 56→52、`imageSize` 44→40；play/pause
     `size(72)`→68、`imageSize` 64→60（合计 268 ≤ 276.3dp，SpaceEvenly 正值）。
   - `SeekBar`：**不改**（C-7 后 `x/w` 即正确口径）。
   - `PlayerCover`/`PlayerCoverPlaceholder`：**不改**（#8 由闸消解）。
2. `LyricsScreen.kt`：
   - 顶部补 `SuppressSheetChrome()`；
   - `LyricsTopBar` Column `.statusBarsPadding()`；标题 Column 两行
     `Spacer(Modifier.height(2.dp))`；
   - `bottomBar` Column 链尾 `.navigationBarsPadding()`；
   - 删两条渐隐带 Spacer（锚：`§0#8 顶缘渐隐带`/`底缘对称渐隐带` 注释段）；
     新增私有 `Modifier.lyricsEdgeFade()`（或就地 modifier 链）挂到
     `SyncedLyrics` 与 `StaticLyrics` 的 `LazyColumn`（锚：两 LazyColumn 的
     `modifier = Modifier.fillMaxSize()`）：
     `graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }` +
     `drawWithContent { drawContent(); 顶 36dp 透明→黑、底 24dp 黑→透明,
     blendMode = BlendMode.DstIn }`（imports：`CompositingStrategy`、`BlendMode`、
     `drawWithContent`、`Offset`/`Size`/`Brush` 已有部分）。
3. `QueueScreen.kt`：
   - 顶部补 `SuppressSheetChrome()`；
   - `SectionHeader` `.background(PixelColors.pxBg)` → `.background(pxBg.copy(alpha=0.85f))`；
   - `QueueRow` 行底 `else -> PixelColors.pxSurface` → `else -> Color.Transparent`；
     `padding(horizontal = 12.dp)` → `16.dp`；20dp 指示槽 `Center` → `CenterStart`；
     曲名/艺人 Column 加 `Spacer(2.dp)`；
   - `QueueFooter` `pxSurface` → `pxSurface.copy(alpha = 0.85f)` + 链尾
     `.navigationBarsPadding()`；
   - `PixelTopBar` 不传 windowInsets → 自动吃新默认（C-2）。

### 单元 E — 首页/子页/设置面板

1. `HomeScreen.kt`：`PixelTopBar` 调用点删 `windowInsets = WindowInsets(0)` 实参；
   `HomeSectionHeader` title/caption 间加 `Spacer(Modifier.height(2.dp))`；
   `QuickActionsRow` `padding(horizontal = 16.dp)` → `12.dp`。
2. `LibraryTab.kt`：`recent_header`/`library_header` 两调用点 `start=16,end=8` →
   `start=12,end=12`；list 空态 `fillParentMaxHeight(0.46f)` →
   `heightIn(min = 200.dp)`（网格分支同款先例）；`RecentTracksRow` 调用点
   `PaddingValues(horizontal = 16.dp)` → `12.dp`。
3. `ArchivesTab.kt`：`HomeSectionHeader` 调用点 `start=16+side,end=8+side` →
   `12+side / 12+side`；空态 `fillParentMaxHeight(0.5f)` → `heightIn(min = 200.dp)`。
4. `DownloadsScreen.kt`：`DownloadsSummary` 动作行包闸 `if (showRetry || inFlight > 0)`；
   「全部取消」`GhostTextAction` 闸 `if (inFlight > 0)`；删 `cancelAllEnabled` 参数
   及其调用点实参（`uiState.rows.isNotEmpty()`）。
5. `HistoryScreen.kt`：`SectionHeader` `background(PixelColors.pxBg)` →
   `pxBg.copy(alpha = 0.85f)`（sticky 遮罩保、硬色带消）；`PixelDivider` 不动
   （C-10 统一弱化）。
6. `SearchScreen.kt`：`SearchBarRow` Column `.background(…)` 后加
   `.statusBarsPadding()`；Row `padding(end = 4.dp)` → `end = 12.dp`
   （输入框右缘归 12dp 约定）。
7. `AboutSheet.kt`：标题/副标题/分组头 `padding(horizontal = 16.dp)` → `12.dp`。
8. `ThemePackSheet.kt`：`ThemePackRow` `padding(horizontal = 8.dp)` →
   `padding(start = 1.dp, end = 12.dp)`——48dp 触控盒左缘贴到屏缘内侧，
   18dp 字形左缘落 16dp = 标题组约定（标题/说明/按钮 16dp 不动）。
9. `OnboardingScreen.kt`/`LoginScreen.kt`：浮动返回 `PixelIconButton` 的
   `.align(Alignment.TopStart)` 后插 `.statusBarsPadding()`，注释改述（C-2）。

---

## 4. 验证

### 4.1 单测/静态

- `:app:testDebugUnitTest`（或仓库既有 JVM 任务）全绿：
  `ThemePackParserTest`（闸件断言）、`RealPackSmokeTest`（键集/文件名/skipped）、
  `ThemePackStoreTest`、`AppScaffoldLogicTest`（`isBottomBarEmpty`/`showsHomeTabBar`
  口径未变——若有 sheetActive 集合语义相关用例同步）、`MiniPlayerSeekTest`/
  `SeekBarLogicTest`（seek 数学未动——跑通即可）、`DownloadRowLayoutTest`。
- `:app:lintDebug`（既有 lint 闸）零新增告警。
- 编译关注点：B 的 `fitWidth`/C 的消费签名先行；`statusBars`/
  `navigationBarsPadding`/`consumeWindowInsets`/`slideInHorizontally`/
  `CompositingStrategy` 等 import 补全。

### 4.2 真机走查表（MIX Flip，逐项对照审计现象）

| # | 验收点 |
|---|---|
| 1 | MiniPlayer：封面/文字/按钮相对胶囊垂直居中（封面距胶囊上下缘对称）；封面左角不探出左半圆；进度线仍骑胶囊上缘；pendant 在位时右内缩不变 |
| 2 | LibraryTab/ArchivesTab 空态：首屏副标题完整、滚到底「立即同步」整钮可点 |
| 3 | player/lyrics 顶缘 0..105 与底 2288..2340 无亮色断层；queue/lyrics 打开期间底部无空槽节点；返回 home 后 chrome 正常回归；离线 banner 叠顶栏不遮钮 |
| 4 | lyrics 壁纸下词行顶/底缘柔化湮灭，无亮紫横幅；非壁纸态词行边缘正常 |
| 5 | PlayerTopBar 关闭钮与「正在播放/来源」垂直中心对齐；副题与主标题间有 2dp |
| 6 | 播放页轨道两端与时间标签 x=91/989 对齐；两端点按寻址落点正确；Lyrics 底部 PixelProgressBar 右端顶到边 |
| 7 | 运输行五键不重叠、右缘 ≤989；decor 与像素回落两态都核 |
| 8 | 6048/6190：荧光绿公版钮与黑胶盘消失，回落像素件；自定义包 decor 键照常激活；旧导入包重载后同样回落（Store 迁移） |
| 9 | HistoryScreen 当前行与非当前行封面/标题左缘一致（28dp 槽常设） |
| 10 | QueueScreen：节头半透 scrim、非当前行透明、底栏半透；图标列左缘 = 节头/底栏 16dp |
| 11 | 搜索首帧光标不劈「搜」字；输入框右缘与 12dp 行缘对齐；弹键盘后列表底部顶到键盘上缘（无 257px 双扣空洞） |
| 12 | DownloadsScreen 仅完成态时汇总卡无动作行空洞；有失败项见「重试失败」、有进行中见「全部取消」 |
| 13 | home 底栏 nav_bg 按宽缩放、下心形波锚屏底；子页底栏不腰斩蕾丝；进 Settings 后 TabBar 即时收缩不遮内容 |
| 14 | home→子页转场滑入覆盖、无双页文字叠影；HistoryScreen 吸顶头滚行透显弱化；全宽分割线在壁纸上弱化 |
| 15 | 首页「我的歌单/最近播放」标题左缘与行封面 39px 对齐、右侧按钮不越界；ArchivesTab「导入」右缘对齐；AboutSheet 标题与磁贴左缘对齐；ThemePackSheet 单选字形左缘与标题对齐；各处双行文本行间有呼吸 |

### 4.3 回归面

无包（pixel 默认主题）、有包无壁纸（仅 nav_bg 等）、暗色包、Expanded 宽屏
（NavRail 自持 inset）、Flip 外屏横屏（`isPlayerTwoPaneCompact` 路径）、
Transition 中 screenshot 慢放核 chrome 回归。

## 5. 纪律

- 禁 `Modifier.paint`；装饰走 `clip`/`clipToBounds`/`drawBehind`/`drawWithContent`。
- 皮肤资产恒 Success 门控；新绘路径（DstIn 渐隐、覆盖 thumb）零测量参与。
- ≥48dp 触控；语义节点不丢（PixelSlider 重构后 Slider 本体仍持 semantics）。
- 无机绑尺寸：332.3dp 仅作窄参照，全部修法对 ≥400dp 宽屏复核成立
  （#7 新尺寸 268 ≤ 任意 ≥268.3dp 内容列；#1 18dp 左垫在宽屏下随
  `centeredMaxWidth` 内列偏移自然失效）。
- 子代理不做 git commit；集成验证（单测+lint+真机走查表）由父代理收口。
