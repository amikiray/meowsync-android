# 规格：主题包视觉修复 v6（9 项真机审计缺陷收口）【定稿】

状态：实施规格【定稿】。候选择优 = cand-a 为基 + cand-b 三处并入
（§0 勘误表 isBottomBarEmpty 行、D-2 叠层 pxScrim/图标 20dp/steps=2、
B-1 MiniPlayerSlot 仅 KDoc）。输入权威 = `.devin/specs/themepack-visual-v6-audit.md`
（MIX Flip 1080×2340、density=3.25、逻辑视口 332.3×720dp；默认像素主题 /
qq10006048 / qq10006190 实测）。与 v5/v4 冲突处以本文为裁决。全部改动在
commonMain，iOS 零接线跟随。

**锚点约定**：落点以「文件 + 符号/注释锚」定位；行号仅作复核参考（基于审计基线
`b631e2d` 之后的工作树，与审计行号可能有漂移——本文行号均已按当前源码核实）。

**沿用纪律**（v4/v5 教训）：
- 禁用 `Modifier.paint`；装饰绘制只走 `clip` / `clipToBounds().drawBehind` / `drawWithContent`。
- 所有皮肤资产消费恒 `AsyncImagePainter.State.Success` 门控；路径存在 ≠ 激活。
- 触控目标 ≥48dp；Role/contentDescription 不丢；commonMain 不引 Android-only API。
- 尺寸假设不绑定单一机型（332.3dp 仅为窄机代表）。

---

## 0. 审计勘误表（实现前必读——v6-audit 与当前源码不符处）

| 审计条目 | 审计原文 | 源码实勘 | 本规格口径 |
|---|---|---|---|
| #8 文件锚 | `ui/pixel/PixelSurface.kt:183-232` EmptyState | `PixelSurface.kt` 无 EmptyState——实现为 `PixelEmptyState`（`ui/pixel/PixelText.kt:185`）；`ui/components/EmptyState.kt` 仅转发壳 | 改 `PixelText.kt` 内 `PixelEmptyState` |
| #8 间距 | 「内部 16/20dp 间距」 | 实际 `Spacer` 序列 = 16（icon→title）/ 6（title→supporting）/ 16（supporting→button） | 按实勘值收紧 |
| #9.3 文件锚 | `PixelSurface.kt:107-132` `PixelSettingTile` | `PixelSettingTile` 在 `ui/pixel/PixelControls.kt:595`，转发 `PixelListItem`；主/副标题间 `Spacer(2.dp)` 已存在（`PixelSurface.kt:176`，v5 C-11） | 观测到的 0px = **多行 supporting 内部换行行距**（bodySm 11sp/16sp lineHeight，回退字体字形≈行框），修法改行高不加 Spacer |
| #3 padding | 「`.padding(12,6)`」 | `OfflineBanner` 实为 `.padding(horizontal = 12.dp, vertical = 4.dp)` | 链序按实勘值，值不动 |
| #8「SyncControlStrip」 | 该组件名 | 代码中不存在——推断指壳层 `OfflineBanner`（离线态在像素主题截图中多占一行） | 不建专属修法，归 #3 |
| #2 资产语义 | 「6048 `skin_tabbar_bg`」 | 6048 的 `nav_bg` 链首胜出件 = `skin_minibar_bg`（QQ 迷你条+底栏**合带**，RealPackSmokeTest 实测断言） | 挂载位收敛 TabBar 后该合带被压进 TabBar 区——FillBounds 变形吸收语义差（理由见 #2 裁决） |
| #2 MiniPlayerSlot | 「slot 在 capsule!=null 时背部透明」 | `capsule != null`/`navBgActive` 透明门控已存在（`MiniPlayerSlot.kt:83-99`） | **MiniPlayerSlot.kt 零代码改动（仅 KDoc 改述透出对象）**；列底 nav_bg 撤走后透明自然透出 main_bg |
| #2 辅助函数 | 未提及 | `queue` 收集（AppScaffold.kt:121）仅喂养 `bottomBarEmpty`（:280）；`isBottomBarEmpty` 函数本体被 `AppScaffoldLogicTest` 直接断言 | **删 `queue` 收集 + `bottomBarEmpty` 局部 val**；**`isBottomBarEmpty`/`showsHomeTabBar`/`showsHomeNavRail` 函数保留**，KDoc 追注「v6 起不再被 bottomBar 消费，语义留存备查」 |

