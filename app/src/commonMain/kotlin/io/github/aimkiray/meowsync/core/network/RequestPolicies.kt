package io.github.aimkiray.meowsync.core.network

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

    /**
     * §6.4b 总时限矩阵（requestTimeout，与 [timeoutForPath] 的 socket 档并行）：
     * 挂在默认 30s socket 桶、**UI 直等**的列表/状态类路径给
     * [UI_REQUEST_TIMEOUT_MS] 硬顶——ktor `requestTimeoutMillis` 是协程级
     * killer（Send 阶段起跑，覆盖引擎排队+执行全程），专治 per-host=5
     * 调度槽排队的无界等待。
     * **写口同盖**（矩阵按路径判定、不分 method）：登录页表单写口
     * /auth/setup|login|logout 与下载镜像删除 DELETE /downloads/local/mirror/{id}
     * 同为 UI 直等；反例——import/refresh(600s)、sync/pull|push(60s)、
     * media 流路径、下载文件口与其他长任务档**不给**，长任务合法，
     * 总时限硬截止会误杀。null = 无总时限覆写（沿用引擎层 callTimeout 兜底）。
     */
    fun requestTimeoutForPath(encodedPath: String): Int? {
        val segments = encodedPath.split('/').filter { it.isNotEmpty() }
        val last = segments.lastOrNull()
        val prev = segments.getOrNull(segments.size - 2)
        val prev2 = segments.getOrNull(segments.size - 3)
        val prev3 = segments.getOrNull(segments.size - 4)
        return when {
            // /playlists 列表（GET 直等）；/playlists/{id} 详情——
            // prev==playlists 且末段非 import（600s 档长任务豁免；refresh
            // 是三段路径 prev 为 {id} 天然不命中）
            last == "playlists" -> UI_REQUEST_TIMEOUT_MS
            prev == "playlists" && last != "import" -> UI_REQUEST_TIMEOUT_MS
            // /auth/status /qq/status /ai/status
            last == "status" && prev in UI_STATUS_PARENTS -> UI_REQUEST_TIMEOUT_MS
            // /auth/me 读口 + /auth/setup|login|logout 登录页表单写口
            prev == "auth" && last in UI_AUTH_NAMES -> UI_REQUEST_TIMEOUT_MS
            // DELETE /downloads/local/mirror/{id}——{id} 末段任取，
            // 锚 mirror/local/downloads 三段（该路径仅 DELETE 一个动词）
            prev == "mirror" && prev2 == "local" && prev3 == "downloads" ->
                UI_REQUEST_TIMEOUT_MS
            last == "state" && prev == "match" -> UI_REQUEST_TIMEOUT_MS   // /match/state
            prev == "song-meta" -> UI_REQUEST_TIMEOUT_MS                  // /song-meta/{id}
            // /qq/lyric 复合 apiName——provider 段锚定（qq 属 API 域段，
            // 下方名单规则的反锚会把它滤掉，故单列；/lyric/external 末段
            // external 不命中，仍走 80s socket 档）
            last == "lyric" && prev == "qq" -> UI_REQUEST_TIMEOUT_MS
            // neteaseApi 根级 apiName 的 UI 直等读口：末段名单 + 父段反锚——
            // 父段落在已知 API 域段上的是撞名端点而非动态代理（防未来
            // `/downloads/search` 一类撞名端点误吃 20s）。base-path 前缀段
            // 任取不可枚举、白名单写不出，只能反向锚定已知域段；漏判方向
            // 安全（仅退回 socket 档、丢 20s 硬顶——如 base-path 段恰撞
            // 域名）。新增 API 域段须同步 API_DOMAIN_SEGMENTS。
            last in UI_NETEASE_NAMES && prev !in API_DOMAIN_SEGMENTS -> UI_REQUEST_TIMEOUT_MS
            else -> null
        }
    }

    /** `/auth|qq|ai` 三段共享末段 `status` 的父段白名单 */
    private val UI_STATUS_PARENTS = setOf("auth", "qq", "ai")

    /** `/auth` 下的 UI 直等口（me 读 + setup/login/logout 登录页写） */
    private val UI_AUTH_NAMES = setOf("me", "setup", "login", "logout")

    /**
     * 已知 API 域段清单（服务端路由一级段）——netease 根级 apiName 的父段
     * 反锚用：末段名单名的父段若是这些域段，即为撞名端点而非动态代理。
     * 新增 API 域段落地时须同步本表。
     */
    private val API_DOMAIN_SEGMENTS = setOf(
        "auth", "ai", "qq", "playlists", "match", "song-meta",
        "downloads", "sync", "lyric", "settings", "uploads", "lyric-align",
        "audio-proxy", "img-proxy", "ping", "bilibili", "youtube", "remote",
        "unlock",
    )

    /**
     * neteaseApi 动态代理的 UI 直等 apiName（§4.4 白名单子集）——
     * song_url/song_detail/playlist_detail 等已有 socket 档的不在此列。
     */
    private val UI_NETEASE_NAMES = setOf(
        "search", "cloudsearch", "search_suggest", "search_hot",
        "lyric", "lyric_new", "check_music",
        "album", "artists", "toplist", "personalized", "banner",
    )

    /** §6.4b UI 直等路径总时限档（requestTimeout 硬顶） */
    const val UI_REQUEST_TIMEOUT_MS = 20_000

    /**
     * §6.4 超时矩阵：按路径末段取覆写值 ms；null = 用客户端默认（30s）。
     *
     * 语义漂移登记（R-iOS-2 项3）：矩阵写口是 ktor `socketTimeoutMillis`——
     * - OkHttp 引擎（Android）：映射 read+writeTimeout，即「已建连后逐次
     *   I/O 空转」判据——持续传数的流永不触顶；connect 另有独立 10s 档；
     * - Darwin 引擎（iOS）：映射 `NSURLRequest.timeoutInterval`
     *  （ktor `setupSocketTimeout`）——NSURLSession 无分相超时，建连等待、
     *   收数据空转、上传 body 在途共用同一计时面（仅收新数据重置计时，
     *   上传在途不重置），实质偏「请求级计时」；`connectTimeoutMillis`
     *   在 Darwin 无落点（IosModules 语义漂移登记同项）。
     * 低档差集风险：35s/45s 贴身档（`/unlock/manual` 35s 贴服务端 30s 验流
     * 子预算、`lyric|unlock/candidates` 45s 扇出档）在 iOS 把建连排队与
     * 上传耗时计入同一预算——慢链路下比 Android 更易 -1001 触顶（Darwin
     * `handleNSError` → `SocketTimeoutException`，域外超时归因口径不变）。
     * 记档不改码：档位对齐服务端预算不动，iOS 余量收窄为已知差集；600s
     * 长任务档两平台同为充裕预算、差集无实害。
     */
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
            // /lyric/candidates：web getLyricCandidates timeout 45s——三源宽检
            // 扇出（每源 15s 伞时限并行）+ 排队余量；/lyric/manual 三路动词
            // 沿用默认 30s（web pick 30s、GET/DELETE 为廉价库读）
            last == "candidates" && prev == "lyric" -> 45_000
            last == "candidates" && prev == "unlock" -> 45_000   // web getUnlockCandidates timeout 45s——两源扇出最坏段 + 排队余量
            last == "manual" && prev == "unlock" -> 35_000       // web pick 35s——必须大过服务端 30s 验流子预算；GET/DELETE 为廉价库读同档无害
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
     * 对账服务端 PROTECTED_WRITE_PREFIXES（src/server/lib/protected-write.js——
     * 源头文件自 netease-api-server.js 迁出）：downloads/playlists/ai/settings/
     * song-meta/match/uploads/lyric-align/lyric/sync/unlock。
     * 本端写面涉及的全列——"match"=POST /match/retry、"ai"=POST /ai/lyric-translate、
     * "lyric"=POST/DELETE /lyric/manual（DOWNLOAD_TOKEN 旁路部署+无会话下裸写
     * 恒 401 的同型缺口，连带收口）、"unlock"=POST/DELETE /unlock/manual
     *（手选媒体源绑定写面，同型缺口同口径收口）；settings/uploads/lyric-align
     * 本端无写口端点暂不列，增端点时须同步补段。
     */
    val PROTECTED_SEGMENTS = setOf(
        "downloads", "playlists", "sync", "song-meta", "match", "ai", "lyric",
        "unlock",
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
