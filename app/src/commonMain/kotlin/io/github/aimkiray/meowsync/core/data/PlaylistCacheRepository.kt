package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.feature.playlist.SINGLE_SONG_PREFIX
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Library tab 渲染单元：synced_playlist 行投影；index-only 条目为占位（行缺失但 lib:index 登记）。 */
data class LibraryPlaylistBrief(
    val playlistId: String,
    val name: String,
    val coverImgUrl: String?,
    val trackCount: Int,
    val updatedAt: Long,
    val fromIndexOnly: Boolean = false,
)

/**
 * lib:index 值解析（§4.11/§12.5 只读透传 + 提取渲染字段）。
 *
 * 两种实际形态兼容（规格 §4.11 记 `{playlists:[{id,name,coverImgUrl,trackCount}]}`；
 * Web 端 `sync.js` 实际写 `{order:[ids], removedDefaultPlaylists:[…]}`——
 * 附录 B#8 注明「字段是自由 JSON」，故两侧字段都读）。
 */
object LibIndexCodec {
    data class Parsed(
        /** 合并后的歌单 id 序：order 优先，playlists 数组序补充（去重保序） */
        val order: List<String>,
        /** playlists[] 元素携带的渲染摘要 */
        val briefs: Map<String, LibraryPlaylistBrief>,
    )

    private fun idOf(e: JsonElement): String? = when (e) {
        is JsonPrimitive -> e.contentOrNull
        is JsonObject -> (e["id"] as? JsonPrimitive)?.contentOrNull
        else -> null
    }