---

## 1. 缺陷→修复对照（编号 = 审计报告）

| # | 缺陷 | 修复决策 | 落点域 |
|---|---|---|---|
| 1 | QueueScreen 非当前行 Transparent 透出 SwipeToDismissBox 红底+Trash | `backgroundContent` 加滑动激活门控：`dismissDirection != Settled \|\| targetValue != Settled` 时才渲 | A |
| 2 | 外层底栏 Column 渲 nav_bg：首页蕾丝横穿胶囊、子页 nav_bg 腰斩/切 pendant | nav_bg 下移到 TabBar 带容器（仅 `appliedDeltaChrome.first` 挂载时存在），`paintDecorBackground` 增 `fillBounds` 拉伸模式盖满 TabBar+手势区；外层 Column 恒透明；非 TabBar 路由手势垫改透明 Spacer | B |
| 3 | OfflineBanner 全屏 Sheet 未隐藏；状态栏区无底色三层夹心 | 挂载+consume 双门控加 `&& !sheetActive`（同一 `sheetActive` 取值源同帧一致）；`statusBarsPadding` 移入 OfflineBanner 内部 `background` 之后 | B |
| 4 | PlayerScreen 副标题悬空 " · " | `albumName` 加 `takeIf { it.isNotBlank() }` 过滤（对齐 TrackRow.kt:60） | D |
| 5 | 6190 进度条 x≈586px 断头，与挂件间 77dp 死区 | 进度条右内缩恒 `38.dp` 对称（删 pendantEnd 计算），线段滑入挂件画布下由挂件图层自然收边 | C |
| 6 | TrackRow 常设 28dp 槽致 index==null 列表右缩 | 槽仅 `index != null` 时渲；`index==null && isCurrent` 时封面中心叠层（scrim+Waveform） | D |
| 7 | `start = 20.dp` 未按 capsuleActive 门控 | `start = if (capsuleActive) 20.dp else 12.dp` | C |
| 8 | 首页空态按钮被底栏截断/掉出首屏 | PixelEmptyState 竖向 padding 32→12、内距 16→8/12；heightIn 200→140；**结构性裁决**：空库时「我的歌单」节头+空态上移到「最近播放」之前（纯值收紧数学上不成立，见契约 E-1） | E |
| 9 | 三处双行 0dp 行距 | ThemePackRow/DownloadRow 补 `Spacer(2.dp)`；PixelListItem 多行 supporting 行高 16→18sp（闸 `supportingMaxLines>1`） | E |

---

## 2. 跨域契约 `[canonical]`

### E-0 新增 `paintDecorBackground.fillBounds` 参数 [canonical]

`ui/pixel/PixelEffects.kt` `paintDecorBackground`（锚：`fun Modifier.paintDecorBackground`）
签名末尾加 `fillBounds: Boolean = false`；`drawDecorCover` 内 `fitWidth` 判定前
插早退分支：

```kotlin
if (fillBounds) {
    val sx = size.width / cw
    val sy = size.height / ch
    translate(left = -contentInset * sx, top = -contentInset * sy) {
        with(painter) { draw(Size(iw * sx, ih * sy)) }
    }
    return
}
```

- 语义：独立轴向拉伸 `sx=dstW/cw, sy=dstH/ch`——内容框精确铺满 dst，anchor 忽略；
  `.9.png` 的 1px 引导环照常内缩剥掉（`contentInset`）。
- 纯加性参数，现有两调用点（AppScaffold nav_bg、MiniPlayerSlot 胶囊）不传默认 false，
  行为零变化。
- **裁决理由**：审计给「不 clip 上溢 / FillBounds」两选——选 FillBounds。
  (a) 上溢方案 sibling z 序把蕾丝画到已绘 MiniPlayer 胶囊底缘之上（Column 后子压前子），
  等于把腰斩接缝换成叠印接缝；(b) `.9.png` 本质是拉伸格式，FillBounds 近似其设计
  语义（拉伸全图 vs 真 patch 区拉伸的差异记为已知取舍）；(c) 实测包资产 ~80dp 对
  ~74dp 目标区变形 ≈7% 不可感；极端高资产（112dp 合带→74dp，66%）只压纵向、
  横向蕾丝节奏不变，优于腰斩/叠印。

