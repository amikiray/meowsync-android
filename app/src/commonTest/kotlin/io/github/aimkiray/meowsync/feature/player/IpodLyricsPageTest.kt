package io.github.aimkiray.meowsync.feature.player

import androidx.compose.ui.text.font.FontWeight
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodLyricsPageTest {

    // ── ipodLyricsContentKind ──

    @Test
    fun contentKind_emptyLinesWhileLoading_isLoading() {
        assertEquals(
            IpodLyricsContentKind.Loading,
            ipodLyricsContentKind(loading = true, lineCount = 0, synced = false),
        )
    }

    @Test
    fun contentKind_emptyLinesNotLoading_isEmpty() {
        assertEquals(
            IpodLyricsContentKind.Empty,
            ipodLyricsContentKind(loading = false, lineCount = 0, synced = false),
        )
    }

    @Test
    fun contentKind_emptyLinesEvenWhenSynced_isEmpty() {
        // synced=true with zero lines cannot occur via the repo chain, but the
        // state machine must degrade to Empty rather than render a blank list.
        assertEquals(
            IpodLyricsContentKind.Empty,
            ipodLyricsContentKind(loading = false, lineCount = 0, synced = true),
        )
    }

    @Test
    fun contentKind_syncedWithLines_isSynced() {
        assertEquals(
            IpodLyricsContentKind.Synced,
            ipodLyricsContentKind(loading = false, lineCount = 42, synced = true),
        )
    }

    @Test
    fun contentKind_unsyncedWithLines_isPlain() {
        assertEquals(
            IpodLyricsContentKind.Plain,
            ipodLyricsContentKind(loading = false, lineCount = 7, synced = false),
        )
    }

    @Test
    fun contentKind_hotReloadKeepsPreviousLines_notLoading() {
        // Binding/rematch hot reloads set loading=true while previous lines are
        // still present — the body must keep showing lyrics, not flash the loader.
        assertEquals(
            IpodLyricsContentKind.Synced,
            ipodLyricsContentKind(loading = true, lineCount = 30, synced = true),
        )
        assertEquals(
            IpodLyricsContentKind.Plain,
            ipodLyricsContentKind(loading = true, lineCount = 5, synced = false),
        )
    }

    // ── ipodLyricFollowSuppressed ──

    @Test
    fun followSuppressed_insideWindow_isTrue() {
        assertTrue(ipodLyricFollowSuppressed(suppressedUntilMs = 10_000L, nowMs = 9_999L))
    }

    @Test
    fun followSuppressed_atWindowEnd_isFalse() {
        assertFalse(ipodLyricFollowSuppressed(suppressedUntilMs = 10_000L, nowMs = 10_000L))
    }

    @Test
    fun followSuppressed_pastWindow_isFalse() {
        assertFalse(ipodLyricFollowSuppressed(suppressedUntilMs = 10_000L, nowMs = 14_000L))
    }

    @Test
    fun followSuppressed_disarmedZero_isFalse() {
        // Center press re-engages by zeroing the window — any position tick must follow.
        assertFalse(ipodLyricFollowSuppressed(suppressedUntilMs = 0L, nowMs = 1L))
    }

    @Test
    fun lyricLineStyle_highlightedNeverShrinksBelowInactive() {
        val active = ipodLyricLineStyle(highlighted = true)
        val inactive = ipodLyricLineStyle(highlighted = false)
        assertTrue(active.fontSize >= inactive.fontSize)
        assertEquals(FontWeight.Bold, active.fontWeight)
    }
}
