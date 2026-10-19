package io.github.aimkiray.meowsync.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.http.Url
import platform.CoreFoundation.CFAbsoluteTimeGetCurrent
import platform.Foundation.setValue

// CFAbsoluteTime 起点 2001-01-01 → Unix epoch 秒差
private const val CF_ABSOLUTE_EPOCH_OFFSET_SEC = 978307200.0

/** iOS 时钟供 [SessionCookies] / [MeowSyncClientConfig] 注入（epoch 毫秒） */
fun epochMillisNow(): Long =
    ((CFAbsoluteTimeGetCurrent() + CF_ABSOLUTE_EPOCH_OFFSET_SEC) * 1000.0).toLong()

/** iOS 会话 cookie 内胆——store 由 iOS 持久化 actual 提供（Keychain/NSUserDefaults，后续单元接入） */
fun iosSessionCookies(store: CookieStore): SessionCookies =
    SessionCookies(store, ::epochMillisNow)

/**
 * iOS Ktor client 工厂——Darwin 引擎 + common 传输插件（与 Android 同行为配置）。
 *
 * 引擎级总兜底：`timeoutIntervalForResource` = android OkHttp `callTimeout(660s)`
 * 的 Darwin 等价——NSURLSession dataTask 全程（执行+读 body）硬截止，兜住
 * 客户端级不设 requestTimeout 的缺口（Ktor `HttpTimeout` 只覆 socket/request
 * 档，排队无界见 MeowSyncTransport KDoc；本项管 task 级执行段）。取值 >
 * §6.4 矩阵最长合法档（import/refresh socket 600s）+ 60s 传输余量——短于
 * 600s 会半途误杀长任务。prefetch 专用 client 不挂本项（逐请求 15s
 * requestTimeout 已收口，见 `IosModules.prefetchHttpClientQualifier`）。
 */
fun iosMeowSyncHttpClient(config: MeowSyncClientConfig): HttpClient =
    meowSyncHttpClient(Darwin, config) {
        engine {
            configureSession {
                timeoutIntervalForResource = ENGINE_RESOURCE_TIMEOUT_SEC
                // 显式关闭 NSURLSession 自动 cookie（与下载传输
                // `IosUrlSessionDownloadTransport.applyDownloadPolicy` 同口径）。
                // Ktor `HttpCookies` 走自己的 `SessionCookiesStorage`、在请求
                // 头表显式写 Cookie（与 NSURLSession 自动 cookie 是两条路，
                // 后者已被 DarwinSession 的 `setHTTPCookieStorage(null)` 隐式
                // 关闭）；本行把「自动附加」也钉死——防未来会话配置变动后在
                // `configureRequest` **之后**由 NSURLSession 追加 Cookie，
                // 出站闸只看得见头表、剥不到自动附加的头。
                HTTPShouldSetCookies = false
            }
            // M1 出站凭据闸（NSURLSession wire 前最后一道）：Darwin 原生
            // 302 跟跳已被 Ktor 会话 delegate 关闭（KtorNSURLSessionDelegate
            // `willPerformHTTPRedirection` → completionHandler(nil)），重定向
            // 由 common `HttpRedirect` 插件重放——其 `takeFrom` 整体复制原
            // 请求头。真实泄漏面有二：
            // ① `x-download-token`：由 request pipeline 的 `onRequest` 注入，
            //   而 Ktor 明说 `onRequest` 只对**原始请求**执行、跟跳走 send
            //   pipeline——复制后 token 原样带到任何外域（img-proxy/stream
            //   302 跳 CDN 即泄）。
            // ② Cookie（ms_session）：`HttpCookies` 每跳重算 `sendCookiesWith`，
            //   但本仓 `SessionCookiesStorage.get` 只按 host 精确匹配（不看
            //   port/scheme），Ktor 的 Authorization 剥除又只看 authority
            //   （host:port）——故**同 host 异 port/异 scheme** 的跟跳仍会重
            //   新带上 Cookie；**异 host** 的 Cookie 会被 Ktor 自身 remove，
            //   不是本闸在此面的泄漏面。
            // 自建 NSURLSession 可经 `usePreconfiguredSession(session,
            // delegate)` 挂自定义 delegate，但会绕过 `configureSession`
            //（含 660s resource timeout）且需自行转发全部 delegate 回调，
            // 成本高于引擎出口闸，故闸落在引擎请求出口：URL 与本仓服务端
            // scheme+host+port 不同源即剥 SESSION_CREDENTIAL_HEADERS——
            // redirect 跟进、任何直发外域请求同受闸；同源请求（含跨域跳回
            // 服务端）原样放行。base 每请求重读——server 切换后生效口径
            // 随 `ServerUrlProvider` 走，不缓存。
            configureRequest {
                val base = config.baseUrl()
                    ?.let { runCatching { Url(it) }.getOrNull() }
                if (base == null || !sameOrigin(URL, base)) {
                    SESSION_CREDENTIAL_HEADERS.forEach {
                        setValue(null, forHTTPHeaderField = it)
                    }
                }
            }
        }
    }

/** Darwin 会话级资源超时（秒）——对齐 android `callTimeout(660, SECONDS)` 语义 */
private const val ENGINE_RESOURCE_TIMEOUT_SEC = 660.0
