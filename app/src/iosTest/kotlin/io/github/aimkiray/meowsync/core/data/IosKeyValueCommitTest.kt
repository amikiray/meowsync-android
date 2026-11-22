@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.aimkiray.meowsync.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.network.HttpOrigin
import io.github.aimkiray.meowsync.core.network.KeyValueCookieStore
import io.github.aimkiray.meowsync.core.network.KeyValueServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookie
import io.github.aimkiray.meowsync.core.network.SessionCookieJar
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.playback.FakePrefsDataStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IosKeyValueCommitTest {
    @Test
    fun `upgrade never promotes legacy credentials and keeps unrelated settings`() = runTest {
        withFixture {
            seedLegacy()
            val dataStore = FakePrefsDataStore(preferencesOf(
                SettingsRepository.KEY_DOWNLOAD_TOKEN to "legacy-datastore",
                SettingsRepository.KEY_AUDIO_QUALITY to 192000,
            ))
            val kv = open()
            val settings = SettingsRepository(dataStore, kv, kv::verifyServerCredentials)
            assertEquals(OLD, KeyValueServerUrlProvider(kv).currentHttpUrlString())
            assertNull(keychain.payload) // ordinary reads do not initialize Keychain
            settings.migrateLegacyServerSettings()
            settings.verifyServerCredentials()
            assertEquals(1, keychain.adds)
            assertNull(settings.downloadToken.first())
            assertNull(KeyValueCookieStore(kv).load())
            assertNull(dataStore.data.first()[SettingsRepository.KEY_DOWNLOAD_TOKEN])
            assertEquals(192000, dataStore.data.first()[SettingsRepository.KEY_AUDIO_QUALITY])
            assertEquals("kept", kv.getString("unrelated"))
            assertNull(kv.getString("explicit_null"))
            assertEquals("defaults-only", kv.getString("fallback"))
            assertClean()
        }
    }

    @Test
    fun `failed add leaves plaintext untouched and cleanup retries without replacing committed Keychain`() {
        withFixture {
            seedLegacy()
            val kv = open()
            keychain.failAdd = true
            assertFailsWith<IOException> { kv.setString("server_url", NEXT) }
            assertNull(keychain.payload)
            assertTrue(disk.exists(staged))
            assertNotNull(defaults.stringForKey(IOS_COOKIE_KEY))

            keychain.failAdd = false
            fs.failDelete = staged
            assertFailsWith<IOException> { kv.verifyServerCredentials() }
            assertNotNull(keychain.payload)
            assertTrue(disk.exists(staged))

            fs.failDelete = null
            fs.failMove = true
            assertFailsWith<IOException> { kv.verifyServerCredentials() }
            assertTrue(disk.read(file) { readUtf8() }.contains("legacy-json"))
            assertNotNull(defaults.stringForKey(IOS_COOKIE_KEY))

            fs.failMove = false
            open().verifyServerCredentials() // restart after add, retry cleanup against same item
            kv.verifyServerCredentials() // same instance can also retry
            assertNull(kv.getString(IOS_COOKIE_KEY))
            assertEquals(1, keychain.adds)
            assertEquals(OLD, kv.getString("server_url"))
            assertClean()
        }
    }

    @Test
    fun `corrupt settings snapshot is not rewritten or exposed in errors`() {
        withFixture {
            seedLegacy()
            val invalid = "{\"unrelated\":\"".encodeToByteArray() + byteArrayOf(-1) + "\"}".encodeToByteArray()
            disk.write(file) { write(invalid) }
            val error = assertFailsWith<IOException> { open().verifyServerCredentials() }
            assertFalse(error.message.orEmpty().contains("unrelated"))
            assertContentEquals(invalid, disk.read(file) { readByteArray() })
            assertNull(keychain.payload)
            assertTrue(disk.exists(staged))
        }
    }

    @Test
    fun `duplicate add rereads and malformed or missing initialized records never fall back`() {
        withFixture {
            seedLegacy()
            val orphan = IosCredentialRecord(1, "orphan-cookie", "orphan-token", serverSwitchKey(OLD)).encode()
            keychain.concurrentAdd = orphan
            keychain.failUpdate = true
            val kv = open()
            assertFailsWith<IOException> { kv.verifyServerCredentials() }
            assertEquals(orphan, keychain.payload)
            assertFalse(disk.read(file) { readUtf8() }.contains("credentials_keychain_version"))
            keychain.failUpdate = false
            kv.verifyServerCredentials()
            assertNull(kv.getString(IOS_COOKIE_KEY))
            assertNull(kv.getString(IOS_TOKEN_KEY))
            assertEquals(0, keychain.adds)
            assertEquals(serverSwitchKey(OLD), record().deploymentKey)
            assertFalse(record().hasCredentials)
            assertClean()

            val updates = keychain.updates
            for (bad in listOf(null, "invalid-payload", IosCredentialRecord(2, null, null).encode())) {
                keychain.payload = bad
                defaults.setObject("legacy-reappeared", forKey = IOS_COOKIE_KEY)
                val unopened = open()
                val error = assertFailsWith<IOException> { unopened.verifyServerCredentials() }
                assertNull(unopened.getString(IOS_TOKEN_KEY))
                assertEquals(updates, keychain.updates)
                assertEquals(bad, keychain.payload)
                assertFalse(error.message.orEmpty().contains("invalid-payload"))
                assertEquals("legacy-reappeared", defaults.stringForKey(IOS_COOKIE_KEY))
            }
            assertEquals(0, keychain.adds)
        }
    }

    @Test
    fun `failed token cookie and URL commits do not publish and pending cleanup can replay`() = runTest {
        withFixture {
            val prefs = FakePrefsDataStore()
            val kv = open()
            val settings = SettingsRepository(prefs, kv, kv::verifyServerCredentials)
            val cookies = KeyValueCookieStore(kv)
            settings.setServerUrl(OLD)
            settings.verifyServerCredentials()
            settings.setDownloadToken("fresh-token")
            cookies.save("fresh-cookie")
            settings.setPendingServerSwitch(NEXT)
            prefs.updateData { preferencesOf(
                SettingsRepository.KEY_PENDING_SERVER_SWITCH to NEXT,
                SettingsRepository.KEY_DOWNLOAD_TOKEN to "legacy-token",
            ) }

            keychain.failUpdate = true
            fs.failMove = true
            assertFailsWith<IOException> { settings.clearDownloadTokenForServerSwitch() }
            assertFailsWith<IOException> { cookies.save(null) }
            assertFailsWith<IOException> { settings.setServerUrl(NEXT) }
            assertEquals(OLD, KeyValueServerUrlProvider(kv).currentHttpUrlString())
            assertEquals("fresh-token", settings.downloadToken.first())
            assertEquals("fresh-cookie", cookies.load())

            val reloaded = open()
            val recovered = SettingsRepository(prefs, reloaded, reloaded::verifyServerCredentials)
            val recoveredCookies = KeyValueCookieStore(reloaded)
            assertEquals(NEXT, recovered.pendingServerSwitch.first())
            assertEquals(OLD, recovered.serverUrl.first())
            assertNull(recovered.downloadToken.first())
            assertFailsWith<IOException> { recoveredCookies.load() }

            fs.failMove = false
            keychain.failUpdate = false
            recovered.clearDownloadTokenForServerSwitch()
            assertFalse(record().hasCredentials) // replay revoked both before any new URL commit
            recoveredCookies.save(null)
            recovered.setServerUrl(NEXT)
            recovered.verifyServerCredentials()
            recovered.setPendingServerSwitch(null)
            assertEquals(serverSwitchKey(NEXT), record().deploymentKey)
            assertNull(prefs.data.first()[SettingsRepository.KEY_DOWNLOAD_TOKEN])
            assertNull(recovered.pendingServerSwitch.first())

            defaults.setObject("stale-again", forKey = IOS_TOKEN_KEY)
            disk.write(staged) { writeUtf8("uncommitted-cookie") }
            val reopened = open()
            reopened.verifyServerCredentials()
            assertNull(reopened.getString(IOS_TOKEN_KEY))
            assertNull(KeyValueCookieStore(reopened).load())
            assertEquals(NEXT, KeyValueServerUrlProvider(reopened).currentHttpUrlString())
            assertClean()
        }
    }

    @Test
    fun `iOS jar keeps gate closed until Keychain hydrate succeeds then explicit clear survives cold start`() {
        withFixture {
            val origin = checkNotNull(HttpOrigin.of("https", "server.test", 443))
            val loggedIn = SessionCookies(KeyValueCookieStore(openVerified(OLD))) { 0L }
            loggedIn.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "fresh", Long.MAX_VALUE)))
            val kv = open()
            val sessions = SessionCookies(KeyValueCookieStore(kv), { 0L }, initiallyReady = false)
            val jar = SessionCookieJar(sessions)
            keychain.failRead = true
            jar.beginServerSwitch()
            assertFailsWith<IOException> { kv.verifyServerCredentials() }
            assertFailsWith<IOException> { jar.finishServerSwitch() }
            assertNull(sessions.generation())
            assertTrue(sessions.cookiesForRequest(origin, "/").isEmpty())

            keychain.failRead = false
            kv.verifyServerCredentials()
            jar.finishServerSwitch()
            assertEquals("fresh", sessions.cookiesForRequest(origin, "/").single().value)
            keychain.failUpdate = true
            assertFailsWith<IOException> { jar.clear() }
            assertTrue(sessions.cookiesForRequest(origin, "/").isEmpty())
            keychain.failUpdate = false
            jar.clear()
            defaults.setObject("old-plaintext", forKey = IOS_COOKIE_KEY)
            assertNull(open().also { it.verifyServerCredentials() }.getString(IOS_COOKIE_KEY))
        }
    }

    @Test
    fun `matching normalized deployment preserves both fields and writes do not replace each other`() = runTest {
        withFixture {
            val kv = openVerified(OLD)
            val prefs = FakePrefsDataStore()
            val settings = SettingsRepository(prefs, kv, kv::verifyServerCredentials)
            val sessions = SessionCookies(KeyValueCookieStore(kv), { 0L }, initiallyReady = false)
            val jar = SessionCookieJar(sessions)
            val origin = checkNotNull(HttpOrigin.of("https", "server.test", 443))
            jar.finishServerSwitch()
            sessions.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "one", Long.MAX_VALUE)))
            settings.setDownloadToken("token")
            assertEquals("one", sessions.cookiesForRequest(origin, "/old").single().value)
            sessions.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "two", Long.MAX_VALUE)))
            assertEquals("token", record().downloadToken)

            val generation = sessions.generation()
            jar.beginServerSwitch()
            settings.setServerUrl("https://SERVER.test:443/old")
            settings.verifyServerCredentials()
            jar.finishServerSwitch()
            sessions.saveResponseCookies(origin, listOf(SessionCookie("ms_session", "stale", Long.MAX_VALUE)), generation)
            assertEquals("two", sessions.cookiesForRequest(origin, "/old").single().value)
            assertEquals("token", settings.downloadToken.first())
            assertEquals(serverSwitchKey(OLD), record().deploymentKey)
        }
    }

    @Test
    fun `same origin different final base or legacy unbound record is atomically cleared before gate opens`() = runTest {
        for (binding in listOf(serverSwitchKey(OLD), null)) withFixture {
            // A separate settings source supplies the final URL; an origin match proves nothing.
            disk.write(file) { writeUtf8("""{"credentials_keychain_version":"1"}""") }
            val old = IosCredentialRecord(1, "old-cookie", "old-token", binding).encode()
            keychain.payload = old
            val kv = open()
            val prefs = FakePrefsDataStore(preferencesOf(SettingsRepository.KEY_SERVER_URL to NEXT))
            val settings = SettingsRepository(prefs, kv, kv::verifyServerCredentials)
            val sessions = SessionCookies(KeyValueCookieStore(kv), { 0L }, initiallyReady = false)
            val jar = SessionCookieJar(sessions)
            settings.migrateLegacyServerSettings()
            assertEquals(NEXT, settings.serverUrl.first())
            assertEquals(old, keychain.payload)
            assertNull(settings.downloadToken.first())
            keychain.failUpdate = true
            assertFailsWith<IOException> { settings.verifyServerCredentials() }
            assertFailsWith<IOException> { jar.finishServerSwitch() }
            assertNull(sessions.generation())
            assertEquals(old, keychain.payload)

            keychain.failUpdate = false
            settings.verifyServerCredentials()
            assertEquals(1, keychain.updates)
            assertEquals(serverSwitchKey(NEXT), record().deploymentKey)
            assertFalse(record().hasCredentials)
            assertNull(sessions.generation())
            jar.finishServerSwitch()
            assertNotNull(sessions.generation())
            settings.setDownloadToken("new-token")
            assertEquals("new-token", open().also { it.verifyServerCredentials() }.getString(IOS_TOKEN_KEY))
        }
    }

    @Test
    fun `empty initialization does not bind until URL is committed and survives a failed first bind`() {
        withFixture {
            val kv = open()
            kv.verifyServerCredentials()
            assertNull(record().deploymentKey)
            assertFalse(record().hasCredentials)
            assertFailsWith<IOException> { kv.setString(IOS_TOKEN_KEY, "no-server") }
            kv.setString("server_url", NEXT)
            assertFailsWith<IOException> { KeyValueCookieStore(kv).load() }
            keychain.failUpdate = true
            assertFailsWith<IOException> { kv.verifyServerCredentials() }
            assertNull(record().deploymentKey)
            keychain.failUpdate = false
            kv.verifyServerCredentials()
            assertEquals(serverSwitchKey(NEXT), record().deploymentKey)
            assertFalse(record().hasCredentials)
        }
    }

    @Test
    fun `bad cookie inside verified record retries durable removal without changing token`() {
        withFixture {
            val kv = openVerified(OLD)
            kv.setString(IOS_TOKEN_KEY, "fresh-token")
            kv.setString(IOS_COOKIE_KEY, "not-cookie-json")
            val reopened = open()
            val sessions = SessionCookies(KeyValueCookieStore(reopened), { 0L }, initiallyReady = false)
            val jar = SessionCookieJar(sessions)
            reopened.verifyServerCredentials()
            keychain.failUpdate = true
            assertFailsWith<IOException> { jar.finishServerSwitch() }
            assertNull(sessions.generation())
            assertEquals("not-cookie-json", record().sessionCookies)
            assertEquals("fresh-token", record().downloadToken)

            keychain.failUpdate = false
            reopened.verifyServerCredentials()
            jar.finishServerSwitch()
            assertNotNull(sessions.generation())
            assertNull(record().sessionCookies)
            assertEquals("fresh-token", record().downloadToken)
            assertEquals(serverSwitchKey(OLD), record().deploymentKey)
        }
    }

    @Test
    fun `appearance flows on the same repository yield persisted values on recollection after read failure`() = runTest {
        withFixture {
            val prefs = FakePrefsDataStore(preferencesOf(
                SettingsRepository.KEY_THEME_MODE to "dark",
                SettingsRepository.KEY_THEME_ID to "pack:qq12345",
                SettingsRepository.KEY_PIXEL_SCANLINES to false,
                SettingsRepository.KEY_PIXEL_DITHER to true,
            ))
            var locked = true
            val dataStore = object : DataStore<Preferences> by prefs {
                override val data = prefs.data.onStart { if (locked) throw IOException("injected read failure") }
            }
            val settings = SettingsRepository(dataStore, open())
            assertEquals(SettingsRepository.DEFAULT_THEME_MODE, settings.themeMode.first())
            assertEquals(SettingsRepository.DEFAULT_THEME_ID, settings.themeId.first())
            assertEquals(SettingsRepository.DEFAULT_PIXEL_SCANLINES, settings.pixelScanlines.first())
            assertEquals(SettingsRepository.DEFAULT_PIXEL_DITHER, settings.pixelDither.first())
            locked = false
            assertEquals("dark", settings.themeMode.first())
            assertEquals("pack:qq12345", settings.themeId.first())
            assertFalse(settings.pixelScanlines.first())
            assertTrue(settings.pixelDither.first())
            val modes = mutableListOf<String>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) { settings.themeMode.take(2).toList(modes) }
            settings.setThemeMode("light")
            collector.join()
            assertEquals(listOf("dark", "light"), modes)
        }
    }

    @Test
    fun `DataStore stage cleanup retries and does not modify authoritative file or siblings`() {
        withFixture {
            val path = dir / "settings.preferences_pb"
            val stage = dir / "settings.preferences_pb.tmp"
            val other = dir / "other.tmp"
            for (item in listOf(path, stage, other)) disk.write(item) { writeUtf8(item.name) }
            fs.failDelete = stage
            assertFailsWith<IOException> { deleteLegacySettingsStage(fs, path) }
            assertTrue(disk.exists(stage))
            fs.failDelete = null
            deleteLegacySettingsStage(fs, path)
            assertFalse(disk.exists(stage))
            assertEquals(path.name, disk.read(path) { readUtf8() })
            assertEquals(other.name, disk.read(other) { readUtf8() })
        }
    }

    private inline fun withFixture(test: Fixture.() -> Unit) {
        val fixture = Fixture()
        try {
            fixture.test()
        } finally {
            fixture.defaults.removePersistentDomainForName(fixture.suite)
            fixture.disk.deleteRecursively(fixture.dir)
        }
    }

    private class Fixture {
        val suite = "meowsync-kv-${NSUUID().UUIDString}"
        val dir = NSTemporaryDirectory().toPath() / suite
        val file = dir / "settings-kv.json"
        val staged = dir / "settings-kv.json.tmp"
        val defaults = checkNotNull(NSUserDefaults(suiteName = suite))
        val disk = FileSystem.SYSTEM
        val fs = FailingFileSystem(disk)
        val keychain = FakeKeychain()

        init { disk.createDirectories(dir) }

        fun open() = KeyValueStore(defaults, file, fs, keychain, suite)

        fun openVerified(url: String) = open().also {
            it.setString("server_url", url)
            it.verifyServerCredentials()
        }

        fun record() = IosCredentialRecord.decode(checkNotNull(keychain.payload))

        fun seedLegacy() {
            disk.write(file) {
                writeUtf8("""{"server_url":"$OLD","download_token":"legacy-json","session_cookies":null,"unrelated":"kept","explicit_null":null}""")
            }
            disk.write(staged) { writeUtf8("""{"session_cookies":"legacy-staged"}""") }
            defaults.setObject("legacy-defaults-cookie", forKey = IOS_COOKIE_KEY)
            defaults.setObject("legacy-defaults-token", forKey = IOS_TOKEN_KEY)
            defaults.setObject("defaults-only", forKey = "fallback")
            defaults.setObject("shadowed", forKey = "explicit_null")
        }

        fun assertClean() {
            val saved = disk.read(file) { readUtf8() }
            assertFalse(saved.contains(IOS_TOKEN_KEY))
            assertFalse(saved.contains(IOS_COOKIE_KEY))
            assertFalse(disk.exists(staged))
            assertNull(defaults.stringForKey(IOS_TOKEN_KEY))
            assertNull(defaults.stringForKey(IOS_COOKIE_KEY))
        }
    }

    private class FailingFileSystem(delegate: FileSystem) : ForwardingFileSystem(delegate) {
        var failMove = false
        var failDelete: Path? = null
        override fun atomicMove(source: Path, target: Path) {
            if (failMove) throw IOException("injected replace failure")
            super.atomicMove(source, target)
        }
        override fun delete(path: Path, mustExist: Boolean) {
            if (failDelete == path) throw IOException("injected delete failure")
            super.delete(path, mustExist)
        }
    }

    private class FakeKeychain : IosCredentialKeychain {
        var payload: String? = null
        var concurrentAdd: String? = null
        var failRead = false
        var failAdd = false
        var failUpdate = false
        var adds = 0
        var updates = 0

        override fun load(): String? {
            if (failRead) throw IOException("injected read failure")
            return payload
        }
        override fun add(payload: String): Boolean {
            if (failAdd) throw IOException("injected add failure")
            concurrentAdd?.let { this.payload = it }
            if (this.payload != null) return false
            this.payload = payload
            adds++
            return true
        }
        override fun update(payload: String) {
            if (failUpdate) throw IOException("injected update failure")
            check(this.payload != null)
            this.payload = payload
            updates++
        }
    }

    private companion object {
        const val OLD = "https://server.test/old/"
        const val NEXT = "https://server.test/new/"
    }
}
