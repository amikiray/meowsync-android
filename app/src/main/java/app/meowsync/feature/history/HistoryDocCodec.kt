package app.meowsync.feature.history

import app.meowsync.core.model.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/**
 * `doc:meowsync-play-*` 整文档 KV 的渲染层解码（§13.6 history 数据源）。
 *
 * Web `useHomeFeed` 同口径：
 * - `meowsync-play-history`    = `slimTrack[]`（20 条封顶、id 去重置顶）；
 * - `meowsync-playlist-history`= `{id,name,coverImgUrl,trackCount}[]`（20 条封顶）。
 *
 * 脏条目（无 id / 解析失败）滤掉——与 Web `restoreHistory` 同防御。
 * 全纯函数（JVM 可测）。
 */
object HistoryDocCodec {

    const val DOC_PLAY_HISTORY = "doc:meowsync-play-history"
    const val DOC_PLAYLIST_HISTORY = "doc:meowsync-playlist-history"

    /** §13.6 口径的「play-* 历史文档」字面前缀（play-history 专用；playlist-history 逐键点名） */
    const val PLAY_DOC_PREFIX = "doc:meowsync-play-"

    data class PlaylistEntry(
        val id: String,
        val name: String,
        val coverImgUrl: String?,
        val trackCount: Int?,
    )

    /** play-history 文档值 → Track 列（JSON 数组；逐条 decode，坏行丢弃） */
    fun tracks(valueJson: String?, json: Json): List<Track> =
        docArray(valueJson, json).mapNotNull { el ->
            runCatching { json.decodeFromJsonElement<Track>(el) }.getOrNull()
                ?.takeIf { it.id.isNotBlank() }
        }

    /** playlist-history 文档值 → 歌单摘要列 */
    fun playlists(valueJson: String?, json: Json): List<PlaylistEntry> =
        docArray(valueJson, json).mapNotNull(::playlistEntry)

    private fun docArray(valueJson: String?, json: Json): List<JsonElement> {
        if (valueJson.isNullOrBlank()) return emptyList()
        val el = runCatching { json.parseToJsonElement(valueJson) }.getOrNull()
        return (el as? JsonArray)?.toList() ?: emptyList()
    }

    private fun playlistEntry(el: JsonElement): PlaylistEntry? {
        val o = el as? JsonObject ?: return null
        val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return null
        return PlaylistEntry(
            id = id,
            name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: "",
            coverImgUrl = (o["coverImgUrl"] as? JsonPrimitive)?.contentOrNull
                ?: (o["picUrl"] as? JsonPrimitive)?.contentOrNull,
            trackCount = (o["trackCount"] as? JsonPrimitive)?.intOrNull,
        )
    }
}
