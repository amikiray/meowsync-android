package app.meowsync.core.lyrics

import app.meowsync.core.data.LocalFileLocator
import app.meowsync.core.model.QqLyricResponse
import app.meowsync.core.model.SongMetaBody
import app.meowsync.core.model.Track
import app.meowsync.core.network.MeowSyncApi
import app.meowsync.core.network.MusicRepository
import app.meowsync.core.network.apiCall
import app.meowsync.core.network.unwrap200
import app.meowsync.core.util.FILE_TRACK_ID_RE
import app.meowsync.core.util.QQ_TRACK_ID_RE
import javax.inject.Inject
import javax.inject.Singleton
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
 * - `file_`：本地下载歌词工件（`.lrc`/`txt` 原文）
 * - `qq`：`GET /qq/lyric?mid=`（服务端已解 base64）→ lyric+trans 合并
 * - 其他：`/lyric`（lrc+tlyric+romalrc，tlyric 缺 offset 用主词兜底）→
 *   空/无时间戳行 → `/lyric/external`（404/异常归一）→ `Empty`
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

    suspend fun fetch(track: Track): LyricsResult = bundle(track).result

    /** §11.3 主 LRC 原文（`file_` 曲工件即源——无需另取，返回 null） */
    suspend fun rawLrc(track: Track): String? = bundle(track).raw

    // ── song-meta 偏移校准（§4.10，歌词屏可选挂载）──

    suspend fun lyricOffsetMs(songId: String): Int =
        runCatching { api.songMeta(songId) }
            .getOrNull()?.takeIf { it.code == 200 }?.offsetMs ?: 0

    suspend fun setLyricOffsetMs(songId: String, offsetMs: Int): Boolean =
        runCatching {
            api.putSongMeta(songId, SongMetaBody(offsetMs.coerceIn(-300_000, 300_000))).code == 200
        }.getOrDefault(false)

    // ── 内部 ──

    /** (展示结果, 主词原文) 双产物——fetch/rawLrc 共用一条链避免重复请求 */
    private class Bundle(val result: LyricsResult, val raw: String?)

    private suspend fun bundle(track: Track): Bundle = when {
        FILE_TRACK_ID_RE.matches(track.id) -> localBundle(track.id)
        track.qq != null || QQ_TRACK_ID_RE.matches(track.id) -> qqBundle(track)
        else -> neteaseBundle(track)
    }

    private suspend fun localBundle(trackId: String): Bundle =
        Bundle(result = localResult(trackId), raw = null)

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
        }.getOrNull() ?: return Bundle(LyricsResult.Empty, null)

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
        val resp = runCatching { music.lyric(track.id) }.getOrNull()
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
        }.getOrNull() ?: return Bundle(LyricsResult.Empty, null)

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
    }
}
