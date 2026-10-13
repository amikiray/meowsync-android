package app.meowsync.core.util

import app.meowsync.core.model.Track
import okhttp3.HttpUrl

/**
 * §8.7 封面 URL 归一（与 Web 端 songCoverUrl/coverSizeUrl 同口径）。
 *
 * @param base 当前服务端 base URL（file_ 曲封面必须拼服务端路径；无 base 时 file_ 返回 null）
 * @param sizePx 正方形缩略边长
 */
fun Track.coverUrl(base: HttpUrl?, sizePx: Int = 192): String? {
    if (file != null || FILE_TRACK_ID_RE.matches(id)) {
        if (file?.hasCover != true || base == null) return null
        return base.newBuilder()
            .addPathSegments("downloads/songs")
            .addPathSegment(id)
            .addPathSegment("file")
            .addQueryParameter("playlistId", "local_uploads")
            .addQueryParameter("kind", "cover")
            .apply { file?.coverV?.let { addQueryParameter("v", it.toString()) } }
            .build().toString()
    }
    val raw = picUrl ?: albumOrNull?.picUrl ?: return null
    return coverThumbUrl(raw, sizePx)
}

/**
 * §8.7 远程封面 URL 归一（歌单 coverImgUrl 等字符串源共用——ui 层原
 * `remoteCoverThumb`「待收口」复刻已删并切换本函数）：
 * null/blank → null；http→https；按 host 改写 CDN 缩略参数；
 * 不认识的 host 原样（已升 https）透传。
 * `file_` 曲封面（kind=cover 工件 URL）不走本函数——见 [coverUrl] file_ 分支。
 */
fun coverThumbUrl(url: String?, sizePx: Int): String? {
    if (url.isNullOrBlank()) return null
    return thumbUrl(url.toHttps(), sizePx)
}

/** http→https（混合内容规避）；`//host` 协议相对与大小写 scheme 一并归一 */
private fun String.toHttps(): String = when {
    startsWith("//") -> "https:$this"
    startsWith("http://", ignoreCase = true) -> "https://" + drop(7)
    startsWith("https://", ignoreCase = true) -> "https://" + drop(8)
    else -> this
}

private val NETEASE_PARAM_RE = Regex("([?&]param=)\\d+y\\d+", RegexOption.IGNORE_CASE)
private val HDSLB_SIZED_RE = Regex("@\\d+w_")

/** §8.7 CDN 缩略改写（幂等——web coverSizeUrl 同口径） */
private fun thumbUrl(url: String, sizePx: Int): String {
    val host = url.substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase()
    return when {
        host == "music.126.net" || host.endsWith(".music.126.net") ->
            // 上游偶发已带 param——query 重复键 first-wins 会压住新值，改写其值而非追加
            if (NETEASE_PARAM_RE.containsMatchIn(url))
                NETEASE_PARAM_RE.replace(url) { m -> "${m.groupValues[1]}${sizePx}y$sizePx" }
            else
                url + (if ('?' in url) "&" else "?") + "param=${sizePx}y$sizePx"
        host == "hdslb.com" || host.endsWith(".hdslb.com") ->
            // @WxH 挂在 path 尾（须在 ?query 前）；已带 @Nw_ 视为已缩放原样放行
            if (HDSLB_SIZED_RE.containsMatchIn(url)) url
            else url.indexOf('?').let { qi ->
                if (qi == -1) "$url@${sizePx}w_${sizePx}h_1c.jpg"
                else url.take(qi) + "@${sizePx}w_${sizePx}h_1c.jpg" + url.substring(qi)
            }
        host == "i.ytimg.com" || host.endsWith(".ytimg.com") ->
            // yt 缩略是固定档位名而非尺寸参数（default/mq/hq/sd/maxres）：
            // mq=320×180 对小尺寸省字节；hq=480×360 是所有 yt 视频保证存在
            // 的最大档（web usePlayer/song.js 同判据）——sddefault(640)/
            // maxresdefault 在非高清/老视频上 404 不可用，不升档
            url.replace(
                Regex("/[\\w-]*default[^/]*$"),
                if (sizePx <= 320) "/mqdefault.jpg" else "/hqdefault.jpg",
            )
        host == "y.gtimg.cn" || host.endsWith(".gtimg.cn") ->
            url.replace(Regex("T002R\\d+x\\d+"), "T002R${sizePx}x$sizePx")
        else -> url
    }
}
