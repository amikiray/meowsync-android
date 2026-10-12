package app.meowsync.core.util

import app.meowsync.core.model.Track
import app.meowsync.core.network.ServerUrlProvider

/**
 * §8.7 封面 CDN 缩略改写的纯函数部分（自 CoverUrls.kt 拆出进 commonMain）。
 * `coverUrl` 本体的 `file_` 分支依赖 `okhttp3.HttpUrl` builder——签名被
 * CoverUrlsTest 钉在 HttpUrl 上，故滞留 androidMain 复用本文件 helper。
 */

/** http:// → https://（混合内容规避） */
internal fun String.toHttps(): String =
    if (startsWith("http://")) "https://" + removePrefix("http://") else this

/** §8.7 CDN 缩略改写 */
internal fun thumbUrl(url: String, sizePx: Int): String {
    val host = url.substringAfter("://", "").substringBefore('/').substringBefore(':')
    return when {
        host == "music.126.net" || host.endsWith(".music.126.net") ->
            url + (if ('?' in url) "&" else "?") + "param=${sizePx}y$sizePx"
        host == "hdslb.com" || host.endsWith(".hdslb.com") ->
            "$url@${sizePx}w_${sizePx}h_1c.jpg"
        host == "i.ytimg.com" || host.endsWith(".ytimg.com") ->
            url.replace(Regex("/[\\w-]*default[^/]*$"), "/mqdefault.jpg")
        host == "y.gtimg.cn" || host.endsWith(".gtimg.cn") ->
            url.replace(Regex("T002R\\d+x\\d+"), "T002R${sizePx}x$sizePx")
        else -> url
    }
}

/**
 * §8.7 封面 URL 归一（与 Web 端 songCoverUrl/coverSizeUrl 同口径）的 commonMain 形态：
 * [base] 由 okhttp `HttpUrl` 换为 [ServerUrlProvider] 窄读口——Android 侧
 * `ServerUrlStore` 默认 `currentHttpUrl()?.toString()` 透传，取数同源；
 * `file_` 曲封面拼服务端路径仍走 `platformCoverFileUrl`（android actual 内
 * 同一 `HttpUrl.newBuilder` 链，输出逐字不变）。
 *
 * 顶层函数（非 Track 扩展）——androidMain 另存 `Track.coverUrl(HttpUrl?, Int)`
 * 扩展（MediaItemMapper/CoverUrlsTest 面），同名不同参数列表会致 `coverUrl(null)`
 * 调用点歧义，故以本签名规避（VM 内部调用 `coverUrl(track, store, sizePx)`）。
 *
 * @param base 当前服务端 base URL 读口（file_ 曲封面必须拼服务端路径；无 base 时 file_ 返回 null）
 * @param sizePx 正方形缩略边长
 */
fun coverUrl(track: Track, base: ServerUrlProvider?, sizePx: Int = 192): String? {
    if (track.file != null || FILE_TRACK_ID_RE.matches(track.id)) {
        if (track.file?.hasCover != true) return null
        val baseUrl = base?.currentHttpUrlString() ?: return null
        return platformCoverFileUrl(baseUrl, track.id, track.file?.coverV)
    }
    val raw = track.picUrl ?: track.albumOrNull?.picUrl ?: return null
    return thumbUrl(raw.toHttps(), sizePx)
}

/**
 * `file_` 曲封面 URL：`<base>/downloads/songs/<id>/file?playlistId=local_uploads&kind=cover[&v=]`。
 * - androidMain：`base.toHttpUrlOrNull()?.newBuilder()...build().toString()`——
 *   与原 `Track.coverUrl(HttpUrl?)` 同一构建链，序列化/编码输出逐字不变；
 * - iosMain：ktor `URLBuilder` 同构拼接（path 段追加 + 同序 query）。
 */
internal expect fun platformCoverFileUrl(
    base: String,
    trackId: String,
    coverV: Long?,
): String?
