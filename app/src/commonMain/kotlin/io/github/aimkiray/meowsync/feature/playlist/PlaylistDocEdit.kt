package io.github.aimkiray.meowsync.feature.playlist

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.feature.history.HistoryDocCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

// ── 歌单 id 前缀族（与 Web `shared/predicates.js` L67-69 同源字面量；
//    PlayHistoryWriter 私有 companion 暂留自份——统一收口可选不强改）──

/** 单曲分享临时壳 id 前缀（`SINGLE_SONG_PREFIX`） */
const val SINGLE_SONG_PREFIX = "single_song_"

/** 待播队列存成的歌单 id 前缀（`SAVED_QUEUE_PREFIX`） */
const val SAVED_QUEUE_PREFIX = "saved_queue_"

/** 用户手动/导入壳歌单 id 前缀（`LOCAL_PLAYLIST_PREFIX`） */
const val LOCAL_PL_PREFIX = "local_pl_"

/** Web `isLocalPlaylistId`（predicates.js:119-122）：三类非数字 id = 本地内存态歌单 */
fun isLocalPlaylistId(id: String?): Boolean {
    val s = id ?: return false
    return s.startsWith(SINGLE_SONG_PREFIX) ||
        s.startsWith(SAVED_QUEUE_PREFIX) ||
        s.startsWith(LOCAL_PL_PREFIX)
}

/**
 * Web `isEphemeralPlaylistId`（predicates.js:126-128）：single_song_/saved_queue_
 * 前缀的单是「播放行为的产物」（分享壳/队列快照）——推送面闸用：
 * `SyncRepository.sendableChanges` 对 dirty ephemeral 行跳过不发
 *（web `buildChanges` `isEphemeralPlaylistId→continue` 同口径）。
 */
fun isEphemeralPlaylistId(id: String?): Boolean {
    val s = id ?: return false
    return s.startsWith(SINGLE_SONG_PREFIX) || s.startsWith(SAVED_QUEUE_PREFIX)
}

/** 追加结果——前四值与 web `appendSongToLibraryPlaylist` 返回词同形；NOT_FOUND 为 repo 层行缺失补值 */
enum class PlaylistAppendResult { ADDED, RESTORED, EXISTS, NOT_FOUND, INVALID }

/**
 * `PlaylistDoc`（读侧合并）的写侧对称件——Web `appendSongToLibraryPlaylist`
 *（`usePlaylistLibrary.js:665-723`）的 doc 级移植。渲染/选中单即时反馈属调用方层，
 * 本件只产「要落库的新 doc」。
 *
 * 三分支逐语义对齐：
 * - **RESTORED**：`removedTrackIds ∩ lastRemoteIds` 命中——摘墓碑恢复远端成员
 *   （曲归远端所有，不进 addedTracks），`trackCount+1`；
 * - **EXISTS**：sid ∈ `tracks ∪ addedTracks ∪ lastRemoteIds`——返回未变 doc
 *   （调用方不落盘；⚠ 本端不产 `lastRemoteIds` 基线——远端单成员判不出时
 *   幻影 addedTrack 由渲染层 `fetchedIds` dedupe 遮蔽，web 同款 slack 不修）；
 * - **ADDED**：本地单（`isLocalPlaylistId`）→ `tracks += entry`；远端单 →
 *   `addedTracks += entry` + `trackOverrides` 摘 sid 键（同 id 历史 override
 *   不随新追加复活，防僵尸编辑）。
 *
 * 写分支共用簿记（web `savePlaylistsToStorage` 指纹打点同口径）：内容变的
 * doc `updatedAt = now`、`id` 键缺席/空值补 `playlistId`（web merge
 * `val.id==null→skip` sync.js:324 防御）。doc 未知字段一律保真。
 * 全纯函数（JVM 可测）。
 */
object PlaylistDocEdit {

    /**
     * [appendTrackToDoc] 回执：result + 写盘用 doc（EXISTS/INVALID 时为未变原文）
     * + doc 有效 trackCount（写分支为 +1 后值）。
     */
    data class Outcome(
        val result: PlaylistAppendResult,
        val doc: JsonObject,
        val trackCount: Int,
    )

