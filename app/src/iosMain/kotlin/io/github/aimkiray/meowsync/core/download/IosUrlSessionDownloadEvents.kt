@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.epochMillisNow
import io.github.aimkiray.meowsync.core.util.iosNsLog
import platform.Foundation.NSLock
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * S3「DidFinish 先于登记」竞序界窗：合法 wake→登记亚秒级；
 * 运行期（非 wake）DidFinish 置位超龄视为污染——登记处不就地交付
 */
private const val BG_EVENTS_RACE_WINDOW_MS = 5_000L

/**
 * §3 后台会话事件回放收口（自 `IosUrlSessionDownloadTransport` 的
 * `backgroundEventsHandler`/`backgroundEventsFinishedAtMs` 字段与
 * `handleEventsForBackgroundSession`/`URLSessionDidFinishEventsForBackgroundURLSession`
 * 两方法体逐字提取）——[stateLock] 为主类传输态域锁同一实例（字段锁口径
 * 不变），[sessionIdentifier] 即 `backgroundSessionIdentifier` 实参：
 * - [registerCompletionHandler]：identifier 匹配本传输后台会话则登记
 *   handler（一次性语义——交付即清槽，下一轮事件回放由系统再发
 *   handleEvents 重新登记）；不匹配 → false，调用方须直调
 *   completionHandler 防系统挂起；
 * - [deliverFinishedEvents]：`URLSessionDidFinishEventsForBackgroundURLSession`
 *   回调体——一次性交付已登记 handler；未登记则记位（带时间戳）供
 *   登记处界窗判定就地交付。
 * 会话须先于事件回放创建——主传输 `init` 即建会话，DI 侧
 * `get<DownloadTransport>()` 即完成重建。
 */
internal class IosBackgroundSessionEvents(
    private val sessionIdentifier: String?,
) {
    /** 独立锁：与传输表/单次传输锁解耦，防止主线程 handleEventsForBackgroundSession 被磁盘 I/O 阻塞 */
    private val eventsLock = NSLock()

    /** §3：后台会话事件流收尾回调（`URLSessionDidFinishEventsForBackgroundURLSession` → 应用侧 handler） */
    private var backgroundEventsHandler: (() -> Unit)? = null

    /**
     * DidFinish 先于 handler 登记的竞序记位：`get<DownloadTransport>()` 建会话
     * 即触发回放（delegateQueue 并发），若回放完毕（DidFinish 已发）时
     * AppDelegate 侧 handler 尚未登记，登记点读此位立即直调——
     * `completionHandler` 不丢即不触系统看门狗。
     * S3：记位带时间戳——合法「wake→登记」竞序窗亚秒级；运行期
     * DidFinish（非 wake 场景：TDM lazy 建会话后 daemon 投递批收尾）也会
     * 置位，若不界窗，隔久的下一次登记会被污染成「就地交付」误放。
     * 仅 `now - didFinishAtMs < 60s` 才就地交付，过期位消费即弃。
     */
    private var backgroundEventsFinishedAtMs: Long? = null

    private inline fun <T> locked(block: () -> T): T = eventsLock.locked(block)

    /**
     * AppDelegate 接线本体：identifier 匹配本传输后台会话则登记
     * completionHandler，delegate 回放收尾后交付（一次性）；不匹配 →
     * false（本会话非后台配置），调用方须直调 completionHandler。
     */
    fun registerCompletionHandler(identifier: String, completionHandler: () -> Unit): Boolean {
        if (identifier != sessionIdentifier) return false
        var displaced: (() -> Unit)? = null
        var staleDropped = false
        val fireNow = locked {
            val finishedAt = backgroundEventsFinishedAtMs
            backgroundEventsFinishedAtMs = null     // 竞序位消费即清（过期位同弃）
            if (finishedAt != null &&
                epochMillisNow() - finishedAt < BG_EVENTS_RACE_WINDOW_MS
            ) {
                // 合法 wake 竞序：回放先于登记完毕——就地交付
                true
            } else {
                staleDropped = finishedAt != null
                // S5：同 identifier 二次登记覆盖旧 handler——旧值就地交付
                // 防泄漏（completionHandler 不调会触系统看门狗挂起）
                displaced = backgroundEventsHandler
                backgroundEventsHandler = completionHandler
                false
            }
        }
        displaced?.let {
            iosNsLog("BGSession: 同 identifier 二次登记——就地交付被覆盖的旧 handler")
            dispatch_async(dispatch_get_main_queue()) { it() }
        }
        when {
            fireNow -> {
                // n4：就地交付与登记待回放两分支分别留痕
                iosNsLog("BGSession: DidFinish 已回放先于登记——completionHandler 就地交付")
                dispatch_async(dispatch_get_main_queue()) { completionHandler() }
            }
            staleDropped -> iosNsLog(
                "BGSession: 过期 DidFinish 竞序位（>${BG_EVENTS_RACE_WINDOW_MS / 1000}s，" +
                    "运行期回放污染）丢弃——handler 正常登记待下轮回放",
            )
            else -> iosNsLog("BGSession: completionHandler 已登记——待 DidFinishEvents 回放交付")
        }
        return true
    }

    /** 新后台任务启动时清除前一次运行期 DidFinish 记位，避免下一次后台唤醒误提前释放 completionHandler */
    fun clearFinishedMarker() {
        locked { backgroundEventsFinishedAtMs = null }
    }

    /** `URLSessionDidFinishEventsForBackgroundURLSession` 回调体（逐字提取） */
    fun deliverFinishedEvents() {
        val handler = locked {
            val h = backgroundEventsHandler
            backgroundEventsHandler = null          // 一次性交付
            // S3：迟到登记竞序记位带时间戳——登记处界窗防运行期污染
            if (h == null) backgroundEventsFinishedAtMs = epochMillisNow()
            h
        }
        iosNsLog("BGSession: DidFinishEvents 回放收尾（handler=${if (handler != null) "交付" else "未登记"}）")
        // S2：completionHandler 须主线程调（Apple 明文——本回调跑在
        // delegateQueue 后台线程）——dispatch_async 主队列交付
        handler?.let { h ->
            dispatch_async(dispatch_get_main_queue()) { h() }
        }
    }
}