---

## 3. 域 A：QueueScreen.kt（#1）

**文件**：`feature/player/QueueScreen.kt`（仅此一文件）

**契约 A-1（#1）**：`QueueRow` 内 `SwipeToDismissBox.backgroundContent`（锚：
`backgroundContent = {` 下 `if (!isCurrent)` 块）。

- 改前语义：`!isCurrent` 即无条件渲 `pxError@0.18` 满底 + Trash（`enableDismissFromEndToStart=false`
  只禁当前行手势，不禁底衬绘制）；非当前行前景 `Color.Transparent`（v5 §0#10）
  → 静止态红底/Trash 直接透出叠在 `⋮` 下。
- 改后语义：底衬仅滑动激活帧渲染——

```kotlin
backgroundContent = {
    // 滑动激活门控（v6 #1）：dismissDirection 按 offset 符号派生——
    // 拖动中与回弹动画全程非 Settled；targetValue 捕获越阈确认态。
    // 静止态两值皆 Settled → 底衬不渲，透明行底不透红底/Trash。
    val swipeActive =
        dismissState.dismissDirection != SwipeToDismissBoxValue.Settled ||
            dismissState.targetValue != SwipeToDismissBoxValue.Settled
    if (!isCurrent && swipeActive) {
        Box( …原 pxError@0.18 底 + Trash 块原样保留… )
    }
},
```

- API 核实：CMP material3 1.9.0（`compose-mp-material3`）`SwipeToDismissBoxState`
  公开属性 `currentValue`/`dismissDirection`/`targetValue`/`settledValue`/`progress`
  齐备；`dismissDirection` 由拖拽 offset 符号派生（0/NaN→Settled）——拖动中、
  未过阈回弹全程、已过阈飞出全程均非 Settled，静止态=Settled。
- 验收判据：
  - 静止帧：「队列」节下所有非当前行无暗红染底、⋮ 下无 Trash 像素（uiautomator/
    截图复核 x≈行尾 20dp 内无 `pxError` 色块）；
  - 左滑起拖首帧（offset≠0）即见红底+Trash，未过阈松手回弹期间红底持续、
    归位帧消失；过阈删除照旧触发 `onRemove`（`LaunchedEffect(currentValue)`
    逻辑不动）。

**回归面**：dismiss 手势/动画时序不变（state 读在组合内，重组即门控）；
`confirmValueChange`/`snapTo` 兜底逻辑原样。

---

## 4. 域 B：AppScaffold.kt + PixelEffects.kt（#2 + #3）

**文件**：`ui/components/AppScaffold.kt`、`ui/pixel/PixelEffects.kt`
（`MiniPlayerSlot.kt` 只验不改）。

### 契约 B-1（#2）nav_bg 挂点下移 TabBar 带

`AppScaffold` `bottomBar = {` lambda 内：

1. `navBg` 计算的门控改 `wantDeltaChrome.first`（替换 `!bottomBarEmpty`）——
   子页路由不订阅不解码；home 转场起步即暖缓存（want 在 RESUMED 前已 true，
   挂载帧大概率已 Success）。Success 门控链其余不动：

```kotlin
val navBg = LocalPixelDecor.current.navBgPath
    ?.takeIf { wantDeltaChrome.first }
    ?.let { path ->
        rememberDecorPainter(path)
            .takeIf { it.state.collectAsState().value is AsyncImagePainter.State.Success }
            ?.let { path to it }
    }
```

2. 外层 `Column`：删 `.then(when { bottomBarEmpty→…; navBg!=null→paintDecorBackground…; else→pxSurface })`
   整段与链尾 `navigationBarsPadding()` 条件块——外层恒 `Modifier.fillMaxWidth()` 透明。
   同步删 `val queue by playbackController.queueState…`（:121）与
   `val bottomBarEmpty = isBottomBarEmpty(…)`（:280）两段局部消费——`queue`
   除喂 `bottomBarEmpty` 外无他用。**`isBottomBarEmpty` 函数保留**
   （`AppScaffoldLogicTest` 在用），KDoc 追注「v6 起不再被 bottomBar 消费」。
   `sheetActive` 仍用于外层 `AnimatedVisibility(!sheetActive)`（不动）。

