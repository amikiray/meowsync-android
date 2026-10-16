package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import okio.Path.Companion.toPath

/**
 * DESIGN.md §5.15/8/9 像素效果：扫描线、Bayer 抖动、闪烁、reduced-motion 降级。
 * 开关经 [LocalPixelEffects]，由 [PixelTheme] 提供。
 */
@Immutable
class PixelEffects(
    /** CRT 扫描线总开关（默认开、低透明度、仅叠非文本区）。 */
    val scanlines: Boolean = true,
    /** 4×4 Bayer 有序抖动底纹（默认关，播放器底衬等按需开）。 */
    val dither: Boolean = false,
    /** 系统关动画（animator_duration_scale=0）：闪烁→常显、扫描条→静态。 */
    val reducedMotion: Boolean = false,
)

val LocalPixelEffects = staticCompositionLocalOf { PixelEffects() }

/**
 * 平台 reduced-motion 探测（DESIGN §9），actual 分台：
 * - Android：读 `animator_duration_scale`（==0 即系统关动画）；
 * - iOS：读 `UIAccessibilityIsReduceMotionEnabled()`。
 */
@Composable
internal expect fun platformReducedMotionEnabled(): Boolean

/**
 * 像素主题宿主：提供 [LocalPixelColors]（暗/亮）与 [LocalPixelEffects]。
 * 由 `MeowSyncTheme` 内嵌调用；`themeMode` 三态判定留在上层。
 */
@Composable
fun PixelTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    scanlinesEnabled: Boolean = true,
    ditherEnabled: Boolean = false,
    content: @Composable () -> Unit,
) {
    val reducedMotion = platformReducedMotionEnabled()
    CompositionLocalProvider(
        LocalPixelColors provides if (darkTheme) PixelDarkColors else PixelLightColors,
        LocalPixelEffects provides PixelEffects(
            scanlines = scanlinesEnabled,
            dither = ditherEnabled,
            reducedMotion = reducedMotion,
        ),
        content = content,
    )
}

/**
 * CRT 扫描线叠层（§5.15）：`drawWithContent` 叠 `line` 高深色横线、
 * 间距 `period`。受 [LocalPixelEffects.scanlines] 总开关控制——关闭时返回
 * 原 Modifier（零绘制开销）。默认只叠封面/底衬/大色块区，勿叠小字文本区。
 */
fun Modifier.pixelScanline(
    alpha: Float = 0.06f,
    period: Dp = 4.dp,
    line: Dp = 1.dp,
): Modifier = composed {
    if (!LocalPixelEffects.current.scanlines) return@composed this
    val color = LocalPixelColors.current.pxShadow.copy(alpha = alpha)
    val periodPx = with(LocalDensity.current) { period.toPx() }
    val linePx = with(LocalDensity.current) { line.toPx() }
    drawWithContent {
        drawContent()
        var y = 0f
        while (y < size.height) {
            drawRect(color = color, topLeft = Offset(0f, y), size = Size(size.width, linePx))
            y += periodPx
        }
    }
}

/**
 * 8 向步进自旋角（每 100ms 转 45°、一圈 800ms）——`PixelLoaderStyle.Spin`
 * 与运输键缓冲态行内菊花共用；reduced-motion 恒 0°（静止帧）。
 */
@Composable
fun rememberSpinDegrees(): Float {
    if (LocalPixelEffects.current.reducedMotion) return 0f
    val transition = rememberInfiniteTransition(label = "pixelSpinLoader")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 8f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    return kotlin.math.floor(phase.coerceIn(0f, 7.999f)) * 45f
}

/** 530ms 方波闪烁（§8/9）——reduced-motion 时恒 `true`（常显）。 */
@Composable
fun rememberBlink(periodMs: Int = 530): Boolean {
    if (LocalPixelEffects.current.reducedMotion) return true
    val transition = rememberInfiniteTransition(label = "pixelBlink")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = periodMs * 2, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    return phase < 1f
}

/** 4×4 Bayer 阈值矩阵（0..15）。 */
private val BAYER_4X4 = intArrayOf(
    0, 8, 2, 10,
    12, 4, 14, 6,
    3, 11, 1, 9,
    15, 7, 13, 5,
)

/**
 * 4×4 Bayer 有序抖动刷（§8）：按阈值矩阵把 [color] 撒成重复网点，
 * [coverage] 控制点亮比例（0.5 = 半数子像素点亮）。受
 * [LocalPixelEffects.dither] 开关——关闭时返回透明刷（调用方可直接套用）。
 */
