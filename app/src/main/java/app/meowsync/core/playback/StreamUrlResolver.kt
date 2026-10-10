package app.meowsync.core.playback

import android.net.Uri
import android.os.SystemClock
import app.meowsync.core.data.ConnectivityObserver
import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.model.SongUrlItem
import app.meowsync.core.model.Track
import app.meowsync.core.model.isPlayable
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl

/**
 * §8.6 `StreamUrlResolver`——播放地址唯一入口（离线优先 + provider 分支 + 回退链）。
 *
 * - 纯 URL 路径不含本地自检：`resolveStream(track)`（U4 下载器复用口径，§11.2）。
 *   `resolve(trackId)`/`resolveUri(uri)` 才做本地下载优先。
 * - JVM 可测性：`resolve(trackId)` 全程不触 `android.net.Uri`（路径拼接走 OkHttp
 *   `HttpUrl.Builder`，与 `Uri.encode` 语义等价且单测可跑）；`resolveUri` 为
 *   `ResolvingDataSource` 侧 Android 入口薄封装。
 * - §3.1 补：60s 短 TTL 正缓存吸收连续 open/重试/预热的重复解析（§0 实测冷跳
 *   大头在每次 open 重打解析端点）；仅成功结果入缓存——失败/到期照样重打，
 *   签名 URL 过期自愈语义不变（§8.5）。`resolveStream(track)` 是纯 URL 路径不挂缓存。
 * - §3.2 补：`notePrefetchedStream`——预热器 302 终链捕获回写口，与 `resolve()`
 *   同口径键写正缓存（详见 `StreamPrefetcher` 类头）。
 */
