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
 *   语义；duck 降音量分支 v1 仍不落——`QueuePlayer` 现有 volume 通道，
 *   但打断 ducking 策略不在本次通道实现范围内）；
 *   ended + `ShouldResume` → `reactivate()` 重建会话后 `play`
 *   （对齐 handleAudioFocus 的自动续播）。
 * - `MediaServicesWereReset` → 复位 `active` 并按播放意图重建会话续播。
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
        resumeAfterInterruption = false
        if (active) return
        val session = AVAudioSession.sharedInstance()
        // 类别/激活任一失败：会话未就位，不置 active、不注册观察——保留下次重试入口
        if (!sessionCall("setCategory(.playback)") { err ->
                session.setCategory(AVAudioSessionCategoryPlayback, err)
            }
        ) return
        if (!sessionCall("setActive(true)") { err -> session.setActive(true, err) }) return
        registerObservers()
        active = true
    }

    private fun reactivateSession(): Boolean {
        val session = AVAudioSession.sharedInstance()
        if (!sessionCall("setCategory(.playback)") { err ->
                session.setCategory(AVAudioSessionCategoryPlayback, err)
            }
        ) {
            active = false
            return false
        }
        if (!sessionCall("setActive(true)") { err -> session.setActive(true, err) }) {
            active = false
            return false
        }
        registerObservers()
        active = true
        return true
    }

    /**
     * 重新激活（**不**走 `active` 幂等早退）：系统在打断开始或媒体服务重置时
     * 已停用本 app 的会话，但 `active` 位仍为 true——此时仅 `play()` 会无声或
     * 永久 BUFFERING。本入口先重新 `setCategory` + `setActive(true)` 重建会话，
     * 成功后再 `play()` 续播。
     *
     * 任一步失败即把 `active` 置 false：`IosPlaybackHost` 的 `playingIntent`
     * 下一 true 边沿会再走 `activate()` 重试，`active` 不会被永久钉成 true。
     */
    fun reactivate() {
        if (!reactivateSession()) return
        queueManager.play()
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

    /** 注册系统通知（幂等：`reactivate()` 复用；已有 token 时不重复注册） */
    private fun registerObservers() {
        if (observerTokens.isNotEmpty()) return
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
        observerTokens += center.addObserverForName(
            name = AVAudioSessionMediaServicesWereResetNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { onMediaServicesWereReset() }
    }

    private fun onInterruption(note: NSNotification?) {
        val info = note?.userInfo ?: return
        val type = (info[AVAudioSessionInterruptionTypeKey] as? NSNumber)
            ?.unsignedLongLongValue ?: return
        when (type) {
            AVAudioSessionInterruptionTypeBegan -> {
                // 来电/Siri/其他应用抢占：系统已停用本 App 会话且不保证必发 Ended；
                // 立即复位 active=false，确保用户手动切回点播放时 activate() 会重新激活会话
                active = false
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
                if (resumeAfterInterruption && shouldResume) {
                    // 系统在打断期间已停用本 app 的会话：`activate()` 的 active
                    // 幂等早退在此不可用，必须先重建会话再 play，否则无声/永久
                    // BUFFERING
                    reactivate()
                } else {
                    // 不续播：会话同样已被系统停用——复位幂等位，让下一个
                    // playWhenReady 边沿经 activate() 重新 setCategory/setActive
                    active = false
                }
                resumeAfterInterruption = false
            }
        }
    }

    /**
     * `AVAudioSessionMediaServicesWereResetNotification`：媒体服务进程崩溃重启，
     * 会话与所有已缓存 `AVPlayerItem` 均已失效。不能经 `queueManager.play()` 恢复
     * （此时 `playingIntent` 仍为 true，`playAlreadyEffective()` 恒短路为 no-op）；
     * 须重建会话后绕过幂等闸直接重载/续播当前项，未播态仅清失效物化缓存而不抢占音频焦点。
     */
    internal fun onMediaServicesWereReset() {
        active = false
        val shouldResume = queueManager.playback.value.playingIntent
        val iosPlayer = queueManager.player as? IosQueuePlayer
        if (shouldResume) {
            if (!reactivateSession()) {
                iosPlayer?.resetAfterMediaServicesReset(reloadCurrent = false)
                queueManager.pause()
                return
            }
            if (iosPlayer != null) {
                iosPlayer.resetAfterMediaServicesReset(reloadCurrent = true)
            } else {
                queueManager.retryCurrent()
            }
        } else {
            iosPlayer?.resetAfterMediaServicesReset(reloadCurrent = false)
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
