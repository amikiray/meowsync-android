package io.github.aimkiray.meowsync.core.util

import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
    fun `shortTag - 详情副标题用短文案`() {
        // 单行副标题「出处 · N 首 · by xx」领头位放不下长名 → 短文案口径锁
        assertEquals("网易云", ServerProvenance.NeteaseImport.shortTag)
        assertEquals("镜像", ServerProvenance.Mirror.shortTag)
        assertEquals("上传", ServerProvenance.Uploads.shortTag)
        assertEquals("默认", ServerProvenance.Default.shortTag)
        // 行内徽标全名 tag 不变
        assertEquals("网易云导入", ServerProvenance.NeteaseImport.tag)
        assertEquals("上传资产", ServerProvenance.Uploads.tag)
    }

    @Test
    fun `refreshableByUpstream - 仅数字 nid 可上游刷新`() {
        assertTrue(pl(nid = "33894312").refreshableByUpstream())
        assertFalse(pl(nid = "local_pl_9").refreshableByUpstream())
        assertFalse(pl(nid = "local_uploads").refreshableByUpstream())
        assertFalse(pl(nid = null).refreshableByUpstream())
    }
}
