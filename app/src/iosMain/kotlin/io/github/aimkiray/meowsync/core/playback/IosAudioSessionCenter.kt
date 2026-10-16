@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.util.iosNsLog
import kotlinx.cinterop.*
import platform.AVFAudio.*
import platform.Foundation.*
import platform.darwin.NSObjectProtocol

/**
 * §7.3 `IosAudioSessionCenter`——AVAudioSession 类别/激活 + 打断与路由观察，
 * 对照 Android 侧 ExoPlayer 内建的两条音频焦点语义
 * （`PlaybackModule.buildExoPlayer`：`handleAudioFocus=true` +
 * `setHandleAudioBecomingNoisy=true`）：
 *
 * - `setCategory(.playback)` + `setActive(true)`：后台音频与锁屏控制的前提
 *   （另须宿主工程 Info.plist 声明 `UIBackgroundModes=audio`）。
 * - interruption：began → 记录播放意图并 `pause`（`AUDIOFOCUS_LOSS_TRANSIENT`
 *   语义；duck 降音量分支 v1 不落——`QueuePlayer` 接口无 volume 通道）；
 *   ended + `ShouldResume` → 恢复 `play`（对齐 handleAudioFocus 的自动续播）。
 * - routeChange：旧输出设备不可用（拔耳机/蓝牙断开）→ `pause`
 *   （becoming-noisy 等价语义）。
 *
 * 线程约定：通知经 `NSOperationQueue.mainQueue` 投递，handler 内 `QueueManager`
 * 非挂起 API（play/pause）满足其主线程契约（QueueManager.kt「非挂起——透传播放器
 * 仅主线程」段注）。
 *
 * 生命周期：K/N 无 `deinit`——`deactivate()` 由 `IosPlaybackHost` 显式驱动，
 * 负责反注册 `NSNotificationCenter` token 并停用会话。
 */
class IosAudioSessionCenter(
    private val queueManager: QueueManager,
) {
    private var active = false

    /** began 前的播放意图——ended+ShouldResume 时据此恢复（对齐 handleAudioFocus 语义） */
    private var resumeAfterInterruption = false

    private val observerTokens = mutableListOf<NSObjectProtocol>()

    /** 配置类别并激活会话 + 注册系统通知（幂等） */
    fun activate() {
        if (active) return
        val session = AVAudioSession.sharedInstance()
        // 类别/激活任一失败：会话未就位，不置 active、不注册观察——保留下次重试入口
        if (!sessionCall("setCategory(.playback)") { err ->
                session.setCategory(AVAudioSessionCategoryPlayback, err)
            }
        ) return
        if (!sessionCall("setActive(true)") { err -> session.setActive(true, err) }) return
        val center = NSNotificationCenter.defaultCenter
        observerTokens += center.addObserverForName(
            name = AVAudioSessionInterruptionNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { note -> onInterruption(note) }
        observerTokens += center.addObserverForName(
            name = AVAudioSessionRouteChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { note -> onRouteChange(note) }
        active = true
    }

    /** 反注册观察并停用会话（宿主 teardown） */
    fun deactivate() {
        observerTokens.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observerTokens.clear()
        resumeAfterInterruption = false
        if (active) {
            sessionCall("setActive(false)") { err ->
                AVAudioSession.sharedInstance().setActive(false, err)
            }
            active = false
        }
    }

    private fun onInterruption(note: NSNotification?) {
        val info = note?.userInfo ?: return
        val type = (info[AVAudioSessionInterruptionTypeKey] as? NSNumber)
            ?.unsignedLongLongValue ?: return
        when (type) {
            AVAudioSessionInterruptionTypeBegan -> {
                // 来电/Siri 抢占：记意图 + pause；意图位用 playingIntent（pWR
                // 口径——缓冲中被来电打断 isPlaying=false 也应恢复续播）
                resumeAfterInterruption = queueManager.playback.value.playingIntent
                queueManager.pause()
            }
            AVAudioSessionInterruptionTypeEnded -> {
                val options = (info[AVAudioSessionInterruptionOptionKey] as? NSNumber)
                    ?.unsignedLongLongValue ?: 0uL
                val shouldResume =
                    (options and AVAudioSessionInterruptionOptionShouldResume) != 0uL
                // 已知边界：打断期间用户手动暂停与程序 pause 不可分，此分支仍会
                // 按打断前意图续播（media3 handleAudioFocus 语义亦近似）
                if (resumeAfterInterruption && shouldResume) queueManager.play()
                resumeAfterInterruption = false
            }
        }
    }

    private fun onRouteChange(note: NSNotification?) {
        val info = note?.userInfo ?: return
        val reason = (info[AVAudioSessionRouteChangeReasonKey] as? NSNumber)
            ?.unsignedLongLongValue ?: return
        // 旧输出设备失效 = becoming-noisy（拔有线耳机/蓝牙断开）；不区分设备类型，
        // 与 Android `setHandleAudioBecomingNoisy` 的无差别暂停语义一致。
        if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) {
            queueManager.pause()
        }
    }

    /** `NSError**` out-param 桥接：布尔返回 + 失败 NSLog（err.value 读完整错误） */
    private inline fun sessionCall(
        action: String,
        block: (CPointer<ObjCObjectVar<NSError?>>) -> Boolean,
    ): Boolean = memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        val ok = block(err.ptr)
        if (!ok) {
            iosNsLog("$TAG: AVAudioSession $action 失败：${err.value?.localizedDescription ?: "未知错误"}")
        }
        ok
    }

    private companion object {
        const val TAG = "IosAudioSession"
    }
}
