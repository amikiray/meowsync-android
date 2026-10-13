package app.meowsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.meowsync.core.model.Track
import app.meowsync.ui.pixel.PixelColors
import app.meowsync.ui.pixel.PixelCornerShape
import app.meowsync.ui.pixel.PixelIcons
import app.meowsync.ui.pixel.pixelBorder
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade

/**
 * §8.7/§6.19 封面图（Coil3 KMP：Android 侧共享 OkHttpClient——Cookie/UA
 * 由 SingletonImageLoader 回带；iOS 走 coil-network-ktor3 + darwin 引擎）。
 * 像素换皮：
 * - `FilterQuality.None`——放大呈硬边马赛克（DESIGN §4 像素渲染）；
 * - 圆角 → 阶梯切角 `PixelCornerShape`：`corner` 仍作兼容参数，
 *   `steps <= 0` 时由其推导（大件封面 ≥8dp → steps=3，其余 steps=2，§4.1）；
 * - 1dp `pxBorder` 描边框盖在图边之上；
 * - 加载中/失败/无 URL 统一落 [CoverPlaceholder]（`pxSurfaceHi` 底 +
 *   `PixelIcons.Music` 40% `pxBorder`）。
 */
@Composable
fun CoverImage(
    url: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
    contentDescription: String? = null,
    steps: Int = 0,
) {
    val shape = PixelCornerShape(
        steps = if (steps > 0) steps else if (corner >= 8.dp) 3 else 2,
        step = 2.dp,
    )
    val borderColor = PixelColors.pxBorder
    // AsyncImage + 底层占位（SubcomposeAsyncImage 每行一个 subcomposition，
    // 千曲列表测量成本高）：占位恒垫底，加载成功盖其上、失败/加载中透出
    Box(modifier.clip(shape)) {
        CoverPlaceholder(Modifier.fillMaxSize())
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalPlatformContext.current)
                    .data(url)
                    .crossfade(true)
                    .build(),
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.None,
            )
        }
        // 描边层置顶——盖住图边毛刺，加载与否边框一致
        Spacer(Modifier.fillMaxSize().pixelBorder(1.dp, borderColor, shape))
    }
}

/** 曲目封面：§8.7 `Track.coverUrl`（file_ 工件链 / picUrl / CDN 缩略） */
@Composable
fun TrackCover(
    track: Track,
    sizePx: Int = 96,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
    contentDescription: String? = track.name,
    steps: Int = 0,
) {
    CoverImage(
        url = trackCoverUrl(track, sizePx),
        modifier = modifier,
        corner = corner,
        contentDescription = contentDescription,
        steps = steps,
    )
}

/**
 * 曲目封面 URL 解析钩子：统一口径为 common `coverUrl(track, base, sizePx)`
 *（core/util/CoverThumbs.kt）——`file_` 曲拼服务端 base 经
 * `platformCoverFileUrl`（双端 actual 就位：android=okhttp `HttpUrl`
 * builder 链、iOS=ktor `URLBuilder` 同构），远程 picUrl 分支 CDN 缩略
 * 同口径；Android actual 读 `LocalServerUrlStore` 供 base。
 */
@Composable
internal expect fun trackCoverUrl(track: Track, sizePx: Int): String?

/**
 * 歌单封面（coverImgUrl 字符串源）：http→https 升级 + CDN 缩略。
 * 【登记·待收口】与 `core/util/CoverUrls.kt` 的私有 `thumbUrl` 同口径复刻——
 * core 域暂无公开的歌单封面缩略 API；待 core 公开后删除本函数切换调用。
 * §8.7 四条改写规则：music.126.net / hdslb.com / ytimg.com / gtimg.cn。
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

/** §6.19 像素占位：`pxSurfaceHi` 底 + `PixelIcons.Music` 40% `pxBorder`。 */
@Composable
private fun CoverPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(PixelColors.pxSurfaceHi),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = PixelIcons.Music,
            contentDescription = null,
            tint = PixelColors.pxBorder.copy(alpha = 0.4f),
            modifier = Modifier.size(20.dp),
        )
    }
}