3. 内层 `Column`（`AnimatedVisibility(!sheetActive)` 内容）子序改：

```kotlin
MiniPlayerSlot(currentRoute = currentRoute, onExpand = { …原样… })
AnimatedVisibility(visible = appliedDeltaChrome.first, …原 enter/exit 参数不动…) {
    // nav_bg 带容器：皮肤图铺满 TabBar+手势区（paint 先于 padding → 覆盖垫区），
    // 回落 pxSurface 与旧外层列同色兜底；非挂载期整容器不存在 → 子页零 nav_bg。
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (navBg != null) {
                    Modifier.paintDecorBackground(
                        navBg.second,
                        anchor = Alignment.BottomCenter,
                        ninePatch = navBg.first.endsWith(".9.png"),
                        fillBounds = true,          // E-0 新参：带区精确铺满，蕾丝不裁不溢
                    )
                } else {
                    Modifier.background(PixelColors.pxSurface)
                },
            )
            .navigationBarsPadding(),
    ) {
        HomeTabBar(selected = homeTab, onSelect = { homeTabName = it.name })
    }
}
// 非 TabBar 路由手势垫（替代旧外层列 navPadding）：恒透明，
// MiniPlayerSlot 底缘抬过手势条（垫高下沿=原 72dp 底栏口径）。
if (!appliedDeltaChrome.first) {
    Spacer(Modifier.navigationBarsPadding())
}
```

- 改前语义：nav_bg 铺「MiniPlayerSlot+HomeTabBar+手势垫」整列（BottomCenter 锚
  + fitWidth）——图高与列高不等 → 首页蕾丝上缘卡进胶囊下缘/Tab 图标顶，
  子页（无 TabBar）图被 clipToBounds 削顶或硬切 pendant。
- 改后语义：nav_bg 只在 TabBar 挂载时存在，铺满 TabBar+手势区，上缘=TabBar 顶；
  MiniPlayer 区恒透→胶囊/pendant 直接压 main_bg（QQ 浮丸语义）；
  非 TabBar 路由零 nav_bg 像素。
- 链序细节：`paintDecorBackground` 必须在 `navigationBarsPadding` **之前**——
  先画后垫，图覆盖手势条区（QQ 同款）；顺序反则垫区露底。
- 验收判据（332.3dp 机，×3.25）：
  - 6048 home：nav_bg 带上缘 = TabBar 顶（y≈2100px），蕾丝完整无裁；
    y=1917..2099 MiniPlayer 区零 nav_bg 像素；胶囊下缘无横穿。
  - 6048/6190 任意子页（settings/search/history/downloads）：全屏零 nav_bg 像素；
    pendant 完整不被拦腰切。
  - 像素主题 home：TabBar+手势区 pxSurface 实底（与改前同色）；子页
    MiniPlayer pxSurface、手势区透 pxBg（新口径，记回归面）。
  - Expanded+home（NavRail）：零 nav_bg 带（rail 不换底图为 v2 既定裁定）。

### 契约 B-2（#3）OfflineBanner sheet 门控 + 状态栏染色

`AppScaffold` 内容 `Row > Column`（锚：`// 离线细条` 注释块）：

1. 挂载门控：`if (!reachable)` → `if (!reachable && !sheetActive)`；
   consume 门控同步：`if (!reachable)` → `if (!reachable && !sheetActive)`
   （`MeowSyncNavHost` modifier 的 `consumeWindowInsets(WindowInsets.statusBars)`
   分支）。**两处必须引用同一个 `sheetActive` val**（内容 lambda 顶部已声明，
   锚：`val sheetActive = sheetChromeSuppressed.value.isNotEmpty()`）——
   同帧一致性由同一状态读点保证，不得各自重算。
2. `OfflineBanner`（锚：文件尾 `private fun OfflineBanner`）：`statusBarsPadding`
   由调用点移入内部链序 `background` 之后、`padding` 之前：

```kotlin
Row(
    modifier = modifier
        .fillMaxWidth()
        .background(PixelColors.pxWarn.copy(alpha = 0.10f))
        .statusBarsPadding()                          // 染色覆盖状态栏区
        .padding(horizontal = 12.dp, vertical = 4.dp),
    …
)
```

   调用点改 `OfflineBanner(Modifier.fillMaxWidth())`（删 `.statusBarsPadding()`）。
