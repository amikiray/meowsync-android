package meow.meowsync.spike

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.serialization.kotlinx.json.json
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.serialization.json.Json
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs

actual object SpikePlatform {
    private const val KEY = "ms_session"

    actual fun loadSession(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(KEY)

    actual fun saveSession(value: String?) {
        val defaults = NSUserDefaults.standardUserDefaults
        if (value == null) {
            defaults.removeObjectForKey(KEY)
        } else {
            defaults.setObject(value, forKey = KEY)
        }
        // simctl terminate 等价直接杀进程——主动落盘不等 cfprefsd 异步冲刷
        defaults.synchronize()
    }

    actual fun autoSpec(): String? =
        NSProcessInfo.processInfo.environment["SPIKE_AUTO"] as? String

    actual fun envValue(name: String): String? =
        NSProcessInfo.processInfo.environment[name] as? String

    actual fun runLogPath(): String {
        val urls = NSFileManager.defaultManager.URLsForDirectory(
            NSDocumentDirectory,
            NSUserDomainMask
        )
        val dir = (urls.firstOrNull() as? NSURL)?.path ?: NSTemporaryDirectory()
        return "$dir/s1-run.log"
    }

    // "a" 追加模式：terminate→relaunch 后新进程在同一文件后续写，全程留痕
    @OptIn(ExperimentalForeignApi::class)
    actual fun appendRunLog(line: String) {
        val file = fopen(runLogPath(), "a")
        if (file != null) {
            fputs(line + "\n", file)
            fclose(file)
        }
    }
}

actual fun createSpikeHttpClient(cookieStorage: CookiesStorage): HttpClient =
    HttpClient(Darwin) {
        install(HttpCookies) { storage = cookieStorage }
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true })
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 15_000
        }
    }
