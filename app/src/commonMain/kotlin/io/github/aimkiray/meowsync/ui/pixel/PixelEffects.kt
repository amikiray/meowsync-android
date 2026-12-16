package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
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
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import kotlin.math.ceil
import kotlin.math.roundToInt
import okio.Path.Companion.toPath

/**
 * DESIGN.md §5.15/8/9 像素效果：扫描线、Bayer 抖动、闪烁、reduced-motion 降级。
 * 开关经 [LocalPixelEffects]，由 [PixelTheme] 提供。
 */
@Immutable
data class PixelEffects(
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
    val effects = remember(scanlinesEnabled, ditherEnabled, reducedMotion) {
        PixelEffects(
            scanlines = scanlinesEnabled,
            dither = ditherEnabled,
            reducedMotion = reducedMotion,
        )
    }
    val typography = rememberPixelTypographyScheme()
    CompositionLocalProvider(
        LocalPixelColors provides if (darkTheme) PixelDarkColors else PixelLightColors,
        LocalPixelEffects provides effects,
        LocalPixelTypography provides typography,
        content = content,
    )
}

/**
 * CRT 扫描线叠层（§5.15）：使用 `ModifierNodeElement` + 单一平铺 `ImageShader`
 * 一次 `drawRect` 绘制，取代每帧 200+ 次循环 `drawRect` 与 `Modifier.composed`。
 * 受 [LocalPixelEffects.scanlines] 总开关控制。
 */
fun Modifier.pixelScanline(
    alpha: Float = 0.06f,
    period: Dp = 4.dp,
    line: Dp = 1.dp,
): Modifier = this then PixelScanlineElement(alpha = alpha, period = period, line = line)

private data class PixelScanlineElement(
    val alpha: Float,
    val period: Dp,
    val line: Dp,
) : ModifierNodeElement<PixelScanlineNode>() {
    override fun create() = PixelScanlineNode(alpha, period, line)
    override fun update(node: PixelScanlineNode) {
        node.updateParams(alpha, period, line)
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "pixelScanline"
        properties["alpha"] = alpha
        properties["period"] = period
        properties["line"] = line
    }
}

