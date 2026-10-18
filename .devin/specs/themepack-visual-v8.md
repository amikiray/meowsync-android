# 规格（定稿）：themepack-visual-v8 —— 胶囊 MiniPlayer 封面正圆化

状态：实施规格（定稿——cand-a 为规格源；cand-b 同构候选作废。
并入 cand-b 断言精度：`miniCoverShape(true)` 校验 `is RoundedCornerShape`
+ 等值 `CircleShape`——固化「与胶囊同形状定义」契约而非仅单例引用）。
基线：HEAD `7a55f01`（v7 推送后）。输入：`themepack-visual-v8-audit.md`。
设备参照：MIX Flip 1080×2340（density ≈3.25）。

用户诉求（原文）：「帮忙把椭圆播放控件的方形专辑封面也改成圆形的，弧度和左右边框相同，保持优雅，使用ctoflow」。
诉求裁决：「弧度和左右边框相同」= 与胶囊左右端帽同族的正圆曲率（端帽即半径 24dp 的正半圆；40dp 封面 → 半径 20dp 正圆）。半径数值本就不同（端帽 R24 / 封面 R20），「相同」指同为正圆、无阶梯段、无椭圆畸变。仅胶囊态生效；非胶囊像素态与全站其它封面位零变化。

---

## 1. 现状核对（均已实读源码复核，引文唯一性命中）

| # | 条目 | 核对结果 |
|---|---|---|
| 1 | 胶囊 MiniPlayer 封面调用 | `app/src/commonMain/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayer.kt` 中 `TrackCover(track = item.track, sizePx = MINI_COVER_PX, modifier = Modifier.size(40.dp), …, steps = if (capsuleActive) 0 else 2, placeholderPath = decor.miniCoverPath)`——胶囊态 `steps=0` = `PixelCornerShape` 退化**直角矩形**（v4 §0#13 有意去阶梯：阶梯切角与圆胶囊轮廓冲突）；非胶囊态 `steps=2` 阶梯切角。**核对属实** |
| 2 | 形状通路 | `app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/components/CoverImage.kt` 候选链版 `CoverImage` 内 `val shape = PixelCornerShape(steps = if (steps >= 0) steps else if (corner >= 8.dp) 3 else 2, step = 2.dp)`；`Box(modifier.clip(shape))` 与 `Spacer(Modifier.fillMaxSize().pixelBorder(1.dp, borderColor, shape))` 共用此 shape。`TrackCover` 为薄转发层。**核对属实** |
| 3 | 描边约束（关键） | `app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/pixel/PixelShapes.kt`：`internal fun Shape.toPixelPath(size: Size, density: Density): Path = when (this) { is PixelCornerShape -> …; is PixelTopCornerShape -> …; else -> pixelPath(size, 2, with(density) { 2.dp.toPx() }) }`——非像素 Shape 一律回落 `steps=2` 阶梯路径。`pixelBorder` 经 `toInsetPixelPath` → `toPixelPath`，把 `CircleShape` 直传会画出错误的阶梯边框。**核对属实** |
| 4 | 胶囊端帽几何 | `app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/components/MiniPlayerSlot.kt` 胶囊底图 Spacer `.matchParentSize().padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(percent = 50)).paintDecorBackground(…)`；MiniPlayer 内容行 `Modifier.height(56.dp)` → 胶囊高 48dp、端帽 = R24 正半圆。**核对属实** |
| 5 | 三层同 clip | `CoverImage` Box 内：`CoverPlaceholder(Modifier.fillMaxSize(), path = placeholderPath)`（pxSurfaceHi 底 + Music 图标 / `mini_cover` decor 图 `Image(ContentScale.Crop)`）+ `AsyncImage(ContentScale.Crop)` + `Spacer(pixelBorder)` 三层共在外层 `clip(shape)` 之内。**核对属实** |
| 6 | capsuleActive 门控 | `MiniPlayer.kt` `val capsuleActive = decor.miniPlayerBgPath?.let { rememberDecorPainter(it) }?.state?.collectAsState()?.value is AsyncImagePainter.State.Success`——painter Success 门控，与 MiniPlayerSlot 同源。**核对属实** |
| 7 | 大封面不经 CoverImage | `PlayerScreen.kt` `private fun PlayerCover` 自构 `val shape = PixelCornerShape(steps = 3, step = 2.dp)` + `pixelShadow` + `clip(shape)`，**完全不经 CoverImage/TrackCover**——本批签名扩展天然不触达。审计未单列此条，补充确认 |
| 8 | 既有 border 依赖 | 仓内 `app/src` 零 `import androidx.compose.foundation.border` / 零 `.border(` 调用——`Modifier.border` 为首用；依赖 `compose.mp.foundation` 已在 commonMain（`app/build.gradle.kts` `implementation(libs.compose.mp.foundation)`），**不新增依赖** |
| 9 | 调用点全为名参 | `CoverImage`/`TrackCover` 全部调用点（MiniPlayer、QueueScreen、TrackRow、TrackMenuSheet、LibraryTab×3、DownloadsScreen、ArchivesTab、SearchScreen、HistoryScreen、PlaylistScreen）均用命名实参——形参表尾追加 `shape: Shape? = null` 源码/行为双兼容 |
| 10 | commonTest 可引 compose 型 | `commonTest` 已引 `androidx.compose.ui.graphics.Color`（ThemePackStoreTest）、`androidx.compose.ui.unit.Dp/LayoutDirection`（AdaptiveLayoutTest）——`Shape`/`CircleShape` 纯类判分类测试无需 UI 测试运行时 |

