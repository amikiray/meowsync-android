package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.playback.testSettingsRepository
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * §9.3 Store 钉测 + §9.4 `theme_id` 读写白名单（`testSettingsRepository`
 * 复用 `core/playback/PlaybackFakes.kt` 的 expect/actual 夹具）。
 */
class ThemePackStoreTest {
    private val fs = FileSystem.SYSTEM
    private lateinit var dir: Path
    private lateinit var themes: Path
    private lateinit var scratch: Path

    @BeforeTest
    fun setup() {
        dir = newTempDir("store")
        themes = dir / "themes"
        scratch = dir / "scratch"
    }

    @AfterTest
    fun teardown() {
        runCatching { fs.deleteRecursively(dir) }
    }

    private fun store(maxPacks: Int = ThemePackStore.MAX_PACKS) =
        ThemePackStore(fs, themes, scratch, maxPacks = maxPacks)

    private fun writePack(bytes: ByteString, name: String = "pack.zip"): Path =
        (dir / name).also { fs.write(it) { write(bytes) } }

    private val fixtureConfig = TestZipBuilder.configTxt(
        "back_color" to "#000000",
        "skin_floor_color" to "#e9e4ef",
        "skin_highlight_color" to "#c498e0",
        "skin_text_main_color" to "#5b3e77",
        "skin_mask_color" to "#1f5b3e77",
    )

    private fun assertOk(r: ThemePackImportResult) =
        assertIs<ThemePackImportResult.Ok>(r, "expected Ok: $r")

    private fun assertErr(r: ThemePackImportResult, error: ThemePackError) {
        val e = assertIs<ThemePackImportResult.Err>(r, "expected Err: $r")
        assertEquals(error, e.error)
    }

    // ── 全链：import → list → load → delete ──

    @Test
    fun `import-list-load-delete 全链`() = runTest {
        val s = store()
        val zipPath = writePack(
            TestZipBuilder.qqPack(
                fixtureConfig,
                mapOf("res/drawable-xhdpi/main_bg.png" to "BG".encodeUtf8()),
            ),
            "10006048.zip",
        )
        val ok = assertOk(s.import(zipPath, "10006048.zip"))
        assertEquals("qq10006048", ok.manifest.packId)
        assertEquals("QQ 皮肤 #10006048", ok.manifest.displayName)
        assertEquals("10006048", ok.manifest.qqPackId)
        assertEquals(15, ok.manifest.colors.size)
        assertEquals("decor/main_bg.png", ok.manifest.decor["main_bg"])

        // 落盘布局核对（§4）：theme.json + config_rule.txt + decor/
        val packDir = themes / "qq10006048"
        assertTrue(fs.exists(packDir / "theme.json"))
        assertTrue(fs.exists(packDir / "config_rule.txt"))
        assertTrue(fs.exists(packDir / "decor" / "main_bg.png"))
        assertEquals(
            fixtureConfig.utf8(),
            fs.read(packDir / "config_rule.txt") { readUtf8() },
        )

        val listed = s.list()
        assertEquals(1, listed.size)
        assertEquals("qq10006048", listed.single().packId)

        val pack = assertNotNull(s.load("qq10006048"))
        assertEquals(Color(0xFF000000), pack.colors.pxBg)
        assertEquals(Color(0xFFE9E4EF), pack.colors.pxSurface)
        assertEquals(Color(0xFFC498E0), pack.colors.pxPrimary)
        assertTrue(pack.isDark && !pack.source.panelIsDark)
        assertTrue(pack.decorPaths["main_bg"]!!.endsWith("main_bg.png"))

        // 同 packId 重导 = 幂等覆盖（§4.1 last-import-wins）不增列
        assertOk(s.import(zipPath, "10006048.zip"))
        assertEquals(1, s.list().size)

        assertTrue(s.delete("qq10006048"))
        assertNull(s.load("qq10006048"))
        assertTrue(s.list().isEmpty())
        assertTrue(!fs.exists(packDir))
    }

    @Test
    fun `load 快照语义 - 不触 config 归档件（D3 钉死）`() = runTest {
        val s = store()
        val zipPath = writePack(TestZipBuilder.qqPack(fixtureConfig), "10006048.zip")
        assertOk(s.import(zipPath, "10006048.zip"))
        // 归档件删/改后 load 仍还原快照（load 只读 theme.json）
        val packDir = themes / "qq10006048"
        fs.delete(packDir / "config_rule.txt")
        val p = assertNotNull(s.load("qq10006048"))
        assertEquals(Color(0xFF5B3E77), p.colors.pxText)
    }

