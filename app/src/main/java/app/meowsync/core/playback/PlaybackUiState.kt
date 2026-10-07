package app.meowsync.core.playback

/**
 * §9.1 播放 UI 状态。`playbackState` 取 `Player.STATE_*` 整值
 *（`QueuePlayer.STATE_*` 常量同值，JVM 侧可用后者断言）。
 */
data class PlaybackUiState(
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val playbackState: Int = QueuePlayer.STATE_IDLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    val speed: Float = 1f,
    val error: String? = null,
) {
    companion object { val IDLE = PlaybackUiState() }
}
