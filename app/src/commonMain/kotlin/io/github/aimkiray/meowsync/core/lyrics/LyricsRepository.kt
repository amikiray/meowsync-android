package io.github.aimkiray.meowsync.core.lyrics

import io.github.aimkiray.meowsync.core.data.LocalFileLocator
import io.github.aimkiray.meowsync.core.download.PlatformConcurrentMap
import io.github.aimkiray.meowsync.core.download.PlatformLock
import io.github.aimkiray.meowsync.core.download.diskLength
import io.github.aimkiray.meowsync.core.download.platformReadText
import io.github.aimkiray.meowsync.core.download.withLock
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateBody
import io.github.aimkiray.meowsync.core.model.LyricCandidate
import io.github.aimkiray.meowsync.core.model.LyricManualPickBody
import io.github.aimkiray.meowsync.core.model.ManualLyricHit
import io.github.aimkiray.meowsync.core.model.QqLyricResponse
import io.github.aimkiray.meowsync.core.model.RetryMatchBody
import io.github.aimkiray.meowsync.core.model.SongMetaBody
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.apiCall
import io.github.aimkiray.meowsync.core.network.unwrap200
import io.github.aimkiray.meowsync.core.util.BV_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.FILE_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.core.util.QQ_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.YT_TRACK_ID_RE
import io.github.aimkiray.meowsync.core.util.platformIoDispatcher
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * §10.3 歌词结果：`synced=false` 时 `lines` 为纯文本行（timeMs=-1 哨兵）。
 * `ownerId` = 词属主键（web lyricOwnerKey 口径）——meta 校准/偏移写回的挂载 id：
 * local→track.id、qq→`qq_<mid>`、/lyric→词源 id、external→extId、Empty→null。
 */
data class LyricsResult(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val source: String? = null,
    val extId: String? = null,
    val ownerId: String? = null,
) {
    companion object {
        val Empty = LyricsResult(emptyList(), synced = false)
    }
}

/**
 * §10.3 取词链：
 * - **手选绑定覆盖层置顶**：`GET /lyric/manual` 命中即终态，压过 file_ 工件/
 *   本地词/QQ/网易/外源级联全部自动词源（web `loadLyrics` 手动支与
 *   file-downloader 同口径——用户点名的词是终审）；404/异常归一无绑落自动
 *   链——覆盖层永不锁死词载主链
 * - `file_`：本地下载歌词工件（`.lrc`/`txt` 原文）命中即返；缺失/退化 →
 *   服务端 `kind=lyrics` 工件兜底一跳（对齐 web usePlayer 按需取词）
 * - `qq`：`GET /qq/lyric?mid=`（服务端已解 base64）→ lyric+trans 合并
 * - 网易云数字 id：`/lyric`（lrc+tlyric+romalrc，tlyric/romalrc 缺 offset 用主词兜底）→
 *   空/无时间戳行 → `/lyric/external`（404/异常归一）→ `Empty`
 * - 非数字 id（`yt_`/`bv_` 等 UGC）：先过绑定态水合（`GET /match/state`，服务端
 *   song_match 正绑补进会话 bindingCache）→ 有绑走 `/lyric?id=绑定 id` 官方词，
 *   无绑直走 external（裸前缀 id 打 /lyric 必 400）
 *
 * AI 译文后处理（A3）：`aiEnabled` 探针 + `lyricTranslation` 取 `/ai/lyric-translate`
 * 译文 LRC（均会话级记忆，200 响应含 null 负结果）；±0.5s 时间窗附着回写由
 * ViewModel postProcess 完成，译文 `[offset:]` 缺失时用主词 offset 兜底。
 *
 * `rawLrc` 返回词源原文（file_ 远端工件兜底携回的是服务端工件原文——上传件
 * verbatim、下载器自产件为 mergeLrcText 合并形态；本地工件命中同携原文；
 * 在线链携未合并主词）——下载三件式工件落盘用（§11.3 步骤 4）。
 * `song-meta` 校准：正值 = 歌词提前显示（`displayTime = positionMs + offsetMs`）。
 */
