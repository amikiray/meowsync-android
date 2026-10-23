package io.github.aimkiray.meowsync.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §6.4 超时矩阵抽查（末段匹配，含 base-path 前缀情形） */
class TimeoutInterceptorTest {

    private fun t(path: String) = TimeoutOverrideInterceptor.timeoutForPath(path)

    @Test
    fun `网易代理长链路 - playlist_detail 与 playlist_track_all 120s`() {
        assertEquals(120_000, t("/playlist_detail"))
        assertEquals(120_000, t("/playlist_track_all"))
        assertEquals(120_000, t("/meowsync/playlist_detail"))     // 带 base-path 前缀
    }

    @Test
    fun `song_detail 60s，song_url 系 90s`() {
        assertEquals(60_000, t("/song_detail"))
        assertEquals(90_000, t("/song_url"))
        assertEquals(90_000, t("/song_url_v1"))
    }

    @Test
    fun `lyric external 80s`() {
        assertEquals(80_000, t("/lyric/external"))
        assertEquals(80_000, t("/meowsync/lyric/external"))
    }

    @Test
    fun `lyric candidates 45s - web 候选池扇出预算`() {
        assertEquals(45_000, t("/lyric/candidates"))
        assertEquals(45_000, t("/meowsync/lyric/candidates"))
        // /lyric/manual 三路动词走默认 30s（web pick 30s、读/删为廉价库读）
        assertNull(t("/lyric/manual"))
    }

    @Test
    fun `unlock candidates 45s 与 manual 35s - web 换源扇出与验流预算`() {
        assertEquals(45_000, t("/unlock/candidates"))
        assertEquals(35_000, t("/unlock/manual"))
        // base-path 前缀两变体
        assertEquals(45_000, t("/meowsync/unlock/candidates"))
        assertEquals(35_000, t("/meowsync/unlock/manual"))
        // §2.4 互斥不变式：/unlock 不挂 requestTimeout 档——矩阵按路径判定
        // 不分 method，POST /unlock/manual 需 35s（>20s 档硬顶），给同路径
        // 挂 20s 会把验流窗口掐死在 20s（服务端 30s 子预算未到客户端先断）；
        // GET /unlock/manual 读口秒级返回，35s socket 档上限只是兜底
        assertNull(rt("/unlock/candidates"))
        assertNull(rt("/unlock/manual"))
    }

    @Test
    fun `ai lyric-translate 240s - 服务端翻译 deadline ~150s`() {
        assertEquals(240_000, t("/ai/lyric-translate"))
        assertEquals(240_000, t("/meowsync/ai/lyric-translate"))
        assertNull(t("/ai/status"))                        // status 探针走默认 30s
    }

    @Test
    fun `import 与 refresh 600s`() {
        assertEquals(600_000, t("/playlists/import"))
        assertEquals(600_000, t("/playlists/12/refresh"))
        assertEquals(600_000, t("/meowsync/playlists/12/refresh"))
    }

    @Test
    fun `ping 10s 与 sync 60s`() {
        assertEquals(10_000, t("/ping"))
        assertEquals(60_000, t("/sync/pull"))
        assertEquals(60_000, t("/sync/push"))
    }

    @Test
    fun `默认路径返回 null 走客户端 30s`() {
        assertNull(t("/auth/status"))
        assertNull(t("/playlists"))
        assertNull(t("/playlists/3"))
        assertNull(t("/"))
        assertNull(t(""))
    }

    // ── §6.4b 总时限矩阵（requestTimeout——UI 直等路径 20s 硬顶）──

    private fun rt(path: String) = RequestPolicies.requestTimeoutForPath(path)

    @Test
    fun `总时限 - auth 与凭据状态口 20s`() {
        assertEquals(20_000, rt("/auth/status"))
        assertEquals(20_000, rt("/auth/me"))
        assertEquals(20_000, rt("/qq/status"))
        assertEquals(20_000, rt("/ai/status"))
        // base-path 前缀不挡末段判定
        assertEquals(20_000, rt("/meowsync/auth/status"))
    }

    @Test
    fun `总时限 - playlists 列表与详情 20s，import 与 refresh 豁免`() {
        assertEquals(20_000, rt("/playlists"))
        assertEquals(20_000, rt("/playlists/12"))
        assertEquals(20_000, rt("/meowsync/playlists/12"))
        // 长任务档不给总时限（600s socket 档合法）
        assertNull(rt("/playlists/import"))
        assertNull(rt("/playlists/12/refresh"))
        assertNull(rt("/meowsync/playlists/12/refresh"))
    }

    @Test
    fun `总时限 - match state 与 song-meta 20s，match retry 豁免`() {
        assertEquals(20_000, rt("/match/state"))
        assertEquals(20_000, rt("/song-meta/12345"))
        assertEquals(20_000, rt("/meowsync/song-meta/12345"))
        assertNull(rt("/match/retry"))                 // 60s socket 档长任务
    }

    @Test
    fun `总时限 - neteaseApi UI 直等 apiName 20s（含 qq lyric 两段路径）`() {
        for (name in listOf(
            "search", "cloudsearch", "search_suggest", "search_hot",
            "lyric", "lyric_new", "check_music",
            "album", "artists", "toplist", "personalized", "banner",
        )) {
            assertEquals("$name 应给 20s 总时限", 20_000, rt("/$name"))
        }
        assertEquals(20_000, rt("/qq/lyric"))
        assertEquals(20_000, rt("/meowsync/cloudsearch"))
        assertEquals(20_000, rt("/meowsync/qq/lyric"))
        assertEquals(20_000, rt("/a/b/search"))       // 多段 base-path 前缀不误杀
    }