---

## 2. 缺陷 → 修复对照

| # | 缺陷（现状） | 根因 | 修复（本规格） |
|---|---|---|---|
| D-1 | 胶囊态封面为直角矩形（steps=0），与左右正圆端帽视觉割裂 | `CoverImage` 形状被内部硬建 `PixelCornerShape` 锁死，调用方无形状注入口 | `CoverImage`/`TrackCover` 增 `shape: Shape?` 覆盖参数；MiniPlayer 胶囊态传 `CircleShape` |
| D-2 | 若直传 `CircleShape`，1dp 描边会被 `pixelBorder→toPixelPath` 回落成阶梯框 | `toPixelPath` 仅认两种像素 Shape，`else` 分支硬落 `steps=2` 阶梯 | 新增 `outlineBorder` 分派器：像素 Shape 走 `pixelBorder`，非像素走 foundation `Modifier.border`（沿真实 outline 描边） |
| D-3 | 「仅胶囊态生效」门控需与既有胶囊激活语义一致，不引入新订阅/新判据 | 若自造门控（如只看 path 非空）会与槽侧胶囊显隐失同步（Loading/Error 时槽无胶囊而封面已圆） | 复用同一 `capsuleActive`（painter Success 门控），抽 `internal fun miniCoverShape` 为可测单元 |

---

## 3. 开放点裁决（含落选方案备查）

### 3.1 形状注入面 —— 裁决：方案 (a) `CoverImage`/`TrackCover` 增 `shape: Shape? = null` 覆盖参数

**理由**：`shape` 非 null 时接管 clip + 描边两处用途，`steps`/`corner` 推导整体旁路；默认 null = 现行 `PixelCornerShape` 路径，全部既有调用点零改动。改动被限制在 `CoverImage` 一个组件的实现内部 + 一处调用点。

**落选备查**：
- **方案 (b) 扩 `toPixelPath` 支持通用 `Shape.createOutline`** —— 落选。`toPixelPath` 是 `pixelBorder`/`pixelShadow`/`pixelFrame` 三个公共面的共用底层；要支持 `Outline.Rounded/Ellipse/Generic` 等于在共享像素路径层引入第二套几何体系（轮廓转 Path + 各用途的内缩/偏移数学），回归面 = 全部像素组件。而本需求只需一个调用点换形。
- **传 `Boolean capsule`/`circle` 语义参数** —— 落选。把「为什么换形」泄漏进通用组件签名，且把形状写死为圆，扩展性差；`Shape?` 是中立载体。
- **仅 urls 版 overload 加参、url 版不加** —— 落选。两 overload 签名对称是既有约定（`steps`/`placeholderPath` 均双侧齐整）；url 版仅加参+透传、零行为变化，留不对称 API 是技术债。

