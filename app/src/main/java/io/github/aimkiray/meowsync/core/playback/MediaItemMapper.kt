package io.github.aimkiray.meowsync.core.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.util.coverUrl

/**
 * §8.4 `Track → MediaItem`。`mediaId` 恒等于 `track.id`——`ResolvingDataSource`
 * 按它反查 resolver；URI 为 `meowsync://resolve/<id>` 占位 scheme（真实地址懒解析）。
 * provider 凭据兜底走 `TrackRegistry`（§9.5），MediaItem extras 不冗余携带。
 * S8：已下载曲 artworkUri 优先本地 `.cover` 工件（`file://`——Media3 默认
 * BitmapLoader 直读本地 URI），未命中回落远端链（通知图无凭据恒 proxied=false）。
 */
class MediaItemMapper(
    private val baseUrlStore: ServerUrlStore,
    private val localCovers: DownloadedCoverIndex,
) {
    fun toMediaItem(track: Track, queueId: Long? = null): MediaItem = MediaItem.Builder()
        .setTag(queueId)
        .setMediaId(track.id)
        .setUri("$RESOLVE_URI_PREFIX${Uri.encode(track.id)}")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.name)
                .setArtist(track.artistsText)
                .setAlbumTitle(track.albumOrNull?.name)
                // proxied=false：Media3 默认 BitmapLoader 不带会话 cookie，/img-proxy
                // 在 authGate 内会 401——通知图保持直连（包代理前的现状语义）
                .setArtworkUri(
                    (
                        localCovers.coverUri(track.id)
                            ?: track.coverUrl(baseUrlStore.currentHttpUrl(), COVER_SIZE_PX, proxied = false)
                        )
                        ?.let(Uri::parse),
                )
                .build(),
        )
        .build()

    companion object {
        const val RESOLVE_SCHEME = "meowsync"
        const val RESOLVE_URI_PREFIX = "meowsync://resolve/"
        const val COVER_SIZE_PX = 192
    }
}
