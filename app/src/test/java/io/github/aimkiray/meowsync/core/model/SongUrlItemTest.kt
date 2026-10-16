package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §4.5 song_url 可播性三态 + 时长启发式 + 字段全建模 */
class SongUrlItemTest {
    private val json = JsonUtil.json
    private val playableUrl = "https://m701.music.126.net/song.mp3"

    @Test
    fun `url null 不可播`() {
        assertFalse(SongUrlItem(id = "1", url = null).isPlayable())
    }

    @Test
    fun `unlockFailed 不可播（即便 url 非空）`() {
        assertFalse(SongUrlItem(id = "1", url = playableUrl, unlockFailed = true).isPlayable())
    }

    @Test
    fun `freeTrialInfo 非空判试听不可播`() {
        assertFalse(SongUrlItem(id = "1", url = playableUrl, freeTrialInfo = JsonObject(emptyMap())).isPlayable())
    }

    @Test
    fun `时长启发式 - time 小于等于 60s 且 fee 大于 0 判试听`() {
        assertFalse(SongUrlItem(id = "1", url = playableUrl, time = 30_000, fee = 1).isPlayable())
        assertFalse(SongUrlItem(id = "1", url = playableUrl, time = 60_000, fee = 8).isPlayable())
    }

    @Test
    fun `时长启发式边界 - 整曲付费与免费短曲均可播`() {
        assertTrue(SongUrlItem(id = "1", url = playableUrl, time = 240_000, fee = 1).isPlayable())
        assertTrue(SongUrlItem(id = "1", url = playableUrl, time = 30_000, fee = 0).isPlayable())
        assertTrue(SongUrlItem(id = "1", url = playableUrl, time = 0, fee = 1).isPlayable())
        assertTrue(SongUrlItem(id = "1", url = playableUrl).isPlayable())
    }

    @Test
    fun `wire 解码 - 数字 id 与解锁字段`() {
        val resp = json.decodeFromString(
            SongUrlResponse.serializer(),
            """{"code":200,"data":[{"id":33894312,"url":null,"br":320000,"size":0,
                "freeTrialInfo":{"start":0,"end":30},"fee":8},
               {"id":"2","url":"/audio-proxy/t/tok","unblocked":true,"unblockedSource":"youtube"}]}""",
        )
        assertEquals(2, resp.data.size)
        assertEquals("33894312", resp.data[0].id)
        assertFalse(resp.data[0].isPlayable())
        assertEquals("/audio-proxy/t/tok", resp.data[1].url)
        assertEquals("youtube", resp.data[1].unblockedSource)
        assertTrue(resp.data[1].isPlayable())
    }

    @Test
    fun `真实服务端形态 - auth status 字段解析`() {
        // 联调实抓（http://127.0.0.1:3199/auth/status）
        val resp = json.decodeFromString(
            AuthStatusResponse.serializer(),
            """{"code":200,"data":{"authEnabled":false,"setupRequired":true,"authenticated":false,"username":null}}""",
        )
        assertEquals(200, resp.code)
        val data = resp.data!!
        assertFalse(data.authEnabled)
        assertTrue(data.setupRequired)
        assertFalse(data.authenticated)
        assertNull(data.username)
    }
}
