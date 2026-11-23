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
import kotlinx.serialization.json.JsonObject

/**
 * §6.5 API 接口（commonMain 纯接口，原 Retrofit 注解已剥离——传输实现见
 * [KtorMeowSyncApi]；签名与 Retrofit 版逐字一致——`neteaseApi` 追加
 * `exemptUiRequestTimeout` 缺省参为唯一例外面：Retrofit 无对应注解面，
 * 属新增传输层语义槽，wire 形态与原签名面不变）。
 * base URL 动态化：全部路径挂在占位 host `meowsync.invalid` 上，由传输层
 * 插件重写到当前 serverUrl（含 base-path 前缀）——Android 侧 okhttp 链
 * （playback/download/ping 走 BaseUrlInterceptor）与 common Ktor 插件同口径。
 * /ping 不走本接口——根级无前缀，见 PingRepository（§4.3）。
 */
interface MeowSyncApi {
    // ── 鉴权 ──
    suspend fun authStatus(): AuthStatusResponse
    suspend fun authMe(): AuthMeResponse
    suspend fun authSetup(body: CredentialsBody): AuthUserResponse
    suspend fun authLogin(body: CredentialsBody): AuthUserResponse
    suspend fun authLogout(): OkResponse

    // ── 动态网易代理：apiName 只允许 §4.4 白名单（MusicRepository 层校验）──
    // exemptUiRequestTimeout=true → 传输层跳过 §6.4b UI 直等 requestTimeout
    // 档（socket/长任务档不受影响）——仅下载侧侧车取数等非 UI 直等调用方
    // 使用（现仅 ApiDownloadPlanResolver.qqLyrics）；UI 直等调用保持缺省
    suspend fun neteaseApi(
        apiName: String,
        params: Map<String, String>,
        exemptUiRequestTimeout: Boolean = false,
    ): JsonObject

    // ── 外部歌词（404 由包装层归一 null）──
    suspend fun externalLyric(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): ExternalLyricResponse

    // ── 手选词源绑定（lyric-manual.js：级联是「系统判官」，错配时用户是终审——
    //    绑定行压过全部自动词源。GET /lyric/manual 未绑 404 由包装层归一，
    //    与 externalLyric 同口径；durationSec 缺省不捎 duration 参）──
    suspend fun lyricCandidates(
        id: String,
        title: String,
        artist: String,
        durationSec: Long?,
    ): LyricCandidatesResponse
    suspend fun manualLyric(id: String): LyricManualHitResponse
    suspend fun bindManualLyric(body: LyricManualPickBody): LyricManualHitResponse
    suspend fun unbindManualLyric(id: String): OkResponse

    // ── 手选媒体源绑定（unlock-manual.js：绑定行在服务端 pyncmd 之后、自动
    //    搜索之前命中——客户端不存绑定、不拼媒体 URL。GET /unlock/manual 未绑
    //    404 由包装层归一，与 manualLyric 同口径；candidates 的 keyword 恒显式
    //    传派生词——服务端在场即跳过 song_detail 兜底派生零多一跳）──
    suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse
    suspend fun manualUnlock(id: String): UnlockManualHitResponse
    suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse
    suspend fun unbindManualUnlock(id: String): OkResponse
    // 直绑行远端解析读口：`GET /unlock/resolve-media?input=`——本地正则解不出的
    // B 站形态（av 号/b23·bili2233 短链/包裹分享文本）归一成净形 mediaId+快照；
    // 非 2xx（kind 分诊体/429/502）归一 ApiException——kind 不载异常面，
    // 服务端 message 即按 kind 定死的分诊文案，调用侧透传
    suspend fun unlockResolveMedia(input: String): UnlockResolveMediaResponse

    // ── AI 歌词翻译（§10.3 后处理；id = 网易云数字 / qq_<mid> / ytm|lrclib|kugou_<x>）──
    suspend fun aiStatus(): AiStatusResponse
    suspend fun aiLyricTranslate(
        body: AiLyricTranslateBody,
    ): AiLyricTranslateResponse

    // ── archives ──
    suspend fun serverPlaylists(): ServerPlaylistsResponse
    suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse
    suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse
    suspend fun refreshPlaylist(id: Long): ServerPlaylistResponse
    suspend fun deletePlaylist(id: Long): OkResponse

    // ── 下载镜像（web 删我的歌单时清服务端镜像副本同口径；路径段经传输层段编码——原 @Path 等价输出）──
    suspend fun removeLocalMirror(localId: String): OkResponse

    // ── file_ 上传曲歌词工件（kind=lyrics 原文——raw 响应体文本；下载侧裸 OkHttp 同款 URL）──
    suspend fun fileSongArtifact(
        id: String,
        playlistId: String,
        kind: String,
    ): String

    // ── 服务端已下载工件探测（local-file-shortcut 新增面）──

    /**
     * `GET /downloads/songs/{id}/status`——该 id 服务端已下载工件就绪面。
     * playlistId 不捎：判定集跨歌单寻址，工件歌单行由响应 `audioPlaylistId`
     * 给出（`/file` 寻址键）。
     */
    suspend fun songDownloadStatus(id: String): SongDownloadStatusResponse

    /**
     * `HEAD /downloads/songs/{id}/file?playlistId=&kind=` 的工件元数据面——
     * 2xx 返回 ETag 原文（弱 tag `W/"<size>-<mtimeMs>"`，mtimeMs 可浮点）；
     * 404/传输失败/无 ETag → null（调用方一律回落原链）。服务端响应
     * `Cache-Control: no-cache` 每次重 stat，返回值即当次工件血统证据。
     */
    suspend fun headSongArtifact(id: String, playlistId: String, kind: String): String?

    // ── UGC 曲词源绑定（web usePlayer hydrateMatchBinding/rematchUnbound 契约）──
    // 读口幂等；写口最坏 ~55s（RequestPolicies 超时矩阵覆写 60s），Android 无否决簿不捎 excludeIds
    suspend fun matchState(trackId: String): MatchStateResponse
    suspend fun retryMatch(body: RetryMatchBody): RetryMatchResponse

    // ── 歌词偏移校准 ──
    suspend fun songMeta(songId: String): SongMetaResponse
    suspend fun putSongMeta(songId: String, body: SongMetaBody): SongMetaResponse

    // ── 同步 ──
    suspend fun syncPull(since: Long): SyncPullResponse
    suspend fun syncPush(body: SyncPushRequest): SyncPushResponse

    // ── 凭据感知 ──
    suspend fun qqStatus(): QqStatusResponse
}
