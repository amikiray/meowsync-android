package app.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.meowsync.core.model.Track
import app.meowsync.core.network.ServerUrlStore
import app.meowsync.core.util.coverUrl
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade

/**
 * 封面取图用的服务端 base URL 载体（§8.7：`file_` 曲封面必须拼服务端路径）。
 * MainActivity 在 CompositionLocal 注入 NetworkModule 的同一 ServerUrlStore 单例。
 */
val LocalServerUrlStore = compositionLocalOf<ServerUrlStore?> { null }

/**
 * §8.7 封面图（Coil3，共享 OkHttpClient——Cookie/UA 由 SingletonImageLoader 回带）。
 * 加载中/失败/无 URL 统一落 [CoverPlaceholder]。
 */
@Composable
fun CoverImage(
    url: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
    contentDescription: String? = null,
) {
    val shape = RoundedCornerShape(corner)
    if (url.isNullOrBlank()) {
        CoverPlaceholder(modifier.clip(shape))
        return
    }
    SubcomposeAsyncImage(
        model = ImageRequest.Builder(LocalContext.current)
            .data(url)
            .crossfade(true)
            .build(),
        contentDescription = contentDescription,
        modifier = modifier.clip(shape),
        contentScale = ContentScale.Crop,
        loading = { CoverPlaceholder(Modifier.fillMaxSize()) },
        error = { CoverPlaceholder(Modifier.fillMaxSize()) },
    )
}

/** 曲目封面：§8.7 `Track.coverUrl`（file_ 工件链 / picUrl / CDN 缩略） */
@Composable
fun TrackCover(
    track: Track,
    sizePx: Int = 96,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
) {
    val base = LocalServerUrlStore.current?.currentHttpUrl()
    CoverImage(
        url = track.coverUrl(base, sizePx),
        modifier = modifier,
        corner = corner,
        contentDescription = track.name,
    )
}

/**
 * 歌单封面（coverImgUrl 字符串源）：http→https 升级 + CDN 缩略。
 * 与 `core/util/CoverUrls.kt` 的私有 `thumbUrl` 同口径——U1 文件域私有不可见，
 * 此处复刻 §8.7 四条改写规则（music.126.net / hdslb.com / ytimg.com / gtimg.cn）。
 */
fun remoteCoverThumb(url: String?, sizePx: Int): String? {
    if (url.isNullOrBlank()) return null
    val https = if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url
    val host = https.substringAfter("://", "").substringBefore('/').substringBefore(':')
    return when {
        host == "music.126.net" || host.endsWith(".music.126.net") ->
            https + (if ('?' in https) "&" else "?") + "param=${sizePx}y$sizePx"
        host == "hdslb.com" || host.endsWith(".hdslb.com") ->
            "$https@${sizePx}w_${sizePx}h_1c.jpg"
        host == "i.ytimg.com" || host.endsWith(".ytimg.com") ->
            https.replace(Regex("/[\\w-]*default[^/]*$"), "/mqdefault.jpg")
        host == "y.gtimg.cn" || host.endsWith(".gtimg.cn") ->
            https.replace(Regex("T002R\\d+x\\d+"), "T002R${sizePx}x$sizePx")
        else -> https
    }
}

@Composable
private fun CoverPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(20.dp),
        )
    }
}
