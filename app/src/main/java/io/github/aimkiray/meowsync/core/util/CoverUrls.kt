package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.Track
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * §8.7 封面 URL 归一（与 Web 端 songCoverUrl/coverSizeUrl 同口径）。
 *
 * @param base 当前服务端 base URL（file_ 曲封面必须拼服务端路径；无 base 时 file_ 返回 null）
 * @param sizePx 正方形缩略边长
 * @param proxied 白名单图床封面是否包服务端 /img-proxy 代取（默认 true——
 *   客户端直连 ytimg 等环境会裂图；false=直连，留给无会话凭据的取图通道）
 */
fun Track.coverUrl(base: HttpUrl?, sizePx: Int = 192, proxied: Boolean = true): String? {
    if (file != null || FILE_TRACK_ID_RE.matches(id)) {
        // 本服务工件本来直通——proxiedCoverUrl 的 base 前缀判也天然放行，不包代理
        return fileCoverArtifactUrl(base)
    }
    val raw = picUrl ?: albumOrNull?.picUrl ?: return null
    return coverThumbUrl(raw, sizePx, if (proxied) base else null)
}

/**
 * §8.7 封面候选链（ytimg 大位请求给 maxres→sd→hq 降档链，maxres/sd 在非
 * 高清源上 404 时顺次兜底；file_ 工件与其余 host 单元素）。
 */
fun Track.coverUrls(base: HttpUrl?, sizePx: Int = 192, proxied: Boolean = true): List<String> {
    if (file != null || FILE_TRACK_ID_RE.matches(id)) {
        return listOfNotNull(fileCoverArtifactUrl(base))
    }
    val raw = picUrl ?: albumOrNull?.picUrl ?: return emptyList()
    return coverThumbUrlCandidates(raw, sizePx, if (proxied) base else null)
}

/**
 * file_ 曲封面工件 URL（kind=cover，coverV 版本戳随换封面刷新缓存键）——
 * 委托 common `platformCoverFileUrl`（同一 `HttpUrl.newBuilder` 构建链，
 * 输出逐字等价），android/iOS 两端去重收口。
 */
private fun Track.fileCoverArtifactUrl(base: HttpUrl?): String? {
    if (file?.hasCover != true || base == null) return null
    return platformCoverFileUrl(base.toString(), id, file?.coverV)
}

/**
 * §8.7 远程封面 URL 归一（歌单 coverImgUrl 等字符串源共用——ui 层原
 * `remoteCoverThumb`「待收口」复刻已删并切换本函数）：
 * null/blank → null；http→https；按 host 改写 CDN 缩略参数；base 非空时
 * 再经 [proxiedCoverUrl] 包装白名单图床（先改写后包装是契约——内嵌进
 * /img-proxy?url= 的必须是缩放形 URL，web coverSizeUrl 同口径）。
 * base=null 时纯 CDN 改写直连（旧行为）。不认识的 host 由 proxiedCoverUrl
 * 分流：有 base 归 null（fail-closed），无 base 原样（已升 https）透传。
 * `file_` 曲封面（kind=cover 工件 URL）不走本函数——见 [coverUrl] file_ 分支。
 */
fun coverThumbUrl(url: String?, sizePx: Int, base: HttpUrl? = null): String? {
    if (url.isNullOrBlank()) return null
    val s = url.trim()
    // 防腐化闸前置：已代理形原样返回——hdslb @WxH 会拼到代理 path 上、126
    // param 改写会啃 url= 内嵌明文域名片段，双包装同理拦截（web coverSizeUrl
    // 同款前置闸）
    if (base != null && isProxiedImg(s, base)) return s
    val sized = thumbUrl(s.toHttps(), sizePx)
    return proxiedCoverUrl(sized, base)
}

/**
 * §8.7 [coverThumbUrl] 的候选链版（yt 缩略是固定档位名而非尺寸参数）：
 * ytimg 且 sizePx>320 → [maxresdefault, sddefault, hqdefault] 降档链；
 * ≤320 → [mqdefault] 单档；其余 host 单元素。fail-closed 项剔除（null 过滤）。
 */
fun coverThumbUrlCandidates(url: String?, sizePx: Int, base: HttpUrl?): List<String> {
    if (url.isNullOrBlank()) return emptyList()
    val s = url.trim()
    if (base != null && isProxiedImg(s, base)) return listOf(s)
    val sized = s.toHttps()
    val host = sized.substringAfter("://", "").substringBefore('/')
        .substringBefore(':').lowercase()
    if ((host == "i.ytimg.com" || host.endsWith(".ytimg.com")) && sizePx > 320) {
        // 档位名套 thumbUrl 同款尾段正则只替路径尾段
        return listOf("maxresdefault", "sddefault", "hqdefault")
            .map { tier -> sized.replace(YT_DEFAULT_SEGMENT_RE, "/$tier.jpg") }
            .distinct()
            .mapNotNull { proxiedCoverUrl(it, base) }
    }
    return listOfNotNull(coverThumbUrl(s, sizePx, base))
}

private val YT_DEFAULT_SEGMENT_RE = Regex("/[\\w-]*default[^/]*$")

