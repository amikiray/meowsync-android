package io.github.aimkiray.meowsync.feature.playlist

import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.adaptive.WindowWidthClass
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 歌单头部形态判定（[playlistHeaderSpec]）：Expanded → 双栏（封面 308）；
 * 否则横向头部——视口高 <500 → 96，Medium → 160 + 按钮居中，Compact → 120。
 * Expanded 优先于短高。
 */
class PlaylistHeaderSpecTest {

    @Test
    fun `playlistHeaderSpec - Compact 常规高横向 120 不居中`() {
        assertEquals(
            PlaylistHeaderSpec(twoPane = false, coverSize = 120.dp, centerActions = false),
            playlistHeaderSpec(WindowWidthClass.Compact, 720.dp),
        )
    }

    @Test
    fun `playlistHeaderSpec - Medium 横向 160 按钮居中`() {
        assertEquals(
            PlaylistHeaderSpec(twoPane = false, coverSize = 160.dp, centerActions = true),
            playlistHeaderSpec(WindowWidthClass.Medium, 1280.dp),
        )
    }

    @Test
    fun `playlistHeaderSpec - Expanded 双栏封面 308`() {
        assertEquals(
            PlaylistHeaderSpec(twoPane = true, coverSize = 308.dp, centerActions = false),
            playlistHeaderSpec(WindowWidthClass.Expanded, 800.dp),
        )
    }

    @Test
    fun `playlistHeaderSpec - 短高封面 96`() {
        assertEquals(
            PlaylistHeaderSpec(twoPane = false, coverSize = 96.dp, centerActions = false),
            playlistHeaderSpec(WindowWidthClass.Compact, 428.dp),
        )
        assertEquals(
            PlaylistHeaderSpec(twoPane = false, coverSize = 96.dp, centerActions = true),
            playlistHeaderSpec(WindowWidthClass.Medium, 332.dp),
        )
    }

    @Test
    fun `playlistHeaderSpec - Expanded 优先于短高`() {
        assertEquals(
            PlaylistHeaderSpec(twoPane = true, coverSize = 308.dp, centerActions = false),
            playlistHeaderSpec(WindowWidthClass.Expanded, 415.dp),
        )
    }
}
