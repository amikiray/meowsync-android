@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSThread
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * `IosQueuePlayer` 的 per-item `NSNotificationCenter` 观测面（自
 * `IosQueuePlayer` 的 `itemObserverTokens` 字段与
 * `attachItemObservers`/`detachItemObservers`/`onMain` 三方法体**逐字提取**）——
 * 与装载进 `player.currentItem` 的物化项同生命周期（宿主 `loadSlot`/
 * `unloadCurrentItem` 原位调用）。回调为宿主私有方法绑定引用
 * （`onItemDidEnd`/`onItemFailed`/`reconcileAndEmit`——同一 `IosQueuePlayer`
 * 实例，无第二对象）；通知 `queue=null` 可落后台线程，`onMain` 统一钉主
 * 线程再进宿主对账，线程约束不变。
 */
internal class IosQueuePlayerItemWatch {

    /** 物化项通知观测 token（随宿主 `loadedItem` 同生命周期挂载/摘除） */
    private var tokens: List<Any> = emptyList()

    fun attach(
        item: AVPlayerItem,
        onDidEnd: (AVPlayerItem) -> Unit,
        onFailed: (AVPlayerItem, NSNotification?) -> Unit,
        onStalled: () -> Unit,
    ) {
        val center = NSNotificationCenter.defaultCenter
        tokens = listOf(
            center.addObserverForName(
                AVPlayerItemDidPlayToEndTimeNotification,
                `object` = item,
                queue = null,
            ) { n ->
                (n?.`object` as? AVPlayerItem)?.let { ended ->
                    onMain { onDidEnd(ended) }
                }
            },
            center.addObserverForName(
                AVPlayerItemFailedToPlayToEndTimeNotification,
                `object` = item,
                queue = null,
            ) { n ->
                (n?.`object` as? AVPlayerItem)?.let { failed ->
                    onMain { onFailed(failed, n) }
                }
            },
            center.addObserverForName(
                AVPlayerItemPlaybackStalledNotification,
                `object` = item,
                queue = null,
            ) { onMain { onStalled() } },
        )
        // item `status` 变化无通知等价物——由 status 轮询（宿主观测泵
        // `IosQueuePlayerObservers`）100ms 轮询 `item.status ==
        // AVPlayerItemStatusFailed` 经宿主对账回调捕获。
    }

    fun detach() {
        val center = NSNotificationCenter.defaultCenter
        tokens.forEach { center.removeObserver(it) }
        tokens = emptyList()
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (NSThread.isMainThread) {
            block()
        } else {
            dispatch_async(dispatch_get_main_queue()) { block() }
        }
    }
}
