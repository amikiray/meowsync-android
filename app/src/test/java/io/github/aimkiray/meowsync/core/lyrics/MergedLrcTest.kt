package io.github.aimkiray.meowsync.core.lyrics

import io.github.aimkiray.meowsync.core.download.ApiDownloadPlanResolver
import io.github.aimkiray.meowsync.core.download.RemoteArtifact
import io.github.aimkiray.meowsync.core.model.QqMeta
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.network.MusicRepository
import io.github.aimkiray.meowsync.core.playback.FakeLocalFileLocator
import io.github.aimkiray.meowsync.core.playback.FakeMeowSyncApi
import io.github.aimkiray.meowsync.core.playback.FakeServerUrlProvider
import io.github.aimkiray.meowsync.core.playback.testArtifactProber
import io.github.aimkiray.meowsync.core.playback.testSettingsRepository
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 合并 LRC 词稿：写（`mergeLrcText` 落盘，与服务端 `mergeLrcLayers` 同形态）
 * 与读（`parseMergedLrc` 同戳行折叠回 translation/romaji 槽）配套钉测——
 * 含 LyricsRepository 本地工件链路与 ApiDownloadPlanResolver 下载落盘产物
 * 的端到端验证。
 */
class MergedLrcTest {

    @get:Rule val tmp = TemporaryFolder()

    // ── mergeLrcText（写：主词 + 附属层 → 合并 LRC）──

    @Test
    fun `mergeLrcText - 译文层落主行后同戳行 - 主行行首戳原样回贴`() {
        val merged = mergeLrcText(
            "[00:01.00]主词\n[00:02.00]第二行",
            "[00:01.10]译文",
        )
        assertEquals("[00:01.00]主词\n[00:01.00]译文\n[00:02.00]第二行", merged)
    }

    @Test
    fun `mergeLrcText - 层无 offset 继承主词 offset`() {
        // 主行 t = 10000-1000 = 9000ms；层行缺 [offset:] 以 mainOff 兜底
        // → 同样减扣 1000 成 9000ms，Δ=0 附着（tagSec 同口径减扣验证）
        val merged = mergeLrcText(
            "[offset:+1000]\n[00:10.00]主词",
            "[00:10.00]译文",
        )
        assertEquals("[offset:+1000]\n[00:10.00]主词\n[00:10.00]译文", merged)
        // 层自带 offset 以自带为准——offset:+800 → 层行 9500ms，Δ=500 恰在
        // 窗外不附着（若误用兜底 1000 则层行落 9300ms、Δ=300 会附着——
        // 自带/兜底之别由本例钉死）
        assertEquals(
            "[offset:+1000]\n[00:10.00]主词",
            mergeLrcText(
                "[offset:+1000]\n[00:10.00]主词",
                "[offset:+800]\n[00:10.30]译文",
            ),
        )
    }

    @Test
    fun `mergeLrcText - 层行超 ±500ms 窗不落盘`() {
        // 恰 500ms 不附着（窗口严格小于）；499ms 仍附着
        assertEquals(
            "[00:10.00]主词",
            mergeLrcText("[00:10.00]主词", "[00:10.50]太远"),
        )
        assertEquals(
            "[00:10.00]主词\n[00:10.00]贴边",
            mergeLrcText("[00:10.00]主词", "[00:10.49]贴边"),
        )
    }

    @Test
    fun `mergeLrcText - 层行与主行同文不重复贴`() {
        assertEquals(
            "[00:01.00]same",
            mergeLrcText("[00:01.00]same", "[00:01.00]same"),
        )
    }

    @Test
    fun `mergeLrcText - 更近同文层行挡住更远异文层行 - 只核最近邻`() {
        // 层内 |Δ| 最小者是 t=9900 同文行（100<200）→ 判同文抑制；t=10200
        // 异文行虽在 ±500ms 窗内也不次近补挂——JS nearestText「只核最近一行」
        assertEquals(
            "[00:10.00]主词",
            mergeLrcText("[00:10.00]主词", "[00:09.90]主词\n[00:10.20]异文"),
        )
        // 对照：撤掉同文挡行，同窗异文行正常附着
        assertEquals(
            "[00:10.00]主词\n[00:10.00]异文",
            mergeLrcText("[00:10.00]主词", "[00:10.20]异文"),
        )
    }

    @Test
    fun `mergeLrcText - 层全空或缺席原文返回`() {
        val lrc = "[ti:标题]\n[00:01.00]主词"
        assertEquals(lrc, mergeLrcText(lrc))
        assertEquals(lrc, mergeLrcText(lrc, null, ""))
        assertEquals(lrc, mergeLrcText(lrc, "无时间戳的译文层"))
    }

