@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.data

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.URLProtocol
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask

/**
 * iOS actual：`KeyValueStore` 包 `NSUserDefaults.standardUserDefaults`——
 * 与 S1 spike（cmp-smoke PersistentCookieStorage）/ S4（di-db
 * NsUserDefaultsSessionStore）同一读写机制，写后 `synchronize()` 主动落盘。
 */
actual class KeyValueStore(
    private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) {
    actual fun getString(key: String): String? = defaults.stringForKey(key)

    actual fun setString(key: String, value: String?) {
        if (value == null) {
            defaults.removeObjectForKey(key)
        } else {
            defaults.setObject(value, forKey = key)
        }
        defaults.synchronize()
    }
}

/**
 * `NSDocumentDirectory` 路径串——下载工件根（`DownloadLayout` filesDir）
 * 的唯一消费点。`UIFileSharingEnabled` 开共享后本目录整棵在
 * Files.app/iTunes 可见可拷——Phase-4 D2 定案：暴露面只收
 * `Documents/downloads` 工件，db/prefs 迁 [applicationSupportDirectoryPath]。
 */
internal fun documentDirectoryPath(): String {
    val documentDirectory = NSFileManager.defaultManager.URLForDirectory(
        directory = NSDocumentDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = false,
        error = null,
    )
    return requireNotNull(documentDirectory?.path) { "NSDocumentDirectory 不可解析" }
}

/**
 * `NSApplicationSupportDirectory` 路径串——DB 文件与 settings DataStore
 * 文件的共同落点。存储根选择 = Files.app 可见性隔离（Phase-4 D2）：
 * `UIFileSharingEnabled` 开共享后 NSDocumentDirectory 整棵暴露，db 若留
 * Documents 会被用户删/拷（Room 静默重建空库 = 歌单/队列/下载行全丢 +
 * 工件孤儿泄漏），prefs 丢 `serverUrl` 会打回 onboarding——均收进
 * 不可见的 Application Support。存量数据不迁移（dev 期无线上用户，重置即可）。
 *
 * 与 Documents 不同，Application Support 在 app container 内**不预建**——
 * 先 `createDirectory`（含中间层，已存在幂等）再返回，保 Room fopen /
 * DataStore 写前根已就位。
 */
internal fun applicationSupportDirectoryPath(): String {
    val supportDirectory = NSFileManager.defaultManager.URLForDirectory(
        directory = NSApplicationSupportDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = false,
        error = null,
    )
    val path = requireNotNull(supportDirectory?.path) {
        "NSApplicationSupportDirectory 不可解析"
    }
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    return path
}

internal actual fun settingsDataStorePath(context: Any?): Path =
    ("${applicationSupportDirectoryPath()}/settings.preferences_pb").toPath()

internal actual fun isHttpUrl(raw: String): Boolean {
    // okhttp `toHttpUrlOrNull` 判据的最小镜像：可解析 + http/https scheme + 非空 host。
    // 解析端用 ktor Url（iOS 网络栈同族）——port 上界等边角与 okhttp 有出入，
    // 属 iOS 新平台实现期校验项（Android 侧 okhttp actual 保真原口径）。
    val url = runCatching { Url(raw) }.getOrNull() ?: return false
    val schemeOk = url.protocol == URLProtocol.HTTP || url.protocol == URLProtocol.HTTPS
    return schemeOk && url.host.isNotBlank()
}

internal actual fun normalizeHttpUrlOrNull(raw: String): String? {
    // 与上方 isHttpUrl 同判据集；序列化形对齐 okhttp `HttpUrl.toString()`：
    // - scheme / host 小写（S2：ktor `Url.toString()` 保留 host 原大小写，
    //   实测 `HTTP://EXAMPLE.COM` → `http://EXAMPLE.COM/`，而 okhttp →
    //   `http://example.com/`）；
    // - 默认端口折叠（ktor `URLBuilder.buildString()` 同 okhttp 口径省略）；
    // - 空 path 补尾斜杠（ktor 无尾斜杠）；path 非空时原样保留（不折叠
    //   大小写/层级——path 的大小写是服务端路由语义的一部分）。
    val url = runCatching { Url(raw) }.getOrNull() ?: return null
    val schemeOk = url.protocol == URLProtocol.HTTP || url.protocol == URLProtocol.HTTPS
    if (!schemeOk || url.host.isBlank()) return null
    val rebuilt = runCatching {
        URLBuilder(url).apply { host = url.host.lowercase() }.buildString()
    }.getOrNull() ?: return null
    return if (url.encodedPath.isEmpty()) "$rebuilt/" else rebuilt
}
