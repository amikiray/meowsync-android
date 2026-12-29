package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.platformFileUri
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.isPlayable
import io.github.aimkiray.meowsync.core.model.isTrialLike
import io.github.aimkiray.meowsync.core.network.HttpUrlBuilder
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.platformHttpUrlBuilder
import io.github.aimkiray.meowsync.core.network.platformParseHttpUrl
import io.github.aimkiray.meowsync.core.network.resolveAbsoluteMediaUrl
import io.github.aimkiray.meowsync.core.util.BV_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.FILE_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.QQ_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.YT_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.platformMonotonicMillis
import io.ktor.http.Url
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * §8.6 `StreamUrlResolver`——播放地址唯一入口（离线优先 + provider 分支 + 回退链）。
 *
 * - 纯 URL 路径不含本地自检：`resolveStream(track)`（当前无生产调用方——下载
 *   链路走 `ApiDownloadPlanResolver` 自有计划解析，见该侧 KDoc；本口留作
 *   「去掉本地/联网判定的裸解析」测试面）。`resolve(trackId)`/`resolveUri(uri)`
 *   才做本地下载优先。
 * - KMP 化（Phase-2 P1）：文件本体驻 commonMain——JVM 单测零改动（URL 构建
 *   本就不触 `android.net.Uri`，走 `HttpUrlBuilder` 缝等价物）；平台窄桥：
 *   `platformHttpUrlBuilder`（okhttp Builder / ktor URLBuilder 同构）、
 *   `platformMonotonicMillis`（单调钟，JVM 单测经 `nowMs` 注入或探测回落）、
 *   `platformFileUri`（`file://` 终链串）、`ServerUrlProvider`（base URL 串口，
 *   android `ServerUrlStore` 已实现该口，DI 下同实例）。
 * - §3.1 补：60s 短 TTL 正缓存吸收连续 open/重试/预热的重复解析（§0 实测冷跳
 *   大头在每次 open 重打解析端点）；仅成功结果入缓存——失败/到期照样重打，
 *   签名 URL 过期自愈语义不变（§8.5）。`resolveStream(track)` 是纯 URL 路径不挂缓存。
 * - §3.2 补：`notePrefetchedStream`——预热器 302 终链捕获回写口，与 `resolve()`
 *   同口径键写正缓存（详见 `StreamPrefetcher` 类头）；第二写点同套 F-02
 *   世代闸（`ResolveSnapshot` 隔离服务、音质和 track invalidate）。
 * - local-file-shortcut：本地完成件/正缓存闸之后、provider 链之前插入
 *   [ServerArtifactProber] 工件探测（`TRIAL_LENIENT` 腿）——服务端已下载
 *   工件直产 `/downloads/songs/{id}/file` 终链短路；该终链**绝不进** 60s 正
 *   缓存（工件可换可删，陈旧工件不得经缓存喂回），`notePrefetchedStream`
 *   同判据弃写。绑定变更经 `invalidate` 联动逐出探测判决。
 */
