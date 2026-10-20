@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import platform.AVFoundation.AVPlayer
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.removeTimeObserver
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

private const val PERIODIC_OBSERVER_SEC = 0.5
private const val PERIODIC_TIMESCALE = 4
/** 状态轮询间隔——100ms，reconcile 只在边沿上报故廉价 */
private const val STATUS_POLL_NS = 100L * 1000 * 1000

/**
 * `IosQueuePlayer` 的 AVPlayer 级观测泵（自 `IosQueuePlayer` 的
 * `statusPollActive`/`statusPollGen`/`timeObserverToken` 三字段与
 * `scheduleStatusPoll`/`ensureObserversRunning`/`release` 观测摘除段
 * **逐字提取**）——两条链都只到对账入口（[onReconcile] 边沿节流），不直发事件。
 *
 * [player] 即宿主同一 `AVPlayer` 实例（构造注入，同一对象——观测链与宿主
 * 播放体一一对应，无第二实例）；[onReconcile] 即宿主 `reconcileAndEmit`
 * 绑定引用（对账/节流逻辑留在宿主，本件只管挂链/摘链/续链）。
 * 线程约束不变：公开方法在播放器应用线程（主线程）调用，链内块已在
 * 主队列/主 dispatch_after 上跑。
 */
internal class IosQueuePlayerObservers(
    private val player: AVPlayer,
    private val onReconcile: () -> Unit,
) {

    /**
     * 状态轮询链（KVO 替代）。K/N 侧 ObjC category 方法暴露为扩展函数——
     * `observeValueForKeyPath` 不可 override，匿名 `NSObject` 同名成员也不
     * 绑定 selector（W3 iosTest 实证：addObserver 链路消息抵达即抛
     * `NSInternalInconsistencyException ... not handled`）；block-KVO 的
     * `NSKeyValueObservation`/`observe:options:changeHandler:` 未进本 K/N
     * Foundation platform lib。正解：100ms 自续 `dispatch_after` 主队列轮询
     * 调 [onReconcile]——同一对账入口，timeControlStatus/item.status
     * Failed 边沿检测粒度 ≤100ms（500ms 周期观测继续作兜底）。
     */
    private var statusPollActive = false

    /**
     * 轮询链世代令牌——`dispatch_after` 已在途的块无法被 [release] 撤销，
     * 捕获本世代的旧块到期时校验失配即不再续链（<100ms 窗内
     * release→revive 不致叠出第二条永久轮询链）。
     */
    private var statusPollGen = 0

    private var timeObserverToken: Any? = null

    private fun scheduleStatusPoll() {
        val gen = statusPollGen
        dispatch_after(
            dispatch_time(DISPATCH_TIME_NOW, STATUS_POLL_NS),
            dispatch_get_main_queue(),
        ) {
            if (statusPollActive && gen == statusPollGen) {
                onReconcile()
                scheduleStatusPoll()
            }
        }
    }

    /**
     * 观测链起步（100ms status 轮询 + 500ms 周期观测兜底）——init 与
     * `reviveAfterRelease` 共用；幂等（已活的链不重复挂接）。
     * 两条链都只到对账入口（[onReconcile] 边沿节流），不直发事件。
     */
    fun ensureObserversRunning() {
        if (!statusPollActive) {
            statusPollActive = true
            scheduleStatusPoll()
        }
        if (timeObserverToken == null) {
            timeObserverToken = player.addPeriodicTimeObserverForInterval(
                interval = CMTimeMakeWithSeconds(PERIODIC_OBSERVER_SEC, PERIODIC_TIMESCALE),
                queue = dispatch_get_main_queue(),
                usingBlock = { onReconcile() },
            )
        }
    }

    /**
     * `IosQueuePlayer.release` 的观测摘除段——摘周期观测、停轮询链
     * （`statusPollGen++` 使在途旧块校验失配不续链）。宿主序列内原位调用，
     * 与宿主 `reviveAfterRelease`→[ensureObserversRunning] 复活路径成对。
     */
    fun release() {
        timeObserverToken?.let { player.removeTimeObserver(it) }
        timeObserverToken = null
        statusPollActive = false
        statusPollGen++   // 在途 dispatch_after 旧块到期校验失配→不续链
    }
}
