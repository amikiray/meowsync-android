package app.meowsync.core.model

import kotlinx.serialization.Serializable

/** §5.5 歌词 / song-meta 模型 */
@Serializable
data class LyricResponse(
    val code: Int,
    val lrc: LrcBlock? = null,
    val tlyric: LrcBlock? = null,
    val romalrc: LrcBlock? = null,
)

@Serializable
data class LrcBlock(val lyric: String? = null)

@Serializable
data class ExternalLyricResponse(
    val code: Int,
    val lrc: String? = null,
    val plain: String? = null,
    val source: String? = null,
    val extId: String? = null,
    val synced: Boolean? = null,
)

@Serializable
data class QqLyricResponse(val code: Int, val lyric: String? = null, val trans: String? = null)

@Serializable
data class SongMetaResponse(val code: Int, val songId: String? = null, val offsetMs: Int = 0)

@Serializable
data class SongMetaBody(val offsetMs: Int)

// ── /ai 歌词翻译（§10.3 后处理，对齐 web usePlayer.postProcessLyrics）──

/**
 * 只收消费字段（code/enabled、code/tlyric）：其余 key 靠 ignoreUnknownKeys 容忍。
 * 未消费字段收进类型是脆点——服务端若改发数组/串等异形值，反序列化即抛、全链静默死。
 */
@Serializable
data class AiStatusResponse(val code: Int, val enabled: Boolean = false)

@Serializable
data class AiLyricTranslateBody(val id: String)

/** tlyric = 已带原时间戳的译文 LRC 文本；null 为 skip 语义（无译文/already-zh/无词） */
@Serializable
data class AiLyricTranslateResponse(val code: Int, val tlyric: String? = null)
