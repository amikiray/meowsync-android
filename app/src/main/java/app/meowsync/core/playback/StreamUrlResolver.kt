package app.meowsync.core.playback

import android.net.Uri
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.SongUrlItem
import app.meowsync.core.model.Track
import app.meowsync.core.model.isPlayable
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.network.absoluteUrl
import app.meowsync.core.util.BV_TRACK_ID_RE
import app.meowsync.core.util.FILE_TRACK_ID_RE
import app.meowsync.core.util.NETEASE_ID_RE
import app.meowsync.core.util.QQ_TRACK_ID_RE
import app.meowsync.core.util.YT_TRACK_ID_RE
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl

/**
 * §8.6 `StreamUrlResolver`——播放地址唯一入口（离线优先 + provider 分支 + 回退链）。
 *
 * - 纯 URL 路径不含本地自检：`resolveStream(track)`（U4 下载器复用口径，§11.2）。
 *   `resolve(trackId)`/`resolveUri(uri)` 才做本地下载优先。
 * - JVM 可测性：`resolve(trackId)` 全程不触 `android.net.Uri`（路径拼接走 OkHttp
 *   `HttpUrl.Builder`，与 `Uri.encode` 语义等价且单测可跑）；`resolveUri` 为
 *   `ResolvingDataSource` 侧 Android 入口薄封装。
 * - 不缓存——每次 ExoPlayer open/重试都重新过服务端（签名 URL 过期天然自愈，§8.5）。
 */
