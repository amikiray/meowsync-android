package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.playback.StreamUrlResolver.ResolveSnapshot
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/**
 * §3.2 邻曲预热**调度核心**——`StreamPrefetcher` 的跨端公共部分（P0 上提，
 * 原 android/ios 两端 actual 各一份近逐字实现合并为单源）。
 *
 * 语义契约（两端平台壳 `StreamPrefetcher` 同守）：collect `queueManager.queueState`，
 * 在 `items`/`currentIndex`/`loopMode` 变化时对「下一曲 + 上一曲」做
 * `resolver.resolve()` + 首字节 GET——服务端三端点 10min 正缓存（§2）与
 * TCP/TLS/302 链路在用户切歌前备好。`start()` 幂等；预热全链异常静默吞掉
 * （协作取消不吞）。
 *
 * 平台壳只供传输段：覆写 [defaultWarmFirstByte]（android=okhttp 派生禁跳转
 * 实例+15s callTimeout；iOS=ktor `followRedirects=false` client+15s
 * requestTimeout），首字节 GET 禁跳转并将 3xx `Location` 连同解析快照回写。
 *
 * 红线（§3.3）：只读 `queueManager.queueState`，绝不碰 `QueuePlayer`/
 * `QueueManager.mutex`；预热并发 ≤2 协程、零副作用。
 *
 * 原三分叉统一（F-06 漂移合并）：
 * - 计数器/世代号：`kotlin.concurrent.atomics`（JVM 即 `java.util.concurrent.atomic`
 *   同源实现——`compareAndSet`/`incrementAndFetch`/`load` 逐语义等价）；
 * - 同批同曲去重：`scheduleBatch` 入口 `targets.distinctBy { it.track.id }` 单点完成，
 *   配合 `batchJob.cancel()` 与 `generation` 世代栅栏消除跨批取消竞态；
 * - `batchJob`：`AtomicReference` 承载原 android `@Volatile var` 同序可见性
 *   （仓内 `@Volatile`→common 迁移惯例；iOS 原裸 var 语义是原子面的子集）。
 */
