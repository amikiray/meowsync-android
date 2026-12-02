package io.github.aimkiray.meowsync.core.playback

import android.app.Application
import androidx.media3.session.MediaController
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * P2 回归：`PlaybackController`（android actual）连接链——
 * - future 缓存可重建：失败缓存作废，下条命令重打 `futureFactory`（原 `by lazy`
 *   死链）；
 * - `awaitController` 超时上界：`playQueue` 超时抛 `IllegalStateException`（不再
 *   永久挂起）；
 * - init 重连退避环：首败不弃坑，按 1s→2s→4s 退避续探；
 * - `queueManager.playerActivator` 注入：QueueManager 未挂接期命令经本类
 *   `ensureController` 拉起 service（buildAsync）。
 *
 * `futureFactory` 接缝注入假 `ListenableFuture`（即败/挂起）——不起真
 * `MeowSyncPlaybackService` 即可钉死上述回归。
 *
 * Robolectric 时序模型（实测钉死，勿改回 `runCurrent`）：
 * - 测试线程即 SDK main looper 线程——`TestMainDispatcher` 在主线程上内联
 *   派发（Main.immediate 语义），故 controller 构造时 init 重连环**同步**
 *   完成首次连接尝试，消耗的是默认真 `MediaController.buildAsync`
 * （Robolectric 下即败），不计 `builds`；`futureFactory` 须首尝后再注入。
 * - `Looper.myLooper() == getMainLooper()` 为真——`ensureController` 走主线程
 *   直调 `obtainFuture`，命令路径**不依赖** scheduler 推进。
 * - 仅 init 环的 `delay(backoff)` 落在共享 `TestCoroutineScheduler` 上——重试
 *   时序断言用 `advanceTimeBy` 驱动。
 * - 每个用例 `try/finally { scope.cancel() }`：断言失败不停环会让 runTest
 *   收尾 drain 驱动退避环无限重试（每次重建产异常 + ShadowLog item）→ OOM。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class PlaybackControllerTest {

    private val src = QueueSource(QueueItemSourceType.PLAYLIST, "pl-t", "测试")

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var scope: CoroutineScope
    private lateinit var qm: QueueManager
    private lateinit var controller: PlaybackController

    /** futureFactory 调用计数——重建/拉起行为的直接断言位 */
    private var builds = 0

    private fun track(id: String) = Track(id = id, name = "song-$id")

    @Before
    fun setUp() {
        // 单 scheduler 双域共享（DownloadsViewModelTest 先例）：Main 域跑
        // controller 重连环，外部 scope 跑合流/快照——推进权全在测试
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        builds = 0
        qm = QueueManager(
            FakeQueueSnapshotDao(), JsonUtil.json, TrackRegistry(), testSettingsRepository(), scope,
        )
        val app: Application = RuntimeEnvironment.getApplication()
        controller = PlaybackController(
            context = app,
            queueManager = qm,
            settings = testSettingsRepository(),
            prefetcher = StreamPrefetcher(
                qm,
                StreamUrlResolver(
                    music = MusicRepository(FakeMeowSyncApi(), JsonUtil.json),
                    downloads = FakeLocalFileLocator(),
                    settings = testSettingsRepository(),
                    connectivity = FakeConnectivityObserver(),
                    registry = TrackRegistry(),
                    baseUrlStore = FakeServerUrlStore(),
                    prober = testArtifactProber(FakeMeowSyncApi(), FakeServerUrlStore()),
                ),
                OkHttpClient(),
                FakeServerUrlStore(),
                scope,
            ),
            scope = scope,
        )
        // 构造期首尝已消耗默认工厂（Robolectric 下即败，delay(1s) 排队待探）
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun failFactory(msg: String = "bind-fail") {
        controller.futureFactory = {
            builds++
            Futures.immediateFailedFuture(RuntimeException(msg))
        }
    }

    private fun pendingFactory(): SettableFuture<MediaController> {
        val f = SettableFuture.create<MediaController>()
        controller.futureFactory = {
            builds++
            f
        }
        return f
    }

    @Test
    fun `playQueue - future 失败即弃缓存 下条命令重建`() = runTest(scheduler) {
        try {
            failFactory()
            val t = listOf(track("a1"))
            // 意图记账先于 await：QM 建队时经 activator→ensureController 首建
            //（builds=1），awaitController 检出败果作废再建（builds=2）后透传
            // future 失败（非超时 ISE）——命令不真空丢
            val e1 = runCatching {
                controller.playQueue(t, 0, src, PlaybackOrder.LINEAR)
            }.exceptionOrNull()
            assertTrue(e1 != null)
            assertEquals(1, qm.queueState.value.items.size)      // 败果下队列已落
            assertEquals(2, builds)
            // 再调：同队同曲守卫命中不再触发 activator；await 侧败果作废
            // → futureFactory 再被打一发（重建闭环）
            runCatching { controller.playQueue(t, 0, src, PlaybackOrder.LINEAR) }
            assertEquals(3, builds)
        } finally {
            scope.cancel()                              // 止血 init 重连环
        }
    }

    @Test
    fun `playQueue - 连接超时抛 IllegalStateException 不挂死`() = runTest(scheduler) {
        try {
            pendingFactory()   // 永不完成的 future——等出分片超时上界
            val job = async {
                runCatching {
                    controller.playQueue(listOf(track("a1")), 0, src, PlaybackOrder.LINEAR)
                }
            }
            advanceTimeBy(
                PlaybackController.CONTROLLER_TIMEOUT_MS *
                    PlaybackController.PENDING_TIMEOUT_SLICES + 1,
            )
            val e = job.await().exceptionOrNull()
            assertTrue(e is IllegalStateException)
            // 意图先于 await 登记——超时异常不吞命令
            assertEquals(1, qm.queueState.value.items.size)
            // pending future 末片已 cancel+缓存作废——下条命令允许重建
            failFactory("retry-fail")
            val buildsBefore = builds
            runCatching { controller.playQueue(listOf(track("b1")), 0, src, PlaybackOrder.LINEAR) }
            assertTrue("作废后命令路径须重建 future", builds > buildsBefore)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `init 重连环 - 首败按指数退避续探`() = runTest(scheduler) {
        try {
            // 钉尝试时刻（构造期首尝已消耗默认工厂——假工厂只接退避重试）。
            // 断言「尝试间隔」而非绝对时刻：Robolectric 下构造期 launch 何时
            // 落到 scheduler 与 runTest 启动泵序相关，但 delay 间隙精确。
            val attemptTimes = mutableListOf<Long>()
            controller.futureFactory = {
                builds++
                attemptTimes += scheduler.currentTime
                Futures.immediateFailedFuture(RuntimeException("bind-fail"))
            }
            // 推进 ~120s 虚拟时间，收 ≥7 次尝试——构造期首尝(默认工厂)已把
            // backoff 推到 2s，故假工厂观测到的间隙序列从 2s 起：
            // 2→4→8s 递增，15s 封顶后等距。
            repeat(8) { advanceTimeBy(15_000) }
            // 先止血再断言：断言失败也在 finally 前停环——否则 runTest 收尾
            // drain 驱动退避环无限重试（ShadowLog 累积）→ 整个 worker OOM
            scope.cancel()
            assertTrue("重试须持续——至少 7 次尝试, got $attemptTimes", attemptTimes.size >= 7)
            val gaps = attemptTimes.zipWithNext { a, b -> b - a }
            assertEquals(
                listOf(
                    2 * PlaybackController.RECONNECT_INITIAL_MS,    // 2s
                    4 * PlaybackController.RECONNECT_INITIAL_MS,    // 4s
                    8 * PlaybackController.RECONNECT_INITIAL_MS,    // 8s
                    PlaybackController.RECONNECT_MAX_MS,            // 15s 封顶
                    PlaybackController.RECONNECT_MAX_MS,
                    PlaybackController.RECONNECT_MAX_MS,
                ),
                gaps.take(6),
            )
        } finally {
            scope.cancel()
        }
    }

    /**
     * activator 命中计数接缝：QM 命令走 `requestPlayer→playerActivator`，
     * controller 注入的实现经 `ensureController→obtainFuture` 拉起 service；
     * 用计数包装直断钩命中，比在途 pending future 上数 builds 更贴语义。
     */
    private fun countActivator(): () -> Int {
        var hits = 0
        val orig = qm.playerActivator
        qm.playerActivator = { hits++; orig?.invoke() }
        return { hits }
    }

    @Test
    fun `playerActivator - QueueManager 未挂接期命令经 ensureController 拉起`() =
        runTest(scheduler) {
            try {
                pendingFactory()
                val hits = countActivator()
                // 命令线程即主线程：ensureController 直调 obtainFuture——
                // 建队即建连并缓存 pending future（builds=1）
                qm.playQueue(listOf(track("a1"), track("a2")), 0, src)
                assertEquals(1, hits())
                assertEquals(1, builds)
                qm.pause()                              // 暂停意图随拉起落定
                assertEquals(2, hits())
                qm.play()                               // 队非空——播放意图拉起
                assertEquals(3, hits())
                controller.togglePlayPause()            // QM 侧意图翻转→钩
                assertEquals(4, hits())
                // 在途 pending 缓存被复用——不重复 buildAsync（幂等拉起）
                assertEquals(1, builds)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `play - 空队列不记意图 不触拉起钩`() = runTest(scheduler) {
        try {
            pendingFactory()
            val hits = countActivator()
            qm.play()                                   // 空队 play → 纯 no-op
            assertEquals(0, hits())
            assertEquals(0, builds)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `togglePlayPause - 直连命令也先确保拉起`() = runTest(scheduler) {
        try {
            pendingFactory()
            val hits = countActivator()
            qm.playQueue(listOf(track("a1"), track("a2")), 0, src)   // 建队 hit=1
            controller.togglePlayPause()                // ensureController 先于 QM 调用
            // B4：未挂接期推进 index——显式跳曲带播放意图 → requestPlayer 拉起
            controller.next()
            assertEquals(1, builds)                     // 无重复建连——命中同一缓存
            assertEquals(3, hits())
        } finally {
            scope.cancel()
        }
    }

    /**
     * Unsafe 分配的 `MediaController` 壳——media3 1.8 是具体类（无可见构造），
     * 供断连回调的**同一性**断言；字段未初始化，poll 环首读即 NPE 由
     * 读挂作废路径兜底（测试语义 = 读挂 controller 按断连处置）。
     */
    private fun shellController(): MediaController {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            .apply { isAccessible = true }
        val unsafe = field.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(MediaController::class.java) as MediaController
    }

    /**
     * 断连三件套钉：
     * - release：断连回调即刻 release 旧 controller（`controllerReleaser`
     *   接缝记录；poll 读挂作废路径同样释放）；
     * - 同一性保护：旧 controller 迟到的断连不作废新 future（stale 回调后
     *   obtainFuture 复用缓存——builds 不涨）；
     * - 断连门槛：空队列无意图停在断开态不复活僵尸 service，命令点火重建；
     * - 断连退避：断连/读挂作废后重建也走退避序列（1s 内不打 futureFactory）。
     *
     * 时序注：Unsafe 壳读挂即作废——成功 future 首个 poll tick 自然作废
     *（读挂=断连回声）。`set` 须走工作线程：TestMainDispatcher 在主线程
     * 上内联 resume，主线程 set 会让协程同帧跑完首个读挂作废——断连断言
     * 需要的「已完成未泵」窗口只能由 worker set + resume 回派提供。
     */
    private fun <T> SettableFuture<T>.setOffThread(value: T) {
        Thread { set(value) }.apply { start(); join() }
    }

    @Test
    fun `断连三件套 - release 同一性保护 空队门槛 退避重建`() = runTest(scheduler) {
        try {
            val released = mutableListOf<MediaController>()
            controller.controllerReleaser = { released += it }
            val ctrlA = shellController()
            val ctrlB = shellController()
            val ctrlC = shellController()
            val f1 = SettableFuture.create<MediaController>()
            val f2 = SettableFuture.create<MediaController>()
            val f3 = SettableFuture.create<MediaController>()
            val f4 = SettableFuture.create<MediaController>()
            val futureQueue = ArrayDeque(listOf(f1, f2, f3, f4))
            controller.futureFactory = {
                builds++
                futureQueue.removeFirst()
            }
            // 构造期首尝耗默认工厂且即败——退避 1s 后 iter2 才吃上 f1
            //（pending future 10s 切片超时会 cancel——set 须在切片到期前；
            // worker set 让 resume 回派 scheduler，留出「已完成未泵」窗口）
            advanceTimeBy(PlaybackController.RECONNECT_INITIAL_MS + 1)
            assertEquals(1, builds)
            f1.setOffThread(ctrlA)
            // 当前 controller 断连：同一性作废 + 释放
            controller.disconnectListener.onDisconnected(ctrlA)
            assertEquals(1, released.count { it === ctrlA })
            advanceTimeBy(PlaybackController.POSITION_POLL_MS + 1)
            assertEquals(1, builds)                   // 退避窗内不重建
            // 空队列无意图——退避后停在断开态不复活（僵尸 service 不起）
            advanceTimeBy(60_000)
            assertEquals(1, builds)

            // 命令点火：建队即 demand——activator 同步拉起（builds=2）
            qm.playQueue(listOf(track("a1"), track("a2")), 0, src)
            assertEquals(2, builds)
            f2.setOffThread(ctrlB)                        // resume 回派——先不泵

            // 同一性保护：旧 controller 迟到的断连不作废新 future
            //（f2 done 且产物=ctrlB ≠ ctrlA → 跳过作废，仅 release）
            controller.disconnectListener.onDisconnected(ctrlA)
            assertEquals(2, released.count { it === ctrlA })
            qm.pause()                                // activator→ensureController
            assertEquals(2, builds)                   // f2 缓存仍在——未误重建

            // 泵：resume → ctrlB 首读即挂 → 作废+释放 → 断连退避计时
            runCurrent()                              // resume 消费于当前时刻——退避计 1s 起算
            assertTrue(released.contains(ctrlB))
            advanceTimeBy(PlaybackController.RECONNECT_INITIAL_MS)
            assertEquals(2, builds)                   // 退避窗内不重建（边界时刻未达）
            advanceTimeBy(1)
            assertEquals(3, builds)                   // 退避过后才重建（等 f3）

            // 真断连（当前 controller）：作废 + 释放 + 退避重建
            f3.setOffThread(ctrlC)
            controller.disconnectListener.onDisconnected(ctrlC)
            assertTrue(released.contains(ctrlC))
            advanceTimeBy(PlaybackController.RECONNECT_MAX_MS + 1)
            assertEquals(4, builds)
        } finally {
            scope.cancel()
        }
    }

    /**
     * `_poll` 属主投影闸钉测（R2 终案）：借 `pollSampler` 缝注伪样本——Unsafe
     * 壳 controller 字段不可读（默认缝的四读会 NPE），注缝后在**真写点**
     * `emitPoll` + 投影判据钉：misowned 属主标签样本 → 投影 (0,0)（陈旧样本
     * 不落新曲名下）、owned（ownerQueueId == current.queueId）→ 透传。建队
     * 先行拿真 `current.queueId`（activator 同步经 futureFactory 建连吃 f），
     * 时序同 `断连三件套`：worker set 留「已完成未泵」窗口，`runCurrent` 泵
     * resume → 内环首拍。
     */
    @Test
    fun `poll 投影闸 - pollSampler 伪样本 异属主投影00 owned 透传`() = runTest(scheduler) {
        try {
            val ctrl = shellController()
            val f = SettableFuture.create<MediaController>()
            controller.futureFactory = {
                builds++
                f
            }
            // 建队拿 current.queueId 作属主锚——activator→ensureServiceUp
            // 同步经注入工厂建连（builds=1，f 缓存 pending）
            qm.playQueue(listOf(track("a1"), track("a2")), 0, src)
            val qid = qm.queueState.value.current!!.queueId
            var sample: Triple<Long, Long, Long?> = Triple(12_345L, 6_789L, qid)
            controller.pollSampler = { sample }
            // 构造期首尝耗默认工厂即败——退避 1s 后重试吃上缓存 f（不重建）
            advanceTimeBy(PlaybackController.RECONNECT_INITIAL_MS + 1)
            assertEquals(1, builds)
            f.setOffThread(ctrl)                          // resume 回派 scheduler
            runCurrent()                                  // 内环首拍：owned → 透传
            assertEquals(12_345L, controller.playback.value.positionMs)
            assertEquals(6_789L, controller.playback.value.bufferedMs)
            // 异属主标签（陈旧样本）→ 投影判 misowned → (0,0) 双字段钳
            sample = Triple(99_999L, 88_888L, qid + 100)
            advanceTimeBy(PlaybackController.POSITION_POLL_MS)
            runCurrent()
            assertEquals(0L, controller.playback.value.positionMs)
            assertEquals(0L, controller.playback.value.bufferedMs)
            // 属主标签追平 current → owned → 透传
            sample = Triple(3_000L, 1_000L, qid)
            advanceTimeBy(PlaybackController.POSITION_POLL_MS)
            runCurrent()
            assertEquals(3_000L, controller.playback.value.positionMs)
            assertEquals(1_000L, controller.playback.value.bufferedMs)
        } finally {
            scope.cancel()
        }
    }

    // ── T-CONT：cont 单次 resume 收口（iOS resumeOnce 的 JVM 镜像面）──
    //
    // `cont.resume` 非幂等——`resumeImpl` 在终态上第二发抛
    // alreadyResumedError ISE（生产 listener 经 guava executeListener 捕获
    // 仅记 SEVERE 非 crash——收口=隐式吸收显式化+降噪+防未来第二 resume 源，
    // 详见 PlaybackController.resumeOnce KDoc）。收口用门闩+`isCompleted`+
    // 窄捕 ISE（iOS resumeOnce 同件式），下四枚结构钉测直调 `resumeOnce`
    // seam + 一枚端到端穿真实 listener 路径。

    /**
     * 悬停 cont 探针（iOS `SuspendedContProbe` 同手法）：真
     * `CancellableContinuation` 挂起在后台协程，挂起侧终态（结果值/异常）
     * 经 [resultGate] 回读。gate `await()` 一律 `withTimeout(5_000)` 包——
     * 「吞首发」回归时干净失败，不挂死至 CI 总超时。
     */
    private inner class SuspendedContProbe<T> {
        val contGate = CompletableDeferred<CancellableContinuation<T>>()
        val resultGate = CompletableDeferred<Result<T>>()

        // 挂类级 scope（inner）——成为 scope 的 SupervisorJob 子协程，
        // finally{scope.cancel()}/tearDown 即收口；断言失败提前退出不再
        // 泄漏孤儿 Job。Dispatchers.Default 显式覆盖保持真线程挂起语义
        val job = scope.launch(Dispatchers.Default) {
            resultGate.complete(
                runCatching {
                    suspendCancellableCoroutine<T> { contGate.complete(it) }
                },
            )
        }
    }

    @Test
    fun `resumeOnce - 取消竞帧后重复收口帧尽数幂等吞`() = runBlocking {
        try {
            // 生产形态①：切片超时/Job 取消把 cont 直转
            // CancelledContinuation——其后迟到完成/失败/取消帧尽数吞
            //（pre-fix 裸 resume 首帧靠 makeResumed 哑弹、再发即炸）
            val probe = SuspendedContProbe<MediaController?>()
            val cont = withTimeout(5_000) { probe.contGate.await() }
            cont.cancel()                                     // → CancelledContinuation
            val resumed = AtomicBoolean()
            controller.resumeOnce(cont, resumed, "失败") { cont.resumeWithException(IOException("post-cancel")) }
            controller.resumeOnce(cont, resumed, "完成") { cont.resume(shellController()) }
            controller.resumeOnce(cont, resumed, "取消") { cont.resume(null) }
            assertTrue(
                withTimeout(5_000) { probe.resultGate.await() }
                    .exceptionOrNull() is kotlinx.coroutines.CancellationException,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resumeOnce - 域外预终态 cont 收口帧尽数吞`() = runBlocking {
        try {
            // 生产形态②：cont 已被域外边 resume（正常完成终态），收口帧随后
            // 打到——pre-fix 首发即炸 alreadyResumedError
            val probe = SuspendedContProbe<MediaController?>()
            val cont = withTimeout(5_000) { probe.contGate.await() }
            val pre = shellController()
            cont.resume(pre)                                  // 域外先行落地
            val resumed = AtomicBoolean()
            controller.resumeOnce(cont, resumed, "失败") { cont.resumeWithException(IOException("late")) }
            controller.resumeOnce(cont, resumed, "完成") { cont.resume(shellController()) }
            assertTrue(withTimeout(5_000) { probe.resultGate.await() }.getOrThrow() === pre)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resumeOnce - 首发正常落地且重复帧尽数吞`() = runBlocking {
        try {
            // 收口不误伤首发语义：首发放行后挂起侧即得结果；其后重复完成/
            // 晚到失败全吞——pre-fix 两发皆炸
            val probe = SuspendedContProbe<MediaController?>()
            val cont = withTimeout(5_000) { probe.contGate.await() }
            val landed = shellController()
            val resumed = AtomicBoolean()
            controller.resumeOnce(cont, resumed, "完成") { cont.resume(landed) }
            controller.resumeOnce(cont, resumed, "完成") { cont.resume(shellController()) }   // 重复完成——吞
            controller.resumeOnce(cont, resumed, "失败") { cont.resumeWithException(IOException("late")) }
            assertTrue(withTimeout(5_000) { probe.resultGate.await() }.getOrThrow() === landed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resumeOnce - 并发收口竞帧恰一发落地`() = runBlocking {
        try {
            // 结构钉测：128 发对轰——CAS 认领保恰一发落地、余者静默吞
            //（pre-fix 竞发第二发即 alreadyResumedError）
            val probe = SuspendedContProbe<MediaController?>()
            val cont = withTimeout(5_000) { probe.contGate.await() }
            val resumed = AtomicBoolean()
            val j1 = launch(Dispatchers.Default) {
                repeat(64) {
                    controller.resumeOnce(cont, resumed, "失败") { cont.resumeWithException(IOException("r1-$it")) }
                }
            }
            val j2 = launch(Dispatchers.Default) {
                repeat(64) {
                    controller.resumeOnce(cont, resumed, "完成") { cont.resume(shellController()) }
                }
            }
            j1.join()
            j2.join()
            val outcome = withTimeout(5_000) { probe.resultGate.await() }
            assertTrue(outcome.isSuccess || outcome.exceptionOrNull() is IOException)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `awaitController - 切片超时后迟到完成帧吞 在途片正常落地`() = runTest(scheduler) {
        try {
            // 端到端钉：首片超时把 cont1 转 CancelledContinuation 后迟到
            // set 帧——cont1 残积 listener 走 resumeOnce 终态吞（不炸完成
            // 线程），二片 cont2 正常落地，playQueue 成功返回
            val f = pendingFactory()
            val ctrl = shellController()
            val job = async {
                runCatching {
                    controller.playQueue(listOf(track("a1")), 0, src, PlaybackOrder.LINEAR)
                }
            }
            advanceTimeBy(PlaybackController.CONTROLLER_TIMEOUT_MS + 1)
            // worker 线程 set——两枚 listener（cont1 已取消/cont2 在途）内联齐发
            f.setOffThread(ctrl)
            runCurrent()                                       // 泵 dispatchResume
            assertTrue(job.await().isSuccess)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `awaitController - 失败帧 ExecutionException 壳解包 续体得根因`() = runTest(scheduler) {
        try {
            val f = pendingFactory()
            val job = async {
                runCatching {
                    controller.playQueue(listOf(track("a1")), 0, src, PlaybackOrder.LINEAR)
                }
            }
            runCurrent()                              // 推进到切片挂起（listener 已注册）
            f.setException(IOException("net-dead"))   // SettableFuture 失败壳——get() 抛 EE(cause)
            runCurrent()                              // 泵 dispatchResume
            val e = job.await().exceptionOrNull()
            assertTrue(e is IOException)              // 钉：非 ExecutionException——壳已解包
            assertEquals("net-dead", e?.message)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resumeOnce - 收口内重复 resume 产 ISE 被窄捕吞 首发结果保真`() = runBlocking {
        try {
            // 窄捕支直钉：认领方 lambda 体内对真 cont 连发两发——首发落地后
            // 第二发 cont.resume 经 resumeImpl 确定性抛 alreadyResumedError
            // ISE，命中 resumeOnce 的窄捕吞（不穿透 runBlocking 炸测）
            val probe = SuspendedContProbe<MediaController?>()
            val cont = withTimeout(5_000) { probe.contGate.await() }
            val landed = shellController()
            val resumed = AtomicBoolean()
            controller.resumeOnce(cont, resumed, "完成") {
                cont.resume(landed)
                cont.resume(shellController())        // 终态上第二发→ISE→窄捕吞
            }
            assertTrue(withTimeout(5_000) { probe.resultGate.await() }.getOrThrow() === landed)
            assertTrue(resumed.get())                 // 门闩已认领——后续帧走首闸吞
        } finally {
            scope.cancel()
        }
    }
}