    fun appendTrackToDoc(
        doc: JsonObject,
        playlistId: String,
        entry: JsonObject,
        now: Long,
        json: Json,
    ): Outcome {
        val sid = (entry["id"] as? JsonPrimitive)?.contentOrNull
        // web `!song || song.id == null || !pl || pl.id == null → 'invalid'` 对位：
        // doc 非空由调用方（PlaylistDoc.rawObject）先判，这里只剩 sid 缺失形
        if (sid.isNullOrEmpty()) {
            return Outcome(PlaylistAppendResult.INVALID, doc, effectiveTrackCount(doc))
        }

        val removedIds = stringIdSet(doc["removedTrackIds"])
        val remoteIds = stringIdSet(doc["lastRemoteIds"])
        // RESTORED 先于 EXISTS（web 同序）：命中墓碑 = 恢复被本地移除的远端曲，
        // 清墓碑即可不进 addedTracks；远端已删的陈旧墓碑（lastRemoteIds 不命中）
        // 落了常规添加分支——与 web 同口径（基线缺席时远端成员判不出，slack 不修）
        if (sid in removedIds && sid in remoteIds) {
            val out = doc.toMutableMap()
            out["removedTrackIds"] = JsonArray(
                (doc["removedTrackIds"] as? JsonArray).orEmpty()
                    .filter { (it as? JsonPrimitive)?.contentOrNull != sid },
            )
            val nextCount = effectiveTrackCount(doc) + 1
            out["trackCount"] = JsonPrimitive(nextCount)
            stampWrite(out, playlistId, now)
            return Outcome(PlaylistAppendResult.RESTORED, JsonObject(out), nextCount)
        }

        // EXISTS：tracks ∪ addedTracks ∪ lastRemoteIds 三源命中——返回未变 doc
        if (trackIdIn(doc["tracks"], sid) ||
            trackIdIn(doc["addedTracks"], sid) ||
            sid in remoteIds
        ) {
            return Outcome(PlaylistAppendResult.EXISTS, doc, effectiveTrackCount(doc))
        }

        // ADDED：本地单就地 tracks；远端单挂 addedTracks + 摘同 id override
        val out = doc.toMutableMap()
        if (isLocalPlaylistId(playlistId)) {
            out["tracks"] = JsonArray((doc["tracks"] as? JsonArray).orEmpty() + entry)
        } else {
            out["addedTracks"] = JsonArray((doc["addedTracks"] as? JsonArray).orEmpty() + entry)
            val overrides = doc["trackOverrides"] as? JsonObject
            if (overrides != null && sid in overrides) {
                out["trackOverrides"] = JsonObject(overrides.toMutableMap().apply { remove(sid) })
            }
        }
        val nextCount = effectiveTrackCount(doc) + 1
        out["trackCount"] = JsonPrimitive(nextCount)
        stampWrite(out, playlistId, now)
        return Outcome(PlaylistAppendResult.ADDED, JsonObject(out), nextCount)
    }

    /**
     * `Track → slimTrack JsonObject`——持久化瘦身白名单：
     * `id/name/ar→[{name}]/al→{id,name,picUrl,pic_str}`（对象形瘦身、非对象形
     * 透传）/`picUrl/dt/duration/fee/privilege→{fee}/neteaseId/bilibili/youtube/
     * qq/file/custom`。
     * 实现单源委托 `HistoryDocCodec.slimTrack`（同一 Web `song.js slimTrack`
     * 移植件，play-history 条目已在用）——白名单不养第二份漂移面。
     */
    fun slimTrackJson(track: Track, json: Json): JsonObject =
        HistoryDocCodec.slimTrack(track, json)

    /** 写分支共用簿记：内容变盖当前刻 + `id` 键缺席/空值补 playlistId */
    private fun stampWrite(out: MutableMap<String, JsonElement>, playlistId: String, now: Long) {
        out["updatedAt"] = JsonPrimitive(now)
        if ((out["id"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty()) {
            out["id"] = JsonPrimitive(playlistId)
        }
    }

    /** web `(pl.trackCount ?? pl.tracks?.length ?? 0)` 回退链 */
    private fun effectiveTrackCount(doc: JsonObject): Int =
        (doc["trackCount"] as? JsonPrimitive)?.intOrNull
            ?: (doc["tracks"] as? JsonArray)?.size ?: 0

    /** id 集合：数字/字符串元素一律归一为串（web `String(id)` 口径） */
    private fun stringIdSet(el: JsonElement?): Set<String> =
        (el as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .toSet()

    /** tracks/addedTracks 数组成员 id 命中（`String(t.id)` 同口径归一） */
    private fun trackIdIn(el: JsonElement?, sid: String): Boolean =
        (el as? JsonArray).orEmpty().any {
            ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull == sid
        }
}