@OptIn(ExperimentalAtomicApi::class)
open class PrefetcherCore(
    private val queueManager: QueueManager,
    private val resolver: StreamUrlResolver,
    private val scope: CoroutineScope,
) {

    private val started = AtomicBoolean(false)

    /** 世代令牌——每批 ++，旧批 Job cancel；发射与检查跨线程，须原子量保证可见性 */
    private val generation = AtomicLong(0)

    /**
     * 当前批 supervisor Job——`AtomicReference` 承载原 android `@Volatile var`
     * 同序可见性（发射与检查跨线程/跨平台；`load`/`store` 与 volatile 读写同
     * 序语义，JVM 同源实现）。仅在 collect 协程内换批，原子面是保守冗余但
     * 保留 android 侧原保证不降级。
     */
    private val batchJob = AtomicReference<Job?>(null)
    private var collectJob: Job? = null

    /**
     * 首字节 GET 段——internal 可变供单测注入计数/挂起 fake（默认实参=平台壳
     * 覆写的 [defaultWarmFirstByte] 传输实现）。抽成可替换 lambda：单测不必为
     * 断言调用面起 MockWebServer/真 client（默认实现另有平台测试直调覆盖）。
     */
    internal var warmFirstByte: suspend (String, String, ResolveSnapshot) -> Unit =
        { trackId, url, snapshot -> defaultWarmFirstByte(trackId, url, snapshot) }

    protected open suspend fun defaultWarmFirstByte(trackId: String, url: String, snapshot: ResolveSnapshot) {
    }

    /** 启动配置变更观察（独立于 prefetcher.start，底层 AtomicBoolean 保证幂等） */
    internal fun ensureObservingConfiguration() {
        scope.launch { resolver.observeConfiguration() }
    }

    /** 幂等启动：开始 collect 队列态与播放意图（仅在有播放意图时预热邻曲，冷启暂停恢复/暂停态零打网） */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        collectJob = scope.launch {
            launch(start = CoroutineStart.UNDISPATCHED) { resolver.observeConfiguration() }
            val activeIntent = queueManager.playback
                .map { it.playingIntent || it.isPlaying }
                .distinctUntilChanged()
            combine(queueManager.queueState, activeIntent) { state, active ->
                if (!active) {
                    Triple(-1, state.loopMode, emptyList())
                } else {
                    Triple(
                        state.currentIndex,
                        state.loopMode,
                        prefetchTargets(state.items, state.currentIndex, state.loopMode),
                    )
                }
            }
                .distinctUntilChanged { (oldIdx, oldLoop, oldTargets), (newIdx, newLoop, newTargets) ->
                    oldIdx == newIdx &&
                        oldLoop == newLoop &&
                        oldTargets.size == newTargets.size &&
                        oldTargets.indices.all { i -> oldTargets[i].queueId == newTargets[i].queueId }
                }
                .collect { (_, _, targets) -> scheduleBatch(targets) }
        }
    }

    private fun scheduleBatch(targets: List<QueueItem>) {
        val gen = generation.incrementAndFetch()
        batchJob.load()?.cancel()                    // 世代作废：旧批协程整体取消
        val uniqueTargets = targets.distinctBy { it.track.id }
        if (uniqueTargets.isEmpty()) {
            batchJob.store(null)
            return
        }
        batchJob.store(scope.launch {
            // supervisorScope：单目标失败不连坐另一目标（双曲并发隔离）
            supervisorScope {
                for (item in uniqueTargets) launch { prefetchOne(item, gen) }
            }
        })
    }

    /** 单目标：`resolve`（走 §3.1 正缓存）→ http(s) 终链才发首字节 GET */
    private suspend fun prefetchOne(item: QueueItem, gen: Long) {
        val trackId = item.track.id
        try {
            if (gen != generation.load()) return     // 批已作废——不发起解析
            val snapshot = resolver.resolveEpochSnapshot(trackId)
            val resolved = resolver.resolve(snapshot)
            // file:/content:/其他 scheme 跳过 GET——本地工件无需预热
            val scheme = resolved.uri.substringBefore(':', "")
            if (scheme != "http" && scheme != "https") return
            if (!resolver.isCurrent(snapshot) || gen != generation.load()) return
            warmFirstByte(trackId, resolved.uri, snapshot)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
        }
    }

    companion object {
        /** 首字节 GET 超时上限——只等链路建立（平台壳传输段共用上限值） */
        const val WARM_CALL_TIMEOUT_MS = 15_000L

        /** 预热 body 消费上限：200 全量/未知长度只抽首段即弃（S3-4 截断记档——平台壳 drain 段共用） */
        const val WARM_DRAIN_CAP_BYTES = 8L * 1024

        /**
         * §3.2 预热目标计算（纯函数，单测直测）：`currentIndex+1` 下一曲优先，
         * `currentIndex-1` 上一曲兜底——双向都可能是用户去向。
         * S3-2：`loopMode != NONE` 时按下标模 size 回卷（队尾 next→队首、队首
         * prev→队尾），NONE 保持越界 `getOrNull` 自然落空。回卷后 next/prev 可能
         * 撞同格（双曲队列）或撞 `currentIndex` 本身（单曲队列）——去重且排除当前曲。
         */
        internal fun prefetchTargets(
            items: List<QueueItem>,
            currentIndex: Int,
            loopMode: LoopMode,
        ): List<QueueItem> {
            if (loopMode == LoopMode.NONE || items.isEmpty() || currentIndex !in items.indices) {
                return listOfNotNull(
                    items.getOrNull(currentIndex + 1),
                    items.getOrNull(currentIndex - 1),
                )
            }
            val size = items.size
            val nextIdx = (currentIndex + 1) % size
            val prevIdx = (currentIndex - 1 + size) % size
            return buildList {
                if (nextIdx != currentIndex) add(items[nextIdx])
                if (prevIdx != currentIndex && prevIdx != nextIdx) add(items[prevIdx])
            }
        }
    }
}
