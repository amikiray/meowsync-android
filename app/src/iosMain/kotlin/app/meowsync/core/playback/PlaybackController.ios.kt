package app.meowsync.core.playback

import app.meowsync.core.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * iOS actual（编译期占位壳）：iOS 播放引擎未建——暴露 expect 面、状态流
 * 恒持 IDLE/EMPTY，命令为 no-op。随 iOS 播放壳接入换真实现
 * （Android 等价实现见 `AndroidPlaybackController`——MediaController +
 * QueueManager 透传）。
 */
actual class PlaybackController {
    private val _playback = MutableStateFlow(PlaybackUiState.IDLE)
    actual val playback: StateFlow<PlaybackUiState> = _playback

    actual val queueState: StateFlow<QueueState> = MutableStateFlow(QueueState.EMPTY)

    actual suspend fun playQueue(
        items: List<Track>,
        startIndex: Int,
        source: QueueSource,
        order: PlaybackOrder,
    ) {
        // no-op：iOS 播放引擎未接入
    }

    actual suspend fun togglePlayPause() {}
    actual suspend fun next() {}
    actual suspend fun previous() {}
    actual suspend fun seekTo(positionMs: Long) {}
    actual suspend fun toggleLoop() {}
    actual suspend fun toggleShuffle() {}
    actual suspend fun setSpeed(speed: Float) {}
    actual fun clearError() {}
}