### 3.2 圆形描边通路 —— 裁决：foundation `Modifier.border(width, color, shape)`

**理由**：`Modifier.border` 按 `shape.createOutline` 的真实轮廓描边，`Outline.Rounded`（CircleShape 40dp 正方的产物）/`Ellipse`/`Generic` 全支持；其内部实现（新 `BorderModifierNode` 的 2×stroke + shape clip，或旧 `OldBorderModifierNode` 的 halfStroke 内缩）均将可见描边收在形状界内——与 `pixelBorder`「描边全收布局界内、不向 sibling 渗色」语义一致。且外层 `Box` 已 `clip(resolvedShape)`，任何外侧半幅再被裁，三层圆形严丝合缝。API 属 CMP foundation commonMain，Android/iOS 同型。

**落选备查**：
- **继续用 `pixelBorder`** —— 落选。`toPixelPath` `else` 分支把一切非像素 Shape 画成 `steps=2` 阶梯框，方形错形（正是本需求要消除的）。
- **自制 `drawBehind { drawCircle(color, r = minDimension/2 − stroke/2, style = Stroke) }`** —— 落选。名义上走 shape 实则写死圆形几何，且要重造 Border.kt 已解决的边界情形（hairline、`strokeWidth > minDimension/2` 退化填充、Generic path），属重发明轮子。
- **胶囊态干脆不画描边** —— 落选。全站每个封面位都有 1dp `pxBorder` 描边 chrome；裸圆封面在胶囊上失去边线收束，与「保持优雅」相悖；保留描边且沿圆走是唯一与既有 chrome 一致的做法。
- **`pixelShadow`/`pixelFrame` 同步支持圆形** —— 落选。本调用点无投影/面板需求；`pixelFrame` 为 internal 统一面板画法，扩散范围不符「零变化」纪律（见 §3.1 落选 (b) 同理）。

### 3.3 门控表达式与作用域 —— 裁决：复用既有 `capsuleActive`，抽 `internal fun miniCoverShape`

**理由**：`capsuleActive` = `decor.miniPlayerBgPath` 的 `rememberDecorPainter` `State.Success` 门控，与 `MiniPlayerSlot` 胶囊底图显隐同源同帧。复用该布尔值使「封面变圆」与「胶囊出现」严格同步：path 在而 painter Loading/Error 时槽侧无胶囊、封面亦保持像素态。表达式落点 = `MiniPlayer` 内 `TrackCover` 单一调用点；全站其它 `CoverImage`/`TrackCover` 调用点不传 `shape`（默认 null），作用域物理上无法外溢。

**裁决细节**：`steps = if (capsuleActive) 0 else 2` **保留原样**——`shape` 覆盖失效（未来误删覆盖实参）时胶囊态仍落非阶梯矩形（v4 §0#13 防御纵深），非胶囊态恒 `steps=2`。

**落选备查**：
- **只看 `decor.miniPlayerBgPath != null` 判胶囊态** —— 落选。破坏 Success 门控语义：painter 解码失败时槽无胶囊而封面已圆，两态撕裂。
- **`rememberDecorPainter` 再订阅一次专供封面** —— 落选。重复订阅同一 path 徒增状态持有，且与 `capsuleActive` 判据可能漂移失同步。

### 3.4 占位/加载/描边三层圆形一致性 —— 裁决：同 `resolvedShape` 一处 clip + 同 shape 描边

**理由**：三层（`CoverPlaceholder` 的 `pxSurfaceHi` 底 + Music 图标/`mini_cover` decor `Image(Crop)`、`AsyncImage(Crop)`、描边 `Spacer`）均在外层 `Box(modifier.clip(resolvedShape))` 之内——圆形 clip 一次性作用于全部层；描边由同一 `resolvedShape` 分派，`Modifier.border` 的 `Outline.Rounded` 轮廓与 clip 轮廓逐像素重合。加载中/失败/无 URL 透出占位时圆底 + 圆描边不变；`mini_cover` decor 图 Success 时自动被圆裁（其 `Image(Crop)` 在 clip 内），无需任何额外门控。

