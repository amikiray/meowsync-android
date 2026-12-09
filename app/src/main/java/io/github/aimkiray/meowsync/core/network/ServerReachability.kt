package io.github.aimkiray.meowsync.core.network

import io.github.aimkiray.meowsync.core.data.ConnectivityObserver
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
import okhttp3.HttpUrl

/** 真流量证活窗口：窗口内同 host:port contact 成立即跳过看门狗本轮探测 */
private const val FRESH_CONTACT_MS = 30_000L

/** 可达态探测间隔 */
private const val REACHABLE_PROBE_MS = 45_000L

/** 不可达态探测间隔——缩短窗口换断线快速恢复体验 */
private const val UNREACHABLE_PROBE_MS = 6_000L

/** 单轮探测总时限——超时按失败写 false（DNS 类长挂不该冻结看门狗循环） */
private const val PROBE_TIMEOUT_MS = 15_000L

/** 休眠分段粒度：serverUrlStore.set 不通知看门狗，base 变更靠分段轮询发现 */
private const val BASE_RECHECK_MS = 1_000L

/**
 * 服务器可达性——OfflineBanner「离线」语义真源：**本 app 的离线 = meowsync 服务器不可达**。
 *
 * 动机：`ConnectivityObserver.isOnline` 只表「链路通不通」（INTERNET 能力，
 * 非 VALIDATED 公网校验），而本 app 服务器常在 LAN——「有路可走」与
 * 「服务器答话」是两回事：链路抖动/切换但服务器仍可达时横幅不该闪，反之
 * 链路健在而服务器已死时横幅该亮。本类把裁定权
 * 收回「服务器是否答话」：
 * - 真流量证活：[ServerContactInterceptor] 对 server host:port 拿到任意 HTTP
 *   响应（含 4xx——服务器活着）即 [noteContact]——host/port 由拦截器传
 *   request.url 实拍，不在记账点重读 store（应答到手时 base 可能已切，重读
 *   会把旧应答记到新 host 名下=TOCTOU）；FRESH 窗口内看门狗不重复探测；
 * - 失败裁决：对 server host:port 的 IOException **不直接置 false**（单请求抖动
 *   不该闪横幅），[noteFailure] 只作废新鲜度记账并 poke 看门狗立刻探测裁决；
 * - 看门狗自适应间隔：可达 45s / 不可达 6s（快速恢复体验）；被 poke 即刻重探；
 *   serverUrl 未配置时跳过探测、reachable 保持现状；
 * - base 变更唤醒：`serverUrlStore.set` 不通知看门狗——休眠按 [BASE_RECHECK_MS]
 *   分段轮询 currentHttpUrl，base != lastProbedBase 即提前醒立刻探测
 *   （否则可达态换 host 要等满 45s 才收敛）；
 * - 探测健壮性：单轮 `withTimeoutOrNull(15s)` 超时按失败写 false（DNS 类长挂
 *   不冻结循环）；循环体 catch Throwable 兜底（CancellationException 照常
 *   传播）——探测路径异常（DI/RuntimeException 等）不杀死 while 循环；
 *   探测在途期间到来的 noteContact 证据不被写回覆盖（更新证据优先，防横幅
 *   闪 ~6s 才自愈）；
 * - OS 连通性边沿戳探测：[ConnectivityObserver.isOnline] 值翻转（双向）即
 *   poke 重估——链路在线≠server 可达（链路信号不该直接裁定），但边沿
 *   =「网络环境变了、旧证据作废，该重估了」的信号：离线沿快速坐实不可达、
 *   在线沿快速恢复（WiFi 起到 server 可达间 ~1s 延迟由 6s 重探兜底）；
 * - host 变更自然处理：contact 按 host:port 记账（同 host 换端口≈换了台
 *   服务器），base 变了旧 contact 不算数。
 *
 * 初值 true 乐观防冷启动闪横幅——首个探测 ~即时失败也会即时纠正。
 *
 * `pingRepository` 以惰性槽（`() ->`）破 DI 环：PingRepository → OkHttpClient →
 * ServerContactInterceptor → 本类（看门狗首探发生在图建完之后，无早取）。
 */
