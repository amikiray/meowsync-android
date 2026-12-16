package io.github.aimkiray.meowsync.feature

import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.download.DownloadHttpException
import io.github.aimkiray.meowsync.core.download.DownloadLineage
import io.github.aimkiray.meowsync.core.download.DownloadUnplayableException
import io.github.aimkiray.meowsync.core.download.InsufficientStorageException
import io.github.aimkiray.meowsync.core.download.PlatformFile
import io.github.aimkiray.meowsync.core.download.errorReason
import io.github.aimkiray.meowsync.core.lyrics.LrcParser
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.lyrics.mergeLyrics
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateBody
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateResponse
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.feature.history.HistoryDocCodec
import io.github.aimkiray.meowsync.feature.player.QueueDragState
import io.github.aimkiray.meowsync.ui.ipod.ipodLcdImeAdjustment
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch3And4FixesTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `LrcParser clamps extreme offsetMs to 1 hour`() {
        assertEquals(3_600_000L, LrcParser.offsetMs("[offset:9999999999999]"))
        assertEquals(-3_600_000L, LrcParser.offsetMs("[offset:-9999999999999]"))
        val lines = LrcParser.parse("[offset:-9999999999999]\n[00:10.00]hello")
        assertEquals(1, lines.size)
        assertEquals(3_610_000L, lines[0].timeMs)
    }

    @Test
    fun `mergeLyrics keeps first translation on duplicate timestamps`() {
        val main = LrcParser.parse("[00:10.00]orig")
        val trans = LrcParser.parse("[00:10.00]first\n[00:10.00]second\n[00:20.00]third")
        val merged = mergeLyrics(main, trans, emptyList())
        assertEquals(1, merged.size)
        assertEquals("first", merged[0].translation)
    }

    @Test
    fun `DownloadFailureVocab prioritizes storage full and HTTP over offline`() {
        assertEquals("INSUFFICIENT_STORAGE", errorReason(InsufficientStorageException(), offline = true))
        assertEquals("HTTP_404", errorReason(DownloadHttpException(404, "not found", authMarked = false), offline = true))
        assertEquals("AUTH", errorReason(DownloadHttpException(401, "auth", authMarked = true), offline = true))
        assertEquals(
            "UNPLAYABLE:COPYRIGHT",
            errorReason(DownloadUnplayableException(reason = "COPYRIGHT", trackId = "t1"), offline = true),
        )
        assertEquals("NETWORK", errorReason(okio.IOException("reset"), offline = true))
    }

    @Test
    fun `HistoryDocCodec deduplicates duplicate track and playlist ids`() {
        val tracksJson = """[{"id":"1","name":"A"},{"id":"1","name":"A-dup"},{"id":"2","name":"B"}]"""
        val tracks = HistoryDocCodec.tracks(tracksJson, json)
        assertEquals(listOf("1", "2"), tracks.map { it.id })

        val plJson = """[{"id":"p1","name":"One"},{"id":"p1","name":"One-dup"},{"id":"p2","name":"Two"}]"""
        val playlists = HistoryDocCodec.playlists(plJson, json)
        assertEquals(listOf("p1", "p2"), playlists.map { it.id })
    }

    @Test
    fun `QueueDragState rejects finish when item moved into played or current region`() {
        val state = QueueDragState(rowHeightPx = 60f)
        state.begin(queueId = 42L, index = 2, startPointerY = 120f)
        state.dragBy(dy = 60f, movePointer = true)
        assertEquals(180f, state.pointerY, 1e-4f)
        // Auto-scroll compensates offsetY without moving finger viewport Y
        state.dragBy(dy = 30f, movePointer = false)
        assertEquals(180f, state.pointerY, 1e-4f)
        assertEquals(90f, state.offsetY, 1e-4f)
        // Track advanced to index 1 while currentIndex became 1 (minIndex = 2) -> reject move
        assertNull(state.finish(resolveIndex = { 1 }, minIndex = 2, maxIndex = 5))
        assertTrue(state.pointerY.isNaN())
    }

    @Test
    fun `DownloadLineage persists resolved audio extension for 100-percent part reuse`() {
        val dir = kotlin.io.path.createTempDirectory("lineage-ext").toFile()
        try {
            val marker: PlatformFile = File(dir, "t1.src")
            val lineage = DownloadLineage(marker, "key-1")
            lineage.record("\"etag-abc\"", 12345L)
            assertNull(lineage.read()?.ext)
            lineage.recordExt("flac")
            val read = lineage.read()
            assertEquals("\"etag-abc\"", read?.etag)
            assertEquals(12345L, read?.total)
            assertEquals("flac", read?.ext)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `LyricsRepository lyricTranslation failure does not trigger cascading duplicate LLM calls`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val api = object : io.github.aimkiray.meowsync.core.network.MeowSyncApi by FakeMeowSyncApi() {
            override suspend fun aiLyricTranslate(body: AiLyricTranslateBody): AiLyricTranslateResponse {
                calls++
                gate.await()
                return AiLyricTranslateResponse(code = 500, tlyric = null)
            }
        }
        val repo = LyricsRepository(api, MusicRepository(api, json), FakeLocalFileLocator(), json)
        val a = async { repo.lyricTranslation("track-1") }
        val b = async { repo.lyricTranslation("track-1") }
        testScheduler.runCurrent()
        gate.complete(Unit)
        assertNull(a.await())
        assertNull(b.await())
        assertEquals(1, calls)
    }

    @Test
    fun `ipodLcdImeAdjustment columnImePadding matches effectiveLcdHeight on letterboxed compact viewport`() {
        val adj = ipodLcdImeAdjustment(
            viewportHeight = 1100.dp,
            systemBarTop = 24.dp,
            systemBarBottom = 24.dp,
            imeBottom = 350.dp,
            lcdHeight = 700.dp,
            showWheel = false,
            topMargin = 16.dp,
        )
        // frameHeight = 976, outerV = 62 -> effectiveIme = 288 -> columnImePadding = 288 - 24 = 264
        assertTrue(adj.applyColumnImePadding)
        assertEquals(264.dp, adj.columnImePadding)
        assertEquals(648.dp, adj.effectiveLcdHeight)
    }
}
