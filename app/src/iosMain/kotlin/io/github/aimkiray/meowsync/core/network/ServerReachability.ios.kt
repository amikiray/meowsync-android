package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
import io.ktor.http.Url
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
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

/** 休眠分段粒度：serverUrl 写不通知看门狗，base 变更靠分段轮询发现 */
private const val BASE_RECHECK_MS = 1_000L

/**
 * 服务器可达性 iOS actual——OfflineBanner「离线」语义真源：**本 app 的离线 =
 * meowsync 服务器不可达**。机制逐环镜像 androidMain actual（见其 KDoc 全貌）：
 *
 * - 真流量证活：common 传输插件（`meowSyncHttpClient` 的 MeowSyncTransport
 *   插件——等价 android `ServerContactInterceptor`）对 server host:port 拿到
 *   任意 HTTP 响应（含 4xx）即 [noteContact]——host/port 由插件传 request.url
 *   实拍；FRESH 窗口内看门狗不重复探测；
 * - 失败裁决：IO 失败（非取消、非 ApiException）经 [noteFailure] 只作废新鲜度
 *   记账并 poke 立刻探测——单请求抖动不直接置 false；
 * - 看门狗自适应间隔：可达 45s / 不可达 6s；被 poke 即刻重探；serverUrl 未配置
 *   时跳过探测、reachable 保持现状；
 * - base 变更唤醒：`SettingsRepository.setServerUrl` 双写不落通知——休眠按
 *   [BASE_RECHECK_MS] 分段轮询 `currentHttpUrlString`，变更即提前醒；
 * - 探测健壮性：单轮 `withTimeoutOrNull(15s)` 超时按失败写 false；循环体
 *   catch Throwable 兜底（CancellationException 照常传播）；探测在途期间到来
 *   的 noteContact 证据不被写回覆盖；
 * - 连通性边沿戳探测：`ConnectivityObserver.isOnline` 值翻转（双向）即 poke
 *   重估——NWPathMonitor 无 `NET_CAPABILITY_VALIDATED` 等价（路径 satisfied
 *   ≠ 服务器可达），边沿只作「网络环境变了、该重估了」信号，与 android 分工同构；
 * - host:port 归属判定径与插件 `Url.sameServerAs` 同（ktor `Url.host`/`port`
 *   生效端口）；base 以归一化 String 比较（`normalizeHttpUrlOrNull` 产物重解析
 *   必成，String 等值≈android `HttpUrl` 等值）。
 *
 * 初值 true 乐观防冷启动闪横幅——首个探测失败会即时纠正。
 *
 * `pingRepository` 以惰性槽（`() ->`）破 DI 环：PingRepository → HttpClient →
 * transport `onServerContact` 记账 → 本类（看门狗首探发生在图建完之后，无早取）。
 * `@Volatile` 域换 `kotlin.concurrent.atomics`（K/N 无 volatile 字段）。
 */
