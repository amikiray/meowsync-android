package io.github.aimkiray.meowsync.core.playback

import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.model.Track
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * §8.3 UI 侧门面：`MediaController` 异步接入（进程内直连 `MeowSyncPlaybackService`）+
 * `QueueManager` 透传。命令统一走 QueueManager（唯一事实源），`playback` 由
 * controller 500ms 轮询刷新（进度条/歌词行高亮数据源）。
 *
 * P2 修复：controller future 改可重建缓存（`by lazy` 一次性引用=死链原案）——
 * 连接失败/断连即作废，下条命令重建重试；`awaitController` 加超时上界；
 * init 不再首败即弃坑，按指数退避重连直至成功。
 *
 * T6c：commonMain `expect class PlaybackController` 的 Android actual——
 * 类名/构造/成员面逐字保留（DI/ViewModel/测试引用零改）。
 *
 * P1 上提：命令门面骨架（线程收口→拉起→委派 QueueManager）与 `playback`/
 * `queueState` 合流已入 commonMain `PlaybackControllerCore` 单源；本壳只留
 * android 执行体——`MediaController` future 缓存/`awaitController` 切片超时/
 * 断连同一性作废/退避重连环/位置轮询心跳源（无 iOS 对应物，不并轨），并实现
 * `ensureServiceUp`/`afterPlayQueueEnqueued` 等缝。
 */
