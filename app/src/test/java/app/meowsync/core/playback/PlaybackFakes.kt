package app.meowsync.core.playback

import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.DownloadEntity
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.data.QueueSnapshotDao
import app.meowsync.core.data.QueueSnapshotEntity
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.AiLyricTranslateBody
import app.meowsync.core.model.AiLyricTranslateResponse
import app.meowsync.core.model.AiStatusResponse
import app.meowsync.core.model.AuthMeResponse
import app.meowsync.core.model.AuthStatusResponse
import app.meowsync.core.model.AuthUserResponse
import app.meowsync.core.model.CredentialsBody
import app.meowsync.core.model.ExternalLyricResponse
import app.meowsync.core.model.ImportPlaylistBody
import app.meowsync.core.model.MatchStateResponse
import app.meowsync.core.model.OkResponse
import app.meowsync.core.model.QqStatusResponse
import app.meowsync.core.model.RetryMatchBody
import app.meowsync.core.model.RetryMatchResponse
import app.meowsync.core.model.ServerPlaylistResponse
import app.meowsync.core.model.ServerPlaylistsResponse
import app.meowsync.core.model.SongMetaBody
import app.meowsync.core.model.SongMetaResponse
import app.meowsync.core.model.SyncPullResponse
import app.meowsync.core.model.SyncPushRequest
import app.meowsync.core.model.SyncPushResponse
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.ServerUrlStore
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.ResponseBody

/** `QueuePlayer` fake——记录调用序列 + 镜像 items/currentIndex 供断言 */
class FakeQueuePlayer : QueuePlayer {
    val ops = mutableListOf<String>()
    var items: List<QueueItem> = emptyList()

    /** 调用线程记录（`<op>@<线程名>`）——QueuePlayer 应用-looper 违归回归断言用 */
    val opThreads = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /**
     * 与 [opThreads] 等长对齐的调用线程引用——线程名不可用于归属断言：协程调试
     * 探针（`kotlinx-coroutines-debug`，全量跑时由 runTest 链路装入）会把执行中
     * 线程名改写成 `fake-main @coroutine#N`，归属只能比 `Thread` 引用同一性。
     */
    val opThreadRefs = java.util.concurrent.ConcurrentLinkedQueue<Thread>()
    private val opLatches =
        java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CountDownLatch>()

    /** 断言辅助：等指定前缀的 player 调用出现（跨线程事件通道，await 须带超时防挂死） */
    fun expect(opPrefix: String): java.util.concurrent.CountDownLatch =
        java.util.concurrent.CountDownLatch(1).also { opLatches[opPrefix] = it }

    private fun rec(op: String) {
        val thread = Thread.currentThread()
        opThreads += "$op@${thread.name}"
        opThreadRefs += thread
        opLatches.forEach { (prefix, latch) -> if (op.startsWith(prefix)) latch.countDown() }
    }

    override var listener: QueuePlayerListener? = null
    override var currentIndex: Int = -1
    override var positionMs: Long = 0
    override var durationMs: Long = 180_000
    override var bufferedPositionMs: Long = 0
    override var playbackState: Int = QueuePlayer.STATE_IDLE
    override var isPlaying: Boolean = false
    override var playWhenReady: Boolean = false
    private var _speed: Float = 1f
    override val speed: Float get() = _speed
    override var repeatMode: Int = QueuePlayer.REPEAT_OFF

    override fun setQueue(items: List<QueueItem>, startIndex: Int, startPositionMs: Long) {
        ops += "setQueue(${items.size},$startIndex,$startPositionMs)"
        rec("setQueue")
        this.items = items
        val old = currentIndex
        currentIndex = if (items.isEmpty()) -1 else startIndex.coerceIn(0, items.size - 1)
        positionMs = startPositionMs
        if (currentIndex != old && currentIndex >= 0) listener?.onItemTransition(currentIndex)
        listener?.onStateChanged()
    }

    override fun insertItems(index: Int, items: List<QueueItem>) {
        ops += "insertItems($index,${items.size})"
        rec("insertItems")
        this.items = this.items.toMutableList().apply { addAll(index, items) }
        if (currentIndex < 0 && this.items.isNotEmpty()) {
            currentIndex = 0
            listener?.onItemTransition(0)
        }
    }

    override fun removeItems(fromIndex: Int, count: Int) {
        ops += "removeItems($fromIndex,$count)"
        rec("removeItems")
        val old = currentIndex
        val removedCurrent = currentIndex in fromIndex until (fromIndex + count)
        items = items.toMutableList().apply {
            repeat(count) { if (fromIndex < size) removeAt(fromIndex) }
        }
        currentIndex = when {
            items.isEmpty() -> -1
            removedCurrent -> old.coerceAtMost(items.size - 1)
            fromIndex + count <= old -> old - count
            else -> old
        }
        if (removedCurrent || currentIndex != old) listener?.onItemTransition(currentIndex)
    }

