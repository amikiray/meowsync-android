package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.download.DownloadLogger
import io.github.aimkiray.meowsync.core.download.FUTURE_SKEW_MS
import io.github.aimkiray.meowsync.core.download.PlatformLock
import io.github.aimkiray.meowsync.core.download.withLock
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.platformHttpUrlBuilder
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.core.util.BV_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.QQ_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.YT_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.sqliteUtcMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 服务端已下载工件探测闸（local-file-shortcut §2.2）——播放/下载两腿共用
 * 的单一判定源，DI 单例。
 *
 * 判流（§4 探测判定详表）：
 * 1. [isArtifactProbableId] 判集外 → [ArtifactVerdict.Absent]
 *    （`file_`/`mix_`/异形 id 永不探测——`file_` 走 local_uploads 自有链）；
 * 2. `GET /downloads/songs/{id}/status`：code!=200 / `audioReady`!=true /
 *    `audioPlaylistId`==null → Absent；
 * 3. 手动绑定 floor 对账（防「换源后吃旧工件」回归——工件落盘于绑定时代，
 *    其 mtime 早于绑定 `updatedAt` 即陈旧）：
 *    - verdict 缓存命中（host 键段 + TTL 内）直用；否则 `bindings.probe`
 *      分诊写缓存：Bound → floor=max(floor, 合法非未来戳)；NotBound/Failed →
 *      floor 不动（Failed 软缓存 60s——429/故障抑制）；回写经 [verdictSeq]
 *      世代闸——invalidate/forget 在途期携回的前判决弃写不回填；
 *    - `bound = floor>0 || verdict==Bound`；floor 墓碑语义——unbind 不清，
 *      「绑定时代工件」相对新自动链同样陈旧，新绑定写更大 updatedAt 自然覆盖；
 * 4. 分腿：
 *    - !bound && Failed → 试听腿 Ready（证据不明放行工件，原链仍是兜底），
 *      下载腿 Absent（严格腿不赌证据不明的工件）；
 *    - !bound && NotBound → 试听腿 Ready；下载腿 HEAD 取 ETag（srcTag 必需），
 *      败 → Absent；
 *    - bound → 两腿同径 HEAD：`artifactMs > floor` 才 Ready（404/传输失败/
 *      ETag 缺失或坏形同归 Absent）。
 *
 * 全部网络步包 [PROBE_BUDGET_MS] 总预算（status 5s/manual 35s/HEAD 30s 的
 * RequestPolicies 档对播放路径等不起）；CE 全程传播不吞——取消语义优先于
 * 任何回落。
 *
 * 缓存键带 host 段（`trackId|host`，对齐 `StreamUrlResolver` cacheKey 口径）：
 * 旧服绑定/工件判决不串新服；两表各 [CACHE_MAX] 有界（写序摘头近似 LRU）。
 */
