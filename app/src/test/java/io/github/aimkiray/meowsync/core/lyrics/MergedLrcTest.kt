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
import org.junit.Assert.assertFalse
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
    fun `parseMergedLrc - 三以上附属行各槽取首个命中 - 落选者作独立行保留`() {
        // extras=[roma1, 译1, roma2, 译2]：translation/romaji 各 firstOrNull
        // 取首；落选附属行（roma2/译2）与主行异文不丢——挂组尾作独立行保
        // 文件序（F2 止损：多译行/双声部不再整行消失）
        val lines = parseMergedLrc(
            "[00:01.00]主词\n[00:01.00]roma1\n[00:01.00]译1" +
                "\n[00:01.00]roma2\n[00:01.00]译2",
        )
        assertEquals(3, lines.size)
        assertEquals("roma1", lines[0].romaji)
        assertEquals("译1", lines[0].translation)
        assertEquals("roma2", lines[1].text)
        assertEquals("译2", lines[2].text)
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
    fun `ApiDownloadPlanResolver - qq lyric 携 trans 合并 - lyric 空不落 trans 主词`() = runTest {
        val api = FakeMeowSyncApi()
        api.neteaseHandler = { name, params ->
            assertEquals("qq/lyric", name)
            assertEquals("m9", params["mid"])
            json("""{"code":200,"lyric":"[00:01.00]主词","trans":"[00:01.00]译文"}""")
        }
        val track = Track(id = "qq_m9", qq = QqMeta(mid = "m9"))
        val a = newResolver(api).lyricsArtifact("qq_m9", track)
        assertEquals("[00:01.00]主词\n[00:01.00]译文", (a as RemoteArtifact.Text).content)

        // lyric 空 → 服务端同口径：trans 不作主词；无 neteaseId 嫁接 →
        // external 兜底（track.name 空白 → external 也不打）→ null
        api.neteaseHandler = { _, _ ->
            json("""{"code":200,"lyric":"","trans":"[00:09.00]译文"}""")
        }
        assertNull(newResolver(api).lyricsArtifact("qq_m9", track))
    }

    // ── F9 边界行为钉死（offset 负钳坍缩 / extras-前置 / 层内平局）──

    @Test
    fun `mergeLrcText - 主词 offset 大于行戳负钳 0 - 层行同钳仍附着`() {
        // 主词 [offset:+20000]：主行 t=max(0,10000-20000)=0；层行缺 offset
        // 继承 20000 同钳 0 → Δ=0 附着（offset 超戳不阻断层附着）
        val merged = mergeLrcText(
            "[offset:+20000]\n[00:10.00]主词",
            "[00:10.00]译文",
        )
        assertEquals("[offset:+20000]\n[00:10.00]主词\n[00:10.00]译文", merged)
        // 读回：parse 对全行同减 20000 → 两行均负钳 0 同戳 → 仍折叠归槽
        val lines = parseMergedLrc(merged)
        assertEquals(1, lines.size)
        assertEquals(0L, lines[0].timeMs)
        assertEquals("译文", lines[0].translation)
    }

    @Test
    fun `parseMergedLrc - extras-前置畸形文件 文件序首行=主行`() {
        // 同戳行组文件序首行恒为主行——「译文在前主词在后」的畸形文件按
        // 文件序取主（主行=译文文，主词文归附属槽），不 swapped 校正
        val lines = parseMergedLrc("[00:01.00]译文\n[00:01.00]主词")
        assertEquals(1, lines.size)
        assertEquals("译文", lines[0].text)
        assertEquals("主词", lines[0].translation)
        assertNull(lines[0].romaji)
    }

    @Test
    fun `mergeLrcText - 层内两等距行绝对距平局取先`() {
        // 主行 t=1000；层行 t=900/t=1100 等距——minByOrNull 与 JS `d < bd`
        // 严进同为「首个最小」取先者。钉死与在线 mergeLyrics `<=` 取后的
        // 反差（落盘合并与屏显合并同曲可产不同贴文——格式取舍记档）
        assertEquals(
            "[00:01.00]主词\n[00:01.00]先",
            mergeLrcText("[00:01.00]主词", "[00:00.90]先\n[00:01.10]后"),
        )
    }

    // ── 新行为：落选 extras 止损 / 字集占比 / 溢出词文 / 元行滤 ──

    @Test
    fun `parseMergedLrc - 落选附属行作独立行保留不丢文本`() {
        // extras 三条全中 CJK 槽——translation 取首条，落选两条作独立行
        // 挂组尾保文件序（双声部/多译行不再整行消失）
        val lines = parseMergedLrc(
            "[00:01.00]主词\n[00:01.00]译1\n[00:01.00]译2\n[00:01.00]译3",
        )
        assertEquals(3, lines.size)
        assertEquals("主词", lines[0].text)
        assertEquals("译1", lines[0].translation)
        assertEquals("译2", lines[1].text)
        assertNull(lines[1].translation)
        assertEquals("译3", lines[2].text)
        assertTrue(lines.all { it.timeMs == 1000L })
        // 对照：同戳两行同文仍弃（独立行保留只救异文附属行）
        assertEquals(
            1,
            parseMergedLrc("[00:01.00]same\n[00:01.00]same").size,
        )
    }

    @Test
    fun `parseMergedLrc - 罗马音行含 CJK 标点不驱逐 CJK 译文`() {
        // 「ni・hon・go」：・(30FB) 命中假名段 cjk=2 < latin=7 → 拉丁占优归
        // romaji；旧「任一命中即 true」会把罗马音误归 translation 并驱逐真译文
        val lines = parseMergedLrc(
            "[00:01.00]日本語\n[00:01.00]ni・hon・go\n[00:01.00]译文",
        )
        assertEquals(1, lines.size)
        assertEquals("日本語", lines[0].text)
        assertEquals("ni・hon・go", lines[0].romaji)
        assertEquals("译文", lines[0].translation)
    }

    @Test
    fun `toLongOrNull 溢出词文不崩溃 - 超界戳按非法处理`() {
        // 分钟位 \d+ 无界：20 位超 Long、18 位内 Long 但乘法溢出——皆按戳
        // 非法跳过，不抛不产出回绕钳 0 的伪行（远端词文不可信）
        val lines = parseMergedLrc(
            "[99999999999999999999:00]x\n[999999999999999999:00]big\n[00:01.00]y",
        )
        assertEquals(1, lines.size)
        assertEquals("y", lines[0].text)
        // mergeLrcText 侧同口径：超界戳行原样透传不改写、不附层行
        assertEquals(
            "[99999999999999999999:00]x\n[00:01.00]主词\n[00:01.00]译文",
            mergeLrcText(
                "[99999999999999999999:00]x\n[00:01.00]主词",
                "[00:01.00]译文",
            ),
        )
    }

    @Test
    fun `neteaseLyricBody - nolyric-uncollected-占位词归空 占位不透 tlyric`() {
        assertEquals(
            "" to "",
            neteaseLyricBody(nolyric = true, uncollected = false, lrc = "[00:01.00]词", tlyric = "x"),
        )
        assertEquals(
            "" to "",
            neteaseLyricBody(nolyric = false, uncollected = true, lrc = "[00:01.00]词", tlyric = "x"),
        )
        // 纯音乐占位 → 归空且不透 tlyric（「纯音乐」的翻译层没有语义）
        assertEquals(
            "" to "",
            neteaseLyricBody(
                nolyric = false, uncollected = false,
                lrc = "[00:00.00]纯音乐，请欣赏", tlyric = "[00:00.00]instrumental",
            ),
        )
        // 正常词 → (lrc, tlyric) 归一非空串
        assertEquals(
            "[00:01.00]词" to "[00:01.00]译",
            neteaseLyricBody(false, false, "[00:01.00]词", "[00:01.00]译"),
        )
        // lrc 缺席/空 → 归空
        assertEquals("" to "", neteaseLyricBody(false, false, null, "x"))
        assertEquals("" to "", neteaseLyricBody(false, false, "", "x"))
    }

    @Test
    fun `isInstrumentalPlaceholder - 整份占位才算 署名行滤除后数行`() {
        assertTrue(isInstrumentalPlaceholder("[00:00.00]纯音乐，请欣赏"))
        assertTrue(isInstrumentalPlaceholder("纯音乐\nInstrumental"))
        assertTrue(isInstrumentalPlaceholder("作词：某某\n纯音乐"))   // 署名行滤除后剩 1 行
        // 正文夹带关键词不算：≥3 行出局、含无关键词行出局、>40 字行出局
        assertFalse(isInstrumentalPlaceholder("纯音乐\n正文\n纯音乐"))
        assertFalse(isInstrumentalPlaceholder("纯音乐\n正文词"))
        assertFalse(isInstrumentalPlaceholder("纯音乐" + "长".repeat(40)))
        assertFalse(isInstrumentalPlaceholder("[00:01.00]正文词"))
    }

    @Test
    fun `plainTextLines - 元行与残留戳行滤除`() {
        // [ti:]/[re:]/[ve:] 元行与残留戳行不再渲染成词；剥行首戳后取字保留
        val lines = plainTextLines(
            "[ti:标题]\n[re:MeowSync lrclib_1]\n[ve:align-llm]\n" +
                "[00:01.00]剥戳行\n[12:34]\n正文行",
        )
        assertEquals(listOf("剥戳行", "正文行"), lines.map { it.text })
        assertTrue(lines.all { it.timeMs == -1L })
    }
}