- 改后语义：sheet 在场（player/queue/lyrics/onboarding/login——SuppressSheetChrome
  五调用点与 MINI_PLAYER_HIDDEN_ROUTES 同集）不挂 banner 不 consume →
  全屏页壁纸铺满 y=0..2340；普通页 banner 染色连通状态栏区 → 消三层夹心。
- 验收判据：
  - 离线态进 player/lyrics：顶 y=0..220 无亮壁纸块、无琥珀条、无半颗心形残影；
    NavHost 内容顶缘=屏顶（consume 同步撤）。
  - 离线态 home：状态栏区与提示条同一块 `pxWarn@0.10` 底（y=0..220 连续），
    无「黑绿扫描线→琥珀条→深绿顶栏」三层。
  - 恢复连通：banner 撤出帧与 consume 归还同帧（单帧验证）。

**回归面（域 B）**：
- 非 TabBar 路由手势垫 pxSurface→透明（像素主题子页底缘透 pxBg+扫描线——
  与空壳透底同语言，记为有意变更）。
- nav_bg 包子页 MiniPlayerSlot `navBgActive` 分支由「透列底 nav_bg」变「透
  main_bg」——MiniPlayer 内容浮壁纸（#2 修复目标本身）。
- home 转场挂载帧 `appliedDeltaChrome.first` 翻转 → 手势垫 Spacer 撤出与
  TabBar 带 expand 同帧，底栏瞬时 72→56→130dp 收一帧 ~16dp 落差（接受）。
- login/onboarding 属 sheet——#3 门控后这两页也不见离线 banner（有意；
  其 consume 同撤，各自顶栏自持状态垫）。
- `isBottomBarEmpty` 调用点删除后函数本体死代码（可删或留）。

---

## 5. 域 C：MiniPlayer.kt（#5 + #7）

**文件**：`feature/player/MiniPlayer.kt`（仅此一文件）

### 契约 C-1（#5）进度条右内缩恒 38dp

锚：`val pendantEnd = if (pendant != null) {…}` 整段（约 :172-185）**删除**；
`PixelProgressBar` modifier 的 `padding(start = 38.dp, end = pendantEnd)` →
`padding(start = 38.dp, end = 38.dp)`。`pendant` painter 本体与挂件 `Image`
（Box 最末子，`.padding(end = 14.dp).height(20.dp)`）不动；KDoc 对应改述
（「挂件在场时右端让出挂件位」→「挂件图层层序在上，线段滑入挂件画布下自然
收边——画布左半透明不再算宽」）。

- 裁决：选「对称 38dp」而非「可见图案宽 ~76dp」。理由：
  (a) 挂件 `Image` 是外层 Box 最末子——线段绘于挂件画布**之下**，38dp 内缩让
      线段滑入挂件左半透明区直至可见图案左缘（实测 6190 ≈ x=835px）——
      死区归零；
  (b) 「76dp 可见宽」方案 end=14+76+8=98dp → 线端 x≈762px，仍留 ~22dp 断档，
      且把「画布透明区」这一资产私有特征钉进几何常量（换资产即漂移）；
  (c) 38dp 与左内缩镜像对称，无资产依赖。
- 验收判据：6190 胶囊态进度条可见右端收进挂件图案左缘之下（x≥800px，原
  586px 断头消失，586..835px 死区闭合）；6048（胶囊无挂件）end=38dp 不变；
  非胶囊态通栏原状（`capsuleActive=false` 分支不动）。

### 契约 C-2（#7）start padding 门控

锚：内容 `Row` modifier `.padding(start = 20.dp, end = 12.dp)`（约 :255）→
`.padding(start = if (capsuleActive) 20.dp else 12.dp, end = 12.dp)`。

- 验收判据：像素主题（capsuleActive=false）封面左缘 = 12dp = x≈39px 全站基准；
  主题包胶囊态仍 20dp（帽弦约束 x_min≈18.73 注释保留）。

**回归面（域 C）**：pendantEnd 删除只影响胶囊+挂件同场布局；非胶囊路径、
seek 手势带几何（通栏 16dp 顶锚）均不动。

---

## 6. 域 D：PlayerScreen.kt + TrackRow.kt（#4 + #6）

