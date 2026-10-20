@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import io.github.aimkiray.meowsync.core.download.redactUrlForLog
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.mergeTerminalHeaders
import io.github.aimkiray.meowsync.core.network.serverCredentialHeaders
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemErrorLogEvent
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.errorLog
import platform.Foundation.NSError
import platform.Foundation.NSURL

// ── 终链→AVPlayerItem 物化 + 终链死信分类（自 `IosQueuePlayer` 逐字提取——
//    唯一差异为可见性 private→internal/文件顶层 private 与
//    `buildPlayerItem` 的凭据面入参化（serverUrlProvider/sessionCookies/
//    downloadToken 原为宿主构造字段，同一实例传入）；门控/判定逻辑一字未改）──

/**
 * `AVURLAssetHTTPHeaderFieldsKey` 字面量——该 iOS13+ extern 常量未被
 * K/N platform lib 导出；options dict 的 key 本就是这个字符串值。
 */
private const val HTTP_HEADER_FIELDS_KEY = "AVURLAssetHTTPHeaderFieldsKey"

/**
 * `ResolvedStream.uri` → `AVURLAsset` → `AVPlayerItem`。http(s) 终链且
 * 命中门控 → `AVURLAssetHTTPHeaderFieldsKey` 注 Cookie/x-download-token
 * （外加 `ResolvedStream.headers` 预留位；`mergeTerminalHeaders` 会过滤
 * 预留位里的会话凭据头——非 gated 终链不经 AVPlayer 外带上游 Cookie/
 * token，AVPlayer 不经过 Ktor 出站闸）；file:// 与外部 provider 终链裸建。
 */
internal fun buildPlayerItem(
    stream: ResolvedStream,
    serverUrlProvider: ServerUrlProvider,
    sessionCookies: SessionCookies,
    downloadToken: () -> String?,
): AVPlayerItem {
    val url = NSURL.URLWithString(stream.uri)
        ?: throw IllegalArgumentException("malformed stream uri: ${redactUrlForLog(stream.uri)}")
    // S2③+M2 注入门控：`serverCredentialHeaders` 共享件（`core/network/`——
    // 终链 host==本仓服务端且路径命中媒体/受护段才注 Cookie/x-download-token；
    // /audio-proxy/ vault 路径鉴权公开读不注入，消注入头随跟跳外泄面）。
    // `mergeTerminalHeaders` 统一剔除预留位中的门控头（上游 Cookie/token/
    // Authorization 不得借 AVURLAsset 绕过「vault 不注入」的保证）。
    val headers = mergeTerminalHeaders(
        stream.headers,
        serverCredentialHeaders(serverUrlProvider, sessionCookies, downloadToken, stream.uri),
    )
    val asset = AVURLAsset(
        uRL = url,
        options = if (headers.isEmpty()) {
            null
        } else {
            mapOf(HTTP_HEADER_FIELDS_KEY to headers)
        },
    )
    return AVPlayerItem.playerItemWithAsset(asset)
}

/**
 * P6 终链过期嫌疑判定：errorLog 末条有效 HTTP 事件（`errorStatusCode>0`；
 * ≤0=非 HTTP 层错误）∈{401,403,404}——与 `IosPlaybackErrorMapper` 同源
 * 口径；errorLog 缺失（自定义 ResourceLoader 路径可为 nil）→ 沿 NSError
 * underlying 链查 `NSURLErrorDomain` 映射（s2 实测 -1100=404 vault 过期、
 * -1012/-1013=401 鉴权拒）。401 计入：x-download-token 轮换后旧 item 注的
 * 是旧凭据，重建即重读 `downloadToken()`——单次自愈有界，真会话失效仍
 * 由失败面收口。
 */
internal fun isTerminalLinkSuspect(item: AVPlayerItem, error: NSError?): Boolean {
    val logStatus = item.errorLog()?.events
        ?.filterIsInstance<AVPlayerItemErrorLogEvent>()
        ?.lastOrNull { it.errorStatusCode > 0 }
        ?.errorStatusCode?.toInt()
    if (logStatus == 401 || logStatus == 403 || logStatus == 404) return true
    val mapped = error?.underlyingChain()
        ?.mapNotNull { it.httpStatusFromUrlErrorCode() }
        ?.firstOrNull()
    return mapped == 401 || mapped == 403 || mapped == 404
}
