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
