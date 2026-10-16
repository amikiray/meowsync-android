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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
