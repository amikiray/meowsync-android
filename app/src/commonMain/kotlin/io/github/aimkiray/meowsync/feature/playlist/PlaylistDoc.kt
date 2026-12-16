package io.github.aimkiray.meowsync.feature.playlist

import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.longOrNull

/**
 * `synced_playlist.rawJson`（Web `userPlaylists` 元素、`playlist:<id>` 文档值）
 * 的渲染层展开——与 Web `usePlaylistLibrary` 的合并链同口径：
 *
 * ```
 * visibleTracks = tracks − removedTrackIds
 * merged        = [...visibleTracks, ...addedTracks].map(applyTrackOverrides)
 * out           = applyTrackOrder(merged, trackOrder)
 * ```
 *
 * 本地单（local_pl_/saved_queue_）无覆盖层字段——各层缺省即恒等返回。
 * 全纯函数（JVM 可测）。
 */
object PlaylistDoc {

    data class Parsed(
        val name: String,
        val coverImgUrl: String?,
        val description: String?,
        val tracks: List<Track>,
        val nameCustom: Boolean = false,
        val originName: String? = null,
        val coverCustom: Boolean = false,
        val originCoverImgUrl: String? = null,
    )

    /**
     * 对齐 Web `playlistDisplayCover`（playlist-edit.js:147）：
     * 自建空白单（`^local_pl_\d+$`）且无手动封面（`coverCustom != true`）时跟随首曲封面；
     * 其余歌单优先 `coverImgUrl`，空时回落 `picUrl`。
     */
    fun displayCoverOf(doc: JsonObject, playlistId: String? = null): String? {
        val id = playlistId ?: (doc["id"] as? JsonPrimitive)?.contentOrNull
        val coverCustom = (doc["coverCustom"] as? JsonPrimitive)?.booleanOrNull == true
        if (isBlankLocalPlaylistId(id) && !coverCustom) {
            val firstTrack = (doc["tracks"] as? JsonArray)?.firstOrNull() as? JsonObject
            return firstTrack?.let(::rawTrackCoverUrl)
        }
        return (doc["coverImgUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: (doc["picUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun rawTrackCoverUrl(trackObj: JsonObject): String? {
        val direct = (trackObj["picUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        if (direct != null) return direct
        val al = trackObj["al"] as? JsonObject
        val alPic = (al?.get("picUrl") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        if (alPic != null) return alPic
        val album = trackObj["album"] as? JsonObject
        return (album?.get("picUrl") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    /** rawJson → JsonObject（非对象/坏 JSON → null）；供调用方先判形态再走合并 */
    fun rawObject(rawJson: String?, json: Json): JsonObject? {
        if (rawJson.isNullOrBlank()) return null
        return runCatching { json.parseToJsonElement(rawJson) }.getOrNull() as? JsonObject
    }

    /**
     * 内嵌 `tracks` 是否在档：远端单（数字网易 id）持久化时剥离 tracks
     * （Web `savePlaylistsToStorage`）→ 缺席即需走 detail/分片拉外部成员；
     * 本地单恒带（可为空数组——真空歌单，不是缺席）。
     */
    fun hasEmbeddedTracks(doc: JsonObject): Boolean = doc["tracks"] is JsonArray

    /** 文档声明的远端歌单 id（`neteasePlaylistId` 字段；非数字/缺席 → null 由调用方兜底） */
    fun neteasePlaylistId(doc: JsonObject): String? =
        (doc["neteasePlaylistId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    fun parse(rawJson: String?, json: Json): Parsed? =
        rawObject(rawJson, json)?.let { parse(it, json) }

    /**
     * 合并链：`fetchedTracks` 非 null 时以外部拉取的远端成员替代内嵌 `tracks`
     * （远端单 sync 文档无 tracks 的形态），其余覆盖层一律照常应用——
     * 与 Web `selectPlaylist`「fetched − removed + added → overrides → order」同口径。
     */
    fun parse(
        doc: JsonObject,
        json: Json,
        fetchedTracks: List<Track>? = null,
        playlistId: String? = null,
    ): Parsed {
        val removed = stringIdSet(doc["removedTrackIds"])
        val fetched = fetchedTracks ?: trackArray(doc["tracks"], json)
        val fetchedIds = fetched.mapTo(HashSet(fetched.size)) { it.id }
        val base = fetched.filter { it.id !in removed }
        // Web 同口径：追加曲撞远端成员 id 以远端为准丢弃（只判 fetchedIds——含已墓碑项；
        // removed 不滤追加：本地追加曲与远端墓碑无交集语义）
        val added = trackArray(doc["addedTracks"], json)
            .filter { it.id !in fetchedIds }
        val overrides = doc["trackOverrides"] as? JsonObject
        val merged = (base + added).map { applyTrackOverrides(it, overrides?.get(it.id)) }
        val ordered = applyTrackOrder(merged, stringIdList(doc["trackOrder"]))
        val coverCustom = (doc["coverCustom"] as? JsonPrimitive)?.booleanOrNull == true
        val id = playlistId ?: (doc["id"] as? JsonPrimitive)?.contentOrNull
        val resolvedCover = if (isBlankLocalPlaylistId(id) && !coverCustom) {
            ordered.firstOrNull()?.let { it.picUrl ?: it.albumOrNull?.picUrl }?.takeIf { it.isNotBlank() }
        } else {
            (doc["coverImgUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: (doc["picUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        }
        return Parsed(
            name = (doc["name"] as? JsonPrimitive)?.contentOrNull ?: "",
            coverImgUrl = resolvedCover,
            description = (doc["description"] as? JsonPrimitive)?.contentOrNull,
            tracks = ordered,
            nameCustom = (doc["nameCustom"] as? JsonPrimitive)?.booleanOrNull == true,
            originName = (doc["originName"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
            coverCustom = coverCustom,
            originCoverImgUrl = (doc["originCoverImgUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Web `applyTrackOrder` 逐语义移植：登记在 order 里的成员按登记序排前，
     * 未登记成员保持原相对序坠尾；重复 id 以首登记位为准；
     * order 为空/非数组 → 原样返回。
     */
    fun applyTrackOrder(list: List<Track>, order: List<String>?): List<Track> {
        if (order.isNullOrEmpty()) return list
        val pos = HashMap<String, Int>(order.size)
        order.forEachIndexed { i, id -> if (id !in pos) pos[id] = i }
        val listed = ArrayList<Pair<Track, Int>>(list.size)
        val unlisted = ArrayList<Track>()
        for (t in list) {
            val p = pos[t.id]
            if (p == null) unlisted += t else listed += t to p
        }
        listed.sortBy { it.second }
        return listed.map { it.first } + unlisted
    }

    /**
     * Web `applyTrackOverrides` 逐字段移植（覆盖层键全字段 != null 才生效——
     * ''=显式清空、0=显式清零）：
     * name→name；artist→ar=[{name||(未知)}]；album→al.name（保留 al 其余字段）；
     * durationMs→dt；coverUrl→picUrl。
     */
    fun applyTrackOverrides(track: Track, override: JsonElement?): Track {
        val o = override as? JsonObject ?: return track
        var out = track
        (o["name"] as? JsonPrimitive)?.contentOrNull?.let { out = out.copy(name = it) }
        (o["artist"] as? JsonPrimitive)?.contentOrNull?.let {
            out = out.copy(ar = listOf(Artist(name = it.ifEmpty { "未知艺术家" })))
        }
        (o["album"] as? JsonPrimitive)?.contentOrNull?.let { albumName ->
            val base = ((out.al as? JsonObject) ?: (out.album as? JsonObject))?.toMutableMap()
                ?: mutableMapOf()
            base["name"] = JsonPrimitive(albumName)
            out = out.copy(al = JsonObject(base))
        }
        (o["durationMs"] as? JsonPrimitive)?.longOrNull?.let { out = out.copy(dt = it) }
        (o["coverUrl"] as? JsonPrimitive)?.contentOrNull?.let { out = out.copy(picUrl = it) }
        return out
    }

    private fun trackArray(el: JsonElement?, json: Json): List<Track> =
        (el as? JsonArray).orEmpty().mapNotNull {
            runCatching { json.decodeFromJsonElement<Track>(it) }.getOrNull()
        }

    /** id 集合：数字/字符串元素一律归一为串（`String(id)` 口径） */
    private fun stringIdSet(el: JsonElement?): Set<String> =
        (el as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .toSet()

    private fun stringIdList(el: JsonElement?): List<String>? =
        (el as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.takeIf { it.isNotEmpty() }
}
