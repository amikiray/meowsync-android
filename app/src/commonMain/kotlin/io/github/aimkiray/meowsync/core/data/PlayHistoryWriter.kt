package io.github.aimkiray.meowsync.core.data

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueManager
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.feature.history.HistoryDocCodec
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * §12.1/§13.6 本端播放历史上报：`QueueManager` 既有 StateFlow 只读驱动，
 * 把本端播放写进 `doc:meowsync-play-history` / `doc:meowsync-playlist-history`
 *（整文档语义与 Web `useHomeFeed` 同口径），经 `SyncRepository.updatePushableDoc`
 * 落 `synced_kv(localDirty=true)` → 防抖回推上服务器。
 *
 * 触发口径（Web `onplay` 对应面）：`queueState × playback.isPlaying` 合并流上
 * 「正在播放」时按两道独立闸去重——play-history 按曲 id 闸（连续同 id /
 * pause-resume 不重记）；playlist-history 按歌单源闸（同曲换歌单源仍重记）。
 * 队列事件 `revision` 扰动经 `distinctUntilChanged` + 双闸过滤；
 * `current==null` 沿（`QueueManager.clearAll`/换服清库）重置两闸。
 *
 * 失败面：doc 读写/解析异常吞掉只留痕（记历史是旁路，不许弄停 collector）；
 * 网络/服务不可达不阻塞——本地行照落，`requestPush` 退避自理。
 * 钉闸在写成功后：对应闸只在对应写成功时钉（track 闸须两写俱成才钉）——
 * 单侧失败不钉，下一次发射自然重试。
 *
 * 挂接：`MeowSyncApp.onCreate` / iOS `startIosKoin` 各调一次 `start()`
 *（参照 `SyncRepository.start()` 模式）。
 */
