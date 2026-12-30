package io.github.aimkiray.meowsync.core.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * `playback` 镜像投影——`QueueManager` 的 `PlaybackUiState` 发射器持有壳。
 *
 * 只搬运 `QueuePlayer` 快照/意图记账位到 UI 态：不持锁、不回调播放器；
 * 直写（`_playback.value = copy(...)`，非 CAS）与原内联实现逐位同构。
 * repeatMode 对账重断言与 `lastPositionMs` 采样是 `QueueManager` 侧
 * 事务（播放器写+簿记），留在调用方——本类纯做「值 → UI 态」投影。
 */
internal class PlaybackProjection {

    private val _playback = MutableStateFlow(PlaybackUiState.IDLE)

    /** `QueueManager.playback` 投影面 */
    val flow: StateFlow<PlaybackUiState> = _playback.asStateFlow()

    /**
     * 未挂接期归零播放器镜像（进度保留 `positionMs` 供恢复；音量/倍速保留缓存标量）——
     * 防 detach 后 UI 残留陈旧 state/duration 或将已调倍速回跳 1x。pWR 镜像写
     * `shouldBePlaying`：意图存活显 ⏸，与 toggle 判据（未挂接期落 shouldBePlaying
     * 记账位）同口径——图标与意图不漂移。
     */
    fun refreshDetached(
        shouldBePlaying: Boolean,
        positionMs: Long,
        volume: Float,
        speed: Float = 1f,
    ) {
        _playback.update {
            it.copy(
                isPlaying = false,
                playWhenReady = shouldBePlaying,
                playbackState = QueuePlayer.STATE_IDLE,
                positionMs = positionMs,
                durationMs = 0,
                bufferedMs = 0,
                speed = speed,
                volume = volume,
                endedIsFailure = false,
            )
        }
    }

    fun updateDetachedVolume(volume: Float) {
        _playback.update { it.copy(volume = volume) }
    }

    fun updateDetachedSpeed(speed: Float) {
        _playback.update { it.copy(speed = speed) }
    }

    /** 挂接期镜像——透传播放器实物字段（采样时机由调用方定） */
    fun refreshAttached(p: QueuePlayer) {
        _playback.update {
            it.copy(
                isPlaying = p.isPlaying,
                playWhenReady = p.playWhenReady,
                playbackState = p.playbackState,
                positionMs = p.positionMs,
                durationMs = p.durationMs,
                bufferedMs = p.bufferedPositionMs,
                speed = p.speed,
                volume = p.volume,
                endedIsFailure = p.endedIsFailure,
            )
        }
    }

    /** 播放错误提示出口（snackbar 文案由 UI 消费后 `clearError`） */
    fun reportError(message: String) {
        _playback.update { it.copy(error = message) }
    }

    fun clearError() {
        _playback.update { if (it.error != null) it.copy(error = null) else it }
    }
}
