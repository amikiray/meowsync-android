package io.github.aimkiray.meowsync.core.unlock

import io.github.aimkiray.meowsync.core.model.AiLyricTranslateBody
import io.github.aimkiray.meowsync.core.model.AiLyricTranslateResponse
import io.github.aimkiray.meowsync.core.model.AiStatusResponse
import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.AuthMeResponse
import io.github.aimkiray.meowsync.core.model.AuthStatusResponse
import io.github.aimkiray.meowsync.core.model.AuthUserResponse
import io.github.aimkiray.meowsync.core.model.CredentialsBody
import io.github.aimkiray.meowsync.core.model.ExternalLyricResponse
import io.github.aimkiray.meowsync.core.model.ImportPlaylistBody
import io.github.aimkiray.meowsync.core.model.LyricCandidatesResponse
import io.github.aimkiray.meowsync.core.model.LyricManualHitResponse
import io.github.aimkiray.meowsync.core.model.LyricManualPickBody
import io.github.aimkiray.meowsync.core.model.MatchStateResponse
import io.github.aimkiray.meowsync.core.model.OkResponse
import io.github.aimkiray.meowsync.core.model.QqStatusResponse
import io.github.aimkiray.meowsync.core.model.RetryMatchBody
import io.github.aimkiray.meowsync.core.model.RetryMatchResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistResponse
import io.github.aimkiray.meowsync.core.model.ServerPlaylistsResponse
import io.github.aimkiray.meowsync.core.model.SongDownloadStatusResponse
import io.github.aimkiray.meowsync.core.model.SongMetaBody
import io.github.aimkiray.meowsync.core.model.SongMetaResponse
import io.github.aimkiray.meowsync.core.model.SyncPullResponse
import io.github.aimkiray.meowsync.core.model.SyncPushRequest
import io.github.aimkiray.meowsync.core.model.SyncPushResponse
import io.github.aimkiray.meowsync.core.model.Track
import io.github.aimkiray.meowsync.core.model.UnlockCandidate
import io.github.aimkiray.meowsync.core.model.UnlockCandidatesResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualHit
import io.github.aimkiray.meowsync.core.model.UnlockManualHitResponse
import io.github.aimkiray.meowsync.core.model.UnlockManualPickBody
import io.github.aimkiray.meowsync.core.model.UnlockResolveMediaResponse
import io.github.aimkiray.meowsync.core.model.UnlockSource
import io.github.aimkiray.meowsync.core.model.UnlockSourceError
import io.github.aimkiray.meowsync.core.network.ApiException
import io.github.aimkiray.meowsync.core.network.MeowSyncApi
import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonObject

