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
    return thumbUrl(raw.toHttps(), sizePx)
}
