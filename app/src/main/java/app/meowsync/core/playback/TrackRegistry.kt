package app.meowsync.core.playback

import app.meowsync.core.model.Track
import javax.inject.Inject
import javax.inject.Singleton

/**
 * §9.5 `TrackRegistry`——`Map<trackId, Track>` 应用级共享：
 * `QueueManager` 在队列写入操作时 `putAll`，`StreamUrlResolver` 只读它取 provider 凭据
 *（`bv_/yt_/qq_` id 本身也含最小凭据，registry 命中只是更全）。
 *
 * 容量有界：access-order LRU 挤最旧（2×MAX_QUEUE_SIZE）；队列清空即全清。
 */
@Singleton
class TrackRegistry @Inject constructor() {

    private val lock = Any()
    private val map = object : LinkedHashMap<String, Track>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track>?): Boolean =
            size > MAX_ENTRIES
    }

    val size: Int get() = synchronized(lock) { map.size }

    fun get(trackId: String): Track? = synchronized(lock) { map[trackId] }

    fun put(track: Track) = synchronized(lock) { map[track.id] = track }

    fun putAll(tracks: Iterable<Track>) = synchronized(lock) {
        tracks.forEach { map[it.id] = it }
    }

    /** 孤儿清理：只保留仍在队列内的 trackId（同 id 多实例共享，故按 id 集合保留） */
    fun retainOnly(trackIds: Set<String>) = synchronized(lock) {
        map.keys.retainAll(trackIds)
    }

    fun clear() = synchronized(lock) { map.clear() }

    companion object { const val MAX_ENTRIES = 2 * QueueManager.MAX_QUEUE_SIZE }
}
