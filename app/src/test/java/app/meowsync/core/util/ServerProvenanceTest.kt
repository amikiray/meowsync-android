package app.meowsync.core.util

import app.meowsync.core.model.ServerPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §4.8 服务端歌单行来源判定：四类 provenance 优先级 + 上游可刷新口径 */
class ServerProvenanceTest {

    private fun pl(nid: String? = null, isDefault: Boolean = false) =
        ServerPlaylist(id = 1, neteasePlaylistId = nid, isDefault = isDefault)

    @Test
    fun `provenance - 数字 nid 为网易云导入`() {
        assertEquals(ServerProvenance.NeteaseImport, pl(nid = "33894312").provenance())
    }

    @Test
    fun `provenance - local_pl 与 saved_queue 前缀为镜像`() {
        assertEquals(ServerProvenance.Mirror, pl(nid = "local_pl_9").provenance())
        assertEquals(ServerProvenance.Mirror, pl(nid = "saved_queue_3").provenance())
    }

    @Test
    fun `provenance - local_uploads 为上传资产伪单`() {
        assertEquals(ServerProvenance.Uploads, pl(nid = "local_uploads").provenance())
    }

    @Test
    fun `provenance - isDefault 优先于数字 nid`() {
        assertEquals(ServerProvenance.Default, pl(nid = "123456789", isDefault = true).provenance())
    }

    @Test
    fun `provenance - local_uploads 优先于 isDefault`() {
        assertEquals(ServerProvenance.Uploads, pl(nid = "local_uploads", isDefault = true).provenance())
    }

    @Test
    fun `provenance - null 与未知 nid 兜底镜像`() {
        assertEquals(ServerProvenance.Mirror, pl(nid = null).provenance())
        assertEquals(ServerProvenance.Mirror, pl(nid = "some_other_shape").provenance())
    }

    @Test
    fun `refreshableByUpstream - 仅数字 nid 可上游刷新`() {
        assertTrue(pl(nid = "33894312").refreshableByUpstream())
        assertFalse(pl(nid = "local_pl_9").refreshableByUpstream())
        assertFalse(pl(nid = "local_uploads").refreshableByUpstream())
        assertFalse(pl(nid = null).refreshableByUpstream())
    }
}
