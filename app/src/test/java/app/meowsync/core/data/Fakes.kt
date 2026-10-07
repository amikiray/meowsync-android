package app.meowsync.core.data

import app.meowsync.core.model.AuthMeResponse
import app.meowsync.core.model.AuthStatusResponse
import app.meowsync.core.model.AuthUserResponse
import app.meowsync.core.model.CredentialsBody
import app.meowsync.core.model.ExternalLyricResponse
import app.meowsync.core.model.ImportPlaylistBody
import app.meowsync.core.model.OkResponse
import app.meowsync.core.model.QqStatusResponse
import app.meowsync.core.model.ServerPlaylistResponse
import app.meowsync.core.model.ServerPlaylistsResponse
import app.meowsync.core.model.SongMetaBody
import app.meowsync.core.model.SongMetaResponse
import app.meowsync.core.model.SyncPullResponse
import app.meowsync.core.model.SyncPushRequest
import app.meowsync.core.model.SyncPushResponse
import app.meowsync.core.network.MeowSyncApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject

/** 内存版 SyncStore——合并决策断言面；事务即直跑（合并原子性由 RoomSyncStore 保证） */
class FakeSyncStore : SyncStore {
    val playlists = LinkedHashMap<String, SyncedPlaylistEntity>()
    val kvs = LinkedHashMap<String, SyncedKvEntity>()
    val tombs = LinkedHashMap<String, PlaylistTombstoneEntity>()
    val metas = LinkedHashMap<String, String>()

    override suspend fun <T> inTransaction(block: suspend () -> T): T = block()

    override suspend fun playlist(playlistId: String): SyncedPlaylistEntity? =
        playlists[playlistId]

    override suspend fun upsertPlaylist(entity: SyncedPlaylistEntity) {
        playlists[entity.playlistId] = entity
    }

    override suspend fun deletePlaylistRow(playlistId: String) {
        playlists.remove(playlistId)
    }

    override suspend fun alivePlaylists(): List<SyncedPlaylistEntity> =
        playlists.values.filter { !it.deleted }

    override suspend fun kv(key: String): SyncedKvEntity? = kvs[key]

    override suspend fun upsertKv(entity: SyncedKvEntity) {
        kvs[entity.key] = entity
    }

    override suspend fun setKvDirty(key: String, dirty: Boolean) {
        kvs[key]?.let { kvs[key] = it.copy(localDirty = dirty) }
    }

    override suspend fun tombstone(playlistId: String): PlaylistTombstoneEntity? =
        tombs[playlistId]

    override suspend fun putTombstone(entity: PlaylistTombstoneEntity) {
        tombs[entity.playlistId] = entity
    }

    override suspend fun dropTombstone(playlistId: String) {
        tombs.remove(playlistId)
    }

    override suspend fun unpushedTombstones(): List<PlaylistTombstoneEntity> =
        tombs.values.filter { !it.pushed }

    override suspend fun markTombstonePushed(playlistId: String) {
        tombs[playlistId]?.let { tombs[playlistId] = it.copy(pushed = true) }
    }

    override suspend fun trimTombstones(cap: Int) {
        val excess = tombs.size - cap
        if (excess <= 0) return
        tombs.values.sortedBy { it.deletedAt }.take(excess).forEach { tombs.remove(it.playlistId) }
    }

    override suspend fun meta(key: String): String? = metas[key]

    override suspend fun putMeta(key: String, value: String) {
        metas[key] = value
    }

    override suspend fun since(): Long =
        metas[SyncMetaDao.KEY_SINCE]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

    override suspend fun putSince(value: Long) {
        metas[SyncMetaDao.KEY_SINCE] = value.coerceAtLeast(0L).toString()
    }

    /** 与 RoomSyncStore 同口径：墓碑整表与 localDirty 行跨 reset 留存 */
    override suspend fun clearSyncTables() {
        playlists.clear()
        kvs.entries.removeIf { !it.value.localDirty }
        metas.remove(SyncMetaDao.KEY_SINCE)
    }
}