@Composable
fun rememberBayerBrush(
    color: Color = Color.Black,
    coverage: Float = 0.5f,
    alpha: Float = 0.10f,
): Brush {
    val enabled = LocalPixelEffects.current.dither
    val argb = color.copy(alpha = alpha).toArgb()
    return remember(enabled, argb, coverage) {
        if (!enabled) return@remember SolidColor(Color.Transparent)
        val threshold = (coverage * 16).toInt().coerceIn(0, 16)
        // CMP 等价于原 android.graphics.Bitmap 逐像素填充：ImageBitmap
        // 初始全透明，只点亮相位格（未点亮格即原 argb=0 的透明像素）。
        val bmp = ImageBitmap(4, 4)
        val canvas = Canvas(bmp)
        val litPaint = Paint().apply { this.color = Color(argb) }
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                if (BAYER_4X4[y * 4 + x] < threshold) {
                    canvas.drawRect(x.toFloat(), y.toFloat(), x + 1f, y + 1f, litPaint)
                }
            }
        }
        // 平铺语义与 BitmapShader(REPEAT, REPEAT) 一致。
        val shader = ImageShader(bmp, TileMode.Repeated, TileMode.Repeated)
        object : ShaderBrush() {
            override fun createShader(size: Size) = shader
        }
    }
}

/**
 * 主题包装饰资产句柄——绝对路径串，渲染层经 coil/平台解码
 * （themepack-A §5.4 → themepack-decor-v2 §5.1 扩容）。
 * v1 消费点仅 [pixelDecorBackdrop] 的 `mainBgPath`；`playerBgPath` 为
 * 播放器底衬槽（渲染挂载留后续单元）。v2 新槽：
 * `navBgPath` 底栏带列底、`miniPlayerBgPath` MiniPlayer 胶囊底、
 * `miniCoverPath` MiniPlayer 封面占位、`tabIcons` 底栏立绘双态图对。
 */
@Immutable
class PixelDecor(
    val mainBgPath: String? = null,
    val playerBgPath: String? = null,
    /** 底栏带（MiniPlayer+TabBar 合带 Column）底图——`*.9.png` 走裁边绘制 */
    val navBgPath: String? = null,
    /** MiniPlayer 槽底图（胶囊）；present 且加载成功时槽不画 pxSurface 底与 2dp 顶光 */
    val miniPlayerBgPath: String? = null,
    /** MiniPlayer 封面占位图（TrackCover 无封面时） */
    val miniCoverPath: String? = null,
    /** 底栏 tab 装饰图对：槽名 → 双态路径对（[SLOT_TAB_LIBRARY]/[SLOT_TAB_ARCHIVE]） */
    val tabIcons: Map<String, PixelTabIcons> = emptyMap(),
) {
    companion object {
        val None = PixelDecor()
        const val SLOT_TAB_LIBRARY = "tab_library"
        const val SLOT_TAB_ARCHIVE = "tab_archive"
    }
}

/** tab 双态装饰图对——成对语义见 themepack-decor-v2 §3.4（单态不得入槽） */
@Immutable
class PixelTabIcons(val normalPath: String, val selectedPath: String)

val LocalPixelDecor = staticCompositionLocalOf { PixelDecor.None }

/**
 * 装饰资产 Painter：okio Path 模型（与 [pixelDecorBackdrop] 同族 coil 链——
 * coil3 `PathMapper` → file Uri → `FileUriFetcher` 双端默认注册）。
 * 消费方拿 `painter.state`（StateFlow，`collectAsState` 订阅重组）做
 * `Success` 门控回落——Loading/Error 一律给像素回落件，无半成品空帧。
 */
@Composable
fun rememberDecorPainter(path: String): AsyncImagePainter =
    // Path 按值判等——重组不产生新模型请求（coil3 模型等值委托走 ==）
    rememberAsyncImagePainter(remember(path) { path.toPath() })