**落选备查**：
- **只 clip `AsyncImage`、占位/描边保矩形** —— 落选。加载窗口与失败态会闪出方底方框，比现状更糟。
- **占位层单独再 clip** —— 落选。外层 Box clip 已覆盖，重复 clip 是冗余 modifier。

### 3.5 测试策略 —— 裁决：抽两个 internal 纯函数进 commonTest；视觉面真机目检

**可测面**（纯函数、无 compose 运行时）：
- `Shape.isPixelShape()`：分派判据钉测（像素两类 → true；`CircleShape`/`RoundedCornerShape`/`RectangleShape` → false）。
- `miniCoverShape(capsuleActive)`：门控钉测（true → `CircleShape` 单例；false → null）。

**不可测面**（写明真机目检）：圆裁/圆描边实际像素、与胶囊端帽同族观感、占位态三层同心、`mini_cover` decor 图圆裁——均须 MIX Flip 实机 QQ 主题包（6048）胶囊态目检（§7 验收）。

**落选备查**：
- **截图测试（Roborazzi/compose-ui-test 截图断言）** —— 落选。仓内 commonTest 仅 `kotlin("test")` + `coroutines.test`，无 UI 测试基建；为 1dp 描边引入截图管线超出本批纪律（不新增依赖）。
- **不测** —— 落选。门控/分派判定恰是纯逻辑，仓规（`miniSeekTargetMs`/`pendingSeekSettled` 先例）就是抽 internal 进 commonTest。

---

## 4. 跨域契约 [canonical]

下列签名与片段为实施**唯一准绳**；引文锚点均为唯一性命中，禁止用行号定位。

### C-1 [canonical] `ui/pixel/PixelShapes.kt` —— 新增分派面（纯增量，既有一行不动）

import 块追加（按字母序并入既有 `androidx.compose.foundation.*` 段）：

```kotlin
import androidx.compose.foundation.border
```

于 `internal fun Shape.toPixelPath(size: Size, density: Density)` 定义之后、`private fun Shape.toInsetPixelPath` 定义之前追加：

```kotlin
/**
 * v8 §3.1/§3.2：pixelBorder/toPixelPath 受认形状判据——`toPixelPath` 仅
 * PixelCornerShape/PixelTopCornerShape 出像素路径、其余回落 steps=2 阶梯；
 * 描边分派须用同一判据（受认 → pixelBorder 阶梯描边；其它 → foundation
 * border 沿真实 outline 描边），二者永不漂移。
 */
internal fun Shape.isPixelShape(): Boolean =
    this is PixelCornerShape || this is PixelTopCornerShape

/**
 * v8 §3.2：任意 [shape] 的 1dp 描边——像素 Shape 走 [pixelBorder]（内缩
 * 半幅阶梯描边）；非像素 Shape（CircleShape 等）走 foundation [border]
 * （沿 `createOutline` 轮廓描，Outline.Rounded/Ellipse/Generic 均支持、
 * 可见幅收在形状界内）。非像素 Shape 直传 pixelBorder 会被 toPixelPath
 * 回落成阶梯框（错形），故须经本分派。
 */
internal fun Modifier.outlineBorder(width: Dp, color: Color, shape: Shape): Modifier =
    if (shape.isPixelShape()) {
        pixelBorder(width, color, shape)
    } else {
        border(width, color, shape)
    }
```

约束：`isPixelShape`/`outlineBorder` 均为 `internal`；`border` 指 `androidx.compose.foundation.border` 顶层扩展（`Modifier.border(width: Dp, color: Color, shape: Shape)`）。`pixelPath`/`pixelTopPath`/`PixelCornerShape`/`PixelTopCornerShape`/`pixelBorder`/`pixelShadow`/`pixelFrame`/`pixelPressable`/`toPixelPath`/`toInsetPixelPath` **逐字零改**。

### C-2 [canonical] `ui/components/CoverImage.kt` —— 三处签名 + 一处实现

import 块追加：

```kotlin
import androidx.compose.ui.graphics.Shape
import io.github.aimkiray.meowsync.ui.pixel.outlineBorder
```

