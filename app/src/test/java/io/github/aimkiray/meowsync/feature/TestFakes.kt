package io.github.aimkiray.meowsync.feature

import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateBody
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateResponse
import io.github.aimkiray.meowsync.core.model.AiStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthMeResponse
import io.github.aimkiray.meowsync.core.model.AuthStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthUser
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
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject

/** HashMap 版 SharedPreferences（CookieJar/ServerUrlStore/DownloadTokenStore 同步口测试用） */
class MapSharedPreferences : SharedPreferences {
    private val data = HashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    override fun getAll(): MutableMap<String, *> = HashMap(data) as MutableMap<String, *>

    override fun getString(key: String?, defValue: String?): String? =
        data[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (data[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        data[key] as? Boolean ?: defValue

    override fun contains(key: String?): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = Ed()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private inner class Ed : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor =
            apply { pending[key!!] = value }

        override fun putStringSet(
            key: String?,
            values: MutableSet<String>?,
        ): SharedPreferences.Editor = apply { pending[key!!] = values }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor =
            apply { pending[key!!] = value }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor =
            apply { pending[key!!] = value }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor =
            apply { pending[key!!] = value }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor =
            apply { pending[key!!] = value }

        override fun remove(key: String?): SharedPreferences.Editor =
            apply { pending[key!!] = REMOVED }

        override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

        override fun commit(): Boolean {
            applyPending()
            return true
        }

        override fun apply() = applyPending()

        private fun applyPending() {
            if (clearAll) data.clear()
            pending.forEach { (k, v) ->
                if (v === REMOVED) data.remove(k) else data[k] = v
            }
        }
    }

    private companion object { val REMOVED = Any() }
}

/** 内存版 DataStore<Preferences>（SettingsRepository 依赖） */
class MapDataStore(
    initial: Preferences = emptyPreferences(),
) : DataStore<Preferences> {
    private val flow = MutableStateFlow(initial)
    override val data: Flow<Preferences> = flow

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        val updated = transform(flow.value)
        flow.value = updated
        return updated
    }
}

/** 内存版 CookieStore——记录写序列供断言 */
class FakeCookieStore : CookieStore {
    var stored: String? = null
    val saves = mutableListOf<String?>()

    override fun load(): String? = stored
    override fun save(serialized: String?) {
        stored = serialized
        saves += serialized
    }
}

/** 内存版 SettingsRepository 装配 */
fun fakeSettingsRepository(
    ioDispatcher: CoroutineDispatcher = platformIoDispatcher,
): SettingsRepository =
    SettingsRepository(MapDataStore(), KeyValueStore(MapSharedPreferences()), ioDispatcher)

/** 可编程 auth 响应的 MeowSyncApi fake（非鉴权端点未实现，调用即错） */
class FakeMeowSyncApi : MeowSyncApi {
    var statusProvider: () -> AuthStatusResponse = { AuthStatusResponse(200) }
    var meProvider: () -> AuthMeResponse = { AuthMeResponse(200, AuthUser("u", "admin")) }
    var loginResponder: suspend (CredentialsBody) -> AuthUserResponse = {
        AuthUserResponse(200, AuthUser(it.username))
    }
    var setupResponder: suspend (CredentialsBody) -> AuthUserResponse = {
        AuthUserResponse(200, AuthUser(it.username))
    }
    val loginBodies = mutableListOf<CredentialsBody>()
    val setupBodies = mutableListOf<CredentialsBody>()
    var logoutCalls = 0

    override suspend fun authStatus(): AuthStatusResponse = statusProvider()
    override suspend fun authMe(): AuthMeResponse = meProvider()
    override suspend fun authLogin(body: CredentialsBody): AuthUserResponse {
        loginBodies += body
        return loginResponder(body)
    }

    override suspend fun authSetup(body: CredentialsBody): AuthUserResponse {
        setupBodies += body
        return setupResponder(body)
    }

    override suspend fun authLogout(): OkResponse {
        logoutCalls++
        return OkResponse(200)
    }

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

    // 手选媒体源四口（§2.2 接口扩展补位）：suspend 类型以便测例模拟在途请求
    // 挂起（CE 取消释槽路径）；默认 error 防未编程调用静默通过
    var unlockCandidatesHandler: suspend (String, String?) -> UnlockCandidatesResponse =
        { _, _ -> error("unexpected unlockCandidates call") }
    var manualUnlockHandler: suspend (String) -> UnlockManualHitResponse =
        { error("unexpected manualUnlock call") }
    var bindManualUnlockHandler: suspend (UnlockManualPickBody) -> UnlockManualHitResponse =
        { error("unexpected bindManualUnlock call") }
    var unbindManualUnlockHandler: suspend (String) -> OkResponse =
        { error("unexpected unbindManualUnlock call") }

    override suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse =
        unlockCandidatesHandler(id, keyword)
    override suspend fun manualUnlock(id: String): UnlockManualHitResponse =
        manualUnlockHandler(id)
    override suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse =
        bindManualUnlockHandler(body)
    override suspend fun unbindManualUnlock(id: String): OkResponse =
        unbindManualUnlockHandler(id)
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

    override suspend fun syncPull(since: Long): SyncPullResponse = error("unused")
    override suspend fun syncPush(body: SyncPushRequest): SyncPushResponse = error("unused")
    override suspend fun qqStatus(): QqStatusResponse = error("unused")
}

/**
 * runTest 里等待「真实异步」（Dispatchers.IO / MockWebServer 回包）产生的 Flow 值：
 * 切到 Default 调度器脱离测试虚拟时钟，withTimeout 走真实时间。
 */
internal suspend fun <T> awaitReal(flow: Flow<T>, timeoutMs: Long = 5_000): T =
    withContext(Dispatchers.Default) {
        withTimeout(timeoutMs) { flow.first() }
    }

/** 同上：轮询等待真实异步把条件置真（真实时钟） */
internal suspend fun awaitRealCondition(timeoutMs: Long = 5_000, cond: () -> Boolean) =
    withContext(Dispatchers.Default) {
        withTimeout(timeoutMs) { while (!cond()) kotlinx.coroutines.delay(20) }
    }
