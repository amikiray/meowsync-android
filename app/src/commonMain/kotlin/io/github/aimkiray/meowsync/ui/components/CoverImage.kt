package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.core.download.DownloadedCoverIndex
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors
import io.github.aimkiray.meowsync.ui.ipod.isIpodChrome
import io.github.aimkiray.meowsync.ui.pixel.PixelColors
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons
import io.github.aimkiray.meowsync.ui.pixel.outlineBorder
import io.github.aimkiray.meowsync.ui.pixel.rememberDecorPainter
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade

/**
 * 封面取图用的服务端 base URL 载体（§8.7：`file_` 曲封面必须拼服务端路径，
 * 白名单图床包 /img-proxy 亦须 base）。android `LocalServerUrlStore` 的
 * common 同位缝——`ServerUrlStore`/`HttpUrl` 是 JVM-only 型不进 common，
 * 故 local 收窄为 `ServerUrlProvider` 读口（`ServerUrlStore` IS-A 透传）。
 * MainActivity 注入 NetworkModule 的 ServerUrlStore 单例、
 * MainViewController 注入 DI 图同一 ServerUrlProvider 单例。
 */
val LocalServerUrlProvider = compositionLocalOf<ServerUrlProvider?> { null }

/**
 * 已下载曲本地 `.cover` 工件索引载体（S8）：`file://` URI 供 [trackCoverUrls]
 * 候选链居首——本地工件被外删/缺席时顺链回退远端，线上行为不变。
 * MainActivity/MainViewController 注入 DI 图同一 `DownloadedCoverIndex` 单例；
 * 未注入（预览/测试壳）时为 null，链退化为纯远端——与本地工件缺席同口径。
 */
val LocalDownloadedCovers = compositionLocalOf<DownloadedCoverIndex?> { null }

/**
 * §8.7/§6.19 封面图（Coil3 KMP：Android 侧共享 OkHttpClient——Cookie/UA
 * 由 SingletonImageLoader 回带；iOS 走 coil-network-ktor3 + darwin 引擎）。
 * 像素换皮：
 * - `FilterQuality.None`——放大呈硬边马赛克（DESIGN §4 像素渲染）；
 * - 圆角 → 阶梯切角 `PixelCornerShape`：`corner` 仍作兼容参数，
 *   `steps < 0` 时由其推导（大件封面 ≥8dp → steps=3，其余 steps=2，§4.1）；
 *   `steps = 0` = 显式无切角矩形（PixelCornerShape steps=0 退化，
 *   themepack-visual-v4 §0#13 胶囊内封面用——圆胶囊下去阶梯感）；
 *   v8 §3.1：`shape` 非 null = 显式形状覆盖（clip + 描边同用），
 *   `steps`/`corner` 推导旁路；`null`（默认）= 现行 `PixelCornerShape` 路径；
 * - 1dp `pxBorder` 描边框盖在图边之上；
 * - 加载中/失败/无 URL 统一落 [CoverPlaceholder]（`pxSurfaceHi` 底 +
 *   `PixelIcons.Music` 40% `pxBorder`）。
 *
 * @param placeholderPath themepack-visual-v3 §0#12：主题包占位图本地路径——
 * 非空且解码 Success 时占位层整格改铺装饰图（不再画 `Music` 图标——透明
 * PNG 边缘透出底层图标即原缺陷）；加载中/失败回落原图标。pxSurfaceHi 底与
 * 描边不动。仅 MiniPlayer 传 `mini_cover`，列表/播放器封面位不传。
 */
@Composable
fun CoverImage(
    url: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
    contentDescription: String? = null,
    steps: Int = -1,
    placeholderPath: String? = null,
    shape: Shape? = null,
    showBorder: Boolean = true,
) {
    CoverImage(
        urls = listOfNotNull(url),
        modifier = modifier,
        corner = corner,
        contentDescription = contentDescription,
        steps = steps,
        placeholderPath = placeholderPath,
        shape = shape,
        showBorder = showBorder,
    )
}

