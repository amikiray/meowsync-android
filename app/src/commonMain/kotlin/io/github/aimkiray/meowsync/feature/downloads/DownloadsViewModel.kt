package io.github.aimkiray.meowsync.feature.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.download.TrackDownloadManager
import io.github.aimkiray.meowsync.core.download.downloadErrorRetryable
import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.playback.PlaybackController
import io.github.aimkiray.meowsync.core.playback.QueueItemSourceType
import io.github.aimkiray.meowsync.core.playback.QueueSource
import io.github.aimkiray.meowsync.core.playback.TrackRegistry
import io.github.aimkiray.meowsync.ui.components.AppNotices
import kotlinx.coroutines.CancellationException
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
    val state: DownloadState,
    val stateLabel: String,
    /**
     * 0..1 有界进度；`-1f` = RUNNING 且服务端未给总长（totalBytes=null）的
     * 不定态哨兵——`PixelProgressBar` 对负值走扫描态；QUEUED/PAUSED 恒 0..1。
     */
    val progress: Float,
    val bytes: Long,
    val totalBytes: Long?,
    val sizeText: String,
    /** 归因后的错误文案——仅 FAILED/PAUSED 行携带（红字错误槽） */
    val errorText: String?,
    /** COMPLETED 行的副工件备注（`cover:*`/`lrc:*`）→ 低度非错误文案 */
    val noteText: String?,
    /**
     * FAILED 行重试可行性位（F-03）——[downloadErrorRetryable] 在持久化
     * `error` 词表上重判 `Throwable.isRetryableDownloadFailure`：
     * false = 确定性败（AUTH/UNPLAYABLE/4xx），行侧不渲「重试必败」动作。
     * 非 FAILED 行恒 true（仅 FAILED 行消费本位；PAUSED 的「继续」不经此判）。
     */
    val retryable: Boolean = true,
) {
    /** 进行中（QUEUED/RUNNING/PAUSED）——显示进度条 */
    val inFlight: Boolean
        get() = state == DownloadState.QUEUED ||
            state == DownloadState.RUNNING ||
            state == DownloadState.PAUSED
}

// 枚举穷举（无 else 原文透出兜底——CANCELLED 幽灵态已随词表移除）
internal fun stateLabel(state: DownloadState): String = when (state) {
    DownloadState.QUEUED -> "排队中"
    DownloadState.RUNNING -> "下载中"
    DownloadState.PAUSED -> "已暂停"
    DownloadState.COMPLETED -> "已完成"
    DownloadState.FAILED -> "失败"
}

/** §11.4 error 归因码 → 用户可读文案（纯函数，JVM 可测；空码后缀不产悬挂括号/冒号） */
internal fun errorLabel(error: String?): String? = when {
    error.isNullOrBlank() -> null
    error == TrackDownloadManager.ERR_NETWORK -> "网络断开，恢复后自动继续"
    error == "INSUFFICIENT_STORAGE" -> "存储空间不足"
    error == "AUTH" -> "登录已过期，请重新登录"
    error.startsWith("HTTP_") -> "服务器错误" + parenSuffix(error.removePrefix("HTTP_"))
    error.startsWith("UNPLAYABLE:") -> "曲目不可播放" +
        (unplayableReasonLabel(error.substringAfter(':'))?.let { "（$it）" } ?: "")
    error.startsWith("IO:") -> "写入失败" + colonSuffix(error.removePrefix("IO:"))
    error.startsWith("ERR:") -> "下载失败" + colonSuffix(error.removePrefix("ERR:"))
    else -> error
}

/** `HTTP_`/`UNPLAYABLE:` 型码后缀的括注尾段——空后缀不产 `（）` */
private fun parenSuffix(suffix: String): String =
    suffix.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: ""

/** `IO:`/`ERR:` 型码后缀的冒号尾段——空后缀不产裸冒号 */
private fun colonSuffix(suffix: String): String =
    suffix.takeIf { it.isNotBlank() }?.let { "：$it" } ?: ""

/**
 * 下载侧 `DownloadUnplayableException.reason` 原值 → 中文归因
 * （文案对齐播放侧 `failedReasonLabel` 的同族语义；未知码 → null 落通用文案，
 * 裸英文名不上屏）。`BAD_URL` 是下载域私有码，对位 `MALFORMED_URL` 文案。
 */
internal fun unplayableReasonLabel(reason: String): String? = when (reason) {
    "TRIAL_ONLY" -> "仅试听片段"
    "UNLOCK_FAILED" -> "无可用音源"
    "NOT_FOUND" -> "曲目不存在"
    "NO_SERVER_URL" -> "未配置服务器"
    "UNSUPPORTED_ID" -> "不支持的曲目"
    "BAD_URL" -> "音源地址异常"
    else -> null
}

/**
 * §11.3 COMPLETED 行 error 列的副工件备注（`cover:*`/`lrc:*`，`;` 分隔）→
 * 低度提示文案——不是错误，不进 errorText 红字槽；未知段原文透出（保守）。
 */