@Singleton
class StreamUrlResolver @Inject constructor(
    api: MeowSyncApi,   // §8.6 签名面保留（provider 端点全走直链/302，Retrofit 面暂无调用点）
    private val music: MusicRepository,
    private val downloads: LocalFileLocator,
    private val settings: SettingsRepository,
    private val connectivity: ConnectivityObserver,
    private val registry: TrackRegistry,
    private val baseUrlStore: ServerUrlStore,
) {

    /** `meowsync://resolve/<trackId>` → 终链（DataSource 线程入口） */
    suspend fun resolveUri(uri: Uri): ResolvedStream {
        val trackId = uri.lastPathSegment?.takeIf { it.isNotBlank() }
            ?: throw UnplayableException(UnplayableReason.UNSUPPORTED_ID, uri.toString())
        return resolve(trackId)
    }

    /**
     * §8.6 解析主链：
     * 0) 本地完成件 → `file://`（任何网络条件先查）
     * 1) 无网且未命中本地 → `NO_NETWORK_LOCAL_ONLY`
     * 2) `file_`→`/downloads/…/file`、`bv_`→`/bilibili/stream`、`yt_`→`/youtube/stream`、
     *    `qq_`→`/qq/stream`（302 由 HTTP 栈跟随，§4.6 契约核查②）、数字 id→`resolveNetease`
     */
    suspend fun resolve(trackId: String): ResolvedStream {
        downloads.audioFile(trackId)?.let { return ResolvedStream(it.toURI().toString()) }
        if (!connectivity.isOnlineNow()) {
            throw UnplayableException(UnplayableReason.NO_NETWORK_LOCAL_ONLY, trackId)
        }
        val track = registry.get(trackId)
        val base = baseUrlStore.currentHttpUrl()
            ?: throw UnplayableException(UnplayableReason.SERVER_NOT_CONFIGURED, trackId)
        return resolveStream(trackId, track, base)
    }

    /** 纯 URL 路径（不含本地/联网判定）——U4 下载器复用（§11.2 步骤 2） */
    suspend fun resolveStream(track: Track): ResolvedStream =
        resolveStream(
            track.id,
            track,
            baseUrlStore.currentHttpUrl()
                ?: throw UnplayableException(UnplayableReason.SERVER_NOT_CONFIGURED, track.id),
        )

    private suspend fun resolveStream(trackId: String, track: Track?, base: HttpUrl): ResolvedStream =
        when {
            FILE_TRACK_ID_RE.matches(trackId) -> ResolvedStream(
                base.newBuilder()
                    .addPathSegments("downloads/songs")
                    .addPathSegment(trackId)
                    .addPathSegment("file")
                    .addQueryParameter("playlistId", "local_uploads")
                    .addQueryParameter("kind", "audio")
                    .build().toString(),
            )
            BV_TRACK_ID_RE.matches(trackId) -> {
                val m = BV_TRACK_ID_RE.find(trackId)
                val bvid = track?.bilibili?.bvid ?: m?.groupValues?.get(1) ?: trackId
                val page = track?.bilibili?.page ?: m?.groupValues?.get(2)?.toIntOrNull() ?: 1
                ResolvedStream(bilibiliStreamUrl(base, bvid, page))
            }
            YT_TRACK_ID_RE.matches(trackId) -> {
                val vid = track?.youtube?.videoId
                    ?: YT_TRACK_ID_RE.find(trackId)?.groupValues?.get(1)
                    ?: trackId
                ResolvedStream(youtubeStreamUrl(base, vid))
            }
            QQ_TRACK_ID_RE.matches(trackId) -> {
                val mid = track?.qq?.mid
                    ?: QQ_TRACK_ID_RE.find(trackId)?.groupValues?.get(1)
                    ?: trackId
                ResolvedStream(qqStreamUrl(base, mid, track?.qq?.mediaMid, bestQuality()))
            }
            NETEASE_ID_RE.matches(trackId) -> resolveNetease(trackId, track, base)
            else -> throw UnplayableException(UnplayableReason.UNSUPPORTED_ID, trackId)
        }

    /**
     * §8.6 网易云链：`song_url` 单曲懒请求（服务端 30/min 限流，禁批量）；
     * 不可播 → 同曲 provider 凭据回退 → 降档（192000）再试一次 → 分类抛出。
     */
    private suspend fun resolveNetease(id: String, track: Track?, base: HttpUrl): ResolvedStream {
        val br = settings.audioQuality.first()
        val items = music.songUrl(listOf(id), br)
        val item = items.firstOrNull { it.id == id }
            ?: throw UnplayableException(UnplayableReason.NOT_FOUND, id)

        item.takeIf { it.isPlayable() }?.url?.let { url ->
            return ResolvedStream(
                baseUrlStore.absoluteUrl(url)
                    ?: throw UnplayableException(UnplayableReason.MALFORMED_URL, id),
            )
        }

        // 回退：同曲其他 provider 凭据（track.bilibili/youtube/qq）→ 对应 stream 端点
        if (track != null) {
            providerFallback(track, base)?.let { return ResolvedStream(it) }
        }

        // 回退：降档再试一次（高音质缺失时）
        if (br != SettingsRepository.QUALITY_STANDARD) {
            val retry = music.songUrl(listOf(id), SettingsRepository.QUALITY_STANDARD)
                .firstOrNull { it.id == id }
            retry?.takeIf { it.isPlayable() }?.url?.let { url ->
                return ResolvedStream(
                    baseUrlStore.absoluteUrl(url)
                        ?: throw UnplayableException(UnplayableReason.MALFORMED_URL, id),
                )
            }
        }

        throw UnplayableException(
            if (item.isTrialLike()) UnplayableReason.TRIAL_ONLY else UnplayableReason.UNLOCK_FAILED,
            id,
        )
    }

    /** §4.5 试听片判定：freeTrialInfo 或时长启发式（`0 < time ≤ 60s && fee > 0`） */
    private fun SongUrlItem.isTrialLike(): Boolean =
        freeTrialInfo != null || (time != null && time in 1..60_000 && (fee ?: 0) > 0)

    /** 同曲多源凭据回退：bilibili → youtube → qq（命中第一个有凭据的源） */
    private suspend fun providerFallback(track: Track, base: HttpUrl): String? = when {
        track.bilibili?.bvid != null ->
            bilibiliStreamUrl(base, track.bilibili.bvid!!, track.bilibili.page ?: 1)
        track.youtube?.videoId != null ->
            youtubeStreamUrl(base, track.youtube.videoId!!)
        track.qq?.mid != null ->
            qqStreamUrl(base, track.qq.mid!!, track.qq.mediaMid, bestQuality())
        else -> null
    }

    private fun bilibiliStreamUrl(base: HttpUrl, bvid: String, page: Int): String =
        base.newBuilder()
            .addPathSegments("bilibili/stream")
            .addQueryParameter("bvid", bvid)
            .addQueryParameter("p", page.toString())
            .addQueryParameter("kind", "audio")
            .build().toString()

    private fun youtubeStreamUrl(base: HttpUrl, videoId: String): String =
        base.newBuilder()
            .addPathSegments("youtube/stream")
            .addQueryParameter("v", videoId)
            .addQueryParameter("kind", "audio")
            .build().toString()

    private fun qqStreamUrl(base: HttpUrl, mid: String, mediaMid: String?, preferBest: Boolean): String =
        base.newBuilder()
            .addPathSegments("qq/stream")
            .addQueryParameter("mid", mid)
            .apply { mediaMid?.let { addQueryParameter("mmid", it) } }
            .apply { if (preferBest) addQueryParameter("prefer", "best") }
            .build().toString()

    /** `prefer=best` 映射高音质档（§14 音质项 → §4.6 qq/stream 参数） */
    private suspend fun bestQuality(): Boolean =
        settings.audioQuality.first() == SettingsRepository.QUALITY_HIGH
}
