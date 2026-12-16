package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import okhttp3.HttpUrl

private fun HttpUrl?.asProvider(): ServerUrlProvider? =
    this?.let { b ->
        object : ServerUrlProvider {
            override fun currentHttpUrlString(): String = b.toString()
        }
    }

/**
 * §8.7 封面 URL 归一（OkHttp [HttpUrl] 重载——单源委托 commonMain [CoverThumbs]）。
 */
fun Track.coverUrl(base: HttpUrl?, sizePx: Int = 192, proxied: Boolean = true): String? =
    coverUrl(this, base.asProvider(), sizePx, proxied)

/** §8.7 封面候选链（OkHttp [HttpUrl] 重载——单源委托 commonMain [CoverThumbs]）。 */
fun Track.coverUrls(base: HttpUrl?, sizePx: Int = 192, proxied: Boolean = true): List<String> =
    coverUrls(this, base.asProvider(), sizePx, proxied)

/** §8.7 远程封面 URL 归一（OkHttp [HttpUrl] 重载——单源委托 commonMain [CoverThumbs]）。 */
fun coverThumbUrl(url: String?, sizePx: Int, base: HttpUrl? = null): String? =
    coverThumbUrl(url, sizePx, base.asProvider())

/** §8.7 远程封面候选链（OkHttp [HttpUrl] 重载——单源委托 commonMain [CoverThumbs]）。 */
fun coverThumbUrlCandidates(url: String?, sizePx: Int, base: HttpUrl?): List<String> =
    coverThumbUrlCandidates(url, sizePx, base.asProvider())

/** §8.7 白名单图床代理包装（OkHttp [HttpUrl] 重载——单源委托 commonMain [CoverThumbs]）。 */
fun proxiedCoverUrl(url: String?, base: HttpUrl?): String? =
    proxiedCoverUrl(url, base.asProvider())