/**
 * §8.1 仓库层钉测——`UnlockRepository` 读/写口归一 + `unlockKeywordOf`
 * 检索词派生（同包 internal 直测）。fake 用本文件私有 `UnlockFakeApi`
 *（只编程 unlock 四口、其余 `error("unused")`——不依赖 commonTest
 * `PlaybackFakes.kt` 的共享 `FakeMeowSyncApi` 扩面进度）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnlockRepositoryTest {

    // ── §3.2 检索词派生公式钉测 ──

    @Test
    fun `keyword - 多艺人斜杠连接`() {
        val t = Track(
            id = "123",
            name = "千本桜",
            ar = listOf(Artist(name = "初音ミク"), Artist(name = "黒うさP")),
        )
        assertEquals("千本桜 - 初音ミク / 黒うさP", unlockKeywordOf(t))
    }

    @Test
    fun `keyword - 单艺人`() {
        val t = Track(id = "123", name = "歌に形はないけれど", ar = listOf(Artist(name = "doriko")))
        assertEquals("歌に形はないけれど - doriko", unlockKeywordOf(t))
    }

    @Test
    fun `keyword - 空 ar 裸 name`() {
        val t = Track(id = "123", name = "孤曲", ar = emptyList())
        assertEquals("孤曲", unlockKeywordOf(t))
    }

    @Test
    fun `keyword - ar 里空白名与 null 名滤除`() {
        val t = Track(
            id = "123",
            name = "曲",
            ar = listOf(Artist(name = "  "), Artist(name = null), Artist(name = "乙")),
        )
        assertEquals("曲 - 乙", unlockKeywordOf(t))
    }

    @Test
    fun `keyword - artistsText 未知艺术家哨兵不入词`() {
        // ar 全空/全无名 → 展示层哨兵在场，但检索词仍取裸 name
        val t = Track(id = "123", name = "孤曲", ar = listOf(Artist(name = null)))
        assertEquals("未知艺术家", t.artistsText)
        assertEquals("孤曲", unlockKeywordOf(t))
    }

    // ── manualUnlockCandidates（GET /unlock/candidates）──

    @Test
    fun `candidates 成功 - pool 逐字段且 keyword 取服务端回显`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.unlockCandidatesHandler = { id, kw ->
            assertEquals("123", id)
            assertEquals("千本桜 - 初音ミク", kw)
            UnlockCandidatesResponse(
                code = 200,
                keyword = "服务端回显词",
                candidates = listOf(
                    UnlockCandidate(
                        source = "youtube",
                        mediaId = "dQw4w9WgXcQ",
                        title = "t1",
                        owner = "o1",
                        durationSec = 201.5,
                        cover = "https://i.ytimg.com/vi/x/hq.jpg",
                    ),
                    UnlockCandidate(source = "bilibili", mediaId = "BV1xx411c7mD", title = "t2"),
                ),
            )
        }
        val pool = repo.manualUnlockCandidates("123", "千本桜 - 初音ミク")
        assertEquals("服务端回显词", pool?.keyword)
        assertEquals(2, pool?.candidates?.size)
        assertEquals("dQw4w9WgXcQ", pool?.candidates?.get(0)?.mediaId)
        assertEquals(201.5, pool?.candidates?.get(0)?.durationSec)
        assertEquals("BV1xx411c7mD", pool?.candidates?.get(1)?.mediaId)
        assertTrue(pool?.errors.isNullOrEmpty())
    }

    @Test
    fun `candidates keyword 回显缺席 - 回落入参词`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.unlockCandidatesHandler = { _, _ ->
            UnlockCandidatesResponse(code = 200, keyword = null)
        }
        assertEquals("入参词", repo.manualUnlockCandidates("123", "入参词")?.keyword)
    }

    @Test
    fun `candidates 单源故障 - errors 部行原样透出`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.unlockCandidatesHandler = { _, _ ->
            UnlockCandidatesResponse(
                code = 200,
                keyword = "kw",
                candidates = listOf(UnlockCandidate(source = "youtube", mediaId = "dQw4w9WgXcQ")),
                errors = listOf(UnlockSourceError(source = "bilibili", msg = "上游风控")),
            )
        }
        val pool = repo.manualUnlockCandidates("123", "kw")
        // 「整池挂」与「源败部行」须可分：200 响应里 errors 原样透出不归 null
        assertEquals(
            listOf(UnlockSourceError(source = "bilibili", msg = "上游风控")),
            pool?.errors,
        )
        assertEquals(1, pool?.candidates?.size)
    }

    @Test
    fun `candidates 体非 200 与传输异常 - 整池挂归 null`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.unlockCandidatesHandler = { _, _ -> UnlockCandidatesResponse(code = 502) }
        assertNull(repo.manualUnlockCandidates("123", "kw"))
        api.unlockCandidatesHandler = { _, _ -> throw ApiException(502, "双源全灭", httpStatus = 502) }
        assertNull(repo.manualUnlockCandidates("123", "kw"))
        api.unlockCandidatesHandler = { _, _ -> throw IOException("net down") }
        assertNull(repo.manualUnlockCandidates("123", "kw"))
    }

    @Test
    fun `candidates - CancellationException 外抛不吞`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.unlockCandidatesHandler = { _, _ -> throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> {
            repo.manualUnlockCandidates("123", "kw")
        }
    }

    // ── manualUnlockBinding（GET /unlock/manual）──

    @Test
    fun `binding 命中 - hit 逐字段`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val hit0 = UnlockManualHit(
            source = "bilibili",
            mediaId = "BV1xx411c7mD",
            title = "标题",
            owner = "UP主",
            durationSec = 210,
            updatedAt = "2026-10-23 01:02:03",
        )
        api.manualUnlockHandler = { id ->
            assertEquals("123", id)
            UnlockManualHitResponse(code = 200, hit = hit0)
        }
        assertEquals(hit0, repo.manualUnlockBinding("123"))
    }

    @Test
    fun `binding HTTP 404 - 未绑常态归 null`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = {
            throw ApiException(404, "未绑定手选媒体源", httpStatus = 404)
        }
        assertNull(repo.manualUnlockBinding("123"))
    }

    @Test
    fun `binding 体 code 404 - 未绑常态归 null`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = { UnlockManualHitResponse(code = 404) }
        assertNull(repo.manualUnlockBinding("123"))
    }

    @Test
    fun `binding 残行 - source 或 mediaId 缺一空白归 null`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        // 缺一
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit(source = "youtube", mediaId = null))
        }
        assertNull(repo.manualUnlockBinding("123"))
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit(source = null, mediaId = "dQw4w9WgXcQ"))
        }
        assertNull(repo.manualUnlockBinding("123"))
        // 空白（服务端以空串落库的 title/owner 不挡——指针两键才判）
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit(source = "", mediaId = "dQw4w9WgXcQ"))
        }
        assertNull(repo.manualUnlockBinding("123"))
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit(source = "youtube", mediaId = "  "))
        }
        assertNull(repo.manualUnlockBinding("123"))
    }

    @Test
    fun `binding 读故障 - 归 null`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = { throw ApiException(500, "server boom", httpStatus = 500) }
        assertNull(repo.manualUnlockBinding("123"))
        api.manualUnlockHandler = { throw IOException("net down") }
        assertNull(repo.manualUnlockBinding("123"))
        api.manualUnlockHandler = { UnlockManualHitResponse(code = 500) }
        assertNull(repo.manualUnlockBinding("123"))
    }

    @Test
    fun `binding - CancellationException 外抛不吞`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = { throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> { repo.manualUnlockBinding("123") }
    }

    // ── pickManualUnlock（POST /unlock/manual）──

    @Test
    fun `pick 200 - Bound 且 feed 全字段入 body 与事件发射`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val events = collectBindingEvents(repo)
        var captured: UnlockManualPickBody? = null
        api.bindManualUnlockHandler = { body ->
            captured = body
            UnlockManualHitResponse(
                code = 200,
                hit = UnlockManualHit(source = "youtube", mediaId = "dQw4w9WgXcQ", updatedAt = "ts"),
            )
        }
        val res = repo.pickManualUnlock(
            "123",
            UnlockPickFeed(
                source = UnlockSource.YOUTUBE,
                mediaId = "dQw4w9WgXcQ",
                title = "标题",
                owner = "UP",
                durationSec = 200,
            ),
        )
        val bound = assertIs<UnlockWriteResult.Bound>(res)
        assertEquals("dQw4w9WgXcQ", bound.hit?.mediaId)
        // feed→body 映射钉死：id 挂 trackId、source 走 wire 小写、快照键透传
        assertEquals(
            UnlockManualPickBody("123", "youtube", "dQw4w9WgXcQ", "标题", "UP", 200),
            captured,
        )
        runCurrent()
        assertEquals(listOf("123"), events)
    }

    @Test
    fun `pick 200 hit 缺席 - 不挡收口仍 Bound`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val events = collectBindingEvents(repo)
        api.bindManualUnlockHandler = { UnlockManualHitResponse(code = 200, hit = null) }
        val res = repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.BILIBILI, "BV1xx411c7mD"))
        val bound = assertIs<UnlockWriteResult.Bound>(res)
        assertNull(bound.hit)
        runCurrent()
        assertEquals(listOf("123"), events)
    }

    @Test
    fun `pick ApiException 404 - MediaDead 不发射`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val events = collectBindingEvents(repo)
        api.bindManualUnlockHandler = {
            throw ApiException(404, "该媒体源已失效或不可播", httpStatus = 404)
        }
        assertIs<UnlockWriteResult.MediaDead>(
            repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.YOUTUBE, "dQw4w9WgXcQ")),
        )
        // 业务 code 404（httpStatus 非 404 的漂移形）同归 MediaDead
        api.bindManualUnlockHandler = {
            throw ApiException(404, "该媒体源已失效或不可播", httpStatus = 200)
        }
        assertIs<UnlockWriteResult.MediaDead>(
            repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.YOUTUBE, "dQw4w9WgXcQ")),
        )
        runCurrent()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `pick 体 code 404 - MediaDead（200 体漂移防御）`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.bindManualUnlockHandler = { UnlockManualHitResponse(code = 404) }
        assertIs<UnlockWriteResult.MediaDead>(
            repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.YOUTUBE, "dQw4w9WgXcQ")),
        )
    }

    @Test
    fun `pick 429 - RateLimited 不发射`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val events = collectBindingEvents(repo)
        api.bindManualUnlockHandler = {
            throw ApiException(429, "too many", httpStatus = 429, retryAfterMs = 15_000)
        }
        assertIs<UnlockWriteResult.RateLimited>(
            repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.YOUTUBE, "dQw4w9WgXcQ")),
        )
        // 体 code 429 漂移形同判
        api.bindManualUnlockHandler = { UnlockManualHitResponse(code = 429) }
        assertIs<UnlockWriteResult.RateLimited>(
            repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.YOUTUBE, "dQw4w9WgXcQ")),
        )
        runCurrent()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `pick 502 与其余失败 - Failed 带 message`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val events = collectBindingEvents(repo)
        api.bindManualUnlockHandler = {
            throw ApiException(502, "媒体源验证失败", httpStatus = 502)
        }
        val f1 = assertIs<UnlockWriteResult.Failed>(
            repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.YOUTUBE, "dQw4w9WgXcQ")),
        )
        assertEquals("媒体源验证失败", f1.message)
        api.bindManualUnlockHandler = { throw IOException("net down") }
        val f2 = assertIs<UnlockWriteResult.Failed>(
            repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.YOUTUBE, "dQw4w9WgXcQ")),
        )
        assertEquals("net down", f2.message)
        runCurrent()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `pick - CancellationException 外抛不吞`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.bindManualUnlockHandler = { throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> {
            repo.pickManualUnlock("123", UnlockPickFeed(UnlockSource.YOUTUBE, "dQw4w9WgXcQ"))
        }
    }

    // ── unbindManualUnlock（DELETE /unlock/manual）──

    @Test
    fun `unbind 200 - Cleared 且事件发射`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val events = collectBindingEvents(repo)
        api.unbindManualUnlockHandler = { id ->
            assertEquals("123", id)
            OkResponse(200)
        }
        assertIs<UnlockWriteResult.Cleared>(repo.unbindManualUnlock("123"))
        runCurrent()
        assertEquals(listOf("123"), events)
    }

    @Test
    fun `unbind 429 - RateLimited 不发射`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val events = collectBindingEvents(repo)
        api.unbindManualUnlockHandler = {
            throw ApiException(429, "too many", httpStatus = 429)
        }
        assertIs<UnlockWriteResult.RateLimited>(repo.unbindManualUnlock("123"))
        runCurrent()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `unbind 404 与其余失败 - Failed（DELETE 无 MediaDead 语义）`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val events = collectBindingEvents(repo)
        api.unbindManualUnlockHandler = {
            throw ApiException(404, "not found", httpStatus = 404)
        }
        assertIs<UnlockWriteResult.Failed>(repo.unbindManualUnlock("123"))
        api.unbindManualUnlockHandler = { throw IOException("net down") }
        assertIs<UnlockWriteResult.Failed>(repo.unbindManualUnlock("123"))
        runCurrent()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `unbind - CancellationException 外抛不吞`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.unbindManualUnlockHandler = { throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> { repo.unbindManualUnlock("123") }
    }

    // ── probe（GET /unlock/manual 三态——download-refresh 扫描器读口）──

    @Test
    fun `probe 命中 - Bound 全字段且坍缩给 binding`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        val hit0 = UnlockManualHit(
            source = "bilibili", mediaId = "BV1xx411c7mD",
            title = "标题", owner = "UP主", durationSec = 210,
            updatedAt = "2026-10-23 01:02:03",
        )
        api.manualUnlockHandler = { UnlockManualHitResponse(code = 200, hit = hit0) }
        val p = assertIs<ManualProbe.Bound>(repo.probe("123"))
        assertEquals(hit0, p.hit)
        // 坍缩口径同值：Bound→hit
        assertEquals(hit0, repo.manualUnlockBinding("123"))
    }

    @Test
    fun `probe 未绑双形 - HTTP 404 与体 code 404 归 NotBound`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = {
            throw ApiException(404, "未绑定手选媒体源", httpStatus = 404)
        }
        assertEquals(ManualProbe.NotBound, repo.probe("123"))
        api.manualUnlockHandler = { UnlockManualHitResponse(code = 404) }
        assertEquals(ManualProbe.NotBound, repo.probe("123"))
        // httpStatus 非 404 但业务 code 404 的漂移形同归
        api.manualUnlockHandler = {
            throw ApiException(404, "not bound", httpStatus = 200)
        }
        assertEquals(ManualProbe.NotBound, repo.probe("123"))
    }

    @Test
    fun `probe 残行与 200 无 hit - 归 NotBound`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = {
            UnlockManualHitResponse(200, hit = UnlockManualHit(source = "youtube", mediaId = "  "))
        }
        assertEquals(ManualProbe.NotBound, repo.probe("123"))
        api.manualUnlockHandler = { UnlockManualHitResponse(200, hit = null) }
        assertEquals(ManualProbe.NotBound, repo.probe("123"))
        // 坍缩回归：NotBound→null
        assertNull(repo.manualUnlockBinding("123"))
    }

    @Test
    fun `probe 429 - Failed rateLimited 透传 retryAfterMs`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = {
            throw ApiException(429, "too many", httpStatus = 429, retryAfterMs = 15_000)
        }
        val f = assertIs<ManualProbe.Failed>(repo.probe("123"))
        assertTrue(f.rateLimited)
        assertEquals(15_000L, f.retryAfterMs)
        // 坍缩回归：Failed→null
        assertNull(repo.manualUnlockBinding("123"))
    }

    @Test
    fun `probe 其余读故障 - Failed false`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = { throw ApiException(500, "server boom", httpStatus = 500) }
        assertEquals(ManualProbe.Failed(rateLimited = false), repo.probe("123"))
        api.manualUnlockHandler = { throw IOException("net down") }
        assertEquals(ManualProbe.Failed(rateLimited = false), repo.probe("123"))
        // 非 200 体（含 code 429 漂移形——非 ApiException 面不算限流信号）
        api.manualUnlockHandler = { UnlockManualHitResponse(code = 502) }
        assertEquals(ManualProbe.Failed(rateLimited = false), repo.probe("123"))
        api.manualUnlockHandler = { UnlockManualHitResponse(code = 429) }
        assertEquals(ManualProbe.Failed(rateLimited = false), repo.probe("123"))
    }

    @Test
    fun `probe - CancellationException 外抛不吞`() = runTest {
        val api = UnlockFakeApi()
        val repo = newRepo(api)
        api.manualUnlockHandler = { throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> { repo.probe("123") }
    }

    // ── 内部 ──

    private fun newRepo(api: UnlockFakeApi) = UnlockRepository(api, JsonUtil.json)

    /** replay=0 事件流先订阅再动作（晚订收不到 tryEmit）；backgroundScope 收测尾自清 */
    private fun TestScope.collectBindingEvents(repo: UnlockRepository): MutableList<String> {
        val events = mutableListOf<String>()
        backgroundScope.launch { repo.bindingEvents.collect { events += it } }
        runCurrent()
        return events
    }
}

