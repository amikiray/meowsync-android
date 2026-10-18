# 候选实施规格 B：themepack-visual-v8 —— 胶囊 MiniPlayer 封面正圆化

基线：HEAD `7a55f01`（v7 推送后）。输入审计：`.devin/specs/themepack-visual-v8-audit.md`。
用户诉求（原文）：「帮忙把椭圆播放控件的方形专辑封面也改成圆形的，弧度和左右边框相同，保持优雅，使用ctoflow」。

本规格自足：实施者按「跨域契约 [canonical]」逐条执行即可，无需追问。所有锚点引文均唯一性命中目标文件。

---

## 1. 现状核对（独立复核，非转述审计）

### 1.1 形状通路

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/components/CoverImage.kt`：

- 双 `CoverImage` 重载（`url: String?` / `urls: List<String>?`）+ `TrackCover` 薄转发层。`urls` 版是唯一实现体，内部硬建形状：
  `val shape = PixelCornerShape(steps = if (steps >= 0) steps else if (corner >= 8.dp) 3 else 2, step = 2.dp,)`
- 三层共一 clip：`Box(modifier.clip(shape))` 包住 `CoverPlaceholder`（`pxSurfaceHi` 底 + `Music` 图标 / `mini_cover` decor 图）、`AsyncImage(ContentScale.Crop)`、描边层 `Spacer(Modifier.fillMaxSize().pixelBorder(1.dp, borderColor, shape))`。
- 审计「一处 clip 全层生效」属实：占位、图像、描边三层均在外层 `clip(shape)` 之内，改形状不必分层改。

### 1.2 描边回落语义（关键约束）

`app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/pixel/PixelShapes.kt`：

- `internal fun Shape.toPixelPath(size, density)` 的 `else` 分支：`else -> pixelPath(size, 2, with(density) { 2.dp.toPx() })` ——任何非 `PixelCornerShape`/`PixelTopCornerShape` 形状落入「2 阶 2dp 阶梯切角」兜底路径。
- `pixelBorder` → `toInsetPixelPath`（各边内缩半幅再 `Stroke(width, join=Miter)`，stroke 外边贴齐布局界）→ `toPixelPath`。
- **结论**：把 `RoundedCornerShape`/`CircleShape` 直接塞进既有 `pixelBorder` 会画出阶梯矩形边框，而非圆形描边。圆形封面必须走 foundation `Modifier.border(width, color, shape)`——其对 `Outline.Rounded`（`RoundedCornerShape(percent=50)` 作用于正方形即产 Rounded outline）按真实轮廓描边，且描边内缩半幅、外边贴齐形状界（与 `pixelBorder` 的 S4.2 内缩语义等价，不外渗）。

### 1.3 胶囊几何与门控

- `ui/components/MiniPlayerSlot.kt`：胶囊底图 Spacer 链 `matchParentSize().padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(percent = 50)).paintDecorBackground(...)`。槽内容行高 56dp → 胶囊高 48dp，左右端帽 = R=24dp 正半圆。「弧度与左右边框相同」= 封面正方形上 50% 圆角 = 正圆（40dp → R=20dp）。
- `feature/player/MiniPlayer.kt`：`val capsuleActive = decor.miniPlayerBgPath?.let { rememberDecorPainter(it) }?.state?.collectAsState()?.value is AsyncImagePainter.State.Success` —— 与 `MiniPlayerSlot` 同源自订阅 coil Path 链，Success 门控。该布尔已同时驱动进度线内缩（`if (capsuleActive) ... padding(start = 38.dp, end = 38.dp)`）与行内边距（`padding(start = if (capsuleActive) 20.dp else 12.dp, end = 12.dp)`），封面形状可直接复用同一布尔，零复制订阅。
- 现行封面调用：`TrackCover(track = item.track, sizePx = MINI_COVER_PX, modifier = Modifier.size(40.dp), contentDescription = null, steps = if (capsuleActive) 0 else 2, placeholderPath = decor.miniCoverPath,)`——胶囊态 `steps=0` = `PixelCornerShape` 退化直角矩形（v4 §0#13 有意去阶梯）。本批将胶囊态从「退化矩形」升级为「正圆」；`steps=0` 语义本身保留（向后兼容，其它调用点无此用法但 API 不删）。

### 1.4 影响面勘察（审计未覆盖处，已核实）

- `PlayerScreen.kt` 的大封面是私有 `PlayerCover`/`PlayerCoverPlaceholder`，**不走 `CoverImage`/`TrackCover`**——加参数天然不波及，无需额外门控。
- `PlaylistScreen.kt` 私有 `PlaylistCover` 已在 `Modifier.pixelShadow(shape = PixelCornerShape(steps = 3, step = 2.dp))` 上传 `Shape` 类型参数——「调用方注入 Shape」是仓库既有先例，非新范式。
- 全部 11 处外部 `CoverImage`/`TrackCover` 调用点（QueueScreen、DownloadsScreen、ArchivesTab、LibraryTab×3、TrackRow、SearchScreen、HistoryScreen、PlaylistScreen、TrackMenuSheet、MiniPlayer）均用**具名实参**——在签名末尾追加带默认值参数零破坏。
- `commonTest` 存在且已有对 `internal` 纯函数的测试先例（`MiniPlayerSeekTest` 测 `miniSeekTargetMs`/`pendingSeekSettled`）——抽出可测纯函数符合仓库惯例。

---

## 2. 缺陷 → 修复对照

| # | 缺陷（胶囊态，QQ 主题包如 6048） | 修复 |
|---|---|---|
| D1 | 40dp 封面为直角方形（`steps=0` 退化矩形），与胶囊左右 R=24dp 正圆帽并置，曲率断裂突兀 | 胶囊态封面 clip 改 `CircleShape`（=`RoundedCornerShape(percent=50)`，与胶囊 clip 同一形状定义在正方形上的表现），40×40 → R=20 正圆 |
| D2 | 若仅改 clip 而描边仍走 `pixelBorder`，非像素形状回落 `pixelPath(size,2,2dp)` → 圆图配方阶梯框，比现状更劣 | 描边按形状族分流：像素形状族走 `pixelBorder`，非像素形状走 `Modifier.border(1.dp, pxBorder, shape)`，宽/色与现行一致 |
| D3 | 占位层（`pxSurfaceHi`+图标/`mini_cover` decor 图）若未同步圆形，加载/失败时露出方角 | 占位层本就在外层 `clip(shape)` 内，形状参数化后自动同圆裁切，无需分层改动 |
| D4 | 非胶囊像素态（无 `mini_player_bg` 或解码未 Success）必须保持 2 阶切角像素语言，不得圆化 | 形状注入以既有 `capsuleActive` 布尔为唯一门控；`capsuleActive=false` 时形状参数为 `null`，走原 PixelCornerShape 推导（steps=2），逐像素不变 |

---

## 3. 开放点裁决（唯一裁决 + 落选备查）

### 裁决 A（形状注入面）：`shape: Shape? = null` 覆盖参数

双 `CoverImage` 重载与 `TrackCover` 末尾追加 `shape: Shape? = null`。`null` = 现行 `corner`/`steps` → `PixelCornerShape` 推导路径；非 `null` = 接管 clip 与描边形状，`corner`/`steps` 推导不生效（KDoc 明写优先级）。

- **理由**：改动集中在 `CoverImage` 实现体一处，三个签名各加一尾参；具名实参调用点零改；像素默认路径逐字节不变；「调用方注入 Shape」有 `pixelShadow(shape=)` 先例。

### 裁决 B（描边分流）：按形状族谓词分流，非「参数非空」分流

描边层：`effectiveShape.isPixelShape()` → `Modifier.pixelBorder(1.dp, borderColor, effectiveShape)`；否则 → `Modifier.border(1.dp, borderColor, effectiveShape)`。谓词 `isPixelShape()` = `this is PixelCornerShape || this is PixelTopCornerShape`，与 `toPixelPath` 的 `when` 覆盖域严格同集——凡 `toPixelPath` 会走 `else` 兜底（画错阶梯）的形状，一律转 foundation `border`。

- **理由**：若按「参数是否传入」分流，调用方显式传 `PixelCornerShape` 时会把像素路径送进 foundation border（`Outline.Generic` 描边内缩语义不同，行为漂移）；按形状族分流则语义与 `toPixelPath` 分支一一对应，可单测。

### 裁决 C（形状值）：`CircleShape`

调用点传 `if (capsuleActive) CircleShape else null`。`CircleShape` 在 foundation 中即 `RoundedCornerShape(percent=50)`，作用于 40×40 正方形产 `Outline.Rounded`、四角半径 20dp = 正圆；与胶囊 `clip(RoundedCornerShape(percent = 50))` 同曲率定义，满足「弧度与左右边框相同」。

- **理由**：`CircleShape` 语义直书「正圆」；与胶囊形状式同宗（同为 50% RoundedCornerShape），几何等价可由形状定义推出而非约定巧合。

### 裁决 D（门控）：复用 `capsuleActive`，不新增订阅

封面形状布尔即 `MiniPlayerBody` 既有 `capsuleActive`（decor painter Success）。`steps = if (capsuleActive) 0 else 2` 实参**保留原样**：`shape` 非空时它被忽略，但保留它让「形状参数若断线」的退化形态仍是矩形（v4 基线）而非阶梯框——防御性零成本。

### 落选方案备查

- **(b) 扩 `toPixelPath` 通用 `Shape.createOutline`**：动共享像素路径层——`pixelBorder`/`pixelShadow`/`pixelFrame` 全部调用点（按钮/面板/列表项/封面）回归面过大，且像素描边「阶梯=设计语言」本就不该泛化成任意轮廓描边。**否决**。
- **(c) 封装独立「圆形封面」组合件**：`CoverImage` 的 clip/描边/候选链/占位全在实现体内，外部包 clip 无法消除内层 `pixelBorder` 方框；复制 ~80 行取图逻辑为单一调用点服务，维护面翻倍。**否决**。
- **(d) `steps` 语义扩展（如 `steps=-2` 表圆形）**：在 `Int` 上编码形状类别，类型不安全、不可组合，`TrackCover`/`CoverImage` 的 KDoc 契约变脏。**否决**。
- **(e) `Modifier.clip` 外层套 `CircleShape` 而不动 `CoverImage`**：见 (c)——内层方描边不可消除。**否决**。

---

## 4. 跨域契约 [canonical]

### 4.1 `ui/pixel/PixelShapes.kt` —— 新增谓词（文件尾追加）

```kotlin
/** 像素描边通路原生支持的形状族——与 [toPixelPath] `when` 覆盖域同集。 */
internal fun Shape.isPixelShape(): Boolean =
    this is PixelCornerShape || this is PixelTopCornerShape