/**
 * 候选链版 [CoverImage]（§8.7 `coverThumbUrlCandidates`/`Track.coverUrls`）：
 * ytimg 大图是固定档位名而非尺寸参数——maxres/sd 在非高清源上 404，`onError`
 * 顺链降档重试，末档失败保持 Error 透出占位；单元素链与单 URL 版行为等价。
 */
@Composable
fun CoverImage(
    urls: List<String>?,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
    contentDescription: String? = null,
    steps: Int = -1,
    placeholderPath: String? = null,
    shape: Shape? = null,
    showBorder: Boolean = true,
) {
    // steps >= 0 直通（0 = 显式矩形无切角）；< 0（默认 -1）按 corner 自动推导。
    // v8 §3.1：外部 shape 覆盖（胶囊 MiniPlayer 传 CircleShape 正圆）优先于
    // 像素推导——非 null 时 steps/corner 整组旁路，clip 与描边同用此 shape
    val ipod = isIpodChrome()
    val resolvedShape: Shape = coverImageShape(ipod, shape, steps, corner)
    val borderColor = if (ipod) LocalIpodColors.current.divider else PixelColors.pxBorder
    // Filter blank entries up-front so a blank head entry never stalls fallback to later candidates.
    val validUrls = remember(urls) { urls?.filter { it.isNotBlank() }.orEmpty() }
    // 候选链游标——remember 键按等值判，换链归零从头取档，同值新实例不重置
    var urlIndex by remember(validUrls) { mutableIntStateOf(0) }
    val url = validUrls.getOrNull(urlIndex)
    val platformContext = LocalPlatformContext.current
    val request = remember(platformContext, url) {
        url?.let {
            ImageRequest.Builder(platformContext)
                .data(it)
                .crossfade(true)
                .build()
        }
    }
    // AsyncImage + 底层占位（SubcomposeAsyncImage 每行一个 subcomposition，
    // 千曲列表测量成本高）：占位恒垫底，加载成功盖其上、失败/加载中透出
    Box(modifier.clip(resolvedShape)) {
        CoverPlaceholder(Modifier.fillMaxSize(), path = placeholderPath)
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                // 错误换档：ytimg 固定档位缺档 404 → 顺链降档；仅消费当前 URL 对应的失败回调
                onError = { err ->
                    if (err.result.request.data == url && urlIndex < validUrls.lastIndex) {
                        urlIndex++
                    }
                },
                contentScale = ContentScale.Crop,
                filterQuality = coverImageFilterQuality(ipod),
            )
        }
        // 描边层置顶——盖住图边毛刺，加载与否边框一致。
        // v8 §3.2：outlineBorder 分派——像素 Shape 走 pixelBorder，非像素
        // （CircleShape）走 foundation border 沿真实圆轮廓描
        // Ken Burns split preview omits the stroke so the square can sit under the menu.
        if (showBorder) {
            Spacer(Modifier.fillMaxSize().outlineBorder(1.dp, borderColor, resolvedShape))
        }
    }
}

/** 曲目封面：§8.7 `trackCoverUrls` 候选链（S8 本地 `file://` 工件居首，远端链兜底） */
@Composable
fun TrackCover(
    track: Track,
    sizePx: Int = 96,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
    contentDescription: String? = track.name,
    steps: Int = -1,
    placeholderPath: String? = null,
    shape: Shape? = null,
) {
    CoverImage(
        urls = trackCoverUrls(track, sizePx),
        modifier = modifier,
        corner = corner,
        contentDescription = contentDescription,
        steps = steps,
        placeholderPath = placeholderPath,
        shape = shape,
    )
}