### 契约 D-1（#4）专辑名空白过滤

`PlayerScreen.kt` `PlayerTrackInfo`（锚：`track.artistsText + (track.albumName…`）→

```kotlin
text = track.artistsText +
    (track.albumName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
```

- 验收判据：专辑名为 null/blank/空串的曲目副标题 = 纯艺人名，无末尾 " · "；
  正常专辑名显示不变（与 TrackRow.kt:60 同过滤口径）。

### 契约 D-2（#6）TrackRow 前置槽门控 + 封面叠层指示

`ui/components/TrackRow.kt` `leading` lambda（锚：`Box(Modifier.width(28.dp)`）：

```kotlin
leading = {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // 28dp 指示槽仅序号页挂载（v6 #6）：index==null 页零槽——
        // 封面贴齐 12dp 行缘，消除常设槽 28dp 空白缩进
        if (index != null) {
            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                if (isCurrent) {
                    val on = rememberBlink()
                    Icon(
                        imageVector = PixelIcons.Waveform,
                        contentDescription = null,
                        tint = PixelColors.pxPrimary.copy(
                            alpha = if (!isPlaying) 0.25f else if (on) 1f else 0.25f,
                        ),
                        modifier = Modifier.size(14.dp),
                    )
                } else {
                    PixelText(index.toString(), style = PixelTypography.mono,
                        color = PixelColors.pxTextDim, maxLines = 1)
                }
            }
        }
        Box {  // 封面容器：index==null 且当前行时叠层承载播放中指示
            TrackCover(
                track = track,
                sizePx = 96,
                modifier = Modifier.size(44.dp),
                corner = 5.dp,
                contentDescription = null,
            )
            if (isCurrent && index == null) {
                // 半透 scrim（PixelColors.pxScrim 0x9E000000/62%——既有
                // 遮罩令牌，主题包可覆写，与 PixelOverlays 遮罩同族）+ 中心
                // Waveform；切角与 TrackCover 显式同形（steps=2, step=2）
                Spacer(
                    Modifier
                        .matchParentSize()
                        .clip(PixelCornerShape(steps = 2, step = 2.dp))
                        .background(PixelColors.pxScrim),
                )
                val on = rememberBlink()
                Icon(
                    imageVector = PixelIcons.Waveform,
                    contentDescription = "正在播放",
                    tint = PixelColors.pxPrimary.copy(
                        alpha = if (!isPlaying) 0.25f else if (on) 1f else 0.25f,
                    ),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(20.dp),
                )
            }
        }
    }
},
```

- 新增 import：`androidx.compose.foundation.background`、
  `androidx.compose.ui.draw.clip`、`io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape`。
- 参数定稿（cand-b 并入，与上方代码块一致）：scrim=`PixelColors.pxScrim`（0x9E/62%）、
  图标 20dp、闪烁 alpha 规则与既有槽位分支逐值相同；
  `contentDescription="正在播放"`（QueueRow 同文案）。
- 裁决理由（vs 标题左侧/行尾方案）：`PixelListItem` `selected=isCurrent` 已给
  3dp 主色条+主色标题——缺的是**波形闪烁**这一动态指示；叠封面中心零位移
  （封面位置固定不跳）、不占文本宽、与封面一体裁角。标题左侧方案在当前性
  翻转时标题横跳；行尾方案与时长/来源徽标争抢。
- 验收判据：
  - HistoryScreen/SearchScreen（index 恒 null）：非当前行封面左缘 = 12dp = x≈39px
    （原 40dp/124px 缩进消除），与节头 x=39px 共线；
  - 同两屏当前行：封面中心半透明罩+波形，播放中 530ms 闪、暂停恒暗；
    `selected` 3dp 主色条+主色标题照旧；
  - PlaylistScreen（index!=null）：28dp 槽与序号/波形替换原样不变。

**回归面（域 D）**：TrackRow 仅三调用点（Search/History/Playlist）；PlaylistScreen
恒传 index 走旧路径零变化。

---

## 7. 域 E：LibraryTab/ArchivesTab/PixelText/PixelSurface/ThemePackSheet/DownloadsScreen（#8 + #9）

### 契约 E-1（#8）空态收口 + 空库序重排