actual class ServerReachability(
    private val pingRepository: () -> PingRepository,
    private val serverUrlStore: ServerUrlStore,
    connectivity: ConnectivityObserver,
    scope: CoroutineScope,
) {
    private val _reachable = MutableStateFlow(true)

    /** true = 服务器可达（乐观初值——首个探测失败会即时纠正） */
    actual val reachable: StateFlow<Boolean> = _reachable

    /** 看门狗唤醒口：noteFailure poke 即刻重探（Channel 缓冲不丢唤醒；积存 poke 一拍一探） */
    private val pokes = Channel<Unit>(Channel.BUFFERED)

    /** 最近一次 server host:port HTTP 应答单调时间戳（null = 无/已作废）；拦截器线程写、看门狗读 */
    @Volatile private var lastContactMark: TimeSource.Monotonic.ValueTimeMark? = null

    /** contact 归属 host:port：base 变更（含同 host 换端口）后旧 contact 不算数 */
    @Volatile private var lastContactHost: String? = null
    @Volatile private var lastContactPort = -1

    init {
        scope.launch {
            var lastProbedBase: HttpUrl? = null
            while (true) {
                // base 变更立即探不等间隔：set() 不通知看门狗，可达态 cadence
                // 45s 下换 host 收敛太慢（休眠期内的变更由 waitNextBeat 轮询兜底）
                if (serverUrlStore.currentHttpUrl() == lastProbedBase) {
                    waitNextBeat(lastProbedBase)
                }
                // 积存 poke 合并为一拍探测——Channel 缓冲不丢唤醒，但连发不该连探
                while (pokes.tryReceive().isSuccess) {}
                lastProbedBase = serverUrlStore.currentHttpUrl()
                try {
                    probeOnce(lastProbedBase)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // 探测路径异常（DI/RuntimeException 等）不杀看门狗循环——
                    // reachable 永久冻结/横幅卡死比少一跳探测更糟，下一拍重试
                }
            }
        }
        // OS 连通性边沿戳探测：链路在线≠可达但边沿=该重估的信号——值翻转
        // （不管方向）即 poke。drop(1) 跳存量首帧：看门狗起步已探一轮，首帧
        // 再 poke 只多一次冗余探测（本无害，drop 让「只在翻转时触发」更直白）
        scope.launch {
            connectivity.isOnline
                .distinctUntilChanged()
                .drop(1)
                .collect { poke() }
        }
    }

    /**
     * 休眠一拍：到点 / poke 戳醒 / base 变更，先到先醒。base 变更发现靠分段
     * 轮询（[BASE_RECHECK_MS] 粒度——currentHttpUrl 读的是内存态，代价可忽略）。
     */
    private suspend fun waitNextBeat(probedBase: HttpUrl?) {
        val intervalMs =
            if (_reachable.value) REACHABLE_PROBE_MS else UNREACHABLE_PROBE_MS
        val deadline = TimeSource.Monotonic.markNow() + intervalMs.milliseconds
        while (true) {
            val remainMs = (deadline - TimeSource.Monotonic.markNow()).inWholeMilliseconds
            if (remainMs <= 0L) return
            val poked = withTimeoutOrNull(minOf(remainMs, BASE_RECHECK_MS)) {
                pokes.receive()
            } != null
            if (poked || serverUrlStore.currentHttpUrl() != probedBase) return
        }
    }

    /**
     * 对 server host:port 拿到任意 HTTP 响应（含 4xx/5xx——服务器活着）时记账。
     * 先复核 (host, port) 仍匹配当前 serverUrlStore，避免切服后旧服在途应答污染新服状态。
     */
    fun noteContact(host: String, port: Int) {
        val cur = serverUrlStore.currentHttpUrl() ?: return
        if (cur.host != host || cur.port != port) return
        lastContactHost = host
        lastContactPort = port
        lastContactMark = TimeSource.Monotonic.markNow()
        _reachable.value = true
    }

    /**
     * 对 server host:port 的 IOException：不直接置 false（单请求抖动不该闪横幅），
     * 作废新鲜度记账（逼看门狗真探而非被 FRESH 窗口跳过）并 poke 立刻探测裁决。
     * 看门狗自身 /ping 不经本函数（ServerContactInterceptor 对探活路径豁免），
     * 故 poke 不会形成「探测失败自唤醒」的忙等环。
     */
    fun noteFailure() = poke()

    /**
     * 看门狗戳醒：作废新鲜度记账（网络环境/请求已变，旧 contact 不再证活——
     * 离线沿若被 FRESH 窗口跳过会把检测拖回 45s 周期）并 poke 即刻重探。
     * noteFailure 与连通性边沿共用。
     */
    private fun poke() {
        lastContactMark = null
        pokes.trySend(Unit)
    }

    /**
     * 单轮裁决：未配置跳过；同 host:port 新鲜 contact 跳过；否则 ping 映射直达。
     * 总时限 [PROBE_TIMEOUT_MS]——超时按失败写 false；探测在途期间到来的
     * noteContact（lastContactMark > probeStart，更新证据）优先，跳过写回。
     */
    private suspend fun probeOnce(base: HttpUrl?) {
        if (base == null) return
        val probeStart = TimeSource.Monotonic.markNow()
        val contactMark = lastContactMark
        val contactFresh = contactMark != null &&
            (probeStart - contactMark).inWholeMilliseconds < FRESH_CONTACT_MS
        if (contactFresh && lastContactHost == base.host && lastContactPort == base.port) {
            return
        }
        val result = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            pingRepository().ping(base).toReachable()
        } ?: false
        // Guard against server switches while /ping was in flight: stale probe must never clobber new server.
        if (serverUrlStore.currentHttpUrl() != base) return
        val afterMark = lastContactMark
        if (afterMark != null && afterMark > probeStart &&
            lastContactHost == base.host && lastContactPort == base.port
        ) {
            return
        }
        _reachable.value = result
    }
}

/**
 * 探活结果 → 可达性映射：[PingResult.Ok] 与 [PingResult.Fail.Http]（拿到 HTTP
 * 响应即服务器活着，含 4xx/5xx）→ true；Timeout/Tls/Unreachable/InvalidUrl
 * （无服务端响应）与 BadResponse（2xx 但非 meowsync——疑似 captive portal /
 * 非本服务落地页）→ false。internal 供单测。
 */
internal fun PingResult.toReachable(): Boolean = when (this) {
    PingResult.Ok -> true
    is PingResult.Fail.Http -> true
    else -> false
}