    @Test
    fun `mergeLrcText - 无戳行与元行原样透传`() {
        val lrc = "[ti:标题]\n纯文本前奏\n[00:01.00]主词\n尾注无戳行"
        assertEquals(
            "[ti:标题]\n纯文本前奏\n[00:01.00]主词\n[00:01.00]译文\n尾注无戳行",
            mergeLrcText(lrc, "[00:01.00]译文"),
        )
    }

    @Test
    fun `mergeLrcText - 多戳主行只回贴行首戳`() {
        // JS `line.match(/^\[tag\]/)` 同口径：附属行前缀的是行首戳原文，
        // 其余戳留在主行体内不参与回贴
        assertEquals(
            "[00:01.00][00:02.00]重复段落\n[00:01.00]译文",
            mergeLrcText("[00:01.00][00:02.00]重复段落", "[00:01.00]译文"),
        )
    }

    // ── parseMergedLrc（读：合并 LRC → 折叠 LyricLine）──

    @Test
    fun `parseMergedLrc - 纯主词行数不变且无附属槽`() {
        val lines = parseMergedLrc("[00:01.00]一\n[00:02.00]二")
        assertEquals(2, lines.size)
        assertEquals(listOf(1000L, 2000L), lines.map { it.timeMs })
        assertTrue(lines.all { it.translation == null && it.romaji == null })
    }

    @Test
    fun `parseMergedLrc - 主-罗马音-译文三同戳行折叠`() {
        val lines = parseMergedLrc(
            "[00:01.00]主词\n[00:01.00]shu\n[00:01.00]译文\n[00:02.00]次行",
        )
        assertEquals(2, lines.size)
        assertEquals("主词", lines[0].text)
        assertEquals("shu", lines[0].romaji)
        assertEquals("译文", lines[0].translation)
        assertNull(lines[1].translation)
        assertNull(lines[1].romaji)
    }

    @Test
    fun `parseMergedLrc - 附属行序颠倒仍按字集各归对槽`() {
        // 归槽按字集而非文件序——trans 行先于 roma 行落同样各归对槽
        val lines = parseMergedLrc(
            "[00:01.00]主词\n[00:01.00]译文\n[00:01.00]shu",
        )
        assertEquals(1, lines.size)
        assertEquals("主词", lines[0].text)
        assertEquals("译文", lines[0].translation)
        assertEquals("shu", lines[0].romaji)
    }

    @Test
    fun `parseMergedLrc - 三以上附属行各槽取首个命中 - 余丢弃`() {
        // extras=[roma1, 译1, roma2, 译2]：translation/romaji 各 firstOrNull
        // 取首，槽位外剩余附属行丢弃不另生行
        val lines = parseMergedLrc(
            "[00:01.00]主词\n[00:01.00]roma1\n[00:01.00]译1" +
                "\n[00:01.00]roma2\n[00:01.00]译2",
        )
        assertEquals(1, lines.size)
        assertEquals("roma1", lines[0].romaji)
        assertEquals("译1", lines[0].translation)
    }

    @Test
    fun `parseMergedLrc - 主-译文对归 translation`() {
        val lines = parseMergedLrc("[00:01.00]主词\n[00:01.00]译文行")
        assertEquals(1, lines.size)
        assertEquals("译文行", lines[0].translation)
        assertNull(lines[0].romaji)
    }

    @Test
    fun `parseMergedLrc - 主-拉丁附属归 romaji 而非 translation`() {
        val lines = parseMergedLrc("[00:01.00]日本語\n[00:01.00]nihongo")
        assertEquals(1, lines.size)
        assertEquals("nihongo", lines[0].romaji)
        assertNull(lines[0].translation)
    }

    @Test
    fun `parseMergedLrc - 附属行与主同文丢弃`() {
        val lines = parseMergedLrc("[00:01.00]same\n[00:01.00]same")
        assertEquals(1, lines.size)
        assertNull(lines[0].translation)
        assertNull(lines[0].romaji)
    }

    @Test
    fun `parseMergedLrc - 两组同戳各自折叠 - 异戳行不作附属`() {
        val lines = parseMergedLrc(
            "[00:01.00]主1\n[00:01.00]译1\n[00:02.00]主2\n[00:02.00]译2\n[00:05.00]远译",
        )
        assertEquals(3, lines.size)
        assertEquals("译1", lines[0].translation)
        assertEquals("译2", lines[1].translation)
        // 异戳行自身是主行——不并入邻组
        assertEquals("远译", lines[2].text)
        assertNull(lines[2].translation)
    }