1. `ui/pixel/PixelText.kt` `PixelEmptyState`（锚：`modifier = modifier.padding(32.dp)`）：
   → `modifier.padding(horizontal = 32.dp, vertical = 12.dp)`；
   `Spacer(Modifier.height(16.dp))`（icon→title）→ `8.dp`；
   `Spacer(Modifier.height(16.dp))`（supporting→button）→ `12.dp`；
   title→supporting 的 `6.dp` 不动。
   改后内容高 ≈ 12+12+48+8+24+6+16+12+40 = **178dp**（原 ~230dp）。
2. `LibraryTab.kt` 两处（列表分支 + 网格分支）与 `ArchivesTab.kt` 空态
   `Modifier.fillMaxWidth().heightIn(min = 200.dp)` → `heightIn(min = 140.dp)`
   （v5 防压扁下限随收紧同步下调；内容 178>140 时不再起约束作用，纯保底）。
3. **结构性裁决（必须，纯值收紧数学不成立）**：`LibraryTab` 空库（`list.isEmpty()`）
   时 item 序改为 **library_header → empty → recent_header → recent_row →
   bottom_space**（非空序不变：recent_header → recent_row → library_header →
   items → bottom_space）。列表/网格两分支同改。
   - 算术证明：首屏上半部（QuickActions56+两节头 ~52×2+recent 卡排 ~180）≈336dp，
     视口 466dp → 空态剩余窗 **~130dp**；空态最小可行内容（含 48dp 图标+40dp
     Medium 钮）压到极限 ~150dp，**任何 padding 值都无法让按钮完整进窗**——
     唯一零裁剪方案是把空态上移。换序只在空库态发生（歌单就位后恢复原序）。
   - 网格分支 `span = { GridItemSpan(maxLineSpan) }` 属性随行不变。
   - 验收判据：空库+有最近播放记录时「立即同步」钮底缘 ≤ y=1917（含 6048/
     6190/像素三主题）；像素主题离线态同样完整（banner 行在顶不在底）。
   - 影响面：仅空库态 item 序；`PullToRefreshBox` 可滚依赖不变（LazyColumn/
     LazyVerticalGrid 照常在）。

### 契约 E-2（#9）双行 2dp 行距补漏

| 位置 | 改法 |
|---|---|
| `ThemePackSheet.kt` `ThemePackRow`（锚：`supporting?.let {`） | let 内 `PixelText` 前插 `Spacer(Modifier.height(2.dp))`；补 import `androidx.compose.foundation.layout.height` |
| `DownloadsScreen.kt` `DownloadRow`（锚：`downloadSubtitleLine(…)?.let { line ->`） | let 内 `PixelText` 前插 `Spacer(Modifier.height(2.dp))`（`height` 已导入） |
| `PixelSurface.kt` `PixelListItem`（锚：supporting `PixelText` 块） | `style = PixelTypography.bodySm` → `style = if (supportingMaxLines > 1) PixelTypography.bodySm.copy(lineHeight = 18.sp) else PixelTypography.bodySm`；补 import `androidx.compose.ui.unit.sp` |

- #9.3 裁决说明（勘误表）：审计按「主副标题 0dp」开 Spacer 方——该处 2dp 已
  存在；实测 0px 是 `supportingMaxLines>1`（SettingsScreen 服务器 tile :151 /
  AboutSheet :72）多行 supporting 的**行内换行距**（11sp 字/16sp 行高，回退
  CJK 字形吃满行框）。行高 +2sp 只作用多行槽，单行 supporting 全站零变化。
- 验收判据：ThemePackSheet 选行/下载行主副标题缝 = 2dp（uiautomator 行框差
  ≥6px）；设置页服务器 tile 三行 ping 错误文案行缝 ≥2px 可见。

**回归面（域 E）**：
- `PixelEmptyState` 全局收紧影响全部调用点（Search×3/Player/Lyrics×3/Queue/
  History/Downloads/Archives/Playlist/PixelGallery）——多为 fillMaxSize 居中型，
  垂直 padding 收紧只收边距、间距各 -8/-4dp，整体观感略紧凑，无双态风险。
- `heightIn` 140 对 Loading/Error 态无关（不同分支）。

---

## 8. 实施域划分与依赖排序

