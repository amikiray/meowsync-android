package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.min

/**
 * DESIGN.md §4 形状语言：阶梯切角 + 硬描边 + 硬投影 + 按压落影。
 * 全局唯一路径实现——所有像素组件共用这一份。
 */

/**
 * 阶梯切角路径（§4.2）：每角从直角削去 `steps × s` 的阶梯，
 * 每阶沿边走 `s`、再向内走 `s` 交替（纯水平/垂直段，无对角线、不出界），
 * 形成 45° 像素斜切。方向约定：右上=右→下，右下=下→左，左下=左→上，左上=上→右。
 * `steps=2, s=2dp` 时右上角轨迹 `(w-4,0) → (w-2,0) → (w-2,2) → (w,2) → (w,4)`。
 *
 * 前置条件：`steps * s ≤ min(w, h) / 2`，否则 `cap` 收敛到半边长、阶梯被压平
 * （S4.1：调用方保证切角量不超尺寸一半；本函数只 clamp 不报错）。
 */
internal fun resolvePixelCornerMetrics(
    width: Float,
    height: Float,
    steps: Int,
    stepPx: Float,
): Pair<Float, Float>? {
    if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return null
    val safeSteps = steps.coerceAtLeast(0)
    val safeS = if (stepPx.isFinite()) stepPx.coerceAtLeast(0f) else 0f
    val cap = min(safeSteps * safeS, min(width, height) / 2f)
    val effStep = if (safeSteps > 0) cap / safeSteps else 0f
    return cap to effStep
}

fun pixelPath(size: Size, steps: Int, s: Float): Path = Path().apply {
    val w = size.width
    val h = size.height
    val (cap, effStep) = resolvePixelCornerMetrics(w, h, steps, s) ?: return@apply
    val safeSteps = steps.coerceAtLeast(0)
    moveTo(cap, 0f)
    lineTo(w - cap, 0f)
    repeat(safeSteps) { i -> // 右上：右走 effStep、下走 effStep
        lineTo(w - (safeSteps - 1 - i) * effStep, i * effStep)
        lineTo(w - (safeSteps - 1 - i) * effStep, (i + 1) * effStep)
    }
    lineTo(w, h - cap)
    repeat(safeSteps) { i -> // 右下：下走 effStep、左走 effStep
        lineTo(w - i * effStep, h - cap + (i + 1) * effStep)
        lineTo(w - (i + 1) * effStep, h - cap + (i + 1) * effStep)
    }
    lineTo(cap, h)
    repeat(safeSteps) { i -> // 左下：左走 effStep、上走 effStep
        lineTo((safeSteps - 1 - i) * effStep, h - i * effStep)
        lineTo((safeSteps - 1 - i) * effStep, h - (i + 1) * effStep)
    }
    lineTo(0f, cap)
    repeat(safeSteps) { i -> // 左上：上走 effStep、右走 effStep
        lineTo(i * effStep, cap - (i + 1) * effStep)
        lineTo((i + 1) * effStep, cap - (i + 1) * effStep)
    }
    close()
}

/** 仅顶部两角切角的变体——BottomSheet 顶边（§4.3/5.10）。 */
fun pixelTopPath(size: Size, steps: Int, s: Float): Path = Path().apply {
    val w = size.width
    val h = size.height
    val (cap, effStep) = resolvePixelCornerMetrics(w, h, steps, s) ?: return@apply
    val safeSteps = steps.coerceAtLeast(0)
    moveTo(cap, 0f)
    lineTo(w - cap, 0f)
    repeat(safeSteps) { i -> // 右上
        val k = safeSteps - i
        lineTo(w - (k - 1) * effStep, i * effStep)
        lineTo(w - (k - 1) * effStep, (i + 1) * effStep)
    }
    lineTo(w, h)
    lineTo(0f, h)
    lineTo(0f, cap)
    repeat(safeSteps) { i -> // 左上：上走 effStep、右走 effStep（同 pixelPath）
        lineTo(i * effStep, cap - (i + 1) * effStep)
        lineTo((i + 1) * effStep, cap - (i + 1) * effStep)
    }
    close()
}

/** 阶梯切角 Shape（默认 `steps=2, step=2dp`）。 */
class PixelCornerShape(
    val steps: Int = 2,
    val step: Dp = 2.dp,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline = Outline.Generic(pixelPath(size, steps, with(density) { step.toPx() }))

    override fun equals(other: Any?): Boolean =
        other is PixelCornerShape && other.steps == steps && other.step == step

    override fun hashCode(): Int = 31 * steps + step.hashCode()

    override fun toString(): String = "PixelCornerShape(steps=$steps, step=$step)"
}

/** 顶角切角 Shape——`steps=3, step=2dp`，底边直角（sheet 用）。 */
class PixelTopCornerShape(
    val steps: Int = 3,
    val step: Dp = 2.dp,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline = Outline.Generic(pixelTopPath(size, steps, with(density) { step.toPx() }))

    override fun equals(other: Any?): Boolean =
        other is PixelTopCornerShape && other.steps == steps && other.step == step

    override fun hashCode(): Int = 31 * steps + step.hashCode()

    override fun toString(): String = "PixelTopCornerShape(steps=$steps, step=$step)"
}

