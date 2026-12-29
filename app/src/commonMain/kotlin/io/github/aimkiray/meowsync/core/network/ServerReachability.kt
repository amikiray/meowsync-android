package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.ktor.http.Url
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 真流量证活窗口：窗口内同 host:port contact 成立即跳过看门狗本轮探测 */
private const val FRESH_CONTACT_MS = 30_000L

/** 前台可达态探测间隔 */
private const val REACHABLE_PROBE_MS = 60_000L

/** 前台不可达态初始探测间隔（指数退避起跳，封顶 UNREACHABLE_PROBE_MAX_MS） */
private const val UNREACHABLE_PROBE_INITIAL_MS = 6_000L

/** 前台不可达态探测退避上限 */
private const val UNREACHABLE_PROBE_MAX_MS = 60_000L

/** 单轮探测总时限——超时按失败写 false（DNS 类长挂不该冻结看门狗循环） */
private const val PROBE_TIMEOUT_MS = 15_000L

/**
 * 服务器可达性——OfflineBanner「离线」语义真源：**本 app 的离线 = meowsync 服务器不可达**。
 *
 * 统一收口至 commonMain（Android 与 iOS 共用同一套看门狗、单调时钟与原子 contact 快照）：
 * - 真流量证活：HTTP 拦截器 / 传输插件对 server host:port 拿到任意 HTTP 响应即 [noteContact]；
 *   使用单一 [AtomicReference] 保存 `(host, port, mark)` 不可变快照，杜绝三字段分离导致的撕裂读。
 * - 失败裁决：IO 失败调用 [noteFailure] 作废新鲜度并 poke 看门狗重探（不直接闪离线横幅）。
 * - 后台零轮询：仅在 [isForeground] 为 true 时执行定时探活，退后台立即挂起等待回前台，避免后台唤醒 CPU 与基带。
 * - 离线免探测与不可达指数退避：无网络时直接标记不可达并挂起至联网恢复；在线但服务端不可达时在前台按 6s→12s→24s→48s→60s 退避。
 * - 初值 `true` 乐观防冷启闪横幅；首个探测失败会即时纠正。
 */
