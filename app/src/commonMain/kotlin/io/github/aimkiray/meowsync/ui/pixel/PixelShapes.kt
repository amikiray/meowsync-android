package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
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
fun pixelPath(size: Size, steps: Int, s: Float): Path = Path().apply {
    val w = size.width
    val h = size.height
    val cap = min(steps * s, min(w, h) / 2f)
    moveTo(cap, 0f)
    lineTo(w - cap, 0f)
    repeat(steps) { i -> // 右上：右走 s、下走 s
        lineTo(w - (steps - 1 - i) * s, i * s)
        lineTo(w - (steps - 1 - i) * s, (i + 1) * s)
    }
    lineTo(w, h - cap)
    repeat(steps) { i -> // 右下：下走 s、左走 s
        lineTo(w - i * s, h - cap + (i + 1) * s)
        lineTo(w - (i + 1) * s, h - cap + (i + 1) * s)
    }
    lineTo(cap, h)
    repeat(steps) { i -> // 左下：左走 s、上走 s
        lineTo((steps - 1 - i) * s, h - i * s)
        lineTo((steps - 1 - i) * s, h - (i + 1) * s)
    }
    lineTo(0f, cap)
    repeat(steps) { i -> // 左上：上走 s、右走 s
        lineTo(i * s, cap - (i + 1) * s)
        lineTo((i + 1) * s, cap - (i + 1) * s)
    }
    close()
}

/** 仅顶部两角切角的变体——BottomSheet 顶边（§4.3/5.10）。 */
fun pixelTopPath(size: Size, steps: Int, s: Float): Path = Path().apply {
    val w = size.width
    val h = size.height
    val cap = min(steps * s, min(w, h) / 2f)
    moveTo(cap, 0f)
    lineTo(w - cap, 0f)
    repeat(steps) { i -> // 右上
        val k = steps - i
        lineTo(w - (k - 1) * s, i * s)
        lineTo(w - (k - 1) * s, (i + 1) * s)
    }
    lineTo(w, h)
    lineTo(0f, h)
    lineTo(0f, cap)
    repeat(steps) { i -> // 左上：上走 s、右走 s（同 pixelPath）
        lineTo(i * s, cap - (i + 1) * s)
        lineTo((i + 1) * s, cap - (i + 1) * s)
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
): Modifier = drawBehind {
    val stroke = width.toPx()
    drawPath(
        path = shape.toInsetPixelPath(size, this, stroke / 2f),
        color = color,
        style = Stroke(width = stroke, join = StrokeJoin.Miter),
    )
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
    drawBehind {
        val off = effOffset.toPx()
        val path = shape.toPixelPath(size, this)
        withTransform({ translate(off, off) }) { drawPath(path, color) }
    }
}

/**
 * 按压落影（§4.1 方案 A）：按下时内容整体平移 `offset` 落到投影位置。
 * 由调用方同步隐藏投影层。
 * v4 §0#11：`LocalPixelDecor.softChrome`（亮包）时按压位移同步收敛
 * `min(offset, 2.dp)`——与 pixelShadow/pixelFrame 影偏移同闸，保「落到影位」
 * 语义；像素壳/暗包原值零变化。
 *
 * 本函数为参考实现/备用 API——当前活路径为 PixelButton（Filled/Danger 分支）
 * 与 PlayTransportButton（像素分支）两处内联 `graphicsLayer` 按压平移，已按
 * 同口径收敛（softChrome 时 4dp→2dp）；现无调用点。
 */
@Composable
fun Modifier.pixelPressable(
    interactionSource: MutableInteractionSource,
    offset: Dp = 4.dp,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val softChrome = LocalPixelDecor.current.softChrome
    val off = with(LocalDensity.current) {
        (if (softChrome) minOf(offset, 2.dp) else offset).toPx()
    }
    return graphicsLayer {
        translationX = if (pressed) off else 0f
        translationY = if (pressed) off else 0f
    }
}

/**
 * 统一面板绘制：可选硬投影 → 主体填充 → 可选描边（一次 drawBehind）。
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
    // §0#11：与 pixelShadow/pixelPressable 同闸——softChrome 时影偏移 ≤2dp
    val effShadowOffset = if (LocalPixelDecor.current.softChrome) {
        minOf(shadowOffset, 2.dp)
    } else {
        shadowOffset
    }
    drawBehind {
        val path = shape.toPixelPath(size, this)
        if (shadowColor != null) {
            val off = effShadowOffset.toPx()
            withTransform({ translate(off, off) }) { drawPath(path, shadowColor) }
        }
        drawPath(path, backgroundColor)
        if (borderWidth.toPx() > 0f) {
            // S4.2：描边路径内缩半幅，让 stroke 外边贴齐布局界、不向 sibling 渗色。
            val stroke = borderWidth.toPx()
            drawPath(
                path = shape.toInsetPixelPath(size, this, stroke / 2f),
                color = borderColor,
                style = Stroke(
                    width = stroke,
                    join = StrokeJoin.Miter,
                ),
            )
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
