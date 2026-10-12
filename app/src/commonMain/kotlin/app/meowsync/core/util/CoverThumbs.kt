package app.meowsync.core.util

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
