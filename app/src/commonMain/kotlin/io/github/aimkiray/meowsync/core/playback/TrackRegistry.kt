package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.download.PlatformLock
import io.github.aimkiray.meowsync.core.download.withLock
import io.github.aimkiray.meowsync.core.model.Track

/**
 * §9.5 `TrackRegistry`——`Map<trackId, Track>` 应用级共享：
 * `QueueManager` 在队列写入操作时 `putAll`，`StreamUrlResolver` 只读它取 provider 凭据。
 * 容量有界：access-order LRU 挤最旧（2×MAX_QUEUE_SIZE）；队列清空即全清。
 */
class TrackRegistry {

    private val lock = PlatformLock()
    private val map = LinkedHashMap<String, Track>()

    private fun touchLocked(key: String, value: Track) {
        map.remove(key)
        map[key] = value
    }

    private fun evictIfOverflowLocked() {
        while (map.size > MAX_ENTRIES) {
            val eldest = map.keys.firstOrNull() ?: break
            map.remove(eldest)
        }
    }

    val size: Int get() = lock.withLock { map.size }

    fun get(trackId: String): Track? = lock.withLock {
        val t = map[trackId] ?: return@withLock null
        touchLocked(trackId, t)
        t
    }

    fun put(track: Track) = lock.withLock {
        touchLocked(track.id, track)
        evictIfOverflowLocked()
    }

    fun putAll(tracks: Iterable<Track>) = lock.withLock {
        tracks.forEach { touchLocked(it.id, it) }
        evictIfOverflowLocked()
    }

    /** 孤儿清理：只保留仍在队列内的 trackId（同 id 多实例共享，故按 id 集合保留） */
    fun retainOnly(trackIds: Set<String>) = lock.withLock {
        map.keys.retainAll(trackIds)
    }

    fun clear() = lock.withLock {
        map.clear()
    }

    companion object { const val MAX_ENTRIES = 2 * QueueManager.MAX_QUEUE_SIZE }
}
