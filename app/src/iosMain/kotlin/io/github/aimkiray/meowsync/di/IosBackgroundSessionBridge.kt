@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.di

import io.github.aimkiray.meowsync.core.download.DownloadTransport
import io.github.aimkiray.meowsync.core.download.IosUrlSessionDownloadTransport
import io.github.aimkiray.meowsync.core.util.iosNsLog
import org.koin.mp.KoinPlatformTools

/**
 * NSURLSession 后台下载会话标识——`IosUrlSessionDownloadTransport` 构造开关
 * 与 Swift 侧 `handleEventsForBackgroundURLSession` 对拍共用单源。
 * identifier 值即 bundleId 命名空间，对系统唯一定位本 app 的后台会话。
 */
const val IOS_BACKGROUND_DOWNLOAD_SESSION_ID = "io.github.aimkiray.meowsync.download"

/**
 * Swift 壳导出函数（`IosBackgroundSessionBridgeKt.warmUpIosRuntime`）：
 * `AppDelegate.application(_:didFinishLaunchingWithOptions:)` 调用——在启动
 * 窗口内完成 Koin 装配（`IosDownloadNotifier` 的 UN delegate 挂接在此完成，
 * 冷启通知 tap 响应不丢；也免除 `handleEvents` 回调期才建图的首帧抖动）。
 * `startIosKoin` 幂等——ContentView 首帧 `MainViewController()` 复用同图。
 * runCatching 护界：装配失败不在 delegate 回调内炸进程——
 * `MainViewController` 路径会重探并以 `IosBootErrorScreen` 降级收口
 * （K/N 未注解 @Throws 的异常跨 ObjC 边界=trap，故异常必须在 Kotlin 侧收）。
 */
fun warmUpIosRuntime() {
    runCatching { startIosKoin() }
        .onFailure { iosNsLog("iOS 启动预热失败（MainViewController 将重探降级）：${it.message}") }
}

/**
 * Swift 壳导出函数（`IosBackgroundSessionBridgeKt.handleBackgroundUrlSessionEvents`）：
 * `AppDelegate.application(_:handleEventsForBackgroundURLSession:completionHandler:)`
 * 的唯一接线点。
 *
 * 语义：系统为后台会话拉起/唤醒进程后要求应用重建会话并收走事件收尾回调。
 * - Koin 未建（后台唤起早于 `MainViewController`）→ `startIosKoin()` 幂等拉起；
 * - `get<DownloadTransport>()` 即重建会话（transport init 建 NSURLSession，
 *   同 identifier 触发 delegate 事件回放）；identifier 匹配则 handler 登记至
 *   `URLSessionDidFinishEventsForBackgroundURLSession` 交付（一次性），
 *   不匹配/传输非后台实现/装配失败 → **直调 completionHandler**——系统侧
 *   C 回调必须被调用，否则触发看门狗挂起。
 */
fun handleBackgroundUrlSessionEvents(identifier: String, completionHandler: () -> Unit) {
    val accepted = runCatching {
        val koin = KoinPlatformTools.defaultContext().getOrNull() ?: startIosKoin()
        val transport = koin.get<DownloadTransport>()
        (transport as? IosUrlSessionDownloadTransport)
            ?.handleEventsForBackgroundSession(identifier, completionHandler) == true
    }.onFailure {
        iosNsLog("BGSession: 事件回放接线失败 id=$identifier: ${it.message}")
    }.getOrDefault(false)
    if (accepted) {
        // n4：受理有两径——登记待回放（常规）与竞序就地交付（DidFinish
        // 先于登记）；二分支的判定与留痕在 transport 侧，此处只记移交事实
        iosNsLog(
            "BGSession: id=$identifier 受理——handler 已移交" +
                "（登记待 DidFinishEvents / 竞序就地交付见 DLTransport 留痕）",
        )
    } else {
        iosNsLog("BGSession: id=$identifier 未受理（非本传输后台会话/未启用）——handler 直调")
        completionHandler()
    }
}