    fun parse(value: JsonElement?): Parsed {
        val obj = value as? JsonObject ?: return Parsed(emptyList(), emptyMap())
        val orderIds = (obj["order"] as? JsonArray).orEmpty().mapNotNull(::idOf)
        val briefs = LinkedHashMap<String, LibraryPlaylistBrief>()
        (obj["playlists"] as? JsonArray).orEmpty().forEach { e ->
            val o = e as? JsonObject ?: return@forEach
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
            briefs[id] = LibraryPlaylistBrief(
                playlistId = id,
                name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: "",
                coverImgUrl = (o["coverImgUrl"] as? JsonPrimitive)?.contentOrNull,
                trackCount = (o["trackCount"] as? JsonPrimitive)?.intOrNull ?: 0,
                updatedAt = (o["updatedAt"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L,
                fromIndexOnly = true,
            )
        }
        val merged = LinkedHashSet<String>(orderIds.size + briefs.size)
        merged += orderIds
        merged += briefs.keys
        return Parsed(merged.toList(), briefs)
    }

    fun parse(valueJson: String?, json: Json): Parsed =
        parse(valueJson?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() })

    /**
     * §12.3 lib:index 读改写：保留远端文档中我们不认识的字段，
     * 覆写 `order`（存活集内保序 + 未登记 id 坠尾；[preferredOrder] 非空时以之优先定序）
     * 与 `playlists`（存活集摘要）、盖 `updatedAt`；`removedDefaultPlaylists` 等字段原样透传。
     */
    fun rebuildValue(
        existing: JsonObject?,
        liveRows: List<SyncedPlaylistEntity>,
        now: Long,
        preferredOrder: List<String>? = null,
    ): JsonObject {
        val baseOrder = if (preferredOrder != null) {
            val seen = LinkedHashSet<String>(preferredOrder.size)
            preferredOrder.forEach { seen += it }
            parse(existing).order.forEach { seen += it }
            seen.toList()
        } else {
            parse(existing).order
        }
        val orderSet = baseOrder.toSet()
        val liveById = liveRows.associateBy { it.playlistId }
        val liveIds = liveById.keys
        val finalOrder = baseOrder.filter { it in liveIds } +
            liveRows.filter { it.playlistId !in orderSet }.map { it.playlistId }
        val playlists = buildJsonArray {
            finalOrder.forEach { id ->
                liveById[id]?.let { row ->
                    add(
                        buildJsonObject {
                            put("id", row.playlistId)
                            put("name", row.name)
                            row.coverImgUrl?.let { put("coverImgUrl", it) }
                            put("trackCount", row.trackCount)
                            put("updatedAt", row.updatedAt)
                        },
                    )
                }
            }
        }
        val base = existing?.toMutableMap() ?: mutableMapOf()
        base["order"] = buildJsonArray { finalOrder.forEach { add(JsonPrimitive(it)) } }
        base["playlists"] = playlists
        base["updatedAt"] = JsonPrimitive(now)
        return JsonObject(base)
    }
}

/**
 * §7.3 同步歌单→库视图仓库：synced_playlist / synced_kv 的查询面。
 * LWW 应用口不在此层——SyncRepository 的 pull/push-conflicts 直调
 * `SyncApplier.applyItem`（调用方包事务）。
 *
 * 注入面：KMP 化摘除 `@Inject`（javax.inject 无 common 变体）——
 * `di/DatabaseModule` 显式 `@Provides`。
 */
class PlaylistCacheRepository(
    private val playlistDao: SyncedPlaylistDao,
    private val kvDao: SyncedKvDao,
    private val json: Json,
) {
    /**
     * §12.5 library tab 数据源：lib:index 序应用到 synced_playlist 存活集。
     * index 登记而本地缺行的 id 以 index 摘要占位渲染（fromIndexOnly）；
     * 本地有行而 index 未登记的坠尾（保持 DAO 序——updatedAt 倒序）。
     */
    val library: Flow<List<LibraryPlaylistBrief>> =
        combine(playlistDao.observeAlive(), kvDao.observe(KEY_LIB_INDEX)) { rows, kv ->
            applyLibIndexOrder(rows, LibIndexCodec.parse(kv?.takeIf { !it.deleted }?.valueJson, json))
        }

    /**
     * 「添加到歌单」picker 数据源（atp）：library 流同一 lib:index 序保持，过滤——
     * - `fromIndexOnly` 排除：index 登记无行 = 无可写 doc（web atp 操作库对象实体）；
     * - `single_song_` 排除：「超 10 个剪枝自动销毁」数据丢失通道（web atp 只排
     *   `isSingleSongShellId`）；`saved_queue_` 保留——合法本地单，追加落 tracks。
     */
    val addablePlaylists: Flow<List<LibraryPlaylistBrief>> =
        library.map { list ->
            list.filter { !it.fromIndexOnly && !it.playlistId.startsWith(SINGLE_SONG_PREFIX) }
        }

    /** lib:id 路由详情行（rawJson 由渲染层展开 tracks） */
    fun observePlaylist(playlistId: String): Flow<SyncedPlaylistEntity?> =
        playlistDao.observeById(playlistId)

    /** `doc:<lsKey>` 观察口（history 屏 doc:meowsync-play-history 等） */
    fun observeDoc(lsKey: String): Flow<SyncedKvEntity?> = kvDao.observe("$DOC_PREFIX$lsKey")

    companion object {
        const val KEY_LIB_INDEX = "lib:index"
        const val PLAYLIST_PREFIX = "playlist:"
        const val DOC_PREFIX = "doc:"

        /**
         * §12.1 白名单 doc 推送面（自「doc 永不推」收窄）：仅两个播放历史整文档
         * 可推——键面与 `HistoryDocCodec.DOC_*` 同源字面量。其它 `doc:*` 仍禁推。
         */
        val PUSHABLE_DOC_KEYS: Set<String> = setOf(
            DOC_PREFIX + "meowsync-play-history",
            DOC_PREFIX + "meowsync-playlist-history",
        )

        /**
         * 可推送 kv 键判据：`lib:index` + 白名单 `doc:*`——pushPending /
         * hasPendingPush / SyncApplier 本地赢回推三处共用，防判据漂移。
         */
        fun isPushableKvKey(key: String): Boolean =
            key == KEY_LIB_INDEX || key in PUSHABLE_DOC_KEYS

        /** 纯函数排序（JVM 可测）：order 序 → 行优先；行缺→index 摘要占位；未登记行坠尾 */
        fun applyLibIndexOrder(
            rows: List<SyncedPlaylistEntity>,
            index: LibIndexCodec.Parsed,
        ): List<LibraryPlaylistBrief> {
            if (index.order.isEmpty()) return rows.map(::toBrief)
            val byId = rows.associateBy { it.playlistId }
            val out = ArrayList<LibraryPlaylistBrief>(rows.size + index.briefs.size)
            for (id in index.order) {
                val row = byId[id]
                if (row != null) out += toBrief(row)
                else index.briefs[id]?.let { out += it }
            }
            val seen = index.order.toSet()
            out += rows.filter { it.playlistId !in seen }.map(::toBrief)
            return out
        }

        private fun toBrief(e: SyncedPlaylistEntity) = LibraryPlaylistBrief(
            playlistId = e.playlistId,
            name = e.name,
            coverImgUrl = e.coverImgUrl,
            trackCount = e.trackCount,
            updatedAt = e.updatedAt,
        )
    }
}
