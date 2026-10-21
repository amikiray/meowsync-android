package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * v9 §0#1（行高 56→64 重锚）：`miniCoverLeftInset` 同心几何钉测——封面左缘 =
 * 槽内缩 + 帽半径 − 封面半径；槽常量 (8,28,24) → 12dp（行高加高后帽半径
 * 24→28、封面半径 20→24 同步跟涨保 4dp 环缝，左缘仍收敛非胶囊行缘基准
 * 12dp——数值巧合相等钉住防回归漂离）；环缝不变量 结果−capInset ≡
 * capRadius−coverRadius。末案钉槽几何常量链本身：MINI_ROW_HEIGHT=64 →
 * 帽半径 28 → 封面 48（R24）→ 进度线内缩 42。
 */
class MiniPlayerCoverInsetTest {

    @Test
    fun `miniCoverLeftInset - 槽胶囊常量算得同心左缘 12dp`() {
        assertEquals(
            12.dp,
            miniCoverLeftInset(capInset = 8.dp, capRadius = 28.dp, coverRadius = 24.dp),
        )
    }

    @Test
    fun `miniCoverLeftInset - 环缝恒等于帽半径减封面半径`() {
        // 同心判据：left − capInset ≡ capRadius − coverRadius，任意参数成立
        assertEquals(4.dp, miniCoverLeftInset(8.dp, 28.dp, 24.dp) - 8.dp)
        assertEquals(2.dp, miniCoverLeftInset(8.dp, 24.dp, 22.dp) - 8.dp)
        assertEquals(0.dp, miniCoverLeftInset(6.dp, 20.dp, 20.dp) - 6.dp)
    }

    @Test
    fun `miniCoverLeftInset - 封面半径等于帽半径时左缘贴内缩`() {
        // 退化情形钉底：coverRadius = capRadius → 左缘 = capInset（环缝 0）
        assertEquals(8.dp, miniCoverLeftInset(8.dp, 24.dp, 24.dp))
    }

    @Test
    fun `槽几何链 - 行高 64 导出帽半径 28 封面 48 进度内缩 42`() {
        assertEquals(64.dp, MINI_ROW_HEIGHT)
        // 帽半径 = (行高 − 槽 vertical 4dp×2 内缩) / 2——胶囊 50% clip 正圆帽
        assertEquals(28.dp, (MINI_ROW_HEIGHT - 8.dp) / 2)
        assertEquals(8.dp, MINI_CAP_INSET)
        assertEquals(28.dp, MINI_CAP_RADIUS)
        // 同心环缝恒 4dp：封面半径 = 帽半径 − 4
        assertEquals(MINI_CAP_RADIUS - 4.dp, MINI_COVER_SIZE / 2)
        // 胶囊态进度线内缩 = 槽边距 + 帽半径 + 6 平顶余量（不探出正圆帽）
        assertEquals(MINI_CAP_INSET + MINI_CAP_RADIUS + 6.dp, MINI_PROGRESS_INSET)
    }
}