    @Test
    fun `hash 型 packId - 非数字文件名`() = runTest {
        val s = store()
        val zipPath = writePack(TestZipBuilder.qqPack(fixtureConfig), "mytheme.zip")
        val ok = assertOk(s.import(zipPath, "mytheme.zip"))
        assertTrue(ok.manifest.packId.matches(Regex("p[0-9a-f]{12}")))
        assertEquals(null, ok.manifest.qqPackId)
        assertEquals("mytheme", ok.manifest.displayName)
        assertNotNull(s.load(ok.manifest.packId))
    }

    @Test
    fun `PACK_LIMIT - 第 maxPacks+1 个包拒收`() = runTest {
        val s = store(maxPacks = 1)
        assertOk(s.import(writePack(TestZipBuilder.qqPack(fixtureConfig), "a.zip"), "a.zip"))
        // 换色值换字节 → hash packId 必异（同字节=同包 id，幂等覆盖是特性非 bug）
        val cfgB = TestZipBuilder.configTxt(
            "back_color" to "#111111",
            "skin_floor_color" to "#e9e4ef",
            "skin_highlight_color" to "#123456",
        )
        assertErr(
            s.import(writePack(TestZipBuilder.qqPack(cfgB), "b.zip"), "b.zip"),
            ThemePackError.PACK_LIMIT,
        )
        // 同 packId 覆盖导不受额约束
        assertOk(s.import(writePack(TestZipBuilder.qqPack(fixtureConfig), "a.zip"), "a.zip"))
    }

    @Test
    fun `wip 残留清扫 - sweepWip`() = runTest {
        val s = store()
        fs.createDirectories(themes / ".wip-deadbeef")
        fs.write(themes / ".wip-deadbeef" / "theme.json") { writeUtf8("{}") }
        s.sweepWip()
        assertTrue(!fs.exists(themes / ".wip-deadbeef"))
        // 且 import 前置清扫再兜底
        fs.createDirectories(themes / ".wip-残件")
        assertOk(s.import(writePack(TestZipBuilder.qqPack(fixtureConfig), "1.zip"), "1.zip"))
        assertTrue(!fs.exists(themes / ".wip-残件"))
    }