```

`toPixelPath`/`pixelBorder`/`pixelShadow`/`pixelFrame`/`pixelPressable` **一律不改**。

### 4.2 `ui/components/CoverImage.kt` —— 签名与实现体

新增 import：`androidx.compose.foundation.border`、`androidx.compose.ui.graphics.Shape`、`io.github.aimkiray.meowsync.ui.pixel.isPixelShape`。

**签名一**（`url` 重载，现参数序列 `url, modifier, corner, contentDescription, steps, placeholderPath`）：末尾追加 `shape: Shape? = null,`；转发体同步加 `shape = shape,`。

**签名二**（`urls` 重载，同参数序列）：末尾追加 `shape: Shape? = null,`。

**签名三**（`TrackCover`，同参数序列）：末尾追加 `shape: Shape? = null,`；转发体同步加 `shape = shape,`。

**实现体改法**（仅 `urls` 版 `CoverImage`）：将现有 `val shape = PixelCornerShape(...)` 一行改为：

```kotlin
// shape 参数非 null 时接管 clip 与描边形状（corner/steps 推导不生效）；
// null = 现行 PixelCornerShape 像素路径
val effectiveShape = shape ?: PixelCornerShape(
    steps = if (steps >= 0) steps else if (corner >= 8.dp) 3 else 2,
    step = 2.dp,
)
```

外层 `Box(modifier.clip(shape))` → `Box(modifier.clip(effectiveShape))`。

描边层 `Spacer(Modifier.fillMaxSize().pixelBorder(1.dp, borderColor, shape))` → 按形状族分流：

```kotlin
// 像素形状族走 pixelBorder（阶梯/矩形描边，与 toPixelPath 覆盖域同集）；
// 非像素形状（CircleShape 等）走 foundation border——pixelBorder 的
// toPixelPath else 分支会把它们回落成 2 阶阶梯框
Spacer(
    Modifier
        .fillMaxSize()
        .then(
            if (effectiveShape.isPixelShape()) {
                Modifier.pixelBorder(1.dp, borderColor, effectiveShape)
            } else {
                Modifier.border(1.dp, borderColor, effectiveShape)
            },
        ),
)
```

（局部变量更名 `shape`→`effectiveShape` 是为避免与新增形参 `shape` 遮蔽冲突；`borderColor`/`urlIndex`/url 链不动。）

**KDoc 增补**（`CoverImage` doc 内 `steps` 语义段之后追加一句）：`shape` 非 null 时覆盖 `corner`/`steps` 推导接管 clip 与描边形状；像素形状族（`PixelCornerShape`/`PixelTopCornerShape`）走 `pixelBorder`，其余形状走 foundation `border`（同 1dp `pxBorder`）。

### 4.3 `feature/player/MiniPlayer.kt` —— 调用点与纯函数

新增 import：`androidx.compose.foundation.shape.CircleShape`。

**新增纯函数**（文件底部 private 常量区附近，`internal` 供 commonTest）：

```kotlin
/**
 * 胶囊态 MiniPlayer 封面形状：胶囊激活（mini_player_bg 解码 Success）→
 * `CircleShape` 正圆（= `RoundedCornerShape(percent=50)` 作用于正方形，
 * 与胶囊 `clip(RoundedCornerShape(percent = 50))` 同曲率，弧度同左右圆帽）；
 * 非胶囊 → null，走 `CoverImage` 默认 PixelCornerShape 阶梯切角路径。
 */
