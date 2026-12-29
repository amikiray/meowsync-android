package io.github.aimkiray.meowsync.core.playback

import android.content.SharedPreferences
import androidx.datastore.preferences.core.Preferences
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.network.ServerUrlStore
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.network.SharedPrefsCookieStore
import kotlinx.coroutines.CoroutineDispatcher
import okhttp3.HttpUrl

/**
 * `PlaybackFakes.kt` 的 JVM-only 余留件（W3 拆分）：
 * `ServerUrlStore`/`SharedPreferences` 为 Android 型，不进 commonTest；
 * KMP 可携部分（FakeQueuePlayer/FakeQueueSnapshotDao/FakeLocalFileLocator/
 * FakeConnectivityObserver/FakePrefsDataStore/FakeMeowSyncApi）在
 * `commonTest/.../PlaybackFakes.kt`。
 */
class FakeServerUrlStore(var url: HttpUrl? = null) : ServerUrlStore {
    override fun currentHttpUrl(): HttpUrl? = url
}

/** 真 `SettingsRepository` + 内存载体（`MapSharedPreferences` 兜 SP 双写路径） */
actual fun testSettingsRepository(
    initial: Preferences,
    ioDispatcher: CoroutineDispatcher,
): SettingsRepository =
    SettingsRepository(FakePrefsDataStore(initial), KeyValueStore(MapSharedPreferences()), ioDispatcher)

/** `SessionCookieJar` actual 内存载体——`MapSharedPreferences` 同 store 复用 */
actual fun testSessionManager(): SessionManager =
    SessionManager(SessionCookieJar(SharedPrefsCookieStore(MapSharedPreferences())))

/** 极简 Map 版 SharedPreferences——SettingsRepository 双写路径使用 */
class MapSharedPreferences : SharedPreferences {
    val map = HashMap<String, Any?>()

    override fun getString(key: String, defValue: String?): String? =
        map[key] as? String ?: defValue

    override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        map[key] as? Boolean ?: defValue

    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String>) ?: defValues

    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun getAll(): MutableMap<String, *> = HashMap(map)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(
        l: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        l: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
    }

    inner class Editor : SharedPreferences.Editor {
        private val ops = mutableListOf<() -> Unit>()
        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun putStringSet(
            key: String,
            values: MutableSet<String>?,
        ): SharedPreferences.Editor = apply { ops += { map[key] = values } }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
            apply { ops += { map[key] = value } }

        override fun remove(key: String): SharedPreferences.Editor =
            apply { ops += { map.remove(key) } }

        override fun clear(): SharedPreferences.Editor = apply { ops += { map.clear() } }
        override fun commit(): Boolean {
            ops.forEach { it() }
            ops.clear()
            return true
        }

        override fun apply() {
            ops.forEach { it() }
            ops.clear()
        }
    }
}
