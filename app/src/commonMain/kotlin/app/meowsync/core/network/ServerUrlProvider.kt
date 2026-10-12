package app.meowsync.core.network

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
