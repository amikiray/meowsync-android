package app.meowsync.feature.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.meowsync.core.data.DownloadEntity
import app.meowsync.core.data.DownloadStates
import app.meowsync.core.data.SettingsRepository
import app.meowsync.core.download.TrackDownloadManager
import app.meowsync.core.model.Artist
import app.meowsync.core.model.Track
import app.meowsync.core.playback.PlaybackController
import app.meowsync.core.playback.QueueItemSourceType
import app.meowsync.core.playback.QueueSource
import app.meowsync.core.playback.TrackRegistry
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** §11.5 下载管理屏行模型（纯数据） */
data class DownloadRowUi(
    val trackId: String,
    val title: String,
    val subtitle: String,
    /** entity.artist 原始快照列——stubTrack 补 ar 只认本字段，不吃 subtitle 兜底链 */
    val artist: String,
    /** 曲长快照（ms）：entity v3 列优先，registry 兜底；0=未知（播放桩不补 dt） */
    val durationMs: Long,
    val state: String,
    val stateLabel: String,
    /** 0..1；进行态展示进度条 */
    val progress: Float,
    val bytes: Long,
    val totalBytes: Long?,
    val sizeText: String,
    /** 归因后的错误/备注文案（FAILED/PAUSED-NETWORK 行展示） */
    val errorText: String?,
) {
    /** 进行中（QUEUED/RUNNING/PAUSED）——显示进度条 */
    val inFlight: Boolean
        get() = state == DownloadStates.QUEUED ||
            state == DownloadStates.RUNNING ||
            state == DownloadStates.PAUSED
}

internal fun stateLabel(state: String): String = when (state) {
    DownloadStates.QUEUED -> "排队中"
    DownloadStates.RUNNING -> "下载中"
    DownloadStates.PAUSED -> "已暂停"
    DownloadStates.COMPLETED -> "已完成"
    DownloadStates.FAILED -> "失败"
    DownloadStates.CANCELLED -> "已取消"
    else -> state
}

/** §11.4 error 归因码 → 用户可读文案（纯函数，JVM 可测） */
internal fun errorLabel(error: String?): String? = when {
    error.isNullOrBlank() -> null
    error == TrackDownloadManager.ERR_NETWORK -> "网络断开，恢复后自动继续"
    error == "INSUFFICIENT_STORAGE" -> "存储空间不足"
    error == "AUTH" -> "登录已过期，请重新登录"
    error.startsWith("HTTP_") -> "服务器错误（${error.removePrefix("HTTP_")}）"
    error.startsWith("UNPLAYABLE:") -> "曲目不可播放（${error.substringAfter(':')}）"
    error.startsWith("IO:") -> "写入失败：${error.removePrefix("IO:")}"
    error.startsWith("ERR:") -> "下载失败：${error.removePrefix("ERR:")}"
    else -> error
}

/** toRowUi subtitle 的 playlistId 兜底前缀 */
private const val PLAYLIST_SUBTITLE_PREFIX = "歌单："

internal fun formatBytes(bytes: Long): String {
    val kib = 1024.0
    // `"%.1f".format` 等价：HALF_UP 一位小数（字节域非负），整值补一位小数点——
    // %.1f 恒带一位小数（"12"→"12.0"），Double.toString 最短串形态一致
    fun d1(v: Double): String {
        val r = kotlin.math.floor(v * 10.0 + 0.5) / 10.0
        return if (r == r.toLong().toDouble()) "${r.toLong()}.0" else r.toString()
    }
    return when {
        bytes >= 1L shl 30 -> "${d1(bytes / (kib * kib * kib))} GB"
        bytes >= 1L shl 20 -> "${d1(bytes / (kib * kib))} MB"
        bytes >= 1L shl 10 -> "${d1(bytes / kib)} KB"
        else -> "$bytes B"
    }
}

/**
 * §11.5 行渲染映射（纯函数，JVM 可测）：
 * 行标题优先 `DownloadEntity.title`/`artist` 快照列（schema v2——冷启后 registry
 * 未暖也有据可渲）；空列回退进程内 `TrackRegistry`，再退 trackId + playlistId。
 */