@OptIn(ExperimentalAtomicApi::class)
class PlayHistoryWriter(
    private val queueManager: QueueManager,
    private val sync: SyncRepository,
    private val store: SyncStore,
    private val json: Json,
    private val appScope: CoroutineScope,
) {
    // kotlin.concurrent.atomics —— java.util.concurrent.AtomicBoolean/@Volatile
    // 的公共对等型（CAS/load/store 同语义；JVM 即同源实现，SyncRepository 同款）
    private val started = AtomicBoolean(false)

    /**
     * 最近已记曲 id——play-history「id 变化」判据本体。
     * `AtomicReference` 承载原 `@Volatile var` 同序可见性
     *（collector 单线程读写；JVM 同源实现）。
     */
    private val lastRecordedTrackId = AtomicReference<String?>(null)

    /**
     * 最近已记曲条目的封面数据有无——`PlayingTrackCoverHydrator` 同 id 水合回填后
     *（id 闸不动），凭本闸捕「无封面→有封面」跃迁重记，slim 条目原位愈合
     *（否则裸条永留 `doc:meowsync-play-history`，Web/他端每次回播再污染）。
     */
    private val lastRecordedHadCover = AtomicBoolean(true)

    /**
     * 最近已记歌单键（`playlistHistoryId` 映射后的历史 id；不可入库源=null）——
     * playlist-history 独立闸：同曲换歌单源时曲 id 闸不动，本闸仍能捕到源变化
     */
    private val lastRecordedPlaylistKey = AtomicReference<String?>(null)

    /** 测试钩子：写失败留痕收集（生产空实现——Log 不进 core 层） */
    internal var log: (String) -> Unit = {}

    fun start() {
        if (!started.compareAndSet(false, true)) return
        appScope.launch {
            combine(queueManager.queueState, queueManager.playback) { q, p ->
                Triple(q.current?.track, q.source, p.isPlaying)
            }.distinctUntilChanged().collect { (track, source, isPlaying) ->
                if (track == null) {
                    // current==null 沿（clearAll/换服清库）：重置两闸——
                    // 旧闸会把其后同曲/同源重播误当「已记」吞掉
                    lastRecordedTrackId.store(null)
                    lastRecordedHadCover.store(true)
                    lastRecordedPlaylistKey.store(null)
                    return@collect
                }
                if (!isPlaying) return@collect
                val deployment = sync.localWriteDeployment
                val playlistKey = source
                    ?.takeIf { it.type == QueueItemSourceType.PLAYLIST }
                    ?.let { playlistHistoryId(it.id) }
                val hasCover = hasCoverData(track)
                val trackDirty = track.id != lastRecordedTrackId.load() ||
                    (hasCover && !lastRecordedHadCover.load())
                val playlistDirty = playlistKey != lastRecordedPlaylistKey.load()
                if (!trackDirty && !playlistDirty) return@collect
                // 先写后钉闸：写失败不钉——下一次发射自然重试。
                // track 闸须两写俱成才钉：play 成功而 playlist 失败时若钉了 track 闸，
                // playlist 闸虽未钉能驱动重试，但曲 id 已被记死——两侧口径保持「先写后钉」
                val playOk = !trackDirty || runCatching { recordPlayHistory(track, deployment) }
                    .onFailure {
                        if (it is CancellationException) throw it
                        log("[history] 播放历史写入失败: ${it.message}")
                    }
                    .isSuccess
                val playlistOk = !playlistDirty || runCatching { recordPlaylistHistory(source, deployment) }
                    .onFailure {
                        if (it is CancellationException) throw it
                        log("[history] 歌单历史写入失败: ${it.message}")
                    }
                    .isSuccess
                if (playlistOk) lastRecordedPlaylistKey.store(playlistKey)
                if (playOk && playlistOk) {
                    lastRecordedTrackId.store(track.id)
                    lastRecordedHadCover.store(hasCover)
                }
            }
        }
    }

    /**
     * 条目封面数据有无——镜像 `HistoryDocCodec.slimTrack` 落库字段：
     * top-level `picUrl` / slimAlbum 合流的 `al.picUrl`∪`album.picUrl`
     *（二者独立检查——与 slimAlbum 的 `?:` 合流同口径，不走 `albumOrNull`
     * 首非空短路）/ `file.hasCover`（`/downloads/...&kind=cover` 侧链）。
     */
    private fun hasCoverData(track: Track): Boolean =
        track.picUrl != null || track.file?.hasCover == true ||
            track.al.picUrlOrNull() != null || track.album.picUrlOrNull() != null

    private fun JsonElement?.picUrlOrNull(): String? =
        ((this as? JsonObject)?.get("picUrl") as? JsonPrimitive)?.contentOrNull

    /** play-history：slimTrack prepend + id 去重 + 截 20（Web recordPlayHistory 同口径） */
    private suspend fun recordPlayHistory(track: Track, deployment: Any?) {
        val entry = HistoryDocCodec.slimTrack(track, json)
        sync.updatePushableDoc(HistoryDocCodec.DOC_PLAY_HISTORY, deployment) { current ->
            HistoryDocCodec.prependDedupCap(
                HistoryDocCodec.elements(current, json),
                entry,
            ).toString()
        }
    }

    /**
     * playlist-history：记播放上下文的归属歌单（`QueueSource.id` = PlaylistIdCodec
     * 路由 id）。`synced_playlist` 活行给 cover/trackCount（Web `userPlaylists.find`
     * 同口径）；查不到 → `QueueSource.name` 快照 stub {id,name}；不可入库 id 跳过。
     */
    private suspend fun recordPlaylistHistory(source: QueueSource?, deployment: Any?) {
        if (source?.type != QueueItemSourceType.PLAYLIST) return
        val id = playlistHistoryId(source.id) ?: return
        val row = store.playlist(id)?.takeUnless { it.deleted }
        val name = row?.name?.takeIf { it.isNotBlank() } ?: source.name
        if (row == null && name.isBlank()) return // 无行且无名——没有渲染面的条目不记
        val entry = HistoryDocCodec.playlistEntryJson(
            HistoryDocCodec.PlaylistEntry(
                id = id,
                name = name,
                coverImgUrl = row?.coverImgUrl,
                trackCount = row?.trackCount,
            ),
        )
        sync.updatePushableDoc(HistoryDocCodec.DOC_PLAYLIST_HISTORY, deployment) { current ->
            HistoryDocCodec.prependDedupCap(
                HistoryDocCodec.elements(current, json),
                entry,
            ).toString()
        }
    }

    /**
     * `QueueSource.id`（PlaylistIdCodec 编码的路由 id）→ 历史条目 id
     *（**Web 库 id 空间**——`doc:meowsync-playlist-history` 与 Web 共写，
     * 跨端 id 去重要同空间）：
     * - `lib_<webId>` → `webId`（synced_playlist 主键即 Web `userPlaylists` id）；
     * - `nc_<数字>` → 数字原文（未入库远端单——Web「播即收藏」会入库记，本端记 stub）；
     * - `srv_<dbId>` → 原样透传（服务端单 id 空间独立，Web 无对应物；
     *   本端 `HistoryViewModel.resolvePlaylistRoute` 前缀透传可导航回）；
     * - 无前缀 → 按 webId 原样兜底（防御未来不走路由编码的调用方）。
     *
     * 不可入库形态 → null（Web 同口径不记）：`single_song_` 分享壳、
     * `local_uploads` 伪单、`nc_` 非数字远端 id、`srv_` 非数字 dbId、
     * 无前缀且非 webId 形态的串。
     */
    internal fun playlistHistoryId(sourceId: String?): String? {
        val raw = sourceId?.takeIf { it.isNotBlank() } ?: return null
        val ref = PlaylistIdCodec.decode(raw)
        val id = when (ref?.scope) {
            PlaylistIdCodec.Scope.LIB -> ref.raw
            // 远端单只收数字 id——非数字远端 id 不可寻址不入库
            PlaylistIdCodec.Scope.NC ->
                ref.raw.takeIf { NETEASE_ID_RE.matches(it) } ?: return null
            PlaylistIdCodec.Scope.SRV ->
                raw.takeIf { ref.raw.toLongOrNull() != null } ?: return null
            null -> raw.takeIf { isWebPlaylistId(it) } ?: return null
        }
        if (id.startsWith(SINGLE_SONG_PREFIX) || id == UPLOADS_PLAYLIST_ID) return null
        return id
    }

    /** Web 库 id 形态：网易数字 id / `local_pl_*` / `saved_queue_*`（single_song_ 壳排除在外） */
    private fun isWebPlaylistId(id: String): Boolean =
        NETEASE_ID_RE.matches(id) ||
            id.startsWith(LOCAL_PL_PREFIX) ||
            id.startsWith(SAVED_QUEUE_PREFIX)

    private companion object {
        // 与 Web `shared/predicates.js` 前缀族同源字面量
        const val SINGLE_SONG_PREFIX = "single_song_"
        const val SAVED_QUEUE_PREFIX = "saved_queue_"
        const val LOCAL_PL_PREFIX = "local_pl_"
        const val UPLOADS_PLAYLIST_ID = "local_uploads"
    }
}
