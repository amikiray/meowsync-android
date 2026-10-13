package app.meowsync.core.lyrics

import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.model.AiLyricTranslateBody
import app.meowsync.core.model.QqLyricResponse
import app.meowsync.core.model.SongMetaBody
import app.meowsync.core.model.Track
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.network.apiCall
import app.meowsync.core.network.unwrap200
import app.meowsync.core.util.FILE_TRACK_ID_RE
import app.meowsync.core.util.NETEASE_ID_RE
import app.meowsync.core.util.QQ_TRACK_ID_RE
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement

/** §10.3 歌词结果：`synced=false` 时 `lines` 为纯文本行（timeMs=-1 哨兵） */
data class LyricsResult(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val source: String? = null,
    val extId: String? = null,
) {
    companion object {
        val Empty = LyricsResult(emptyList(), synced = false)
    }
}

/**
 * §10.3 取词链：
 * - `file_`：本地下载歌词工件（`.lrc`/`txt` 原文）命中即返；缺失/退化 →
 *   服务端 `kind=lyrics` 工件兜底一跳（对齐 web usePlayer 按需取词）
 * - `qq`：`GET /qq/lyric?mid=`（服务端已解 base64）→ lyric+trans 合并
 * - 网易云数字 id：`/lyric`（lrc+tlyric+romalrc，tlyric/romalrc 缺 offset 用主词兜底）→
 *   空/无时间戳行 → `/lyric/external`（404/异常归一）→ `Empty`
 * - 非数字 id（`yt_`/`bv_` 等）：服务端 `/lyric` 必 400——跳过必败一跳直走 external
 *
 * AI 译文后处理（A3）：`aiEnabled` 探针 + `lyricTranslation` 取 `/ai/lyric-translate`
 * 译文 LRC（均会话级记忆，200 响应含 null 负结果）；±0.5s 时间窗附着回写由
 * ViewModel postProcess 完成，译文 `[offset:]` 缺失时用主词 offset 兜底。
 *
 * `rawLrc` 返回未合并的主 LRC 原文——下载三件式工件落盘用（§11.3 步骤 4）。
 * `song-meta` 校准：正值 = 歌词提前显示（`displayTime = positionMs + offsetMs`）。
 */