internal fun DownloadEntity.toRowUi(track: Track?): DownloadRowUi {
    val title = title.takeIf { it.isNotBlank() }
        ?: track?.name?.takeIf { it.isNotBlank() }
        ?: trackId
    val subtitle = when {
        artist.isNotBlank() -> artist
        track != null && track.ar.isNotEmpty() -> track.artistsText
        track?.albumName != null -> track.albumName!!
        playlistId != null -> "$PLAYLIST_SUBTITLE_PREFIX$playlistId"
        else -> trackId
    }
    val sizeText = buildString {
        append(formatBytes(bytes))
        totalBytes?.let { append(" / ${formatBytes(it)}") }
    }
    return DownloadRowUi(
        trackId = trackId,
        title = title,
        subtitle = subtitle,
        artist = artist,
        durationMs = durationMs.takeIf { it > 0 } ?: track?.durationMs ?: 0,
        state = state,
        stateLabel = stateLabel(state),
        progress = progress.coerceIn(0f, 1f),
        bytes = bytes,
        totalBytes = totalBytes,
        sizeText = sizeText,
        errorText = errorLabel(error),
    )
}

/**
 * §11.5 playDownloaded 离线桩（DEF-02/05）：registry miss 时按行快照补水——
 * 曲名→name、艺人快照→ar、durationMs→dt，播放器/队列不再「未知艺术家 · 0 秒」。
 * ar 只认 [DownloadRowUi.artist]（entity.artist 原始列），不吃 subtitle 兜底链——
 * albumName/"歌单：…"/trackId 档均非艺人，宁显「未知艺术家」也不把专辑名/
 * 歌单编码/裸 id 标成艺人；`StreamUrlResolver` 离线优先本地工件命中依旧不需
 * 凭据（§8.6 步骤 0）。
 */
internal fun DownloadRowUi.stubTrack(): Track = Track(
    id = trackId,
    name = title,
    ar = artist.takeIf { it.isNotBlank() }
        ?.let { listOf(Artist(name = it)) }
        ?: emptyList(),
    dt = durationMs.takeIf { it > 0 },
)

/**
 * §11.5 下载管理屏 ViewModel：`downloads` Room Flow 直通 +
 * `wifi_only_downloads` 开关；行操作代理 `TrackDownloadManager`
 * （pause/resume/cancel 为 fire-and-forget，retryFailed 挂起）。
 *
 * 「COMPLETED 行点击 → 询问播放」经 `PlaybackController.playQueue` 构造
 * 单曲队列：registry 命中的完整 Track 直通；miss 落 [stubTrack] 快照桩——
 * `StreamUrlResolver` 离线优先，本地工件命中时无需曲目元信息（§8.6 步骤 0），
 * 桩上的 ar/dt 仅用于播放器/队列 UI 展示（DEF-02/05）。
 */
class DownloadsViewModel(
    private val downloadsManager: TrackDownloadManager,
    private val settings: SettingsRepository,
    private val trackRegistry: TrackRegistry,
    private val playbackController: PlaybackController,
) : ViewModel() {

    data class DownloadsUiState(
        val rows: List<DownloadRowUi> = emptyList(),
        val wifiOnly: Boolean = true,
    ) {
        val hasFailed: Boolean get() = rows.any { it.state == DownloadStates.FAILED }
        val inFlightCount: Int get() = rows.count { it.inFlight }
    }

    val uiState: StateFlow<DownloadsUiState> = combine(
        downloadsManager.downloads,
        settings.wifiOnly,
    ) { list, wifi ->
        DownloadsUiState(
            rows = list.map { it.toRowUi(trackRegistry.get(it.trackId)) },
            wifiOnly = wifi,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())

    // ── 单行操作（manager 内部 applicationScope fire-and-forget） ──

    fun pause(trackId: String) = downloadsManager.pause(trackId)

    fun resume(trackId: String) = downloadsManager.resume(trackId)

    fun cancel(trackId: String) = downloadsManager.cancel(trackId)

    // ── 顶部操作 ──

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { runCatching { settings.setWifiOnly(enabled) } }
    }

    fun retryFailed() {
        viewModelScope.launch { downloadsManager.retryFailed() }
    }

    fun cancelAll() = downloadsManager.cancelAll()

    /** §11.5 COMPLETED 行 → 单曲队列播放（离线优先解析本地工件） */
    fun playDownloaded(row: DownloadRowUi) {
        viewModelScope.launch {
            runCatching {
                // registry 命中的完整 Track 优先（provider 凭据全，行为不变）；
                // 否则行快照桩（name/ar/dt 补水——DEF-02/05），`StreamUrlResolver`
                // 离线优先，本地工件命中不需元信息
                val track = trackRegistry.get(row.trackId) ?: row.stubTrack()
                playbackController.playQueue(
                    items = listOf(track),
                    startIndex = 0,
                    source = QueueSource(
                        type = QueueItemSourceType.SINGLE,
                        id = row.trackId,
                        name = row.title,
                    ),
                )
            }
        }
    }
}
