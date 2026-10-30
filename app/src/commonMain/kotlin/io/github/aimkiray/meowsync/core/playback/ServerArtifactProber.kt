package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.DownloadLogger
import io.github.aimkiray.meowsync.core.model.SongDownloadStatus
import io.github.aimkiray.meowsync.core.download.FUTURE_SKEW_MS
import io.github.aimkiray.meowsync.core.download.PlatformLock
import io.github.aimkiray.meowsync.core.download.withLock
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.platformParseHttpUrl
import io.github.aimkiray.meowsync.core.unlock.ManualBindingProbe
import io.github.aimkiray.meowsync.core.unlock.ManualProbe
import io.github.aimkiray.meowsync.core.util.BV_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.QQ_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.YT_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.sqliteUtcMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 服务端已下载工件探测闸（local-file-shortcut §2.2）——播放/下载两腿共用
 * 的单一判定源，DI 单例。
 *
 * 判流（§4 探测判定详表 + status-enrich §2 塌缩）：
 * 1. [isArtifactProbableId] 判集外 → [ArtifactVerdict.Absent]
 *    （`file_`/`mix_`/异形 id 永不探测——`file_` 走 local_uploads 自有链）；
 * 2. `GET /downloads/songs/{id}/status`：code!=200 / `audioReady`!=true /
 *    `audioPlaylistId`==null → Absent；
 * 2b. **单发塌缩径**（status-enrich 新服务端）：`audioEtag` 在场即新服务端
 *    铁证（旧服务端不回带该域）——status 已携工件戳与绑定戳，`boundUpdatedAt`
 *    的 null 是权威「未绑定」而非字段缺（字段缺则 etag 同缺落旧径）；
 *    floor=max(墓碑, 合法非未来 boundUpdatedAt)、etag 直用免 HEAD——
 *    manual 探测与 HEAD 对账两发全省（manual 30/min 桶零烧）；
 * 2c. etag 缺场（旧服务端/stat 读败边界）→ 回落 3/4 旧径原样；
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
 * 5. **在途宽放窗收口**（status-enrich §2）：探测径起点锁内快照
 *    [verdictSeq]，判决返回点复核——本发在途期 invalidate/forget 推进
 *    世代者，携回证据（缓存判决/probe 回带/status 回带戳）皆属前语境，
 *    Ready 一律降 Absent（代价仅次探重取，封死「单饮窗」；
 *    strict/lenient 分腿不变，Absent 照传）。
 * 6. **质量闸**（br-gate 批次，Ready 出口塌缩+legacy 两径同罩）：status
 *    携回 `audioBitrate`（工件实测码率）在场且低于探测径起点快照的
 *    请求档 → 降 Absent（低质工件不走短路，回落原链）；`audioBitrate`
 *    为 null（存量行/旧服务端域缺）放行——无证据不降级。闸基线取
 *    `settings.audioQuality` 顶层快照一次（S3-1 同口径：netease 直用
 *    请求档，qq 经 [qqEffectiveBitRate] 映射服务端有效履约档——
 *    短梯履约上限 M500=128000，STANDARD 期直用 192000 请求档会把
 *    qq 工件 100% 误弃；其余 id 置 0 闸恒放行）；快照随发次取——
 *    切档后次探即生效，
 *    verdict/floor 两表皆是 br 无关的绑定证据面，键不含 br 段。
 * 7. **格式闸**（artifact-format-gate 批次，与 §6 质量闸并列同罩 Ready
 *    出口）：status 携回 `audioFormat`（命中工件容器扩展名）在场且本
 *    平台不可解（iOS AVPlayer 不吃 webm/ogg/opus/mkv——短路供 /file
 *    会 cannot open）→ 降 Absent，调用方回落原链（/qq/stream→mp4 等
 *    可解链）；`audioFormat` 为 null（旧服务端/stat 读败）放行——
 *    无证据不降级，同 `audioBitrate` 口径。判式经
 *    [platformAudioArtifactDecodable] expect/actual 平台分流
 *    （Android ExoPlayer 全收恒放行），构造可注入便于测试。
 *
 * 全部网络步包 [PROBE_BUDGET_MS] 总预算（status 5s/manual 35s/HEAD 30s 的
 * RequestPolicies 档对播放路径等不起）；CE 全程传播不吞——取消语义优先于
 * 任何回落。
 *
 * 缓存键带 `host:port` 服务实例段（`trackId|host:port`，对齐 `ArtifactLinkHealer`
 * healKey 口径——同 host 异端口是不同服务实例，判决/墓碑都不该串账）：
 * 旧实例绑定/工件判决不串新实例；两表各 [CACHE_MAX] 有界（写序摘头近似 LRU）。
 */
