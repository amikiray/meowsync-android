@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.playback

import androidx.datastore.preferences.core.Preferences
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults

/**
 * iosTest actual：随机 NSUserDefaults suite 作 KV 载体——每实例独占 suite
 * 名防跨用例键位污染（loop_mode 等偏好键落盘隔离，不触 standardUserDefaults）。
 */
actual fun testSettingsRepository(initial: Preferences): SettingsRepository =
    SettingsRepository(
        FakePrefsDataStore(initial),
        KeyValueStore(
            checkNotNull(NSUserDefaults(suiteName = "meowsync-test-${NSUUID().UUIDString}")) {
                "NSUserDefaults suite 不可用"
            },
        ),
    )
