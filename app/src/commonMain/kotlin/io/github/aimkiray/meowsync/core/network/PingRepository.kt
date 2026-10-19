package io.github.aimkiray.meowsync.core.network

/**
 * §4.3 探活结果契约——供 UI 区分失败归因（TLS/超时/不可达/HTTP 错误）。
 * 成功仅当 HTTP 2xx 且 body `{"ok":true}`。
 */
sealed interface PingResult {
    data object Ok : PingResult

    sealed interface Fail : PingResult {
        /** 入参非合法 http(s) URL（仅 rawUrl 重载可产出） */
        data object InvalidUrl : Fail

        /** 连接/读写超时（SocketTimeoutException） */
        data object Timeout : Fail

        /** TLS 握手或证书校验失败（SSLException 族，含自签/hostname 不匹配） */
        data object Tls : Fail

        /**
         * 明文 http 被平台安全策略拦截（iOS ATS
         * `NSURLErrorAppTransportSecurityRequiresSecureConnection` -1022：
         * `NSAllowsLocalNetworking` 只放行私网，公网明文被拒）——语义不是
         * 证书校验失败（不归 Tls），文案引导改用 https 或局域网地址。
         * 现仅 iosMain 产出（android `usesCleartextTraffic=true` 不拦明文）。
         */
        data object CleartextBlocked : Fail

        /** DNS 失败/连接拒绝/网络不可达等其余 IO 失败 */
        data object Unreachable : Fail

        /** 服务端有响应但非 2xx */
        data class Http(val code: Int) : Fail

        /** 2xx 但 body 断言失败（ok!=true 或解析失败——疑似非 meowsync 服务） */
        data object BadResponse : Fail
    }
}

/**
 * §4.3 健康检查：`GET /ping` 在服务端根级豁免、**不随 base-path 前缀挂载**。
 * expect class 只声明 commonMain（onboarding/settings ViewModel）用到的成员；
 * androidMain `actual typealias` 指向 `OkHttpPingRepository`（裸 OkHttp 调
 * `scheme://host[:port]/ping`，剥离用户路径前缀——`ping(base: HttpUrl)` 与
 * `classifyPingFailure` 留 androidMain）；iosMain actual 走 ktor-darwin 同口径
 * 实现（NSError 域归因）。
 */
expect class PingRepository {
    /**
     * 入参归一化判定（android=okhttp `toHttpUrlOrNull`）——非 http(s) scheme、
     * 缺 host 等判 `InvalidUrl`，不吞 CancellationException（取消正常向上传播）。
     */
    suspend fun ping(rawUrl: String): PingResult
}
