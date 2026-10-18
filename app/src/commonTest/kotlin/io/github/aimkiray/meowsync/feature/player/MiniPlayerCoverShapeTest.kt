package io.github.aimkiray.meowsync.feature.player

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * v8 §3.5：`miniCoverShape` 门控钉测——胶囊激活 → CircleShape（正圆）；
 * 非胶囊 → null（CoverImage 走 steps 像素推导），保证「仅胶囊态生效」。
 */
class MiniPlayerCoverShapeTest {

    @Test
    fun `miniCoverShape - 胶囊激活返回 CircleShape`() {
        val shape = miniCoverShape(capsuleActive = true)
        // cand-b 断言精度并入：固化「与胶囊端帽同形状定义」契约
        //（CircleShape ≡ RoundedCornerShape(percent=50) 正圆族），而非仅单例引用
        assertTrue(shape is RoundedCornerShape)
        assertEquals(CircleShape, shape)
        assertSame(CircleShape, shape)
    }

    @Test
    fun `miniCoverShape - 非胶囊返回 null 走像素切角路径`() {
        assertNull(miniCoverShape(capsuleActive = false))
    }
}
