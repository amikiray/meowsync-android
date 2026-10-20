package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider

// ── §7.5 可达性记账（`ServerContactInterceptor` 等价——裸 NSURLSession 不
//    经 ktor 插件链，下载流量须自行回灌）──

/**
 * §7.5 可达性记账协作者（自 `IosUrlSessionDownloadTransport` 的
 * `noteServerContact`/`noteServerFailure`/`serverHostPort`/`reachability`
 * 四私有成员逐字提取）——裸 NSURLSession 绕开 ktor 插件链，server
 * host:port 的任意 HTTP 应答（含非 2xx）→ `noteContact`（classify 证活
 * 点）、非取消传输层错误 → `noteFailure`（onComplete 归因点）；
 * `sameServerAs` host+port 口径与 `/ping` 豁免同拦截器，取消非失联证据
 * 不计（`!isCanceled` 等价，由调用点豁免）。
 */
internal class TransportServerReachability(
    private val serverUrlProvider: ServerUrlProvider,
    private val serverReachability: () -> ServerReachability?,
) {

    /**
     * 拿到 HTTP 应答（含非 2xx——服务器活着）→ `noteContact(host, port)`。
     * host/port 传 request URL 实拍（不重读 provider——应答到手时 base 或已
     * 切换，重读会把旧应答记到新 host 名下=TOCTOU，同拦截器注释）。
     */
    fun noteServerContact(url: String) {
        val hp = serverHostPort(url) ?: return
        reachability()?.noteContact(hp.first, hp.second)
    }

    /** server host:port 的 IO 失败（取消不记账——调用点已豁免）→ `noteFailure` */
    fun noteServerFailure(url: String) {
        if (serverHostPort(url) == null) return
        reachability()?.noteFailure()
    }

    /**
     * `Url.sameServerAs` 口径（`MeowSyncTransport` 私有同源——host+port 精确
     * 匹配，ktor `Url.port` 为生效端口）+ `/ping` 豁免（本传输不打探活路径，
     * 豁免为口径对齐的防御位）。非命中 → null。
     */
    private fun serverHostPort(url: String): Pair<String, Int>? =
        serverHostPortMatch(serverUrlProvider.currentHttpUrlString(), url)

    /**
     * 惰性槽解析+异常静默：delegate 回调内抛 Throwable 会穿透 ObjC 边界
     *（K/N 下 crash）——记账失败只丢一次证活，看门狗探测兜底裁决。
     */
    private fun reachability(): ServerReachability? =
        runCatching { serverReachability() }.getOrNull()
}