/**
 * 沿 [shape] 路径画 `width` 描边（miter 交，硬边）。
 * 描边完全收在布局界内：路径内缩 `width/2` 再居中描（S4.2——直接居中描
 * 半幅会越界染到相邻组件）。
 */
fun Modifier.pixelBorder(
    width: Dp,
    color: Color,
    shape: Shape = PixelCornerShape(),
): Modifier = drawWithCache {
    val stroke = width.toPx()
    val path = shape.toInsetPixelPath(size, this, stroke / 2f)
    val style = Stroke(width = stroke, join = StrokeJoin.Miter)
    onDrawBehind {
        if (stroke > 0f) {
            drawPath(path = path, color = color, style = style)
        }
    }
}

/**
 * 右下偏移 [offset] 的纯色硬投影（零模糊）。
 * v4 §0#11 软 chrome：`LocalPixelDecor.softChrome`（亮包）时有效偏移收敛
 * `min(offset, 2.dp)`——柔美壁纸下 4dp 阶梯硬影拖脏灰带；像素壳/暗包原值
 * 零变化。`composed` 读 Local——签名与 Modifier 链用法不变，调用点零改。
 */
fun Modifier.pixelShadow(
    offset: Dp = 4.dp,
    color: Color = Color.Black,
    shape: Shape = PixelCornerShape(),
): Modifier = composed {
    // §0#11：softChrome 时有效影偏移上限 2dp（Dp 实现 Comparable，minOf 即 min(offset, 2.dp)）
    val effOffset = if (LocalPixelDecor.current.softChrome) minOf(offset, 2.dp) else offset
    drawWithCache {
        val off = effOffset.toPx()
        val path = shape.toPixelPath(size, this)
        onDrawBehind {
            withTransform({ translate(off, off) }) { drawPath(path, color) }
        }
    }
}

/**
 * 统一面板绘制：可选硬投影 → 主体填充 → 可选描边（一次 drawWithCache）。
 * `borderWidth = 0.dp` 跳过描边；`shadowColor = null` 跳过投影。
 * v4 §0#11 软 chrome：`LocalPixelDecor.softChrome`（亮包）时 `shadowOffset`
 * 收敛 `min(offset, 2.dp)`；像素壳/暗包原值零变化。`composed` 读 Local——
 * internal 签名与全部 Modifier 链调用点兼容，无需动调用方。
 */
internal fun Modifier.pixelFrame(
    shape: Shape,
    backgroundColor: Color,
    borderColor: Color,
    borderWidth: Dp,
    shadowColor: Color? = null,
    shadowOffset: Dp = 4.dp,
): Modifier = composed {
    // §0#11：与 pixelShadow 同闸——softChrome 时影偏移 ≤2dp
    val effShadowOffset = if (LocalPixelDecor.current.softChrome) {
        minOf(shadowOffset, 2.dp)
    } else {
        shadowOffset
    }
    drawWithCache {
        val path = shape.toPixelPath(size, this)
        val off = if (shadowColor != null) effShadowOffset.toPx() else 0f
        val stroke = borderWidth.toPx()
        // S4.2：描边路径内缩半幅，让 stroke 外边贴齐布局界、不向 sibling 渗色。
        val borderPath = if (stroke > 0f) shape.toInsetPixelPath(size, this, stroke / 2f) else null
        val borderStyle = if (stroke > 0f) Stroke(width = stroke, join = StrokeJoin.Miter) else null
        onDrawBehind {
            if (shadowColor != null) {
                withTransform({ translate(off, off) }) { drawPath(path, shadowColor) }
            }
            drawPath(path, backgroundColor)
            if (borderPath != null && borderStyle != null) {
                drawPath(
                    path = borderPath,
                    color = borderColor,
                    style = borderStyle,
                )
            }
        }
    }
}

internal fun Shape.toPixelPath(size: Size, density: Density): Path = when (this) {
    is PixelCornerShape -> pixelPath(size, steps, with(density) { step.toPx() })
    is PixelTopCornerShape -> pixelTopPath(size, steps, with(density) { step.toPx() })
    else -> pixelPath(size, 2, with(density) { 2.dp.toPx() })
}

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

/**
 * 各边向内偏移 [inset] px 的等效切角路径（S4.2 描边用）。
 * 阶梯路径全为轴对齐段，缩外接矩形再平移 = 每条边精确内缩。
 */
private fun Shape.toInsetPixelPath(size: Size, density: Density, inset: Float): Path =
    toPixelPath(
        Size(
            (size.width - 2 * inset).coerceAtLeast(0f),
            (size.height - 2 * inset).coerceAtLeast(0f),
        ),
        density,
    ).apply { translate(Offset(inset, inset)) }
