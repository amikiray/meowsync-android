package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.model.SyncItem
import io.github.aimkiray.meowsync.feature.playlist.PlaylistDoc
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * §12.2/§12.4 远端项应用器——LWW 合并决策的唯一入口
 *（pull 页项与 push conflicts 回包同路径，与 Web `applyRemoteItems` 同口径）。
 *
 * 语义：
 * - LWW：`item.updatedAt >= local.updatedAt` 远端赢（平局远端胜——服务端已裁决）；
 *   严格小于则本地留存。playlist 本地赢（值/墓碑两形态）标 localDirty——
 *   `playlist:<id>` put 回推收敛（远端旧值/墓碑漂在服务端会留痕）；远端赢
 *   落行即清脏（服务端现值即权威）；ephemeral id 行推送侧跳过不发。
 *   `lib:index` 与白名单 `doc:*`（两历史 doc）本地赢标 localDirty 走推送收敛，
 *   白名单外 `doc:*` 本地赢仅留存不推。
 * - `playlist:` 墓碑：远端赢（ts >= 本地行戳）才删行 + 记
 *   `playlist_tombstone(pushed=true)`——远端墓碑即权威删除。
 * - 持久墓碑防复活：本端墓碑比远端值新且本地缺席 → 拒收 + 重标 pushed=false
 *   回推墓碑；远端戳 >= 墓碑 → 远端真改过，复活合法，表项作废。
 * - 未来戳钳制：远端 updatedAt 超 `now + 5min`（与服务端 FUTURE_TOLERANCE_MS
 *   同源）时簿记戳钳到当前刻——值照采纳，脏钟不压制本地写很多年。
 *
 * 注入面：KMP 化摘除 `@Inject`（javax.inject 无 common 变体）——
 * `di/DatabaseModule` 显式 `@Provides`。
 */
class SyncApplier {

    /** 测试可替换时钟（未来戳钳制用例）；epoch ms 戳，Kotlin/Native 无 java.lang.System 故走 kotlin.time.Clock */
    @OptIn(ExperimentalTime::class)
    internal var clock: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    suspend fun applyItem(store: SyncStore, item: SyncItem) {
        val key = item.key
        when {
            key.startsWith(PlaylistCacheRepository.PLAYLIST_PREFIX) ->
                applyPlaylistItem(
                    store,
                    key.removePrefix(PlaylistCacheRepository.PLAYLIST_PREFIX),
                    item,
                )
            key.startsWith(PlaylistCacheRepository.DOC_PREFIX) ||
                key == PlaylistCacheRepository.KEY_LIB_INDEX ->
                applyKvItem(store, item)
            else -> Unit // 键空间外前缀：忽略（服务端不校验语义，旁路写不入库）
        }
    }

    /** 行级 LWW 戳：updatedAt>0 走未来戳钳制；缺省用 seq 兜底（§7.1 注释口径） */
    internal fun effectiveTs(item: SyncItem): Long =
        if (item.updatedAt > 0) clampRemoteTs(item.updatedAt) else item.seq

    internal fun clampRemoteTs(ts: Long): Long {
        val now = clock()
        return if (ts > now + FUTURE_TS_SKEW_MS) now else ts
    }

