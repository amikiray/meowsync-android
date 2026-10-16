package io.github.aimkiray.meowsync.ui.nav

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * `MainActivity.decideStartDestination` 的 serverUrl 首值读取缝（抽为
 * internal object 供 JVM 单测——同 [StartDestinationCodec] 先例）。
 *
 * 超时与上游抛错同走 `null` 降级（≠ 未配置空串 → onboarding）：DataStore
 * `.map{}` 链无 corruptionHandler，CorruptionException/IOException 直通
 * 会在 main 线程裸崩；本地配置读不出时送 onboarding 也写不进新配置，
 * 按探针失败同口径直落 home 兜底（离线已下载内容可用，各屏 Error 自带重试）。
 */
internal object StartServerUrlProbe {

    /**
     * 读 serverUrl 首值。
     * @return 正常值（含未配置空串——isBlank → onboarding 由调用方判）；
     *         超时或上游抛错 → null；协程取消不吞（CE 重抛）。
     */
    suspend fun read(serverUrl: Flow<String>, timeoutMs: Long): String? =
        withTimeoutOrNull(timeoutMs) {
            try {
                serverUrl.first()
            } catch (e: CancellationException) {
                throw e    // 协程取消不可吞——超时收口归 withTimeoutOrNull 返 null
            } catch (e: Exception) {
                null       // DataStore 损坏/IO 错与超时同口径降级
            }
        }
}
