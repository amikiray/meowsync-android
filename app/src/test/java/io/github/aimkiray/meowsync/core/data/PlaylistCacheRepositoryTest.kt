package io.github.aimkiray.meowsync.core.data

import app.cash.turbine.test
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §12.5 lib:index 序应用到 synced_playlist 存活集：
 * order 数组序（Web 形态）+ playlists 数组序/摘要（规格形态）双兼容；
 * index-only id 占位；未登记行坠尾；deleted 的 index 行不参与排序。
 */
class PlaylistCacheRepositoryTest {

    private val json = JsonUtil.json

    private fun row(id: String, updatedAt: Long = 0, name: String = "P$id") =
        SyncedPlaylistEntity(id, name, "cover/$id", 3, updatedAt, deleted = false, rawJson = "{}")

    private fun repo(
        rows: List<SyncedPlaylistEntity>,
        libIndex: String?,
        libDeleted: Boolean = false,
    ): PlaylistCacheRepository {
        val playlistDao = FakeSyncedPlaylistDao(MutableStateFlow(rows))
        val kvDao = FakeSyncedKvDao(
            MutableStateFlow(
                buildMap {
                    libIndex?.let {
                        put(
                            PlaylistCacheRepository.KEY_LIB_INDEX,
                            SyncedKvEntity("lib:index", it, 1, deleted = libDeleted),
                        )
                    }
                },
            ),
        )
        return PlaylistCacheRepository(
            playlistDao = playlistDao,
            kvDao = kvDao,
            json = json,
        )
    }

    @Test
    fun `Web 形态 order 数组驱动排序；未登记行坠尾`() = runTest {
        val r = repo(
            rows = listOf(row("a"), row("b"), row("c")),
            libIndex = """{"order":["c","a"],"removedDefaultPlaylists":[]}""",
        )
        r.library.test {
            assertEquals(listOf("c", "a", "b"), awaitItem().map { it.playlistId })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `规格形态 playlists 数组序 + 摘要渲染字段`() = runTest {
        val r = repo(
            rows = listOf(row("a", name = "甲")),
            libIndex = """{"playlists":[{"id":"b","name":"索引B","coverImgUrl":"cb","trackCount":9},{"id":"a","name":"idxA"}]}""",
        )
        r.library.test {
            val list = awaitItem()
            assertEquals(listOf("b", "a"), list.map { it.playlistId })
            val b = list[0]
            assertTrue(b.fromIndexOnly)          // 行缺失 → index 摘要占位
            assertEquals("索引B", b.name)
            assertEquals(9, b.trackCount)
            assertEquals("甲", list[1].name)     // 行字段优先于 index 摘要
            assertEquals(3, list[1].trackCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `lib-index 行缺失或已墓碑 → 回退 DAO 序`() = runTest {
        repo(listOf(row("a"), row("b")), libIndex = null).library.test {
            assertEquals(listOf("a", "b"), awaitItem().map { it.playlistId })
            cancelAndIgnoreRemainingEvents()
        }
        repo(
            listOf(row("a"), row("b")),
            libIndex = """{"order":["b"]}""",
            libDeleted = true,
        ).library.test {
            assertEquals(listOf("a", "b"), awaitItem().map { it.playlistId })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `addablePlaylists：indexOnly 占位与 single_song_ 壳出列，lib 索引序保持`() = runTest {
        val r = repo(
            rows = listOf(
                row("local_pl_1"),
                row("saved_queue_9"),
                row("single_song_x"),
                row("123456"),
            ),
            libIndex = """{"order":["idxonly","123456","single_song_x","local_pl_1","saved_queue_9"],
                "playlists":[{"id":"idxonly","name":"占位","trackCount":2}]}""",
        )
        r.addablePlaylists.test {
            // idxonly（indexOnly 占位）与 single_song_x 出列；saved_queue_/local_pl_/数字单在列
            assertEquals(
                listOf("123456", "local_pl_1", "saved_queue_9"),
                awaitItem().map { it.playlistId },
            )
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `LibIndexCodec rebuildValue 保序 + 未知字段透传`() {
        val existing = json.parseToJsonElement(
            """{"order":["a","x","b"],"removedDefaultPlaylists":["d"],"other":1}""",
        ) as JsonObject
        val live = listOf(row("a"), row("b"), row("new"))
        val v = LibIndexCodec.rebuildValue(existing, live, now = 999)
        assertEquals("""["a","b","new"]""", v["order"].toString())
        assertEquals("1", v["other"].toString())
        assertEquals("""["d"]""", v["removedDefaultPlaylists"].toString())
        assertEquals("999", v["updatedAt"].toString())
        assertTrue(v["playlists"].toString().contains(""""name":"Pnew""""))
    }
}
