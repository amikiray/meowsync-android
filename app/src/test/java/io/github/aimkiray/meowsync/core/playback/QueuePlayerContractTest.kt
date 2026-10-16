package io.github.aimkiray.meowsync.core.playback

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `QueuePlayer.REPEAT_*`/`STATE_*` 是 ExoQueuePlayer 直通 ExoPlayer 的域常量——
 * 值必须与 `Player.REPEAT_MODE_*`/`Player.STATE_*` 同序（曾发生 ALL/ONE 倒置：
 * 镜像与偏好写 ALL 而播放器实际吃进 REPEAT_MODE_ONE，"列表循环"表现为单曲
 * 重播、队尾永不回卷）。此断言钉住双域同值契约，防再犯。
 */
class QueuePlayerContractTest {

    @Test
    fun `REPEAT 常量与 media3 REPEAT_MODE 同值`() {
        assertEquals(Player.REPEAT_MODE_OFF, QueuePlayer.REPEAT_OFF)
        assertEquals(Player.REPEAT_MODE_ONE, QueuePlayer.REPEAT_ONE)
        assertEquals(Player.REPEAT_MODE_ALL, QueuePlayer.REPEAT_ALL)
    }

    @Test
    fun `STATE 常量与 media3 STATE 同值`() {
        assertEquals(Player.STATE_IDLE, QueuePlayer.STATE_IDLE)
        assertEquals(Player.STATE_BUFFERING, QueuePlayer.STATE_BUFFERING)
        assertEquals(Player.STATE_READY, QueuePlayer.STATE_READY)
        assertEquals(Player.STATE_ENDED, QueuePlayer.STATE_ENDED)
    }
}
