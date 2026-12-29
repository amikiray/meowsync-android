package io.github.aimkiray.meowsync.core.data

import android.content.SharedPreferences
import io.github.aimkiray.meowsync.core.network.DownloadTokenStore
import io.github.aimkiray.meowsync.core.network.SharedPrefsServerUrlStore
import io.github.aimkiray.meowsync.feature.MapDataStore
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidKeyValueCommitTest {
    @Test
    fun `both readers and a restart keep committed values after Android mutates memory then fails disk`() = runTest {
        val prefs = DiskFailingPreferences()
        val ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = SettingsRepository(MapDataStore(), KeyValueStore(prefs), ioDispatcher)
        val old = "https://server.test/old/"
        val next = "https://server.test/new/"
        repo.setServerUrl(old)
        repo.setDownloadToken("old-token")
        val urls = mutableListOf<String>()
        val tokens = mutableListOf<String?>()
        backgroundScope.launch(ioDispatcher) { repo.serverUrl.collect { urls += it } }
        backgroundScope.launch(ioDispatcher) { repo.downloadToken.collect { tokens += it } }

        prefs.failWrites = true
        assertTrue(runCatching { repo.setServerUrl(next) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { repo.clearDownloadTokenForServerSwitch() }.exceptionOrNull() is IOException)
        assertTrue(next in prefs.failedSnapshots.map { it["server_url"] })
        assertTrue(prefs.failedSnapshots.any { !it.containsKey("download_token") })

        assertEquals(listOf(old), urls)
        assertEquals(listOf("old-token"), tokens)
        assertEquals(old, repo.serverUrl.first())
        assertEquals("old-token", repo.downloadToken.first())
        assertEquals(old, SharedPrefsServerUrlStore(prefs).currentHttpUrlString())
        assertEquals("old-token", DownloadTokenStore(prefs).token())
        val restarted = SettingsRepository(MapDataStore(), prefs.restart())
        assertEquals(old, restarted.serverUrl.first())
        assertEquals("old-token", restarted.downloadToken.first())

        prefs.failWrites = false
        repo.setServerUrl(next)
        repo.clearDownloadTokenForServerSwitch()
        runCurrent()
        assertEquals(listOf(old, next), urls)
        assertEquals(listOf("old-token", null), tokens)
        val recovered = SettingsRepository(MapDataStore(), prefs.restart())
        assertEquals(next, recovered.serverUrl.first())
        assertEquals(null, recovered.downloadToken.first())
    }
}

private class DiskFailingPreferences(
    private val memory: SharedPreferences = MapSharedPreferences(),
) : SharedPreferences by memory {
    private var disk = emptyMap<String, String>()
    var failWrites = false
    val failedSnapshots = mutableListOf<Map<String, String>>()

    override fun edit(): SharedPreferences.Editor {
        val editor = memory.edit()
        return object : SharedPreferences.Editor by editor {
            override fun commit(): Boolean {
                editor.commit()
                val candidate = memory.all.mapValues { (_, value) -> value as String }
                if (failWrites) {
                    failedSnapshots += candidate
                    return false
                }
                disk = candidate
                return true
            }
        }
    }

    fun restart(): SharedPreferences = MapSharedPreferences().apply {
        val edit = edit()
        disk.forEach { (key, value) -> edit.putString(key, value) }
        check(edit.commit())
    }
}
