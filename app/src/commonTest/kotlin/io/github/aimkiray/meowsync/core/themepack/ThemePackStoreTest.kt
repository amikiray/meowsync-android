package io.github.aimkiray.meowsync.core.themepack

import androidx.compose.ui.graphics.Color
import androidx.datastore.preferences.core.preferencesOf
import io.github.aimkiray.meowsync.core.data.SettingsRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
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
        assertEquals(Color(0xFFE9E4EF), pack.colors.pxBg)       // v3 §1：floor 优先
        assertEquals(Color(0xFFE9E4EF), pack.colors.pxSurface)
        assertEquals(Color(0xFFC498E0), pack.colors.pxPrimary)
        assertTrue(!pack.isDark && !pack.source.panelIsDark)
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
    fun `PACK_LIMIT - 第 maxPacks＋1 个包拒收`() = runTest {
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
    fun `lastLoaded 回填竞态 - 窗口内覆盖导不回填旧快照（S2 钉死）`() = runTest {
        // 评审 S2：load「读盘 → 回填缓存」窗口内插进覆盖导（atomicMove +
        // 清缓存）时，旧码无同步会把窗口前读到的旧快照回填进 lastLoaded，
        // 陈旧快照服务至进程重启。探针在回填前一刻注入覆盖导，钉死窗口序。
        val s = store()
        // A 色快照（pxSurface #102030）首导；B 覆盖件备好同 packId
        //（fileNameHint 同 "10006048.zip" → qq10006048，色值不同内容覆盖）
        val cfgA = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_floor_color" to "#102030",
            "skin_highlight_color" to "#c498e0",
        )
        assertOk(s.import(writePack(TestZipBuilder.qqPack(cfgA), "a.zip"), "10006048.zip"))
        val zipB = writePack(TestZipBuilder.qqPack(fixtureConfig), "b.zip")
        s.beforeCacheStoreProbe = { assertOk(s.import(zipB, "10006048.zip")) }
        try {
            // 本帧读到 A 是合法的（读盘时盘上仍是 A）——钉的是它不得入缓存
            val p1 = assertNotNull(s.load("qq10006048"))
            assertEquals(Color(0xFF102030), p1.colors.pxSurface)
        } finally {
            s.beforeCacheStoreProbe = null
        }
        // 缓存若持 A → 此处直接回 A 不回源；gen 撞戳弃写后回源拿 B
        val p2 = assertNotNull(s.load("qq10006048"))
        assertEquals(Color(0xFFE9E4EF), p2.colors.pxSurface)
        // 槽内已是 B（命中路径复核戳仍合法，双检不踢掉正常快照）
        val p3 = assertNotNull(s.load("qq10006048"))
        assertEquals(Color(0xFFE9E4EF), p3.colors.pxSurface)
    }

    @Test
    fun `lastLoaded 回填竞态 - 窗口内删包不回填幽灵快照`() = runTest {
        // 同 S2 窗口、失效侧换 delete：读盘后包目录已整棵回收，
        // 旧码回填的快照会让「已删包」继续服务至重启
        val s = store()
        assertOk(s.import(writePack(TestZipBuilder.qqPack(fixtureConfig), "a.zip"), "10006048.zip"))
        s.beforeCacheStoreProbe = { assertTrue(s.delete("qq10006048")) }
        try {
            assertNotNull(s.load("qq10006048"))   // 窗口前读到的快照本帧返回合法
        } finally {
            s.beforeCacheStoreProbe = null
        }
        // 回源 → 目录不在 → null（旧码此处会命中幽灵缓存返回包）
        assertNull(s.load("qq10006048"))
    }

    @Test
    fun `F1 v1 迁移写回竞态 - 窗口内覆盖导不回写旧清单`() = runTest {
        // 评审 F1（中等，既有缺陷）：load 读到 v1 快照后、迁移写回前插同包
        // 覆盖导——旧码迁移直接 atomicMove 把旧色板/decor 写回，覆盖新导入
        // 的清单；下次 load 从盘上读到旧内容（代戳只护内存槽，不能回滚磁盘）。
        // 探针钉在迁移写回前一刻；修复后撞戳只做内存迁移、不落盘。
        val s = store()
        // 盘上先放 v1 旧包（全黑哨兵色板 + 可迁移归档件）——迁移色板 pxSurface=#E9E4EF
        writeV1Pack(
            "qq10006048",
            config = fixtureConfig.utf8(),
            decor = mapOf("main_bg" to "decor/main_bg.png"),
            decorFiles = mapOf("decor/main_bg.png" to "OLD"),
        )
        // 同 packId 新导入件：pxSurface #102030 + 无 decor（与 v1 迁移结果可区分）
        val cfgNew = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_floor_color" to "#102030",
            "skin_highlight_color" to "#c498e0",
        )
        val zipNew = writePack(TestZipBuilder.qqPack(cfgNew), "b.zip")
        s.beforeMigrationWriteProbe = { assertOk(s.import(zipNew, "10006048.zip")) }
        try {
            // 窗口前读到的 v1 快照本帧仍返回（线性化在 import 之前，合法）
            assertNotNull(s.load("qq10006048"))
        } finally {
            s.beforeMigrationWriteProbe = null
        }
        // ① 盘上 theme.json 必须仍是新导入的清单（旧迁移不得覆盖）
        val onDisk = JsonUtil.json.decodeFromString(
            ThemePackManifest.serializer(),
            fs.read(themes / "qq10006048" / "theme.json") { readUtf8() },
        )
        assertEquals(2, onDisk.schemaVersion)
        assertEquals(0xFF102030, onDisk.colors.getValue("pxSurface"))
        assertEquals(emptyMap(), onDisk.decor)          // 旧 decor 键不得写回
        // ② 下一次 load 返回新内容（回源盘上，不被旧快照/旧磁盘内容污染）
        val reloaded = assertNotNull(s.load("qq10006048"))
        assertEquals(Color(0xFF102030), reloaded.colors.pxSurface)
        assertTrue(reloaded.decorPaths.isEmpty())
    }

    @Test
    fun `lastLoaded 命中双检 - 戳已撞槽未清时命中判失回源`() = runTest {
        // 评审 F2：两条回填竞态用例的探针在回填侧（戳检之前）。本用例把探针
        // 钉在失效器「先戳后清」的**戳已 ++、槽未清**间隙：槽仍持旧快照，
        // 但命中侧必须复核槽戳 = 当前戳 → 判失回源（旧码只比 packId，
        // 会在 import 已返回、盘上已是新内容时继续服务旧槽）。
        val s = store()
        val cfgA = TestZipBuilder.configTxt(
            "back_color" to "#000000",
            "skin_floor_color" to "#102030",
            "skin_highlight_color" to "#c498e0",
        )
        assertOk(s.import(writePack(TestZipBuilder.qqPack(cfgA), "a.zip"), "10006048.zip"))
        assertEquals(Color(0xFF102030), assertNotNull(s.load("qq10006048")).colors.pxSurface)
        // 覆盖导 B（pxSurface #E9E4EF）：atomicMove 落盘 → invalidate（戳++ → 探针 → 清槽）
        var observed: ThemePack? = null
        s.afterCacheGenBumpProbe = { observed = s.load("qq10006048") }
        try {
            assertOk(
                s.import(
                    writePack(TestZipBuilder.qqPack(fixtureConfig), "b.zip"),
                    "10006048.zip",
                ),
            )
        } finally {
            s.afterCacheGenBumpProbe = null
        }
        // 探针时刻槽仍在册（未被清）但戳已撞 → 该次 load 判失回源拿 B
        assertEquals(Color(0xFFE9E4EF), assertNotNull(observed).colors.pxSurface)
        // 清槽后同样回源新内容
        assertEquals(Color(0xFFE9E4EF), assertNotNull(s.load("qq10006048")).colors.pxSurface)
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
        //（v3：player_theme_bg.jpg 同件再以 lyrics_bg 键发一份）
        val expected = mapOf(
            "main_bg" to "decor/main_bg.png",
            "player_theme_bg" to "decor/player_theme_bg.jpg",
            "lyrics_bg" to "decor/lyrics_bg.jpg",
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
        assertEquals(9, pack.decorPaths.size)                 // v3：10 键 -1 缺件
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

    // ── §3（visual-v3）schemaVersion 1→2 快照迁移 ──

    /**
     * 手写 v1 快照包（旧哨兵链色板：全黑 15 槽 + isDark/panelIsDark=true）+ 可选归档件。
     * `omitSchemaVersion` 复刻真 v1 落盘形：v1=旧声明默认，被 encodeDefaults=false 吃掉。
     */
    private fun writeV1Pack(
        packId: String,
        config: String?,
        decor: Map<String, String> = emptyMap(),
        decorFiles: Map<String, String> = emptyMap(),
        omitSchemaVersion: Boolean = false,
    ) {
        val packDir = themes / packId
        fs.createDirectories(packDir)
        for ((rel, content) in decorFiles) {
            (packDir / rel).parent?.let { fs.createDirectories(it) }
            fs.write(packDir / rel) { writeUtf8(content) }
        }
        if (config != null) {
            fs.write(packDir / "config_rule.txt") { writeUtf8(config) }
        }
        val colorsJson = THEME_PACK_SLOT_NAMES.joinToString(",") { "\"$it\":4278190080" }
        val decorJson = decor.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }
        fs.write(packDir / "theme.json") {
            writeUtf8(
                (if (omitSchemaVersion) """{"packId":"$packId",""" else """{"schemaVersion":1,"packId":"$packId",""") +
                    """"displayName":"old","isDark":true,"panelIsDark":true,""" +
                    """"colors":{$colorsJson},""" +
                    (if (decorJson.isNotEmpty()) """"decor":{$decorJson},""" else "") +
                    """"matchedKeyCount":14,"skippedAssets":["res/drawable-xhdpi/loser.png"],""" +
                    """"importedAtEpochMs":1,"totalBytes":100}""",
            )
        }
    }

    @Test
    fun `schemaVersion v1 迁移 - 归档 config 重算色板且回写 v2`() = runTest {
        val s = store()
        // §6-6：v1 快照（pxBg 黑哨兵 isDark=true）+ config_rule.txt 归档件
        writeV1Pack(
            "qq10006048",
            config = fixtureConfig.utf8(),
            decor = mapOf("main_bg" to "decor/main_bg.png"),
            decorFiles = mapOf("decor/main_bg.png" to "BG"),
        )
        val pack = assertNotNull(s.load("qq10006048"))
        // 新链色板：floor→pxBg（§1 走查锚 #E9E4EF）、isDark 自愈亮包
        assertEquals(Color(0xFFE9E4EF), pack.colors.pxBg)
        assertEquals(Color(0xFFC498E0), pack.colors.pxPrimary)
        assertTrue(!pack.isDark && !pack.source.panelIsDark)
        assertEquals(2, pack.source.schemaVersion)
        // 其余字段原样保留（decor 不迁移/matchedKeyCount/skippedAssets/packId）
        assertEquals(mapOf("main_bg" to "decor/main_bg.png"), pack.source.decor)
        assertEquals(14, pack.source.matchedKeyCount)
        assertEquals(listOf("res/drawable-xhdpi/loser.png"), pack.source.skippedAssets)
        assertTrue(pack.decorPaths.getValue("main_bg").endsWith("main_bg.png"))
        // best-effort 回写已落地：theme.json 升 v2 且色板/双轴替换
        val written = JsonUtil.json.decodeFromString(
            ThemePackManifest.serializer(),
            fs.read(themes / "qq10006048" / "theme.json") { readUtf8() },
        )
        assertEquals(2, written.schemaVersion)
        assertEquals(0xFFE9E4EF, written.colors.getValue("pxBg"))
        assertTrue(!written.isDark && !written.panelIsDark)

        // 真 v1 落盘形（schemaVersion 键缺席）→ 缺席即 v1 同路径迁移
        writeV1Pack("qq44444444", config = fixtureConfig.utf8(), omitSchemaVersion = true)
        val packNoKey = assertNotNull(s.load("qq44444444"))
        assertEquals(Color(0xFFE9E4EF), packNoKey.colors.pxBg)
        assertEquals(2, packNoKey.source.schemaVersion)
    }

    @Test
    fun `schemaVersion v1 迁移 - 归档件缺席或无可映射键保旧不崩`() = runTest {
        val s = store()
        // §6-6：归档件缺席 → 保旧快照照常装载不退包不崩
        writeV1Pack("qq22222222", config = null)
        val pack = assertNotNull(s.load("qq22222222"))
        assertEquals(Color(0xFF000000), pack.colors.pxBg)
        assertTrue(pack.isDark)
        assertEquals(1, pack.source.schemaVersion)              // 未回写仍 v1

        // 归档件在但无可映射键 → 同口径保旧
        writeV1Pack("qq33333333", config = "theme_type=2\nskin_topbar_bg_color=#00000000\n")
        val pack2 = assertNotNull(s.load("qq33333333"))
        assertEquals(Color(0xFF000000), pack2.colors.pxBg)
        assertEquals(1, pack2.source.schemaVersion)
    }

    @Test
    fun `v1 迁移回写原子化 - mig 暂存件无残留-中断残件交 sweepWip 清扫`() = runTest {
        val s = store()
        writeV1Pack("qq55555555", config = fixtureConfig.utf8())
        val pack = assertNotNull(s.load("qq55555555"))
        assertEquals(2, pack.source.schemaVersion)
        // F1：theme.json.mig-<rand> → atomicMove 已收口——包目录不留暂存残件，
        // theme.json 本身已是完整 v2（原子覆盖，不存在半写窗口）
        assertTrue(
            fs.list(themes / "qq55555555").none { it.name.startsWith("theme.json.mig-") },
        )
        val written = JsonUtil.json.decodeFromString(
            ThemePackManifest.serializer(),
            fs.read(themes / "qq55555555" / "theme.json") { readUtf8() },
        )
        assertEquals(2, written.schemaVersion)
        assertEquals(0xFFE9E4EF, written.colors.getValue("pxBg"))

        // 进程死亡逃逸的 mig 残件（手造）→ sweepWip 同口径清扫
        fs.write(themes / "qq55555555" / "theme.json.mig-deadbeef") { writeUtf8("{}") }
        s.sweepWip()
        assertTrue(!fs.exists(themes / "qq55555555" / "theme.json.mig-deadbeef"))
        // 合法件不被误清：theme.json/config_rule.txt 仍在
        assertTrue(fs.exists(themes / "qq55555555" / "theme.json"))
        assertTrue(fs.exists(themes / "qq55555555" / "config_rule.txt"))
    }

    @Test
    fun `v1 迁移归档件尺寸闸 - 超 64KiB 视作不可迁移保旧`() = runTest {
        val s = store()
        // NIT-8：归档件键可映射但超 MAX_CONFIG_BYTES（§4.3 同解析路径 64KiB
        // 口径）→ 不读全量直接保旧（无闸的旧实现会读完后正常迁移）
        val bigConfig = fixtureConfig.utf8() + "\npad=" + "x".repeat(70 * 1024)
        writeV1Pack("qq66666666", config = bigConfig)
        val pack = assertNotNull(s.load("qq66666666"))
        assertEquals(Color(0xFF000000), pack.colors.pxBg)       // 保旧快照
        assertTrue(pack.isDark)
        assertEquals(1, pack.source.schemaVersion)
        assertTrue(
            // 未触发回写：theme.json 仍是 v1 原文（无 schemaVersion 升 2）
            !fs.read(themes / "qq66666666" / "theme.json") { readUtf8() }
                .contains("\"schemaVersion\":2"),
        )
    }

    @Test
    fun `decor 路径闸 - 手改 manifest 路径穿越与非 decor 前缀键剔除`() = runTest {
        val s = store()
        // NIT-9：手改 manifest 塞恶值——穿越目标真实存在（旧码会按 exists
        // 过滤后照样暴露包外路径）；`decor/../../escape.txt` 形态隔离 `..`
        // 规则（前缀判定单独放行它），`theme.json` 形态隔离前缀规则
        writeV1Pack(
            "qq77777777",
            config = null,
            decor = mapOf(
                "main_bg" to "decor/main_bg.png",
                "evil_escape" to "../escape.txt",
                "evil_nested" to "decor/../../escape.txt",
                "evil_self" to "theme.json",
            ),
            decorFiles = mapOf("decor/main_bg.png" to "BG"),
        )
        fs.write(themes / "escape.txt") { writeUtf8("ESC") }
        val pack = assertNotNull(s.load("qq77777777"))
        assertEquals(setOf("main_bg"), pack.decorPaths.keys)
        assertTrue(pack.decorPaths.getValue("main_bg").endsWith("main_bg.png"))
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
        assertEquals(10, ok.manifest.decor.size)              // v3：+lyrics_bg
        val pack = assertNotNull(s.load("qq10006048"))
        assertEquals(10, pack.decorPaths.size)
        assertTrue("tab_archive_selected" in pack.decorPaths)
        // 旧 decor/main_bg.png 已被新快照同名覆盖；无残留 v1 件
        assertTrue(fs.exists(themes / "qq10006048" / "decor" / "main_bg.png"))
        assertTrue(
            fs.list(themes / "qq10006048" / "decor").map { it.name }.toSet() ==
                ok.manifest.decor.values.map { it.substringAfterLast('/') }.toSet(),
        )
    }

    @Test
    fun `decor v5 指纹闸迁移 - 旧快照公版键剔除-定制键与非闸键保留`() = runTest {
        // §0#8（v5 C-9）载入侧迁移：闸前导入的 manifest 持公版键——落盘件
        // 指纹命中即剔（文件留盘无害）；公版字节挂在非闸键上不剔（键域口径）
        val s = store()
        val generic = "GENERIC-TEMPLATE-BYTES".encodeUtf8()
        writeV1Pack(
            "qq88888888",
            config = null,
            decor = mapOf(
                "main_bg" to "decor/main_bg.png",
                "player_play" to "decor/player_play.png",
                "mini_cover" to "decor/mini_cover.png",
                "nav_bg" to "decor/nav_bg.png",               // 非闸键同字节不剔
            ),
            decorFiles = mapOf(
                "decor/main_bg.png" to "BG",
                "decor/player_play.png" to generic.utf8(),
                "decor/mini_cover.png" to generic.utf8(),
                "decor/nav_bg.png" to generic.utf8(),
            ),
        )
        try {
            ThemePackParser.genericTemplateSha256Override = setOf(generic.sha256().hex())
            val pack = assertNotNull(s.load("qq88888888"))
            assertTrue("player_play" !in pack.decorPaths)      // 闸键命中剔除
            assertTrue("mini_cover" !in pack.decorPaths)       // 键域含它同剔
            assertTrue(pack.decorPaths.getValue("main_bg").endsWith("main_bg.png"))
            assertTrue(pack.decorPaths.getValue("nav_bg").endsWith("nav_bg.png"))
        } finally {
            ThemePackParser.genericTemplateSha256Override = null
        }
        // 对照：指纹表复位后同包重载全键在册（新 store 实例绕开单元素缓存）
        val pack2 = assertNotNull(store().load("qq88888888"))
        assertEquals(4, pack2.decorPaths.size)
        assertTrue("player_play" in pack2.decorPaths)
    }

    // ── v7 npTc 物化/补齐（§5-14..17） ──

    @Test
    fun `npTc 物化全链 - import 后 manifest meta 就位-schemaVersion 不升-load 同值`() = runTest {
        // §5-14：manifest.decorNinePatch["nav_bg"] 就位 + schemaVersion==2；
        // load → pack.decorNinePatch["nav_bg"] 同值
        val s = store()
        val np = TestZipBuilder.pngNinePatch(
            750, 253, intArrayOf(0, 750), intArrayOf(251, 253),
        )
        val ok = assertOk(
            s.import(
                writePack(
                    TestZipBuilder.qqPack(
                        fixtureConfig,
                        mapOf("res/drawable-xhdpi/skin_minibar_bg.9.png" to np),
                    ),
                    "10006048.zip",
                ),
                "10006048.zip",
            ),
        )
        val meta = assertNotNull(ok.manifest.decorNinePatch["nav_bg"])
        assertEquals(750, meta.srcWidth)
        assertEquals(253, meta.srcHeight)
        assertEquals(listOf(0, 750), meta.xDivs)
        assertEquals(listOf(251, 253), meta.yDivs)
        assertEquals(2f, meta.densityScale)
        assertEquals(2, ok.manifest.schemaVersion)              // 不升（缺席即待补齐）
        // 落盘 theme.json 回读——物化快照真实在场
        val written = JsonUtil.json.decodeFromString(
            ThemePackManifest.serializer(),
            fs.read(themes / "qq10006048" / "theme.json") { readUtf8() },
        )
        assertEquals(meta, written.decorNinePatch["nav_bg"])
        // load → pack.decorNinePatch 同值
        val pack = assertNotNull(s.load("qq10006048"))
        assertEquals(meta, pack.decorNinePatch["nav_bg"])
    }

    @Test
    fun `npTc 存量包内存补齐 - 无 meta manifest 读落盘件重导且不回写`() = runTest {
        // §5-15：手写「decor 持 decor/nav_bg.9.png 键、无 decorNinePatch 字段」
        // 形态 + 落盘合成九点件 → load 后 pack.decorNinePatch 就位（补齐侧
        // 密度限定词已丢失 → densityScale 恒 2f）；读回 manifest 仍无
        // decorNinePatch 键（只读补齐钉死）
        val s = store()
        writeV1Pack(
            "qq11112222",
            config = null,
            decor = mapOf("nav_bg" to "decor/nav_bg.9.png"),
        )
        fs.createDirectories(themes / "qq11112222" / "decor")
        fs.write(themes / "qq11112222" / "decor" / "nav_bg.9.png") {
            write(
                TestZipBuilder.pngNinePatch(
                    750, 253, intArrayOf(0, 750), intArrayOf(251, 253),
                ).toByteArray(),
            )
        }
        val pack = assertNotNull(s.load("qq11112222"))
        val meta = assertNotNull(pack.decorNinePatch["nav_bg"])
        assertEquals(750, meta.srcWidth)
        assertEquals(253, meta.srcHeight)
        assertEquals(listOf(0, 750), meta.xDivs)
        assertEquals(listOf(251, 253), meta.yDivs)
        assertEquals(2f, meta.densityScale)                     // 补齐恒 2.0f
        assertTrue("nav_bg" in pack.decorPaths)
        // 只读补齐钉死：theme.json 不被回写（仍无 decorNinePatch 键）
        assertTrue(
            !fs.read(themes / "qq11112222" / "theme.json") { readUtf8() }
                .contains("decorNinePatch"),
        )
    }

    @Test
    fun `npTc 补齐负路径 - 落盘件非 PNG 键缺席不崩-decorPaths 仍暴露`() = runTest {
        // §5-16：落盘 nav_bg.9.png 为非 PNG 字节 → meta 键缺席不崩、
        // decorPaths 仍暴露路径（渲染回落）
        val s = store()
        writeV1Pack(
            "qq33334444",
            config = null,
            decor = mapOf("nav_bg" to "decor/nav_bg.9.png"),
            decorFiles = mapOf("decor/nav_bg.9.png" to "NOTPNG"),
        )
        val pack = assertNotNull(s.load("qq33334444"))
        assertTrue("nav_bg" in pack.decorPaths)
        assertTrue("nav_bg" !in pack.decorNinePatch)
    }

    @Test
    fun `npTc meta 与 decorPaths 一致 - 删 decor 文件后不持死键`() = runTest {
        // §5-17：删 decor 文件后 decorNinePatch 不持死键（键集按存活过滤）
        val s = store()
        assertOk(
            s.import(
                writePack(
                    TestZipBuilder.qqPack(
                        fixtureConfig,
                        mapOf(
                            "res/drawable-xhdpi/skin_minibar_bg.9.png" to
                                TestZipBuilder.pngNinePatch(
                                    750, 253, intArrayOf(0, 750), intArrayOf(251, 253),
                                ),
                        ),
                    ),
                    "10006048.zip",
                ),
                "10006048.zip",
            ),
        )
        fs.delete(themes / "qq10006048" / "decor" / "nav_bg.9.png")
        val pack = assertNotNull(s.load("qq10006048"))
        assertTrue("nav_bg" !in pack.decorPaths)
        assertTrue("nav_bg" !in pack.decorNinePatch)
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
    fun `themeId 脏值自愈 - 钉形白名单证据（S6-10）`() = runTest {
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

    // ── ui_chrome / device_color 读写白名单（iPod chrome v1）──

    @Test
    fun `uiChrome deviceColor 默认 pixel silver - setter 持久化`() = runTest {
        val repo = testSettingsRepository()
        assertEquals("pixel", repo.uiChrome.first())
        assertEquals("silver", repo.deviceColor.first())
        repo.setUiChrome("ipod")
        assertEquals("ipod", repo.uiChrome.first())
        repo.setUiChrome("pixel")
        assertEquals("pixel", repo.uiChrome.first())
        repo.setDeviceColor("black")
        assertEquals("black", repo.deviceColor.first())
        for (special in listOf("u2", "sakura", "black_pink", "red_wheel")) {
            repo.setDeviceColor(special)
            assertEquals(special, repo.deviceColor.first())
        }
        repo.setDeviceColor("silver")
        assertEquals("silver", repo.deviceColor.first())
    }

    @Test
    fun `uiChrome 脏值自愈并修复 backing - 他键不变`() = runTest {
        for (dirty in listOf("Ipod", "IPOD", "classic", "PIXEL")) {
            val repo = testSettingsRepository(
                preferencesOf(
                    SettingsRepository.KEY_UI_CHROME to dirty,
                    SettingsRepository.KEY_DEVICE_COLOR to "black",
                ),
            )
            assertEquals("pixel", repo.uiChrome.first(), "dirty=$dirty")
            assertEquals("black", repo.deviceColor.first(), "dirty=$dirty")
            assertEquals(
                "pixel",
                repo.peekString(SettingsRepository.KEY_UI_CHROME),
                "dirty=$dirty",
            )
        }
    }

    @Test
    fun `deviceColor 脏值自愈并修复 backing - 他键不变`() = runTest {
        for (dirty in listOf("Black", "WHITE", "gold")) {
            val repo = testSettingsRepository(
                preferencesOf(
                    SettingsRepository.KEY_DEVICE_COLOR to dirty,
                    SettingsRepository.KEY_UI_CHROME to "ipod",
                ),
            )
            assertEquals("silver", repo.deviceColor.first(), "dirty=$dirty")
            assertEquals("ipod", repo.uiChrome.first(), "dirty=$dirty")
            assertEquals(
                "silver",
                repo.peekString(SettingsRepository.KEY_DEVICE_COLOR),
                "dirty=$dirty",
            )
        }
    }

    @Test
    fun `setUiChrome setDeviceColor 白名单 require - 非法值抛 IAE 且不改原值`() = runTest {
        val repo = testSettingsRepository()
        repo.setUiChrome("ipod")
        repo.setDeviceColor("black")
        assertFailsWith<IllegalArgumentException> { repo.setUiChrome("Ipod") }
        assertFailsWith<IllegalArgumentException> { repo.setUiChrome("classic") }
        assertFailsWith<IllegalArgumentException> { repo.setDeviceColor("Black") }
        assertFailsWith<IllegalArgumentException> { repo.setDeviceColor("gold") }
        assertEquals("ipod", repo.uiChrome.first())
        assertEquals("black", repo.deviceColor.first())
    }
}
