package io.github.aimkiray.meowsync.core.data

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.Path
import okio.Path.Companion.toPath

/**
 * Android actual：`KeyValueStore` 包 `SharedPreferences`——与原
 * `SharedPrefsServerUrlStore`/`DownloadTokenStore` 同文件实例（DI 注入同一 prefs），
 * 键位不变，拦截器同步读口口径不动。
 */
actual class KeyValueStore(private val prefs: SharedPreferences) {
    actual fun getString(key: String): String? = synchronized(prefs) { prefs.getString(key, null) }

    actual fun setString(key: String, value: String?): Unit = synchronized(prefs) {
        val previous = prefs.getString(key, null)
        if (!commit(key, value)) {
            // SharedPreferences mutates memory before writing disk. Restore it before releasing readers.
            val failure = IOException("Could not persist app settings")
            if (!commit(key, previous)) failure.addSuppressed(IOException("Could not persist rollback"))
            throw failure
        }
    }

    private fun commit(key: String, value: String?): Boolean = prefs.edit().apply {
        if (value == null) remove(key) else putString(key, value)
    }.commit()
}

internal actual fun settingsDataStorePath(context: Any?): Path {
    val ctx = (context as? Context)?.applicationContext
        ?: error("settingsDataStorePath 需要 android Context")
    // `preferencesDataStore(name = "settings")` 委托产物的同位路径：
    // applicationContext.dataStoreFile("settings.preferences_pb") = filesDir/datastore/<name>.preferences_pb
    return ctx.filesDir.resolve("datastore/settings.preferences_pb").absolutePath.toPath()
}

internal actual fun isHttpUrl(raw: String): Boolean = normalizeHttpUrlOrNull(raw) != null

internal actual fun normalizeHttpUrlOrNull(raw: String): String? {
    val parsed = raw.toHttpUrlOrNull() ?: return null
    if (parsed.encodedQuery != null || parsed.encodedFragment != null ||
        parsed.encodedUsername.isNotEmpty() || parsed.encodedPassword.isNotEmpty()
    ) {
        return null
    }
    return parsed.toString()
}

/**
 * 兼容构造签名（T3 前 `SettingsRepository` 构造面为 `(DataStore, SharedPreferences)`）：
 * 域外调用/测试（如 `feature/TestFakes` 的
 * `SettingsRepository(MapDataStore(), MapSharedPreferences())`）零改动续跑；
 * 生产侧经 `DatabaseModule` 走 `(DataStore, KeyValueStore)` 主构造。
 * 顶层工厂与类同名是合法重载（kotlinx.coroutines `Job()` 同款形制）——
 * 按参数类型分流：SharedPreferences 进本函数，KeyValueStore 进构造器。
 */
fun SettingsRepository(
    dataStore: DataStore<Preferences>,
    prefs: SharedPreferences,
): SettingsRepository = SettingsRepository(dataStore, KeyValueStore(prefs))