    override fun moveItem(fromIndex: Int, toIndex: Int) {
        ops += "moveItem($fromIndex,$toIndex)"
        rec("moveItem")
        items = items.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
    }

    override fun seekToIndex(index: Int, positionMs: Long) {
        ops += "seekToIndex($index,$positionMs)"
        rec("seekToIndex")
        val old = currentIndex
        currentIndex = index
        this.positionMs = positionMs
        if (index != old) listener?.onItemTransition(index)
    }

    override fun seekToPosition(positionMs: Long) {
        ops += "seekToPosition($positionMs)"
        rec("seekToPosition")
        this.positionMs = positionMs
    }

    override fun seekCurrentToEnd() {
        ops += "seekToEnd"
        rec("seekToEnd")
        positionMs = durationMs
    }

    override fun clear() {
        ops += "clear"
        rec("clear")
        items = emptyList()
        currentIndex = -1
    }

    override fun setSpeed(speed: Float) {
        ops += "setSpeed($speed)"
        rec("setSpeed")
        _speed = speed
    }

    override fun play() {
        ops += "play"
        rec("play")
        playWhenReady = true
        isPlaying = true
    }

    override fun pause() {
        ops += "pause"
        rec("pause")
        playWhenReady = false
        isPlaying = false
    }

    override fun stop() {
        ops += "stop"
        rec("stop")
        playWhenReady = false
        isPlaying = false
        playbackState = QueuePlayer.STATE_IDLE
    }
}

/** `QueueSnapshotDao` fake——`save()` 走接口默认实现（经 `upsert` 收口） */
class FakeQueueSnapshotDao : QueueSnapshotDao {
    var stored: QueueSnapshotEntity? = null
    var saveCount = 0

    override suspend fun upsert(entity: QueueSnapshotEntity) {
        stored = entity
        saveCount++
    }

    override suspend fun get(): QueueSnapshotEntity? = stored
    override suspend fun clear() {
        stored = null
    }
}

/** `LocalFileLocator` fake——audio/lyrics 工件表驱动 */
class FakeLocalFileLocator : LocalFileLocator {
    val audioFiles = mutableMapOf<String, File>()
    val lyricFiles = mutableMapOf<String, File>()

    override suspend fun audioFile(trackId: String): File? = audioFiles[trackId]
    override suspend fun coverFile(trackId: String): File? = null
    override suspend fun lyricsFile(trackId: String): File? = lyricFiles[trackId]
    override suspend fun entry(trackId: String): DownloadEntity? = null
    override fun observeDownloads(): Flow<List<DownloadEntity>> = flowOf(emptyList())
    override suspend fun markComplete(trackId: String) {}
}

class FakeServerUrlStore(var url: HttpUrl? = null) : ServerUrlStore {
    override fun currentHttpUrl(): HttpUrl? = url
}

/** `ConnectivityObserver` fake——`isOnlineNow` 为唯一被测面 */
class FakeConnectivityObserver(var online: Boolean = true) : ConnectivityObserver {
    override val isOnline: Flow<Boolean> get() = MutableStateFlow(online)
    override fun isOnlineNow(): Boolean = online
    override fun isUnmeteredNow(): Boolean = true
}

/** 内存 `DataStore<Preferences>`——真 `SettingsRepository` 的读口载体 */
class FakePrefsDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        val next = transform(state.value)
        state.value = next
        return next
    }
}

/** 真 `SettingsRepository` + 内存载体（`MapSharedPreferences` 兜 SP 双写路径） */
fun testSettingsRepository(initial: Preferences = emptyPreferences()): SettingsRepository =
    SettingsRepository(FakePrefsDataStore(initial), MapSharedPreferences())

/**
 * `MeowSyncApi` fake——`neteaseApi`/`externalLyric`/`fileSongArtifact`/`songMeta`/
 * `matchState`/`retryMatch`/`qqStatus` 可编程；其余方法 error("unused") 防误用。
 */
class FakeMeowSyncApi : MeowSyncApi {
    val calls = mutableListOf<String>()