    private suspend fun applyPlaylistItem(store: SyncStore, playlistId: String, item: SyncItem) {
        val ts = effectiveTs(item)
        val local = store.playlist(playlistId)
        val tomb = store.tombstone(playlistId)

        if (item.deleted) {
            // 远端墓碑：赢本地才删行；本地行更晚 → 留存并标脏——put 回推复活
            //（web `mergeRemoteLibrary` 墓碑支 localWon→dirty 同口径）
            if (local != null && ts >= local.updatedAt) {
                store.deletePlaylistRow(playlistId)
            } else if (local != null && !local.localDirty) {
                store.setPlaylistDirty(playlistId, true)
            }
            // 远端戳不落后本端墓碑 → 服务端已持同等/更新删除知识，吞并本端记录并维持容量上限；
            // 本端墓碑更鲜 → 留表续推（服务端行戳还能再抬）
            if (tomb == null || ts >= tomb.deletedAt) {
                store.putTombstone(PlaylistTombstoneEntity(playlistId, ts, pushed = true))
                store.trimTombstones(SyncRepository.PL_TOMB_CAP)
            }
            return
        }

        val value = item.value as? JsonObject ?: return // 非对象载荷防御性跳过
        if (tomb != null && tomb.deletedAt > ts) {
            if (local == null) {
                // 本端删过它且远端值滞后回旧：拒收 + 标回推墓碑（防复活）
                store.putTombstone(tomb.copy(pushed = false))
                return
            }
            // 本地行仍在（删后重建）→ 墓碑作废，随正常 LWW
            store.dropTombstone(playlistId)
        } else if (tomb != null) {
            // 远端戳盖过墓碑 → 删除后真改过，复活合法
            store.dropTombstone(playlistId)
        }

        if (local == null || ts >= local.updatedAt) {
            // 远端赢（含平局）：服务端现值即权威——localDirty 清位（kv 支同口径）
            store.upsertPlaylist(
                SyncedPlaylistEntity(
                    playlistId = playlistId,
                    name = (value["name"] as? JsonPrimitive)?.contentOrNull ?: "",
                    coverImgUrl = PlaylistDoc.displayCoverOf(value, playlistId),
                    trackCount = (value["trackCount"] as? JsonPrimitive)?.intOrNull
                        ?: (value["tracks"] as? JsonArray)?.size ?: 0,
                    updatedAt = ts,
                    deleted = false,
                    rawJson = value.toString(),
                    localDirty = false,
                ),
            )
        } else if (!local.localDirty) {
            // 本地赢（严格小于才算赢）——留存；远端旧值漂在服务端会留痕，
            // 标脏回推收敛（web `mergeRemoteLibrary` localWon→dirty 同口径）
            store.setPlaylistDirty(playlistId, true)
        }
    }

    private suspend fun applyKvItem(store: SyncStore, item: SyncItem) {
        val ts = effectiveTs(item)
        val local = store.kv(item.key)
        if (local == null || ts >= local.updatedAt) {
            // 远端赢（含平局）：整文档采纳；墓碑行正常落库（deleted=1, valueJson=null），
            // localDirty 清——服务端现值已权威
            store.upsertKv(
                SyncedKvEntity(
                    key = item.key,
                    valueJson = if (item.deleted) null else kvValueText(item.value),
                    updatedAt = ts,
                    deleted = item.deleted,
                    localDirty = false,
                ),
            )
        } else if (!local.localDirty && PlaylistCacheRepository.isPushableKvKey(item.key)) {
            // 本地赢的 lib:index / 白名单 doc:* ——远端旧值留在服务端会漂着，
            // 标脏回推收敛（§12.3，与 lib:index 同语义）
            store.setKvDirty(item.key, true)
        }
        // 白名单外 doc:* 本地赢 → 不推（§12.1 白名单口径），仅留存
    }

    /**
     * wire 上 `doc:*` 的 `value` 是 **JSON 字符串**（`"value":"[{\"id\":\"1\"}]"`），
     * `lib:index`/`playlist:` 才是对象。字符串原语须存解包后的 `.content` 原文，
     * 否则 valueJson 落成带引号的串中串，渲染层（HistoryDocCodec 等）parse 出
     * JsonPrimitive 而非 JsonArray → 恒空。非串值（对象/数组/数字）照旧 toString。
     */
    private fun kvValueText(value: JsonElement?): String? = when (value) {
        null -> null
        is JsonPrimitive -> if (value.isString) value.content else value.toString()
        else -> value.toString()
    }

    private companion object {
        /** 与服务端 routes/sync.js FUTURE_TOLERANCE_MS 同源口径（5min 钟漂容差） */
        const val FUTURE_TS_SKEW_MS = 5 * 60 * 1000L
    }
}
