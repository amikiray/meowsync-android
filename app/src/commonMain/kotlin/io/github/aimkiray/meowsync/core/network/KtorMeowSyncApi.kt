package io.github.aimkiray.meowsync.core.network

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
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/**
 * [MeowSyncApi] 的 Ktor client 实现（31 端点，与原 Retrofit 接口一一对应）。
 * 请求一律发往占位 host `meowsync.invalid`——与 Retrofit 时代 `baseUrl` 约定
 * 一致，由 [meowSyncHttpClient] 装配的传输插件重写到当前 serverUrl。
 * 路径变量字面拼接（原接口 `@Path` 参数）：`neteaseApi` 原注解为
 * `encoded = true`（"qq/lyric" 这类复合 apiName 依赖字面展开），其余路径
 * 参数实际取值均为字母数字/下划线，字面拼接与原 encoded 输出等价；
 * `removeLocalMirror` 的 localId 无字符集保证，走 URLBuilder 段编码（@Path
 * 默认转义等价）。
 * `fileSongArtifact` 为 raw 响应体文本口（原 `okhttp3.ResponseBody.string()`
 * 对位 `bodyAsText()`）——`/downloads/songs/` 命中 RequestPolicies 媒体路径
 * `_t` 豁免，与原链同口径。
 */
class KtorMeowSyncApi(private val client: HttpClient) : MeowSyncApi {

    private fun placeholder(path: String) = "http://$PLACEHOLDER_HOST$path"

    private fun HttpRequestBuilder.jsonBody(body: Any) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    // ── 鉴权 ──
    override suspend fun authStatus(): AuthStatusResponse =
        client.get(placeholder("/auth/status")).body()

    override suspend fun authMe(): AuthMeResponse =
        client.get(placeholder("/auth/me")).body()

    override suspend fun authSetup(body: CredentialsBody): AuthUserResponse =
        client.post(placeholder("/auth/setup")) { jsonBody(body) }.body()

    override suspend fun authLogin(body: CredentialsBody): AuthUserResponse =
        client.post(placeholder("/auth/login")) { jsonBody(body) }.body()

    override suspend fun authLogout(): OkResponse =
        client.post(placeholder("/auth/logout")).body()

    // ── 动态网易代理 ──
    // exemptUiRequestTimeout 经请求属性标记回传传输层（EXEMPT_UI_REQUEST_TIMEOUT），
    // 由 MeowSyncTransport onRequest 跳过 §6.4b requestTimeout 档判定——属性是
    // builder 内胆、不上 wire（与 parameter 注入的请求参数无涉）
    override suspend fun neteaseApi(
        apiName: String,
        params: Map<String, String>,
        exemptUiRequestTimeout: Boolean,
    ): JsonObject = client.get(placeholder("/$apiName")) {
        params.forEach { (k, v) -> parameter(k, v) }
        if (exemptUiRequestTimeout) attributes.put(EXEMPT_UI_REQUEST_TIMEOUT, true)
    }.body()

    // ── 外部歌词 ──
    override suspend fun externalLyric(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): ExternalLyricResponse = client.get(placeholder("/lyric/external")) {
        parameter("id", id)
        parameter("title", title)
        parameter("artist", artist)
        parameter("duration", durationSec)
    }.body()

    // ── 手选词源绑定 ──
    override suspend fun lyricCandidates(
        id: String,
        title: String,
        artist: String,
        durationSec: Long?,
    ): LyricCandidatesResponse = client.get(placeholder("/lyric/candidates")) {
        parameter("id", id)
        parameter("title", title)
        parameter("artist", artist)
        // duration 缺省不捎——web axios `params:{duration:undefined}` 丢键同口径；
        // 服务端对非法/缺省归一 null（「不声明时长」是合法检索面）
        durationSec?.let { parameter("duration", it) }
    }.body()

    override suspend fun manualLyric(id: String): LyricManualHitResponse =
        client.get(placeholder("/lyric/manual")) { parameter("id", id) }.body()

    override suspend fun bindManualLyric(body: LyricManualPickBody): LyricManualHitResponse =
        client.post(placeholder("/lyric/manual")) { jsonBody(body) }.body()

    override suspend fun unbindManualLyric(id: String): OkResponse =
        client.delete(placeholder("/lyric/manual")) { parameter("id", id) }.body()

    // ── 手选媒体源绑定 ──
    override suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse =
        client.get(placeholder("/unlock/candidates")) {
            parameter("id", id)
            // keyword 恒显式传（非空时）——服务端在场即跳过 song_detail 兜底派生零多跳
            keyword?.takeIf { it.isNotBlank() }?.let { parameter("keyword", it) }
        }.body()

    override suspend fun manualUnlock(id: String): UnlockManualHitResponse =
        client.get(placeholder("/unlock/manual")) { parameter("id", id) }.body()

    override suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse =
        client.post(placeholder("/unlock/manual")) { jsonBody(body) }.body()

    override suspend fun unbindManualUnlock(id: String): OkResponse =
        client.delete(placeholder("/unlock/manual")) { parameter("id", id) }.body()

