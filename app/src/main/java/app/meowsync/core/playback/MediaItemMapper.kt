package app.meowsync.core.playback

import android.net.Uri
import androidx.core.os.bundleOf
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.meowsync.core.model.Track
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.util.coverUrl
import app.meowsync.core.util.sourceKind
import javax.inject.Inject
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * §8.4 `Track → MediaItem`。`mediaId` 恒等于 `track.id`——`ResolvingDataSource`
 * 按它反查 resolver；URI 为 `meowsync://resolve/<id>` 占位 scheme（真实地址懒解析）。
 * `extras.provider`/`trackJson` 供错误归因与 registry 无命中时的凭据兜底。
 */
class MediaItemMapper @Inject constructor(
    private val json: Json,
    private val baseUrlStore: ServerUrlStore,
) {
    fun toMediaItem(track: Track): MediaItem = MediaItem.Builder()
        .setMediaId(track.id)
        .setUri("$RESOLVE_URI_PREFIX${Uri.encode(track.id)}")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.name)
                .setArtist(track.artistsText)
                .setAlbumTitle(track.albumOrNull?.name)
                .setArtworkUri(track.coverUrl(baseUrlStore.currentHttpUrl(), COVER_SIZE_PX)?.let(Uri::parse))
                .build(),
        )
        .setRequestMetadata(
            MediaItem.RequestMetadata.Builder()
                .setExtras(
                    bundleOf(
                        EXTRA_PROVIDER to track.sourceKind().name,
                        EXTRA_TRACK_JSON to json.encodeToString(track),
                    ),
                )
                .build(),
        )
        .build()

    companion object {
        const val RESOLVE_SCHEME = "meowsync"
        const val RESOLVE_URI_PREFIX = "meowsync://resolve/"
        const val EXTRA_PROVIDER = "provider"
        const val EXTRA_TRACK_JSON = "trackJson"
        const val COVER_SIZE_PX = 192
    }
}