    @Test
    fun `parseMergedLrc - 工件全局 offset 统一减扣 - 同戳附属行仍折叠`() {
        // 主词含 [offset:500]、层行继承主 offset 减扣后与主行同戳落盘；
        // 工件 parse 时 offset 对全行统一减扣，同戳关系保持 → 仍正确折叠
        val merged = mergeLrcText(
            "[offset:500]\n[00:10.00]主词",
            "[00:10.00]译文",
        )
        assertEquals("[offset:500]\n[00:10.00]主词\n[00:10.00]译文", merged)
        val lines = parseMergedLrc(merged)
        assertEquals(1, lines.size)
        assertEquals(9500L, lines[0].timeMs)
        assertEquals("译文", lines[0].translation)
    }

    @Test
    fun `parseMergedLrc - 空输入与纯文本归空表 - 调用方兜底 plainTextLines`() {
        assertTrue(parseMergedLrc(null).isEmpty())
        assertTrue(parseMergedLrc("").isEmpty())
        assertTrue(parseMergedLrc("无时间戳词稿").isEmpty())
    }

    // ── 链路端到端：本地工件折叠 + 下载侧落盘产物 ──

    @Test
    fun `LyricsRepository - 本地合并 lrc 工件折叠成双语行而非独立行`() = runTest {
        val api = FakeMeowSyncApi()
        api.neteaseHandler = { name, _ -> error("unexpected $name") }
        val downloads = FakeLocalFileLocator()
        val repo = LyricsRepository(api, MusicRepository(api, JsonUtil.json), downloads, JsonUtil.json)
        val f = tmp.newFile("33894312.lrc").apply {
            writeText("[00:01.00]主词\n[00:01.00]shu\n[00:01.00]译文行\n[00:02.00]次行")
        }
        downloads.lyricFiles["33894312"] = f
        val r = repo.fetch(Track(id = "33894312"))
        assertTrue(r.synced)
        assertEquals(LyricsRepository.SOURCE_LOCAL, r.source)
        assertEquals(2, r.lines.size)
        assertEquals("主词", r.lines[0].text)
        assertEquals("shu", r.lines[0].romaji)
        assertEquals("译文行", r.lines[0].translation)
        assertEquals("次行", r.lines[1].text)
    }

    private fun json(text: String): JsonObject =
        JsonUtil.json.parseToJsonElement(text) as JsonObject

    private fun newResolver(api: FakeMeowSyncApi): ApiDownloadPlanResolver {
        val provider = FakeServerUrlProvider("http://srv.local/")
        return ApiDownloadPlanResolver(
            api = api,
            music = MusicRepository(api, JsonUtil.json),
            serverUrlProvider = provider,
            settings = testSettingsRepository(),
            json = JsonUtil.json,
            prober = testArtifactProber(api, provider),
        )
    }

    @Test
    fun `ApiDownloadPlanResolver - 网易 lyric 携 romalrc-tlyric 落合并 LRC`() = runTest {
        val api = FakeMeowSyncApi()
        api.neteaseHandler = { name, _ ->
            assertEquals("lyric", name)
            json(
                """{"code":200,"lrc":{"lyric":"[00:01.00]主词"},""" +
                    """"romalrc":{"lyric":"[00:01.00]shu"},""" +
                    """"tlyric":{"lyric":"[00:01.10]译文"}}""",
            )
        }
        val a = newResolver(api).lyricsArtifact("33894312", null)
        // 层序 [roma, trans]——与服务端 mergeLrcLayers(lrc, roma, trans) 同序
        assertEquals(
            "[00:01.00]主词\n[00:01.00]shu\n[00:01.00]译文",
            (a as RemoteArtifact.Text).content,
        )
    }

    @Test
    fun `ApiDownloadPlanResolver - qq lyric 携 trans 合并 - lyric 空回退 trans 原文`() = runTest {
        val api = FakeMeowSyncApi()
        api.neteaseHandler = { name, params ->
            assertEquals("qq/lyric", name)
            assertEquals("m9", params["mid"])
            json("""{"code":200,"lyric":"[00:01.00]主词","trans":"[00:01.00]译文"}""")
        }
        val track = Track(id = "qq_m9", qq = QqMeta(mid = "m9"))
        val a = newResolver(api).lyricsArtifact("qq_m9", track)
        assertEquals("[00:01.00]主词\n[00:01.00]译文", (a as RemoteArtifact.Text).content)

        // lyric 空 → 维持旧兜底 trans 原文
        api.neteaseHandler = { _, _ ->
            json("""{"code":200,"lyric":"","trans":"[00:09.00]译文"}""")
        }
        val b = newResolver(api).lyricsArtifact("qq_m9", track)
        assertEquals("[00:09.00]译文", (b as RemoteArtifact.Text).content)
    }
}