actual class PlaybackController(
    private val context: Context,
    queueManager: QueueManager,
    settings: SettingsRepository,
    private val prefetcher: StreamPrefetcher,
    scope: CoroutineScope,
    isForeground: StateFlow<Boolean> = MutableStateFlow(true),
) : PlaybackControllerCore(queueManager, settings, scope, isForeground) {

    // future 缓存走 futureLock：obtainFuture 可被任意线程命令路径 +
    // DIRECT_EXECUTOR 回调并发触达（listener 完成回调内联在投递线程）
    private val futureLock = Any()

    @Volatile
    private var controllerFuture: ListenableFuture<MediaController>? = null

    /** 已握手的 controller 断连置位——轮询环以此退入外层重连 */
    @Volatile
    private var controllerLost = false

    /** 反应式断连信号——用于在暂停/后台静默挂起期及时感知服务断开 */
    private val controllerLostFlow = MutableStateFlow(false)

    /** 反应式活跃 future 标记——确保后台空闲时 ensureServiceUp() 创建的连接能唤醒 init 环纳入 5s 解绑托管 */
    private val hasControllerFuture = MutableStateFlow(false)

    /** 服务因划卡/空闲停服主动解绑标记（StateFlow 化消除与 isForeground 收集器竞序） */
    private val stoppedByTaskRemoval = MutableStateFlow(false)

    /** 后台暂停态主动解绑宽限时长（internal 供单测缩短时间窗） */
    internal var backgroundUnbindGraceMs: Long = BACKGROUND_UNBIND_GRACE_MS

    init {
        // 独立于 prefetcher.start()（不依赖 MediaController 握手成功）启动 resolver 配置变更观察
        prefetcher.ensureObservingConfiguration()
        scope.launch {
            isForeground.drop(1).collect { fg ->
                if (fg) stoppedByTaskRemoval.value = false
            }
        }
        scope.launch(Dispatchers.Main) {
            var backoffMs = RECONNECT_INITIAL_MS
            while (isActive) {
                // 断连态或后台冷启无播放需求门槛：主动停服/后台静置时不复活僵尸 service，
                // 停此挂起等前台进入或下一次播放命令点火；但若已有活跃 controllerFuture
                //（如后台空闲时 ensureServiceUp() 创建的连接），须接入内环交由 awaitIdleOrResume() 托管。
                if (!hasControllerFuture.value && (
                    (stoppedByTaskRemoval.value && !hasActivePlayback()) ||
                    (controllerLost && !playbackDemanded()) ||
                    (!isForeground.value && !hasActivePlayback())
                )) {
                    awaitPlaybackDemand()
                    if (hasActivePlayback()) stoppedByTaskRemoval.value = false
                    continue
                }
                val controller = awaitControllerSafely()
                if (controller == null) {
                    // 失败/超时：退避重连——首败不再永久弃掉预热与轮询
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(RECONNECT_MAX_MS)
                    continue
                }
                backoffMs = RECONNECT_INITIAL_MS
                // §3.2 service 已起、queueState 已有内容——启动邻曲首字节预热（幂等，
                // 后续重复调用无副作用）
                prefetcher.start()
                var intentionalIdleUnbind = false
                // 断连置位即退内环，回外层按需求重建（buildAsync → 重连 service）
                while (isActive && !controllerLost) {
                    val ok = runCatching {
                        // 样本采集留 runCatching 内——controller.currentPosition
                        // 活性触点读挂（死 controller NPE 检出语义不动）即抛；
                        // emitPoll 是唯一写口（样本携属主标签，归属判定在
                        // playback 投影期——陈旧样本不落新曲名下）
                        val (positionMs, bufferedMs, ownerQueueId) = pollSampler(controller)
                        emitPoll(positionMs, bufferedMs, ownerQueueId)
                    }.isSuccess
                    if (!ok) {
                        // 读取即挂（已释放/半死 controller——断连回调可能
                        // 迟到）：同一性作废 + 释放，出内环走外层断连处置
                        invalidateIfCurrent(controller)
                        releaseController(controller)
                        break
                    }
                    queueManager.onPositionHeartbeat()
                    if (isPositionPollingNeeded()) {
                        delay(POSITION_POLL_MS)
                        if (isPositionPollingNeeded()) continue
                    }
                    // 暂停或后台态：零定时唤醒挂起；后台且无播放持续超宽限期后主动释放
                    // MediaController 解绑服务，允许系统回收空闲服务与冻结进程。
                    if (awaitIdleOrResume()) {
                        unbindForBackgroundIdle(controller)
                        intentionalIdleUnbind = true
                        break
                    }
                }
                if (controllerLost && !intentionalIdleUnbind && !stoppedByTaskRemoval.value) {
                    // 断连→重建与 connect 失败共用同一退避序列——service 连环
                    // 崩溃时热循环被退避节流
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(RECONNECT_MAX_MS)
                }
            }
        }
    }

    /**
     * expect 面默认参数挂接——`PlaybackControllerCore.playQueue` 的
     * fake-override 不能携带默认值（默认值在 expect 声明处生效），
     * 这里 `actual override` 一行委托回 core 实现。
     */
    actual override suspend fun playQueue(
        items: List<Track>,
        startIndex: Int,
        source: QueueSource,
        order: PlaybackOrder,
    ) = super.playQueue(items, startIndex, source, order)

    /**
     * 同 `playQueue`——expect 面默认参数挂接（fake-override 不能携带默认值，
     * `expectedQueueId` 的默认 null 在 expect 声明处生效），一行委托回 core。
     */
    actual override suspend fun seekTo(positionMs: Long, expectedQueueId: Long?) =
        super.seekTo(positionMs, expectedQueueId)

    private fun hasActivePlayback(): Boolean =
        queueManager.playback.value.playingIntent || queueManager.playback.value.isPlaying

    /**
     * 断连重建门槛口径：仅在「存在播放意图/在播」或「未主动停服且应用在前台且队列非空」时重连；
     * 后台暂停态即便队列非空也不复活僵尸 service。
     */
    private fun playbackDemanded(): Boolean =
        hasActivePlayback() ||
            (!stoppedByTaskRemoval.value && isForeground.value && queueManager.queueState.value.items.isNotEmpty())

    /**
     * 挂起至连接需求出现：
     * - 前台且队列非空（或冷启尚未连过进入前台）；
     * - 任意状态下播放意图激活。
     */
    private suspend fun awaitPlaybackDemand() {
        combine(
            isForeground,
            queueManager.queueState,
            queueManager.playback,
            stoppedByTaskRemoval,
            hasControllerFuture,
        ) { fg, q, p, stopped, hasFuture ->
            if (hasFuture) return@combine true
            val active = p.playingIntent || p.isPlaying
            if (stopped) {
                active
            } else if (controllerLost) {
                active || (fg && q.items.isNotEmpty())
            } else {
                fg || active
            }
        }.first { it }
    }

    /**
     * 暂停或退后台时零定时挂起等待；返回 true 表示持续处于「后台且未播放」超宽限期，应解绑释放 MediaController。
     */
    private suspend fun awaitIdleOrResume(): Boolean {
        val pausedEventPosition = queueManager.playback.value.positionMs
        while (!controllerLost) {
            if (isPositionPollingNeeded()) return false
            if (!isForeground.value && !hasActivePlayback()) {
                val woken = withTimeoutOrNull(backgroundUnbindGraceMs) {
                    combine(isForeground, queueManager.playback, controllerLostFlow) { fg, p, lost ->
                        lost || fg || p.playingIntent || p.isPlaying
                    }.first { it }
                }
                if (woken == null && !controllerLost && !isForeground.value && !hasActivePlayback()) {
                    return true
                }
                // 从后台回到前台（即便此时暂停）：刷新一拍位置样本，避免展示退后台前陈旧进度
                if (!controllerLost && isForeground.value) return false
            } else {
                // 前台暂停（含外部通知栏 seek 刷新一拍），或后台正在播放：静默挂起零定时唤醒
                var externalPausedSeek = false
                combine(isForeground, queueManager.playback, controllerLostFlow) { fg, p, lost ->
                    val active = p.playingIntent || p.isPlaying
                    val seekWhilePaused = fg && !active && p.positionMs != pausedEventPosition
                    if (seekWhilePaused) externalPausedSeek = true
                    lost || (fg && active) || (!fg && !active) || seekWhilePaused
                }.first { it }
                if (externalPausedSeek) return false
            }
        }
        return false
    }

    private fun setControllerFutureLocked(future: ListenableFuture<MediaController>?) {
        controllerFuture = future
        hasControllerFuture.value = future != null
    }

    private fun unbindForBackgroundIdle(controller: MediaController) {
        val released = synchronized(futureLock) {
            val cached = controllerFuture
            val isCurrent = cached != null && cached.isDone && !cached.isCancelled &&
                runCatching { cached.get() }.getOrNull() === controller
            if (isCurrent) {
                setControllerFutureLocked(null)
                controllerLost = true
                controllerLostFlow.value = true
                true
            } else {
                false
            }
        }
        if (released) releaseController(controller)
    }

    /**
     * 供 `MeowSyncPlaybackService` 在划卡/空闲停服前主动解除同进程 MediaController 绑定，
     * 避免残留绑定客户端阻止 `stopSelf()` 进入 `onDestroy()`。
     */
    internal fun releaseForServiceStop() {
        stoppedByTaskRemoval.value = true
        val futureToRelease = synchronized(futureLock) {
            controllerLost = true
            controllerLostFlow.value = true
            controllerFuture.also { setControllerFutureLocked(null) }
        } ?: return
        if (futureToRelease.isDone) {
            if (!futureToRelease.isCancelled) {
                runCatching { futureToRelease.get() }.getOrNull()?.let(::releaseController)
            }
        } else {
            futureToRelease.addListener(
                {
                    if (!futureToRelease.isCancelled) {
                        runCatching { futureToRelease.get() }.getOrNull()?.let(::releaseController)
                    }
                },
                DIRECT_EXECUTOR,
            )
            futureToRelease.cancel(false)
        }
    }

    /**
     * P2：确保 controller/service 拉起——`ensureServiceUp` 缝实现（每条命令
     * 路径先行调用，非挂起，buildAsync 即刻触发 bind），QueueManager 命令记账
     * 同步落定；service 就绪后 attachPlayer 回放意图，命令不真空丢弃。
     */
    override fun ensureServiceUp() {
        stoppedByTaskRemoval.value = false
        // buildAsync 须主 looper——QueueManager 拉起钩可被任意线程触发
        //（activator 同步回打命令线程），非主线程派回 Main 再建连
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { obtainFuture() }
                .onFailure { Log.w(TAG, "MediaController build failed", it) }
        } else {
            scope.launch(Dispatchers.Main) {
                runCatching { obtainFuture() }
                    .onFailure { Log.w(TAG, "MediaController build failed", it) }
            }
        }
    }

    /** ExoPlayer 强制应用主 Looper 亲和；Main.immediate 在已在主线程时零额外派发 */
    override suspend fun <T> onPlayerThread(block: suspend () -> T): T =
        withContext(Dispatchers.Main.immediate) { block() }

    /**
     * `playQueue` 尾步缝——连接结果仍显面：超时/失败抛显式异常——runCatching
     * 调用点（列表页 snackbar）可 notice；意图已落定（QueueManager 记账先行，
     * `requestPlayer→playerActivator` 链内拉起），服务后至亦能回放。
     */
    override suspend fun afterPlayQueueEnqueued() {
        awaitController()
            ?: throw IllegalStateException("MediaController connect timed out")
    }

    /**
     * `buildAsync` 接缝——androidUnitTest 注入假 future（即败/挂起），免起真
     * service 即可钉死重建/超时/拉起回归；生产路径仍走默认 `MediaController` 建连。
     */
    @Volatile
    internal var futureFactory: () -> ListenableFuture<MediaController> = {
        MediaController.Builder(
            context,
            SessionToken(
                context,
                ComponentName(context, MeowSyncPlaybackService::class.java),
            ),
        )
            // media3 1.8.0：MediaController.Listener 只能在 Builder 期注册——
            // controller.addListener 仅收 Player.Listener，无断连语义
            .setListener(disconnectListener)
            .buildAsync()
    }

    /** 可重建 future：缓存已败（done 且 get 抛/取消）即弃，重建触发 service 连接 */
    private fun obtainFuture(): ListenableFuture<MediaController> {
        synchronized(futureLock) {
            val cached = controllerFuture
            if (cached != null && !futureFailed(cached)) return cached
            val future = futureFactory()
            // 先赋值再挂 DIRECT_EXECUTOR 监听：同步已完成 future 会在 addListener 内联执行回调，
            // 若晚赋值则 `controllerFuture === future` 恒假，controllerLost 永不复位
            setControllerFutureLocked(future)
            future.addListener(
                {
                    // DIRECT_EXECUTOR：完成回调内联执行——失败即作废缓存，
                    // 下条命令自然重建；成功则挂断连监听
                    runCatching { future.get() }
                        .onSuccess {
                            synchronized(futureLock) {
                                if (controllerFuture === future) {
                                    controllerLost = false
                                    controllerLostFlow.value = false
                                }
                            }
                        }
                        .onFailure {
                            synchronized(futureLock) {
                                if (controllerFuture === future) setControllerFutureLocked(null)
                            }
                        }
                },
                DIRECT_EXECUTOR,
            )
            return future
        }
    }

    private fun futureFailed(f: ListenableFuture<MediaController>): Boolean {
        if (!f.isDone) return false
        if (f.isCancelled) return true
        return runCatching { f.get() }.isFailure   // done 后 get 立即返回，不阻塞
    }

    /**
     * 断连回调（Builder 期注册）。`internal`：单测直调本回调钉「release 旧
     * controller / 同一性保护 / 断连门槛」回归。
     */
    internal val disconnectListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            // service 被杀/会话结束——作废缓存，轮询环退回外层重连
            invalidateIfCurrent(controller)
            // 断连 controller 即刻 release——binder 不滞留（release 幂等，
            // 旧例迟调亦安全）
            releaseController(controller)
        }
    }

    /**
     * 同一性作废（与 obtainFuture 失败路径 === 同口径）：仅当 [controller]
     * 即当前缓存 future 的产物才清缓存 + 置位 controllerLost——旧
     * controller 迟到的断连回调不得作废新 future。
     */
    private fun invalidateIfCurrent(controller: MediaController) {
        synchronized(futureLock) {
            val cached = controllerFuture
            val isCurrent = cached != null && cached.isDone && !cached.isCancelled &&
                runCatching { cached.get() }.getOrNull() === controller
            if (isCurrent) {
                setControllerFutureLocked(null)
                controllerLost = true
                controllerLostFlow.value = true
            }
        }
    }

    private fun releaseController(controller: MediaController) {
        runCatching { controllerReleaser(controller) }
    }

    /** `release()` 接缝——androidUnitTest 注入记录面钉释放时机（默认实参=真 release） */
    @Volatile
    internal var controllerReleaser: (MediaController) -> Unit = { it.release() }

    /**
     * 内轮询环的样本采集接缝（`futureFactory`/`controllerReleaser` 同款）——
     * 返回 `Triple<positionMs, bufferedMs, ownerQueueId>`（属主标签原样上
     * 行，归属判定推迟到 `playback` 投影期 `pollSampleOwned`——R2 终案
     * 写时不判）。`controller.currentPosition` 仅作活性触点（弃值——半死
     * controller 读挂 NPE 检出语义不变，仍走外环 invalidate+release 处置）；
     * 真样本经 `pollSampleOf` 采 `queueManager.player`（internal 直读挂接
     * `QueuePlayer`——生产=进程内 `ExoQueuePlayer`，attach 前 null→
     * (0,0,null) 经投影落 0；F-02/F-03
     * 换源：进程内 `QueuePlayer` 的 `positionMs`/`bufferedPositionMs`/
     * `currentQueueId` 同帧快照——`MediaItem.tag` 不过 session 边界，镜像
     * index+mediaId 代理判据的「同下标重建误放行/索引平移误清零」两窗消除）。
     * 默认实现全数在调用点 `runCatching` 内求值（采集异常=controller 半死
     * 等价物，同一性作废+重连）；androidUnitTest 注伪样本钉真写点
     * `emitPoll` + 投影闸（Unsafe 壳 controller 字段不可读）。
     */
    @Volatile
    internal var pollSampler: (MediaController) -> Triple<Long, Long, Long?> = { controller ->
        controller.currentPosition
        pollSampleOf(queueManager.player)
    }

    /**
     * 超时上界内等握手——挂起 future 至多等 [PENDING_TIMEOUT_SLICES] 个
     * [CONTROLLER_TIMEOUT_MS] 切片（≈30s）：每片超时空引用（未完成的 future
     * 保留，落地后缓存仍可用），末片耗尽即 `cancel()` + 缓存同一性作废
     *（obtainFuture 完成监听器的失败清理同口径），重连环/下条命令得以
     * 重建——不死等同一 future。future 失败抛原异常；取消（本类作废
     * 动作/外部取消）落 null 交外层退避而非抛 CE 到调用方。
     */
    private suspend fun awaitController(): MediaController? {
        val future = obtainFuture()
        repeat(PENDING_TIMEOUT_SLICES) {
            val controller = withTimeoutOrNull(CONTROLLER_TIMEOUT_MS) {
                suspendCancellableCoroutine<MediaController?> { cont ->
                    // T-CONT：per-cont 单次 resume 门闩（iOS resumeOnce 镜像，
                    // 详见本类 resumeOnce KDoc）。每片各注一枚 listener（guava
                    // 恰一发/cont 独立）——超时废片的残积 listener 完成帧同帧
                    // 齐发，命中已取消 cont 走 resumeOnce 终态吞
                    //（ListenableFuture 接口无 removeListener，回收不了）
                    val resumed = AtomicBoolean()
                    future.addListener(
                        {
                            runCatching { future.get() }
                                .onSuccess {
                                    resumeOnce(cont, resumed, "完成") { cont.resume(it) }
                                }
                                .onFailure {
                                    if (future.isCancelled) {
                                        resumeOnce(cont, resumed, "取消") { cont.resume(null) }
                                    } else {
                                        // get() 失败抛 ExecutionException 包装壳——解包传
                                        // 根因：续体拿真实失败（awaitControllerSafely 日志/
                                        // notify 语义随根因更准确），不拿 ExecutionException
                                        resumeOnce(cont, resumed, "失败") {
                                            cont.resumeWithException(it.cause ?: it)
                                        }
                                    }
                                }
                        },
                        DIRECT_EXECUTOR,
                    )
                }
            }
            if (controller != null) return controller
            // 已落地但未 yield 成功（取消/竞态）——交外层处置，不再续切片
            if (future.isDone) return null
        }
        // 挂起 future 末片耗尽：作废——若 cancel 与完成竞态落空：
        // - 若仍是当前活跃 controllerFuture，直接返回刚就绪的 live MediaController（避免误释并发调用方在用连接）；
        // - 若已被新 future 替换（真正孤立），释放防连接泄漏。
        if (!future.cancel(false)) {
            val late = runCatching { future.get() }.getOrNull()
            val keepLive = synchronized(futureLock) {
                controllerFuture === future && late != null
            }
            if (keepLive) return late
            late?.let(::releaseController)
            return null
        }
        synchronized(futureLock) {
            if (controllerFuture === future) setControllerFutureLocked(null)
        }
        return null
    }

    /**
     * T-CONT cont 单次 resume 收口（iOS `IosDownloadTransfer.resumeOnce` 的
     * JVM 镜像——同一 alreadyResumedError 面）：`cont.resume` 非幂等，
     * `resumeImpl` 在终态上第二发抛 `IllegalStateException`（正常完成后再发，
     * 或 `CancelledContinuation` 的 `makeResumed` 首发吸收额已耗）。但今日
     * 调用点上第二发不可达——本收口是把隐式吸收显式化+防呆，非修实伤：
     * - guava 终态原子化保每枚注册 listener 恰一发；每片各注一枚且 cont
     *   独立——同一 cont 至多一次 resume 尝试，产不出第二发（`future
     *   .cancel(false)` 末片作废与 `set`/`setException` 竞帧次序不定，但
     *   发数守恒不变）；
     * - 切片超时（`withTimeoutOrNull` cancel）/外层 Job 取消把 cont 直转
     *   `CancelledContinuation` 后，迟到完成帧由 `makeResumed` 首发额度
     *   静默吸收——同样产不出 ISE；
     * - 逸出面亦非 crash：listener 经 DIRECT_EXECUTOR 内联于完成线程，但
     *   guava `executeListener` 捕获 RuntimeException 记 SEVERE 不穿透
     *   完成线程——media3 `buildAsync` 主 looper 完成/`SettableFuture.set`
     *   场景皆无 crash 路径，pre-fix 真成本仅是错误级日志噪声。
     * 收口同 iOS 件式：门闩 [resumed]（CAS 认领）+ `cont.isCompleted` 快照
     * 判定，认领方窄捕 `IllegalStateException`——判→调残窗仍在（cancel 走
     * Job 边不取门闩，判定与调用间可竞帧终态化），ISE 唯一来源即
     * alreadyResumedError，按「晚到/重复收口帧」静默吞记 debug 降噪（防
     * 未来第二 resume 源落 guava SEVERE）；try 只裹 resume 本体。派发钉
     *（已按生产校正）：Main.immediate 调用方（viewModelScope 命令协程）
     * 在主线程完成帧上 resume 会内联执行等待方后续体（isDispatchNeeded=
     * false）——安全：续体异常被 `resumeWith` 捕获走协程链不回流本 try；
     * 若未来 cont 挂裸 Unconfined+非续体机制产 ISE 仍须重评本窄捕面。
     * 不取 `tryResume`/`completeResume` 幂等 API——其在 1.10.x 接口上为
     * `InternalCoroutinesApi`（编译即 error）。`internal`：androidUnitTest
     * 直调钉「双发幂等/首发落地」回归。
     */
    internal fun resumeOnce(
        cont: CancellableContinuation<*>,
        resumed: AtomicBoolean,
        logTag: String,
        resume: () -> Unit,
    ) {
        if (resumed.get() || cont.isCompleted) {
            Log.d(TAG, "awaitController $logTag：晚到收口帧——cont 已终态，静默吞")
            return
        }
        if (!resumed.compareAndSet(false, true)) {
            Log.d(TAG, "awaitController $logTag：并发收口帧落败——门闩已认领，静默吞")
            return
        }
        try {
            resume()
        } catch (e: IllegalStateException) {
            // 判后竞帧终态化（cancel 不取门闩）——alreadyResumedError 唯一
            // ISE 来源，重复收口帧吞，不逸出完成线程
            Log.d(TAG, "awaitController $logTag：cont 竞帧终态化吞（${e.message}）")
        }
    }

    private suspend fun awaitControllerSafely(): MediaController? =
        runCatching { awaitController() }
            .onFailure { Log.w(TAG, "MediaController connect failed", it) }
            .getOrNull()

    companion object {
        const val POSITION_POLL_MS = PlaybackControllerCore.POSITION_POLL_MS
        const val CONTROLLER_TIMEOUT_MS = 10_000L

        /** pending future 的 10s 切片数——≈30s 总上界后 cancel+作废允许重建 */
        const val PENDING_TIMEOUT_SLICES = 3
        const val RECONNECT_INITIAL_MS = 1_000L
        const val RECONNECT_MAX_MS = 15_000L
        const val BACKGROUND_UNBIND_GRACE_MS = 5_000L
        private const val TAG = "PlaybackController"
        private val DIRECT_EXECUTOR = Executor { it.run() }
    }
}
