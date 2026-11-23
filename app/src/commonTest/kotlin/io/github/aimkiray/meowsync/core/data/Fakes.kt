package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.model.AiLyricTranslateBody
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateResponse
import io.github.aimkiray.meowsync.core.model.AiStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthMeResponse
import io.github.aimkiray.meowsync.core.model.AuthStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthUserResponse
import io.github.aimkiray.meowsync.core.model.CredentialsBody
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.ImportPlaylistBody
import io.github.aimkiray.meowsync.core.model.LyricCandidatesResponse
import io.github.aimkiray.meowsync.core.model.LyricManualHitResponse
import io.github.aimkiray.meowsync.core.model.LyricManualPickBody
import io.github.aimkiray.meowsync.core.model.MatchStateResponse
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.QqStatusResponse
import io.github.aimkiray.meowsync.core.model.RetryMatchBody
import io.github.aimkiray.meowsync.core.model.RetryMatchResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistsResponse
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.SongMetaBody
import io.github.aimkiray.meowsync.core.model.SongMetaResponse
import io.github.aimkiray.meowsync.core.model.SyncPullResponse
import io.github.aimkiray.meowsync.core.model.SyncPushRequest
import io.github.aimkiray.meowsync.core.model.SyncPushResponse
import io.github.aimkiray.meowsync.core.model.UnlockCandidatesResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualHitResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualPickBody
import io.github.aimkiray.meowsync.core.model.UnlockResolveMediaResponse
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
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

    override suspend fun dirtyPlaylists(): List<SyncedPlaylistEntity> =
        playlists.values.filter { it.localDirty }

    override suspend fun setPlaylistDirty(playlistId: String, dirty: Boolean) {
        playlists[playlistId]?.let { playlists[playlistId] = it.copy(localDirty = dirty) }
    }

    override suspend fun kv(key: String): SyncedKvEntity? = kvs[key]

    override suspend fun upsertKv(entity: SyncedKvEntity) {
        kvs[entity.key] = entity
    }

    override suspend fun setKvDirty(key: String, dirty: Boolean) {
        kvs[key]?.let { kvs[key] = it.copy(localDirty = dirty) }
    }

    override suspend fun dirtyKvs(): List<SyncedKvEntity> =
        kvs.values.filter { it.localDirty }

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

    /** 与 RoomSyncStore 同口径：墓碑整表与两表 localDirty 行跨 reset 留存 */
    override suspend fun clearSyncTables() {
        // MutableCollection.removeAll(predicate)：java.util.Collection.removeIf
        // 的公共对等形（K/N 无 JUC 面）——语义逐字等价
        playlists.entries.removeAll { !it.value.localDirty }
        kvs.entries.removeAll { !it.value.localDirty }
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

    /** 拉页前钩子（测试挂门制造持锁在途窗；默认直落） */
    var pullHook: suspend (since: Long) -> Unit = {}

    override suspend fun syncPull(since: Long): SyncPullResponse {
        pullSinceLog += since
        pullHook(since)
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
    override suspend fun neteaseApi(
        apiName: String,
        params: Map<String, String>,
        exemptUiRequestTimeout: Boolean,
    ): JsonObject = error("unused")

    override suspend fun externalLyric(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): ExternalLyricResponse = error("unused")

    override suspend fun lyricCandidates(
        id: String,
        title: String,
        artist: String,
        durationSec: Long?,
    ): LyricCandidatesResponse = error("unused")
    override suspend fun manualLyric(id: String): LyricManualHitResponse = error("unused")
    override suspend fun bindManualLyric(body: LyricManualPickBody): LyricManualHitResponse =
        error("unused")
    override suspend fun unbindManualLyric(id: String): OkResponse = error("unused")

    override suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse =
        error("unused")
    override suspend fun manualUnlock(id: String): UnlockManualHitResponse = error("unused")
    override suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse =
        error("unused")
    override suspend fun unbindManualUnlock(id: String): OkResponse = error("unused")
    override suspend fun unlockResolveMedia(input: String): UnlockResolveMediaResponse =
        error("unused")

    override suspend fun aiStatus(): AiStatusResponse = error("unused")
    override suspend fun aiLyricTranslate(body: AiLyricTranslateBody): AiLyricTranslateResponse =
        error("unused")

    override suspend fun serverPlaylists(): ServerPlaylistsResponse = error("unused")
    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse =
        error("unused")

    override suspend fun refreshPlaylist(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun deletePlaylist(id: Long): OkResponse = error("unused")
    override suspend fun removeLocalMirror(localId: String): OkResponse = error("unused")

    override suspend fun fileSongArtifact(
        id: String,
        playlistId: String,
        kind: String,
    ): String = error("unused")

    override suspend fun songDownloadStatus(id: String): SongDownloadStatusResponse =
        error("unused")

    override suspend fun headSongArtifact(id: String, playlistId: String, kind: String): String? =
        error("unused")

    override suspend fun matchState(trackId: String): MatchStateResponse = error("unused")
    override suspend fun retryMatch(body: RetryMatchBody): RetryMatchResponse = error("unused")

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
    var clearCalls = 0
    var clearError: Throwable? = null
    override fun observeAlive(): Flow<List<SyncedPlaylistEntity>> = aliveFlow
    override fun observeById(id: String): Flow<SyncedPlaylistEntity?> =
        aliveFlow.map { rows -> rows.firstOrNull { it.playlistId == id } }
    override suspend fun upsert(entity: SyncedPlaylistEntity) {
        aliveFlow.value = aliveFlow.value.filterNot { it.playlistId == entity.playlistId } + entity
    }
    override suspend fun byId(id: String): SyncedPlaylistEntity? = error("unused")
    override suspend fun alive(): List<SyncedPlaylistEntity> = error("unused")
    override suspend fun dirty(): List<SyncedPlaylistEntity> =
        aliveFlow.value.filter { it.localDirty }
    override suspend fun setLocalDirty(id: String, dirty: Boolean) {
        aliveFlow.value = aliveFlow.value.map {
            if (it.playlistId == id) it.copy(localDirty = dirty) else it
        }
    }
    override suspend fun clearPristine() {
        aliveFlow.value = aliveFlow.value.filter { it.localDirty }
    }
    override suspend fun deleteById(id: String) {
        aliveFlow.value = aliveFlow.value.filterNot { it.playlistId == id }
    }
    override suspend fun clear() {
        clearCalls++
        clearError?.let { throw it }
        aliveFlow.value = emptyList()
    }
}

class FakeSyncedKvDao(
    val kvFlow: MutableStateFlow<Map<String, SyncedKvEntity>> = MutableStateFlow(emptyMap()),
) : SyncedKvDao {
    var clearCalls = 0
    var clearError: Throwable? = null
    override fun observe(key: String): Flow<SyncedKvEntity?> = kvFlow.map { it[key] }
    override suspend fun upsert(entity: SyncedKvEntity) {
        kvFlow.value = kvFlow.value + (entity.key to entity)
    }
    override suspend fun get(key: String): SyncedKvEntity? = kvFlow.value[key]
    override suspend fun setLocalDirty(key: String, dirty: Boolean) {
        kvFlow.value[key]?.let { kvFlow.value = kvFlow.value + (key to it.copy(localDirty = dirty)) }
    }
    override suspend fun dirty(): List<SyncedKvEntity> =
        kvFlow.value.values.filter { it.localDirty }
    override suspend fun clearPristine() {
        kvFlow.value = kvFlow.value.filterValues { it.localDirty }
    }
    override suspend fun clear() {
        clearCalls++
        clearError?.let { throw it }
        kvFlow.value = emptyMap()
    }
}

/** 换服迁移测试面：playlist_tombstone 内存 fake——clear 计数 + 可编程失败 */
class FakePlaylistTombstoneDao : PlaylistTombstoneDao {
    val rows = LinkedHashMap<String, PlaylistTombstoneEntity>()
    var clearCalls = 0
    var clearError: Throwable? = null

    override suspend fun upsert(entity: PlaylistTombstoneEntity) {
        rows[entity.playlistId] = entity
    }

    override suspend fun byId(id: String): PlaylistTombstoneEntity? = rows[id]

    override suspend fun unpushed(): List<PlaylistTombstoneEntity> =
        rows.values.filter { !it.pushed }

    override suspend fun markPushed(id: String) {
        rows[id]?.let { rows[id] = it.copy(pushed = true) }
    }

    override suspend fun deleteById(id: String) {
        rows.remove(id)
    }

    override suspend fun count(): Int = rows.size

    override suspend fun deleteOldest(excess: Int) = error("unused")

    override suspend fun clear() {
        clearCalls++
        clearError?.let { throw it }
        rows.clear()
    }
}

/** 换服迁移测试面：sync_meta 内存 fake（getSince/setSince 走接口默认实现） */
class FakeSyncMetaDao : SyncMetaDao {
    val map = LinkedHashMap<String, String>()
    var clearCalls = 0
    var clearError: Throwable? = null

    override suspend fun get(key: String): String? = map[key]

    override suspend fun put(entity: SyncMetaEntity) {
        map[entity.key] = entity.value
    }

    override suspend fun delete(key: String) {
        map.remove(key)
    }

    override suspend fun clear() {
        clearCalls++
        clearError?.let { throw it }
        map.clear()
    }
}

/**
 * 换服迁移/下载管理测试面：内存 DownloadDao——
 * `purgeForServerSwitch` 触达的读写（all/byState/deleteById/
 * clearCompletedPlaylistIds/observeAll/recoverStaleRunning）按语义实现；
 * worker CAS 族 error 防误用（测试不把 pump 放到 RUNNING）。
 */
class FakeDownloadDao : DownloadDao {
    val rows = LinkedHashMap<String, DownloadEntity>()
    private val flow = MutableStateFlow<List<DownloadEntity>>(emptyList())

    private fun emit() {
        flow.value = rows.values.sortedByDescending { it.updatedAt }
    }

    override suspend fun upsert(entity: DownloadEntity) {
        rows[entity.trackId] = entity
        emit()
    }

    override suspend fun byTrackId(trackId: String): DownloadEntity? = rows[trackId]

    override suspend fun completed(trackId: String): DownloadEntity? =
        rows[trackId]?.takeIf { it.state == DownloadState.COMPLETED }

    override suspend fun byState(states: List<DownloadState>): List<DownloadEntity> =
        rows.values.filter { it.state in states }.sortedBy { it.updatedAt }

    override fun observeAll(): Flow<List<DownloadEntity>> = flow

    override suspend fun all(): List<DownloadEntity> =
        rows.values.sortedByDescending { it.updatedAt }

    override suspend fun recoverStaleRunning(updatedAt: Long) {
        rows.values.filter { it.state == DownloadState.RUNNING }.forEach {
            rows[it.trackId] = it.copy(state = DownloadState.QUEUED, updatedAt = updatedAt)
        }
        emit()
    }

    override suspend fun markRunningIfQueued(trackId: String, now: Long): Int = error("unused")

    override suspend fun updateProgressIfRunning(
        trackId: String,
        progress: Float,
        bytes: Long,
        totalBytes: Long?,
    ): Int = error("unused")

    override suspend fun completeIfRunning(
        trackId: String,
        filePath: String,
        coverPath: String?,
        lyricsPath: String?,
        bytes: Long,
        totalBytes: Long?,
        now: Long,
    ): Int = error("unused")

    override suspend fun failIfActive(
        trackId: String,
        state: DownloadState,
        err: String?,
        now: Long,
    ): Int = error("unused")

    override suspend fun pauseIfActive(trackId: String, now: Long): Int = error("unused")

    /** D5/D6/S19 条件写——按 WHERE 语义逐字实现（与 DownloadStateMachineTest 内 fake 同口径） */
    override suspend fun clearNetworkErrorIfPaused(trackId: String): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.PAUSED || row.error != "NETWORK") return 0
        rows[trackId] = row.copy(error = null)
        emit()
        return 1
    }

    override suspend fun noteErrorIfCompleted(trackId: String, error: String): Int {
        val row = rows[trackId] ?: return 0
        if (row.state != DownloadState.COMPLETED) return 0
        rows[trackId] = row.copy(error = error)
        emit()
        return 1
    }

    override suspend fun backfillPlaylistIdIfActive(trackId: String, playlistId: String): Int {
        val row = rows[trackId] ?: return 0
        if (row.playlistId != null ||
            (row.state != DownloadState.QUEUED && row.state != DownloadState.RUNNING)
        ) {
            return 0
        }
        rows[trackId] = row.copy(playlistId = playlistId)
        emit()
        return 1
    }

    override suspend fun deleteById(trackId: String) {
        rows.remove(trackId)
        emit()
    }

    override suspend fun clear() {
        rows.clear()
        emit()
    }

    override suspend fun clearCompletedPlaylistIds(): Int {
        var n = 0
        rows.values
            .filter { it.state == DownloadState.COMPLETED && it.playlistId != null }
            .forEach {
                rows[it.trackId] = it.copy(playlistId = null)
                n++
            }
        emit()
        return n
    }
}