class StreamUrlResolver(
    private val music: MusicRepository,
    private val downloads: LocalFileLocator,
    private val settings: SettingsRepository,
    private val connectivity: ConnectivityObserver,
    private val registry: TrackRegistry,
    private val baseUrlStore: ServerUrlProvider,
    private val prober: ServerArtifactProber,
    // 本地完成件扩展名平台解码闸——与 ServerArtifactProber 同款注入缝
    //（缺省 `::platformAudioArtifactDecodable` 平台 actual；测试可注伪闸）
    private val audioDecodable: (String) -> Boolean = ::platformAudioArtifactDecodable,
) {

    // ── §3.1 补 正缓存 ──

    private val cacheMutex = Mutex()

    /**
     * accessOrder LRU：common `LinkedHashMap` 保插入序但 K/N 为 final 不可继承
     * `removeEldestEntry`——手动等价：命中/覆写重插尾部（首键=最久未用），超界删首键。
     */
    private val resolveCache = LinkedHashMap<String, CacheEntry>()

    /**
     * F-02 每曲缓存世代（key=`trackId`，非全键形）：`invalidate` bump 本曲世代，
     * `resolve` 发起时快照、成功回写前比对——世代变即弃写，封死「在途 resolve
     *（旧 MediaSource open/重试、邻曲预热）于 invalidate 后回填旧链」窗口。
     * 与 `resolveCache` 同帽（超 `CACHE_MAX` 删最老）。驱逐时推进共享世代，
     * 防止缺省 0 与 invalidate 前快照重合。
     */
    private val resolveEpoch = LinkedHashMap<String, Long>()
    private var epochSeq = 0L
    private var configurationEpoch = 0L

    @OptIn(ExperimentalAtomicApi::class)
    private val observingConfiguration = AtomicBoolean(false)

    internal class StaleResolveSnapshotException :
        IllegalStateException("Media resolution context changed")

    data class ResolveSnapshot internal constructor(
        internal val trackId: String,
        internal val baseUrl: String?,
        internal val serverKey: String?,
        internal val bitRate: Int,
        internal val trackEpoch: Long,
        internal val configurationEpoch: Long,
        internal val qqLoggedIn: Boolean = false,
    )

    private class CacheEntry(val atMs: Long, val stream: ResolvedStream)

    /** 锁内调用——重插尾部保 LRU 序，超 `CACHE_MAX` 删最老首键 */
    private fun putCacheLocked(key: String, entry: CacheEntry) {
        resolveCache.remove(key)
        resolveCache[key] = entry
        if (resolveCache.size > CACHE_MAX) resolveCache.remove(resolveCache.keys.first())
    }

    /**
     * 时钟源——internal 可变仅供单测注入假时钟验证 TTL。
     * 默认单调时钟（S3-5）：设备走 `platformMonotonicMillis()`（Android=
     * `SystemClock.elapsedRealtime()` 逐字委托），不随 NTP/用户校时跳变；
     * JVM 单测下 android.jar stub 抛 RuntimeException（或 `isReturnDefaultValues`
     * 兜底值），构造时探测一次回落 `TimeSource.Monotonic`（同源单调钟——
     * 相对基线量测，差值语义与搬迁前 `System.nanoTime` 回落一致）。
     */
    internal var nowMs: () -> Long = defaultMonotonicClock()

    /**
     * `meowsync://resolve/<trackId>` → 终链（Android `ResolvingDataSource`
     * 入口；`DataSource` 线程可直接调）。末段 percent-decode 提取——等价
     * 搬迁前 `uri.lastPathSegment`（decoded path segment）语义。
     */
    suspend fun resolveUri(uri: String): ResolvedStream {
        val trackId = runCatching { Url(uri).segments.lastOrNull() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: throw UnplayableException(UnplayableReason.UNSUPPORTED_ID, uri)
        return resolve(trackId)
    }

    /**
     * §8.6 解析主链：
     * 0) 本地完成件 → `file://`（任何网络条件先查）
     * 1) 无网且未命中本地 → `NO_NETWORK_LOCAL_ONLY`
     * 2) `file_`→`/downloads/…/file`、`bv_`→`/bilibili/stream`、`yt_`→`/youtube/stream`、
     *    `qq_`→`/qq/stream`（302 由 HTTP 栈跟随，§4.6 契约核查②）——neteaseId
     *    词源绑定且 `qqLoggedIn==false` 时改走 `resolveNetease` 网易支
     *    （qqUseNetease 腿，见 [resolveStream] qq 分支注）、数字 id→`resolveNetease`
     * @param forceRefresh P6 iOS 终链自愈口——`true` 时先逐出本键正缓存项再走
     *   原解析链：刚失败的终链不得经 60s TTL 再喂回（vault 表服务端重启即清，
     *   缓存项却仍「新鲜」）；成功结果照旧回写。默认 `false`——既有调用面与
     *   缓存语义零变化。
     */
    suspend fun resolve(trackId: String, forceRefresh: Boolean = false): ResolvedStream =
        resolve(trackId, forceRefresh, null)

    internal suspend fun resolve(snapshot: ResolveSnapshot): ResolvedStream =
        resolve(snapshot.trackId, false, snapshot)

    private suspend fun resolve(
        trackId: String,
        forceRefresh: Boolean,
        prefetchSnapshot: ResolveSnapshot?,
    ): ResolvedStream {
        // §3.1 补：本地完成件短路在缓存之前——file:// 结果不入缓存（走盘不走网，
        // 且下载中→完成的迁移不能被缓存钉死）
        // source-switch CTO-1：源迁中判负让位——绑定写事件经 bindingEvents
        // 触发的 TDM 联动删件与 notifyManualChange 重物化是两条独立协程，
        // 置位期旧源件若短路喂回即成「换了但没换」竞态回归；让位落穿在线链，
        // redownload 收敛清位后 file:// 短路语义自动恢复（TDM 实现；非 TDM
        // locator 默认 false 不降级）。
        if (!downloads.isSourceTransitioning(trackId)) {
            downloads.audioFile(trackId)?.let { file ->
                // 格式闸对拍（artifact-format-gate）：闸上线前落盘的不可解件不
                // 短路——iOS AVPlayer 不吃 webm/ogg/opus/mkv，短路供 file:// 会
                // cannot open 死面（重激活恒回同一死链）。扩展名在场且本平台不
                // 可解 → 不短路，落穿下方连通性/探测/live 链；本地件不删——用户
                // 可经下载管理清除。ext 为空（无扩展名）按可解放行——同 prober
                // 「域缺=无证据不降级」口径。
                val ext = file.getName().substringAfterLast('.', "")
                if (ext.isEmpty() || audioDecodable(ext)) {
                    return ResolvedStream(platformFileUri(file))
                }
            }
        }
        if (!connectivity.isOnlineNow()) {
            throw UnplayableException(UnplayableReason.NO_NETWORK_LOCAL_ONLY, trackId)
        }
        var attempt = 0
        while (true) {
            val snapshot = prefetchSnapshot ?: resolveEpochSnapshot(trackId)
            val base = snapshot.baseUrl?.let(::platformHttpUrlBuilder)
            val key = cacheKey(snapshot)
            cacheMutex.withLock {
                if (isCurrentLocked(snapshot)) {
                    if (forceRefresh) {
                        resolveCache.remove(key)
                    } else {
                        resolveCache[key]?.let { entry ->
                            if (nowMs() - entry.atMs <= TTL_MS) {
                                putCacheLocked(key, entry) // LRU touch
                                return entry.stream
                            }
                            resolveCache.remove(key)
                        }
                    }
                }
            }
            // 服务端已下载工件短路（local-file-shortcut）：本地完成件/联网/正缓存闸
            // 之后、provider 链之前。Ready → 直产 /file 终链返回——不触达下方缓存
            // 写块（工件可换可删，终链绝不进 60s 正缓存）；forceRefresh 经 miss 路径
            // 天然重探测。base 缺省不探测——resolveStream 照原径抛 SERVER_NOT_CONFIGURED。
            if (base != null) {
                val verdict = prober.probe(
                    trackId,
                    ServerArtifactProber.ArtifactProbeMode.TRIAL_LENIENT,
                )
                if (verdict is ServerArtifactProber.ArtifactVerdict.Ready) {
                    if (isCurrent(snapshot)) {
                        return ResolvedStream(artifactFileUrl(base, trackId, verdict.audioPlaylistId))
                    }
                    // 快照在探测在途已失效：禁止落穿 resolveStream 使用旧 base/配置重打上游
                    if (prefetchSnapshot != null || attempt >= 1) {
                        throw StaleResolveSnapshotException()
                    }
                    attempt++
                    continue
                }
                if (!cacheMutex.withLock { isCurrentLocked(snapshot) }) {
                    if (prefetchSnapshot != null || attempt >= 1) {
                        throw StaleResolveSnapshotException()
                    }
                    attempt++
                    continue
                }
            }
            val track = registry.get(trackId)
            val resolved = resolveStream(
                trackId,
                track,
                base ?: throw UnplayableException(UnplayableReason.SERVER_NOT_CONFIGURED, trackId),
                snapshot.bitRate,
                snapshot.baseUrl,
                snapshot.qqLoggedIn,
            )
            // §3.1 补：仅成功结果回写（Unplayable/IO 异常在上方已抛出，不污染缓存）；
            // 工件终链判形弃写（与 notePrefetchedStream 同判据——/file 产物不落正缓存）
            if (!resolved.uri.startsWith("file:") && !isProbedArtifactUrl(trackId, resolved.uri)) {
                cacheResolved(snapshot, resolved)
            }
            return resolved
        }
    }

    /**
     * prober 判决逐出转发口——iOS 自愈径（`IosQueuePlayer.startTerminalLinkHeal`）
     * 对拍 Android `ArtifactLinkHealer.healSpec`：其 forceRefresh 前先
     * `prober.forget(trackId)` 逐 5min 绑定判决缓存并推进 verdictSeq；iOS 侧
     * 无 prober 直参经本口转发——缺它则 forceRefresh 虽逐正缓存，探测仍复用
     * 前语境判决、在途窗世代闸不推进（判决晚一拍）。
     */
    fun forget(trackId: String) {
        prober.forget(trackId)
    }

    /** Normalize a redirect against the service that produced it, never the current settings. */
    internal suspend fun notePrefetchedStream(trackId: String, location: String, snapshot: ResolveSnapshot) {
        if (trackId != snapshot.trackId) return
        val url = resolveAbsoluteMediaUrl(snapshot.baseUrl, location) ?: return
        if (!isProbedArtifactUrl(trackId, url)) cacheResolved(snapshot, ResolvedStream(url))
    }

    private suspend fun cacheResolved(snapshot: ResolveSnapshot, stream: ResolvedStream) {
        currentCoroutineContext().ensureActive()
        if (snapshot.serverKey == null ||
            qualityBitRate(snapshot.trackId) != snapshot.bitRate ||
            qqLoginKey(snapshot.trackId) != snapshot.qqLoggedIn
        ) return
        cacheMutex.withLock {
            if (isCurrentLocked(snapshot)) putCacheLocked(cacheKey(snapshot), CacheEntry(nowMs(), stream))
        }
    }

    /** P6 iOS: peek without touching LRU order. */
    internal suspend fun cacheEntryAgeMs(trackId: String): Long? {
        val snapshot = resolveEpochSnapshot(trackId)
        return cacheMutex.withLock {
            if (isCurrentLocked(snapshot)) resolveCache[cacheKey(snapshot)]?.let { nowMs() - it.atMs } else null
        }
    }

    internal suspend fun resolveEpochSnapshot(trackId: String): ResolveSnapshot {
        val generation = cacheMutex.withLock { configurationEpoch }
        val br = qualityBitRate(trackId)
        val qq = qqLoginKey(trackId)
        return cacheMutex.withLock {
            val base = baseUrlStore.currentHttpUrlString()
            ResolveSnapshot(trackId, base, playbackServerKey(base), br, resolveEpoch[trackId] ?: 0L, generation, qq)
        }
    }

    internal suspend fun isCurrent(snapshot: ResolveSnapshot): Boolean =
        qualityBitRate(snapshot.trackId) == snapshot.bitRate &&
            qqLoginKey(snapshot.trackId) == snapshot.qqLoggedIn &&
            cacheMutex.withLock { isCurrentLocked(snapshot) }

    private fun isCurrentLocked(snapshot: ResolveSnapshot): Boolean =
        snapshot.trackEpoch == (resolveEpoch[snapshot.trackId] ?: 0L) &&
            snapshot.configurationEpoch == configurationEpoch &&
            snapshot.serverKey == playbackServerKey(baseUrlStore.currentHttpUrlString())

    /** Detect A→B→A even when the same cache key is current again at completion. Idempotent. */
    @OptIn(ExperimentalAtomicApi::class)
    internal suspend fun observeConfiguration() {
        if (!observingConfiguration.compareAndSet(false, true)) return
        try {
            coroutineScope {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    settings.serverUrl.map(::playbackServerKey).distinctUntilChanged().drop(1).catch { }.collect {
                        cacheMutex.withLock {
                            resolveCache.clear()
                            configurationEpoch++
                            prober.invalidateInFlight()
                        }
                    }
                }
                launch(start = CoroutineStart.UNDISPATCHED) {
                    settings.qqLoggedIn.distinctUntilChanged().drop(1).catch { }.collect {
                        cacheMutex.withLock {
                            resolveCache.clear()
                            configurationEpoch++
                        }
                    }
                }
                settings.audioQuality.distinctUntilChanged().drop(1).catch { }.collect {
                    cacheMutex.withLock { configurationEpoch++ }
                }
            }
        } finally {
            observingConfiguration.store(false)
        }
    }

    /** 换源绑定变更逐出口：`trackId|br|service` 全键逐出 60s 正缓存——br（音质档）
     *  与服务实例（base）任意变体都不该再喂旧解析产物；负结果本就不入缓存无连锁。 */
    suspend fun invalidate(trackId: String) {
        invalidateStreamUrls(trackId)
        // 工件探测闸联动逐出——绑定语境变更后首探必重取权威 updatedAt
        //（prober 侧 floor 墓碑语义保留，见 ServerArtifactProber.invalidate）
        prober.invalidate(trackId)
    }

    /** Reset URL entries and reject older snapshots without invalidating artifact probes. */
    internal suspend fun resetStreamUrlCache() {
        cacheMutex.withLock {
            resolveCache.clear()
            configurationEpoch++
        }
    }

    /** Evict one track's resolved URLs and fence old writers without invalidating artifact probes. */
    internal suspend fun invalidateStreamUrls(trackId: String) {
        cacheMutex.withLock {
            resolveCache.keys.toSet().forEach { if (it.startsWith("$trackId|")) resolveCache.remove(it) }
            // F-02：bump 本曲世代——invalidate 之前发起的在途 resolve 回写时
            // 比对世代即弃写（`resolveCache` 逐出只清既有键，挡不住在途回填）；
            // 世代表重插尾部，超帽时删最老并作废在途快照
            resolveEpoch.remove(trackId)
            resolveEpoch[trackId] = ++epochSeq
            if (resolveEpoch.size > CACHE_MAX) {
                resolveEpoch.remove(resolveEpoch.keys.first())
                configurationEpoch++
            }
        }
    }

    /** 纯 URL 路径（不含本地/联网判定）——当前无生产调用方（下载链走
     *  `ApiDownloadPlanResolver` 自有计划解析）；保留作测试面，br 自读一次 */
    suspend fun resolveStream(track: Track): ResolvedStream {
        val baseUrl = baseUrlStore.currentHttpUrlString()
        return resolveStream(
            track.id,
            track,
            baseUrl?.let(::platformHttpUrlBuilder)
                ?: throw UnplayableException(UnplayableReason.SERVER_NOT_CONFIGURED, track.id),
            qualityBitRate(track.id),
            baseUrl,
            qqLoginKey(track.id),
        )
    }

    private suspend fun resolveStream(
        trackId: String,
        track: Track?,
        base: HttpUrlBuilder,
        br: Int,
        baseUrl: String?,
        qqLoggedIn: Boolean,
    ): ResolvedStream =
        when {
            FILE_TRACK_ID_RE.matches(trackId) -> ResolvedStream(
                base.addPathSegments("downloads/songs")
                    .addPathSegment(trackId)
                    .addPathSegment("file")
                    .addQueryParameter("playlistId", "local_uploads")
                    .addQueryParameter("kind", "audio")
                    .build(),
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
                // qqUseNetease 腿（对齐 web usePlayer.js:qqUseNetease）——QQ 上游
                // 关停匿名取流：`neteaseId` 词源绑定的曲在「明确未登录」
                // （`qqLoggedIn==false`，/qq/status 缓存值）时不烧必死的匿名腿，
                // 改走网易 song_url 支（复用 [resolveNetease] 全链——`absoluteUrl`
                // 归一/回退/降档口径逐字同数字 id 支；回退命中 track.qq 凭据时仍
                // 产 /qq/stream 端点链，与「服务端 unlock/凭据可播」残口同向）。
                // `qqLoggedIn==true` 或无 neteaseId → 保留 /qq/stream 原路径。
                // 已知边界：open 失败后不做二次换腿（web `_neFallback`
                // onloaderror 腿暂未移植）。
                val boundNeteaseId = track?.neteaseId?.takeIf { it.isNotBlank() }
                if (boundNeteaseId != null && !qqLoggedIn) {
                    resolveNetease(boundNeteaseId, track, base, br, baseUrl)
                } else {
                    val mid = track?.qq?.mid
                        ?: QQ_TRACK_ID_RE.find(trackId)?.groupValues?.get(1)
                        ?: trackId
                    ResolvedStream(qqStreamUrl(base, mid, track?.qq?.mediaMid, preferBest(br)))
                }
            }
            NETEASE_ID_RE.matches(trackId) -> resolveNetease(trackId, track, base, br, baseUrl)
            else -> throw UnplayableException(UnplayableReason.UNSUPPORTED_ID, trackId)
        }

    /**
     * §8.6 网易云链：`song_url` 单曲懒请求（服务端 30/min 限流，禁批量）；
     * 不可播 → 同曲 provider 凭据回退 → 降档（192000）再试一次 → 分类抛出。
     */
    private suspend fun resolveNetease(
        id: String,
        track: Track?,
        base: HttpUrlBuilder,
        br: Int,
        baseUrl: String?,
    ): ResolvedStream {
        val items = music.songUrl(listOf(id), br)
        val item = items.firstOrNull { it.id == id }
            ?: throw UnplayableException(UnplayableReason.NOT_FOUND, id)

        item.takeIf { it.isPlayable() }?.url?.let { url ->
            return ResolvedStream(
                resolveAbsoluteMediaUrl(baseUrl, url)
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
                    resolveAbsoluteMediaUrl(baseUrl, url)
                        ?: throw UnplayableException(UnplayableReason.MALFORMED_URL, id),
                )
            }
        }

        throw UnplayableException(
            if (item.isTrialLike()) UnplayableReason.TRIAL_ONLY else UnplayableReason.UNLOCK_FAILED,
            id,
        )
    }

    /** 同曲多源凭据回退：bilibili → youtube → qq（命中第一个有凭据的源） */
    private fun providerFallback(track: Track, base: HttpUrlBuilder, br: Int): String? = when {
        track.bilibili?.bvid != null ->
            bilibiliStreamUrl(base, track.bilibili.bvid!!, track.bilibili.page ?: 1)
        track.youtube?.videoId != null ->
            youtubeStreamUrl(base, track.youtube.videoId!!)
        track.qq?.mid != null ->
            qqStreamUrl(base, track.qq.mid!!, track.qq.mediaMid, preferBest(br))
        else -> null
    }

    private fun bilibiliStreamUrl(base: HttpUrlBuilder, bvid: String, page: Int): String =
        base.addPathSegments("bilibili/stream")
            .addQueryParameter("bvid", bvid)
            .addQueryParameter("p", page.toString())
            .addQueryParameter("kind", "audio")
            .build()

    private fun youtubeStreamUrl(base: HttpUrlBuilder, videoId: String): String =
        base.addPathSegments("youtube/stream")
            .addQueryParameter("v", videoId)
            .addQueryParameter("kind", "audio")
            .build()

    private fun qqStreamUrl(base: HttpUrlBuilder, mid: String, mediaMid: String?, preferBest: Boolean): String =
        base.addPathSegments("qq/stream")
            .addQueryParameter("mid", mid)
            .apply { mediaMid?.let { addQueryParameter("mmid", it) } }
            .apply { if (preferBest) addQueryParameter("prefer", "best") }
            .build()

    /** `prefer=best` 映射高音质档（§14 音质项 → §4.6 qq/stream 参数） */
    private fun preferBest(br: Int): Boolean = br == SettingsRepository.QUALITY_HIGH

    /**
     * 服务端已下载工件终链构建（local-file-shortcut）——复刻 file_ 段 builder
     * 形，`playlistId` 取 status 响应的 `audioPlaylistId`（跨歌单寻址键）。
     */
    private fun artifactFileUrl(base: HttpUrlBuilder, trackId: String, audioPlaylistId: Long): String =
        base.addPathSegments("downloads/songs")
            .addPathSegment(trackId)
            .addPathSegment("file")
            .addQueryParameter("playlistId", audioPlaylistId.toString())
            .addQueryParameter("kind", "audio")
            .build()

    /**
     * 服务端工件终链判形——`/downloads/songs/{id}/file` 且 id 属探测判定集。
     * file_ 上传曲终链（`playlistId=local_uploads`）id 判集外不在此集，正缓存
     * 维持原口径；provider 链产的 CDN 链不含服务端路径天然不误中。
     */
    private fun isProbedArtifactUrl(trackId: String, url: String): Boolean =
        // 判形单源在 artifactTrackIdFromUrl（androidMain /file 404 自愈径同用）
        artifactTrackIdFromUrl(url) == trackId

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

    private suspend fun qqLoginKey(trackId: String): Boolean =
        if (QQ_TRACK_ID_RE.matches(trackId)) settings.qqLoggedIn.first() else false

    private fun cacheKey(snapshot: ResolveSnapshot): String =
        "${snapshot.trackId}|${snapshot.bitRate}|${snapshot.serverKey}|${if (snapshot.qqLoggedIn) 1 else 0}"

    companion object {
        const val CACHE_MAX = 32
        const val TTL_MS = 60_000L

        /**
         * 默认单调时钟选型：探测 `platformMonotonicMillis()` 可用性一次——
         * JVM 单测的 android.jar stub 会抛（或 `isReturnDefaultValues` 返兜底值），
         * 此时回落 `TimeSource.Monotonic`（语义同源：JVM=System.nanoTime 单调钟，
         * 相对基线量测的差值与搬迁前 `System.nanoTime()/1_000_000` 回落等价）。
         */
        private fun defaultMonotonicClock(): () -> Long =
            if (runCatching { platformMonotonicMillis() }.isSuccess) {
                { platformMonotonicMillis() }
            } else {
                val mark = TimeSource.Monotonic.markNow()
                // 显式赋局部——裸 lambda 紧跟 statement 会被解析成 markNow() 的
                // trailing lambda 实参
                val fallback: () -> Long = { mark.elapsedNow().inWholeMilliseconds }
                fallback
            }
    }
}

/** Origin plus the deployment prefix; explicit/default ports are equivalent. */
internal fun playbackServerKey(base: String?): String? =
    base?.let(::platformParseHttpUrl)?.let {
        "${it.scheme}://${it.host.lowercase()}:${it.port}${it.encodedPath.removeSuffix("/")}"
    }
