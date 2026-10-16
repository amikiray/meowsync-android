package io.github.aimkiray.meowsync.core.network

/**
 * 当前服务器 base URL 的窄读口（T6c：commonMain `coverUrl` 与 VM 对
 * `ServerUrlStore.currentHttpUrl(): HttpUrl` 的 KMP 桥——`HttpUrl` 是 okhttp
 * 型不能进 common）。
 *
 * androidMain `ServerUrlStore` 接口继承本口并以 `currentHttpUrl()?.toString()`
 * 默认实现——调用面/语义零变（同步读，无存值→null）。
 */
interface ServerUrlProvider {
    /** 当前 server base URL 串（已归一含尾斜杠）；未设置 → null */
    fun currentHttpUrlString(): String?
}

/**
 * §4.5/§8.6 url 形态归一：`http(s)://` 原样；`/` 开头拼到 base URL（含前缀，
 * 如 `/audio-proxy/t/<token>` → `<base>/audio-proxy/t/<token>`）；其他形态判非法。
 *
 * 自 androidMain `ServerUrlStore.absoluteUrl` 扩展上提——`ServerUrlStore` 桥实现
 * `currentHttpUrlString() = currentHttpUrl()?.toString()`，故
 * `base.toString().removeSuffix("/") + url` 产出逐字不变；androidMain 原调用点
 *（`ServerUrlStore` 接收者）经继承解析到本扩展，调用面零改。
 */
fun ServerUrlProvider.absoluteUrl(url: String): String? {
    if (url.startsWith("http://") || url.startsWith("https://")) return url
    if (!url.startsWith("/")) return null
    val base = currentHttpUrlString() ?: return null
    return base.removeSuffix("/") + url
}