/**
 * 曲目封面候选链解析钩子（S8 本地工件优先 + §8.7 远端链兜底）：
 * 链首 = [LocalDownloadedCovers] 命中的 `file://` URI（已下载 `.cover` 工件，
 * 离线/免代取直读）；其后为 common `coverUrls(track, base, sizePx)`
 *（core/util/CoverThumbs.kt）——`file_` 曲拼服务端 base 经
 * `platformCoverFileUrl`（双端 actual 就位：android=okhttp `HttpUrl`
 * builder 链、iOS=ktor `URLBuilder` 同构），远程 picUrl 分支 CDN 缩略 +
 * 白名单图床 /img-proxy 包装同口径；actual 读 [LocalServerUrlProvider]
 * 供 base（android 兜底 `LocalServerUrlStore`）。
 * 本地链首须保远端兜底——工件被外删/索引未暖时 `CoverImage` onError
 * 顺链降档，仍不白图。
 */
@Composable
internal expect fun trackCoverUrls(track: Track, sizePx: Int): List<String>

/**
 * 显示边长（Dp）→ 封面请求边长（px）的归一策略（§8.7，ui 层持有显示
 * px→请求策略）：
 * - 下限 320——最小有意义封面源边长（ytimg mqdefault 档即 320 宽，再低无收益）；
 * - 上限 1600——最大合理显示需求封顶；netease `param` 本就是缩略语义、不放大
 *   超源图，继续增大只徒增 URL 维度（Coil 按 URL 分键缓存）。
 */
@Composable
internal fun coverRequestPx(size: Dp): Int =
    with(LocalDensity.current) { size.roundToPx() }.coerceIn(320, 1600)

/**
 * iPod LCD covers are rectangles unless the caller passed an explicit [shape]
 * (capsule MiniPlayer CircleShape). Pixel keeps stepped [PixelCornerShape].
 */
internal fun coverImageShape(
    ipodChrome: Boolean,
    shape: Shape?,
    steps: Int,
    corner: Dp,
): Shape {
    if (shape != null) return shape
    if (ipodChrome) return RectangleShape
    return PixelCornerShape(
        steps = if (steps >= 0) steps else if (corner >= 8.dp) 3 else 2,
        step = 2.dp,
    )
}

/** Pixel stays mosaic [FilterQuality.None]; LCD uses a non-None filter. */
internal fun coverImageFilterQuality(ipodChrome: Boolean): FilterQuality =
    if (ipodChrome) FilterQuality.Low else FilterQuality.None

/**
 * §6.19 像素占位：`pxSurfaceHi` 底 + `PixelIcons.Music` 40% `pxBorder`。
 * themepack-visual-v3 §0#12（修 v2 无门控缺陷——图标透叠在装饰图透明
 * 边缘下）：[path] 非空（主题包 `mini_cover`）时装饰 painter 走
 * `rememberDecorPainter` coil 链，`state is Success` → `Image(Crop)` 整格
 * **替** Music 图标；Loading/Error/无 path → 原状图标兜底，无中间态。
 * pxSurfaceHi 底与外层 1dp 描边仍是像素壳件。
 */
@Composable
internal fun CoverPlaceholder(modifier: Modifier = Modifier, path: String? = null) {
    val ipod = io.github.aimkiray.meowsync.ui.ipod.isIpodChrome()
    val bg = if (ipod) {
        io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors.current.surface
    } else {
        PixelColors.pxSurfaceHi
    }
    Box(
        modifier = modifier.background(bg),
        contentAlignment = Alignment.Center,
    ) {
        val decorPainter = path?.let { rememberDecorPainter(it) }
        if (decorPainter != null &&
            decorPainter.state.collectAsState().value is AsyncImagePainter.State.Success
        ) {
            Image(
                painter = decorPainter,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(
                imageVector = io.github.aimkiray.meowsync.ui.ipod.chromeIcon(PixelIcons.Music),
                contentDescription = null,
                tint = if (ipod) {
                    io.github.aimkiray.meowsync.ui.ipod.LocalIpodColors.current.textSecondary
                } else {
                    PixelColors.pxBorder.copy(alpha = 0.4f)
                },
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