    var neteaseHandler: (String, Map<String, String>) -> JsonObject = { name, _ ->
        error("unexpected neteaseApi call: $name")
    }
    var externalLyricHandler: (String, String, String, Long) -> ExternalLyricResponse =
        { _, _, _, _ -> error("unexpected externalLyric call") }
    var fileArtifactHandler: (String, String, String) -> ResponseBody =
        { id, _, _ -> error("unexpected fileSongArtifact call: $id") }
    var songMetaHandler: (String) -> SongMetaResponse = { SongMetaResponse(200, it, 0) }
    var putSongMetaHandler: (String, SongMetaBody) -> SongMetaResponse =
        { id, body -> SongMetaResponse(200, id, body.offsetMs) }
    var qqStatusHandler: () -> QqStatusResponse = { QqStatusResponse(200, false) }
    var aiStatusHandler: () -> AiStatusResponse = { AiStatusResponse(200, enabled = false) }
    var aiLyricTranslateHandler: (AiLyricTranslateBody) -> AiLyricTranslateResponse =
        { error("unexpected aiLyricTranslate call") }
    // suspend 类型以便测例模拟在途请求挂起（CE 取消释槽路径）；非挂起 lambda 照旧可赋
    var matchStateHandler: suspend (String) -> MatchStateResponse = { MatchStateResponse(200) }
    var retryMatchHandler: suspend (RetryMatchBody) -> RetryMatchResponse =
        { error("unexpected retryMatch call") }

    override suspend fun neteaseApi(apiName: String, params: Map<String, String>): JsonObject {
        calls += "neteaseApi($apiName, $params)"
        return neteaseHandler(apiName, params)
    }

    override suspend fun externalLyric(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): ExternalLyricResponse {
        calls += "externalLyric($id)"
        return externalLyricHandler(id, title, artist, durationSec)
    }

    override suspend fun fileSongArtifact(
        id: String,
        playlistId: String,
        kind: String,
    ): ResponseBody {
        calls += "fileSongArtifact($id)"
        return fileArtifactHandler(id, playlistId, kind)
    }

    override suspend fun matchState(trackId: String): MatchStateResponse {
        calls += "matchState($trackId)"
        return matchStateHandler(trackId)
    }

    override suspend fun retryMatch(body: RetryMatchBody): RetryMatchResponse {
        calls += "retryMatch(${body.trackId})"
        return retryMatchHandler(body)
    }

    override suspend fun songMeta(songId: String): SongMetaResponse = songMetaHandler(songId)

    override suspend fun putSongMeta(songId: String, body: SongMetaBody): SongMetaResponse =
        putSongMetaHandler(songId, body)

    override suspend fun qqStatus(): QqStatusResponse = qqStatusHandler()

    override suspend fun aiStatus(): AiStatusResponse {
        calls += "aiStatus()"
        return aiStatusHandler()
    }

    override suspend fun aiLyricTranslate(body: AiLyricTranslateBody): AiLyricTranslateResponse {
        calls += "aiLyricTranslate(${body.id})"
        return aiLyricTranslateHandler(body)
    }

    override suspend fun authStatus(): AuthStatusResponse = error("unused")
    override suspend fun authMe(): AuthMeResponse = error("unused")
    override suspend fun authSetup(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogin(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogout(): OkResponse = error("unused")
    override suspend fun serverPlaylists(): ServerPlaylistsResponse = error("unused")
    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse =
        error("unused")
    override suspend fun refreshPlaylist(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun deletePlaylist(id: Long): OkResponse = error("unused")
    override suspend fun removeLocalMirror(localId: String): OkResponse = error("unused")
    override suspend fun syncPull(since: Long): SyncPullResponse = error("unused")
    override suspend fun syncPush(body: SyncPushRequest): SyncPushResponse = error("unused")
}

/** 极简 Map 版 SharedPreferences——SettingsRepository 双写路径使用 */
class MapSharedPreferences : SharedPreferences {
    val map = HashMap<String, Any?>()

    override fun getString(key: String, defValue: String?): String? =
        map[key] as? String ?: defValue

    override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        map[key] as? Boolean ?: defValue

    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String>) ?: defValues

    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun getAll(): MutableMap<String, *> = HashMap(map)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(
        l: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        l: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
    }

    inner class Editor : SharedPreferences.Editor {
        private val ops = mutableListOf<() -> Unit>()
        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun putStringSet(
            key: String,
            values: MutableSet<String>?,
        ): SharedPreferences.Editor = apply { ops += { map[key] = values } }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun remove(key: String): SharedPreferences.Editor =
            apply { ops += { map.remove(key) } }

        override fun clear(): SharedPreferences.Editor = apply { ops += { map.clear() } }
        override fun commit(): Boolean {
            ops.forEach { it() }
            ops.clear()
            return true
        }

        override fun apply() {
            ops.forEach { it() }
            ops.clear()
        }
    }
}
