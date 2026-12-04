package io.github.aimkiray.meowsync.feature.home

import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SyncedKvDao
import io.github.aimkiray.meowsync.core.data.SyncedKvEntity
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistDao
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistEntity
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CoverFlowBacksideLoaderTest {
    private class PlaylistDaoFake : SyncedPlaylistDao {
        val rows = MutableStateFlow(mapOf<String, SyncedPlaylistEntity>())
        override suspend fun upsert(entity: SyncedPlaylistEntity) {
            rows.value = rows.value + (entity.playlistId to entity)
        }
        override suspend fun byId(id: String) = rows.value[id]
        override fun observeById(id: String): Flow<SyncedPlaylistEntity?> = rows.map { it[id] }
        override fun observeAlive(): Flow<List<SyncedPlaylistEntity>> = rows.map { it.values.toList() }
        override suspend fun alive() = rows.value.values.toList()
        override suspend fun setLocalDirty(id: String, dirty: Boolean) = Unit
        override suspend fun dirty() = emptyList<SyncedPlaylistEntity>()
        override suspend fun clearPristine() = Unit
        override suspend fun deleteById(id: String) = Unit
        override suspend fun clear() = Unit
    }

    private class KvDaoFake : SyncedKvDao {
        override suspend fun upsert(entity: SyncedKvEntity) = Unit
        override suspend fun get(key: String) = null
        override fun observe(key: String): Flow<SyncedKvEntity?> = MutableStateFlow(null)
        override suspend fun setLocalDirty(key: String, dirty: Boolean) = Unit
        override suspend fun dirty() = emptyList<SyncedKvEntity>()
        override suspend fun clearPristine() = Unit
        override suspend fun clear() = Unit
    }

    private data class Fixture(
        val dao: PlaylistDaoFake,
        val api: FakeMeowSyncApi,
        val loader: CoverFlowBacksideLoader,
    )

    private fun fixture(): Fixture {
        val dao = PlaylistDaoFake()
        val api = FakeMeowSyncApi()
        val repo = PlaylistCacheRepository(dao, KvDaoFake(), JsonUtil.json)
        return Fixture(dao, api, CoverFlowBacksideLoader(repo, MusicRepository(api, JsonUtil.json), JsonUtil.json))
    }

    private fun entity(id: String, raw: String, updatedAt: Long = 1) = SyncedPlaylistEntity(
        playlistId = id,
        name = "Test",
        coverImgUrl = null,
        trackCount = 0,
        updatedAt = updatedAt,
        deleted = false,
        rawJson = raw,
    )

    private fun trackJson(id: String, name: String = id) = """{"id":"$id","name":"$name","ar":[{"name":"A"}],"dt":1000}"""

    private suspend fun ready(loader: CoverFlowBacksideLoader, id: String): CoverFlowBacksideResult.Ready =
        loader.observe(id).first { it is CoverFlowBacksideResult.Ready } as CoverFlowBacksideResult.Ready


    @Test
    fun constructingLoaderOrBrowsingPlaylistsDoesNotPrefetch() = runTest {
        val f = fixture()
        f.dao.upsert(entity("776", """{"name":"Remote","neteasePlaylistId":"776"}"""))
        apiGuard(f.api)
        // No observe()/selection call exists in Browse; constructing the loader and
        // mutating library rows must remain network-free by itself.
        assertTrue(f.api.calls.isEmpty())
    }

    @Test
    fun embeddedTracksLoadWithoutNetworkAndPlaylistDocMergeRulesSurvive() = runTest {
        val f = fixture()
        f.dao.upsert(
            entity(
                "p1",
                """{"name":"Embedded","tracks":[${trackJson("1")},${trackJson("2")}],"removedTrackIds":["1"],"addedTracks":[${trackJson("3","added")}],"trackOverrides":{"2":{"name":"override"}},"trackOrder":["2","3"]}""",
            ),
        )
        apiGuard(f.api)
        val r = ready(f.loader, "p1")
        assertEquals(listOf("2", "3"), r.tracks.map { it.id })
        assertEquals(listOf("override", "added"), r.tracks.map { it.name })
        assertEquals("2 首", r.subtitle)
        assertTrue(f.api.calls.isEmpty())
    }

    @Test
    fun remoteTrackIdsOrderSurvivesChunkedSongDetailOrdering() = runTest {
        val f = fixture()
        f.dao.upsert(entity("777", """{"name":"Remote","neteasePlaylistId":"777"}"""))
        val orderedIds = (1..501).map { it.toString() }
        val detailIds = orderedIds.joinToString("") { """{"id":$it},""" }.dropLast(1)
        f.api.neteaseHandler = { name, params ->
            when (name) {
                "playlist_detail" -> json(
                    """{"code":200,"playlist":{"id":777,"name":"Remote","trackCount":501,"trackIds":[$detailIds]}}""",
                )
                "song_detail" -> {
                    val requested = params.getValue("ids").split(",")
                    // Return the reverse wire order; trackIds must remain authoritative.
                    val songs = requested.asReversed().joinToString(",") { trackJson(it) }
                    json("""{"code":200,"songs":[$songs]}""")
                }
                else -> error("unexpected $name $params")
            }
        }
        val r = ready(f.loader, "777")
        assertEquals(orderedIds, r.tracks.map { it.id })
        assertEquals(3, f.api.calls.size) // one detail + exactly two <=500-id song_detail chunks
    }


    @Test
    fun malformedNonemptyTrackIdsAreUnavailableNotEmptyPlayableList() = runTest {
        val f = fixture()
        f.dao.upsert(entity("778", """{"name":"Remote","neteasePlaylistId":"778"}"""))
        f.api.neteaseHandler = { name, _ ->
            if (name == "playlist_detail") {
                json("""{"code":200,"playlist":{"id":778,"trackCount":1,"trackIds":[{"v":1}]}}""")
            } else {
                error("unexpected $name")
            }
        }
        val r = f.loader.observe("778").first { it is CoverFlowBacksideResult.Unavailable }
        assertIs<CoverFlowBacksideResult.Unavailable>(r)
    }

    @Test
    fun hashCollidingDocumentsWithSameRevisionStillReloadExactContent() = runTest {
        val f = fixture()
        // "Aa" and "BB" collide in the Kotlin string hash polynomial at equal
        // length/position (1*31 + (-31) == 0 delta), so these two documents
        // share hashCode but differ in content. Pin the collision premise so
        // the regression stays meaningful if the fixture strings drift.
        val rawA = """{"name":"Aa","tracks":[${trackJson("1")}]}"""
        val rawB = """{"name":"BB","tracks":[${trackJson("1")}]}"""
        assertEquals(rawA.hashCode(), rawB.hashCode())
        assertTrue(rawA != rawB)
        apiGuard(f.api)

        // Same playlistId, same updatedAt, same deletion flag: only the raw
        // document distinguishes the rows. A 32-bit hashCode key would serve
        // the stale cached "Aa" parse for the "BB" document forever.
        f.dao.upsert(entity("hash1", rawA, updatedAt = 1))
        assertEquals("Aa", ready(f.loader, "hash1").title)
        f.dao.upsert(entity("hash1", rawB, updatedAt = 1))
        assertEquals("BB", ready(f.loader, "hash1").title)
        assertTrue(f.api.calls.isEmpty())
    }

    @Test
    fun repeatEntryUsesCacheAndUpdatedContentRefetches() = runTest {
        val f = fixture()
        f.dao.upsert(entity("779", """{"name":"Remote","neteasePlaylistId":"779"}""", updatedAt = 1))
        f.api.neteaseHandler = { name, _ ->
            when (name) {
                "playlist_detail" -> json("""{"code":200,"playlist":{"id":779,"trackCount":1,"trackIds":[{"id":1}]}}""")
                "song_detail" -> json("""{"code":200,"songs":[${trackJson("1")}]}""")
                else -> error("unexpected $name")
            }
        }
        assertEquals(listOf("1"), ready(f.loader, "779").tracks.map { it.id })
        assertEquals(listOf("1"), ready(f.loader, "779").tracks.map { it.id })
        assertEquals(2, f.api.calls.size)

        f.dao.upsert(entity("779", """{"name":"Remote","neteasePlaylistId":"779"}""", updatedAt = 2))
        ready(f.loader, "779")
        assertEquals(4, f.api.calls.size)
    }


    @Test
    fun cancelledSelectionSupersessionDoesNotPublishOrCacheStaleFetch() = runBlocking {
        val f = fixture()
        f.dao.upsert(entity("780", """{"name":"Remote","neteasePlaylistId":"780"}"""))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<JsonObject>()
        f.api.neteaseHandler = { name, _ ->
            if (name == "playlist_detail") {
                entered.complete(Unit)
                release.await()
            } else {
                json("""{"code":200,"songs":[${trackJson("1")}]}""")
            }
        }
        val firstCollect = async {
            f.loader.observe("780").first { it is CoverFlowBacksideResult.Ready }
        }
        withTimeout(2_000) { entered.await() }
        firstCollect.cancel()
        release.completeExceptionally(IllegalStateException("stale fetch"))
        firstCollect.join()
        assertTrue(firstCollect.isCancelled)

        // A later observation has no stale ready value and must start a fresh fetch.
        f.api.neteaseHandler = { name, _ ->
            when (name) {
                "playlist_detail" -> json("""{"code":200,"playlist":{"id":780,"trackCount":1,"trackIds":[{"id":1}]}}""")
                "song_detail" -> json("""{"code":200,"songs":[${trackJson("1")}]}""")
                else -> error("unexpected $name")
            }
        }
        assertEquals(listOf("1"), ready(f.loader, "780").tracks.map { it.id })
    }

    private fun apiGuard(api: FakeMeowSyncApi) {
        api.neteaseHandler = { name, _ -> error("network must not be used for embedded doc: $name") }
    }

    private fun json(body: String): JsonObject = JsonUtil.json.parseToJsonElement(body) as JsonObject
}
