package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadStates
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * S8 `DownloadedCoverIndex` 测试（JVM：`PlatformFile` = java.io.File）：
 * - COMPLETED + coverPath 在案 + 文件存在 → `file://` URI 同步可查；
 * - coverPath 空/非 COMPLETED/文件缺席 → 不记 URI；
 * - 行摘除/离 COMPLETED/coverPath 清零 → URI 摘除（重下自动复探）；
 * - 同一 (trackId, coverPath) 高频发射只 stat 一次（探测热度记账）。
 */
class DownloadedCoverIndexTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var locator: LocalFileLocator
    private lateinit var rows: MutableStateFlow<List<DownloadEntity>>
    private lateinit var scope: TestScope
    private lateinit var index: DownloadedCoverIndex

    /** coverFile 探测计数包——断言「同对只探一次」/「无 coverPath 不探」 */
    private var coverProbes = 0
    private lateinit var probeLocator: FakeLocalFileLocator

    private fun entity(
        trackId: String,
        state: String,
        coverPath: String? = null,
    ) = DownloadEntity(
        trackId = trackId,
        playlistId = null,
        state = state,
        progress = 0f,
        filePath = null,
        bytes = 0,
        totalBytes = null,
        coverPath = coverPath,
        lyricsPath = null,
        downloadedAt = null,
        error = null,
        updatedAt = 0,
        title = "",
        artist = "",
        durationMs = 0,
    )

    @Before
    fun setUp() {
        coverProbes = 0
        val inner = FakeLocalFileLocator()
        probeLocator = inner
        locator = CountingLocator(inner)
        rows = MutableStateFlow(emptyList())
        scope = TestScope()
        index = DownloadedCoverIndex(locator = locator, rows = rows, appScope = scope)
        index.start()
    }

    /** coverFile 计数委托——其余成员透传 inner（音频/歌词不受影响） */
    private inner class CountingLocator(
        private val inner: FakeLocalFileLocator,
    ) : LocalFileLocator by inner {
        override suspend fun coverFile(trackId: String): PlatformFile? {
            coverProbes++
            return inner.coverFile(trackId)
        }
    }

    private fun cover(trackId: String): File =
        tmp.newFile("$trackId.cover").also {
            probeLocator.coverFiles[trackId] = it
        }

    @Test
    fun `completed row with existing cover artifact exposes file uri`() = runTest {
        val f = cover("t1")
        rows.value = listOf(entity("t1", DownloadStates.COMPLETED, coverPath = "t1.cover"))
        scope.testScheduler.advanceUntilIdle()

        val uri = index.coverUri("t1")
        assertEquals(f.toURI().toString(), uri)
        assertTrue(uri!!.startsWith("file:"))
    }

    @Test
    fun `rows without coverPath or not completed never probe locator`() = runTest {
        cover("t1")
        rows.value = listOf(
            entity("t1", DownloadStates.COMPLETED, coverPath = null),
            entity("t2", DownloadStates.RUNNING, coverPath = "t2.cover"),
            entity("t3", DownloadStates.FAILED, coverPath = "t3.cover"),
            entity("t4", DownloadStates.QUEUED, coverPath = "t4.cover"),
        )
        scope.testScheduler.advanceUntilIdle()

        assertNull(index.coverUri("t1"))
        assertNull(index.coverUri("t2"))
        assertNull(index.coverUri("t3"))
        assertNull(index.coverUri("t4"))
        // coverPath 恒空的行不探（COUNTING 闸：只有 COMPLETED+coverPath 才 stat）
        assertEquals(0, coverProbes)
    }

    @Test
    fun `missing cover file yields no uri but still counts as probed`() = runTest {
        // locator miss（文件缺席）也是终态——不产 URI、不重复烧 stat
        rows.value = listOf(entity("t1", DownloadStates.COMPLETED, coverPath = "t1.cover"))
        scope.testScheduler.advanceUntilIdle()
        assertNull(index.coverUri("t1"))
        assertEquals(1, coverProbes)

        // 再发一行触 refresh——同 (id, path) 已记账，不重探
        rows.value = listOf(
            entity("t1", DownloadStates.COMPLETED, coverPath = "t1.cover"),
            entity("t2", DownloadStates.COMPLETED, coverPath = "t2.cover"),
        )
        scope.testScheduler.advanceUntilIdle()
        assertNull(index.coverUri("t1"))
        assertEquals(2, coverProbes)   // 只多探 t2
    }

    @Test
    fun `uri pruned when row leaves completed or coverPath cleared`() = runTest {
        cover("t1")
        rows.value = listOf(entity("t1", DownloadStates.COMPLETED, coverPath = "t1.cover"))
        scope.testScheduler.advanceUntilIdle()
        assertTrue(index.coverUri("t1") != null)

        // 行降回 RUNNING（重下/回退）→ URI 摘除
        rows.value = listOf(entity("t1", DownloadStates.RUNNING, coverPath = "t1.cover"))
        scope.testScheduler.advanceUntilIdle()
        assertNull(index.coverUri("t1"))

        // coverPath 清零 → 摘除
        rows.value = listOf(entity("t1", DownloadStates.COMPLETED, coverPath = null))
        scope.testScheduler.advanceUntilIdle()
        assertNull(index.coverUri("t1"))

        // 行摘除 → 摘除；重回 COMPLETED 同路径 → 已摘探记可复探
        rows.value = emptyList()
        scope.testScheduler.advanceUntilIdle()
        rows.value = listOf(entity("t1", DownloadStates.COMPLETED, coverPath = "t1.cover"))
        scope.testScheduler.advanceUntilIdle()
        assertTrue(index.coverUri("t1") != null)
    }

    @Test
    fun `same pair probes once across high frequency emissions`() = runTest {
        cover("t1")
        // 下载进度发射节拍模拟：同一 (id, coverPath) 多帧
        repeat(5) { i ->
            rows.value = listOf(
                entity("t1", DownloadStates.COMPLETED, coverPath = "t1.cover")
                    .copy(progress = i / 5f, updatedAt = i.toLong()),
            )
            scope.testScheduler.advanceUntilIdle()
        }
        assertEquals(1, coverProbes)
        assertTrue(index.coverUri("t1") != null)
    }

    @Test
    fun `changed coverPath re-probes and swaps uri`() = runTest {
        val f1 = cover("t1")
        rows.value = listOf(entity("t1", DownloadStates.COMPLETED, coverPath = "a.cover"))
        scope.testScheduler.advanceUntilIdle()
        assertEquals(f1.toURI().toString(), index.coverUri("t1"))

        // coverPath 换新（rename/重下换档）→ 复探换新 URI
        rows.value = listOf(entity("t1", DownloadStates.COMPLETED, coverPath = "b.cover"))
        scope.testScheduler.advanceUntilIdle()
        assertEquals(2, coverProbes)
        assertEquals(f1.toURI().toString(), index.coverUri("t1"))
    }

    @Test
    fun `coverFile throw is not terminal - retried on next emission`() = runTest {
        var failOnce = true
        val flaky = object : LocalFileLocator by probeLocator {
            override suspend fun coverFile(trackId: String): PlatformFile? {
                if (failOnce) throw RuntimeException("boom")
                return probeLocator.coverFile(trackId)
            }
        }
        val idx = DownloadedCoverIndex(flaky, rows, scope)
        idx.start()
        cover("t1")
        rows.value = listOf(entity("t1", DownloadStates.COMPLETED, coverPath = "t1.cover"))
        scope.testScheduler.advanceUntilIdle()
        assertNull(idx.coverUri("t1"))

        failOnce = false
        rows.value = listOf(
            entity("t1", DownloadStates.COMPLETED, coverPath = "t1.cover"),
            entity("t2", DownloadStates.COMPLETED),
        )
        scope.testScheduler.advanceUntilIdle()
        assertTrue(idx.coverUri("t1") != null)
    }
}