@OptIn(ExperimentalAtomicApi::class)
class LyricsRepository(
    private val api: MeowSyncApi,
    private val music: MusicRepository,
    private val downloads: LocalFileLocator,
    private val json: Json,
    private val isServerReachable: () -> Boolean = { true },
) {

    suspend fun fetch(track: Track): LyricsResult = bundleCached(track).result

    /** §11.3 词源原文（本地/远端工件命中携工件原文；在线链携未合并主词；file_ 本地命中同携原文） */
    suspend fun rawLrc(track: Track): String? = bundleCached(track).raw

    // ── song-meta 偏移校准（§4.10，歌词屏可选挂载）──

    suspend fun lyricOffsetMs(songId: String): Int =
        try {
            api.songMeta(songId).takeIf { it.code == 200 }?.offsetMs ?: 0
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            0
        }

    suspend fun setLyricOffsetMs(songId: String, offsetMs: Int): Boolean =
        try {
            api.putSongMeta(songId, SongMetaBody(offsetMs.coerceIn(-300_000, 300_000))).code == 200
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }

    /** Monotonic session generation bumped on [clearSessionCaches] to reject stale in-flight writes. */
    private val sessionGen = kotlin.concurrent.atomics.AtomicLong(0L)
    /** Monotonic mutation generation bumped on pick/unbind/clear to fence stale GET /lyric/manual responses. */
    private val manualMutationGen = kotlin.concurrent.atomics.AtomicLong(0L)

    // ── UGC 曲词源绑定（web hydrateMatchBinding/rematchUnbound 同语义）──

    /** trackId → 已绑网易云词源 id（水合/首配命中写入；换服随 clearSessionCaches 同清） */
    private val bindingCache = PlatformConcurrentMap<String, String>()

    /** /match/state 每曲每会话查一次——幂等读也记账（取消/429 释槽，见下）。keySet 以 map 键位承担 */
    private val hydrateTried = PlatformConcurrentMap<String, Boolean>()

    /** /match/retry 自动首配每曲每会话一次（与 hydrate 独立账本，web 同构） */
    private val rematchTried = PlatformConcurrentMap<String, Boolean>()

    /** 绑定事件（trackId）：首配命中后发，歌词屏据以热重载走绑定词源 */
    private val _bindingEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val bindingEvents: SharedFlow<String> = _bindingEvents

    /**
     * 有效网易云词源 id：曲对象持久属性 `neteaseId` 优先，其次本会话水合/首配
     * 落账。仅数字形态放行——`yt_`/`bv_` 等 trackId 形态不作词源 id
     *（web `lyricId = neteaseId ?? song.id` 同口径）。
     */
    private fun effectiveNeteaseId(track: Track): String? =
        track.neteaseId?.takeIf { NETEASE_ID_RE.matches(it) } ?: bindingCache[track.id]

    /**
     * meta 校准预热键（ViewModel 并行查 song-meta 用）：file_/qq_/数字 id 曲词源
     * 可预知——`qq_` 曲挂 `qq_<mid>`（track.qq!=null+数字 id 时同样按 mid 组键，
     * 与 qqBundle 词源一致）；UGC 曲词源经绑定水合/首配才知，返回 null 令调用方
     * 延到取词完成后按 `LyricsResult.ownerId` 定稿。
     * 手选绑定曲优先取 [manualOwners] 提示账（hit.extId——web `lyricOwnerKey
     * = hit?.extId || song.id` 同键）；冷启窗（本进程首次读口未落账）回退常轨
     * 预判——绑后首载 meta 键读偏一次（曲 id 键），提示账落账后次载即正。
     */
    fun preOwnerKey(track: Track): String? =
        manualOwners[track.id]
            ?: bundleCachePeek(track.id)?.result?.ownerId
            ?: when {
                FILE_TRACK_ID_RE.matches(track.id) -> track.id
                track.qq != null || QQ_TRACK_ID_RE.matches(track.id) ->
                    (track.qq?.mid ?: QQ_TRACK_ID_RE.find(track.id)?.groupValues?.get(1))
                        ?.let { "qq_$it" } ?: track.id
                NETEASE_ID_RE.matches(track.id) -> track.id
                isUgcTrack(track) -> null
                else -> track.neteaseId?.takeIf { NETEASE_ID_RE.matches(it) } ?: track.id
            }

    /**
     * 绑定态水合（web hydrateMatchBinding 同语义）：UGC 曲本地 neteaseId 缺席 ≠
     * 服务端 song_match 无正绑（别会话/服务端侧写入不回推本地）——读口补绑成功
     * 则词链改走 `/lyric?id=绑定 id` 官方词。每曲每会话只查一次：先记账再查；
     * CE 传播（切歌打断在途请求）与 429（httpStatus/业务 code）释槽——RTT 窗内
     * 切歌/「稍后再试」不烧本曲下次播放的水合机会；match=null 与其余错误保留
     * 记账防每播一次刷读口限流桶。静默不抛——后台自愈链不配打扰调用方。
     */
    private suspend fun hydrateMatchBinding(track: Track) {
        if (!isUgcTrack(track) || effectiveNeteaseId(track) != null) return
        val gen = bundleInvalidationLock.withLock {
            if (hydrateTried.putIfAbsent(track.id, true) != null) return
            sessionGen.load()
        }
        val resp = try {
            apiCall(json) { api.matchState(track.id) }
        } catch (e: Throwable) {
            // CE 与 429 同列释槽（web abort/ERR_CANCELED 同口径）：切歌打断在途
            // 请求不烧本曲下次播放的水合机会——释槽后 CE 仍须外抛维持取消语义
            if (e is CancellationException) {
                bundleInvalidationLock.withLock {
                    if (sessionGen.load() == gen) hydrateTried.remove(track.id)
                }
                throw e
            }
            if (e.isRateLimited()) {
                bundleInvalidationLock.withLock {
                    if (sessionGen.load() == gen) hydrateTried.remove(track.id)
                }
            }
            return
        }
        if (resp.code == 429) {
            bundleInvalidationLock.withLock {
                if (sessionGen.load() == gen) hydrateTried.remove(track.id)
            }
            return
        }
        // match=null（无正绑/负缓存行）与非 200 业务码同终态：不留痕、记账保留
        val boundId = resp.takeIf { it.code == 200 }?.match
            ?.id?.takeIf { NETEASE_ID_RE.matches(it) } ?: return
        bundleInvalidationLock.withLock {
            if (sessionGen.load() == gen) bindingCache[track.id] = boundId
        }
    }

    /**
     * 外源词全灭后的未绑定 UGC 曲自动首配（web rematchUnbound 同语义）：外源三源
     * 对 VOCALOID 翻唱等曲天然缺收录，而这些曲网易云本体常有——拿持久化 provider
     * 字段组匹配材料重跑服务端匹配链。每曲每会话限一次（独立账本）；matched=null
     * 不留痕；命中即落 bindingCache + 作废旧词 bundle（下次 fetch 走绑定词源）+
     * 发 bindingEvents 让歌词屏热重载。释槽与水合同口径：CE 传播、429 移除记账，
     * 其余异常保留记账静默（防每播一次刷 /match/retry 限流桶）。
     */
    suspend fun rematchUnbound(track: Track) {
        if (!isUgcTrack(track) || effectiveNeteaseId(track) != null) return
        val gen = bundleInvalidationLock.withLock {
            if (rematchTried.putIfAbsent(track.id, true) != null) return
            sessionGen.load()
        }
        val feed = lyricSearchFeedOf(track)
        // provider 块无 artists 字段——authorClean 是剥 ' - Topic'/'VEVO' 后的
        // 真艺人名，一并喂打分器（web retryMatch 同口径）
        val author = track.youtube?.author ?: track.bilibili?.author ?: ""
        val matched = try {
            apiCall(json) {
                api.retryMatch(
                    RetryMatchBody(
                        trackId = track.id,
                        title = feed.title,
                        author = author,
                        artists = listOfNotNull(author, track.youtube?.authorClean)
                            .filter { it.isNotBlank() },
                        durationSec = feed.durationSec.takeIf { it > 0 },
                    ),
                )
            }.also { resp ->
                if (resp.code != 200) {
                    throw ApiException(resp.code, "retryMatch code=${resp.code}", httpStatus = 200)
                }
            }.resolvedMatched
        } catch (e: Throwable) {
            // 与水合读口同口径：CE（切歌打断在途请求）也释槽再外抛——RTT 窗内
            // 打断不烧本曲下次播放的首配机会（web rematchUnboundTried.delete 同列）
            if (e is CancellationException) {
                bundleInvalidationLock.withLock {
                    if (sessionGen.load() == gen) rematchTried.remove(track.id)
                }
                throw e
            }
            if (e.isRateLimited()) {
                bundleInvalidationLock.withLock {
                    if (sessionGen.load() == gen) rematchTried.remove(track.id)
                }
            }
            return
        }
        val boundId = matched?.id?.takeIf { NETEASE_ID_RE.matches(it) } ?: return
        val committed = bundleInvalidationLock.withLock {
            if (sessionGen.load() != gen) return@withLock false
            bindingCache[track.id] = boundId
            true
        }
        if (!committed) return
        bundleInvalidate(track.id)
        _bindingEvents.tryEmit(track.id)
    }

    /** web 读/写口分诊同口径：httpStatus 与业务 code 任一 429 即「稍后再试」 */
    private fun Throwable.isRateLimited(): Boolean =
        this is ApiException && (httpStatus == 429 || code == 429)

    // ── 手选词源绑定（lyric-manual.js——级联是「系统判官」，错配时用户是终审）──

    /**
     * 手选绑定属主提示账：trackId → 词属主键（`hit.extId`，缺席降级 trackId）。
     * [preOwnerKey] 是同步读口无法现查网络——本账由 manualHitOrNull 读口、
     * pick/unbind 写口维护（确证无绑除账、瞬态故障留账），令绑定态已知后
     * 的 meta 预热直接挂对键；随 [clearSessionCaches] 同清（换服绑定行不随迁）。
     */
    private val manualOwners = PlatformConcurrentMap<String, String>()

    /**
     * `GET /lyric/manual` 归一读口（web `getManualLyric` 同口径）：未绑
     *（HTTP 404 / 体 code 404）、hit 两槽（lrc/plain）皆空、读故障一律
     * 归 null——「没挑过」是常态结局不是错误；CE 照常外抛（切歌打断在途
     * 请求不吞取消语义）。副作用：确定性结局（命中/确证无绑）顺手更新
     * [manualOwners] 提示账；瞬态故障不记账（绑定可能仍在，留旧值）。
     */
    private suspend fun manualHitOrNull(trackId: String): ManualLyricHit? {
        val gen = sessionGen.load()
        val manualGen = manualMutationGen.load()
        val resp = try {
            apiCall(json) { api.manualLyric(trackId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is ApiException && (e.httpStatus == 404 || e.code == 404)) {
                bundleInvalidationLock.withLock {
                    if (sessionGen.load() == gen && manualMutationGen.load() == manualGen) {
                        manualOwners.remove(trackId)
                    }
                }
            }
            return null
        }
        if (resp.code == 404) {
            bundleInvalidationLock.withLock {
                if (sessionGen.load() == gen && manualMutationGen.load() == manualGen) {
                    manualOwners.remove(trackId)
                }
            }
            return null
        }
        val hit = resp.takeIf { it.code == 200 }?.resolvedHit ?: return null
        if (hit.lrc.isNullOrBlank() && hit.plain.isNullOrBlank()) {
            bundleInvalidationLock.withLock {
                if (sessionGen.load() == gen && manualMutationGen.load() == manualGen) {
                    manualOwners.remove(trackId)
                }
            }
            return null
        }
        bundleInvalidationLock.withLock {
            if (sessionGen.load() == gen && manualMutationGen.load() == manualGen) {
                manualOwners[trackId] = hit.extId?.takeIf { it.isNotBlank() } ?: trackId
            }
        }
        return hit
    }

    /**
     * 手选绑定覆盖层（`bundle()` 链顶）：绑定行命中即按 hit 构 Bundle 短路整链。
     * hit 与 /lyric/external 级联回形同构——行集收口与外源命中面**同待遇**
     *（一致性优先）：synced 词走 LrcParser 剥戳、无轴/解空拿 plain||lrc 取字
     * 兜底成 -1 哨兵行；`source` 透传 hit.source（区分手选走 manualLyricBinding
     * 读口）；`ownerId` 挂 extId（web `hit?.extId || song.id` 同口径）——meta
     * 偏移校准与 AI 译文键随之挂 extId，与 external 命中面同位（web 手动支
     * postProcess 仅跳核验腿、翻译腿照常；本端本就无核验腿，零差异）。
     * 行集为空也返 Bundle（hit 在=词属手选，空词终态而非落自动链——web
     * applyExternalLyricHit applied 空行同口径）；空行结果不落 bundleCache
     * 属既有口径（下次 fetch 重打读口，与 web 每次 loadLyrics 现查一致）。
     */
    private suspend fun manualBundle(track: Track): Bundle? {
        val hit = manualHitOrNull(track.id) ?: return null
        val lrc = hit.lrc?.takeIf { it.isNotBlank() }
        val owner = hit.extId?.takeIf { it.isNotBlank() } ?: track.id
        var synced = hit.synced
        var lines = if (synced) {
            LrcParser.parse(lrc).map { LyricLine(it.timeMs, it.text) }
        } else {
            emptyList()
        }
        if (lines.isEmpty()) {
            synced = false
            lines = plainTextLines(hit.plain?.takeIf { it.isNotBlank() } ?: lrc)
        }
        return Bundle(
            result = LyricsResult(
                lines = lines,
                synced = synced,
                source = hit.source,
                extId = hit.extId,
                ownerId = owner,
            ),
            raw = lrc ?: hit.plain?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * `GET /lyric/candidates`：三路外源宽检候选池（服务端摘尽标题/艺人/时长
     * 硬滤——人眼终审看全池）。检索喂料与词载链同一份口径（[lyricSearchFeedOf]：
     * provider 原标题/频道名优先，ar 斜杠兜底——不用 "未知艺术家" 哨兵）；
     * track 无时长元数据（durationMs≤0）不捎 duration 参——服务端对非法/
     * 缺省归一 null。失败（网络/超时/业务码）归一 emptyList——本层不区分
     * 「池空」与「检索故障」（UI 契约）；CE 照常外抛。
     */
    suspend fun manualLyricCandidates(track: Track): List<LyricCandidate> {
        val feed = lyricSearchFeedOf(track)
        return runCatching {
            apiCall(json) {
                api.lyricCandidates(
                    id = track.id,
                    title = feed.title,
                    artist = feed.artist,
                    durationSec = feed.durationSec.takeIf { it > 0 },
                )
            }.takeIf { it.code == 200 }?.candidates
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
            .orEmpty()
    }

    /**
     * 当前手选绑定读口（picker 开屏态/「恢复自动匹配」显隐依据）：未绑/读失败
     * 归 null（[manualHitOrNull] 归一口径）。
     */
    suspend fun manualLyricBinding(track: Track): ManualLyricHit? = manualHitOrNull(track.id)

    /**
     * 「该曲有手选绑定」会话探针——`manualOwners` 键存在即判有绑。歌词屏
     * `load()` 的 UGC 自动首配闸用：手选**纯文本**词的 UGC 曲 lines 全 -1
     * 哨兵，无本闸会被误判成「未绑外源全灭」误触 `POST /match/retry`（非
     * 自愿打写口 + 烧本会话唯一 rematch 槽）。消费窗可靠：本探针被消费时
     * `manualHitOrNull` 刚跑过（bundle 链顶读口先于结果落屏），命中已落账。
     * 反向不保证——读口未跑的冷启窗/瞬态故障窗缺席可能是服务端仍有绑；
     * 漏判方向安全（仅退回既有 rematch 行为，不反向误伤）。
     */
    fun hasManualBinding(trackId: String): Boolean = manualOwners.containsKey(trackId)

    /**
     * `POST /lyric/manual`：点名绑定——服务端按 extId 重取词文整行落库；
     * `candidate.token` 原样回传（kugou accesskey 是 download 唯一取词凭证）。
     * 成功（code 200）：属主提示落账 + 本曲 bundle 缓存作废 + bindingEvents
     * 发射（歌词屏热重载走手选词——与 rematchUnbound 命中同套收口）。
     * 失败（404 词源失效/429 写桶限流/网络异常）归 false——分诊文案留 UI；
     * 失败不作废缓存不发事件。
     */
    suspend fun pickManualLyric(track: Track, candidate: LyricCandidate): Boolean {
        val extId = candidate.extId.takeIf { it.isNotBlank() } ?: return false
        val gen = sessionGen.load()
        val resp = runCatching {
            apiCall(json) {
                api.bindManualLyric(
                    LyricManualPickBody(id = track.id, extId = extId, token = candidate.token),
                )
            }
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
        // code==200 即绑定已落库——hit 缺席（契约漂移）不挡收口：属主提示
        // 回退 extId，缓存作废+事件照常（服务端态已变，界面不能停在旧词）
        if (resp?.code != 200) return false
        val committed = bundleInvalidationLock.withLock {
            if (sessionGen.load() != gen) return@withLock false
            manualMutationGen.incrementAndFetch()
            manualOwners[track.id] =
                resp.resolvedHit?.extId?.takeIf { it.isNotBlank() } ?: extId
            bundleInvalidateLocked(track.id)
            true
        }
        if (!committed) return true
        _bindingEvents.tryEmit(track.id)
        return true
    }

    /**
     * `DELETE /lyric/manual`：解绑恢复自动级联（服务端幂等 200——没绑过也回
     * 200，「目标状态=无绑定」已达成）。成功同 pick 口径收口（除提示账 +
     * 作废缓存 + 发事件）；失败归 false 不动本地态。
     */
    suspend fun unbindManualLyric(track: Track): Boolean {
        val gen = sessionGen.load()
        val ok = runCatching {
            apiCall(json) { api.unbindManualLyric(track.id) }.code == 200
        }.getOrElse { e -> if (e is CancellationException) throw e else false }
        if (!ok) return false
        val committed = bundleInvalidationLock.withLock {
            if (sessionGen.load() != gen) return@withLock false
            manualMutationGen.incrementAndFetch()
            manualOwners.remove(track.id)
            bundleInvalidateLocked(track.id)
            true
        }
        if (!committed) return true
        _bindingEvents.tryEmit(track.id)
        return true
    }

    // ── AI 译文（A3，对齐 web usePlayer.postProcessLyrics ②号步）──

    /**
     * 会话级 AI 开关探针：成功才记忆——探针失败（网络/404）下轮重探。
     * `AtomicReference` 承载原 `@Volatile var` 同序可见性（JVM 同源实现）。
     */
    private val aiEnabledCache = AtomicReference<Boolean?>(null)

    suspend fun aiEnabled(): Boolean {
        aiEnabledCache.load()?.let { return it }
        val gen = sessionGen.load()
        val enabled = try {
            api.aiStatus().takeIf { it.code == 200 }?.enabled
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } ?: return false
        bundleInvalidationLock.withLock {
            if (sessionGen.load() == gen) aiEnabledCache.store(enabled)
        }
        return enabled
    }

    /** 译文会话记忆：含 null 负结果（skip/already-zh/无词不重打）；请求异常不落缓存 */
    private val translationCache = LruCacheMap<String?>(TRANSLATION_CACHE_CAP)
    private val translationInflight = PlatformConcurrentMap<String, CompletableDeferred<String?>>()

    /**
     * `POST /ai/lyric-translate`：返回已带原时间戳的译文 LRC 文本；
     * null = 无译文/already-zh/无词等 skip 语义。翻译最坏 ~150s（readTimeout 已覆写 240s）。
     * 带在途去重，防切歌折返或同 lyricId 并发触发重复 LLM 调用。
     */
    suspend fun lyricTranslation(lyricId: String): String? {
        while (true) {
            val cached = bundleInvalidationLock.withLock {
                if (translationCache.containsKey(lyricId)) {
                    true to translationCache.get(lyricId)
                } else {
                    false to null
                }
            }
            if (cached.first) return cached.second
            val mine = CompletableDeferred<String?>()
            val existing = translationInflight.putIfAbsent(lyricId, mine)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (_: Throwable) {
                    coroutineContext.ensureActive()
                    translationInflight.remove(lyricId, existing)
                    continue
                }
            }
            val gen = sessionGen.load()
            try {
                val resp = try {
                    api.aiLyricTranslate(AiLyricTranslateBody(lyricId))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }?.takeIf { it.code == 200 }
                if (resp == null) {
                    translationInflight.remove(lyricId, mine)
                    // 正常请求失败（非取消/非换服失效）以 null 收口，避免所有并发等待者误当失效重发重复 LLM 请求
                    mine.complete(null)
                    return null
                }
                val t = resp.tlyric?.takeIf { it.isNotBlank() }
                bundleInvalidationLock.withLock {
                    if (sessionGen.load() == gen && translationInflight.remove(lyricId, mine)) {
                        translationCache.put(lyricId, t)
                    }
                }
                mine.complete(t)
                return t
            } catch (e: Throwable) {
                translationInflight.remove(lyricId, mine)
                mine.completeExceptionally(e)
                throw e
            }
        }
    }

    /**
     * 换服迁移（`ServerSwitchJanitor.migrate`，S3-4）：递增 sessionGen 并清全部会话缓存，
     * 同时在 `bundleInvalidationLock` 下摘除并作废全部在途 `bundleInflight`，防止切服前
     * 在途请求返回后把旧服歌词/开关态回写进新服缓存。
     */
    fun clearSessionCaches() {
        bundleInvalidationLock.withLock {
            sessionGen.incrementAndFetch()
            manualMutationGen.incrementAndFetch()
            val inflight = bundleInflight.values.toList()
            bundleInflight.clear()
            inflight.forEach { it.completeExceptionally(StaleBundleException()) }
            val transInflight = translationInflight.values.toList()
            translationInflight.clear()
            transInflight.forEach { it.completeExceptionally(StaleBundleException()) }
            aiEnabledCache.store(null)
            translationCache.clear()
            bundleCache.clear()
            bindingCache.clear()
            hydrateTried.clear()
            rematchTried.clear()
            manualOwners.clear()
        }
    }

    /**
     * 可翻译 lyric id：`/lyric/external` 返回的 extId（ytm_/lrclib_/kugou_）优先；
     * 其次 `qq_<mid>`——携 qq 凭据的曲（含数字 id）词源实际走 /qq/lyric，数字 id
     * 不是该词的合法 lyric id；再次绑定词源 neteaseId（UGC 曲水合/首配落账——
     * 绑上的网易官方词译文键挂绑定 id，web lyricId 同口径）；
     * 再次网易云数字 / `qq_` 形态 track.id；其余（yt_/bv_/file_ 等）null。
     */
    fun translatableLyricId(track: Track, result: LyricsResult): String? {
        result.extId?.takeIf { EXT_LYRIC_ID_RE.containsMatchIn(it) }?.let { return it }
        track.qq?.mid?.let { return "qq_$it" }
        effectiveNeteaseId(track)?.let { return it }
        return track.id.takeIf { NETEASE_ID_RE.matches(it) || QQ_TRACK_ID_RE.matches(it) }
    }

    // ── 内部 ──

    /** (展示结果, 词源原文) 双产物——fetch/rawLrc 共用一条链避免重复请求 */
    private class Bundle(val result: LyricsResult, val raw: String?)

    /** 本地工件探测双产物：(展示结果, 工件原文)——原文携回供 Bundle.raw（§11.3） */
    private class LocalHit(val result: LyricsResult, val text: String)

    /**
     * O(1) 单锁访问序 LRU 缓存（由 [bundleInvalidationLock] 统一保护），
     * 取代原先每读必全表拷贝的 `AtomicReference<Map>` CAS。
     */
    private class LruCacheMap<V>(private val capacity: Int) {
        private val map = LinkedHashMap<String, V>()

        fun containsKey(key: String): Boolean = map.containsKey(key)

        fun peek(key: String): V? = map[key]

        fun get(key: String): V? {
            if (!map.containsKey(key)) return null
            val v = map.remove(key)
            @Suppress("UNCHECKED_CAST")
            val typed = v as V
            map[key] = typed
            return typed
        }

        fun put(key: String, value: V) {
            map.remove(key)
            map[key] = value
            if (map.size > capacity) {
                map.keys.firstOrNull()?.let(map::remove)
            }
        }

        fun remove(key: String) {
            map.remove(key)
        }

        fun clear() {
            map.clear()
        }
    }

    // ── A2 bundle 级缓存（LRU access-order cap 48）+ 在途去重 ──

    private val bundleCache = LruCacheMap<Bundle>(BUNDLE_CACHE_CAP)
    private val bundleInflight = PlatformConcurrentMap<String, CompletableDeferred<Bundle>>()

    private fun bundleCachePeek(id: String): Bundle? =
        bundleInvalidationLock.withLock { bundleCache.peek(id) }

    private fun bundleCacheGet(id: String): Bundle? =
        bundleInvalidationLock.withLock { bundleCache.get(id) }

    private fun bundleCachePut(id: String, b: Bundle) =
        bundleInvalidationLock.withLock { bundleCache.put(id, b) }

    /**
     * 在途 leader 被写口摘牌的信号：pick/unbind/rematchUnbound 作废旧词时以此
     * 异常完成在途 deferred——`bundleCached` follower 的 `await` 捕到后走既有
     *「摘败将 deferred → continue 自领 leader 重查」路径，不吃被摘牌 leader
     * 回的陈果。
     */
    private class StaleBundleException : Exception()

    /**
     * inflight 摘除与本曲 bundleCache 摘除的互斥锁（`bundleCached` 收尾的落缓存
     * 闸与 [bundleInvalidate] 两侧临界区必须互斥）：若无互斥，leader「登记仍属
     * 自己 → 落缓存」与 invalidate「摘登记 → 摘缓存」交错——已摘牌 leader 的
     * 陈果会在缓存摘除**之后**回写固化（fetch 在飞时 pick 的「绑定整会话不生
     * 效」竞态，外源级联 80s socket 窗把在飞概率放得很大）。临界区仅纳秒级
     * map 读写，PlatformLock（JVM ReentrantLock / iOS NSLock）足够，不引挂起锁。
     */
    private val bundleInvalidationLock = PlatformLock()

    /**
     * 写口作废本曲词 bundle（pick/unbind/rematchUnbound 成功收口共用）：摘
     * inflight 登记（在途 deferred 携 [StaleBundleException] 令在途 follower
     * 转自领重查而非吃陈果）+ 摘缓存。与 leader 收尾闸同锁互斥——先行序对
     * 两侧皆安全（摘牌先于闸判定则闸 false 不落；后于闸判定则本处缓存摘除
     * 抹掉刚写入的陈果）。
     */
    private fun bundleInvalidate(trackId: String) {
        bundleInvalidationLock.withLock {
            bundleInvalidateLocked(trackId)
        }
    }

    private fun bundleInvalidateLocked(trackId: String) {
        bundleInflight.remove(trackId)?.completeExceptionally(StaleBundleException())
        bundleCache.remove(trackId)
    }

    /**
     * 同 `track.id` 重复取词直接命中缓存；并发首个未完成时后入者 await 同一结果。
     * **不缓存空行结果**——`Empty` 与 `lines` 为空的退化态（external synced=false
     * 空行 / local 空白工件，≠ Empty 故不能拿 `!= Empty` 判定）同样不落 LRU：
     * 级联截断 miss 可自愈（重查时服务端自带 pos 6h/neg 10min 缓存）。
     * follower 重试循环：leader 取消/异常不传染——await 失败摘掉败将 deferred，
     * 回到 putIfAbsent 竞争自领 leader（收敛由竞争天然保证）。
     * 写口摘牌（pick/unbind/rematchUnbound 经 [bundleInvalidate]）：在途 deferred
     * 被携 [StaleBundleException] 完成——await 它的 follower 同走摘败将路径
     * 自领重查；被摘牌 leader 自身仍正常收尾，结果回其调用方（请求时刻语义），
     * 但落缓存闸挡下陈果固化。
     *
     * N-k 会话级取舍记档①：已缓的**在线**词在本会话不回溯本地——曲目
     * 下载完成 `.lrc` 工件落盘后，若 bundleCache 已持在线结果，本进程期
     * 内仍服务在线词（LRU 逐出/进程重启后才切本地优先）。反之亦然：
     * 已缓本地词期间 `.lrc` 工件被外删/换源，同会话不回流在线链。
     */
    private suspend fun bundleCached(track: Track): Bundle {
        while (true) {
            bundleCacheGet(track.id)?.let { return it }
            val mine = CompletableDeferred<Bundle>()
            val existing = bundleInflight.putIfAbsent(track.id, mine)
            if (existing != null) {
                val b = try {
                    existing.await()
                } catch (e: Throwable) {
                    // 自身协程已取消时此 CE 为自己所抛——直接外抛不装死重试
                    //（否则 file_ 等无挂起点路径会在取消态原地空转）
                    coroutineContext.ensureActive()
                    bundleInflight.remove(track.id, existing)
                    null
                }
                if (b != null) return b
                continue
            }
            try {
                val b = bundle(track)
                if (b.result.lines.isNotEmpty()) {
                    // 摘牌闸（与 bundleInvalidate 同锁互斥成原子段）：登记仍属
                    // 本 leader 才落缓存——写口作废期间完成的在飞本趟是陈果，
                    // 闸 false 丢弃不写；摘牌若后于本段，invalidate 的缓存摘除
                    // 会把刚写入的陈果抹掉。先于 complete 落缓存——deferred
                    // 完成点之后到达者直接走缓存
                    bundleInvalidationLock.withLock {
                        if (bundleInflight.remove(track.id, mine)) {
                            bundleCachePut(track.id, b)
                        }
                    }
                }
                mine.complete(b)
                return b
            } catch (e: Throwable) {
                mine.completeExceptionally(e)
                throw e
            } finally {
                bundleInflight.remove(track.id, mine)
            }
        }
    }

    private suspend fun bundle(track: Track): Bundle {
        // When the server is known unreachable and a usable local .lrc sidecar is already on disk,
        // return it immediately instead of blocking up to 10s/30s on GET /lyric/manual.
        var preloadedLocal: LocalHit? = null
        if (!isServerReachable()) {
            val local = localResult(track.id)
            if (local.result.lines.isNotEmpty()) return Bundle(local.result, raw = local.text)
            preloadedLocal = local
        }
        // 手选绑定覆盖层置顶（web loadLyrics 手动支 + file-downloader:1143 同
        // 口径）：song_lyric_manual 有行即终态，压过 file_ 工件/本地词/QQ/网易/
        // 外源级联全部自动词源；未绑 404/读故障归 null 放行——覆盖层永不锁死
        // 主链。id 形态闸在服务端（SONG_ID_RES），本地不预判防双源漂移——
        // 非法 id 的 400 与未绑同归 null
        manualBundle(track)?.let { return it }
        // file_ 走既有 localBundle（本地命中即返；退化才落服务端歌词工件兜底一跳）
        if (FILE_TRACK_ID_RE.matches(track.id)) return localBundle(track.id, preloadedLocal)
        // S8 本地优先：非 file_ 已下载曲的 `.lrc` 工件先于一切网络分支
        // （离线/省流正确性；qq_/数字/UGC 同口径）。与 file_ 本地命中同语义——
        // 有词行才算命中；退化/空白工件不算，落回在线链；命中时 raw 携工件
        // 原文（§11.3 三件式取词源原文——合并形态工件原文，非未合并主词）
        // N-k 会话级取舍记档②：本地词命中是永久遮蔽——`.lrc` 工件存续期间
        // 服务端歌词修正（官方换源/时间轴修补）不可达 UI；工件被删/退化
        // （无词行）才回流在线链。重下曲目（行删后 enqueue）会重置工件，
        // 但同 id 在线结果若已入 bundleCache 仍按 ① 不回溯。
        // raw 携回工件原文（§11.3 三件式落盘取词源原文不再恒 null）
        val local = preloadedLocal ?: localResult(track.id)
        if (local.result.lines.isNotEmpty()) return Bundle(local.result, raw = local.text)
        return when {
            track.qq != null || QQ_TRACK_ID_RE.matches(track.id) -> qqBundle(track)
            else -> neteaseBundle(track)
        }
    }

    /**
     * file_ 词链：本地工件命中（有词行）即返——离线正确性 + 已下载工件优先，不打网络；
     * 本地缺失/退化（无词行）→ 服务端歌词工件兜底一跳（对齐 web usePlayer 按需取
     * `{base}/downloads/songs/{id}/file?playlistId=local_uploads&kind=lyrics`）。
     * 兜底 404/异常/空白原文归一回本地退化结果，不再级联外链。
     */
    private suspend fun localBundle(trackId: String, preloadedLocal: LocalHit? = null): Bundle {
        val local = preloadedLocal ?: localResult(trackId)
        // raw 携回工件原文——file_ 词源即该工件本身（§11.3 rawLrc 不再恒 null）
        if (local.result.lines.isNotEmpty()) return Bundle(local.result, raw = local.text)
        // 挂起调用的 runCatching 须放行 CE：吞掉会让 inflight deferred 携空 bundle
        // 正常完成 → await 的 follower 吃瞬态空结果，而非摘牌自领重试（bundleCached 契约）
        val text = runCatching {
            api.fileSongArtifact(trackId, "local_uploads", "lyrics")
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
            ?.takeIf { it.isNotBlank() } ?: return Bundle(local.result, raw = null)
        // 远端原文与本地工件同口径解析：合并 LRC 折叠（同戳附属行归
        // translation/romaji 槽——kind=lyrics 工件原文透传：服务端对上传件
        // verbatim 存储、下载器自产工件为 mergeLrcText 合并形态，parseMergedLrc
        // 两形通吃；平铺解析会把译文/罗马音渲染成独立行交错错位）；无轴 → -1 哨兵行
        val parsed = parseMergedLrc(text)
        val result = when {
            parsed.isNotEmpty() -> LyricsResult(
                lines = parsed,
                synced = true,
                source = SOURCE_LOCAL,
                ownerId = trackId,
            )
            else -> {
                val plain = plainTextLines(text)
                if (plain.isEmpty()) return Bundle(local.result, raw = null)
                LyricsResult(
                    lines = plain,
                    synced = false,
                    source = SOURCE_LOCAL,
                    ownerId = trackId,
                )
            }
        }
        // raw 携回工件原文——file_ 词源即该工件本身（§11.3 rawLrc 不再恒 null）
        return Bundle(result, raw = text)
    }

    private suspend fun localResult(trackId: String): LocalHit {
        val file = downloads.lyricsFile(trackId) ?: return LocalHit(LyricsResult.Empty, "")
        // 磁盘读取与合并 LRC 正则解析切离主线程，并对本地文件设 2MiB 安全上限防 OOM/ANR
        val text = withContext(platformIoDispatcher) {
            runCatching {
                val len = file.diskLength() ?: 0L
                if (len > MAX_LOCAL_LRC_BYTES) null else platformReadText(file)
            }.getOrNull()
        } ?: return LocalHit(LyricsResult.Empty, "")
        val parsed = withContext(platformIoDispatcher) { parseMergedLrc(text) }
        val result = if (parsed.isNotEmpty()) {
            LyricsResult(
                lines = parsed,
                synced = true,
                source = SOURCE_LOCAL,
                ownerId = trackId,
            )
        } else {
            LyricsResult(
                lines = plainTextLines(text),
                synced = false,
                source = SOURCE_LOCAL,
                ownerId = trackId,
            )
        }
        return LocalHit(result, text)
    }

    private suspend fun qqBundle(track: Track): Bundle {
        val mid = track.qq?.mid
            ?: QQ_TRACK_ID_RE.find(track.id)?.groupValues?.get(1)
            ?: return Bundle(LyricsResult.Empty, null)
        // /qq/lyric 为两段路径——借动态代理通道直达（encoded Path 保留 '/'），不走白名单校验
        val resp = runCatching {
            apiCall(json) { api.neteaseApi("qq/lyric", mapOf("mid" to mid)) }
                .unwrap200("qq/lyric")
                .let { json.decodeFromJsonElement<QqLyricResponse>(it) }
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
            ?: return Bundle(LyricsResult.Empty, null)

        val primary = LrcParser.parse(resp.lyric)
        if (primary.isEmpty()) return Bundle(LyricsResult.Empty, null)
        val trans = LrcParser.parse(resp.trans, fallbackOffsetMs = LrcParser.offsetMs(resp.lyric))
        return Bundle(
            result = LyricsResult(
                lines = mergeTranslations(primary, trans),
                synced = true,
                source = SOURCE_QQ,
                ownerId = "qq_$mid",
            ),
            raw = resp.lyric,
        )
    }

    private suspend fun neteaseBundle(track: Track): Bundle {
        // A1 + 绑定词源支：yt_/bv_ 等非数字 id 裸打 /lyric 必 400——但先过绑定态
        // 水合（UGC 形闸在 hydrate 内）：服务端 song_match 可能已有正绑（别会话/
        // 服务端侧写入不回推本地），命中则按绑定 id 走官方词支（web lyricId 口径）
        val boundId = if (NETEASE_ID_RE.matches(track.id)) null else {
            hydrateMatchBinding(track)
            effectiveNeteaseId(track)
        }
        val lyricSourceId = if (NETEASE_ID_RE.matches(track.id)) track.id else boundId
        val resp = lyricSourceId?.let { id ->
            runCatching { music.lyric(id) }
                .getOrElse { e -> if (e is CancellationException) throw e else null }
        }
        // F4：nolyric/uncollected 旗标与纯占位词一律归缺词落 external 级联
        //（web getLyrics 经共享层 neteaseLyricBody 同口径）；占位主词不透
        // tlyric——「纯音乐」的翻译层没有语义，透下去会被当成真词稿
        val body = resp?.let {
            neteaseLyricBody(it.nolyric, it.uncollected, it.lrc?.lyric, it.tlyric?.lyric)
        }
        val lrcText = body?.first?.takeIf { it.isNotEmpty() }
        val primary = LrcParser.parse(lrcText)
        if (primary.isNotEmpty()) {
            val offset = LrcParser.offsetMs(lrcText)
            return Bundle(
                result = LyricsResult(
                    lines = mergeLyrics(
                        primary = primary,
                        trans = LrcParser.parse(body?.second, fallbackOffsetMs = offset),
                        roma = LrcParser.parse(resp?.romalrc?.lyric, fallbackOffsetMs = offset),
                    ),
                    synced = true,
                    source = SOURCE_NETEASE,
                    ownerId = lyricSourceId,
                ),
                raw = lrcText,
            )
        }

        // 级联：外部歌词（404/异常由包装层归一 null）——检索喂料走 provider 原
        // 标题/频道名（绑定曲 name 可能是网易云匹配名；ar 空时 artist 须为空串，
        // artistsText 的 "未知艺术家" 哨兵会被服务端 artistHit 硬滤成全灭 404）
        val feed = lyricSearchFeedOf(track)
        val ext = runCatching {
            apiCall(json) {
                api.externalLyric(
                    id = track.id,
                    title = feed.title,
                    artist = feed.artist,
                    durationSec = feed.durationSec,
                )
            }.takeIf { it.code == 200 }
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
            ?: return Bundle(LyricsResult.Empty, null)

        val extParsed = LrcParser.parse(ext.lrc)
        return when {
            ext.synced == false -> {
                val plainText = ext.plain?.takeIf { it.isNotBlank() } ?: ext.lrc
                val plainLines = plainTextLines(plainText)
                if (plainLines.isEmpty()) {
                    Bundle(LyricsResult.Empty, null)
                } else {
                    Bundle(
                        result = LyricsResult(
                            lines = plainLines,
                            synced = false,
                            source = ext.source,
                            extId = ext.extId,
                            ownerId = ext.extId,
                        ),
                        raw = plainText,
                    )
                }
            }
            extParsed.isNotEmpty() -> Bundle(
                result = LyricsResult(
                    lines = extParsed.map { LyricLine(it.timeMs, it.text) },
                    synced = true,
                    source = ext.source,
                    extId = ext.extId,
                    ownerId = ext.extId,
                ),
                raw = ext.lrc,
            )
            !ext.plain.isNullOrBlank() -> Bundle(
                result = LyricsResult(
                    lines = plainTextLines(ext.plain),
                    synced = false,
                    source = ext.source,
                    extId = ext.extId,
                    ownerId = ext.extId,
                ),
                raw = ext.plain,
            )
            else -> {
                val plainText = ext.plain?.takeIf { it.isNotBlank() } ?: ext.lrc
                val plainLines = plainTextLines(plainText)
                if (plainLines.isEmpty()) {
                    Bundle(LyricsResult.Empty, null)
                } else {
                    Bundle(
                        result = LyricsResult(
                            lines = plainLines,
                            synced = false,
                            source = ext.source,
                            extId = ext.extId,
                            ownerId = ext.extId,
                        ),
                        raw = plainText,
                    )
                }
            }
        }
    }

    companion object {
        const val SOURCE_LOCAL = "local"
        private const val MAX_LOCAL_LRC_BYTES = 2L * 1024 * 1024
        const val SOURCE_QQ = "qq"
        const val SOURCE_NETEASE = "lyric"

        /** A2 歌词 bundle LRU 上限（歌词屏切换来回重访命中） */
        private const val BUNDLE_CACHE_CAP = 48
        private const val TRANSLATION_CACHE_CAP = 64

        /** `/ai/lyric-translate` 可接受的 extId 前缀（服务端契约） */
        private val EXT_LYRIC_ID_RE = Regex("^(ytm|lrclib|kugou)_")
    }
}

// ── UGC 检索喂料 / 形闸纯逻辑（JVM 可测，§15）──

/** 外源级联/匹配链检索喂料（web `lyricSearchFeed` 契约） */
internal data class LyricSearchFeed(
    val title: String,
    val artist: String,
    val durationSec: Long,
)

/**
 * `lyricSearchFeedOf`：provider 原标题/频道名优先——绑定曲 `name` 可能是网易云
 * 匹配名而非原曲名；`ar` 空时 artist 为空串（`joinToString` 天然空），绝不用
 * `artistsText` 的 "未知艺术家" 哨兵——服务端 artistHit 硬滤（AI 关时）会拿哨兵
 * 当真实艺人名滤完全部候选（UGC 曲 ar 恒空 → 恒 404）。
 */
internal fun lyricSearchFeedOf(track: Track): LyricSearchFeed = LyricSearchFeed(
    title = track.youtube?.title?.takeIf { it.isNotBlank() }
        ?: track.bilibili?.title?.takeIf { it.isNotBlank() }
        ?: track.name,
    artist = track.youtube?.author?.takeIf { it.isNotBlank() }
        ?: track.bilibili?.author?.takeIf { it.isNotBlank() }
        ?: track.ar.mapNotNull { it.name }.joinToString("/"),
    // web lyricSearchFeed `Math.round(durationMs / 1000)` 同口径——亚秒四舍五入非截断
    //（kotlin.math.roundToLong 同 ties→+∞ 口径；Math 是 JVM-only 符号）
    durationSec = (track.durationMs / 1000.0).roundToLong(),
)

/**
 * UGC 外源曲形闸（web `isUgcExternalTrack` 同口径）：provider 对象或裸
 * `bv_`/`yt_` id 任一命中——老持久化行可能只剩 id 形态。
 * `qq_`/`file_`/数字 id 不在此列（qq 有自家权威词源不进匹配链）。
 */
internal fun isUgcTrack(track: Track): Boolean =
    track.bilibili != null || track.youtube != null ||
        BV_TRACK_ID_RE.matches(track.id) || YT_TRACK_ID_RE.matches(track.id)
