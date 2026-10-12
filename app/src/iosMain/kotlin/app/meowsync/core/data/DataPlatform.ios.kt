@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.meowsync.core.data

import io.ktor.http.Url
import io.ktor.http.URLProtocol
import okio.Path
import okio.Path.Companion.toPath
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

/** `NSDocumentDirectory` 路径串——DB 文件与 settings DataStore 文件的共同落点。 */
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

internal actual fun settingsDataStorePath(context: Any?): Path =
    ("${documentDirectoryPath()}/settings.preferences_pb").toPath()

internal actual fun isHttpUrl(raw: String): Boolean {
    // okhttp `toHttpUrlOrNull` 判据的最小镜像：可解析 + http/https scheme + 非空 host。
    // 解析端用 ktor Url（iOS 网络栈同族）——port 上界等边角与 okhttp 有出入，
    // 属 iOS 新平台实现期校验项（Android 侧 okhttp actual 保真原口径）。
    val url = runCatching { Url(raw) }.getOrNull() ?: return false
    val schemeOk = url.protocol == URLProtocol.HTTP || url.protocol == URLProtocol.HTTPS
    return schemeOk && url.host.isNotBlank()
}

internal actual fun normalizeHttpUrlOrNull(raw: String): String? {
    // 与上方 isHttpUrl 同判据集；序列化形对齐 okhttp `HttpUrl.toString()`——
    // okhttp 空 path 输出尾斜杠（"http://host/"），ktor Url 空 encodedPath
    // 序列化无尾斜杠，此处补齐；path 非空时两解析器均原样回写。
    val url = runCatching { Url(raw) }.getOrNull() ?: return null
    val schemeOk = url.protocol == URLProtocol.HTTP || url.protocol == URLProtocol.HTTPS
    if (!schemeOk || url.host.isBlank()) return null
    val s = url.toString()
    return if (url.encodedPath.isEmpty()) "$s/" else s
}