@OptIn(ExperimentalAtomicApi::class)
actual class ServerReachability(
    private val pingRepository: () -> PingRepository,
    private val serverUrlProvider: ServerUrlProvider,
    connectivity: ConnectivityObserver,
    scope: CoroutineScope,
) {
    private val _reachable = MutableStateFlow(true)

    /** true = 服务器可达（乐观初值——首个探测失败会即时纠正） */
    actual val reachable: StateFlow<Boolean> = _reachable

    /** 看门狗唤醒口：noteFailure/边沿 poke 即刻重探（缓冲不丢唤醒；积存合并一拍） */
    private val pokes = Channel<Unit>(Channel.BUFFERED)

    /** 最近一次 server host:port HTTP 应答单调时间戳（null = 无/已作废）；ktor 回调线程写、看门狗读 */
    private val lastContactMark = AtomicReference<TimeSource.Monotonic.ValueTimeMark?>(null)

    /** contact 归属 host:port：base 变更（含同 host 换端口）后旧 contact 不算数 */
    private val lastContactHost = AtomicReference<String?>(null)
    private val lastContactPort = AtomicInt(-1)

    init {
        scope.launch {
            var lastProbedBase: String? = null
            while (true) {
                // base 变更立即探不等间隔：setServerUrl 不通知看门狗，可达态
                // cadence 45s 下换 host 收敛太慢（休眠期变更由 waitNextBeat 兜底）
                if (serverUrlProvider.currentHttpUrlString() == lastProbedBase) {
                    waitNextBeat(lastProbedBase)
                }
                // 积存 poke 合并为一拍探测——Channel 缓冲不丢唤醒，但连发不该连探
                while (pokes.tryReceive().isSuccess) {}
                lastProbedBase = serverUrlProvider.currentHttpUrlString()
                try {
                    probeOnce(lastProbedBase)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // 探测路径异常不杀看门狗循环——reachable 冻结比少一跳更糟
                }
            }
        }
        // OS 连通性边沿戳探测：值翻转（不管方向）即 poke。drop(1) 跳存量首帧：
        // 看门狗起步已探一轮，首帧再 poke 只多一次冗余探测。iOS 侧
        // `isOnline` 占位初值恒 false（IosConnectivityObserver——NWPathMonitor
        // 首张真实 path 到达即构成翻转沿），首沿恒 poke、冷启多一发探测属预期
        scope.launch {
            connectivity.isOnline
                .distinctUntilChanged()
                .drop(1)
                .collect { poke() }
        }
    }

    /**
     * 休眠一拍：到点 / poke 戳醒 / base 变更，先到先醒。base 变更发现靠分段
     * 轮询（[BASE_RECHECK_MS] 粒度——`currentHttpUrlString` 读内存态，代价可忽略）。
     */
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
        lastContactHost.store(host)
        lastContactPort.store(port)
        lastContactMark.store(TimeSource.Monotonic.markNow())
        _reachable.value = true
    }

    /**
     * 对 server host:port 的 IO 失败：不直接置 false（单请求抖动不该闪横幅），
     * 作废新鲜度记账（逼看门狗真探而非被 FRESH 窗口跳过）并 poke 立刻探测裁决。
     * 看门狗自身 /ping 不经本函数（传输插件对探活路径豁免），故 poke 不会
     * 形成「探测失败自唤醒」的忙等环。
     */
    fun noteFailure() = poke()

    /** 看门狗戳醒：作废新鲜度记账并 poke 即刻重探（noteFailure 与连通性边沿共用） */
    private fun poke() {
        lastContactMark.store(null)
        pokes.trySend(Unit)
    }

    /**
     * 单轮裁决：未配置跳过；同 host:port 新鲜 contact 跳过；否则 ping 映射直达。
     * 总时限 [PROBE_TIMEOUT_MS]——超时按失败写 false；探测在途期间到来的
     * noteContact（lastContactMark > probeStart，更新证据）优先，跳过写回。
     */
    private suspend fun probeOnce(base: String?) {
        if (base == null) return
        val probeStart = TimeSource.Monotonic.markNow()
        val baseUrl = runCatching { Url(base) }.getOrNull()
        val contactMark = lastContactMark.load()
        val contactFresh = contactMark != null &&
            (probeStart - contactMark).inWholeMilliseconds < FRESH_CONTACT_MS
        if (contactFresh && baseUrl != null &&
            lastContactHost.load() == baseUrl.host &&
            lastContactPort.load() == baseUrl.port
        ) {
            return
        }
        val result = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            pingRepository().ping(base).toReachable()
        } ?: false
        // Guard against server switches while /ping was in flight: stale probe must never clobber new server.
        if (serverUrlProvider.currentHttpUrlString() != base) return
        val afterMark = lastContactMark.load()
        if (afterMark != null && afterMark > probeStart && baseUrl != null &&
            lastContactHost.load() == baseUrl.host &&
            lastContactPort.load() == baseUrl.port
        ) {
            return
        }
        _reachable.value = result
    }
}

/**
 * 探活结果 → 可达性映射（与 androidMain `PingResult.toReachable` 同判定）：
 * [PingResult.Ok] 与 [PingResult.Fail.Http]（拿到 HTTP 响应即服务器活着，
 * 含 4xx/5xx）→ true；Timeout/Tls/Unreachable/InvalidUrl 与 BadResponse
 * （2xx 但非 meowsync——疑似 captive portal/非本服务落地页）→ false。
 */
private fun PingResult.toReachable(): Boolean = when (this) {
    PingResult.Ok -> true
    is PingResult.Fail.Http -> true
    else -> false
}