internal fun miniCoverShape(capsuleActive: Boolean): Shape? =
    if (capsuleActive) CircleShape else null
```

（需 `androidx.compose.ui.graphics.Shape` import。）

**调用点改法**（`TrackCover(...)` 一处）：实参 `steps = if (capsuleActive) 0 else 2,` **保留**（`shape` 非空时被忽略；作断线退化兜底——矩形而非阶梯框），在其后追加：

```kotlin
// v8 §0：胶囊态封面正圆——与胶囊圆帽同 50% 曲率；shape 接管
// clip+描边（像素族分流见 CoverImage），非胶囊 null=原 steps=2
shape = miniCoverShape(capsuleActive),
```

**注释更新**：文件头 doc 中「40dp `TrackCover`（steps=2 切角 + 1dp 描边；胶囊态 steps=0 退化矩形——v4 §0#13，阶梯切角与圆胶囊轮廓冲突）」句尾追加「；v8 胶囊态改 `CircleShape` 正圆（与圆帽同曲率）」；`steps` 行上方注释「v4 §0#13：胶囊态封面改 steps=0…」追加一句「v8 起胶囊态由 `shape` 接管，steps=0 仅作兜底」。

### 4.4 不改清单（硬约束再确认）

- `PixelShapes.kt` 除新增 `isPixelShape` 外零改；`MiniPlayerSlot.kt` 零改；`coverRequestPx`/`trackCoverUrls`/`LocalServerUrlProvider`/`LocalDownloadedCovers` 零改。
- 无 `Modifier.paint`；无新依赖；全部改动位于 commonMain（`CircleShape`/`Modifier.border` 均为 common 可用 API）。
- 触控/语义/手势带/a11y/进度线/挂件逻辑零改；`MINI_COVER_PX`/`coverThumbUrlCandidates` 不动。
- 其余 10 处 `CoverImage`/`TrackCover` 调用点**零改**（新参带默认值）。

---

## 5. 域划分与契约

| 域 | 文件 | 职责 | 本批改动 |
|---|---|---|---|
| 像素形状层 | `ui/pixel/PixelShapes.kt` | 形状族谓词 + 既有路径/描边/投影原语 | 仅追加 `isPixelShape()` |
| 封面组件层 | `ui/components/CoverImage.kt` | clip+描边形状解析、候选链取图、占位 | 三个签名加 `shape` 尾参；实现体 `effectiveShape` + 描边分流 |
| 迷你条内容层 | `feature/player/MiniPlayer.kt` | capsuleActive 门控、封面调用 | 调用点加 `shape=`；新增 `miniCoverShape` |
| 槽壳层 | `ui/components/MiniPlayerSlot.kt` | 胶囊底图/chrome | 零改（消费方协议不变） |

层间契约：`MiniPlayer` 只产出 `Shape?`，`CoverImage` 负责「形状→clip+描边」一致性，`PixelShapes` 提供族判定——形状语义决策不出 MiniPlayer 域，描边实现细节不出 CoverImage 域。

---

## 6. 测试规格

### 6.1 可单测面（commonTest，无设备）

新增 `app/src/commonTest/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayerCoverShapeTest.kt`：

- `miniCoverShape(true)` 返回值 `== CircleShape`（`CircleShape` 是 `RoundedCornerShape` 实例，等值成立）；且 `is RoundedCornerShape` 成立——固化「与胶囊同形状定义」契约。
- `miniCoverShape(false)` 返回 `null`——固化「非胶囊走默认像素路径」契约。

新增 `app/src/commonTest/kotlin/io/github/aimkiray/meowsync/ui/pixel/PixelShapePredicateTest.kt`：

- `PixelCornerShape().isPixelShape()`、`PixelCornerShape(0)`、`PixelTopCornerShape()` → `true`（含 steps=0 退化矩形——仍属像素族，走 `pixelBorder` 矩形描边，语义正确）。
- `CircleShape`、`RoundedCornerShape(50)`、`RoundedCornerShape(4.dp)`、`RectangleShape` → `false`——固化分流谓词与 `toPixelPath` `when` 覆盖域同集。

`Modifier.border`/`pixelBorder` 渲染输出、`clip` 结果不可单测（drawscope/组合环境），留目检。

### 6.2 须真机目检面（MIX Flip 1080×2340 或等效）

- QQ 主题包（`mini_player_bg` 解码 Success）下胶囊 MiniPlayer：封面呈正圆、1dp `pxBorder` 圆形描边贴缘、无阶梯/方角残留；封面左缘仍在左帽弦约束内（start 20dp 不变，圆封面外接方同 40dp，几何收敛不劣化）。
- 同一胶囊内占位态（断网/无封面 URL）：`pxSurfaceHi`+图标/`mini_cover` decor 图同圆裁切，描边一致。
- 像素主题（无主题包）/胶囊 Loading-Error 回落态：封面恢复 2 阶阶梯切角，与变更前逐像素一致。
- 胶囊↔像素切换瞬间（卸载/装载主题包）：无闪烁错位——`capsuleActive` 与封面形状同帧切换。
- 全站抽查：队列行（steps=2）、歌单卡（steps=3）、TrackRow、下载行、搜索/历史行、歌单详情大封面（steps=3+pixelShadow）、播放器大封面（PlayerCover 自有路径）、TrackMenuSheet 封面——全部零变化。

---

## 7. 验收标准（逐条可验证）

1. 构建：`:app:compileDebugKotlinAndroid` 与 iOS common 编译通过；无新依赖、无 `Modifier.paint`。
2. 胶囊态封面在 40×40dp 上渲染为正圆（四角各 R=20dp 弧），与胶囊左右端帽同为 50% 曲率族。
3. 胶囊态封面描边为沿圆周的 1dp `pxBorder` 色线（foundation `border`），无阶梯角、无半幅外渗染色相邻行。
4. 胶囊态加载中/失败/无 URL 时占位层（含 `mini_cover` decor 图与 Music 图标两种）均圆形裁切，描边圆形一致。
5. 非胶囊态（无 `mini_player_bg`、Loading、Error 任一路径）封面 = 2 阶阶梯切角 + `pixelBorder` 阶梯描边，与基线逐像素一致。
6. `steps = if (capsuleActive) 0 else 2` 实参仍在调用点；`shape = miniCoverShape(capsuleActive)` 同行追加；`capsuleActive` 布尔唯一定义一处、无新 painter 订阅。
7. `isPixelShape` 与 `toPixelPath` 的 `when` 分支覆盖域同集（单测固化）。
8. 其余 10 处 `CoverImage`/`TrackCover` 调用点源文件零 diff；`PixelShapes.kt` 除文件尾新函数外零 diff；`MiniPlayerSlot.kt`/`PlayerScreen.kt` 零 diff。
9. 新增两个 commonTest 文件全部断言通过（`testDebugUnitTest` 绿）。
10. 触控/语义/seek 手势带/长按菜单/挂件/进度线行为无回归（手测）。

---

## 8. 回归面清单

| 面 | 风险 | 缓释 |
|---|---|---|
| `CoverImage` 默认路径（shape=null） | 变量更名误伤 clip/描边绑定 | `effectiveShape` 在两处消费点全部替换；diff 审阅 |
| `TrackCover`/`CoverImage(url)` 转发 | 漏传 `shape` 致参数静默失效 | 签名三处 + 转发两处成对核对；编译期具名参数不存在静默丢失 |
| foundation `border` 描边几何 | 与 `pixelBorder` 内缩半幅语义差异致外渗 | foundation border 对 Rounded outline 自带半幅内缩；目检第 3/4 条覆盖 |
| 显式传像素形状进 `shape` 的未来调用方 | 若按参数分流会走错描边 | 按族谓词分流（裁决 B）已免疫 |
| 胶囊弦几何 | 圆封面外接方仍为 40dp，左缘 x_min≈18.73dp 约束不变 | start padding 未动；圆形是方形的内接子集，探出量只减不增 |
| `capsuleActive` 切换重组 | 形状切换帧错位 | shape 为重组期值参数，与 clip 同帧生效 |
| iOS 端 | `CircleShape`/`border` 为 common API | commonTest 双端可跑；iOS 目检属常规回归 |
| `steps=0` 语义 | 保留 API 但无活调用 | 作为 `shape` 断线兜底保留，非死代码删除对象 |
