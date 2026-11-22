@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.network

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorNetworkConnectionLost

/**
 * R-iOS-2 项1 钉测：Darwin 非协程取消（NSURLSession NSError -999）表面化为
 * `DarwinHttpRequestException`（`IOException` 子类、message≠"Canceled"、非
 * CE）——`isPlatformCancellation` 平台钩按 origin domain+code 判定，传输层
 * `isCancellation` 经它豁免 `onServerFailure` 记账。
 *
 * `DarwinHttpRequestException` 公开构造 + `NSError` 可合成——MockEngine 直接
 * 注入引擎侧异常（与 JVM `MeowSyncTransportTest` 同手法），免真 NSURLSession；
 * JVM 端够不到 darwin 类型，本面只能钉在 iosTest。
 */
class MeowSyncTransportIosTest {

    private var failures = 0
    private var contacts = 0

    private fun clientWith(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = meowSyncHttpClient(
        MockEngine,
        MeowSyncClientConfig(
            baseUrl = { "http://192.168.0.5:1234" },
            userAgent = "MeowSync-iOS/0.1.0-test",
            cookieStorage = AcceptAllCookiesStorage(),
            nowMs = { 0L },
            onServerContact = { _, _ -> contacts++ },
            onServerFailure = { failures++ },
        ),
    ) {
        engine { addHandler(handler) }
    }

    private fun nsError(code: Long, domain: String? = NSURLErrorDomain): NSError =
        NSError(domain = domain, code = code, userInfo = null)

    // ── isPlatformCancellation 判据面（NSURLErrorDomain+code 双锚）──

    @Test
    fun `isPlatformCancellation - NSURLErrorDomain -999 判取消`() {
        assertTrue(
            isPlatformCancellation(
                DarwinHttpRequestException(nsError(NSURLErrorCancelled)),
            ),
        )
    }

    @Test
    fun `isPlatformCancellation - 异domain同码-999与非-999码与普通IO均不判`() {
        // domain 锚：同码 -999 落在非 NSURLErrorDomain 上不算 NSURLSession 取消
        assertFalse(
            isPlatformCancellation(
                DarwinHttpRequestException(nsError(NSURLErrorCancelled, domain = "OtherDomain")),
            ),
        )
        // code 锚：NSURLErrorDomain 的非取消码（-1005 断连）是真实失联证据
        assertFalse(
            isPlatformCancellation(
                DarwinHttpRequestException(nsError(NSURLErrorNetworkConnectionLost)),
            ),
        )
        // 非 DarwinHttpRequestException 的 IOException —— 本钩无判据
        assertFalse(isPlatformCancellation(IOException("boom")))
    }

    // ── 端到端记账豁免（对照 JVM `引擎报 IOException Canceled 不计服务器失联`）──

    @Test
    fun `Darwin -999 引擎异常不计服务器失联`() = runTest {
        val api = KtorMeowSyncApi(
            clientWith {
                throw DarwinHttpRequestException(nsError(NSURLErrorCancelled))
            },
        )
        runCatching { api.authStatus() }
        assertEquals(0, failures)
    }

    @Test
    fun `Darwin 非取消 NSError 仍记账为服务器失联`() = runTest {
        val api = KtorMeowSyncApi(
            clientWith {
                throw DarwinHttpRequestException(nsError(NSURLErrorNetworkConnectionLost))
            },
        )
        runCatching { api.authStatus() }
        assertEquals(1, failures)
    }

    @Test
    fun `cause 链内嵌 Darwin -999 同样豁免`() = runTest {
        val api = KtorMeowSyncApi(
            clientWith {
                throw IOException(
                    "wrapper",
                    DarwinHttpRequestException(nsError(NSURLErrorCancelled)),
                )
            },
        )
        runCatching { api.authStatus() }
        assertEquals(0, failures)
    }
}
