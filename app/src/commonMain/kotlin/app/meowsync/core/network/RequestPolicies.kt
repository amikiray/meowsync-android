package app.meowsync.core.network

/**
 * 拦截器路径判定纯函数集（自 Interceptors.kt companion 上提进 commonMain）——
 * 与具体 HTTP 传输（OkHttp/Ktor）无关的路径→策略映射，Android 侧拦截器
 * companion 原样委托到此处，测试可见的限定名不变。
 */
object RequestPolicies {

    /**
     * 媒体/文件流路径豁免（`_t` 反缓存注入跳过——audio-proxy vault、
     * img-proxy 封面代取、downloads/songs 文件流、bilibili/youtube/qq 的
     * stream 端点）。encodedPath 含 base-path 前缀，故按路径片段包含判定。
     */
    fun isMediaPath(encodedPath: String): Boolean =
        encodedPath.contains("/audio-proxy/") ||
            encodedPath.endsWith("/img-proxy") ||
            encodedPath.contains("/img-proxy/") ||
            encodedPath.contains("/downloads/songs/") ||
            encodedPath.endsWith("/stream")

    /** §6.4 超时矩阵：按路径末段取覆写值 ms；null = 用客户端默认（30s） */
    fun timeoutForPath(encodedPath: String): Int? {
        val segments = encodedPath.split('/').filter { it.isNotEmpty() }
        val last = segments.lastOrNull()
        val prev = segments.getOrNull(segments.size - 2)
        val prev2 = segments.getOrNull(segments.size - 3)
        return when {
            last == "playlist_detail" || last == "playlist_track_all" -> 120_000
            last == "song_detail" -> 60_000
            last == "song_url" || last == "song_url_v1" -> 90_000
            last == "external" && prev == "lyric" -> 80_000
            last == "retry" && prev == "match" -> 60_000    // web retryMatch timeout 60s（服务端预算 ~55s）
            last == "lyric-translate" && prev == "ai" -> 240_000   // 服务端翻译 deadline ~150s
            last == "import" && prev == "playlists" -> 600_000
            last == "refresh" && prev2 == "playlists" -> 600_000   // /playlists/{id}/refresh
            last == "ping" -> 10_000
            (last == "pull" || last == "push") && prev == "sync" -> 60_000
            else -> null
        }
    }

    /**
     * §4.9 写保护段：非 GET/HEAD 且路径含这些段时需 `x-download-token`。
     * 对账服务端 protectedWrite 前缀集（netease-api-server.js）：downloads/
     * playlists/ai/settings/song-meta/match/uploads/lyric-align/sync。
     * 本端写面涉及的全列——"match"=POST /match/retry、"ai"=POST /ai/lyric-translate
     * （DOWNLOAD_TOKEN+无会话部署下裸写恒 401 的同型缺口，连带收口）；
     * settings/uploads/lyric-align 本端无写口端点暂不列，增端点时须同步补段。
     */
    val PROTECTED_SEGMENTS = setOf(
        "downloads", "playlists", "sync", "song-meta", "match", "ai",
    )

    /** §4.9 `prefer=best` 档位：GET 也要求 token 的 stream 端点属主 */
    val STREAM_TOKEN_OWNERS = setOf("qq", "bilibili")

    /**
     * §4.9 `x-download-token` 注入判定：
     * - GET：路径末段为 `qq/stream`、`bilibili/stream`（prefer=best 档要求 GET 也带 token）
     * - HEAD：恒否
     * - 其他方法：路径含 PROTECTED_SEGMENTS 段
     */
    fun needsToken(method: String, segments: List<String>): Boolean = when (method) {
        "GET" -> segments.size >= 2 &&
            segments.last() == "stream" &&
            segments[segments.size - 2] in STREAM_TOKEN_OWNERS
        "HEAD" -> false
        else -> segments.any { it in PROTECTED_SEGMENTS }
    }
}
