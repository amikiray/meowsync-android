package io.github.aimkiray.meowsync.feature.history

import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * `doc:meowsync-play-*` 整文档 KV 的渲染层解码 + 写侧编码（§13.6 history 数据源）。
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

    /** 历史文档容量上限（Web recordPlayHistory slice(0,20) 同口径） */
    const val HISTORY_CAP = 20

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
        }.distinctBy { it.id }

    /** playlist-history 文档值 → 歌单摘要列 */
    fun playlists(valueJson: String?, json: Json): List<PlaylistEntry> =
        docArray(valueJson, json).mapNotNull(::playlistEntry).distinctBy { it.id }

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

    // ── 写侧（PlayHistoryWriter 用）：slimTrack 编码 + 整文档合并 ──

    /** doc 原文 → 元素列（写侧读改写的「读」步；坏原文/非数组按空表——不丢合并正确性） */
    fun elements(valueJson: String?, json: Json): List<JsonElement> = docArray(valueJson, json)

    /**
     * Web `recordPlayHistory`/`recordPlaylistHistory` 同口径合并：
     * prepend + 按 `id` 去重（字符串/数字 id 按 content 判等，同 `String()` 语义）+
     * 截 [HISTORY_CAP] 条。entry 无 id 时不去重（脏条目不覆盖他行）。
     */
    fun prependDedupCap(existing: List<JsonElement>, entry: JsonObject): JsonArray {
        val id = (entry["id"] as? JsonPrimitive)?.contentOrNull
        val rest = existing.filter { el ->
            id == null || ((el as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull != id
        }
        return JsonArray(listOf(entry) + rest.take(HISTORY_CAP - 1))
    }

    /** playlist-history 条目编码：`{id,name,coverImgUrl,trackCount}`——空字段不写键 */
    fun playlistEntryJson(entry: PlaylistEntry): JsonObject = buildJsonObject {
        put("id", entry.id)
        put("name", entry.name)
        entry.coverImgUrl?.let { put("coverImgUrl", it) }
        entry.trackCount?.let { put("trackCount", it) }
    }

    /**
     * `Track → slimTrack JsonElement`——与 Web `src/lib/song.js slimTrack()` 逐字段对齐
     *（localStorage/歌单成员同一瘦身白名单：渲染+播放+自愈读的字段）。
     * 缺省字段不写键（JS undefined 同义）。
     */
    fun slimTrack(track: Track, json: Json): JsonObject = buildJsonObject {
        put("id", track.id)
        put("name", track.name)
        // Web 对裸字符串成员透传 {name:s}——本端入模已归一成 Artist，回写统一 {name}
        putJsonArray("ar") {
            track.ar.forEach { a ->
                add(buildJsonObject { a.name?.let { put("name", it) } })
            }
        }
        slimAlbum(track)?.let { put("al", it) }
        track.picUrl?.let { put("picUrl", it) }
        track.dt?.let { put("dt", it) }
        track.duration?.let { put("duration", it) }
        track.fee?.let { put("fee", it) }
        // privilege 只留 fee（isVip）——嵌套套餐明细是持久化最大死重
        track.privilege?.let { p ->
            put("privilege", buildJsonObject { p.fee?.let { put("fee", it) } })
        }
        track.neteaseId?.let { put("neteaseId", it) }
        track.bilibili?.let { put("bilibili", json.encodeToJsonElement(it)) }
        track.youtube?.let { put("youtube", json.encodeToJsonElement(it)) }
        track.qq?.let { put("qq", json.encodeToJsonElement(it)) }
        track.file?.let { put("file", json.encodeToJsonElement(it)) }
        track.custom?.let { put("custom", it) }
    }

    /**
     * Web slimTrack al 口径：`al`/`album` 双形取先（al 优先）瘦身成
     * `{id,name,picUrl,pic_str}`；主形缺 picUrl 回捞次形（封面只挂次形的混形曲不丢图）。
     * 两侧都不是对象形时原样透传（字符串形老数据不丢专辑名）。
     */
    private fun slimAlbum(track: Track): JsonElement? {
        val alObj = track.al as? JsonObject
        val albumObj = track.album as? JsonObject
        val src = alObj ?: albumObj ?: return track.al ?: track.album
        return buildJsonObject {
            // 键缺席=不写、JsonNull=写 null（同 JS undefined/null 语义）；pic_str/id 原样透传
            src["id"]?.let { put("id", it) }
            src["name"]?.let { put("name", it) }
            // JS `alSrc.picUrl ?? other.picUrl`：null/undefined 都回落——JsonNull 视同缺席
            (alObj.picUrlOrNull() ?: albumObj.picUrlOrNull())?.let { put("picUrl", it) }
            src["pic_str"]?.let { put("pic_str", it) }
        }
    }

    private fun JsonObject?.picUrlOrNull(): JsonElement? =
        this?.get("picUrl")?.takeUnless { it is JsonNull }
}