/**
 * sync 面 MeowSyncApi fake：pull 页队列 + push 请求记录/可编程回包；
 * 非 sync 端点一律 error（本域不触达）。
 * 默认回包仿真实服务端：applied=key 串数组（`["playlist:x"]`）。
 */
class FakeSyncApi : MeowSyncApi {
    val pullPages = ArrayDeque<SyncPullResponse>()
    val pullSinceLog = mutableListOf<Long>()
    val pushedBodies = mutableListOf<SyncPushRequest>()
    // 默认回包仿真实服务端：applied=key 串数组
    var pushResponder: suspend (SyncPushRequest) -> SyncPushResponse = { req ->
        SyncPushResponse(
            code = 200,
            applied = req.changes.map { it.key },
        )
    }

    override suspend fun syncPull(since: Long): SyncPullResponse {
        pullSinceLog += since
        return pullPages.removeFirstOrNull() ?: SyncPullResponse(code = 200)
    }

    override suspend fun syncPush(body: SyncPushRequest): SyncPushResponse {
        pushedBodies += body
        return pushResponder(body)
    }

    override suspend fun authStatus(): AuthStatusResponse = error("unused")
    override suspend fun authMe(): AuthMeResponse = error("unused")
    override suspend fun authSetup(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogin(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogout(): OkResponse = error("unused")
    override suspend fun neteaseApi(apiName: String, params: Map<String, String>): JsonObject =
        error("unused")

    override suspend fun externalLyric(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): ExternalLyricResponse = error("unused")

    override suspend fun serverPlaylists(): ServerPlaylistsResponse = error("unused")
    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse =
        error("unused")

    override suspend fun refreshPlaylist(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun deletePlaylist(id: Long): OkResponse = error("unused")
    override suspend fun songMeta(songId: String): SongMetaResponse = error("unused")
    override suspend fun putSongMeta(songId: String, body: SongMetaBody): SongMetaResponse =
        error("unused")

    override suspend fun qqStatus(): QqStatusResponse = error("unused")
}

/** 在线态 fake */
class FakeConnectivityObserver(initial: Boolean = true) : ConnectivityObserver {
    val onlineFlow = MutableStateFlow(initial)
    var unmetered = true

    override val isOnline: Flow<Boolean> = onlineFlow
    override fun isOnlineNow(): Boolean = onlineFlow.value
    override fun isUnmeteredNow(): Boolean = unmetered
}

/** DAO fake（Flow 查询直给 MutableStateFlow；非路径成员抛错防误用） */
class FakeSyncedPlaylistDao(
    val aliveFlow: MutableStateFlow<List<SyncedPlaylistEntity>> = MutableStateFlow(emptyList()),
) : SyncedPlaylistDao {
    override fun observeAlive(): Flow<List<SyncedPlaylistEntity>> = aliveFlow
    override fun observeById(id: String): Flow<SyncedPlaylistEntity?> =
        aliveFlow.map { rows -> rows.firstOrNull { it.playlistId == id } }
    override suspend fun upsert(entity: SyncedPlaylistEntity) = error("unused")
    override suspend fun byId(id: String): SyncedPlaylistEntity? = error("unused")
    override suspend fun alive(): List<SyncedPlaylistEntity> = error("unused")
    override suspend fun deleteById(id: String) = error("unused")
    override suspend fun clear() = error("unused")
}

class FakeSyncedKvDao(
    val kvFlow: MutableStateFlow<Map<String, SyncedKvEntity>> = MutableStateFlow(emptyMap()),
) : SyncedKvDao {
    override fun observe(key: String): Flow<SyncedKvEntity?> = kvFlow.map { it[key] }
    override suspend fun upsert(entity: SyncedKvEntity) = error("unused")
    override suspend fun get(key: String): SyncedKvEntity? = error("unused")
    override suspend fun setLocalDirty(key: String, dirty: Boolean) = error("unused")
    override suspend fun clearPristine() = error("unused")
    override suspend fun clear() = error("unused")
}