@Singleton
class LyricsRepository @Inject constructor(
    private val api: MeowSyncApi,
    private val music: MusicRepository,
    private val downloads: LocalFileLocator,
    private val json: Json,
) {

    suspend fun fetch(track: Track): LyricsResult = bundleCached(track).result

    /** §11.3 主 LRC 原文（`file_` 本地工件命中无需另取返 null；远端工件兜底命中时携回原文） */
    suspend fun rawLrc(track: Track): String? = bundleCached(track).raw

    // ── song-meta 偏移校准（§4.10，歌词屏可选挂载）──

    suspend fun lyricOffsetMs(songId: String): Int =
        runCatching { api.songMeta(songId) }
            .getOrNull()?.takeIf { it.code == 200 }?.offsetMs ?: 0

    suspend fun setLyricOffsetMs(songId: String, offsetMs: Int): Boolean =
        runCatching {
            api.putSongMeta(songId, SongMetaBody(offsetMs.coerceIn(-300_000, 300_000))).code == 200
        }.getOrDefault(false)

    // ── AI 译文（A3，对齐 web usePlayer.postProcessLyrics ②号步）──

    /** 会话级 AI 开关探针：成功才记忆——探针失败（网络/404）下轮重探 */
    @Volatile
    private var aiEnabledCache: Boolean? = null

    suspend fun aiEnabled(): Boolean =
        aiEnabledCache ?: runCatching { api.aiStatus() }
            .getOrNull()
            ?.takeIf { it.code == 200 }
            ?.enabled
            ?.also { aiEnabledCache = it }
            ?: false

    /** 译文会话记忆：含 null 负结果（skip/already-zh/无词不重打）；请求异常不落缓存 */
    private val translationCache = HashMap<String, String?>()

    /**
     * `POST /ai/lyric-translate`：返回已带原时间戳的译文 LRC 文本；
     * null = 无译文/already-zh/无词等 skip 语义。翻译最坏 ~150s（readTimeout 已覆写 240s）。
     * 请求异常/code!=200 → 不落缓存（下轮可重试）；200 响应缓存 tlyric 归一值（含 null 负结果）。
     */
    suspend fun lyricTranslation(lyricId: String): String? {
        synchronized(translationCache) {
            if (translationCache.containsKey(lyricId)) return translationCache[lyricId]
        }
        val resp = runCatching { api.aiLyricTranslate(AiLyricTranslateBody(lyricId)) }
            .getOrNull()?.takeIf { it.code == 200 } ?: return null
        val t = resp.tlyric?.takeIf { it.isNotBlank() }
        synchronized(translationCache) { translationCache[lyricId] = t }
        return t
    }

    /**
     * 换服迁移（`ServerSwitchJanitor.migrate`，S3-4）：清裸 trackId/lyricId
     * 键的会话缓存——AI 开关探针态、译文记忆、词 bundle 全是向旧服取到的
     * 结果，跨服裸奔会把 A 服词源/开关态带进 B 服。`bundleInflight` 不动：
     * 在飞 deferred 完成即自摘，跟随后进者拿到旧结果属可容窗口。
     */
    fun clearSessionCaches() {
        aiEnabledCache = null
        synchronized(translationCache) { translationCache.clear() }
        synchronized(bundleCache) { bundleCache.clear() }
    }

    /**
     * 可翻译 lyric id：`/lyric/external` 返回的 extId（ytm_/lrclib_/kugou_）优先；
     * 其次 `qq_<mid>`——携 qq 凭据的曲（含数字 id）词源实际走 /qq/lyric，数字 id
     * 不是该词的合法 lyric id；再次网易云数字 / `qq_` 形态 track.id；
     * 其余（yt_/bv_/file_ 等）null。
     */
    fun translatableLyricId(track: Track, result: LyricsResult): String? {
        result.extId?.takeIf { EXT_LYRIC_ID_RE.containsMatchIn(it) }?.let { return it }
        track.qq?.mid?.let { return "qq_$it" }
        return track.id.takeIf { NETEASE_ID_RE.matches(it) || QQ_TRACK_ID_RE.matches(it) }
    }

    // ── 内部 ──

    /** (展示结果, 主词原文) 双产物——fetch/rawLrc 共用一条链避免重复请求 */
    private class Bundle(val result: LyricsResult, val raw: String?)

    // ── A2 bundle 级缓存（LRU access-order cap 48）+ 在途去重 ──

    private val bundleCache = object : LinkedHashMap<String, Bundle>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bundle>): Boolean =
            size > BUNDLE_CACHE_CAP
    }
    private val bundleInflight = ConcurrentHashMap<String, CompletableDeferred<Bundle>>()

    /**
     * 同 `track.id` 重复取词直接命中缓存；并发首个未完成时后入者 await 同一结果。
     * **不缓存空行结果**——`Empty` 与 `lines` 为空的退化态（external synced=false
     * 空行 / local 空白工件，≠ Empty 故不能拿 `!= Empty` 判定）同样不落 LRU：
     * 级联截断 miss 可自愈（重查时服务端自带 pos 6h/neg 10min 缓存）。
     * follower 重试循环：leader 取消/异常不传染——await 失败摘掉败将 deferred，
     * 回到 putIfAbsent 竞争自领 leader（收敛由竞争天然保证）。
     */
    private suspend fun bundleCached(track: Track): Bundle {
        synchronized(bundleCache) { bundleCache[track.id] }?.let { return it }
        while (true) {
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
                    // 先于 complete 落缓存——deferred 完成点之后到达者直接走缓存
                    synchronized(bundleCache) { bundleCache[track.id] = b }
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

    private suspend fun bundle(track: Track): Bundle = when {
        FILE_TRACK_ID_RE.matches(track.id) -> localBundle(track.id)
        track.qq != null || QQ_TRACK_ID_RE.matches(track.id) -> qqBundle(track)
        else -> neteaseBundle(track)
    }

    /**
     * file_ 词链：本地工件命中（有词行）即返——离线正确性 + 已下载工件优先，不打网络；
     * 本地缺失/退化（无词行）→ 服务端歌词工件兜底一跳（对齐 web usePlayer 按需取
     * `{base}/downloads/songs/{id}/file?playlistId=local_uploads&kind=lyrics`）。
     * 兜底 404/异常/空白原文归一回本地退化结果，不再级联外链。
     */
    private suspend fun localBundle(trackId: String): Bundle {
        val local = localResult(trackId)
        if (local.lines.isNotEmpty()) return Bundle(local, raw = null)
        // 挂起调用的 runCatching 须放行 CE：吞掉会让 inflight deferred 携空 bundle
        // 正常完成 → await 的 follower 吃瞬态空结果，而非摘牌自领重试（bundleCached 契约）
        val text = runCatching {
            api.fileSongArtifact(trackId, "local_uploads", "lyrics").string()
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
            ?.takeIf { it.isNotBlank() } ?: return Bundle(local, raw = null)
        // 远端原文与本地工件同口径解析：LRC → synced；纯文本 → -1 哨兵行
        val parsed = LrcParser.parse(text)
        val result = when {
            parsed.isNotEmpty() -> LyricsResult(
                lines = parsed.map { LyricLine(it.timeMs, it.text) },
                synced = true,
                source = SOURCE_LOCAL,
            )
            else -> {
                val plain = plainTextLines(text)
                if (plain.isEmpty()) return Bundle(local, raw = null)
                LyricsResult(lines = plain, synced = false, source = SOURCE_LOCAL)
            }
        }
        // raw 携回工件原文——file_ 词源即该工件本身（§11.3 rawLrc 不再恒 null）
        return Bundle(result, raw = text)
    }

    private suspend fun localResult(trackId: String): LyricsResult {
        val text = downloads.lyricsFile(trackId)?.let { runCatching { it.readText() }.getOrNull() }
            ?: return LyricsResult.Empty
        val parsed = LrcParser.parse(text)
        return if (parsed.isNotEmpty()) {
            LyricsResult(
                lines = parsed.map { LyricLine(it.timeMs, it.text) },
                synced = true,
                source = SOURCE_LOCAL,
            )
        } else {
            LyricsResult(lines = plainTextLines(text), synced = false, source = SOURCE_LOCAL)
        }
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
            ),
            raw = resp.lyric,
        )
    }

    private suspend fun neteaseBundle(track: Track): Bundle {
        // A1：yt_/bv_ 等非网易云数字 id 服务端 /lyric 必 400——跳过必败一跳直走 external
        val resp = if (NETEASE_ID_RE.matches(track.id)) {
            runCatching { music.lyric(track.id) }
                .getOrElse { e -> if (e is CancellationException) throw e else null }
        } else {
            null
        }
        val lrcText = resp?.lrc?.lyric
        val primary = LrcParser.parse(lrcText)
        if (primary.isNotEmpty()) {
            val offset = LrcParser.offsetMs(lrcText)
            return Bundle(
                result = LyricsResult(
                    lines = mergeLyrics(
                        primary = primary,
                        trans = LrcParser.parse(resp?.tlyric?.lyric, fallbackOffsetMs = offset),
                        roma = LrcParser.parse(resp?.romalrc?.lyric, fallbackOffsetMs = offset),
                    ),
                    synced = true,
                    source = SOURCE_NETEASE,
                ),
                raw = lrcText,
            )
        }

        // 级联：外部歌词（404/异常由包装层归一 null）
        val ext = runCatching {
            apiCall(json) {
                api.externalLyric(
                    id = track.id,
                    title = track.name,
                    artist = track.artistsText,
                    durationSec = track.durationMs / 1000,
                )
            }.takeIf { it.code == 200 }
        }.getOrElse { e -> if (e is CancellationException) throw e else null }
            ?: return Bundle(LyricsResult.Empty, null)

        val extParsed = LrcParser.parse(ext.lrc)
        return when {
            ext.synced == false -> Bundle(
                result = LyricsResult(
                    lines = plainTextLines(ext.plain ?: ext.lrc),
                    synced = false,
                    source = ext.source,
                    extId = ext.extId,
                ),
                raw = ext.plain ?: ext.lrc,
            )
            extParsed.isNotEmpty() -> Bundle(
                result = LyricsResult(
                    lines = extParsed.map { LyricLine(it.timeMs, it.text) },
                    synced = true,
                    source = ext.source,
                    extId = ext.extId,
                ),
                raw = ext.lrc,
            )
            !ext.plain.isNullOrBlank() -> Bundle(
                result = LyricsResult(
                    lines = plainTextLines(ext.plain),
                    synced = false,
                    source = ext.source,
                    extId = ext.extId,
                ),
                raw = ext.plain,
            )
            else -> Bundle(LyricsResult.Empty, null)
        }
    }

    companion object {
        const val SOURCE_LOCAL = "local"
        const val SOURCE_QQ = "qq"
        const val SOURCE_NETEASE = "lyric"

        /** A2 歌词 bundle LRU 上限（歌词屏切换来回重访命中） */
        private const val BUNDLE_CACHE_CAP = 48

        /** `/ai/lyric-translate` 可接受的 extId 前缀（服务端契约） */
        private val EXT_LYRIC_ID_RE = Regex("^(ytm|lrclib|kugou)_")
    }
}
