package io.github.aimkiray.meowsync.feature.home

import io.github.aimkiray.meowsync.core.data.PlaylistCacheRepository
import io.github.aimkiray.meowsync.core.data.SyncedPlaylistEntity
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.util.NETEASE_ID_RE
import io.github.aimkiray.meowsync.feature.playlist.NeteasePlaylistTracks
import io.github.aimkiray.meowsync.feature.playlist.PlaylistDoc
import io.github.aimkiray.meowsync.ui.components.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/** Cover Flow backside data state; loading stays scoped to the flipped card. */
sealed interface CoverFlowBacksideResult {
    val playlistId: String

    data class Loading(override val playlistId: String) : CoverFlowBacksideResult

    data class Ready(
        override val playlistId: String,
        val title: String,
        val subtitle: String,
        val tracks: List<Track>,
    ) : CoverFlowBacksideResult

    data class Unavailable(
        override val playlistId: String,
        val reason: String?,
    ) : CoverFlowBacksideResult
}

/**
 * Exact document identity: the raw json string itself. A 32-bit
 * `rawJson.hashCode()` is not an identity — colliding documents with equal
 * `updatedAt` would alias in both the `distinctUntilChangedBy` gate (stale
 * content never reloads) and the cache map (wrong playlist tracks served).
 * The string reference is shared with the entity row, so exactness costs no
 * extra document copies.
 */
private data class CoverFlowBacksideCacheKey(
    val playlistId: String,
    val updatedAt: Long,
    val rawJson: String,
    val deleted: Boolean,
)

/**
 * Loader boundary for Cover Flow backsides. It observes exactly the selected
 * `synced_playlist` row, expands embedded documents through [PlaylistDoc], and
 * only then uses the shared Netease member fetcher for stripped remote docs.
 * Ready results are cached in a tiny insertion/LRU-like memory map; there is no
 * browse-time prefetch path in this class.
 */
class CoverFlowBacksideLoader(
    private val playlistCache: PlaylistCacheRepository,
    private val music: MusicRepository,
    private val json: Json,
    private val cacheLimit: Int = 8,
) {
    private val cacheMutex = Mutex()
    private val cache = LinkedHashMap<CoverFlowBacksideCacheKey, CoverFlowBacksideResult.Ready>()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(rawPlaylistId: String): Flow<CoverFlowBacksideResult> = flow {
        emit(CoverFlowBacksideResult.Loading(rawPlaylistId))
        emitAll(
            playlistCache.observePlaylist(rawPlaylistId)
                .distinctUntilChangedBy { entity ->
                    entity?.let {
                        CoverFlowBacksideCacheKey(
                            playlistId = it.playlistId,
                            updatedAt = it.updatedAt,
                            rawJson = it.rawJson,
                            deleted = it.deleted,
                        )
                    }
                }
                .transformLatest { entity ->
                    val hit = entity?.takeIf { !it.deleted }?.let { e ->
                        cached(
                            CoverFlowBacksideCacheKey(
                                playlistId = rawPlaylistId,
                                updatedAt = e.updatedAt,
                                rawJson = e.rawJson,
                                deleted = e.deleted,
                            ),
                        )
                    }
                    if (hit != null) {
                        emit(hit)
                    } else {
                        emit(CoverFlowBacksideResult.Loading(rawPlaylistId))
                        emit(load(rawPlaylistId, entity))
                    }
                },
        )
    }.catch { e ->
        emit(CoverFlowBacksideResult.Unavailable(rawPlaylistId, e.userMessage()))
    }.flowOn(Dispatchers.Default)

    private suspend fun load(
        rawPlaylistId: String,
        entity: SyncedPlaylistEntity?,
    ): CoverFlowBacksideResult {
        if (entity == null || entity.deleted) {
            return CoverFlowBacksideResult.Unavailable(rawPlaylistId, "歌单不存在或已删除")
        }
        val key = CoverFlowBacksideCacheKey(
            playlistId = rawPlaylistId,
            updatedAt = entity.updatedAt,
            rawJson = entity.rawJson,
            deleted = entity.deleted,
        )
        cached(key)?.let { return it }
        return try {
            val doc = PlaylistDoc.rawObject(entity.rawJson, json)
                ?: return CoverFlowBacksideResult.Unavailable(rawPlaylistId, "歌单数据解析失败")
            val parsed = if (PlaylistDoc.hasEmbeddedTracks(doc)) {
                PlaylistDoc.parse(doc, json)
            } else {
                val remoteId = PlaylistDoc.neteasePlaylistId(doc)
                    ?.takeIf { NETEASE_ID_RE.matches(it) }
                    ?: rawPlaylistId.takeIf { NETEASE_ID_RE.matches(it) }
                if (remoteId == null) {
                    PlaylistDoc.parse(doc, json)
                } else {
                    val detail = music.playlistDetail(remoteId)
                        ?: return CoverFlowBacksideResult.Unavailable(rawPlaylistId, "远端歌单不存在或不可见")
                    val tracks = NeteasePlaylistTracks.fetch(music, json, remoteId, detail)
                    if (tracks.isEmpty() &&
                        (detail.trackCount > 0 || !detail.trackIds.isNullOrEmpty())
                    ) {
                        return CoverFlowBacksideResult.Unavailable(rawPlaylistId, "歌单曲目加载失败")
                    }
                    PlaylistDoc.parse(doc, json, fetchedTracks = tracks)
                }
            }
            val ready = CoverFlowBacksideResult.Ready(
                playlistId = rawPlaylistId,
                title = parsed.name.ifBlank { entity.name },
                subtitle = "${parsed.tracks.size} 首",
                tracks = parsed.tracks,
            )
            storeCached(key, ready)
            ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoverFlowBacksideResult.Unavailable(rawPlaylistId, e.userMessage())
        }
    }

    private suspend fun cached(
        key: CoverFlowBacksideCacheKey,
    ): CoverFlowBacksideResult.Ready? = cacheMutex.withLock {
        val hit = cache.remove(key) ?: return@withLock null
        // Reinsert at the tail so capped eviction approximately follows recency
        // without relying on JVM-only access-order LinkedHashMap in commonMain.
        cache[key] = hit
        hit
    }

    private suspend fun storeCached(
        key: CoverFlowBacksideCacheKey,
        value: CoverFlowBacksideResult.Ready,
    ) = cacheMutex.withLock {
        cache.remove(key)
        cache[key] = value
        while (cache.size > cacheLimit) {
            val eldest = cache.keys.firstOrNull() ?: break
            cache.remove(eldest)
        }
    }
}
