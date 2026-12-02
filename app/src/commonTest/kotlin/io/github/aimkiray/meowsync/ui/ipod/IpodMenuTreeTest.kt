package io.github.aimkiray.meowsync.ui.ipod

import io.github.aimkiray.meowsync.core.data.LibraryPlaylistBrief
import io.github.aimkiray.meowsync.core.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodMenuTreeTest {

    @Test
    fun mainMenu_labelsAndOrder() {
        val items = IpodMenuTree.mainItems(nowPlayingEnabled = true, shuffleEnabled = true)
        assertEquals(
            listOf("音乐", "设置", "随机播放", "正在播放"),
            items.map { it.label },
        )
        assertEquals(
            listOf(IpodMenuId.Music, IpodMenuId.Settings, IpodMenuId.Shuffle, IpodMenuId.NowPlaying),
            items.map { it.id },
        )
        assertTrue(items.all { it.enabled })
    }

    @Test
    fun nowPlaying_staysVisibleWhenDisabled() {
        val items = IpodMenuTree.mainItems(nowPlayingEnabled = false, shuffleEnabled = false)
        val nowPlaying = items.last()
        assertEquals("正在播放", nowPlaying.label)
        assertFalse(nowPlaying.enabled)
        assertFalse(items.first { it.id == IpodMenuId.Shuffle }.enabled)
    }

    @Test
    fun musicMenu_labelsAndOrder() {
        assertEquals(
            listOf("Cover Flow", "我的歌单", "已下载", "播放历史", "本机下载", "搜索"),
            IpodMenuTree.musicItems().map { it.label },
        )
    }

    @Test
    fun centerOnMusic_opensMusic_evenWithNowPlaying() {
        assertEquals(
            IpodMenuAction.OpenHomePage(IpodHomePage.Music),
            IpodMenuTree.activateMain(IpodMenuId.Music, nowPlayingEnabled = true),
        )
    }

    @Test
    fun nowPlaying_withoutCurrent_isNone() {
        assertEquals(
            IpodMenuAction.None,
            IpodMenuTree.activateMain(IpodMenuId.NowPlaying, nowPlayingEnabled = false),
        )
        assertEquals(
            IpodMenuAction.OpenPlayer,
            IpodMenuTree.activateMain(IpodMenuId.NowPlaying, nowPlayingEnabled = true),
        )
    }

    @Test
    fun musicDestinations() {
        assertEquals(
            IpodMenuAction.OpenHomePage(IpodHomePage.CoverFlow),
            IpodMenuTree.activateMusic(IpodMenuId.CoverFlow),
        )
        assertEquals(
            IpodMenuAction.OpenHomePage(IpodHomePage.Playlists),
            IpodMenuTree.activateMusic(IpodMenuId.Playlists),
        )
        assertEquals(
            IpodMenuAction.OpenHomePage(IpodHomePage.Archives),
            IpodMenuTree.activateMusic(IpodMenuId.Archives),
        )
        assertEquals(IpodMenuAction.OpenHistory, IpodMenuTree.activateMusic(IpodMenuId.History))
        assertEquals(IpodMenuAction.OpenDownloads, IpodMenuTree.activateMusic(IpodMenuId.Downloads))
        assertEquals(IpodMenuAction.OpenSearch, IpodMenuTree.activateMusic(IpodMenuId.Search))
    }

    @Test
    fun split_onForHomeAndSettings_offForPlayerSearchCoverFlow() {
        assertTrue(ipodHomeSplit(IpodHomePage.Main))
        assertTrue(ipodHomeSplit(IpodHomePage.Music))
        assertFalse(ipodHomeSplit(IpodHomePage.CoverFlow))
        assertFalse(ipodHomeSplit(IpodHomePage.Playlists))
        assertFalse(ipodHomeSplit(IpodHomePage.Archives))
        assertTrue(ipodRouteSplit("settings"))
        assertFalse(ipodRouteSplit("player"))
        assertFalse(ipodRouteSplit("search"))
        assertFalse(ipodRouteSplit("playlist"))
    }

    @Test
    fun coverFlow_emptyAndSingleAreSafe() {
        assertEquals(emptyList(), coverFlowItems(emptyList()))
        assertEquals(-1, stepCoverIndex(0, 0, 1))
        val one = listOf(
            LibraryPlaylistBrief("lib_1", "A", "http://cover", 3, 0L),
        )
        val covers = coverFlowItems(one)
        assertEquals(1, covers.size)
        assertEquals(0, stepCoverIndex(1, 0, 1))
        assertEquals(0, stepCoverIndex(1, 0, -1))
    }

    @Test
    fun shuffleTracks_prefersRecent_thenQueue_thenEmpty() {
        val recent = listOf(Track(id = "a"))
        val queue = listOf(Track(id = "b"))
        assertEquals(recent, ipodShuffleTracks(recent, queue))
        assertEquals(queue, ipodShuffleTracks(emptyList(), queue))
        assertEquals(emptyList(), ipodShuffleTracks(emptyList(), emptyList()))
    }
}

class IpodSelectionTest {

    @Test
    fun firstEnabled_and_skipDisabled_and_clamp() {
        val enabled = listOf(true, false, true, false)
        assertEquals(0, firstEnabledIndex(enabled))
        assertEquals(2, stepSelection(enabled, 0, 1))
        assertEquals(2, stepSelection(enabled, 2, 1))
        assertEquals(0, stepSelection(enabled, 2, -1))
        assertEquals(0, stepSelection(enabled, 0, -1))
        assertEquals(-1, firstEnabledIndex(listOf(false, false)))
        assertEquals(-1, stepSelection(listOf(false, false), 0, 1))
        assertEquals(-1, stepSelection(emptyList(), 0, 1))
    }

    @Test
    fun preserveSelection_byIdentity_thenNearest() {
        val ids = listOf("a", "b", "c")
        assertEquals(1, preserveSelection(ids, listOf(true, true, true), "b"))
        assertEquals(2, preserveSelection(ids, listOf(false, false, true), "b"))
        assertEquals(-1, preserveSelection(ids, listOf(false, false, false), "b"))
        assertEquals(0, preserveSelection(ids, listOf(true, true, true), null))
    }
}

class IpodMenuControllerTest {

    @Test
    fun staleUnregister_doesNotClearNewerOwner() {
        val controller = IpodMenuController()
        var stepped = 0
        val first = IpodMenuOwner(onStep = {}, onActivate = {}, onLocalBack = { false })
        val second = IpodMenuOwner(
            onStep = { stepped += it },
            onActivate = {},
            onLocalBack = { false },
        )
        val unregisterFirst = controller.register(first)
        controller.register(second)
        unregisterFirst()
        controller.step(1)
        controller.activate()
        assertEquals(1, stepped)
        assertTrue(controller.hasOwner)
    }

    @Test
    fun noOwner_isNoOp() {
        val controller = IpodMenuController()
        controller.step(1)
        controller.activate()
        assertFalse(controller.localBack())
        assertFalse(controller.hasOwner)
    }
}

class WheelDebounceTest {

    @Test
    fun leadingEdge_75ms_withFakeClock() {
        var now = 0L
        val gate = WheelStepGate(75L) { now }
        assertTrue(gate.tryAccept())
        now = 74
        assertFalse(gate.tryAccept())
        now = 75
        assertTrue(gate.tryAccept())
        now = 149
        assertFalse(gate.tryAccept())
        now = 150
        assertTrue(gate.tryAccept())
    }
}
