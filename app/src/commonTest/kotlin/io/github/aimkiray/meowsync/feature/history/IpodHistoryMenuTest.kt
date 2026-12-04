package io.github.aimkiray.meowsync.feature.history

import kotlin.test.Test
import kotlin.test.assertEquals

class IpodHistoryMenuTest {

    @Test
    fun logicalToLazyIndex_withPlaylistsAndTracks_skipsBothSectionHeaders() {
        // Lazy layout: [hdr_playlists(0), pl0(1), pl1(2), hdr_tracks(3), tr0(4), tr1(5), tr2(6)]
        assertEquals(1, historyLogicalToLazyIndex(logicalIndex = 0, playlistCount = 2, trackCount = 3))
        assertEquals(2, historyLogicalToLazyIndex(logicalIndex = 1, playlistCount = 2, trackCount = 3))
        assertEquals(4, historyLogicalToLazyIndex(logicalIndex = 2, playlistCount = 2, trackCount = 3))
        assertEquals(5, historyLogicalToLazyIndex(logicalIndex = 3, playlistCount = 2, trackCount = 3))
        assertEquals(6, historyLogicalToLazyIndex(logicalIndex = 4, playlistCount = 2, trackCount = 3))
        assertEquals(-1, historyLogicalToLazyIndex(logicalIndex = 5, playlistCount = 2, trackCount = 3))
    }

    @Test
    fun logicalToLazyIndex_singleSectionAndEmpty() {
        // Tracks only: [hdr_tracks(0), tr0(1), tr1(2)]
        assertEquals(1, historyLogicalToLazyIndex(logicalIndex = 0, playlistCount = 0, trackCount = 2))
        assertEquals(2, historyLogicalToLazyIndex(logicalIndex = 1, playlistCount = 0, trackCount = 2))
        assertEquals(-1, historyLogicalToLazyIndex(logicalIndex = 2, playlistCount = 0, trackCount = 2))

        // Playlists only: [hdr_playlists(0), pl0(1)]
        assertEquals(1, historyLogicalToLazyIndex(logicalIndex = 0, playlistCount = 1, trackCount = 0))
        assertEquals(-1, historyLogicalToLazyIndex(logicalIndex = 1, playlistCount = 1, trackCount = 0))

        // Empty / negative
        assertEquals(-1, historyLogicalToLazyIndex(logicalIndex = 0, playlistCount = 0, trackCount = 0))
        assertEquals(-1, historyLogicalToLazyIndex(logicalIndex = -1, playlistCount = 2, trackCount = 2))
    }
}
