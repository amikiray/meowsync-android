package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.ktor.http.Url
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 真流量证活窗口：窗口内同 host:port contact 成立即跳过看门狗本轮探测 */
private const val FRESH_CONTACT_MS = 30_000L

/** 可达态探测间隔 */
private const val REACHABLE_PROBE_MS = 45_000L

/** 不可达态探测间隔——缩短窗口换断线快速恢复体验 */
private const val UNREACHABLE_PROBE_MS = 6_000L

/** 单轮探测总时限——超时按失败写 false（DNS 类长挂不该冻结看门狗循环） */
private const val PROBE_TIMEOUT_MS = 15_000L

/** 休眠分段粒度：serverUrl 变更靠分段轮询发现 */
private const val BASE_RECHECK_MS = 1_000L

/**
 * 服务器可达性——OfflineBanner「离线」语义真源：**本 app 的离线 = meowsync 服务器不可达**。
 *
 * 统一收口至 commonMain（Android 与 iOS 共用同一套看门狗、单调时钟与原子 contact 快照）：
 * - 真流量证活：HTTP 拦截器 / 传输插件对 server host:port 拿到任意 HTTP 响应即 [noteContact]；
 *   使用单一 [AtomicReference] 保存 `(host, port, mark)` 不可变快照，杜绝三字段分离导致的撕裂读。
 * - 失败裁决：IO 失败调用 [noteFailure] 作废新鲜度并 poke 看门狗立刻重探（不直接闪离线横幅）。
 * - 看门狗自适应间隔：可达 45s / 不可达 6s；base 变更或连通性边沿翻转立即唤醒重探。
 * - 初值 `true` 乐观防冷启闪横幅；首个探测失败会即时纠正。
 */
@OptIn(ExperimentalAtomicApi::class)
class ServerReachability(
    private val pingRepository: () -> PingRepository,
    private val serverUrlProvider: ServerUrlProvider,
    connectivity: ConnectivityObserver,
    scope: CoroutineScope,
) {
    private data class Contact(
        val host: String,
        val port: Int,
        val mark: TimeSource.Monotonic.ValueTimeMark,
    )

    private val _reachable = MutableStateFlow(true)

    /** true = 服务器可达（乐观初值——首个探测失败会即时纠正） */
    val reachable: StateFlow<Boolean> = _reachable

    /** 看门狗唤醒口：noteFailure / 连通性边沿 poke 即刻重探 */
    private val pokes = Channel<Unit>(Channel.BUFFERED)

    /** 最近一次 server host:port HTTP 应答原子快照（null = 无/已作废） */
    private val lastContact = AtomicReference<Contact?>(null)

    init {
        scope.launch {
            var lastProbedBase: String? = null
            while (true) {
                if (serverUrlProvider.currentHttpUrlString() == lastProbedBase) {
                    waitNextBeat(lastProbedBase)
                }
                while (pokes.tryReceive().isSuccess) {}
                lastProbedBase = serverUrlProvider.currentHttpUrlString()
                try {
                    probeOnce(lastProbedBase)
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
                .collect { poke() }
        }
    }

    private suspend fun waitNextBeat(probedBase: String?) {
        val intervalMs =
            if (_reachable.value) REACHABLE_PROBE_MS else UNREACHABLE_PROBE_MS
        val deadline = TimeSource.Monotonic.markNow() + intervalMs.milliseconds
        while (true) {
            val remainMs = (deadline - TimeSource.Monotonic.markNow()).inWholeMilliseconds
            if (remainMs <= 0L) return
            val poked = withTimeoutOrNull(minOf(remainMs, BASE_RECHECK_MS)) {
                pokes.receive()
            } != null
            if (poked || serverUrlProvider.currentHttpUrlString() != probedBase) return
        }
    }

    /**
     * 对 server host:port 拿到任意 HTTP 响应（含 4xx/5xx——服务器活着）时记账。
     * 先复核 (host, port) 仍匹配当前 serverUrlProvider，避免切服后旧服在途应答污染新服状态。
     */
    fun noteContact(host: String, port: Int) {
        val cur = serverUrlProvider.currentHttpUrlString()
            ?.let { runCatching { Url(it) }.getOrNull() } ?: return
        if (cur.host != host || cur.port != port) return
        lastContact.store(Contact(host = host, port = port, mark = TimeSource.Monotonic.markNow()))
        _reachable.value = true
    }

    /** IO 失败：作废新鲜度记账并 poke 看门狗立刻探测裁决。 */
    fun noteFailure() = poke()

    private fun poke() {
        lastContact.store(null)
        pokes.trySend(Unit)
    }

    private suspend fun probeOnce(base: String?) {
        if (base == null) return
        val probeStart = TimeSource.Monotonic.markNow()
        val baseUrl = runCatching { Url(base) }.getOrNull()
        val contact = lastContact.load()
        if (contact != null && baseUrl != null &&
            contact.host == baseUrl.host && contact.port == baseUrl.port &&
            (probeStart - contact.mark).inWholeMilliseconds < FRESH_CONTACT_MS
        ) {
            return
        }
        val result = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            pingRepository().ping(base).toReachable()
        } ?: false
        // 探测期间若已切换服务器，丢弃旧服探活结果
        if (serverUrlProvider.currentHttpUrlString() != base) return
        val after = lastContact.load()
        if (after != null && after.mark > probeStart && baseUrl != null &&
            after.host == baseUrl.host && after.port == baseUrl.port
        ) {
            return
        }
        _reachable.value = result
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
