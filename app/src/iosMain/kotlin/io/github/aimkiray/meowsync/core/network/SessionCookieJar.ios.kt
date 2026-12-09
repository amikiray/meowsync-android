package io.github.aimkiray.meowsync.core.network

/**
 * iOS actual：清域口直透 [SessionCookies]——与 android 侧 `SessionCookieJar.clear()`
 * 同一内胆（两平台共享同一持久化格式与内存表），语义逐字一致。
 */
actual class SessionCookieJar(private val sessionCookies: SessionCookies) {
    actual fun clear() = sessionCookies.clear()
    internal actual fun beginServerSwitch() = sessionCookies.beginServerSwitch()
    internal actual fun finishServerSwitch() = sessionCookies.finishServerSwitch()
    internal actual fun isReady(): Boolean = sessionCookies.generation() != null
}
