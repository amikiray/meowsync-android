package io.github.aimkiray.meowsync.ui.components

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 服务端歌单事件总线：HomeViewModel._archives 不会自行刷新，详情屏
 * （PlaylistViewModel）改动经此回播收口——
 * - [deletedIds]：srv_ 乐观删成功回播 dbId，由 HomeViewModel 收集摘除
 *   archives 行，防已删行残留成幽灵行；
 * - [changed]：nc_「导入到我的歌单」等列表内容已变的成功回播
 *   Unit，由 HomeViewModel 收集触发 refreshArchives 重拉（保内容路径，
 *   Ready 态不翻 Loading）。
 *
 * 非 suspend 通道（`tryEmit` + buffer）——VM/回调任意线程可投；
 * 无订阅者时事件丢弃（Home 不在场时下次 refreshArchives 自然拉齐）。
 */
object ServerPlaylistEvents {
    private val _deletedIds = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    val deletedIds: SharedFlow<Long> = _deletedIds.asSharedFlow()

    private val _changed = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val changed: SharedFlow<Unit> = _changed.asSharedFlow()

    /** 投递一条「服务端歌单已删除」事件（dbId）；buffer 满时丢弃 */
    fun postDeleted(dbId: Long) {
        _deletedIds.tryEmit(dbId)
    }

    /** 投递一条「服务端歌单列表已变化」事件（导入等新增成功）；buffer 满时丢弃 */
    fun postChanged() {
        _changed.tryEmit(Unit)
    }
}
