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
