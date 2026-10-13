package app.meowsync.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import app.meowsync.core.model.Track
import app.meowsync.core.network.ServerUrlProvider
import app.meowsync.core.util.coverUrl
import app.meowsync.feature.player.MiniPlayer

/**
 * iOS 侧服务端 base URL 的 CompositionLocal 载体——镜像 androidMain
 * `LocalServerUrlStore`（android `ServerUrlStore` 收窄为 common
 * `ServerUrlProvider` 窄口）。`MainViewController` 注入 DI 图同一单例；
 * `trackCoverUrl` 重组期直读（不 remember——与 android
 * `LocalServerUrlStore.current?.currentHttpUrl()` 同频：换服/首配后重组
 * 即见新 base）。
 */
val LocalServerUrlProvider = compositionLocalOf<ServerUrlProvider?> { null }

/**
 * iOS actual：委托 common `coverUrl`（§8.7 归一）——`file_` 曲走
 * `platformCoverFileUrl`（`core/util/CoverUrls.ios.kt`：ktor `URLBuilder`
 * 同构拼接 `<base>/downloads/songs/<id>/file?playlistId=local_uploads&
 * kind=cover[&v=]`，与 android `HttpUrl.newBuilder` 链输出等价）；
 * picUrl/CDN 曲走 `thumbUrl`（与 `remoteCoverThumb` 逐字同规则）。base
 * 未配置（onboarding 前的空串态）时 file_ 封面落空、远程封面照常——
 * common `coverUrl` 原生语义。
 *
 * 「本地已下载封面」分支记档：`coverUrl` 在 android 侧亦无本地工件短路
 * （封面恒走服务端 `/downloads/...` 口径；`LocalFileLocator.coverFile` 是
 * Phase 4 备口，`IosLocalFileLocator` 下载表当前恒空自然落空）——iOS
 * 不另开本地分支，两端零漂移。
 */
@Composable
internal actual fun trackCoverUrl(track: Track, sizePx: Int): String? =
    coverUrl(track, LocalServerUrlProvider.current, sizePx)

/**
 * iOS actual：转发 common `MiniPlayer`（与 android actual 逐字同形）——
 * 原「空渲染」是 iOS DI 未就位的过渡（`koinViewModel` 无图可取）；Phase 3
 * DI 图装配 ViewModel 层后本口收口。状态源 = `PlaybackController.queueState/
 * playback`（PlayerViewModel 透传）；3dp 分段进度线 + 40dp `TrackCover` +
 * marquee 曲名 + 艺人 + 播放暂停/下一首 ghost 钮、点击 `onExpand`→player
 * 路由、长按 `TrackMenuSheet`、隐藏路由集与 `queueState.current==null`
 * 早退——逐项同 android 语义，零复刻漂移。
 */
@Composable
internal actual fun MiniPlayerContent(currentRoute: String?, onExpand: () -> Unit) {
    MiniPlayer(currentRoute = currentRoute, onExpand = onExpand)
}
