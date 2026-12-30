@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.preferences.core.Preferences
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.CookieStore
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionManager
import kotlinx.coroutines.CoroutineDispatcher
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults

/**
 * iosTest actual：随机 NSUserDefaults suite 作 KV 载体——每实例独占 suite
 * 名防跨用例键位污染（loop_mode 等偏好键落盘隔离，不触 standardUserDefaults）。
 */
actual fun testSettingsRepository(
    initial: Preferences,
    ioDispatcher: CoroutineDispatcher,
): SettingsRepository =
    SettingsRepository(
        FakePrefsDataStore(initial),
        KeyValueStore(
            checkNotNull(NSUserDefaults(suiteName = "meowsync-test-${NSUUID().UUIDString}")) {
                "NSUserDefaults suite 不可用"
            },
        ),
        ioDispatcher,
    )

/** `SessionCookieJar` ios actual——内存 `CookieStore`（不落盘，同 iosTest 装配面） */
actual fun testSessionManager(): SessionManager =
    SessionManager(
        SessionCookieJar(
            SessionCookies(
                store = object : CookieStore {
                    override fun load(): String? = null
                    override fun save(serialized: String?) {}
                },
                nowMs = { 0L },
            ),
        ),
    )
