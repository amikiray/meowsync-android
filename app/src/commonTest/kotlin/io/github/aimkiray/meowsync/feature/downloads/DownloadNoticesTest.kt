package io.github.aimkiray.meowsync.feature.downloads

import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.download.EnqueueResult
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * `DownloadNotices` 共享纯函数回归（S5/S18/F2）：
 * - [downloadStateNotice]：跨屏（Playlist/Search/History/Queue/Player）同口径的
 *   幂等提示——全曲已下载/在飞不重复报「已加入」；
 * - [enqueueResultNotice]：F2 单曲入队结果 → 文案全枚举钉测——
 *   引擎同事务判后回传是单曲入口唯一判读源；
 * - [downloadSourcePlaylistId]：只认列表形队列来源——SINGLE 源的 id 是 trackId、
 *   SEARCH/HISTORY/QUEUE 非歌单上下文，均不得污染 `DownloadEntity.playlistId`
 *   （archives「已下载 x」徽标的 join 键）。
 */
class DownloadNoticesTest {

    private fun source(type: QueueItemSourceType, id: String? = "x") =
        QueueSource(type = type, id = id, name = "src")

    // ── downloadStateNotice ──

    @Test
    fun `all completed - 已下载`() {
        val states = mapOf(
            "t1" to DownloadState.COMPLETED,
            "t2" to DownloadState.COMPLETED,
        )
        assertEquals("已下载", downloadStateNotice(states, listOf("t1", "t2")))
    }

    @Test
    fun `all in flight - 已在下载队列中`() {
        assertEquals(
            "已在下载队列中",
            downloadStateNotice(
                mapOf(
                    "t1" to DownloadState.QUEUED,
                    "t2" to DownloadState.RUNNING,
                    "t3" to DownloadState.PAUSED,
                ),
                listOf("t1", "t2", "t3"),
            ),
        )
    }

    @Test
    fun `mixed or terminal states - null 走入队路径`() {
        // 混合态（一首已下一首未下）不挡入队
        assertNull(
            downloadStateNotice(
                mapOf("t1" to DownloadState.COMPLETED),
                listOf("t1", "t2"),
            ),
        )
        // FAILED 属可重发终态（CANCELLED 幽灵态已自词表移除——取消=物理删行）
        assertNull(downloadStateNotice(mapOf("t1" to DownloadState.FAILED), listOf("t1")))
        // 未知行（无记录）/空列表直落 null
        assertNull(downloadStateNotice(emptyMap(), listOf("t1")))
        assertNull(downloadStateNotice(mapOf("t1" to DownloadState.COMPLETED), emptyList()))
    }

    // ── enqueueResultNotice（F2 全枚举） ──

    @Test
    fun `enqueueResultNotice maps every result`() {
        assertEquals("已加入下载队列", enqueueResultNotice(EnqueueResult.ENQUEUED))
        assertEquals("已下载", enqueueResultNotice(EnqueueResult.ALREADY_DOWNLOADED))
        assertEquals("已在下载队列中", enqueueResultNotice(EnqueueResult.ALREADY_QUEUED))
        assertEquals("已在下载队列中", enqueueResultNotice(EnqueueResult.PAUSED))
        // SKIPPED 仅 redownload 守卫产出（enqueue 不可达）——归通用兜底
        assertEquals("操作失败，请重试", enqueueResultNotice(EnqueueResult.SKIPPED))
        assertEquals("操作失败，请重试", enqueueResultNotice(EnqueueResult.FAILED))
    }

    // ── downloadSourcePlaylistId（S18 白名单） ──

    @Test
    fun `list-like sources pass their id`() {
        for (type in listOf(
            QueueItemSourceType.PLAYLIST,
            QueueItemSourceType.ALBUM,
            QueueItemSourceType.ARTIST,
        )) {
            assertEquals(
                "srv_42",
                downloadSourcePlaylistId(source(type, "srv_42")),
                "$type 应透传 source.id",
            )
        }
    }

    @Test
    fun `single source id is a trackId - never a playlistId`() {
        // playDownloaded 建的 SINGLE 源 id=trackId——登记进 playlistId 会污染
        // archives 徽标 join（单曲 id 被当歌单 id）
        assertNull(
            downloadSourcePlaylistId(source(QueueItemSourceType.SINGLE, "33894312")),
        )
    }

    @Test
    fun `non list sources return null`() {
        for (type in listOf(
            QueueItemSourceType.SEARCH,
            QueueItemSourceType.QUEUE,
            QueueItemSourceType.HISTORY,
        )) {
            assertNull(
                downloadSourcePlaylistId(source(type, "some_id")),
                "$type 不得透传 source.id",
            )
        }
        // 无源/源无 id → null
        assertNull(downloadSourcePlaylistId(null))
        assertNull(downloadSourcePlaylistId(source(QueueItemSourceType.PLAYLIST, null)))
        assertNull(downloadSourcePlaylistId(source(QueueItemSourceType.PLAYLIST, "  ")))
    }
}
