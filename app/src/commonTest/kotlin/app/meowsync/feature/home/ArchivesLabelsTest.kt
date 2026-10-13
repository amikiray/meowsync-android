package app.meowsync.feature.home

import app.meowsync.core.model.ServerPlaylist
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
}