/**
 * 装饰底图绘制：FillBounds 拉伸铺底；`ninePatch=true`（按路径 `.9.png` 后缀
 * 判定）时绘制源内缩 1px——剥 raw 9patch 引导线 / compiled 9patch 边缘安全
 * 余量（themepack-decor-v2 §6.2）；npTc 拉伸区不还原（FillBounds 近似）。
 * `clipToBounds` 裁掉放大后的出界环。
 *
 * `drawBehind` 纯绘制、零测量贡献——`Modifier.paint` 对 Unspecified 内禀的
 * painter 语义是「bounded 约束下撑满可用空间」（与 `sizeToIntrinsics` 无关：
 * `useIntrinsicSize` 在该内禀下恒 false，走 `min=max` 撑满分支），真机实测
 * wrap 高容器（底栏 Column）被钉成 1080×2340 整屏。`Painter.draw(size)` 按
 * 元素尺寸自绘，等价原 FillBounds 路径。
 */
fun Modifier.paintDecorBackground(
    painter: Painter,
    ninePatch: Boolean = false,
): Modifier {
    // wrapper 在 modifier 应用时创建一次（非每帧 draw 内 new），挂点是
    // Success 门控后的重组粒度，成本可忽略。
    val wrapped = if (ninePatch) NinePatchCropPainter(painter) else painter
    return this.clipToBounds().drawBehind {
        with(wrapped) { draw(size) }
    }
}

/**
 * `*.9.png` 裁边包装（§6.2）：居中放大 `iw/(iw-2)`/`ih/(ih-2)`——源四周 1px
 * 环被推至裁界外（外层 `clipToBounds` 收口）。内禀未指定/边长 ≤2 时直接放行。
 * 仅供 [paintDecorBackground] 的 `drawBehind` 自绘路径使用——drawBehind 不读
 * `intrinsicSize`（抽象成员必须覆盖，报 Unspecified 只是诚实声明无固有尺寸）；
 * `onDraw` 里读 `delegate.intrinsicSize` 是裁边计算的输入，照旧保留。
 */
private class NinePatchCropPainter(private val delegate: Painter) : Painter() {
    override val intrinsicSize: Size get() = Size.Unspecified
    override fun DrawScope.onDraw() {
        val iw = delegate.intrinsicSize.width
        val ih = delegate.intrinsicSize.height
        if (iw.isFinite() && ih.isFinite() && iw > 2f && ih > 2f) {
            withTransform({
                scale(iw / (iw - 2f), ih / (ih - 2f), pivot = center)
            }) {
                with(delegate) { draw(size) }
            }
        } else {
            with(delegate) { draw(size) }
        }
    }
}

/**
 * 主背景装饰底衬：读 [LocalPixelDecor]，`mainBgPath` 为空（含
 * [PixelDecor.None]）时返回原 Modifier（零开销）。
 * v1 实现：coil `rememberAsyncImagePainter` ——model 给 okio `Path`
 *（commonMain 无 `java.io.File`；coil3 `PathMapper` → file Uri →
 * `FileUriFetcher` 为双端默认注册链，与 DownloadedCoverIndex `file://`
 * 封面同族）+ `Modifier.paint` ContentScale.Crop 画在底层 +
 * `pxBg.copy(alpha=0.45)` 染层压暗保对比（与 QQ "图+染"同构）。
 * 绘序：调用方链先绘的元素垫底——AppScaffold 用法是 opaque pxBg 基座 →
 * 本修饰（图→染层）→ 扫描线盖顶；包图加载中/解码失败时透出 opaque pxBg。
 * 挂点约束：v1 仅 AppScaffold 底层单点使用——每挂点一份全屏解码
 *（painter 实例 + `paint` 全幅绘制），勿挂列表项等高频复用槽位。
 */
fun Modifier.pixelDecorBackdrop(): Modifier = composed {
    val mainBgPath = LocalPixelDecor.current.mainBgPath ?: return@composed this
    // Path 按值判等——重组不产生新模型请求（coil3 模型等值委托走 ==）
    val model = remember(mainBgPath) { mainBgPath.toPath() }
    val painter = rememberAsyncImagePainter(model)
    // paint 在此安全：挂点是 matchParentSize Spacer（fixed 约束），对
    // Unspecified 内禀走 hasFixedDimens 短路=恰好铺满，正是所需语义。
    // sizeToIntrinsics 在此无效（Unspecified 下 useIntrinsicSize 恒 false），
    // 不传以免误导。注意：挂点若迁到 wrap 容器必须改 drawBehind 自绘
    //（机制见 paintDecorBackground）。
    paint(painter, contentScale = ContentScale.Crop)
        .background(LocalPixelColors.current.pxBg.copy(alpha = 0.45f))
}
