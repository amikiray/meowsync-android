package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.model.Track
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * §9.5 `TrackRegistry`——`Map<trackId, Track>` 应用级共享：
 * `QueueManager` 在队列写入操作时 `putAll`，`StreamUrlResolver` 只读它取 provider 凭据
 *（`bv_/yt_/qq_` id 本身也含最小凭据，registry 命中只是更全）。
 *
 * 容量有界：access-order LRU 挤最旧（2×MAX_QUEUE_SIZE）；队列清空即全清。
 *
 * T6c KMP 化：`synchronized + access-order LinkedHashMap`（JVM）→
 * `AtomicReference<map>` 不可变快照 CAS（SessionCookies 同式）——LinkedHashMap
 * 迭代序=插入序，命中项「摘除并回插尾端」复刻 access-order 提新；逐次写后
 * 容量检查挤最旧（key 集首项=最旧），`removeEldestEntry` 同口径。
 */
@OptIn(ExperimentalAtomicApi::class)
class TrackRegistry {

    private val map = AtomicReference<Map<String, Track>>(emptyMap())

    /** access-order 提新：key 摘除后回插尾端（JVM access-order LinkedHashMap 等价序） */
    private fun MutableMap<String, Track>.touch(key: String, value: Track) {
        remove(key)
        put(key, value)
    }

    private fun evictIfOverflow(m: MutableMap<String, Track>) {
        if (m.size > MAX_ENTRIES) m.keys.firstOrNull()?.let(m::remove)
    }

    private inline fun update(block: (MutableMap<String, Track>) -> Unit) {
        while (true) {
            val cur = map.load()
            val next = LinkedHashMap<String, Track>(cur.size + 1)
            next.putAll(cur)
            block(next)
            if (map.compareAndSet(cur, next)) return
        }
    }

    private inline fun <T> read(block: (Map<String, Track>) -> T): T = map.load().let(block)

    val size: Int get() = read { it.size }

    fun get(trackId: String): Track? {
        while (true) {
            val cur = map.load()
            val t = cur[trackId] ?: return null
            val next = LinkedHashMap<String, Track>(cur.size + 1)
            next.putAll(cur)
            next.touch(trackId, t)
            if (map.compareAndSet(cur, next)) return t
        }
    }

    fun put(track: Track) = update { it.touch(track.id, track); evictIfOverflow(it) }

    fun putAll(tracks: Iterable<Track>) = update { m ->
        tracks.forEach { m.touch(it.id, it); evictIfOverflow(m) }
    }

    /** 孤儿清理：只保留仍在队列内的 trackId（同 id 多实例共享，故按 id 集合保留） */
    fun retainOnly(trackIds: Set<String>) = update { it.keys.retainAll(trackIds) }

    fun clear() {
        while (true) {
            val cur = map.load()
            if (map.compareAndSet(cur, emptyMap())) return
        }
    }

    companion object { const val MAX_ENTRIES = 2 * QueueManager.MAX_QUEUE_SIZE }
}