internal fun sidecarNoteLabel(error: String?): String? {
    if (error.isNullOrBlank()) return null
    val labels = error.split(';').mapNotNull { seg ->
        when {
            seg.startsWith("cover:") -> "封面未保存"
            seg.startsWith("lrc:") -> "歌词未保存"
            else -> seg.takeIf { it.isNotBlank() }
        }
    }.distinct()
    return if (labels.isEmpty()) null else labels.joinToString(" · ")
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
        // 负字节（异常计数/迁移脏值）不产 "-x B" 怪文案——归一为 0 B
        bytes < 0 -> "0 B"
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
    // S23：`track?.albumName!!` 不安全链——albumName 归一器可能返回空白串，
    // takeIf 挡掉空白再走 playlistId/trackId 兜底，不裸 !!
    val albumName = track?.albumName?.takeIf { it.isNotBlank() }
    val subtitle = when {
        artist.isNotBlank() -> artist
        track != null && track.ar.isNotEmpty() -> track.artistsText
        albumName != null -> albumName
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
        // S10：RUNNING 无总长 → -1f 不定态哨兵（PixelProgressBar 扫描态）；
        // 其余态恒夹取 0..1
        progress = if (state == DownloadState.RUNNING && totalBytes == null) {
            -1f
        } else {
            progress.coerceIn(0f, 1f)
        },
        bytes = bytes,
        totalBytes = totalBytes,
        sizeText = sizeText,
        // S6/S7：错误槽只挂 FAILED/PAUSED 的归因错误；COMPLETED 行 error 列
        // 装的是副工件备注（cover:*/lrc:*），走低度 noteText 不上红字
        errorText = if (state == DownloadState.FAILED || state == DownloadState.PAUSED) {
            errorLabel(error)
        } else {
            null
        },
        noteText = if (state == DownloadState.COMPLETED) sidecarNoteLabel(error) else null,
        // F-03：FAILED 行重试口挂可重试位——AUTH/UNPLAYABLE/4xx 确定性败
        // 不渲「重试必败」动作；非 FAILED 恒 true（PAUSED「继续」不经此判）
        retryable = state != DownloadState.FAILED || downloadErrorRetryable(error),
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
        /**
         * S13：首帧「加载中/空态」区分——combine 首次发射前 loaded=false，
         * 屏侧渲染 Loading 而非闪现「暂无下载任务」
         */
        val loaded: Boolean = false,
    ) {
        val hasFailed: Boolean get() = rows.any { it.state == DownloadState.FAILED }

        /**
         * F-01：批量「重试失败」入口可见位——FAILED 且行级 [DownloadRowUi.retryable]
         * 为真才计（`downloadErrorRetryable` 词表同谓词，与
         * `TrackDownloadManager.retryFailed` 引擎侧过滤同一函数源，行/批量
         * 判定恒一致）；仅剩 AUTH/UNPLAYABLE/4xx 确定性败行时入口不渲——
         * 必败重试即死入口。[hasFailed] 仍是「有失败行」纯事实面，不动。
         */
        val hasRetryableFailed: Boolean
            get() = rows.any { it.state == DownloadState.FAILED && it.retryable }
        val inFlightCount: Int get() = rows.count { it.inFlight }
    }

    val uiState: StateFlow<DownloadsUiState> = combine(
        downloadsManager.downloads,
        settings.wifiOnly,
    ) { list, wifi ->
        DownloadsUiState(
            rows = list.map { it.toRowUi(trackRegistry.get(it.trackId)) },
            wifiOnly = wifi,
            loaded = true,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())

    // ── 单行操作（manager 内部 applicationScope fire-and-forget） ──

    /**
     * S1/S2 统一收口：行/顶部操作的同步派发段（manager 各公开方法是
     * fire-and-forget 内部 launch，同步段异常仅可能来自 dispatch/锁路径）
     * 失败经 [AppNotices] 全局 snackbar 上报——不再静默只留日志。
     */
    private fun tryOp(op: () -> Unit) {
        runCatching(op).onFailure {
            if (it is CancellationException) throw it
            AppNotices.post("操作失败，请重试")
        }
    }

    fun pause(trackId: String) = tryOp { downloadsManager.pause(trackId) }

    fun resume(trackId: String) = tryOp { downloadsManager.resume(trackId) }

    fun cancel(trackId: String) {
        viewModelScope.launch { downloadsManager.removeDownloadsWithNotice(listOf(trackId), AppNotices::post) }
    }

    // ── 顶部操作 ──

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch {
            runCatching { settings.setWifiOnly(enabled) }
                .onFailure { e ->
                    if (e is CancellationException) throw e   // 协程取消不可吞
                    AppNotices.post("设置失败，请重试")
                }
        }
    }

    fun retryFailed() {
        viewModelScope.launch {
            // S1：挂起的 DAO/锁路径会真抛——runCatching 收口 + 用户可读提示，
            // 不再裸奔到 uncaught-exception
            runCatching { downloadsManager.retryFailed() }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    AppNotices.post("操作失败，请重试")
                }
        }
    }

    fun cancelAll() {
        val trackIds = uiState.value.rows.map { it.trackId }
        viewModelScope.launch { downloadsManager.removeDownloadsWithNotice(trackIds, AppNotices::post) }
    }

    /**
     * §11.5 COMPLETED 行 → 单曲队列播放（离线优先解析本地工件）。
     * S9：音频工件可能已被外删——先经 `LocalFileLocator.audioFile` 命中口径
     * （COMPLETED+文件存在）校验；miss 给「文件已被删除」提示，不静默走网络流。
     */
    fun playDownloaded(row: DownloadRowUi) {
        viewModelScope.launch { playDownloadedAccepted(row) }
    }

    /** @return true if the queue command was accepted. Missing file does not navigate. */
    suspend fun playDownloadedAccepted(row: DownloadRowUi): Boolean {
        val audio = try {
            downloadsManager.audioFile(row.trackId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppNotices.post("操作失败，请重试")
            return false
        }
        if (audio == null) {
            AppNotices.post("下载文件已被删除，请重新下载")
            return false
        }
        return runCatching {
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
            true
        }.onFailure { e ->
            if (e is CancellationException) throw e
            AppNotices.post("播放失败")
        }.getOrDefault(false)
    }
}
