package io.github.aimkiray.meowsync.core.model

import io.github.aimkiray.meowsync.core.util.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `SongDownloadStatus` status-enrich 增量三字段解码钉（sole-spec §服务端契约）：
 * `audioArtifactAt`/`audioEtag`/`boundUpdatedAt` 皆 nullable——新服务端回带
 * 实体值/null、旧服务端整字段缺省同归 null；未知域照旧跳过。
 * `audioArtifactAt` 为 `Double` 收双形：新服务端整数/截断修复前服务端浮点
 * `mtimeMs` 皆不炸。
 * br-gate 批次再钉 `audioBitrate`（audio_br INTEGER → `Long?`）；
 * artifact-format-gate 批次再钉 `audioFormat`（工件容器扩展名 → `String?`）。
 */
class DownloadStatusDecodeTest {

    private fun decode(body: String): SongDownloadStatusResponse =
        JsonUtil.json.decodeFromString(SongDownloadStatusResponse.serializer(), body)

    @Test
    fun `status-enrich 三字段在场解码`() {
        val r = decode(
            """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,""" +
                """"audioArtifactAt":1700000000123,"audioEtag":"W/\"2048-1700000000123\"",""" +
                """"boundUpdatedAt":1577836800000}}""",
        )
        val d = r.data!!
        assertTrue(d.audioReady)
        assertEquals(9L, d.audioPlaylistId)
        assertEquals(1700000000123.0, d.audioArtifactAt)
        assertEquals("W/\"2048-1700000000123\"", d.audioEtag)
        assertEquals(1577836800000L, d.boundUpdatedAt)
    }

    @Test
    fun `浮点artifactAt - 旧服务端浮点线型解码不炸 消费点toLong截断`() {
        // 版本倾斜钉：截断修复前的服务端直发浮点 mtimeMs——`Long` 字段会
        // 解码炸整包（状态面整失联）；`Double` 收后 `?.toLong()` 截断归一
        val d = decode(
            """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,""" +
                """"audioArtifactAt":1700000000123.456,"audioEtag":"W/\"2048-1700000000123.456\"",""" +
                """"boundUpdatedAt":1577836800000}}""",
        ).data!!
        assertEquals(1700000000123.456, d.audioArtifactAt)
        assertEquals(1700000000123L, d.audioArtifactAt?.toLong())
        assertEquals("W/\"2048-1700000000123.456\"", d.audioEtag)
    }

    @Test
    fun `三字段缺省 - 旧服务端回包全null`() {
        val d = decode(
            """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,""" +
                """"downloaded":true,"videoReady":true}}""",
        ).data!!
        assertNull(d.audioArtifactAt)
        assertNull(d.audioEtag)
        assertNull(d.boundUpdatedAt)
    }

    @Test
    fun `audioBitrate 整数字面量解码 缺省与显式null同归null`() {
        // br-gate 批次增量（spec-br-gate）：服务端 audio_br INTEGER——
        // Long? 单形收（契约无浮点线型）；存量行/旧服务端 null/域缺
        val d = decode(
            """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,""" +
                """"audioEtag":"W/\"2048-1700000000123\"","audioBitrate":320000}}""",
        ).data!!
        assertEquals(320000L, d.audioBitrate)

        assertNull(
            decode(
                """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,"audioBitrate":null}}""",
            ).data!!.audioBitrate,
        )
        assertNull(
            decode(
                """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9}}""",
            ).data!!.audioBitrate,
        )
    }

    @Test
    fun `audioFormat 字符串解码 缺省与显式null同归null`() {
        // artifact-format-gate 批次增量：服务端回带命中工件容器扩展名
        // （/file 寻址路径 extname，小写不带点）；旧服务端/stat 读败 →
        // null/域缺——无证据不降级，同 audioBitrate 口径
        val d = decode(
            """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,""" +
                """"audioEtag":"W/\"2048-1700000000123\"","audioFormat":"webm"}}""",
        ).data!!
        assertEquals("webm", d.audioFormat)

        assertNull(
            decode(
                """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,"audioFormat":null}}""",
            ).data!!.audioFormat,
        )
        assertNull(
            decode(
                """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9}}""",
            ).data!!.audioFormat,
        )
    }

    @Test
    fun `三字段显式null - 无绑定与stat读败同归null`() {
        val d = decode(
            """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,""" +
                """"audioArtifactAt":null,"audioEtag":null,"boundUpdatedAt":null}}""",
        ).data!!
        assertNull(d.audioArtifactAt)
        assertNull(d.audioEtag)
        assertNull(d.boundUpdatedAt)
    }

    @Test
    fun `混合在场 - etag在而绑定戳null的未绑定面`() {
        // 塌缩径正是按此组合判定「新服务端+权威未绑定」（etag 在场铁证）
        val d = decode(
            """{"code":200,"data":{"audioReady":true,"audioPlaylistId":9,""" +
                """"audioArtifactAt":1700000000123,"audioEtag":"W/\"2048-1700000000123\"",""" +
                """"boundUpdatedAt":null}}""",
        ).data!!
        assertEquals("W/\"2048-1700000000123\"", d.audioEtag)
        assertNull(d.boundUpdatedAt)
    }

    @Test
    fun `序列化对称 - 出参保持原字段名`() {
        // 服务端契约字段名钉（防改名漂移）——序列化回包再断言键名
        val s = Json.parseToJsonElement(
            JsonUtil.json.encodeToString(
                SongDownloadStatusResponse.serializer(),
                SongDownloadStatusResponse(
                    200,
                    SongDownloadStatus(
                        audioReady = true,
                        audioPlaylistId = 9,
                        audioArtifactAt = 1.0,
                        audioEtag = "W/\"1-1\"",
                        boundUpdatedAt = 2L,
                        audioBitrate = 192000L,
                        audioFormat = "webm",
                    ),
                ),
            ),
        ).jsonObject["data"]!!.jsonObject
        assertEquals(1.0, s["audioArtifactAt"]!!.jsonPrimitive.double)
        assertEquals("W/\"1-1\"", s["audioEtag"]!!.jsonPrimitive.content)
        assertEquals(2.0, s["boundUpdatedAt"]!!.jsonPrimitive.double)
        assertEquals(192000.0, s["audioBitrate"]!!.jsonPrimitive.double)
        assertEquals("webm", s["audioFormat"]!!.jsonPrimitive.content)
    }
}
