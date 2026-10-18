package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * v9 §0#1：`miniCoverLeftInset` 同心几何钉测——封面左缘 = 槽内缩 + 帽半径
 * − 封面半径；槽常量 (8,24,20) → 12dp（= 非胶囊行缘基准，巧合相等钉住防
 * 回归漂离）；环缝不变量 结果−capInset ≡ capRadius−coverRadius。
 */
class MiniPlayerCoverInsetTest {

    @Test
    fun `miniCoverLeftInset - 槽胶囊常量算得同心左缘 12dp`() {
        assertEquals(
            12.dp,
            miniCoverLeftInset(capInset = 8.dp, capRadius = 24.dp, coverRadius = 20.dp),
        )
    }

    @Test
    fun `miniCoverLeftInset - 环缝恒等于帽半径减封面半径`() {
        // 同心判据：left − capInset ≡ capRadius − coverRadius，任意参数成立
        assertEquals(4.dp, miniCoverLeftInset(8.dp, 24.dp, 20.dp) - 8.dp)
        assertEquals(2.dp, miniCoverLeftInset(8.dp, 24.dp, 22.dp) - 8.dp)
        assertEquals(0.dp, miniCoverLeftInset(6.dp, 20.dp, 20.dp) - 6.dp)
    }

    @Test
    fun `miniCoverLeftInset - 封面半径等于帽半径时左缘贴内缩`() {
        // 退化情形钉底：coverRadius = capRadius → 左缘 = capInset（环缝 0）
        assertEquals(8.dp, miniCoverLeftInset(8.dp, 24.dp, 24.dp))
    }
}
