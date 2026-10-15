package app.meowsync.core.network

import app.meowsync.core.model.AiLyricTranslateBody
import app.meowsync.core.model.AiLyricTranslateResponse
import app.meowsync.core.model.AiStatusResponse
import app.meowsync.core.model.AuthMeResponse
import app.meowsync.core.model.AuthStatusResponse
import app.meowsync.core.model.AuthUserResponse
import app.meowsync.core.model.CredentialsBody
import app.meowsync.core.model.ExternalLyricResponse
import app.meowsync.core.model.ImportPlaylistBody
import app.meowsync.core.model.LyricCandidatesResponse
import app.meowsync.core.model.LyricManualHitResponse
import app.meowsync.core.model.LyricManualPickBody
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
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl

/** 内存 CookieStore——替代 SharedPreferences（CookieJar.loadForRequest 同步接口所限） */
class InMemoryCookieStore : CookieStore {
    var raw: String? = null
    override fun load(): String? = raw
    override fun save(serialized: String?) { raw = serialized }
}

/** 内存 ServerUrlStore——拦截器同 host 校验测试用 */
class FakeServerUrlStore(var url: HttpUrl? = null) : ServerUrlStore {
    override fun currentHttpUrl(): HttpUrl? = url
}

/** MeowSyncApi 桩：authLogout 可编程（logout 异常语义测试），其余端点调用即错 */
class StubMeowSyncApi : MeowSyncApi {
    var logoutResponder: suspend () -> OkResponse = { OkResponse(200) }
    val logoutCalls = mutableListOf<Unit>()

    override suspend fun authLogout(): OkResponse {
        logoutCalls += Unit
        return logoutResponder()
    }

    override suspend fun authStatus(): AuthStatusResponse = error("unused")
    override suspend fun authMe(): AuthMeResponse = error("unused")
    override suspend fun authSetup(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogin(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun neteaseApi(apiName: String, params: Map<String, String>): JsonObject =
        error("unused")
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
    override suspend fun matchState(trackId: String): MatchStateResponse = error("unused")
    override suspend fun retryMatch(body: RetryMatchBody): RetryMatchResponse = error("unused")
    override suspend fun songMeta(songId: String): SongMetaResponse = error("unused")
    override suspend fun putSongMeta(songId: String, body: SongMetaBody): SongMetaResponse =
        error("unused")
    override suspend fun syncPull(since: Long): SyncPullResponse = error("unused")
    override suspend fun syncPush(body: SyncPushRequest): SyncPushResponse = error("unused")
    override suspend fun qqStatus(): QqStatusResponse = error("unused")
}
