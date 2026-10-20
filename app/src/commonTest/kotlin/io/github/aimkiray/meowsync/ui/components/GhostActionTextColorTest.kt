package io.github.aimkiray.meowsync.ui.components

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `GhostTextAction` 文案三色优先级（[ghostActionTextColor]）：
 * disabled > pressed > base——disabled 态压 dim 优先于 pressed 高亮。
 * （原 DownloadsScreen/SettingsScreen 两份逐字 `when` 归一后的唯一实现钉。）
 */
class GhostActionTextColorTest {

    private val base = Color(0xFF112233)
    private val dim = Color(0xFF445566)
    private val primary = Color(0xFF778899)

    @Test
    fun `enabled 未按压走 base`() {
        assertEquals(
            base,
            ghostActionTextColor(
                enabled = true, pressed = false,
                base = base, disabledColor = dim, pressedColor = primary,
            ),
        )
    }

    @Test
    fun `enabled 按压变 pressedColor`() {
        assertEquals(
            primary,
            ghostActionTextColor(
                enabled = true, pressed = true,
                base = base, disabledColor = dim, pressedColor = primary,
            ),
        )
    }

    @Test
    fun `disabled 压 disabledColor——同帧 pressed 不抢`() {
        assertEquals(
            dim,
            ghostActionTextColor(
                enabled = false, pressed = false,
                base = base, disabledColor = dim, pressedColor = primary,
            ),
        )
        assertEquals(
            dim,
            ghostActionTextColor(
                enabled = false, pressed = true,
                base = base, disabledColor = dim, pressedColor = primary,
            ),
        )
    }
}