| 域 | 文件（零重叠） | 契约 |
|---|---|---|
| A | `feature/player/QueueScreen.kt` | A-1 |
| B | `ui/components/AppScaffold.kt`、`ui/pixel/PixelEffects.kt` | B-1、B-2、E-0 |
| C | `feature/player/MiniPlayer.kt` | C-1、C-2 |
| D | `feature/player/PlayerScreen.kt`、`ui/components/TrackRow.kt` | D-1、D-2 |
| E | `feature/home/LibraryTab.kt`、`feature/home/ArchivesTab.kt`、`ui/pixel/PixelText.kt`、`ui/pixel/PixelSurface.kt`、`feature/settings/ThemePackSheet.kt`、`feature/downloads/DownloadsScreen.kt` | E-1、E-2 |

**依赖与排序**：文件域两两无交集，全部改动为加性 API/局部逻辑——编译无先后
依赖。风险排序建议 **B 先行真机验证**（P0+P1、壳层布局重排），A/C/D/E 可并行；
E-0 在域 B 内部前置（B-1 调用依赖新参）。

## 9. 真机走查表（MIX Flip <DEVICE_ID>，332.3dp）

| # | 屏/路由 | 主题 | 期望现象 |
|---|---|---|---|
| 1 | home→player→queue | 任一 | 非当前行静止无暗红底/Trash；左滑即显红底，松手回弹后消失 |
| 2 | home | 6048 | nav_bg 仅在 TabBar+手势区，蕾丝完整贴带顶；MiniPlayer 区纯壁纸+胶囊 |
| 2 | settings/search/playlist 任意子页 | 6048、6190 | 全屏零 nav_bg；pendant 上下同色壁纸不腰斩 |
| 2 | home | 像素 | TabBar+手势区 pxSurface 实底不变 |
| 3 | player、lyrics | 任一+飞行模式断服 | 顶部无 banner 无亮壁纸断层，壁纸铺到 y=0 |
| 3 | home | 任一+离线 | 状态栏+提示条连续同色 warn@0.10，无三层夹心 |
| 4 | player | 无专辑名曲（如 B 站/上传源） | 副标题纯艺人名无尾部 " · " |
| 5 | 任意页底 MiniPlayer | 6190 | 进度条滑入挂件下，586..835px 死区消失 |
| 6 | history、search 结果 | 任一 | 封面左缘 x=39px；当前行封面中心罩+波形闪 |
| 6 | playlist | 任一 | 序号/波形槽原样无回归 |
| 7 | 任意子页 MiniPlayer | 像素 | 封面左缘 x=39px（原 65px 右偏消除） |
| 8 | home 空库+有最近播放 | 6048、像素、离线态 | 「立即同步」完整入首屏底缘≥y=1917 之上 |
| 9 | 设置→主题包 sheet、downloads、设置服务器 tile | 任一 | 主副标题缝 2dp；三行错误文案行缝可见 |

## 10. 回归面总表

| 改动 | 潜在影响 | 处置 |
|---|---|---|
| 外层 Column 透明化（B-1） | 像素主题子页手势垫 pxSurface→透明；home 转场底栏瞬时 -16dp | 记为有意变更，QA 复核 |
| MiniPlayerSlot `navBgActive` 透底语义变（B-1，零代码） | nav_bg 包子页 MiniPlayer 浮 main_bg | 修复目标本身 |
| `isBottomBarEmpty` 死代码（B-1） | — | 删除或改注释 |
| OfflineBanner sheet 门控（B-2） | login/onboarding 失离线 banner | 有意变更（sheet 同集抑制） |
| `paintDecorBackground` 新参（E-0） | 现有调用点不传零变化 | 编译保证 |
| 进度条 end=38（C-1） | 线段穿挂件画布透明区——图案缝隙可能透线段像素 | 可接受（图案在上层收边） |
| TrackRow 槽门控（D-2） | index==null 列表全列左移 28dp——History/Search 全行 | 修复目标；PlaylistScreen 不变 |
| PixelEmptyState 收紧（E-1） | 15 调用点统一 -52dp 内容高 | 全局走查表 #8 行复核 |
| 空态上移（E-1） | 空库态节序变化（歌单出现后恢复） | 验收判据限定空库态 |
| PixelListItem 行高 +2sp（E-2） | 仅 `supportingMaxLines>1` 行高 +2sp/行——SettingsScreen:151、AboutSheet:72 | 单行槽零变化 |