    // web resolveUnlockMedia timeout 35s——必须盖过端级 30s 预算（resolveBiliLink
    // 跳解+view 级联）让服务端 kind 分诊体优先到达，客户端不先掐断。本路径
    // 在 RequestPolicies 两矩阵均不命中（socket 档 else→null 无覆写、非 UI
    // 直等无 requestTimeout 硬顶），故在请求侧自挂 35s socket 档（矩阵
    // timeout{} 覆写跳过本路径，builder 值不被整组替换）；读口照耗服务端
    // unlock-resolve 限流桶（12/min——VM 侧 busy 闸覆盖不另设防抖）
    override suspend fun unlockResolveMedia(input: String): UnlockResolveMediaResponse =
        client.get(placeholder("/unlock/resolve-media")) {
            parameter("input", input)
            timeout { socketTimeoutMillis = 35_000 }
        }.body()

    // ── AI 歌词翻译 ──
    override suspend fun aiStatus(): AiStatusResponse =
        client.get(placeholder("/ai/status")).body()

    override suspend fun aiLyricTranslate(
        body: AiLyricTranslateBody,
    ): AiLyricTranslateResponse =
        client.post(placeholder("/ai/lyric-translate")) { jsonBody(body) }.body()

    // ── archives ──
    override suspend fun serverPlaylists(): ServerPlaylistsResponse =
        client.get(placeholder("/playlists")).body()

    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse =
        client.get(placeholder("/playlists/$id")).body()

    override suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse =
        client.post(placeholder("/playlists/import")) { jsonBody(body) }.body()

    override suspend fun refreshPlaylist(id: Long): ServerPlaylistResponse =
        client.post(placeholder("/playlists/$id/refresh")).body()

    override suspend fun deletePlaylist(id: Long): OkResponse =
        client.delete(placeholder("/playlists/$id")).body()

    // ── 下载镜像（localId 无字符集保证——段编码对齐原 @Path 默认转义输出）──
    override suspend fun removeLocalMirror(localId: String): OkResponse =
        client.delete(
            URLBuilder(placeholder("/downloads/local/mirror"))
                .apply { appendPathSegments(listOf(localId), encodeSlash = true) }
                .buildString(),
        ).body()

    // ── file_ 上传曲歌词工件（raw 文本——原 ResponseBody.string() 等价）──
    override suspend fun fileSongArtifact(
        id: String,
        playlistId: String,
        kind: String,
    ): String = client.get(
        URLBuilder(placeholder("/downloads/songs"))
            .apply { appendPathSegments(listOf(id, "file"), encodeSlash = true) }
            .buildString(),
    ) {
        parameter("playlistId", playlistId)
        parameter("kind", kind)
    }.bodyAsText()

    // ── 服务端已下载工件探测（local-file-shortcut 新增面）──
    override suspend fun songDownloadStatus(id: String): SongDownloadStatusResponse =
        client.get(
            URLBuilder(placeholder("/downloads/songs"))
                .apply { appendPathSegments(listOf(id, "status"), encodeSlash = true) }
                .buildString(),
        ).body()

    // HEAD 元数据口：2xx → ETag 原文；传输插件对非 2xx 抛 ApiException 归一 null
    // （404 = 工件缺席/已清，调用方回落原链）；CE 属协程取消语义不在归一之列。
    override suspend fun headSongArtifact(
        id: String,
        playlistId: String,
        kind: String,
    ): String? = try {
        client.head(
            URLBuilder(placeholder("/downloads/songs"))
                .apply { appendPathSegments(listOf(id, "file"), encodeSlash = true) }
                .buildString(),
        ) {
            parameter("playlistId", playlistId)
            parameter("kind", kind)
        }.takeIf { it.status.isSuccess() }?.headers?.get(HttpHeaders.ETag)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        null
    }

    // ── UGC 曲词源绑定 ──
    override suspend fun matchState(trackId: String): MatchStateResponse =
        client.get(placeholder("/match/state")) { parameter("trackId", trackId) }.body()

    override suspend fun retryMatch(body: RetryMatchBody): RetryMatchResponse =
        client.post(placeholder("/match/retry")) { jsonBody(body) }.body()

    // ── 歌词偏移校准 ──
    override suspend fun songMeta(songId: String): SongMetaResponse =
        client.get(
            URLBuilder(placeholder("/song-meta"))
                .apply { appendPathSegments(listOf(songId), encodeSlash = true) }
                .buildString(),
        ).body()

    override suspend fun putSongMeta(songId: String, body: SongMetaBody): SongMetaResponse =
        client.put(
            URLBuilder(placeholder("/song-meta"))
                .apply { appendPathSegments(listOf(songId), encodeSlash = true) }
                .buildString(),
        ) { jsonBody(body) }.body()

    // ── 同步 ──
    override suspend fun syncPull(since: Long): SyncPullResponse =
        client.get(placeholder("/sync/pull")) {
            parameter("since", since)
        }.body()

    override suspend fun syncPush(body: SyncPushRequest): SyncPushResponse =
        client.post(placeholder("/sync/push")) { jsonBody(body) }.body()

    // ── 凭据感知 ──
    override suspend fun qqStatus(): QqStatusResponse =
        client.get(placeholder("/qq/status")).body()
}