@Singleton
class StreamUrlResolver @Inject constructor(
    private val music: MusicRepository,
    private val downloads: LocalFileLocator,
    private val settings: SettingsRepository,
    private val connectivity: ConnectivityObserver,
    private val registry: TrackRegistry,
    private val baseUrlStore: ServerUrlStore,
) {

    // ── §3.1 补 正缓存 ──

    private val cacheMutex = Mutex()
    private val resolveCache =
        object : LinkedHashMap<String, CacheEntry>(CACHE_MAX, 0.75f, /* accessOrder */ true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CacheEntry>?,
            ): Boolean = size > CACHE_MAX
        }

    private class CacheEntry(val atMs: Long, val stream: ResolvedStream)

    /**
     * 时钟源——internal 可变仅供单测注入假时钟验证 TTL。
     * 默认单调时钟（S3-5）：设备走 `SystemClock.elapsedRealtime()`，不随 NTP/用户
     * 校时跳变；JVM 单测下 android.jar stub 抛 RuntimeException，构造时探测一次
     * 回落 `System.nanoTime`（同源单调钟，与 LyricsViewModel 流逝测量口径一致）。
     */
    internal var nowMs: () -> Long = defaultMonotonicClock()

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
        // §3.1 补：本地完成件短路在缓存之前——file:// 结果不入缓存（走盘不走网，
        // 且下载中→完成的迁移不能被缓存钉死）
        downloads.audioFile(trackId)?.let { return ResolvedStream(it.toURI().toString()) }
        if (!connectivity.isOnlineNow()) {
            throw UnplayableException(UnplayableReason.NO_NETWORK_LOCAL_ONLY, trackId)
        }
        // S3-1：br 与 base 顶层各取一次贯穿全链——解析中途切档/切服不会写错键
        val br = qualityBitRate(trackId)
        val base = baseUrlStore.currentHttpUrl()
        // §3.1 补：命中检查在锁内，命中即返回；锁内不做挂起网络调用——
        // miss 出锁走原链，成功后再回锁写入。并发同键 miss 会双跑解析，
        // 幂等无害（服务端另有 inflight 单飞）。
        val key = cacheKey(trackId, br, base?.host)
        cacheMutex.withLock {
            resolveCache[key]?.let { entry ->
                if (nowMs() - entry.atMs <= TTL_MS) return entry.stream
                resolveCache.remove(key)                       // 过期即删，防僵尸驻留
            }
        }
        val track = registry.get(trackId)
        val resolved = resolveStream(
            trackId,
            track,
            base ?: throw UnplayableException(UnplayableReason.SERVER_NOT_CONFIGURED, trackId),
            br,
        )
        // §3.1 补：仅成功结果回写（Unplayable/IO 异常在上方已抛出，不污染缓存）
        if (!resolved.uri.startsWith("file:")) {
            cacheMutex.withLock { resolveCache[key] = CacheEntry(nowMs(), resolved) }
        }
        return resolved
    }

    /**
     * §3.2 302 终链捕获回写口——`StreamPrefetcher` 首字节 GET 拿到 3xx `Location`
     * （经 `ServerUrlStore.absoluteUrl` 归一后的 `/audio-proxy/t/<token>` 终链）
     * 时调用：与 `resolve()` 同口径取 `qualityBitRate(trackId)` +
     * `baseUrlStore.currentHttpUrl()?.host` 算键写正缓存，播放 open 即命中终链，
     * 整段服务端重解被跳过——不依赖服务端 §2 缓存是否部署。
     * `absoluteUrl` 非 http(s) 开头直接 return（含 file:// 防御——本路径只应接
     * 归一后的 vault URL，双检无副作用）。
     */
    internal suspend fun notePrefetchedStream(trackId: String, absoluteUrl: String) {
        if (!absoluteUrl.startsWith("http://") && !absoluteUrl.startsWith("https://")) return
        val key = cacheKey(
            trackId,
            qualityBitRate(trackId),
            baseUrlStore.currentHttpUrl()?.host,
        )
        cacheMutex.withLock {
            resolveCache[key] = CacheEntry(nowMs(), ResolvedStream(absoluteUrl))
        }
    }

    /** 纯 URL 路径（不含本地/联网判定）——U4 下载器复用（§11.2 步骤 2）；br 自读一次 */
    suspend fun resolveStream(track: Track): ResolvedStream =
        resolveStream(
            track.id,
            track,
            baseUrlStore.currentHttpUrl()
                ?: throw UnplayableException(UnplayableReason.SERVER_NOT_CONFIGURED, track.id),
            qualityBitRate(track.id),
        )

    private suspend fun resolveStream(
        trackId: String,
        track: Track?,
        base: HttpUrl,
        br: Int,
    ): ResolvedStream =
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
                ResolvedStream(qqStreamUrl(base, mid, track?.qq?.mediaMid, preferBest(br)))
            }
            NETEASE_ID_RE.matches(trackId) -> resolveNetease(trackId, track, base, br)
            else -> throw UnplayableException(UnplayableReason.UNSUPPORTED_ID, trackId)
        }

    /**
     * §8.6 网易云链：`song_url` 单曲懒请求（服务端 30/min 限流，禁批量）；
     * 不可播 → 同曲 provider 凭据回退 → 降档（192000）再试一次 → 分类抛出。
     */
    private suspend fun resolveNetease(
        id: String,
        track: Track?,
        base: HttpUrl,
        br: Int,
    ): ResolvedStream {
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
            providerFallback(track, base, br)?.let { return ResolvedStream(it) }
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
    private fun providerFallback(track: Track, base: HttpUrl, br: Int): String? = when {
        track.bilibili?.bvid != null ->
            bilibiliStreamUrl(base, track.bilibili.bvid!!, track.bilibili.page ?: 1)
        track.youtube?.videoId != null ->
            youtubeStreamUrl(base, track.youtube.videoId!!)
        track.qq?.mid != null ->
            qqStreamUrl(base, track.qq.mid!!, track.qq.mediaMid, preferBest(br))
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
    private fun preferBest(br: Int): Boolean = br == SettingsRepository.QUALITY_HIGH

    /**
     * 音质档读取——仅 netease（song_url br 参数）/qq（prefer=best）相关，其余 id 置 0。
     * `resolve()` 顶层调一次贯穿 cacheKey+解析全链（S3-1：防解析中切档写错键）；
     * `resolveStream(track)` 入口自行调一次，签名/语义不变。
     */
    private suspend fun qualityBitRate(trackId: String): Int =
        if (NETEASE_ID_RE.matches(trackId) || QQ_TRACK_ID_RE.matches(trackId)) {
            settings.audioQuality.first()
        } else {
            0
        }

    /**
     * §3.1 补：缓存键 `trackId|br|host`——br 只与 netease/qq 的音质档相关（其余
     * provider 置 0），音质切换 → 键变 → 旧档条目自然失效不串档；S3-3 host 段让
     * 切服后旧键自然 miss（host 缺失置 "none"——无 base 本就不会写缓存，必然 miss）。
     */
    private fun cacheKey(trackId: String, br: Int, host: String?): String =
        "$trackId|$br|${host ?: "none"}"

    companion object {
        const val CACHE_MAX = 32
        const val TTL_MS = 60_000L

        /**
         * 默认单调时钟选型：探测 `SystemClock.elapsedRealtime()` 可用性一次——
         * JVM 单测的 android.jar stub 会抛，此时回落 `System.nanoTime`（语义同源）。
         */
        private fun defaultMonotonicClock(): () -> Long =
            if (runCatching { SystemClock.elapsedRealtime() }.isSuccess) {
                { SystemClock.elapsedRealtime() }
            } else {
                { System.nanoTime() / 1_000_000 }
            }
    }
}