private class PixelScanlineNode(
    private var alpha: Float,
    private var period: Dp,
    private var line: Dp,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var cachedKey: Long = Long.MIN_VALUE
    private var cachedBrush: ShaderBrush? = null

    fun updateParams(alpha: Float, period: Dp, line: Dp) {
        if (this.alpha != alpha || this.period != period || this.line != line) {
            this.alpha = alpha
            this.period = period
            this.line = line
            cachedKey = Long.MIN_VALUE
            cachedBrush = null
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!currentValueOf(LocalPixelEffects).scanlines) return
        val rawLinePx = line.toPx()
        val periodPx = period.toPx().roundToInt()
        if (periodPx <= 0 || rawLinePx <= 0f || alpha <= 0f) return
        val linePx = rawLinePx.roundToInt().coerceAtLeast(1)
        val color = currentValueOf(LocalPixelColors).pxShadow.copy(alpha = alpha)
        val argb = color.toArgb()
        val key = (argb.toLong() shl 32) or ((periodPx and 0xFFFF).toLong() shl 16) or (linePx and 0xFFFF).toLong()
        val brush = if (cachedKey == key && cachedBrush != null) {
            cachedBrush!!
        } else {
            val h = periodPx.coerceAtLeast(linePx)
            val bmp = ImageBitmap(1, h)
            val canvas = Canvas(bmp)
            val paint = Paint().apply { this.color = color }
            canvas.drawRect(0f, 0f, 1f, linePx.coerceAtMost(h).toFloat(), paint)
            ShaderBrush(ImageShader(bmp, TileMode.Repeated, TileMode.Repeated)).also {
                cachedKey = key
                cachedBrush = it
            }
        }
        drawRect(brush = brush, size = size)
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
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 8f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    // Quantize inside derivedStateOf so callers recompose at 8 Hz steps rather than every frame.
    val degrees by remember(phase) {
        derivedStateOf { kotlin.math.floor(phase.value.coerceIn(0f, 7.999f)) * 45f }
    }
    return degrees
}

private val AlwaysBlinkOn: State<Boolean> = mutableStateOf(true)

/**
 * 530ms 方波闪烁状态（§8/9）——返回 `State<Boolean>` 以便在 `drawBehind` / `graphicsLayer`
 * 阶段延迟读取，避免 530ms 翻转触发整行组合。reduced-motion 时恒 `true`。
 */
@Composable
fun rememberBlinkState(periodMs: Int = 530): State<Boolean> {
    if (LocalPixelEffects.current.reducedMotion) return AlwaysBlinkOn
    val transition = rememberInfiniteTransition(label = "pixelBlink")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = periodMs.coerceAtLeast(1) * 2, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    return remember(phase) { derivedStateOf { phase.value < 1f } }
}

/** 530ms 方波闪烁（§8/9）——reduced-motion 时恒 `true`（常显）。 */
@Composable
fun rememberBlink(periodMs: Int = 530): Boolean = rememberBlinkState(periodMs).value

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
 * （themepack-A §5.4 → themepack-decor-v2 §5.1 → themepack-visual-v3 §2 →
 * themepack-visual-v4 §1 扩容）。
 * v1 消费点仅 [pixelDecorBackdrop] 的 `mainBgPath`；`playerBgPath` 为
 * 播放器底衬槽。v2 新槽：`navBgPath` 底栏带列底、`miniPlayerBgPath`
 * MiniPlayer 胶囊底、`miniCoverPath` MiniPlayer 封面占位、`tabIcons`
 * 底栏立绘双态图对。v3 新槽：`lyricsBgPath` 歌词屏底图、
 * `miniPendantPath` MiniPlayer 挂件条。v4 新槽：player_play/pause/prev/next
 * 运输键四件、`seek_thumb` 进度条 thumb、`player_cover_default` 封面占位
 * （均单件 Success 门控）；`softChrome` 亮包软 chrome 位移收敛标记（§0#11）。
 */
@Immutable
class PixelDecor(
    val mainBgPath: String? = null,
    val playerBgPath: String? = null,
    /** 底栏整列带底图——等比缩放至整列高、沿 X 平铺满 MiniPlayer 槽+TabBar+手势垫（navbg-tile；v7 npTc 九点拉伸口径退役） */
    val navBgPath: String? = null,
    /**
     * nav_bg npTc 元数据物化槽（v7 管线留档）——底栏渲染口径恒为
     * [paintDecorFitHeightTile] 平铺（spec 在场/缺席不分流渲染路径）。
     * fix-round1（F-1）起在场性回接渲染消费：spec 在场 ⟺ aapt 成品、
     * 位图已无引导环 → contentInset 0；spec 缺席的 `.9.png` = raw 原件、
     * 环仍在四缘 → 1px（调用点经 [navBgContentInsetPx] 折叠）。divs/
     * densityScale 仍纯物化不消费（裁决 e：meta 留盘），值随
     * `decorNinePatch` 快照照常填充。
     */
    val navBgNinePatch: NinePatchSpec? = null,
    /** MiniPlayer 槽底图（胶囊）；present 且加载成功时槽不画 pxSurface 底与 2dp 顶光 */
    val miniPlayerBgPath: String? = null,
    /** MiniPlayer 封面占位图（TrackCover 无封面时） */
    val miniCoverPath: String? = null,
    /** 歌词屏底图（v3 §2 `lyrics_bg`，链 player_theme_lyric_bg→player_theme_bg） */
    val lyricsBgPath: String? = null,
    /** MiniPlayer 挂件条（v3 §2 `mini_pendant`=skin_mini_player_pendant，探出胶囊右上缘） */
    val miniPendantPath: String? = null,
    /** 底栏 tab 装饰图对：槽名 → 双态路径对（[SLOT_TAB_LIBRARY]/[SLOT_TAB_ARCHIVE]） */
    val tabIcons: Map<String, PixelTabIcons> = emptyMap(),
    /** 播放键资产（v4 §1 `player_play`，链 player_btn_play→player_btn_play_normal） */
    val playerPlayPath: String? = null,
    /** 暂停键资产（v4 §1 `player_pause`，链 player_btn_pause→player_btn_pause_normal） */
    val playerPausePath: String? = null,
    /** 上一首键资产（v4 §1 `player_prev`，链 player_btn_pre*→player_btn_prev* 四候选） */
    val playerPrevPath: String? = null,
    /** 下一首键资产（v4 §1 `player_next`，链 player_btn_next→player_btn_next_normal） */
    val playerNextPath: String? = null,
    /** 进度条 thumb 资产（v4 §1 `seek_thumb`，链 player_seekbar_playback_thumb→player_seekbar_thumb） */
    val seekThumbPath: String? = null,
    /** 封面占位/失败回落资产（v4 §1 `player_cover_default`，链 player_albumcover_default→player_albumcover_bg） */
    val playerCoverDefaultPath: String? = null,
    /**
     * 亮包软 chrome（v4 §0#11）：装配值 = `pack != null && !pack.isDark`。
     * true 时 `pixelShadow`/`pixelFrame`/按钮按压位移收敛 `min(offset, 2.dp)`——
     * 柔美壁纸下 4dp 阶梯硬影拖脏灰带；无包/暗包恒 false（行为零变化）。
     */
    val softChrome: Boolean = false,
) {
    companion object {
        val None = PixelDecor()
        const val SLOT_TAB_LIBRARY = "tab_library"
        const val SLOT_TAB_ARCHIVE = "tab_archive"
    }
}

/** tab 双态装饰图对——成对语义见 themepack-decor-v2 §3.4（单态不得入槽） */
@Immutable
data class PixelTabIcons(val normalPath: String, val selectedPath: String)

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
 * 带 Success 门控的装饰资产 Painter：路径非空且已解码就绪返回 painter，否则返回 null（回落像素件，无空帧）。
 */
@Composable
fun rememberReadyDecorPainter(path: String?): AsyncImagePainter? {
    if (path == null) return null
    val painter = rememberDecorPainter(path)
    return if (painter.state.collectAsState().value is AsyncImagePainter.State.Success) painter else null
}

/**
 * 装饰底图绘制（themepack-visual-v3 §4）：**Cover 保纵横比裁剪**铺底——
 * `s = max(dstW/srcW, dstH/srcH)`、`drawSize = src×s`、offset 按 [anchor]
 * 落位（Center = 居中裁；MiniPlayer 胶囊传 CenterEnd——右帽恒正圆、
 * 左平边被裁掉，§0#8）。`painter.intrinsicSize` 非有限/非正 → 回退
 * `painter.draw(size)` 原 FillBounds 行为。
 * `ninePatch=true`（调用方按 `.9.png` 后缀判定）→ 源尺寸先按内容框四周
 * 内缩 1px 再裁——剥 raw 9patch 引导线黑边 / compiled 9patch 边缘安全
 * 余量（decor-v2 §6.2）：内缩环随 Cover 放大推到裁界外被 clipToBounds 收口。
 * `fitWidth=true`（v5 C-6）→ `s = dstW/cw` 按宽缩放、高随纵横比——nav_bg
 * 类横带资产不再被 Cover 过裁；图矮于目标时顶缘留空由调用方底色兜底
 *（配 `anchor=BottomCenter` 底缘锚定）。
 * `fillBounds=true`（v6 E-0）→ 独立轴向拉伸 `sx=dstW/cw, sy=dstH/ch`，
 * 内容框精确铺满 dst、[anchor] 忽略——`.9.png` 的 1px 引导环照
 * `contentInset` 内缩剥除（随拉伸推到界外被 clipToBounds 收口）。nav_bg
 * 收敛 TabBar 带后盖满 TabBar+手势区专用：非等比变形吸收带高差
 *（实测 ~80dp 资产对 ~74dp 带 ≈7% 不可感），替代 Cover/fitWidth 的
 * 腰斩/上溢取舍。
 *
 * `clipToBounds().drawBehind{}` 纯绘制、零测量贡献——`Modifier.paint` 对
 * Unspecified 内禀的 painter 语义是「bounded 约束下撑满可用空间」（与
 * `sizeToIntrinsics` 无关：`useIntrinsicSize` 在该内禀下恒 false，走
 * `min=max` 撑满分支），真机实测 wrap 高容器（底栏 Column）被钉成
 * 1080×2340 整屏（a61aab0 教训）。本修饰只走 `Painter.draw(size)` 自绘路径。
 */
fun Modifier.paintDecorBackground(
    painter: Painter,
    anchor: Alignment = Alignment.Center,
    ninePatch: Boolean = false,
    /** v5 C-6：true → 按宽缩放（`s = dstW/cw`，高随纵横比）；false → 原 Cover max 比 */
    fitWidth: Boolean = false,
    /** v6 E-0：true → 独立轴向拉伸铺满 dst（内容框精确覆满、anchor 忽略）；v7 起生产调用点迁至 paintDecorNinePatch 回落支路，navbg-tile 随 nav_bg 平铺化归零（参数保留同 fitWidth 退休口径） */
    fillBounds: Boolean = false,
): Modifier = this.clipToBounds().drawBehind {
    drawDecorCover(
        painter,
        anchor,
        contentInset = if (ninePatch) 1f else 0f,
        fitWidth = fitWidth,
        fillBounds = fillBounds,
    )
}

/**
 * Cover 自绘核心（§4）：内容框（源内禀每边内缩 [contentInset]，`.9.png`
 * = 1px 引导线环）保纵横比放大至覆满 dst——`s = max(dstW/cw, dstH/ch)`，
 * [fitWidth] 时 `s = dstW/cw`（v5 C-6）；[fillBounds] 时走早退分支——
 * `sx=dstW/cw, sy=dstH/ch` 独立轴向拉伸、内容框精确铺满 dst（v6 E-0，
 * [anchor] 忽略，内缩环同法剥除）；整图按 `src×s` 绘制，左上角 =
 * `anchor.align(内容框×s 放进 dst)` − `contentInset×s`（内缩环留在锚定
 * 框外，外层 `clipToBounds` 裁掉）。
 * 内禀非有限（含 Unspecified）或内容框非正 → `painter.draw(size)` 兜底。
 */
private fun DrawScope.drawDecorCover(
    painter: Painter,
    anchor: Alignment,
    contentInset: Float,
    fitWidth: Boolean,
    fillBounds: Boolean = false,
) {
    val iw = painter.intrinsicSize.width
    val ih = painter.intrinsicSize.height
    val cw = iw - contentInset * 2f
    val ch = ih - contentInset * 2f
    if (!iw.isFinite() || !ih.isFinite() || cw <= 0f || ch <= 0f) {
        with(painter) { draw(size) }
        return
    }
    // v6 E-0 fillBounds 早退分支（fitWidth 判定前）：独立轴向拉伸——
    // 内容框精确铺满 dst、anchor 忽略；引导环按 contentInset×s 平移到界外
    if (fillBounds) {
        val sx = size.width / cw
        val sy = size.height / ch
        translate(left = -contentInset * sx, top = -contentInset * sy) {
            with(painter) { draw(Size(iw * sx, ih * sy)) }
        }
        return
    }
    val scale = if (fitWidth) {
        size.width / cw
    } else {
        maxOf(size.width / cw, size.height / ch)
    }
    // 内容框（非整图）按 anchor 落位——CenterEnd 时右缘贴齐 dst 右缘
    val contentOff = anchor.align(
        size = IntSize((cw * scale).roundToInt(), (ch * scale).roundToInt()),
        space = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        layoutDirection = layoutDirection,
    )
    translate(
        left = contentOff.x - contentInset * scale,
        top = contentOff.y - contentInset * scale,
    ) {
        with(painter) { draw(Size(iw * scale, ih * scale)) }
    }
}

/**
 * navbg-tile 平铺几何产物：[scale] = `dstH / ch` 等比缩放比（宽随纵横比）、
 * [step] = `cw × scale` 逐 tile **内容框**步进（fix-round1 F-2：由整图
 * `iw·s` 收口为 `cw·s`——tile i 的 clipRect 窗即 `[i·step, i·step+step)`，
 * 引导环列/sliver 不落在相邻 tile 接缝）、[count] = 精确覆盖 dstW 所需
 * tile 数（封顶 [MAX_TILE_COUNT]，0 = 一笔不画）。
 */
internal class FitHeightTile(
    val scale: Float,
    val step: Float,
    val count: Int,
)

/** 单次 draw 平铺 tile 数硬上限——防御 pathological 窄内禀/超宽 dst 的逐格绘制爆炸（v7 S1 分段上限同族纪律） */
private const val MAX_TILE_COUNT = 64

/**
 * navbg-tile [canonical] 平铺几何：内容框高 `ch = ih − contentInset×2` 撑满
 * dstH → 等比 `scale = dstH / ch`；tile 原点 = `i × cw × scale`（i 自 0 起，
 * **内容框步进**——fix-round1 F-2 收口：原整图步进 `iw·s` 令每个周期内两
 * 内容带间夹 `2s` 的「tile i 右环列 + tile i+1 左环列」，raw .9.png 引导标
 * 在内部接缝上屏；现每 tile 仅其内容框 `[i·step, i·step+step)` 落槽，绘制侧
 * 以同宽 clipRect 把整图的引导环列/sliver 裁掉）；tile 数 =
 * `ceil((dstW + contentInset×scale) / (cw×scale))` 精确覆盖 dstW 后封顶
 * [MAX_TILE_COUNT]（contentInset=0 时 cw=iw，退化为整图步进、count 公式
 * 与原式等价）。内禀非有限、内容框 `cw/ch ≤ 0`、dst 非有限或 `scale/step`
 * 非正 → null（调用方回落 `painter.draw(size)`，与 drawDecorCover 兜底
 * 同语义）。
 */
internal fun fitHeightTileLayout(
    iw: Float,
    ih: Float,
    dstW: Float,
    dstH: Float,
    contentInset: Float,
): FitHeightTile? {
    val cw = iw - contentInset * 2f
    val ch = ih - contentInset * 2f
    if (!iw.isFinite() || !ih.isFinite() || cw <= 0f || ch <= 0f) return null
    if (!dstW.isFinite() || !dstH.isFinite()) return null
    val scale = dstH / ch
    val step = cw * scale
    if (!scale.isFinite() || scale <= 0f || !step.isFinite() || step <= 0f) return null
    val count = ceil(((dstW + contentInset * scale) / step).toDouble())
        .toInt()
        .coerceIn(0, MAX_TILE_COUNT)
    return FitHeightTile(scale, step, count)
}

/**
 * fix-round1 F-1 [canonical] nav_bg 引导环内缩量判别——`.9.png` 后缀命中
 * × npTc 在场性折成源图 px：**npTc 在场 ⟺ aapt 成品，位图已无引导环**
 *（npTc 的物理含义即「环已被 aapt 剥除、divs 为全位图坐标」，仓内自证 =
 * `RealPackSmokeTest` 钉死真包 nav_bg npTc 在场 750×253 全内容）→ `0`；
 * 后缀命中而 spec 缺席 = raw 原件（四缘 1px 引导环仍在位）→ `1f`；
 * 非 `.9.png` → `0`。navbg-tile 初版「凡 `.9.png` 一律 inset=1」对 aapt
 * 成品误裁冠/底各 ~1px 且缩放基底错取 `ih−2` 而非 `ih`——本函数即该回归
 * 的收口点（[paintDecorFitHeightTile] 形参 `contentInsetPx` 只取本函数
 * 折叠结果，布尔族不再承担「.9.png ⟺ 带环」假设）。
 */
internal fun navBgContentInsetPx(isNinePatch: Boolean, specPresent: Boolean): Float =
    if (isNinePatch && !specPresent) 1f else 0f

/**
 * navbg-tile（评审批 android-navbg-tile-1027，用户诉求「底部菜单栏的背景
 * 改成平铺方式」「等比例放大到整个高度但是横向平铺」）：nav_bg 整列带
 * **唯一口径**——内容框高等比缩放到 dstH（`s = dstH / ch`），沿 X 自 dst
 * 左缘以 `cw × s` **内容框步进**逐 tile 绘制（fix-round1 F-2：每 tile 先
 * `clipRect(i·step, 0, i·step+step, dstH)` 圈出本 tile 内容框窗，再
 * `translate(i·step − insetOff, −insetOff)` 画整图 `Size(iw·s, ih·s)`——
 * 内容框恰落窗内，整图的引导环列与右缘 sliver 交 clip 裁，相邻 tile
 * 内容带首尾相接、内部接缝不上环；`contentInsetPx = 0` 时 `cw = iw`、
 * clip 窗与整图同宽，退化为整图步进、语义不变）。末 tile 越界部分同交
 * clip/外层 `clipToBounds` 裁；循环上限 ≤[MAX_TILE_COUNT] 经
 * [fitHeightTileLayout] 封顶。v7 npTc 九点拉伸口径整体退役
 *（`paintDecorNinePatch` 连同分段几何件一并删除——spec 在场/缺席不
 * 分流渲染口径，钉死唯一口径；npTc 元数据物化管线保留，其**在场性**
 * 经 [navBgContentInsetPx] 回接为剥环判别，见 [PixelDecor.navBgNinePatch]）。
 * [contentInsetPx] = 引导环内缩量（源图 px，fix-round1 F-1 显式形参
 * 钉死：布尔族语义重订为「剥环量」由调用方折叠，不再以 `.9.png` 后缀
 * 直推）——`navBgContentInsetPx` 三分支：aapt 成品（npTc 在场）→ 0、
 * raw `.9.png` 原件 → 1、非 `.9.png` → 0。内缩量随缩放平移：环列出
 * 内容框窗被 clip 收口，与 [drawDecorCover] 引导环口径同族。
 * `clipToBounds().drawBehind{}` 纯绘制、零测量贡献——`Modifier.paint` 禁令
 * 不破（a61aab0 教训，见 [paintDecorBackground] KDoc）；painter 类型不做
 * 探测/解包（`Painter.draw` 委托链内禀处理 AsyncImagePainter/BitmapPainter/
 * CrossfadePainter 一切包装形态）。内禀非有限/内容框非正 →
 * `painter.draw(size)` 兜底（与 drawDecorCover 同语义；退化路径整图
 * 拉伸不剥环——内容框非正时剥环无定义，真件不可达，规格字面即此）。
 */
fun Modifier.paintDecorFitHeightTile(
    painter: Painter,
    /** 引导环内缩量（源图 px）——调用方经 [navBgContentInsetPx] 按 npTc 在场性折叠 */
    contentInsetPx: Float = 0f,
): Modifier = this.clipToBounds().drawBehind {
    val iw = painter.intrinsicSize.width
    val ih = painter.intrinsicSize.height
    val layout = fitHeightTileLayout(iw, ih, size.width, size.height, contentInsetPx)
    if (layout == null) {
        with(painter) { draw(size) }
        return@drawBehind
    }
    val scaled = Size(iw * layout.scale, ih * layout.scale)
    val insetOff = contentInsetPx * layout.scale
    for (i in 0 until layout.count) {
        val dstX = i * layout.step
        // fix-round1 F-2：per-tile 内容框窗 clip——整图引导环列（左环在
        // dstX−insetOff 起 insetOff 宽、右环在窗右缘外）与右缘 sliver
        // 全交 clip 裁，仅内容框 `Size(cw·s, dstH)` 落槽，内部接缝零环
        clipRect(left = dstX, top = 0f, right = dstX + layout.step, bottom = size.height) {
            translate(left = dstX - insetOff, top = -insetOff) {
                with(painter) { draw(scaled) }
            }
        }
    }
}

/**
 * 主背景装饰底衬（themepack-visual-v3 §4 重签）：painter 由调用方持有
 *（AppScaffold 要拿 `state` 门控扫描线——main_bg Success = 完成稿壁纸，
 * CRT 让位不画）。`state` Success → 图 Cover 居中裁铺满 + `pxBg@0.16`
 * 薄纱染层（α 0.45→0.16：pxBg 已=壁纸基色，薄纱即够，§0#2）；
 * Loading/Error 不画图不染层——透出调用方垫底的 opaque pxBg（§8 回落）。
 * `clipToBounds().drawBehind` 自绘——与 [paintDecorBackground] 同族零测量
 * 路径，不再走 `Modifier.paint`（挂点若迁离 fixed 约束也不踩坑）。
 * 挂点约束不变：仅 AppScaffold 底层 matchParentSize Spacer 单点使用——
 * 每挂点一份全屏解码，勿挂列表项等高频复用槽位。
 */
fun Modifier.pixelDecorBackdrop(painter: AsyncImagePainter): Modifier = composed {
    if (painter.state.collectAsState().value !is AsyncImagePainter.State.Success) {
        return@composed this
    }
    val tint = LocalPixelColors.current.pxBg.copy(alpha = 0.16f)
    clipToBounds().drawBehind {
        drawDecorCover(painter, Alignment.Center, contentInset = 0f, fitWidth = false)
        drawRect(tint)
    }
}
