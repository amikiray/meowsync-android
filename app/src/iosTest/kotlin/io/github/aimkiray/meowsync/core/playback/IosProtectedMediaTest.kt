@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookie
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.httpOrigin
import io.ktor.http.Url
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.asset
import platform.Foundation.*
import kotlin.test.*

class IosProtectedMediaTest {
    private class Fixture(val base: String = "https://media.example.test") : ServerUrlProvider {
        var current = base
        var token: String? = "test-token"
        val cookies = SessionCookies(object : CookieStore {
            override fun load(): String? = null
            override fun save(serialized: String?) = Unit
        }, nowMs = { 0L })

        override fun currentHttpUrlString() = current
        fun scope() = IosProtectedMediaScope(this, cookies, { token }, IosMediaContext.capture(this, cookies), Url(base))
        fun seed(secure: Boolean = true) {
            cookies.saveResponseCookies(checkNotNull(Url(base).httpOrigin()),
                listOf(SessionCookie("ms_session", "test-cookie", Long.MAX_VALUE, secure = secure, path = "/downloads")))
        }
        fun item(uri: String) = buildPlayerItem(ResolvedStream(uri), this, cookies, IosMediaContext.capture(this, cookies)) { token }
    }

    private val range = IosMediaRange(12, 20)
    private fun request(chain: IosProtectedMediaScope.Chain, url: String) = buildProtectedMediaRequest(
        checkNotNull(NSURL.URLWithString(url)), chain, range,
        mapOf("cOoKiE" to "upstream", "AUTHORIZATION" to "upstream", "X-Download-Token" to "upstream",
            "Proxy-Authorization" to "upstream", "User-Agent" to "test-agent"),
    )

    @Test
    fun gateIsIndependentOfCredentialReadinessAndNativeItemsHaveNoLoader() {
        val f = Fixture()
        f.cookies.beginServerSwitch()
        f.token = null
        val protected = f.item("${f.base}/downloads/a/file?private=hidden")
        try {
            val opaque = (protected.item.asset as AVURLAsset).URL.absoluteString.orEmpty()
            assertTrue(opaque.startsWith("meowsync-media://item/"))
            assertFalse(opaque.contains("hidden"))
            assertNotNull(protected.loader)
            assertFails { request(f.scope().chain(), "${f.base}/downloads/a/file") }
        } finally {
            protected.dispose()
        }
        assertNull(f.item("${f.base}/audio-proxy/t/public/a.m3u8").loader)
        assertNull(f.item("https://cdn.example.test/song.mp3").loader)
        assertNull(f.item("file:///tmp/test.mp3").loader)
    }

    @Test
    fun rebuildsEveryHopAndNeverResurrectsCredentialsAfterLeavingOrigin() {
        val f = Fixture().apply { seed() }
        val chain = f.scope().chain()
        val first = request(chain, "${f.base}/downloads/a/file")
        assertEquals("ms_session=test-cookie", first.valueForHTTPHeaderField("Cookie"))
        assertEquals("test-token", first.valueForHTTPHeaderField("x-download-token"))
        assertNull(first.valueForHTTPHeaderField("Authorization"))
        assertNull(first.valueForHTTPHeaderField("Proxy-Authorization"))
        assertFalse(first.HTTPShouldHandleCookies())
        f.token = "rotated"
        val otherPath = request(chain, "${f.base}/api/stream")
        assertNull(otherPath.valueForHTTPHeaderField("Cookie"))
        assertEquals("rotated", otherPath.valueForHTTPHeaderField("x-download-token"))
        assertNull(request(chain, "${f.base}/audio-proxy/t/public").valueForHTTPHeaderField("x-download-token"))
        for (url in listOf("${f.base}:444/downloads/a/file", "https://cdn.example.test/a", "${f.base}/downloads/a/file")) {
            val clean = request(chain, url)
            assertNull(clean.valueForHTTPHeaderField("Cookie"))
            assertNull(clean.valueForHTTPHeaderField("x-download-token"))
            assertEquals("bytes=12-19", clean.valueForHTTPHeaderField("Range"))
            assertEquals("identity", clean.valueForHTTPHeaderField("Accept-Encoding"))
        }
        assertEquals("ms_session=test-cookie", request(f.scope().chain(), "${f.base}/downloads/a/file")
            .valueForHTTPHeaderField("Cookie"))
    }

