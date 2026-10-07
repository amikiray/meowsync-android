package app.meowsync.core.util

import app.meowsync.core.model.Artist
import app.meowsync.core.model.Track
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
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
    fun `artist list - 空对象数组与缺省`() {
        assertEquals(emptyList<Artist>(), json.decodeFromString(Track.serializer(), """{"id":"1","ar":[]}""").ar)
        assertEquals(emptyList<Artist>(), json.decodeFromString(Track.serializer(), """{"id":"1"}""").ar)
    }
}