class ServerArtifactProber(
    private val api: MeowSyncApi,
    private val bindings: ManualBindingProbe,
    private val serverUrlProvider: ServerUrlProvider,
    private val clock: () -> Long,
    private val logger: DownloadLogger = DownloadLogger.NOOP,
) {

    companion object {
        const val PROBE_BUDGET_MS = 4_000L           // 探测整体预算（status+manual+HEAD 全链）
        const val BINDING_TTL_MS = 300_000L          // 绑定判决缓存 TTL（Bound/NotBound）
        const val FAILED_SOFT_TTL_MS = 60_000L       // Failed 软缓存 TTL（429/故障抑制）
        const val KIND_AUDIO = "audio"
        private const val CACHE_MAX = 128            // 两表各有界上限（会话级足够）
        private const val NO_HOST = "none"           // base 缺省键段兜底（status 已成意味着 host 必在场）
    }

    /**
     * 工件探测判决：
     * - [Ready]：可直供 `/downloads/songs/{id}/file?kind=audio&playlistId=`
     *   （[audioPlaylistId] 为寻址键）；[etag] 仅在走过 HEAD 的径上非空
     *   （下载腿 srcTag 证据；试听腿 !bound 放行径无 HEAD 故 null）。
     * - [Absent]：无工件/不可证/陈旧——调用方一律回落原链。
     */
    sealed interface ArtifactVerdict {
        data class Ready(val audioPlaylistId: Long, val etag: String? = null) : ArtifactVerdict
        data object Absent : ArtifactVerdict
    }

    /** 探测分腿（spec §4 mode 参）：试听腿宽放行、下载腿严取证 */
    enum class ArtifactProbeMode { TRIAL_LENIENT, DOWNLOAD_STRICT }

    /** verdict 缓存判决三分（`ManualProbe` 的落表形——Bound 的 hit 体不落表，floor 写时已入） */
    private enum class CachedKind { BOUND, NOT_BOUND, FAILED }

    private data class VerdictEntry(val kind: CachedKind, val atMs: Long)

    // 键 = "$trackId|$host"——host 标签在键上，读取天然只命中当前服条目；
    // LinkedHashMap 写序即摘头序（evictOverflowLocked 逐出最老写——近似 LRU）
    private val cacheLock = PlatformLock()
    private val verdicts = LinkedHashMap<String, VerdictEntry>()
    private val floors = LinkedHashMap<String, Long>()

    /**
     * verdict 回写世代戳（在途窗闸）：[evictVerdicts] 锁内自增；
     * [probeBindingAndCache] 发 probe 前锁内快照、回写复核——世代已变即
     * 弃写（invalidate/forget 发起前的在途 `bindings.probe` 携回的前判决
     * 不回填缓存，verdict 与 floor 写同罩一闸）。全局单调非 per-key：
     * 跨曲逐出误伤在途写仅多一次重探，保守向无害。
     */
    private var verdictSeq = 0L

    /**
     * 工件判决（两腿共用口）。[trackId] 判集外/任何失败/陈旧 → [ArtifactVerdict.Absent]；
     * CE 传播。整体受 [PROBE_BUDGET_MS] 预算钳制。
     */
    suspend fun probe(trackId: String, mode: ArtifactProbeMode): ArtifactVerdict {
        if (!isArtifactProbableId(trackId)) return ArtifactVerdict.Absent
        return try {
            withTimeoutOrNull(PROBE_BUDGET_MS) { probeInner(trackId, mode) }
                ?: ArtifactVerdict.Absent                    // 预算耗尽同归
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger.warn("工件探测异常 id=$trackId mode=$mode", e)
            ArtifactVerdict.Absent                            // 防御网——失败不升级
        }
    }

    /**
     * 绑定变更逐出钩（`StreamUrlResolver.invalidate` 转发；app 内 pick/unbind
     * 后首探必重取权威 `updatedAt`）：逐出该曲全部 host 段的 verdict 条目，
     * 并推进 [verdictSeq] 世代——本钩发起前的在途 `bindings.probe` 携回的
     * 前判决按快照比对弃写（封死「invalidate 在途窗回填旧判决」破口）。
     * floor 保留——墓碑语义（spec §2.2）：unbind 后「绑定时代工件」仍按陈旧
     * 拒供；新绑定的更大 updatedAt 经 max() 自然覆盖，无逐出必要。
     */
    fun invalidate(trackId: String) = evictVerdicts(trackId)

    /**
     * 工件失效逐出钩（runner `/file` 404 重 plan 前调用）：与 [invalidate] 同径——
     * verdict 重取后 status 如实报无工件 → Absent → net 计划。floor 是绑定证据
     * 非工件证据，工件删除不改变绑定事实，同样保留。
     */
    fun forget(trackId: String) = evictVerdicts(trackId)

    private fun evictVerdicts(trackId: String) {
        val prefix = "$trackId|"
        cacheLock.withLock {
            verdicts.keys.removeAll { it.startsWith(prefix) }
            verdictSeq++                                     // 世代推进——在途回写弃写闸
        }
    }

    // ── 判流主体（单挂起点，withTimeoutOrNull 预算外壳之下）──

    private suspend fun probeInner(trackId: String, mode: ArtifactProbeMode): ArtifactVerdict {
        val status = try {
            api.songDownloadStatus(trackId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return ArtifactVerdict.Absent                      // 传输/解析失败——无工件论
        }
        val data = status.data
        if (status.code != 200 || data == null || !data.audioReady || data.audioPlaylistId == null) {
            return ArtifactVerdict.Absent
        }
        val playlistId = data.audioPlaylistId

        val key = "$trackId|${currentHost()}"
        val kind = cachedVerdict(key) ?: probeBindingAndCache(trackId, key)
        val floor = floorOf(key)
        val bound = floor > 0 || kind == CachedKind.BOUND

        if (!bound) {
            return when (kind) {
                // 绑定证据读不到：试听腿放行（工件本身是可用文件，原链兜底仍在）；
                // 下载腿严格——不赌证据不明的工件（防换源前工件混进 .part 血缘）
                CachedKind.FAILED ->
                    if (mode == ArtifactProbeMode.TRIAL_LENIENT) {
                        ArtifactVerdict.Ready(playlistId)
                    } else {
                        ArtifactVerdict.Absent
                    }
                else ->
                    if (mode == ArtifactProbeMode.TRIAL_LENIENT) {
                        ArtifactVerdict.Ready(playlistId)
                    } else {
                        // 严格腿 srcTag 取证必需——HEAD 取 ETag
                        val etag = headEtag(trackId, playlistId)
                            ?: return ArtifactVerdict.Absent
                        ArtifactVerdict.Ready(playlistId, etag)
                    }
            }
        }

        // bound 径：两腿同——HEAD /file 对账 artifactMs > floor 才供；
        // 404/传输失败/无 ETag/坏形解析败同归 Absent
        val etag = headEtag(trackId, playlistId) ?: return ArtifactVerdict.Absent
        val artifactMs = parseArtifactEtagMs(etag) ?: return ArtifactVerdict.Absent
        return if (isArtifactFresh(artifactMs, floor)) {
            ArtifactVerdict.Ready(playlistId, etag)
        } else {
            ArtifactVerdict.Absent                             // 绑定时代旧工件——陈旧
        }
    }

    // ── verdict/floor 两表（PlatformLock 非挂起簿记段）──

    private fun cachedVerdict(key: String): CachedKind? {
        val now = clock()
        return cacheLock.withLock {
            val entry = verdicts[key] ?: return@withLock null
            val ttl = if (entry.kind == CachedKind.FAILED) FAILED_SOFT_TTL_MS else BINDING_TTL_MS
            if (now - entry.atMs >= ttl) {
                verdicts.remove(key)
                null
            } else {
                entry.kind
            }
        }
    }

    private fun floorOf(key: String): Long = cacheLock.withLock { floors[key] ?: 0L }

    private suspend fun probeBindingAndCache(trackId: String, key: String): CachedKind {
        // 发 probe 前锁内快照世代——bindings.probe 在途期 invalidate/forget
        // 已推进世代时，下方回写比对弃写（前判决不落缓存，次探重取权威判决）
        val seqAtStart = cacheLock.withLock { verdictSeq }
        val probe = try {
            bindings.probe(trackId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ManualProbe.Failed(rateLimited = false)            // 探测实现漏网的非 CE 异常同归 Failed
        }
        val kind = when (probe) {
            is ManualProbe.Bound -> CachedKind.BOUND
            ManualProbe.NotBound -> CachedKind.NOT_BOUND
            is ManualProbe.Failed -> CachedKind.FAILED
        }
        val now = clock()
        cacheLock.withLock {
            if (verdictSeq == seqAtStart) {
                verdicts[key] = VerdictEntry(kind, now)
                evictOverflowLocked(verdicts)
                // Bound → floor=max(floor, 合法非未来戳)：SQLite UTC 文本戳解析败
                // /未来戳（服务端钟疯快防御，FUTURE_SKEW_MS 窗）不计——floor 不动。
                // 世代闸同罩 floor——前代语境携回的 Bound 戳证据同弃写
                if (probe is ManualProbe.Bound) {
                    val stamp = sqliteUtcMs(probe.hit.updatedAt)
                        ?.takeIf { it <= now + FUTURE_SKEW_MS }
                    if (stamp != null && stamp > (floors[key] ?: 0L)) {
                        floors[key] = stamp
                        evictOverflowLocked(floors)
                    }
                }
            }
        }
        return kind                                            // 当次判决照常返回调用方
    }

    /** 写序摘头逐出（表界内近似 LRU 精度足够） */
    private fun <V> evictOverflowLocked(map: LinkedHashMap<String, V>) {
        while (map.size > CACHE_MAX) {
            val eldest = map.keys.firstOrNull() ?: return
            map.remove(eldest)
        }
    }

    private fun currentHost(): String =
        serverUrlProvider.currentHttpUrlString()
            ?.let { platformHttpUrlBuilder(it)?.host }
            ?: NO_HOST

    private suspend fun headEtag(trackId: String, playlistId: Long): String? =
        try {
            api.headSongArtifact(trackId, playlistId.toString(), KIND_AUDIO)
                ?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null                                                 // 传输失败=无元数据——Absent
        }
}

// ── 纯函数面（测试直钉）──

/**
 * 工件探测 id 判定集（spec §2.2）：`NETEASE_ID_RE || QQ_TRACK_ID_RE ||
 * BV_TRACK_ID_RE || YT_TRACK_ID_RE`——`file_`/`mix_`/异形 id 天然落集外。
 */
internal fun isArtifactProbableId(trackId: String): Boolean =
    NETEASE_ID_RE.matches(trackId) || QQ_TRACK_ID_RE.matches(trackId) ||
        BV_TRACK_ID_RE.matches(trackId) || YT_TRACK_ID_RE.matches(trackId)

/**
 * 弱 ETag `W/"<size>-<mtimeMs>"` 解析（mtimeMs 可浮点——保留浮点解析后取整）：
 * size 段须全数字、mtime 段须有限非负 double；强 tag `"<size>-<mtimeMs>"`
 * 同形放行（服务端契约是弱 tag，宽收不损判定）。坏形/缺失 → null → Absent。
 */
internal fun parseArtifactEtagMs(etag: String?): Long? {
    var s = etag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (s.startsWith("W/")) s = s.substring(2).trimStart()
    if (s.length < 3 || !s.startsWith("\"") || !s.endsWith("\"")) return null
    s = s.substring(1, s.length - 1)
    val dash = s.indexOf('-')
    if (dash <= 0 || dash == s.length - 1) return null
    if (!s.substring(0, dash).all { it.isDigit() }) return null
    return s.substring(dash + 1).toDoubleOrNull()
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?.toLong()
}

/** floor 判定：工件 mtime 晚于绑定 floor 才为「绑定后所产」可供（同刻按陈旧拒——戳精度不对称宁可保守） */
internal fun isArtifactFresh(artifactMs: Long, floorMs: Long): Boolean = artifactMs > floorMs