    @Test
    fun staleScopeUserInfoAndInsecureRedirectsCannotProduceRequests() {
        val f = Fixture("http://192.168.1.2").apply { seed() }
        val chain = f.scope().chain()
        assertNull(request(chain, "${f.base}/downloads/a/file").valueForHTTPHeaderField("Cookie"))
        assertFails { request(chain, "http://192.168.1.3/downloads/a/file") }
        assertFails { request(chain, "https://secret@cdn.example.test/a") }
        f.cookies.beginServerSwitch()
        f.cookies.finishServerSwitch()
        assertFails { request(chain, "${f.base}/downloads/a/file") }
        val current = f.scope().chain()
        request(current, "${f.base}/downloads/a/file")
        f.current = "https://other.example.test"
        assertFails { request(current, "${f.base}/downloads/a/file") }
    }

    @Test
    fun protectedFailureUsesOnlyCurrentErrorChain() {
        val f = Fixture()
        val media = f.item("${f.base}/downloads/a/file")
        val loader = assertNotNull(media.loader)
        fun wrapped(cause: NSError? = null) = NSError.errorWithDomain(
            "FixtureAVError", -1, cause?.let { mapOf(NSUnderlyingErrorKey to it) },
        )
        fun report(error: NSError?) = classifyIosPlaybackError(
            loader.reportableError(error), null, null, null, null,
        )
        try {
            val marked401 = NSError.errorWithDomain(
                PROTECTED_MEDIA_ERROR, 401, mapOf(PROTECTED_MEDIA_AUTH_MARK to "required"),
            )
            val oldWindow = wrapped(marked401)
            // Verified session-expiry 401 (x-ms-auth: required) bypasses terminal link heal
            // and routes straight to reportItemFailure -> SESSION_EXPIRED.
            assertFalse(isTerminalLinkSuspect(media, oldWindow))
            assertEquals(PlaybackErrorAction.SESSION_EXPIRED, report(oldWindow).action)

            // An unrelated window's generic/cancelled error cannot borrow the 401 above.
            val cancelled = wrapped(NSError.errorWithDomain(NSURLErrorDomain, NSURLErrorCancelled, null))
            val synthetic401 = wrapped(NSError.errorWithDomain(NSURLErrorDomain, NSURLErrorUserAuthenticationRequired, null))
            for (otherWindow in listOf(null, wrapped(), cancelled, synthetic401)) {
                assertFalse(isTerminalLinkSuspect(media, otherWindow))
                assertNull(report(otherWindow).httpStatus)
                assertNotEquals(PlaybackErrorAction.SESSION_EXPIRED, report(otherWindow).action)
            }
            for (status in listOf(401, 403, 404)) {
                val failure = wrapped(NSError.errorWithDomain(PROTECTED_MEDIA_ERROR, status.toLong(), null))
                assertTrue(isTerminalLinkSuspect(media, failure))
                assertEquals(status, report(failure).httpStatus)
                assertNotEquals(PlaybackErrorAction.SESSION_EXPIRED, report(failure).action)
            }
            f.cookies.beginServerSwitch()
            f.cookies.finishServerSwitch()
            assertFalse(isTerminalLinkSuspect(media, oldWindow))
            assertNull(report(oldWindow).httpStatus)
        } finally {
            media.dispose()
        }
    }

    @Test
    fun onlyTrustedProtected401CanExpireSession() {
        fun classify(status: Long, marker: Map<Any?, *>? = null) = classifyIosPlaybackError(
            NSError.errorWithDomain(PROTECTED_MEDIA_ERROR, status, marker), null, null, null, null,
            failedUri = "https://media.example.test/source", serverBase = "https://media.example.test/",
        )
        assertNotEquals(PlaybackErrorAction.SESSION_EXPIRED, classify(401).action)
        assertEquals(PlaybackErrorAction.SESSION_EXPIRED,
            classify(401, mapOf(PROTECTED_MEDIA_AUTH_MARK to "required")).action)
        assertEquals(403, classify(403).httpStatus)
        assertEquals(404, classify(404).httpStatus)
        assertNull(classify(0).httpStatus)
    }
}