// 图片代理可回源域白名单——与 src/shared/img-proxy-hosts.js 同一张表逐字
// 对齐：双端漂移会出现「客户端没包 → 直连裂图」或「客户端包了 → 服务端
// 403」的静默错位，改名单必须双端同改（web 头注同款警示）。
private val IMG_PROXY_HOSTS = listOf(
    "ytimg.com", "ggpht.com",
    "hdslb.com",
    "music.126.net",
    "gtimg.cn", "qpic.cn",
    // QQ 歌单封面实测宿主（imgurl/diss_cover/logo 落点）——收窄两个专用
    // 子域而非全 y.qq.com（u./c./shc 是 musicu/fcg JSON 端点域）
    "music-file.y.qq.com", "qpic.y.qq.com",
    "kuwo.cn",
)

// 判定口径 `h == d || h.endsWith('.'+d)`（小写化后比）：挡 xytimg.com 蹭名
// 与 ytimg.com.evil.com 尾挂——与 web isImgProxyHost 同款
private fun isImgProxyHost(host: String): Boolean {
    val h = host.lowercase()
    return IMG_PROXY_HOSTS.any { d -> h == d || h.endsWith(".$d") }
}

/**
 * 已是 /img-proxy 代理形判定：path 尾 /img-proxy 且 url 参数非空之外，宿主
 * 必须可信——只认裸相对形（按 base 解析未顶掉 host；`//` 协议相对自带宿
 * 主不算）与本服务前缀绝对形。其余同形（evil.example/img-proxy?url=x、
 * 带端口/凭据形）不做裸 includes 子串判直通，交回主判定按非白名单归 null。
 */
private fun isProxiedImg(s: String, base: HttpUrl): Boolean {
    val absolute = s.toHttpUrlOrNull()
    val p = absolute ?: base.resolve(s) ?: return false
    if (!p.encodedPath.endsWith("/img-proxy")) return false
    if (p.queryParameter("url").isNullOrEmpty()) return false
    if (absolute == null && !s.startsWith("//") && p.host == base.host) return true
    return s.startsWith(base.toString())
}

/**
 * §8.7 白名单图床封面改走服务端 /img-proxy 代取（客户端直连 ytimg 等环境
 * 会裂图，与 /audio-proxy 同口径；逐条对齐 web song.js:proxiedCoverUrl）。
 * fail-closed：「不对外部源站发被动请求」web 不变式的 Android 镜像——
 * http(s) 非标端口 / userinfo 凭据 / 非白名单域一律归 null，宁可渲染端
 * 落占位图也不放设备直连源站（凭据本就不进我方 query/日志面）。透传面
 * 只剩必同源或不外联的形态：非 http(s)（data:/blob:）、本服务工件
 * （file_ 封面）、同源相对链、裸相对串。
 * base==null（服务未配置）时无代理可发——原样透传维持现状直连。
 * 幂等：已代理形原样返回（[isProxiedImg] 宿主闸）。
 */
fun proxiedCoverUrl(url: String?, base: HttpUrl?): String? {
    // 首尾空白先剥——' //host' 类升格判会被空格前缀绕过（web 同款）
    val s = url?.trim().orEmpty()
    if (s.isEmpty()) return null
    if (base == null) return s
    val baseStr = base.toString() // HttpUrl 串尾恒带 '/'，等价 web `${base}/` 前缀
    // 幂等：已代理形逐字节原样——宿主闸后只认裸相对形与本服务前缀绝对形
    if (isProxiedImg(s, base)) return s
    if (s.startsWith(baseStr)) return s                        // 本服务工件（file_ 封面等）
    // 同源相对 URL 直通；'/\h' 不放此支——反斜杠会被升格 //h 外联，落畸形口径
    if (s.startsWith("/") && !s.startsWith("//") && !s.startsWith("/\\")) return s
    // 协议相对按 https 升格解析；余下非 http(s) scheme（data:/blob:）与裸
    // 相对串直通——含 '\' 的引用会被 WHATWG 升格 //host 外联，归 null
    val parsed = (if (s.startsWith("//")) "https:$s" else s).toHttpUrlOrNull()
        ?: return if ('\\' in s) null else s
    // 非标端口全拒（显式写端口且非 scheme 默认端）——web `port !== ''` 同款
    // fail-closed 口径
    if (parsed.port != HttpUrl.defaultPort(parsed.scheme)) return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    if (!isImgProxyHost(parsed.host)) return null   // 白名单外=不外联（零被动请求不变式）
    return base.newBuilder()
        .addPathSegments("img-proxy")
        .addQueryParameter("url", parsed.toString())   // 自动编码内嵌 ?/&/@
        .build().toString()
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
            // T002R{w}x{h} 尺寸值不可任意直写——上游只认 QQ_COVER_SIZE_BUCKETS
            // 离散桶，其余值 404，故 sizePx 先吸附成桶值再落令牌（桶表/吸附
            // 函数为 commonMain `CoverThumbs.kt` 的 internal 单源，同包直取）
            qqCoverBucket(sizePx).let { b ->
                url.replace(Regex("T002R\\d+x\\d+"), "T002R${b}x$b")
            }
        else -> url
    }
}

/**
 * Android actual：base 串重解析 `HttpUrl` 后走原 `newBuilder` 链——
 * 输出与上方扩展逐字等价（base 由 `currentHttpUrl()?.toString()` 提供，重解析必成）。
 */
internal actual fun platformCoverFileUrl(base: String, trackId: String, coverV: Long?): String? =
    base.toHttpUrlOrNull()?.newBuilder()
        ?.addPathSegments("downloads/songs")
        ?.addPathSegment(trackId)
        ?.addPathSegment("file")
        ?.addQueryParameter("playlistId", "local_uploads")
        ?.addQueryParameter("kind", "cover")
        ?.apply { coverV?.let { addQueryParameter("v", it.toString()) } }
        ?.build()?.toString()
