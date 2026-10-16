@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorUserAuthenticationRequired

/**
 * `classifyIosPlaybackError` 的 I4 判据钉测——iOS 无 `x-ms-auth` 响应头面
 * （AVPlayerItemErrorLog 事件不携带 headers，DI 恒 null），媒体链 401 的
 * SESSION_EXPIRED 收口改由「httpStatus==401 且失败终链 host:port ==
 * serverUrl host:port」兜底：
 * - NSError 链 `-1013`（NSURLErrorUserAuthenticationRequired）→ httpStatus
 *   401（`httpStatusFromUrlErrorCode` 映射，s2 探针实测值）；
 * - 终链落本服务端 → SESSION_EXPIRED；终链为外部 provider / 无终链 /
 *   serverUrl 未配置 → 不误伤（落 LOG_ONLY）。
 */
class IosPlaybackErrorMapperTest {

    /** -1013 → 401 的 NSURLError（s2-probe-ios.log 裸链拒鉴实测值） */
    private fun authRejectedError(): NSError = NSError(
        domain = NSURLErrorDomain,
        code = NSURLErrorUserAuthenticationRequired,
        userInfo = null,
    )

    @Test
    fun `classify - 媒体 401 且终链落 serverUrl host 判 SESSION_EXPIRED`() {
        val c = classifyIosPlaybackError(
            error = authRejectedError(),
            errorLog = null,
            resolveError = null,
            responseHeaders = null,
            unplayableReason = null,
            failedUri = "http://srv.local:8080/audio-proxy/t/tok123",
            serverBase = "http://srv.local:8080/",
        )
        assertEquals(PlaybackErrorAction.SESSION_EXPIRED, c.action)
        assertEquals("HTTP_401", c.reason)
    }

    @Test
    fun `classify - 媒体 401 但终链为外部 host 不误伤（LOG_ONLY）`() {
        val c = classifyIosPlaybackError(
            error = authRejectedError(),
            errorLog = null,
            resolveError = null,
            responseHeaders = null,
            unplayableReason = null,
            failedUri = "https://cdn.external.example/x.mp3",
            serverBase = "http://srv.local:8080/",
        )
        assertEquals(PlaybackErrorAction.LOG_ONLY, c.action)
    }

    @Test
    fun `classify - 媒体 401 同 host 异 port 不误伤（LOG_ONLY）`() {
        val c = classifyIosPlaybackError(
            error = authRejectedError(),
            errorLog = null,
            resolveError = null,
            responseHeaders = null,
            unplayableReason = null,
            failedUri = "http://srv.local:9999/audio-proxy/t/tok123",
            serverBase = "http://srv.local:8080/",
        )
        assertEquals(PlaybackErrorAction.LOG_ONLY, c.action)
    }

    @Test
    fun `classify - 媒体 401 无终链证物回落 LOG_ONLY（headers 面恒空）`() {
        val c = classifyIosPlaybackError(
            error = authRejectedError(),
            errorLog = null,
            resolveError = null,
            responseHeaders = null,
            unplayableReason = null,
            failedUri = null,
            serverBase = "http://srv.local:8080/",
        )
        assertEquals(PlaybackErrorAction.LOG_ONLY, c.action)
    }
}