    @Test
    fun `lastLoaded 单元素缓存 - 命中零 IO-覆盖导失效`() = runTest {
        val s = store()
        val zipPath = writePack(TestZipBuilder.qqPack(fixtureConfig), "10006048.zip")
        assertOk(s.import(zipPath, "10006048.zip"))
        val p1 = assertNotNull(s.load("qq10006048"))
        // §8.6 缓存命中证据：把磁盘 manifest 改坏，二次 load 仍返回快照（未回源）
        fs.write(themes / "qq10006048" / "theme.json") { writeUtf8("{corrupt") }
        val p2 = assertNotNull(s.load("qq10006048"))
        assertEquals(Color(0xFF5B3E77), p2.colors.pxText)
        // 覆盖导同 packId（字节不同仍 qq 名恒等）→ 缓存失效回源，load 见新快照
        val cfgB = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_floor_color" to "#102030",
            "skin_highlight_color" to "#c498e0",
        )
        assertOk(s.import(writePack(TestZipBuilder.qqPack(cfgB), "b.zip"), "10006048.zip"))
        val p3 = assertNotNull(s.load("qq10006048"))
        assertEquals(Color(0xFF102030), p3.colors.pxSurface)
        assertEquals(Color(0xFF5B3E77), p1.colors.pxText)
    }

    @Test
    fun `坏件防御 - manifest 损坏 load null 且 list 跳过`() = runTest {
        val s = store()
        fs.createDirectories(themes / "qq99999999")
        fs.write(themes / "qq99999999" / "theme.json") { writeUtf8("{not json") }
        assertTrue(s.list().isEmpty())
        assertNull(s.load("qq99999999"))
        // 色板键缺 → null（§4.2 快照校验）
        fs.write(themes / "qq99999999" / "theme.json") {
            writeUtf8("""{"packId":"qq99999999","displayName":"x","isDark":true,"panelIsDark":false,"colors":{"pxBg":0},"matchedKeyCount":0,"importedAtEpochMs":0,"totalBytes":0}""")
        }
        assertNull(s.load("qq99999999"))
    }

    @Test
    fun `非法 packId 直接防御 - load null-delete false`() = runTest {
        val s = store()
        assertNull(s.load("../etc"))
        assertEquals(false, s.delete("../etc"))
        assertEquals(true, s.delete("qq00000000"))   // 不在即删毕（幂等）
    }

    // ── decor v2：import→load 全链 / 缺件防御 / v1 manifest 兼容 / 覆盖导入 ──

    /** 全键 v2 源件（9 键满配最小集） */
    private fun v2DecorEntries(): Map<String, ByteString> = mapOf(
        "res/drawable-xhdpi/main_bg.png" to "MAIN".encodeUtf8(),
        "res/drawable-xhdpi/player_theme_bg.jpg" to "PLAYER".encodeUtf8(),
        "res/drawable-xhdpi/navigation_bg.9.png" to "NAV9".encodeUtf8(),
        "res/drawable-xhdpi/skin_mini_player_bg.9.png" to "MINI9".encodeUtf8(),
        "res/drawable-hdpi/minibar_album_default.png" to "ALBUM".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_mine_normal.png" to "MINE-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_mine_selected.png" to "MINE-S".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_2_normal.png" to "T2-N".encodeUtf8(),
        "res/drawable-xhdpi/skin_tab_2_selected.png" to "T2-S".encodeUtf8(),
    )

    @Test
    fun `decor v2 全链 - manifest 9 键-落盘规范化名-load 绝对路径`() = runTest {
        val s = store()
        val zipPath = writePack(
            TestZipBuilder.qqPack(fixtureConfig, v2DecorEntries()),
            "10006048.zip",
        )
        val ok = assertOk(s.import(zipPath, "10006048.zip"))

        // manifest decor 键 = decor 键；值 = decor/<规范化文件名>
        val expected = mapOf(
            "main_bg" to "decor/main_bg.png",
            "player_theme_bg" to "decor/player_theme_bg.jpg",
            "nav_bg" to "decor/nav_bg.9.png",
            "mini_player_bg" to "decor/mini_player_bg.9.png",
            "mini_cover" to "decor/mini_cover.png",
            "tab_library_normal" to "decor/tab_library_normal.png",
            "tab_library_selected" to "decor/tab_library_selected.png",
            "tab_archive_normal" to "decor/tab_archive_normal.png",
            "tab_archive_selected" to "decor/tab_archive_selected.png",
        )
        assertEquals(expected, ok.manifest.decor)

        // 落盘文件名逐键核对（.9.png 双后缀保留）
        val packDir = themes / "qq10006048"
        for ((_, rel) in expected) {
            assertTrue(fs.exists(packDir / rel), "missing file: $rel")
        }
        assertEquals("NAV9", fs.read(packDir / "decor" / "nav_bg.9.png") { readUtf8() })

        // load：decorPaths 全键转绝对路径
        val pack = assertNotNull(s.load("qq10006048"))
        assertEquals(expected.keys, pack.decorPaths.keys)
        for ((key, abs) in pack.decorPaths) {
            assertTrue(abs.endsWith(expected.getValue(key).substringAfter('/')))
            assertTrue(fs.exists(abs.toPath()))
        }
    }

    @Test
    fun `decor v2 缺件防御 - 删 selected 键不暴露-normal 键仍在`() = runTest {
        val s = store()
        val zipPath = writePack(
            TestZipBuilder.qqPack(fixtureConfig, v2DecorEntries()),
            "10006048.zip",
        )
        assertOk(s.import(zipPath, "10006048.zip"))
        // 半删：tab_archive_selected 落盘件缺失 → load 过滤不暴露该键
        fs.delete(themes / "qq10006048" / "decor" / "tab_archive_selected.png")
        val pack = assertNotNull(s.load("qq10006048"))
        assertTrue("tab_archive_selected" !in pack.decorPaths)
        assertTrue("tab_archive_normal" in pack.decorPaths)   // 单键在表（装配侧双查再兜）
        assertEquals(8, pack.decorPaths.size)
    }

    @Test
    fun `decor v1 形态 manifest 兼容 - 两键旧包 load 正常-新键缺席`() = runTest {
        val s = store()
        // 手写 v1 manifest（仅 main_bg/player_theme_bg 两键）+ 落盘件
        val packDir = themes / "qq11111111"
        fs.createDirectories(packDir / "decor")
        fs.write(packDir / "decor" / "main_bg.png") { writeUtf8("BG") }
        fs.write(packDir / "decor" / "player_theme_bg.jpg") { writeUtf8("PB") }
        val colorsJson = THEME_PACK_SLOT_NAMES.joinToString(",") { "\"$it\":4278190080" }
        fs.write(packDir / "theme.json") {
            writeUtf8(
                """{"schemaVersion":1,"packId":"qq11111111","displayName":"old",""" +
                    """"isDark":true,"panelIsDark":false,"colors":{$colorsJson},""" +
                    """"decor":{"main_bg":"decor/main_bg.png","player_theme_bg":"decor/player_theme_bg.jpg"},""" +
                    """"matchedKeyCount":14,"skippedAssets":[],"importedAtEpochMs":1,"totalBytes":100}""",
            )
        }
        val pack = assertNotNull(s.load("qq11111111"))
        assertEquals(2, pack.decorPaths.size)
        assertTrue(pack.decorPaths.getValue("main_bg").endsWith("main_bg.png"))
        // 新键缺席 → decorPaths 无键（装配侧回落）；schemaVersion 仍 1
        assertTrue(pack.decorPaths.keys.none { it.startsWith("tab_") || it == "nav_bg" })
        assertEquals(1, pack.source.schemaVersion)
        // list() 同路径兼容
        assertEquals(listOf("qq11111111"), s.list().map { it.packId })
    }

    @Test
    fun `decor 覆盖导入同 packId - 键集随新快照覆盖`() = runTest {
        val s = store()
        // 首导：仅 main_bg（v1 面貌）
        assertOk(
            s.import(
                writePack(
                    TestZipBuilder.qqPack(
                        fixtureConfig,
                        mapOf("res/drawable-xhdpi/main_bg.png" to "BG".encodeUtf8()),
                    ),
                    "a.zip",
                ),
                "10006048.zip",
            ),
        ).also { assertEquals(setOf("main_bg"), it.manifest.decor.keys) }
        // 覆盖导：同 packId（文件名钉 qq10006048）全键 v2 → 快照整棵换
        val ok = assertOk(
            s.import(
                writePack(TestZipBuilder.qqPack(fixtureConfig, v2DecorEntries()), "b.zip"),
                "10006048.zip",
            ),
        )
        assertEquals(9, ok.manifest.decor.size)
        val pack = assertNotNull(s.load("qq10006048"))
        assertEquals(9, pack.decorPaths.size)
        assertTrue("tab_archive_selected" in pack.decorPaths)
        // 旧 decor/main_bg.png 已被新快照同名覆盖；无残留 v1 件
        assertTrue(fs.exists(themes / "qq10006048" / "decor" / "main_bg.png"))
        assertTrue(
            fs.list(themes / "qq10006048" / "decor").map { it.name }.toSet() ==
                ok.manifest.decor.values.map { it.substringAfterLast('/') }.toSet(),
        )
    }

    // ── §5.3/§9.4 theme_id 读写白名单 ──

    @Test
    fun `themeId 默认 pixel-写 pack 值可读回`() = runTest {
        val repo = testSettingsRepository()
        assertEquals("pixel", repo.themeId.first())
        repo.setThemeId("pack:qq10006048")
        assertEquals("pack:qq10006048", repo.themeId.first())
        repo.setThemeId("pack:p0123456789ab")
        assertEquals("pack:p0123456789ab", repo.themeId.first())
        repo.setThemeId("pixel")
        assertEquals("pixel", repo.themeId.first())
    }

    @Test
    fun `themeId 脏值自愈 - 钉形白名单证据（§6-10）`() = runTest {
        for (dirty in listOf("pack:bogus!!", "pack:不存在", "bogus", "pack:QQ10006048", "pack:qq1")) {
            val repo = testSettingsRepository(
                preferencesOf(SettingsRepository.KEY_THEME_ID to dirty),
            )
            assertEquals("pixel", repo.themeId.first(), "dirty=$dirty")
        }
    }

    @Test
    fun `setThemeId 白名单 require - 非法值抛 IAE`() = runTest {
        val repo = testSettingsRepository()
        assertFailsWith<IllegalArgumentException> { repo.setThemeId("pack:bogus!!") }
        assertFailsWith<IllegalArgumentException> { repo.setThemeId("bogus") }
        assertFailsWith<IllegalArgumentException> { repo.setThemeId("pack:qq1") }
    }
}