**单 URL overload**（`fun CoverImage(url: String?, …)`）——形参表尾追加 `shape: Shape? = null`，转发调用追加 `shape = shape,`：

```kotlin
@Composable
fun CoverImage(
    url: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
    contentDescription: String? = null,
    steps: Int = -1,
    placeholderPath: String? = null,
    shape: Shape? = null,
) {
    CoverImage(
        urls = listOfNotNull(url),
        modifier = modifier,
        corner = corner,
        contentDescription = contentDescription,
        steps = steps,
        placeholderPath = placeholderPath,
        shape = shape,
    )
}
```

**候选链 overload**（`fun CoverImage(urls: List<String>?, …)`）——形参表尾追加 `shape: Shape? = null`；形状解析改：

```kotlin
    // steps >= 0 直通（0 = 显式矩形无切角）；< 0（默认 -1）按 corner 自动推导。
    // v8 §3.1：外部 shape 覆盖（胶囊 MiniPlayer 传 CircleShape 正圆）优先于
    // 像素推导——非 null 时 steps/corner 整组旁路，clip 与描边同用此 shape
    val resolvedShape: Shape = shape ?: PixelCornerShape(
        steps = if (steps >= 0) steps else if (corner >= 8.dp) 3 else 2,
        step = 2.dp,
    )
```

Box clip 改 `Box(modifier.clip(resolvedShape))`；描边 Spacer 改：

```kotlin
        // 描边层置顶——盖住图边毛刺，加载与否边框一致。
        // v8 §3.2：outlineBorder 分派——像素 Shape 走 pixelBorder，非像素
        // （CircleShape）走 foundation border 沿真实圆轮廓描
        Spacer(Modifier.fillMaxSize().outlineBorder(1.dp, borderColor, resolvedShape))
```

KDoc 追加一段（§4.1 形状语义处）：`shape` 非 null = 显式形状覆盖（clip + 描边同用），`steps`/`corner` 推导旁路；`null`（默认）= 现行 `PixelCornerShape` 路径。

**`fun TrackCover`**——形参表尾追加 `shape: Shape? = null`，转发调用追加 `shape = shape,`：

```kotlin
@Composable
fun TrackCover(
    track: Track,
    sizePx: Int = 96,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
    contentDescription: String? = track.name,
    steps: Int = -1,
    placeholderPath: String? = null,
    shape: Shape? = null,
) {
    CoverImage(
        urls = trackCoverUrls(track, sizePx),
        modifier = modifier,
        corner = corner,
        contentDescription = contentDescription,
        steps = steps,
        placeholderPath = placeholderPath,
        shape = shape,
    )
}
```

其余（`LocalServerUrlProvider`/`LocalDownloadedCovers`/`trackCoverUrls`/`coverRequestPx`/`CoverPlaceholder`/`rememberDecorPainter` 链）零改。

### C-3 [canonical] `feature/player/MiniPlayer.kt` —— 一处调用点 + 一个 internal 纯函数

import 块追加（并入既有 `androidx.compose.foundation.*` / `androidx.compose.ui.graphics.*` 段）：

```kotlin
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Shape
```

`TrackCover` 调用点改为（`steps`/`placeholderPath`/`contentDescription`/`sizePx`/`modifier` 全部原值保留）：

```kotlin
                TrackCover(
                    track = item.track,
                    sizePx = MINI_COVER_PX,
                    modifier = Modifier.size(40.dp),
                    contentDescription = null,   // 行内标题/艺人紧随其后，封面仅装饰
                    // v4 §0#13 + v8：胶囊态 steps=0 保底（shape 覆盖失效时仍
                    // 非阶梯矩形）；非胶囊态保持 2 阶切角
                    steps = if (capsuleActive) 0 else 2,
                    // v8 §3.1/§3.3：胶囊态正圆封面——与胶囊左右端帽同族
                    // （端帽 R24 正半圆、封面 R20 正圆）；非胶囊 null →
                    // steps=2 像素切角路径
                    shape = miniCoverShape(capsuleActive),
                    // themepack-decor-v2 §5.7：mini_cover=迷你条默认封面语义，
                    // 不外溢列表/播放器封面位
                    placeholderPath = decor.miniCoverPath,
                )
```

