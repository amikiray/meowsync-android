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
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.QueryMap

/**
 * §6.5 Retrofit 接口。base URL 动态化：全部路径挂在占位 host `meowsync.invalid`
 * 上，由 BaseUrlInterceptor 重写到当前 serverUrl（含 base-path 前缀）。
 * /ping 不走本接口——根级无前缀，见 PingRepository 裸 OkHttp 调用（§4.3）。
 */
interface MeowSyncApi {
    // ── 鉴权 ──
    @GET("/auth/status") suspend fun authStatus(): AuthStatusResponse
    @GET("/auth/me") suspend fun authMe(): AuthMeResponse
    @POST("/auth/setup") suspend fun authSetup(@Body body: CredentialsBody): AuthUserResponse
    @POST("/auth/login") suspend fun authLogin(@Body body: CredentialsBody): AuthUserResponse
    @POST("/auth/logout") suspend fun authLogout(): OkResponse

    // ── 动态网易代理：apiName 只允许 §4.4 白名单（MusicRepository 层校验）──
    @GET("/{apiName}")
    suspend fun neteaseApi(
        @Path("apiName", encoded = true) apiName: String,
        @QueryMap params: Map<String, String>,
    ): JsonObject

    // ── 外部歌词（404 由包装层归一 null）──
    @GET("/lyric/external")
    suspend fun externalLyric(
        @Query("id") id: String,
        @Query("title") title: String,
        @Query("artist") artist: String,
        @Query("duration") durationSec: Long,
    ): ExternalLyricResponse

    // ── AI 歌词翻译（§10.3 后处理；id = 网易云数字 / qq_<mid> / ytm|lrclib|kugou_<x>）──
    @GET("/ai/status") suspend fun aiStatus(): AiStatusResponse
    @POST("/ai/lyric-translate") suspend fun aiLyricTranslate(
        @Body body: AiLyricTranslateBody,
    ): AiLyricTranslateResponse

    // ── archives ──
    @GET("/playlists") suspend fun serverPlaylists(): ServerPlaylistsResponse
    @GET("/playlists/{id}") suspend fun serverPlaylistDetail(@Path("id") id: Long): ServerPlaylistResponse
    @POST("/playlists/import") suspend fun importPlaylist(@Body body: ImportPlaylistBody): ServerPlaylistResponse
    @POST("/playlists/{id}/refresh") suspend fun refreshPlaylist(@Path("id") id: Long): ServerPlaylistResponse
    @DELETE("/playlists/{id}") suspend fun deletePlaylist(@Path("id") id: Long): OkResponse

    // ── 下载镜像（web 删本地歌单时清服务端镜像副本同口径；@Path 默认转义即 encodeURIComponent）──
    @DELETE("/downloads/local/mirror/{localId}")
    suspend fun removeLocalMirror(@Path("localId") localId: String): OkResponse

    // ── file_ 上传曲歌词工件（kind=lyrics 原文；U3 词仓声明面——下载侧裸 OkHttp 同款 URL）──
    @GET("/downloads/songs/{id}/file")
    suspend fun fileSongArtifact(
        @Path("id") id: String,
        @Query("playlistId") playlistId: String,
        @Query("kind") kind: String,
    ): okhttp3.ResponseBody

    // ── UGC 曲词源绑定（web usePlayer hydrateMatchBinding/rematchUnbound 契约）──
    // 读口幂等；写口最坏 ~55s（超时矩阵覆写 60s），Android 无否决簿不捎 excludeIds
    @GET("/match/state") suspend fun matchState(@Query("trackId") trackId: String): MatchStateResponse
    @POST("/match/retry") suspend fun retryMatch(@Body body: RetryMatchBody): RetryMatchResponse

    // ── 歌词偏移校准 ──
    @GET("/song-meta/{id}") suspend fun songMeta(@Path("id") songId: String): SongMetaResponse
    @PUT("/song-meta/{id}") suspend fun putSongMeta(@Path("id") songId: String, @Body body: SongMetaBody): SongMetaResponse

    // ── 同步 ──
    @GET("/sync/pull") suspend fun syncPull(@Query("since") since: Long): SyncPullResponse
    @POST("/sync/push") suspend fun syncPush(@Body body: SyncPushRequest): SyncPushResponse

    // ── 凭据感知 ──
    @GET("/qq/status") suspend fun qqStatus(): QqStatusResponse
}
