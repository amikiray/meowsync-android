package meow.meowsync.spike

import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.CookiesStorage

/**
 * 平台接缝（expect/actual）。iOS 实际实现：
 * - ms_session 值落 NSUserDefaults（进程被杀→重装前的同一容器内仍在）；
 * - 运行日志追加到 App 容器 Documents/s1-run.log，供 simctl 取回做原始证据；
 * - SPIKE_AUTO 环境变量（simctl launch 的 SIMCTL_CHILD_ 前缀注入）驱动免点按自动序列。
 */
expect object SpikePlatform {
    fun loadSession(): String?
    fun saveSession(value: String?)
    fun appendRunLog(line: String)
    fun runLogPath(): String
    fun autoSpec(): String?

    /** S3：通用环境变量读取（SPIKE_FONT_PROBE 等探针注入，simctl SIMCTL_CHILD_ 前缀）。 */
    fun envValue(name: String): String?
}

expect fun createSpikeHttpClient(cookieStorage: CookiesStorage): HttpClient
