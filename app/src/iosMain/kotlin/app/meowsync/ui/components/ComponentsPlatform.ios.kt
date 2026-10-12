package app.meowsync.ui.components

import androidx.compose.runtime.Composable
import app.meowsync.core.model.Track

/**
 * iOS 侧尚无 `ServerUrlStore`（onboarding/设置未迁，无服务端 base 可读）——
 * `file_` 曲封面暂缺；远程封面走 `remoteCoverThumb` 同口径 CDN 缩略
 *（与 `coverUrl` 非 file_ 分支 `thumbUrl(raw.toHttps(), sizePx)` 等价）。
 */
@Composable
internal actual fun trackCoverUrl(track: Track, sizePx: Int): String? {
    val raw = track.picUrl ?: track.albumOrNull?.picUrl ?: return null
    return remoteCoverThumb(raw, sizePx)
}

/** iOS 播放壳/DI 未建（`MiniPlayer` 虽在 commonMain，其 `koinViewModel` iOS 无图可取）——空渲染，槽高 0、chrome 不画。 */
@Composable
internal actual fun MiniPlayerContent(currentRoute: String?, onExpand: () -> Unit) {
}