文件底部 `internal fun miniSeekTargetMs` 附近追加：

```kotlin
/**
 * v8 §3.3：胶囊 MiniPlayer 封面形状门控——[capsuleActive]（胶囊底图
 * painter Success，与 MiniPlayerSlot 同源同帧）→ `CircleShape` 正圆；
 * 非胶囊 → null（`CoverImage` 走 steps 像素推导）。返回值直通
 * `CoverImage`/`TrackCover` 的 `shape` 覆盖参数。
 */
internal fun miniCoverShape(capsuleActive: Boolean): Shape? =
    if (capsuleActive) CircleShape else null
```

`capsuleActive` 表达式、进度线 `PixelProgressBar` 门控、行 `padding(start = if (capsuleActive) 20.dp else 12.dp, …)`、`pendant` 门控、手势带/语义、`MINI_COVER_PX`/`SEEK_BAND_HEIGHT`/`PENDING_SEEK_TIMEOUT_MS`/`miniSeekTargetMs` **逐字零改**。

### C-4 [canonical] commonTest 新增两文件（新增，不改既有测试）

`app/src/commonTest/kotlin/io/github/aimkiray/meowsync/ui/pixel/IsPixelShapeTest.kt`：

```kotlin
package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.RectangleShape
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * v8 §3.5：`isPixelShape` 分派判据钉测——与 `toPixelPath` 受认集
 * （PixelCornerShape/PixelTopCornerShape）恒等；非像素 Shape 判假 →
 * outlineBorder 落 foundation border（沿真实轮廓描）。
 */
class IsPixelShapeTest {

    @Test
    fun `isPixelShape - 像素形状判真`() {
        assertTrue(PixelCornerShape().isPixelShape())
        assertTrue(PixelCornerShape(steps = 0).isPixelShape())   // 退化矩形仍是像素族
        assertTrue(PixelTopCornerShape().isPixelShape())
    }

    @Test
    fun `isPixelShape - 非像素形状判假走 foundation border`() {
        assertFalse(CircleShape.isPixelShape())
        assertFalse(RoundedCornerShape(percent = 50).isPixelShape())
        assertFalse(RectangleShape.isPixelShape())
    }
}
```

`app/src/commonTest/kotlin/io/github/aimkiray/meowsync/feature/player/MiniPlayerCoverShapeTest.kt`：

```kotlin
package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.shape.CircleShape
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * v8 §3.5：`miniCoverShape` 门控钉测——胶囊激活 → CircleShape（正圆）；
 * 非胶囊 → null（CoverImage 走 steps 像素推导），保证「仅胶囊态生效」。
 */
class MiniPlayerCoverShapeTest {

    @Test
    fun `miniCoverShape - 胶囊激活返回 CircleShape`() {
        assertSame(CircleShape, miniCoverShape(capsuleActive = true))
    }

    @Test
    fun `miniCoverShape - 非胶囊返回 null 走像素切角路径`() {
        assertNull(miniCoverShape(capsuleActive = false))
    }
}
```

---

## 5. 域划分与契约

| 域 | 文件 | 改动性质 | 契约面 |
|---|---|---|---|
| 像素形状层 | `ui/pixel/PixelShapes.kt` | **纯增量**：`isPixelShape` + `outlineBorder` 两个 internal 面 + 一个 import | `isPixelShape` 判据集 ≡ `toPixelPath` 受认集（`{PixelCornerShape, PixelTopCornerShape}`），两处永不漂移；`outlineBorder` 为「任意 Shape 描边」唯一入口 |
| 封面组件 | `ui/components/CoverImage.kt` | 三签名尾追加 `shape: Shape? = null` + 形状解析改 `resolvedShape` + clip/描边改接 | 覆盖优先级：`shape` 非 null > `steps`/`corner` 推导；三层（占位/图/描边）同 `resolvedShape` |
| 胶囊调用点 | `feature/player/MiniPlayer.kt` | 一调用点传 `shape = miniCoverShape(capsuleActive)` + 底部追加 internal 纯函数 | 门控 ≡ `capsuleActive`（painter Success）；`steps` 保留 v4 §0#13 防御纵深 |
| 槽外壳 | `ui/components/MiniPlayerSlot.kt` | **零改** | 胶囊底图显隐/chip 几何不受影响 |
| 大封面 | `feature/player/PlayerScreen.kt` `PlayerCover` | **零改** | 不经 CoverImage 通路，签名扩展不触达 |
| 测试 | `commonTest` 两新文件 | 新增 | 纯函数钉测，无 UI 运行时依赖 |