@OptIn(ExperimentalAtomicApi::class)
class ServerReachability(
    private val pingRepository: () -> PingRepository,
    private val serverUrlProvider: ServerUrlProvider,
    private val connectivity: ConnectivityObserver,
    scope: CoroutineScope,
    private val isForeground: StateFlow<Boolean> = MutableStateFlow(true),
    private val serverUrlChanges: Flow<String>? = null,
) {
    private data class Contact(
        val host: String,
        val port: Int,
        val mark: TimeSource.Monotonic.ValueTimeMark,
    )

    private val _reachable = MutableStateFlow(true)

    /** true = 服务器可达（乐观初值——首个探测失败会即时纠正） */
    val reachable: StateFlow<Boolean> = _reachable

    /** 看门狗唤醒口：noteFailure / 连通性边沿 / 换服 / 前后台切换唤醒 */
    private val pokes = Channel<Unit>(Channel.CONFLATED)

    /** 最近一次 server host:port HTTP 应答原子快照（null = 无/已作废） */
    private val lastContact = AtomicReference<Contact?>(null)

    /** 连续不可达探测计数（用于前台指数退避，成功/回前台/网络或地址变更时归零） */
    private val unreachableStreak = AtomicInt(0)

    init {
        scope.launch {
            var firstRun = true
            while (true) {
                if (!isForeground.value) {
                    isForeground.first { it }
                    unreachableStreak.store(0)
                    while (pokes.tryReceive().isSuccess) {}
                    firstRun = true
                }
                if (!firstRun) {
                    waitNextBeat()
                    if (!isForeground.value) continue
                }
                firstRun = false
                while (pokes.tryReceive().isSuccess) {}
                val base = serverUrlProvider.currentHttpUrlString()
                try {
                    probeOnce(base)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // 探测路径异常不杀看门狗循环，下一拍重试
                }
            }
        }
        scope.launch {
            connectivity.isOnline
                .distinctUntilChanged()
                .drop(1)
                .collect { online ->
                    unreachableStreak.store(0)
                    if (!online) {
                        lastContact.store(null)
                        _reachable.value = false
                    }
                    poke()
                }
        }
        scope.launch {
            isForeground
                .drop(1)
                .collect { fg ->
                    if (fg) unreachableStreak.store(0)
                    // 仅唤醒等待以立即休眠或恢复探测，不作废新鲜的真流量 contact
                    pokes.trySend(Unit)
                }
        }
        serverUrlChanges?.let { changes ->
            scope.launch {
                changes
                    .distinctUntilChanged()
                    .drop(1)
                    .collect {
                        unreachableStreak.store(0)
                        poke()
                    }
            }
        }
    }

    private suspend fun waitNextBeat() {
        val base = serverUrlProvider.currentHttpUrlString()
        if (!connectivity.isOnlineNow() || (base == null && serverUrlChanges != null)) {
            pokes.receive()
            return
        }
        val intervalMs = nextProbeIntervalMs(_reachable.value, unreachableStreak.load())
        withTimeoutOrNull(intervalMs) { pokes.receive() }
    }

    /**
     * 对 server host:port 拿到任意 HTTP 响应（含 4xx/5xx——服务器活着）时记账。
     * 先复核 (host, port) 仍匹配当前 serverUrlProvider，避免切服后旧服在途应答污染新服状态。
     */
    fun noteContact(host: String, port: Int) {
        val cur = serverUrlProvider.currentHttpUrlString()
            ?.let { runCatching { Url(it) }.getOrNull() } ?: return
        val normalizedHost = normalizeHost(host)
        if (normalizedHost.isEmpty() || normalizeHost(cur.host) != normalizedHost || cur.port != port) return
        lastContact.store(Contact(host = normalizedHost, port = port, mark = TimeSource.Monotonic.markNow()))
        unreachableStreak.store(0)
        _reachable.value = true
    }

    /** IO 失败：作废新鲜度记账并 poke 看门狗（前台即刻重探，后台留待回前台）。 */
    fun noteFailure() {
        unreachableStreak.store(0)
        poke()
    }

    private fun poke() {
        lastContact.store(null)
        pokes.trySend(Unit)
    }

    private suspend fun probeOnce(base: String?) {
        if (base == null) return
        if (!connectivity.isOnlineNow()) {
            _reachable.value = false
            return
        }
        val probeStart = TimeSource.Monotonic.markNow()
        val baseUrl = runCatching { Url(base) }.getOrNull()
        val baseHost = baseUrl?.let { normalizeHost(it.host) }
        val contact = lastContact.load()
        if (contact != null && baseUrl != null &&
            contact.host == baseHost && contact.port == baseUrl.port &&
            (probeStart - contact.mark).inWholeMilliseconds < FRESH_CONTACT_MS
        ) {
            unreachableStreak.store(0)
            return
        }
        val result = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            pingRepository().ping(base).toReachable()
        } ?: false
        // 探测期间若已切换服务器，丢弃旧服探活结果
        if (serverUrlProvider.currentHttpUrlString() != base) return
        val after = lastContact.load()
        if (after != null && after.mark > probeStart && baseUrl != null &&
            after.host == baseHost && after.port == baseUrl.port
        ) {
            return
        }
        if (result) {
            unreachableStreak.store(0)
        } else {
            val next = (unreachableStreak.load() + 1).coerceAtMost(MAX_BACKOFF_STREAK)
            unreachableStreak.store(next)
        }
        _reachable.value = result
    }

    internal companion object {
        private const val MAX_BACKOFF_STREAK = 5

        fun nextProbeIntervalMs(reachable: Boolean, unreachableStreak: Int): Long {
            if (reachable) return REACHABLE_PROBE_MS
            val shift = (unreachableStreak - 1).coerceIn(0, 4)
            return minOf(UNREACHABLE_PROBE_MAX_MS, UNREACHABLE_PROBE_INITIAL_MS shl shift)
        }
    }
}

/**
 * 探活结果 → 可达性映射：[PingResult.Ok] 与 [PingResult.Fail.Http]（拿到 HTTP
 * 响应即服务器活着，含 4xx/5xx）→ true；其余失败归不可达。
 */
internal fun PingResult.toReachable(): Boolean = when (this) {
    PingResult.Ok -> true
    is PingResult.Fail.Http -> true
    else -> false
}
