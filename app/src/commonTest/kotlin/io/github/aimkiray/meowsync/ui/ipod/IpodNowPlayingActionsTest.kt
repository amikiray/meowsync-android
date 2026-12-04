package io.github.aimkiray.meowsync.ui.ipod

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodNowPlayingActionsTest {
    @Test
    fun actionsChild_exposesAllPlayerProductFeaturesInFixedOrder() {
        val actions = ipodNowPlayingActionItems(downloading = false, downloaded = false)
        assertEquals(
            listOf(
                IpodNowPlayingAction.Queue,
                IpodNowPlayingAction.Lyrics,
                IpodNowPlayingAction.Download,
                IpodNowPlayingAction.More,
                IpodNowPlayingAction.Speed,
                IpodNowPlayingAction.Quality,
            ),
            actions.map { it.action },
        )
        assertEquals(
            listOf("队列", "歌词", "下载", "更多", "倍速", "音质"),
            actions.map { it.label },
        )
        assertTrue(actions.all { it.enabled })
    }

    @Test
    fun downloadAction_mirrorsPlayerTriState() {
        val downloading = ipodNowPlayingActionItems(downloading = true, downloaded = false)
            .first { it.action == IpodNowPlayingAction.Download }
        assertEquals("下载中", downloading.label)
        assertFalse(downloading.enabled)

        val downloaded = ipodNowPlayingActionItems(downloading = false, downloaded = true)
            .first { it.action == IpodNowPlayingAction.Download }
        assertEquals("已下载", downloaded.label)
        assertTrue(downloaded.enabled)

        val plain = ipodNowPlayingActionItems(downloading = false, downloaded = false)
            .first { it.action == IpodNowPlayingAction.Download }
        assertEquals("下载", plain.label)
        assertTrue(plain.enabled)
    }

    @Test
    fun scrub_usesOneSecondPerRawTickEvenAtHighVelocity() {
        val fast = IpodWheelRotation(direction = 1, velocity = 20f)
        assertEquals(
            61_000L,
            ipodNowPlayingScrubPositionMs(60_000L, 120_000L, fast.direction),
        )
        assertEquals(
            59_000L,
            ipodNowPlayingScrubPositionMs(60_000L, 120_000L, -fast.direction),
        )
        assertEquals(120_000L, ipodNowPlayingScrubPositionMs(119_500L, 120_000L, fast.direction))
        assertEquals(0L, ipodNowPlayingScrubPositionMs(500L, 120_000L, -fast.direction))
    }
}
