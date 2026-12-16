package io.github.aimkiray.meowsync.core.network

/**
 * §6.2 会话 cookie 清域口（T6c KMP 化）：commonMain 暴露切服栅栏与 [clear]——
 * `SessionManager`/`OnboardingViewModel` 的换服/登出清凭据调用面。
 *
 * androidMain `actual typealias` 指向 `OkHttpSessionCookieJar`（okhttp
 * CookieJar 门面，共享 [SessionCookies] 内胆）；iosMain actual 同样
 * 委托 [SessionCookies]——两平台内胆同一持久化格式，clear 语义逐字一致。
 */
expect class SessionCookieJar {
    /** 清空内存态 + 持久化的全部会话 cookie（两传输栈同一内胆，一次清到位） */
    fun clear()

    /** Close credential reads and writes before migration; stays closed on failure. */
    internal fun beginServerSwitch()

    /** Reopen only after cleanup, URL commit and successful removal of the pending marker. */
    internal fun finishServerSwitch()

    /** True when the startup/server-switch credential gate is currently open. */
    internal fun isReady(): Boolean
}
