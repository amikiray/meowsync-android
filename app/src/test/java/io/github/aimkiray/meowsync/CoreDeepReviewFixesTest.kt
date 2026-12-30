package io.github.aimkiray.meowsync

import android.content.SharedPreferences
import io.github.aimkiray.meowsync.core.data.FakeConnectivityObserver
import io.github.aimkiray.meowsync.core.data.KeyValueStore
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.lyrics.LyricsRepository
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.LyricManualHitResponse
import io.github.aimkiray.meowsync.core.model.ManualLyricHit
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.HttpOrigin
import io.github.aimkiray.meowsync.core.network.InMemoryCookieStore
import io.github.aimkiray.meowsync.core.network.MeowSyncClientConfig
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.network.PingRepository
import io.github.aimkiray.meowsync.core.network.ServerReachability
import io.github.aimkiray.meowsync.core.network.ServerUrlProvider
import io.github.aimkiray.meowsync.core.network.SessionCookie
import io.github.aimkiray.meowsync.core.network.SessionCookies
import io.github.aimkiray.meowsync.core.network.SessionCookiesStorage
import io.github.aimkiray.meowsync.core.network.StartupHydratingCookieStore
import io.github.aimkiray.meowsync.core.network.meowSyncHttpClient
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.themepack.TestZipBuilder
import io.github.aimkiray.meowsync.core.themepack.ThemePackError
import io.github.aimkiray.meowsync.core.themepack.ThemePackParseResult
import io.github.aimkiray.meowsync.core.themepack.ThemePackParser
import io.github.aimkiray.meowsync.core.themepack.openZipFileSystem
import io.github.aimkiray.meowsync.core.util.JsonUtil
import io.github.aimkiray.meowsync.feature.MapDataStore
import io.github.aimkiray.meowsync.feature.MapSharedPreferences
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CoreDeepReviewFixesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ── #11-1: ThemePackParser ZIP64 EOCD Locator fail-closed & EOCD/CD bounds ──

    @Test
    fun `ThemePackParser rejects ZIP64 EOCD Locator parser differential in outer and inner zip`() {
        val fs = FileSystem.SYSTEM
        val scratch = tmp.newFolder("scratch-zip64").toOkioPath()
        val craftedBytes = buildZip64DifferentialArchive()

        // Sanity check: Okio's openZip really does follow the ZIP64 locator and read the hidden CD.
        val outerPath = writeZip(craftedBytes, "zip64-outer.zip")
        val okioFs = openZipFileSystem(fs, outerPath)
        assertNotNull(okioFs.metadataOrNull("/hidden-zip64.txt".toPath()))

        val outerResult = ThemePackParser.parse(fs, outerPath, scratch, "zip64-outer.zip")
        assertTrue("Expected Err(NOT_ZIP), got $outerResult", outerResult is ThemePackParseResult.Err)
        assertEquals(ThemePackError.NOT_ZIP, (outerResult as ThemePackParseResult.Err).error)

        // Same defense must apply to nested skin.zip.
        val nestedBytes = TestZipBuilder.zip("skin.zip" to craftedBytes)
        val nestedPath = writeZip(nestedBytes, "zip64-nested.zip")
        val nestedResult = ThemePackParser.parse(fs, nestedPath, scratch, "zip64-nested.zip")
        assertTrue("Expected Err(NOT_ZIP), got $nestedResult", nestedResult is ThemePackParseResult.Err)
        assertEquals(ThemePackError.NOT_ZIP, (nestedResult as ThemePackParseResult.Err).error)
    }

    @Test
    fun `ThemePackParser rejects spanned disk, CD out of bounds, truncated CD size, and EOCD-in-comment differential`() {
        val fs = FileSystem.SYSTEM
        val scratch = tmp.newFolder("scratch-eocd").toOkioPath()
        val validCfg = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_text_main_color" to "#5b3e77",
        )
        val baseZip = TestZipBuilder.zip("config_rule.txt" to validCfg).toByteArray()
        val eocdPos = baseZip.size - 22

        // 1. Spanned disk number != 0
        val spannedDisk = baseZip.copyOf().apply {
            this[eocdPos + 4] = 1
        }
        assertNotZip(fs, scratch, spannedDisk, "spanned-disk.zip")

        // 2. Central directory disk != 0
        val spannedCdDisk = baseZip.copyOf().apply {
            this[eocdPos + 6] = 1
        }
        assertNotZip(fs, scratch, spannedCdDisk, "spanned-cd-disk.zip")

        // 3. entriesOnDisk != totalEntries
        val mismatchedEntries = baseZip.copyOf().apply {
            this[eocdPos + 8] = 0
        }
        assertNotZip(fs, scratch, mismatchedEntries, "entries-mismatch.zip")

        // 4. cdOffset + cdSize > eocdFileOffset
        val cdOverlapsEocd = baseZip.copyOf().apply {
            val origCdSize = readLe32(this, eocdPos + 12)
            writeLe32(this, eocdPos + 12, origCdSize + 1)
        }
        assertNotZip(fs, scratch, cdOverlapsEocd, "cd-overlaps-eocd.zip")

        // 5. cdSize truncated smaller than actual entry header bytes
        val cdTruncated = baseZip.copyOf().apply {
            writeLe32(this, eocdPos + 12, 10)
        }
        assertNotZip(fs, scratch, cdTruncated, "cd-truncated.zip")

        // 6. Fake EOCD signature inside outer EOCD comment with trailing byte (Okio locks onto rightmost)
        val fakeEocdInComment = Buffer().apply {
            write(baseZip, 0, eocdPos)
            // Outer EOCD whose comment holds a 22-byte fake EOCD + 1 trailing byte (commentLen = 23)
            write(baseZip, eocdPos, 20)
            le16(23)
            // Embedded fake EOCD with commentLen=0 + 1 trailing byte so i+22+0 != size
            le32(0x06054B50)
            le16(0); le16(0); le16(0); le16(0)
            le32(0); le32(0); le16(0)
            writeByte(0x21)
        }.readByteArray()
        assertNotZip(fs, scratch, fakeEocdInComment, "eocd-in-comment.zip")

        // 7. Valid zip with benign comment still parses Ok
        val withComment = Buffer().apply {
            write(baseZip, 0, eocdPos)
            write(baseZip, eocdPos, 20)
            le16(5)
            writeUtf8("hello")
        }.readByteArray()
        val okPath = writeZip(ByteString.of(*withComment), "valid-comment.zip")
        val okResult = ThemePackParser.parse(fs, okPath, scratch, "valid-comment.zip")
        assertTrue("Expected Ok, got $okResult", okResult is ThemePackParseResult.Ok)
    }

    // ── #11-2: LyricsRepository skips GET /lyric/manual when unreachable & local .lrc has lines ──

    @Test
    fun `LyricsRepository skips manualLyric when server unreachable and local lrc has lines`() = runTest {
        val api = FakeMeowSyncApi()
        val downloads = FakeLocalFileLocator()
        var manualCalls = 0
        api.manualLyricHandler = {
            manualCalls++
            error("manualLyric must not be called when server is unreachable and local .lrc has lines")
        }
        api.neteaseHandler = { name, _ -> error("unexpected neteaseApi($name)") }
        api.externalLyricHandler = { _, _, _, _ -> error("unexpected externalLyric") }
        api.fileArtifactHandler = { _, _, _ -> error("unexpected fileSongArtifact") }

        val neteaseLrc = tmp.newFile("33894312.lrc").apply {
            writeText("[00:01.00]本地晴天\n[00:02.00]第二行")
        }
        val fileLrc = tmp.newFile("file_local1.lrc").apply {
            writeText("[00:03.00]上传本地词")
        }
        downloads.lyricFiles["33894312"] = neteaseLrc
        downloads.lyricFiles["file_local1"] = fileLrc

        val repo = LyricsRepository(
            api = api,
            music = MusicRepository(api, JsonUtil.json),
            downloads = downloads,
            json = JsonUtil.json,
            isServerReachable = { false },
        )

        val neteaseRes = repo.fetch(Track(id = "33894312", name = "晴天"))
        assertTrue(neteaseRes.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, neteaseRes.source)
        assertEquals("本地晴天", neteaseRes.lines.first().text)
        assertEquals("[00:01.00]本地晴天\n[00:02.00]第二行", repo.rawLrc(Track(id = "33894312")))

        val fileRes = repo.fetch(Track(id = "file_local1", name = "本地上传"))
        assertTrue(fileRes.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, fileRes.source)
        assertEquals("上传本地词", fileRes.lines.first().text)

        assertEquals(0, manualCalls)
        assertTrue("Expected zero network calls, got ${api.calls}", api.calls.isEmpty())
    }

    @Test
    fun `LyricsRepository still queries manualLyric when reachable or when local lrc is absent or empty`() = runTest {
        val api = FakeMeowSyncApi()
        val downloads = FakeLocalFileLocator()
        var reachable = true
        api.manualLyricHandler = { id ->
            LyricManualHitResponse(
                code = 200,
                hit = ManualLyricHit(
                    lrc = "[00:05.00]手选覆盖-$id",
                    plain = null,
                    source = "lrclib",
                    extId = "lrclib_$id",
                    synced = true,
                ),
            )
        }
        api.externalLyricHandler = { _, _, _, _ -> ExternalLyricResponse(404) }

        val localFile = tmp.newFile("8801.lrc").apply { writeText("[00:01.00]本地旧词") }
        val blankFile = tmp.newFile("8802.lrc").apply { writeText("   \n  ") }
        downloads.lyricFiles["8801"] = localFile
        downloads.lyricFiles["8802"] = blankFile

        val repo = LyricsRepository(
            api = api,
            music = MusicRepository(api, JsonUtil.json),
            downloads = downloads,
            json = JsonUtil.json,
            isServerReachable = { reachable },
        )

        // Reachable + local .lrc present -> manual override still wins.
        val onlineRes = repo.fetch(Track(id = "8801"))
        assertEquals("手选覆盖-8801", onlineRes.lines.single().text)
        assertEquals("lrclib_8801", onlineRes.ownerId)

        // Unreachable + blank local .lrc -> still falls through to manualLyric / network chain.
        reachable = false
        val blankFallback = repo.fetch(Track(id = "8802"))
        assertEquals("手选覆盖-8802", blankFallback.lines.single().text)

        // Unreachable + no local .lrc -> still queries manualLyric.
        val missingFallback = repo.fetch(Track(id = "8803"))
        assertEquals("手选覆盖-8803", missingFallback.lines.single().text)
    }

    // ── #11-3: SettingsRepository.serverUrl and downloadToken run KV reads off caller Main thread ──

    @Test
    fun `SettingsRepository serverUrl and downloadToken execute KV getString off caller Main thread`() = runBlocking {
        val mainThreadRef = AtomicReference<Thread>()
        val mainExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "settings-main-test").also(mainThreadRef::set)
        }
        try {
            val mainThread = mainExec.submit(Callable { Thread.currentThread() }).get()
            val mainDispatcher = mainExec.asCoroutineDispatcher()

            val backing = MapSharedPreferences().apply {
                edit()
                    .putString("server_url", "https://music.example.com/")
                    .putString("download_token", "secret-tok")
                    .commit()
            }
            val readThreads = mutableMapOf<String, Thread>()
            val recordingPrefs = object : SharedPreferences by backing {
                override fun getString(key: String?, defValue: String?): String? {
                    if (key != null) readThreads[key] = Thread.currentThread()
                    return backing.getString(key, defValue)
                }
            }
            val repo = SettingsRepository(MapDataStore(), KeyValueStore(recordingPrefs))

            val (url, token) = withContext(mainDispatcher) {
                repo.serverUrl.first() to repo.downloadToken.first()
            }
            assertEquals("https://music.example.com/", url)
            assertEquals("secret-tok", token)
            assertNotNull(readThreads["server_url"])
            assertNotNull(readThreads["download_token"])
            assertNotSame("server_url KV read must not run on Main thread", mainThread, readThreads["server_url"])
            assertNotSame("download_token KV read must not run on Main thread", mainThread, readThreads["download_token"])
        } finally {
            mainExec.shutdownNow()
        }
    }

    @Test
    fun `SettingsRepository supports injectable test ioDispatcher for deterministic Flow collection`() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val prefs = MapSharedPreferences()
        val repo = SettingsRepository(MapDataStore(), KeyValueStore(prefs), ioDispatcher)
        val urls = mutableListOf<String>()
        val tokens = mutableListOf<String?>()
        val urlJob = launch(mainDispatcher) { repo.serverUrl.collect { urls += it } }
        val tokJob = launch(mainDispatcher) { repo.downloadToken.collect { tokens += it } }
        advanceUntilIdle()
        assertEquals(listOf(""), urls)
        assertEquals(listOf<String?>(null), tokens)

        repo.setServerUrl("http://192.168.1.10:3101/")
        repo.setDownloadToken("tok-1")
        advanceUntilIdle()
        assertEquals(listOf("", "http://192.168.1.10:3101/"), urls)
        assertEquals(listOf(null, "tok-1"), tokens)
        urlJob.cancel()
        tokJob.cancel()
    }

    // ── #11-4: IPv6 bracket & case normalization in ServerReachability & MeowSyncTransport ──

    @Test
    fun `ServerReachability noteContact and probeOnce normalize IPv6 brackets and host case`() = runBlocking {
        val pingCalls = AtomicInteger(0)
        val failPing = AtomicReference(true)
        val fakePingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                pingCalls.incrementAndGet()
                if (failPing.get()) {
                    throw IOException("simulated unreachable")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val pingRepo = PingRepository(fakePingClient, JsonUtil.json)

        val currentUrl = AtomicReference("http://[fd00::1]:3101/")
        val provider = object : ServerUrlProvider {
            override fun currentHttpUrlString(): String? = currentUrl.get()
        }
        val isFg = MutableStateFlow(true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val reach = ServerReachability(
                pingRepository = { pingRepo },
                serverUrlProvider = provider,
                connectivity = FakeConnectivityObserver(initial = true),
                scope = scope,
                isForeground = isFg,
            )
            // Initial probe fails -> reachable flips false.
            withTimeout(5_000) { reach.reachable.first { !it } }

            // Android OkHttp HttpUrl.host strips IPv6 brackets ("fd00::1" / uppercase "FD00::1").
            reach.noteContact("fd00::1", 3101)
            assertTrue("Bracketless IPv6 noteContact must match [fd00::1]", reach.reachable.value)

            // Fresh contact must suppress /ping when returning to foreground (probeOnce normalization).
            val pingsBeforeResume = pingCalls.get()
            isFg.value = false
            delay(50)
            isFg.value = true
            delay(150)
            assertEquals(
                "Fresh bracketless IPv6 contact must suppress redundant /ping probe",
                pingsBeforeResume,
                pingCalls.get(),
            )

            // Mixed-case hostname normalization (and wrong port still ignored).
            currentUrl.set("https://Music.Example.COM:8443/")
            reach.noteFailure()
            withTimeout(5_000) { reach.reachable.first { !it } }

            reach.noteContact("music.example.com", 9999)
            assertFalse("Wrong port must be ignored", reach.reachable.value)

            reach.noteContact("music.example.com", 8443)
            assertTrue("Case-insensitive hostname noteContact must mark reachable", reach.reachable.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `MeowSyncTransport sameServerAs and sameHost normalize mixed-case and IPv6 hosts`() = runTest {
        val contacts = AtomicInteger(0)
        val failures = AtomicInteger(0)
        val seenAntiCache = mutableListOf<Boolean>()
        var failNext = false
        var base = "https://Music.Example.COM:8443"

        val client = meowSyncHttpClient(
            MockEngine,
            MeowSyncClientConfig(
                baseUrl = { base },
                userAgent = "MeowSync-Test/1.0",
                cookieStorage = SessionCookiesStorage(
                    SessionCookies(InMemoryCookieStore(), { 1_000L }),
                ),
                nowMs = { 42_000L },
                onServerContact = { _, _ -> contacts.incrementAndGet() },
                onServerFailure = { failures.incrementAndGet() },
            ),
        ) {
            engine {
                addHandler { req ->
                    seenAntiCache += (req.url.parameters["_t"] != null)
                    if (failNext) throw IOException("network down")
                    respond("""{"ok":true}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }
        }

        // Mixed-case direct request matches mixed-case configured base.
        client.get("https://music.example.com:8443/playlists")
        assertEquals(listOf(true), seenAntiCache)
        assertEquals(1, contacts.get())

        // IO failure on mixed-case host still records server failure.
        failNext = true
        runCatching { client.get("https://music.example.com:8443/playlists") }
        assertEquals(1, failures.get())

        // IPv6 host with different hex casing matches configured base.
        failNext = false
        base = "http://[FD00::1]:3101"
        client.get("http://[fd00::1]:3101/playlists")
        assertEquals(true, seenAntiCache.last())
        assertEquals(2, contacts.get())

        client.close()
    }

    // ── #11-6: SessionCookies clears startupClearPending on saveResponseCookies & clears cache in finishServerSwitch ──

    @Test
    fun `SessionCookies saveResponseCookies clears startupClearPending so later finishServerSwitch keeps fresh session`() {
        val origin = checkNotNull(HttpOrigin.of("https", "server.test", 443))
        val store = StrictMemoryCookieStore()
        // Seed initial session on Keychain-like StartupHydratingCookieStore.
        SessionCookies(store) { 0L }.saveResponseCookies(
            origin,
            listOf(SessionCookie("ms_session", "old-session", Long.MAX_VALUE, secure = true, path = "/")),
        )
        store.saves = 0

        val sessions = SessionCookies(store, { 0L }, initiallyReady = false)
        sessions.finishServerSwitch()
        assertEquals("old-session", sessions.cookiesForRequest(origin, "/").single().value)

        // Simulate Keychain save failure during SessionManager.notifySessionExpired() / logout().
        store.failSave = true
        assertThrows(IOException::class.java) { sessions.clear() }
        // In-memory cache was cleared, but Keychain still holds old-session and startupClearPending=true.
        assertTrue(sessions.cookiesForRequest(origin, "/").isEmpty())

        // Keychain recovers; user logs in again on the same server.
        store.failSave = false
        sessions.saveResponseCookies(
            origin,
            listOf(SessionCookie("ms_session", "fresh-session", Long.MAX_VALUE, secure = true, path = "/")),
        )
        assertNotNull(store.value)
        assertTrue(store.value!!.contains("fresh-session"))
        assertEquals("fresh-session", sessions.cookiesForRequest(origin, "/").single().value)

        // A later finishServerSwitch() (e.g., saving the same server URL or rolling back a failed mark)
        // must NOT wipe the fresh session from Keychain.
        sessions.finishServerSwitch()
        assertNotNull("Fresh session in Keychain must not be wiped", store.value)
        assertTrue(store.value!!.contains("fresh-session"))
        assertEquals("fresh-session", sessions.cookiesForRequest(origin, "/").single().value)
    }

    @Test
    fun `SessionCookies failed saveResponseCookies keeps startupClearPending and finishServerSwitch clears both store and cache`() {
        val origin = checkNotNull(HttpOrigin.of("https", "server.test", 443))
        val store = StrictMemoryCookieStore()
        SessionCookies(store) { 0L }.saveResponseCookies(
            origin,
            listOf(SessionCookie("ms_session", "revoked-session", Long.MAX_VALUE, secure = true, path = "/")),
        )

        val sessions = SessionCookies(store, { 0L }, initiallyReady = false)
        sessions.finishServerSwitch()

        // Clear fails while Keychain is unavailable -> startupClearPending stays true.
        store.failSave = true
        assertThrows(IOException::class.java) { sessions.clear() }
        // A saveResponseCookies that also fails persist must NOT clear startupClearPending.
        assertThrows(IOException::class.java) {
            sessions.saveResponseCookies(
                origin,
                listOf(SessionCookie("ms_session", "unpersisted", Long.MAX_VALUE, secure = true, path = "/")),
            )
        }

        // Once Keychain recovers, finishServerSwitch() must durably wipe the revoked cookie and leave cache empty.
        store.failSave = false
        sessions.finishServerSwitch()
        assertNull(store.value)
        assertTrue(sessions.cookiesForRequest(origin, "/").isEmpty())
    }

    // ── Helpers ──

    private fun writeZip(bytes: ByteString, name: String): Path {
        val path = tmp.newFile(name).toOkioPath()
        FileSystem.SYSTEM.write(path) { write(bytes) }
        return path
    }

    private fun assertNotZip(fs: FileSystem, scratch: Path, bytes: ByteArray, name: String) {
        val path = writeZip(ByteString.of(*bytes), name)
        val result = ThemePackParser.parse(fs, path, scratch, name)
        assertTrue("$name: expected Err(NOT_ZIP), got $result", result is ThemePackParseResult.Err)
        assertEquals(name, ThemePackError.NOT_ZIP, (result as ThemePackParseResult.Err).error)
    }

    /**
     * Crafts a valid ZIP containing:
     * - Benign 1-entry 32-bit Central Directory (`config_rule.txt`) referenced by the standard EOCD
     *   (without 0xFFFF/0xFFFFFFFF sentinels), PLUS
     * - A separate ZIP64 Central Directory (`hidden-zip64.txt`) + ZIP64 EOCD Record + ZIP64 EOCD Locator
     *   immediately preceding the standard EOCD at `eocdOffset - 20`.
     */
    private fun buildZip64DifferentialArchive(): ByteString {
        val benignName = "config_rule.txt".encodeToByteArray()
        val benignData = TestZipBuilder.configTxt(
            "skin_floor_color" to "#e9e4ef",
            "skin_text_main_color" to "#5b3e77",
        )
        val hiddenName = "hidden-zip64.txt".encodeToByteArray()
        val hiddenData = "secret".encodeUtf8()

        val out = Buffer()
        val benignLocalOff = out.size
        writeLocalEntry(out, benignName, benignData)
        val hiddenLocalOff = out.size
        writeLocalEntry(out, hiddenName, hiddenData)

        val benignCdOff = out.size
        val benignCd = Buffer()
        writeCentralEntry(benignCd, benignName, benignData, benignLocalOff)
        val benignCdSize = benignCd.size
        out.write(benignCd, benignCdSize)

        val zip64CdOff = out.size
        val zip64Cd = Buffer()
        writeCentralEntry(zip64Cd, hiddenName, hiddenData, hiddenLocalOff)
        val zip64CdSize = zip64Cd.size
        out.write(zip64Cd, zip64CdSize)

        // ZIP64 EOCD Record (56 bytes: 4-byte sig + 8-byte remaining size=44 + 44 bytes body)
        val zip64EocdOff = out.size
        out.le32(0x06064B50)
        out.le64(44L)
        out.le16(45); out.le16(45)     // version made by / needed
        out.le32(0); out.le32(0)       // disk / cdDisk
        out.le64(1L); out.le64(1L)     // entriesDisk / entryCount
        out.le64(zip64CdSize)
        out.le64(zip64CdOff)

        // ZIP64 EOCD Locator (20 bytes) immediately before standard EOCD
        out.le32(0x07064B50)
        out.le32(0)                    // disk with ZIP64 EOCD
        out.le64(zip64EocdOff)
        out.le32(1)                    // total disks

        // Standard 32-bit EOCD (non-sentinel fields pointing to the benign 1-entry CD)
        out.le32(0x06054B50)
        out.le16(0); out.le16(0)
        out.le16(1); out.le16(1)
        out.le32(benignCdSize)
        out.le32(benignCdOff)
        out.le16(0)
        return out.readByteString()
    }

    private fun writeLocalEntry(out: Buffer, nameBytes: ByteArray, data: ByteString) {
        val crc = crc32(data)
        out.le32(0x04034B50)
        out.le16(20); out.le16(0); out.le16(0)
        out.le16(0x7C00); out.le16(0x0021)
        out.le32(crc)
        out.le32(data.size.toLong()); out.le32(data.size.toLong())
        out.le16(nameBytes.size); out.le16(0)
        out.write(nameBytes)
        out.write(data)
    }

    private fun writeCentralEntry(out: Buffer, nameBytes: ByteArray, data: ByteString, localOff: Long) {
        val crc = crc32(data)
        out.le32(0x02014B50)
        out.le16(20); out.le16(20); out.le16(0); out.le16(0)
        out.le16(0x7C00); out.le16(0x0021)
        out.le32(crc)
        out.le32(data.size.toLong()); out.le32(data.size.toLong())
        out.le16(nameBytes.size); out.le16(0); out.le16(0)
        out.le16(0); out.le16(0); out.le32(0)
        out.le32(localOff)
        out.write(nameBytes)
    }

    private fun crc32(data: ByteString): Long {
        val c = java.util.zip.CRC32()
        c.update(data.toByteArray())
        return c.value
    }

    private fun Buffer.le16(v: Int) {
        writeByte(v and 0xFF)
        writeByte((v ushr 8) and 0xFF)
    }

    private fun Buffer.le32(v: Long) {
        le16((v and 0xFFFF).toInt())
        le16(((v ushr 16) and 0xFFFF).toInt())
    }

    private fun Buffer.le64(v: Long) {
        le32(v and 0xFFFFFFFFL)
        le32((v ushr 32) and 0xFFFFFFFFL)
    }

    private fun readLe32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    private fun writeLe32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private class StrictMemoryCookieStore : StartupHydratingCookieStore {
        var value: String? = null
        var saves = 0
        var failSave = false
        override fun load(): String? = value
        override fun save(serialized: String?) {
            saves++
            if (failSave) throw IOException("simulated keychain failure")
            value = serialized
        }
    }
}
