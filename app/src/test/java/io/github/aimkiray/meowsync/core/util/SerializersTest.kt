package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.Artist
import io.github.aimkiray.meowsync.core.model.SyncPullResponse
import io.github.aimkiray.meowsync.core.model.Track
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** §5.4 FlexibleStringIdSerializer / ArtistListSerializer */
class SerializersTest {
    private val json = JsonUtil.json

    @Test
    fun `flexible id - 数字形解码为字符串`() {
        val track = json.decodeFromString(Track.serializer(), """{"id":33894312}""")
        assertEquals("33894312", track.id)
    }

    @Test
    fun `flexible id - 字符串形原样`() {
        val track = json.decodeFromString(Track.serializer(), """{"id":"bv_BV1xx_p2"}""")
        assertEquals("bv_BV1xx_p2", track.id)
    }

    @Test
    fun `flexible id - JsonNull 抛 SerializationException`() {
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(Track.serializer(), """{"id":null}""")
        }
    }

    @Test
    fun `flexible id - 对象形抛 SerializationException`() {
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(Track.serializer(), """{"id":{"v":1}}""")
        }
    }

    @Test
    fun `flexible id - 序列化按字符串写回`() {
        val out = json.encodeToString(Track.serializer(), Track(id = "33894312"))
        assertEquals("""{"id":"33894312"}""", out)
    }

    @Test
    fun `artist list - 对象与裸字符串混合数组`() {
        val track = json.decodeFromString(
            Track.serializer(),
            """{"id":"1","ar":[{"name":"A","id":5},"B",null]}""",
        )
        assertEquals(listOf(Artist(name = "A", id = "5"), Artist(name = "B")), track.ar)
        assertEquals("A, B", track.artistsText)
    }

    @Test
    fun `artist list - 脏艺人名入模前清洗`() {
        // 上游残渣：Cf 格式符（如 LRM）+ 字面量 "null"——应清洗为 null 而非显示成「null」
        val track = json.decodeFromString(
            Track.serializer(),
            """{"ar":[{"name":"\u200enull"},{"name":" otaku "}],"id":"x","name":"n"}""",
        )
        assertNull(track.ar[0].name)
        assertEquals("otaku", track.ar[1].name)
        assertEquals("otaku", track.artistsText)
    }

    @Test
    fun `artist list - 脏艺人名清洗保留id`() {
        // should-fix：name 清洗为 null 时整条不能丢——id 保留，否则破坏 ar.isNotEmpty 语义
        val track = json.decodeFromString(
            Track.serializer(),
            """{"ar":[{"name":"\u200enull","id":5}],"id":"x","name":"n"}""",
        )
        assertEquals(1, track.ar.size)
        assertNull(track.ar[0].name)
        assertEquals("5", track.ar[0].id)
    }

    @Test
    fun `artist list - 空对象数组与缺省`() {
        assertEquals(emptyList<Artist>(), json.decodeFromString(Track.serializer(), """{"id":"1","ar":[]}""").ar)
        assertEquals(emptyList<Artist>(), json.decodeFromString(Track.serializer(), """{"id":"1"}""").ar)
    }

    @Test
    fun `sync updatedAt - 数字毫秒原样`() {
        val resp = json.decodeFromString(
            SyncPullResponse.serializer(),
            """{"code":200,"items":[{"key":"k","updatedAt":1792572534969,"seq":1}]}""",
        )
        assertEquals(1792572534969L, resp.items[0].updatedAt)
    }

    @Test
    fun `sync updatedAt - SQLite 文本时间归一为 UTC 毫秒`() {
        // 现网脏行：sync_items.updated_at 动态类型列混入 datetime 文本，
        // pull 直通回包曾把整页解析炸掉（in numeric literal at $.items[0].updatedAt）
        val resp = json.decodeFromString(
            SyncPullResponse.serializer(),
            """{"code":200,"items":[{"key":"k","updatedAt":"2026-10-27 16:27:13","deleted":false,"seq":4863}]}""",
        )
        assertEquals(1793118433000L, resp.items[0].updatedAt)
        assertEquals(4863L, resp.items[0].seq)
    }

    @Test
    fun `sync updatedAt - 数字字符串解码`() {
        val resp = json.decodeFromString(
            SyncPullResponse.serializer(),
            """{"code":200,"items":[{"key":"k","updatedAt":"1792572534969","seq":1}]}""",
        )
        assertEquals(1792572534969L, resp.items[0].updatedAt)
    }

    @Test
    fun `sync updatedAt - ISO8601 与偏移形归一`() {
        // Node toISOString()/带偏移形同为服务端可产形态——宽形覆盖
        val z = json.decodeFromString(
            SyncPullResponse.serializer(),
            """{"code":200,"items":[{"key":"k","updatedAt":"2026-10-27T16:27:13Z","seq":1}]}""",
        )
        assertEquals(1793118433000L, z.items[0].updatedAt)
        val offset = json.decodeFromString(
            SyncPullResponse.serializer(),
            """{"code":200,"items":[{"key":"k","updatedAt":"2026-10-28T00:27:13+08:00","seq":1}]}""",
        )
        assertEquals(1793118433000L, offset.items[0].updatedAt)   // +08:00 减 8h 归 UTC
        val frac = json.decodeFromString(
            SyncPullResponse.serializer(),
            """{"code":200,"items":[{"key":"k","updatedAt":"2026-10-27T16:27:13.999Z","seq":1}]}""",
        )
        assertEquals(1793118433999L, frac.items[0].updatedAt)
    }

    @Test
    fun `sync updatedAt - 有限小数按最近毫秒取整`() {
        // SQLite REAL 列可混 1.5（合法 push 经 isFinite 校验入库）——同事故类
        val resp = json.decodeFromString(
            SyncPullResponse.serializer(),
            """{"code":200,"items":[{"key":"k","updatedAt":1793118433.5,"seq":1}]}""",
        )
        assertEquals(1793118434L, resp.items[0].updatedAt)
    }

    @Test
    fun `sync seq - 显式 null 归 0`() {
        // sync_items.seq 可空列（迁移补列前的存量行）——服务端直通 null 曾会炸
        val resp = json.decodeFromString(
            SyncPullResponse.serializer(),
            """{"code":200,"items":[{"key":"k","updatedAt":1,"seq":null}]}""",
        )
        assertEquals(0L, resp.items[0].seq)
    }

    @Test
    fun `sync updatedAt - 不可解析形态仍抛`() {
        // LWW 判优值不可静默归零——伪造最旧时间戳会输掉每一次冲突
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(
                SyncPullResponse.serializer(),
                """{"code":200,"items":[{"key":"k","updatedAt":"soon","seq":1}]}""",
            )
        }
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(
                SyncPullResponse.serializer(),
                """{"code":200,"items":[{"key":"k","updatedAt":{"v":1},"seq":1}]}""",
            )
        }
        assertThrows(SerializationException::class.java) {
            // 超 Long 的浮点（9.9e18 > ±9e18 护栏）不静默截断——伪造时间戳不可接受
            json.decodeFromString(
                SyncPullResponse.serializer(),
                """{"code":200,"items":[{"key":"k","updatedAt":9.9e18,"seq":1}]}""",
            )
        }
    }
}
