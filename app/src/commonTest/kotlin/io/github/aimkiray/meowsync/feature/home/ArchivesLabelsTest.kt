package io.github.aimkiray.meowsync.feature.home

import io.github.aimkiray.meowsync.core.model.ServerPlaylist
import io.github.aimkiray.meowsync.feature.playlist.PlaylistIdCodec
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * archives 删除确认正文（[archivesDeleteDialogText]）：
 * Mirror（local_pl_/saved_queue_ 前缀 nid）→ 镜像+已下载文件提示；
 * 其余（网易云导入/上传资产/默认）→ 该云端歌单提示。
 */
class ArchivesLabelsTest {

    @Test
    fun `镜像行删除文案提示镜像与已下载文件`() {
        val p = ServerPlaylist(id = 1, neteasePlaylistId = "local_pl_9", name = "m")
        assertEquals(
            "将删除服务器上的镜像及其已下载文件；我的歌单不受影响。",
            archivesDeleteDialogText(p),
        )
        val q = ServerPlaylist(id = 2, neteasePlaylistId = "saved_queue_3", name = "s")
        assertEquals(
            "将删除服务器上的镜像及其已下载文件；我的歌单不受影响。",
            archivesDeleteDialogText(q),
        )
    }

    @Test
    fun `网易云导入行删除文案提示该云端歌单`() {
        val p = ServerPlaylist(id = 3, neteasePlaylistId = "123456789", name = "n")
        assertEquals(
            "将删除该云端歌单及服务器上对应的已下载文件。",
            archivesDeleteDialogText(p),
        )
    }

    @Test
    fun `默认行删除文案提示该云端歌单`() {
        val p = ServerPlaylist(id = 4, isDefault = true, name = "d")
        assertEquals(
            "将删除该云端歌单及服务器上对应的已下载文件。",
            archivesDeleteDialogText(p),
        )
    }

    // ── archivesDownloadedCount（S22 徽标 join 键）──

    @Test
    fun `srv key counts downloads enqueued in archives context`() {
        val p = ServerPlaylist(id = 7, name = "n")
        val counts = mapOf(PlaylistIdCodec.encodeSrv(7) to 3)
        assertEquals(3, archivesDownloadedCount(counts, p))
    }

    @Test
    fun `mirror row falls back to lib key via encodeLib`() {
        // 镜像行（neteasePlaylistId=webId）的下载行可能由 library 上下文登记
        // lib_<webId>——srv_ 键无命中时须回退 encodeLib 键（修前裸用未编码 id）
        val p = ServerPlaylist(id = 8, neteasePlaylistId = "99887", name = "m")
        val counts = mapOf(PlaylistIdCodec.encodeLib("99887") to 5)
        assertEquals(5, archivesDownloadedCount(counts, p))
    }

    @Test
    fun `srv and lib counts add without double counting`() {
        // 单行 playlistId 唯一 ⇒ 两 key 的计数集互斥——相加口径
        val p = ServerPlaylist(id = 9, neteasePlaylistId = "55", name = "m")
        val counts = mapOf(
            PlaylistIdCodec.encodeSrv(9) to 2,
            PlaylistIdCodec.encodeLib("55") to 3,
        )
        assertEquals(5, archivesDownloadedCount(counts, p))
    }

    @Test
    fun `uploads pseudo playlist and blank webId never map to lib key`() {
        val uploads = ServerPlaylist(id = 10, neteasePlaylistId = "local_uploads", name = "u")
        val counts = mapOf(
            PlaylistIdCodec.encodeLib("local_uploads") to 9,
            PlaylistIdCodec.encodeSrv(10) to 1,
        )
        assertEquals(1, archivesDownloadedCount(counts, uploads))

        val blank = ServerPlaylist(id = 11, neteasePlaylistId = "  ", name = "b")
        assertEquals(0, archivesDownloadedCount(mapOf(PlaylistIdCodec.encodeLib("  ") to 4), blank))
    }
}