---

## 6. 测试规格

| # | 用例 | 断言 | 层 |
|---|---|---|---|
| T-1 | `IsPixelShapeTest.isPixelShape - 像素形状判真` | `PixelCornerShape()`/`PixelCornerShape(steps=0)`/`PixelTopCornerShape()` → `true` | commonTest |
| T-2 | `IsPixelShapeTest.isPixelShape - 非像素形状判假走 foundation border` | `CircleShape`/`RoundedCornerShape(percent=50)`/`RectangleShape` → `false` | commonTest |
| T-3 | `MiniPlayerCoverShapeTest.miniCoverShape - 胶囊激活返回 CircleShape` | `assertSame(CircleShape, miniCoverShape(true))` | commonTest |
| T-4 | `MiniPlayerCoverShapeTest.miniCoverShape - 非胶囊返回 null 走像素切角路径` | `assertNull(miniCoverShape(false))` | commonTest |
| T-5 | 编译全绿 | `:app` 全 target 编译通过（commonMain 新增 API 为 `internal`，不泄漏公开 ABI） | 构建 |
| T-6 | 既有测试零回归 | 全部既有 commonTest 用例原样通过（不增删断言） | commonTest |
| T-7 | 真机目检（不可测面） | §7 验收项 A-1..A-5 | MIX Flip 实机 |

执行命令（参照仓例）：`./gradlew :app:compileDebugKotlinAndroid :app:testDebugUnitTest`（或仓内既有等价 task 名）。

---

## 7. 验收标准（逐条可验证）

| # | 标准 | 验证方式 |
|---|---|---|
| A-1 | QQ 主题包（mini_player_bg 激活，如 6048）胶囊态 MiniPlayer：40dp 封面呈**正圆**——圆缘无阶梯段、无椭圆畸变；1dp `pxBorder` 描边呈圆环贴合圆缘 | MIX Flip 实机目检；可放大截图像素核对 |
| A-2 | 胶囊态三层同心：加载中/失败/无 URL 透出 `pxSurfaceHi` 圆底 + Music 图标；`mini_cover` decor 图 Success 时同圆裁切（无方角透出）；封面图 Crop 圆裁 | 断网/清缓存触发占位态目检 |
| A-3 | 封面圆与胶囊左右端帽**同族正圆**（端帽 R24 / 封面 R20），「弧度相同」语义成立 | 目检对比端帽轮廓 |
| A-4 | 非胶囊态（像素主题 / 主题包无 mini_player_bg / painter Loading/Error）：封面**仍 steps=2 阶梯切角 + 阶梯描边**，与改动前逐像素一致；进度线/行距/挂件原状 | 切主题目检 + git diff 比对门控未变 |
| A-5 | 全站其它封面位零变化：PlayerCover（steps=3 自构）、QueueScreen/TrackRow/TrackMenuSheet（steps=2/44dp/40dp）、LibraryTab 卡（steps=3）+ 两行 CoverImage、Downloads/Archives/Search/History/Playlist（含 `pixelShadow` 外缘） | 目检抽查 + `git diff` 确认仅 §5 三文件改动 |
| A-6 | `capsuleActive` 语义零破坏：path 在而 painter 未 Success 时封面不落圆 | `git diff` 确认复用同一 `capsuleActive` 布尔 |
| A-7 | 触控/语义/a11y 零变化：combinedClickable 行区、seek 手势带、`progressBarRangeInfo`/`setProgress`、`contentDescription = null` 装饰语义 | `git diff` + 实机点按/长按/seek 抽查 |
| A-8 | T-1..T-4 新测试 + 既有 commonTest 全绿 | 跑测 |
| A-9 | 不新增依赖、commonMain 可组合（Android + iOS 同型：`CircleShape`/`Modifier.border` 均属 CMP foundation common API） | `git diff` 依赖文件零改；iOS target 编译过（若环境允许） |

