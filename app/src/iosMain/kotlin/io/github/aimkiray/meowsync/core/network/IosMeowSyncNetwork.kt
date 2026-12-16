package io.github.aimkiray.meowsync.core.network

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientEngineConfig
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
fun iosMeowSyncHttpClient(
    config: MeowSyncClientConfig,
    configure: HttpClientConfig<DarwinClientEngineConfig>.() -> Unit = {},
): HttpClient =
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
            // The common gate runs on every logical hop. Keep a final check in Darwin as well.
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
        configure()
    }

/** Darwin 会话级资源超时（秒）——对齐 android `callTimeout(660, SECONDS)` 语义 */
private const val ENGINE_RESOURCE_TIMEOUT_SEC = 660.0