private class UnlockFakeApi : MeowSyncApi {
    // suspend 型 handler 与 TestFakes/FakeMeowSyncApi 同口径——可抛可挂起
    var unlockCandidatesHandler: suspend (String, String?) -> UnlockCandidatesResponse =
        { _, _ -> error("unexpected unlockCandidates call") }
    var manualUnlockHandler: suspend (String) -> UnlockManualHitResponse =
        { error("unexpected manualUnlock call") }
    var bindManualUnlockHandler: suspend (UnlockManualPickBody) -> UnlockManualHitResponse =
        { error("unexpected bindManualUnlock call") }
    var unbindManualUnlockHandler: suspend (String) -> OkResponse =
        { error("unexpected unbindManualUnlock call") }

    override suspend fun unlockCandidates(id: String, keyword: String?): UnlockCandidatesResponse =
        unlockCandidatesHandler(id, keyword)

    override suspend fun manualUnlock(id: String): UnlockManualHitResponse =
        manualUnlockHandler(id)

    override suspend fun bindManualUnlock(body: UnlockManualPickBody): UnlockManualHitResponse =
        bindManualUnlockHandler(body)

    override suspend fun unbindManualUnlock(id: String): OkResponse =
        unbindManualUnlockHandler(id)

    override suspend fun unlockResolveMedia(input: String): UnlockResolveMediaResponse =
        error("unused")