---

## 8. 回归面清单

| 面 | 内容 | 风险评估 |
|---|---|---|
| `CoverImage` 全调用点 | MiniPlayer（本批改动点）/ QueueScreen `steps=2` / TrackRow `steps=2` / TrackMenuSheet `steps=2` / LibraryTab（`steps=3` 卡 + `ArchivesTab` 同型两行 `CoverImage`）/ DownloadsScreen `steps=2` / ArchivesTab / SearchScreen / HistoryScreen / PlaylistScreen（`pixelShadow` 外缘在 `CoverImage` modifier 上）——全部默认 `shape=null` → `resolvedShape` = 现行 `PixelCornerShape` 路径，逐像素零变化 | 极低（默认参向后兼容） |
| `TrackCover` 全调用点 | 同上（MiniPlayer 外：QueueScreen/TrackRow/TrackMenuSheet/LibraryTab） | 极低 |
| `PixelShapes.kt` 既有面 | `pixelPath`/`pixelTopPath`/`PixelCornerShape`/`PixelTopCornerShape`/`pixelBorder`/`pixelShadow`/`pixelFrame`/`pixelPressable`/`toPixelPath`/`toInsetPixelPath` **逐字零改**；新增 `internal` 面不影响既有签名 | 零 |
| `MiniPlayer.kt` 非封面面 | `capsuleActive` 表达式、进度线 38dp 门控、行 padding 20dp/12dp 门控、`pendant` 门控、seek 手势带 + 语义、`menuTrack`/`TrackMenuSheet`、常量区 | 零（仅一调用点 + 一新函数） |
| `MiniPlayerSlot.kt` | 胶囊底图 clip `RoundedCornerShape(percent=50)`、`paintDecorBackground`、nav_bg 透出、顶光——零改 | 零 |
| `PlayerScreen.kt` | `PlayerCover` 自构 `PixelCornerShape(steps=3)` + `pixelShadow` + `clip(shape)`，不经 CoverImage 通路 | 零 |
| themepack 数据面 | `LocalPixelDecor.miniPlayerBgPath`/`miniCoverPath`/`miniPendantPath`、`nav_bg` 九点管线——零改 | 零 |
| 依赖/构建 | `app/build.gradle.kts`/`libs.versions.toml` 零改；`Modifier.border`/`CircleShape`/`Shape` 均属既有 `compose.mp.foundation`/`compose.mp.ui` 依赖 | 零 |
| iOS | `CircleShape`/`Modifier.border` 为 CMP foundation commonMain API，同型可用；`isPixelShape`/`outlineBorder`/`miniCoverShape` 纯 common Kotlin | 低（理论同型，实机以 Android 为验收） |

**已知限制（声明，不属缺陷）**：`shape` 覆盖只接管 `CoverImage` 内部的 clip 与描边；调用方在自身 `modifier` 上外挂的 `pixelShadow`/`pixelFrame` 不会随 `shape` 换形（其 `toPixelPath` 仍按自身 `shape` 参数回落）。本批唯一调用点（MiniPlayer 40dp 封面）无外挂投影，不触发。

---

## 9. 实施顺序建议

1. `PixelShapes.kt`：import + `isPixelShape` + `outlineBorder`（纯增量）。
2. `CoverImage.kt`：两 import + 三签名 `shape` 参数 + `resolvedShape` 解析 + `clip(resolvedShape)` + `outlineBorder` 描边。
3. `MiniPlayer.kt`：两 import + `miniCoverShape` + `TrackCover` 调用点传 `shape`。
4. 两 commonTest 新文件。
5. 构建 + 全测 + MIX Flip QQ 主题包胶囊态目检（§7）。

每步独立可编译；步骤 2 完成后未接步骤 3 时行为与基线逐像素一致（全部调用点走默认 `shape=null`）。