class ServerArtifactProber(
    private val api: MeowSyncApi,
    private val bindings: ManualBindingProbe,
    private val serverUrlProvider: ServerUrlProvider,
    private val settings: SettingsRepository,
    private val clock: () -> Long,
    private val logger: DownloadLogger = DownloadLogger.NOOP,
    private val audioDecodable: (String) -> Boolean = ::platformAudioArtifactDecodable,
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

    // 键 = "$trackId|host:port"——服务实例标签在键上，读取天然只命中当前实例条目；
    // LinkedHashMap 写序即摘头序（evictOverflowLocked 逐出最老写——近似 LRU）
    private val cacheLock = PlatformLock()
    private val verdicts = LinkedHashMap<String, VerdictEntry>()
    private val floors = LinkedHashMap<String, Long>()

    /**
     * verdict 回写世代戳（在途窗闸）：[evictVerdicts] 锁内自增；
     * [probeBindingAndCache] 发 probe 前锁内快照、回写复核——世代已变即
     * 弃写（invalidate/forget 发起前的在途 `bindings.probe` 携回的前判决
     * 不回填缓存，verdict 与 floor 写同罩一闸）。status-enrich §2 再加
     * 返回点闸：[probeInner] 起点快照世代、判决返回复核——世代已推进
     * 则 Ready 降 Absent（携回证据属前语境，封死单饮窗）。全局单调非
     * per-key：跨曲逐出误伤在途写/在途判仅多一次重探，保守向无害。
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
     * 后首探必重取权威 `updatedAt`）：逐出该曲全部实例段的 verdict 条目，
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
        // 探测径起点世代快照（在途宽放窗收口）：快照点取整条探测径的最早
        // 锁内时机——status 取数亦属「在途」，invalidate/forget 落在 status
        // 挂起期的窗口同罩（比 bindings.probe 前快照更宽，保守向多一次重探）
        val seqAtStart = cacheLock.withLock { verdictSeq }
        // br-gate 请求档顶层快照（S3-1 同口径——探测径起点取一次贯穿本发，
        // 探测中切档不混入本发；切档效力归次探——verdict/floor 缓存皆为
        // br 无关的绑定证据，无逐出必要）
        val requestedBr = requestedBitRate(trackId)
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
        val key = "$trackId|${currentHostPort()}"

        // 单发塌缩径（status-enrich §2）：`audioEtag` 在场 = 新服务端铁证
        //（旧服务端不回带该域；audioReady 命中下 etag 缺场 = 旧服务端或 stat
        // 读败边界，回落 manual+HEAD 旧径——版本倾斜容忍）。`boundUpdatedAt`
        // 的 null 在塌缩径上是权威「未绑定」而非字段缺。
        val verdict = data.audioEtag?.takeIf { it.isNotBlank() }
            ?.let { collapsedVerdict(key, playlistId, it, data, mode, seqAtStart) }
            ?: legacyVerdict(trackId, key, playlistId, mode)

        // 质量闸（br-gate）：Ready 出口两径同罩——status 携回的工件实测
        // 码率低于本发请求档快照 → 降 Absent（低质工件不走短路，调用方
        // 回落原链）；audioBitrate==null（存量行/旧服务端域缺）放行——
        // 无证据不降级，避免老档集体失效（spec-br-gate §app 侧）
        if (isArtifactBelowQuality(data.audioBitrate, requestedBr)) {
            return ArtifactVerdict.Absent
        }

        // 格式闸（artifact-format-gate）：工件容器本平台不可解（iOS webm/
        // ogg/opus/mkv）→ 降 Absent——短路供 /file 会让 AVPlayer cannot
        // open，回落原链（/qq/stream→mp4 等可解链）；audioFormat==null
        // （旧服务端/stat 读败）放行——无证据不降级，同 audioBitrate 口径
        if (verdict is ArtifactVerdict.Ready && data.audioFormat != null &&
            !audioDecodable(data.audioFormat)
        ) {
            return ArtifactVerdict.Absent
        }

        // 返回点世代复核：本发探测在途期世代已推进 → 携回证据属前语境，
        // Ready 降 Absent 封死「单饮窗」（probeBindingAndCache 内另有同
        // 快照点的写闸——判决弃写；本闸管的是「判决返回」本身）
        if (verdict is ArtifactVerdict.Ready &&
            cacheLock.withLock { verdictSeq } != seqAtStart
        ) {
            return ArtifactVerdict.Absent
        }
        return verdict
    }

    /**
     * status-enrich 单发塌缩径（§2）——status 携回的 [etag]/绑定戳直用，
     * manual 探测与 HEAD 对账全省：
     * - floor = max(墓碑, 合法非未来 boundUpdatedAt)——与
     *   [probeBindingAndCache] Bound 支同口径写 floor 表（世代闸内「读+写」
     *   原子段：在途期世代已推进 → 弃写且当次降 Absent）；戳非法/非正
     *   仅不立 floor，`bound` 身份仍由「boundUpdatedAt 在场」担
     *   （对齐旧径 kind==BOUND 而 floor 不立的分支语义）；
     * - bound 判式同旧径 `floor>0 || Bound`；分腿不变：
     *   !bound → 试听腿直供（同旧径免证据）/下载腿携 status etag（免 HEAD，
     *   srcTag 证据已在场）；bound → 工件戳 > floor 才供（etag 解析败以
     *   audioArtifactAt 备援——同工件同 mtime 同源证据；两源皆缺/败 → Absent）。
     */
    private fun collapsedVerdict(
        key: String,
        playlistId: Long,
        etag: String,
        data: SongDownloadStatus,
        mode: ArtifactProbeMode,
        seqAtStart: Long,
    ): ArtifactVerdict {
        val now = clock()
        val floor = cacheLock.withLock {
            if (verdictSeq != seqAtStart) return ArtifactVerdict.Absent
            val stamp = data.boundUpdatedAt?.takeIf { it > 0 && it <= now + FUTURE_SKEW_MS }
            val cur = floors[key] ?: 0L
            if (stamp != null && stamp > cur) {
                floors[key] = stamp
                evictOverflowLocked(floors)
            }
            maxOf(cur, stamp ?: 0L)
        }
        val bound = floor > 0 || data.boundUpdatedAt != null
        if (!bound) {
            return if (mode == ArtifactProbeMode.TRIAL_LENIENT) {
                ArtifactVerdict.Ready(playlistId)
            } else {
                // 严格腿 srcTag 证据——status etag 直用（与 /file ETag 同源，免 HEAD）
                ArtifactVerdict.Ready(playlistId, etag)
            }
        }
        // bound 径：工件戳晚于绑定 floor 才供——同旧径 HEAD 对账语义，
        // etag 工件戳与 /file ETag 同式同源；坏形时 audioArtifactAt 备援
        //（DTO Double 收浮点线型——旧服务端直发 mtimeMs，?.toLong() 截断归一）
        val artifactMs = parseArtifactEtagMs(etag) ?: data.audioArtifactAt?.toLong()
            ?: return ArtifactVerdict.Absent
        return if (isArtifactFresh(artifactMs, floor)) {
            ArtifactVerdict.Ready(playlistId, etag)
        } else {
            ArtifactVerdict.Absent                             // 绑定时代旧工件——陈旧
        }
    }

    /**
     * 版本倾斜回落径（status 未回带 `audioEtag` → 旧服务端）：manual 探测
     * + HEAD 对账 3 发判流逐字原样（verdict 缓存/floor 墓碑/分腿全保留）。
     */
    private suspend fun legacyVerdict(
        trackId: String,
        key: String,
        playlistId: Long,
        mode: ArtifactProbeMode,
    ): ArtifactVerdict {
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
        return kind                                            // 当次判决照返——世代漂移由
        // probeInner 返回点复核统一降 Absent（本层只管写闸）
    }

    /** 写序摘头逐出（表界内近似 LRU 精度足够） */
    private fun <V> evictOverflowLocked(map: LinkedHashMap<String, V>) {
        while (map.size > CACHE_MAX) {
            val eldest = map.keys.firstOrNull() ?: return
            map.remove(eldest)
        }
    }

    /**
     * verdict/floor 两表键的服务实例段 `host:port`——`ParsedHttpUrl.port` 为
     * 生效端口（显式端口或 scheme 默认端口），`http://h` 与 `http://h:80` 归
     * 一键；与 `ArtifactLinkHealer` healKey（`trackId|host:port`，其注记「同
     * host 异端口是不同服务实例」）及 `sameServerAs` 的 host:port 记账口径对齐。
     * base 缺省/解析败 → [NO_HOST] 兜底（status 已成意味着 base 可解析，
     * none 键仅「status 在途期 base 被清」微窗产生）。
     */
    private fun currentHostPort(): String =
        serverUrlProvider.currentHttpUrlString()
            ?.let { platformParseHttpUrl(it) }
            ?.let { "${it.host}:${it.port}" }
            ?: NO_HOST

    /**
     * br-gate 闸基线快照——`StreamUrlResolver.qualityBitRate`/
     * `ApiDownloadPlanResolver.audioUrl` 同口径：`audioQuality` 仅 netease/qq
     * 域档位语义（song_url br 参数/qq prefer=best），其余 provider 置 0——
     * bv_/yt_ 工件无码率档位概念，闸恒放行（否则 HIGH 档下低码率外源工件
     * 全灭，工件短路对该域形同虚设）。netease 直用请求档；qq 经
     * [qqEffectiveBitRate] 映射服务端有效履约档——请求档直用会把
     * STANDARD 期 qq 工件（短梯履约上限 M500=128000 < 192000）全灭。
     */
    private suspend fun requestedBitRate(trackId: String): Int =
        when {
            NETEASE_ID_RE.matches(trackId) -> settings.audioQuality.first()
            QQ_TRACK_ID_RE.matches(trackId) -> qqEffectiveBitRate(settings.audioQuality.first())
            else -> 0
        }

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

private val ARTIFACT_FILE_URL_RE = Regex("/downloads/songs/([^/?#]+)/file")

/**
 * 服务端工件终链 URL → trackId（`/downloads/songs/{id}/file` 段形 + id 属
 * 探测判定集——`StreamUrlResolver.isProbedArtifactUrl` 的同源判形：
 * 其 `url.contains("/downloads/songs/$trackId/file")` 与本提取后等价）。
 * 用途：androidMain `/file` 404 自愈径判形（status-enrich §4）、
 * 正缓存写块判形；非工件链/集外 id → null。
 */
internal fun artifactTrackIdFromUrl(url: String): String? =
    ARTIFACT_FILE_URL_RE.find(url)?.groupValues?.get(1)
        ?.takeIf(::isArtifactProbableId)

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

// qq 闸基线档值——服务端梯档语义来源 meowsync
// file-downloader.js `qqLadderFor`/`QQ_TIER_BR` + lib/qq.js `BEST_LADDER`：
// 任务 br<320000 → ['M500','C400'] 短梯（履约上限 M500=128000）；
// br>=320000 → BEST_LADDER（顶定码率档 M800=320000——RS01/F000 无损
// VBR 无固定码率，其工件 audioBitrate 缺/超档照供不拦）
private const val QQ_M800_BITRATE = 320_000
private const val QQ_M500_BITRATE = 128_000

/**
 * qq 域闸基线 = 服务端有效履约档而非请求档（`qqLadderFor` 分梯点
 * 320000 同口径）：STANDARD(192000) 期履约上限 M500=128000——拿
 * 请求档作基线会把一切 qq 工件（≤128000）误判低质全灭；HIGH 期
 * BEST_LADDER 顶定码率档 M800=320000，M500/C400 履约对高档仍低质
 * 照弃（同 netease 高档闸口径）。
 */
internal fun qqEffectiveBitRate(requestedBr: Int): Int =
    if (requestedBr >= QQ_M800_BITRATE) QQ_M800_BITRATE else QQ_M500_BITRATE

/**
 * br-gate 质量判式（spec-br-gate §app 侧）：工件实测码率证据在场且低于
 * 请求档 → 弃（Ready 降 Absent）；`audioBitrate`==null（存量行/旧服务端
 * 域缺）放行——无证据不降级。`requestedBr`==0（非 netease/qq 域）时
 * 恒放行——码率皆正数，`x < 0` 不成立。
 */
internal fun isArtifactBelowQuality(audioBitrate: Long?, requestedBr: Int): Boolean =
    audioBitrate != null && audioBitrate < requestedBr.toLong()