    // 其余接口面本单元不测——error("unused") 防误用（FakeMeowSyncApi 同口径）
    override suspend fun authStatus(): AuthStatusResponse = error("unused")
    override suspend fun authMe(): AuthMeResponse = error("unused")
    override suspend fun authSetup(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogin(body: CredentialsBody): AuthUserResponse = error("unused")
    override suspend fun authLogout(): OkResponse = error("unused")
    override suspend fun neteaseApi(
        apiName: String,
        params: Map<String, String>,
        exemptUiRequestTimeout: Boolean,
    ): JsonObject = error("unused")
    override suspend fun externalLyric(
        id: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): ExternalLyricResponse = error("unused")
    override suspend fun lyricCandidates(
        id: String,
        title: String,
        artist: String,
        durationSec: Long?,
    ): LyricCandidatesResponse = error("unused")
    override suspend fun manualLyric(id: String): LyricManualHitResponse = error("unused")
    override suspend fun bindManualLyric(body: LyricManualPickBody): LyricManualHitResponse =
        error("unused")
    override suspend fun unbindManualLyric(id: String): OkResponse = error("unused")
    override suspend fun aiStatus(): AiStatusResponse = error("unused")
    override suspend fun aiLyricTranslate(body: AiLyricTranslateBody): AiLyricTranslateResponse =
        error("unused")
    override suspend fun serverPlaylists(): ServerPlaylistsResponse = error("unused")
    override suspend fun serverPlaylistDetail(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun importPlaylist(body: ImportPlaylistBody): ServerPlaylistResponse =
        error("unused")
    override suspend fun refreshPlaylist(id: Long): ServerPlaylistResponse = error("unused")
    override suspend fun deletePlaylist(id: Long): OkResponse = error("unused")
    override suspend fun removeLocalMirror(localId: String): OkResponse = error("unused")
    override suspend fun fileSongArtifact(id: String, playlistId: String, kind: String): String =
        error("unused")
    override suspend fun songDownloadStatus(id: String): SongDownloadStatusResponse =
        error("unused")
    override suspend fun headSongArtifact(id: String, playlistId: String, kind: String): String? =
        error("unused")
    override suspend fun matchState(trackId: String): MatchStateResponse = error("unused")
    override suspend fun retryMatch(body: RetryMatchBody): RetryMatchResponse = error("unused")
    override suspend fun songMeta(songId: String): SongMetaResponse = error("unused")
    override suspend fun putSongMeta(songId: String, body: SongMetaBody): SongMetaResponse =
        error("unused")
    override suspend fun syncPull(since: Long): SyncPullResponse = error("unused")
    override suspend fun syncPush(body: SyncPushRequest): SyncPushResponse = error("unused")
    override suspend fun qqStatus(): QqStatusResponse = error("unused")
}
