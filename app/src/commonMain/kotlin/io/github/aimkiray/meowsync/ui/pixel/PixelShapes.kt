package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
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
 * v4 §0#11 软 chrome：`LocalPixelDecor.softChrome`（亮包）时有效偏移收敛 `min(offset, 2.dp)`。
 * 使用 `ModifierNodeElement` 取代 `Modifier.composed`，消除每个控件实例的组合开销。
 */
fun Modifier.pixelShadow(
    offset: Dp = 4.dp,
    color: Color = Color.Black,
    shape: Shape = PixelCornerShape(),
): Modifier = this then PixelShadowElement(offset = offset, color = color, shape = shape)

private data class PixelShadowElement(
    val offset: Dp,
    val color: Color,
    val shape: Shape,
) : ModifierNodeElement<PixelShadowNode>() {
    override fun create() = PixelShadowNode(offset, color, shape)
    override fun update(node: PixelShadowNode) {
        node.updateParams(offset, color, shape)
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "pixelShadow"
        properties["offset"] = offset
        properties["color"] = color
        properties["shape"] = shape
    }
}

private class PixelShadowNode(
    private var offset: Dp,
    private var color: Color,
    private var shape: Shape,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var cachedSize: Size = Size.Unspecified
    private var cachedDensity: Float = Float.NaN
    private var cachedPath: Path? = null

    fun updateParams(offset: Dp, color: Color, shape: Shape) {
        if (this.shape != shape) {
            cachedSize = Size.Unspecified
            cachedPath = null
        }
        this.offset = offset
        this.color = color
        this.shape = shape
    }

    override fun ContentDrawScope.draw() {
        val softChrome = currentValueOf(LocalPixelDecor).softChrome
        val effOffset = if (softChrome) minOf(offset, 2.dp) else offset
        val off = effOffset.toPx()
        val path = if (cachedPath != null && cachedSize == size && cachedDensity == density) {
            cachedPath!!
        } else {
            shape.toPixelPath(size, this).also {
                cachedSize = size
                cachedDensity = density
                cachedPath = it
            }
        }
        withTransform({ translate(off, off) }) { drawPath(path, color) }
        drawContent()
    }
}

/**
 * 统一面板绘制：可选硬投影 → 主体填充 → 可选描边（`ModifierNodeElement` 缓存路径，
 * 零 `Modifier.composed` 开销）。
 * `borderWidth = 0.dp` 跳过描边；`shadowColor = null` 跳过投影。
 */
internal fun Modifier.pixelFrame(
    shape: Shape,
    backgroundColor: Color,
    borderColor: Color,
    borderWidth: Dp,
    shadowColor: Color? = null,
    shadowOffset: Dp = 4.dp,
): Modifier = this then PixelFrameElement(
    shape = shape,
    backgroundColor = backgroundColor,
    borderColor = borderColor,
    borderWidth = borderWidth,
    shadowColor = shadowColor,
    shadowOffset = shadowOffset,
)

private data class PixelFrameElement(
    val shape: Shape,
    val backgroundColor: Color,
    val borderColor: Color,
    val borderWidth: Dp,
    val shadowColor: Color?,
    val shadowOffset: Dp,
) : ModifierNodeElement<PixelFrameNode>() {
    override fun create() = PixelFrameNode(
        shape = shape,
        backgroundColor = backgroundColor,
        borderColor = borderColor,
        borderWidth = borderWidth,
        shadowColor = shadowColor,
        shadowOffset = shadowOffset,
    )
    override fun update(node: PixelFrameNode) {
        node.updateParams(shape, backgroundColor, borderColor, borderWidth, shadowColor, shadowOffset)
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "pixelFrame"
        properties["shape"] = shape
        properties["backgroundColor"] = backgroundColor
        properties["borderColor"] = borderColor
        properties["borderWidth"] = borderWidth
        properties["shadowColor"] = shadowColor
        properties["shadowOffset"] = shadowOffset
    }
}

private class PixelFrameNode(
    private var shape: Shape,
    private var backgroundColor: Color,
    private var borderColor: Color,
    private var borderWidth: Dp,
    private var shadowColor: Color?,
    private var shadowOffset: Dp,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var cachedSize: Size = Size.Unspecified
    private var cachedDensity: Float = Float.NaN
    private var cachedStrokePx: Float = Float.NaN
    private var cachedPath: Path? = null
    private var cachedBorderPath: Path? = null
    private var cachedBorderStyle: Stroke? = null

    fun updateParams(
        shape: Shape,
        backgroundColor: Color,
        borderColor: Color,
        borderWidth: Dp,
        shadowColor: Color?,
        shadowOffset: Dp,
    ) {
        if (this.shape != shape || this.borderWidth != borderWidth) {
            cachedSize = Size.Unspecified
            cachedPath = null
            cachedBorderPath = null
            cachedBorderStyle = null
        }
        this.shape = shape
        this.backgroundColor = backgroundColor
        this.borderColor = borderColor
        this.borderWidth = borderWidth
        this.shadowColor = shadowColor
        this.shadowOffset = shadowOffset
    }

    override fun ContentDrawScope.draw() {
        val stroke = borderWidth.toPx()
        if (cachedPath == null || cachedSize != size || cachedDensity != density || cachedStrokePx != stroke) {
            cachedPath = shape.toPixelPath(size, this)
            if (stroke > 0f) {
                cachedBorderPath = shape.toInsetPixelPath(size, this, stroke / 2f)
                cachedBorderStyle = Stroke(width = stroke, join = StrokeJoin.Miter)
            } else {
                cachedBorderPath = null
                cachedBorderStyle = null
            }
            cachedSize = size
            cachedDensity = density
            cachedStrokePx = stroke
        }
        val path = cachedPath!!
        val sc = shadowColor
        if (sc != null) {
            val softChrome = currentValueOf(LocalPixelDecor).softChrome
            val effShadowOffset = if (softChrome) minOf(shadowOffset, 2.dp) else shadowOffset
            val off = effShadowOffset.toPx()
            withTransform({ translate(off, off) }) { drawPath(path, sc) }
        }
        drawPath(path, backgroundColor)
        val bp = cachedBorderPath
        val bs = cachedBorderStyle
        if (bp != null && bs != null) {
            drawPath(path = bp, color = borderColor, style = bs)
        }
        drawContent()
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
