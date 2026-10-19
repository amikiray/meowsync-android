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
            }
            // M1 出站凭据闸（NSURLSession wire 前最后一道）：Darwin 原生
            // 302 跟跳已被 Ktor 会话 delegate 关闭（KtorNSURLSessionDelegate
            // `willPerformHTTPRedirection` → completionHandler(nil)），重定向
            // 由 common `HttpRedirect` 插件重放——其 `takeFrom` 整体复制原
            // 请求头，仅 Authorization 在跨 authority 时被剥；Cookie
            //（ms_session）与 x-download-token 会原样带入外域（img-proxy/
            // stream 302 跳 CDN 场景即泄）。Ktor 自建的 NSURLSession delegate
            // 注入点不开放、无法挂逐跳闸，故闸落在引擎请求出口：URL 与本仓
            // 服务端 scheme+host+port 不同源即剥 SESSION_CREDENTIAL_HEADERS——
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
