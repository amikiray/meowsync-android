package io.github.aimkiray.meowsync.ui.components

import androidx.compose.runtime.Composable
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.util.coverUrls
import io.github.aimkiray.meowsync.feature.player.MiniPlayer

// `LocalServerUrlProvider`/`LocalDownloadedCovers` 已上提 commonMain
// `CoverImage.kt`（common 各屏调用面共用）——本文件经同包直接引用；
// `MainViewController` 注入 DI 图同一单例，`trackCoverUrls` 重组期直读。

/**
 * iOS actual：S8 本地工件链首 + common `coverUrls` 远端兜底——
 * `LocalDownloadedCovers` 命中的 `file://` URI 居首（已下载 `.cover` 工件，
 * 离线直读；缺席/外删时 Coil 顺链落远端）；其后 `file_` 曲走
 * `platformCoverFileUrl`（`core/util/CoverUrls.ios.kt`：ktor `URLBuilder`
 * 同构拼接 `<base>/downloads/songs/<id>/file?playlistId=local_uploads&
 * kind=cover[&v=]`，与 android `HttpUrl.newBuilder` 链输出等价）；
 * picUrl/CDN 曲走 `thumbUrl`（与 `remoteCoverThumb` 逐字同规则）。base
 * 未配置（onboarding 前的空串态）时 file_ 封面落空、远程封面照常。
 */
@Composable
internal actual fun trackCoverUrls(track: Track, sizePx: Int): List<String> =
    listOfNotNull(LocalDownloadedCovers.current?.coverUri(track.id)) +
        coverUrls(track, LocalServerUrlProvider.current, sizePx)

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