    @Test
    fun `总时限 - 登录页写口 auth setup-login-logout 与镜像删除 20s`() {
        // POST 表单写口与读口同档——矩阵按路径判定、不分 method
        assertEquals(20_000, rt("/auth/setup"))
        assertEquals(20_000, rt("/auth/login"))
        assertEquals(20_000, rt("/auth/logout"))
        assertEquals(20_000, rt("/meowsync/auth/login"))
        // DELETE /downloads/local/mirror/{id}——{id} 末段任取
        assertEquals(20_000, rt("/downloads/local/mirror/track_1"))
        assertEquals(20_000, rt("/downloads/local/mirror/a%20b"))
        assertEquals(20_000, rt("/meowsync/downloads/local/mirror/track_1"))
        // 相邻形态不误伤
        assertNull(rt("/downloads/songs/123/file"))
        assertNull(rt("/downloads/local/mirror"))               // 无 {id} 不命中
    }

    @Test
    fun `总时限 - netease 名单父段反锚 - API 域段下撞名不命中`() {
        // 已知 API 域段做父段的同名末段 = 撞名端点而非动态代理——不给 20s
        for (p in listOf(
            "/downloads/search", "/auth/search", "/settings/search",
            "/sync/cloudsearch", "/match/album", "/qq/search",
            "/downloads/lyric", "/ai/banner",
        )) {
            assertNull("$p 是域段下撞名端点，不得命中 20s 档", rt(p))
        }
        // 无父段（根级）与 base-path 段做父的 netease 名单照常命中
        assertEquals(20_000, rt("/lyric"))
        assertEquals(20_000, rt("/meowsync/lyric"))
    }

    /**
     * 双表互斥钉测：任一路径不得同时命中 socket 档（[timeoutForPath]）与
     * requestTimeout 档（[requestTimeoutForPath]）——Ktor 3.x `timeout{}`
     * 每次整体替换 HttpTimeoutConfig，互斥是矩阵设计约束（MeowSyncTransport
     * 已合写单发，本表冻结不变量防未来编辑引入相交）。
     */
    @Test
    fun `矩阵互斥 - socket 档与 requestTimeout 档两表不相交`() {
        // §6.4 socket 档全表 → 不得同时命中 §6.4b requestTimeout 档
        for (p in listOf(
            "/playlist_detail", "/playlist_track_all", "/song_detail",
            "/song_url", "/song_url_v1", "/lyric/external", "/lyric/candidates",
            "/unlock/candidates", "/unlock/manual",
            "/match/retry", "/ai/lyric-translate",
            "/playlists/import", "/playlists/12/refresh",
            "/ping", "/sync/pull", "/sync/push",
        )) {
            assertNotNull("$p 应命中 socket 档", t(p))
            assertNull("$p 不得同时命中 requestTimeout 档", rt(p))
        }
        // §6.4b requestTimeout 档全表 → 不得同时命中 §6.4 socket 档
        for (p in listOf(
            "/auth/status", "/auth/me", "/auth/setup", "/auth/login", "/auth/logout",
            "/qq/status", "/ai/status", "/match/state", "/song-meta/12345",
            "/playlists", "/playlists/12",
            "/downloads/local/mirror/track_1",
            "/search", "/cloudsearch", "/search_suggest", "/search_hot",
            "/lyric", "/lyric_new", "/check_music",
            "/album", "/artists", "/toplist", "/personalized", "/banner",
            "/qq/lyric",
        )) {
            assertEquals("$p 应命中 20s requestTimeout 档", 20_000, rt(p))
            assertNull("$p 不得同时命中 socket 档", t(p))
        }
    }

    @Test
    fun `总时限 - 长任务与媒体路径一律豁免`() {
        // 已有 socket 档的长链路
        assertNull(rt("/playlist_detail"))
        assertNull(rt("/playlist_track_all"))
        assertNull(rt("/song_detail"))
        assertNull(rt("/song_url"))
        assertNull(rt("/song_url_v1"))
        assertNull(rt("/lyric/external"))              // 80s 档
        assertNull(rt("/ai/lyric-translate"))          // 240s 档
        // sync 分页/推送 60s 档
        assertNull(rt("/sync/pull"))
        assertNull(rt("/sync/push"))
        // 媒体/文件流路径
        assertNull(rt("/audio-proxy/t/tok"))
        assertNull(rt("/img-proxy"))
        assertNull(rt("/downloads/songs/123/file"))
        assertNull(rt("/bilibili/stream"))
        assertNull(rt("/qq/stream"))
        // 探活（自有 10s socket 档）
        assertNull(rt("/ping"))
        // 未列路径
        assertNull(rt("/"))
        assertNull(rt(""))
    }

    // ── §4.9 写保护（needsToken——PROTECTED_SEGMENTS 段判定）──

    private fun nt(method: String, path: String) =
        RequestPolicies.needsToken(method, path.split('/').filter { it.isNotEmpty() })

    @Test
    fun `needsToken - unlock 写面命中受护段 - GET 读口不注`() {
        // PROTECTED_SEGMENTS += "unlock"（§2.4/§1.5）——POST/DELETE /unlock/manual
        // 是写面（DOWNLOAD_TOKEN 部署下无会话裸写恒 401 的同型缺口，连带收口）
        assertTrue(nt("POST", "/unlock/manual"))
        assertTrue(nt("DELETE", "/unlock/manual"))
        assertTrue(nt("POST", "/meowsync/unlock/manual"))   // base-path 前缀下段判定不变
        // GET 分支只看 qq/stream|bilibili/stream 属主——两读口不注 token
        assertFalse(nt("GET", "/unlock/candidates"))
        assertFalse(nt("GET", "/unlock/manual"))
        assertFalse(nt("GET", "/meowsync/unlock/candidates"))
    }
}
