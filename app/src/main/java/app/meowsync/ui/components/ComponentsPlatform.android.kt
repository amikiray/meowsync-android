package app.meowsync.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import app.meowsync.core.model.Track
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.util.coverUrl
import app.meowsync.feature.player.MiniPlayer

/**
 * 封面取图用的服务端 base URL 载体（§8.7：`file_` 曲封面必须拼服务端路径）。
 * MainActivity 在 CompositionLocal 注入 NetworkModule 的同一 ServerUrlStore 单例。
 *
 * T6b：`ServerUrlStore`/`coverUrl` 走 okhttp `HttpUrl`（JVM-only）滞留 androidMain，
 * 故本 local 一并留 android——common `TrackCover` 经 [trackCoverUrl] expect 间接读。
 */
val LocalServerUrlStore = compositionLocalOf<ServerUrlStore?> { null }

@Composable
internal actual fun trackCoverUrl(track: Track, sizePx: Int): String? {
    // common LocalServerUrlProvider 优先（img-proxy 化后的统一缝）；
    // LocalServerUrlStore 兜底——旧注入点未迁期间 trackCoverUrl 不丢 base
    val provider = LocalServerUrlProvider.current ?: LocalServerUrlStore.current
    return coverUrl(track, provider, sizePx)
}

@Composable
internal actual fun MiniPlayerContent(currentRoute: String?, onExpand: () -> Unit) {
    MiniPlayer(currentRoute = currentRoute, onExpand = onExpand)
}
