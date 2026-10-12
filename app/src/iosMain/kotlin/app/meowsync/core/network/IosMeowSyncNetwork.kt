package app.meowsync.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import platform.CoreFoundation.CFAbsoluteTimeGetCurrent

// CFAbsoluteTime 起点 2001-01-01 → Unix epoch 秒差
private const val CF_ABSOLUTE_EPOCH_OFFSET_SEC = 978307200.0

/** iOS 时钟供 [SessionCookies] / [MeowSyncClientConfig] 注入（epoch 毫秒） */
fun epochMillisNow(): Long =
    ((CFAbsoluteTimeGetCurrent() + CF_ABSOLUTE_EPOCH_OFFSET_SEC) * 1000.0).toLong()

/** iOS 会话 cookie 内胆——store 由 iOS 持久化 actual 提供（Keychain/NSUserDefaults，后续单元接入） */
fun iosSessionCookies(store: CookieStore): SessionCookies =
    SessionCookies(store, ::epochMillisNow)

/** iOS Ktor client 工厂——Darwin 引擎 + common 传输插件（与 Android 同行为配置） */
fun iosMeowSyncHttpClient(config: MeowSyncClientConfig): HttpClient =
    meowSyncHttpClient(Darwin, config)
