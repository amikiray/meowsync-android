package app.meowsync.ui.components

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 服务端歌单删除事件总线：详情屏（PlaylistViewModel srv_）乐观删点按即
 * pop 回列表，HomeViewModel._archives 不会自行刷新——删除成功经此回播
 * dbId，由 HomeViewModel 收集摘除 archives 行，防已删行残留成幽灵行。
 *
 * 非 suspend 通道（`tryEmit` + buffer）——VM/回调任意线程可投；
 * 无订阅者时事件丢弃（Home 不在场时下次 refreshArchives 自然拉齐）。
 */
object ServerPlaylistEvents {
    private val _deletedIds = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    val deletedIds: SharedFlow<Long> = _deletedIds.asSharedFlow()

    /** 投递一条「服务端歌单已删除」事件（dbId）；buffer 满时丢弃 */
    fun postDeleted(dbId: Long) {
        _deletedIds.tryEmit(dbId)
    }
}
