package io.github.aimkiray.meowsync.ui.components

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 服务端歌单事件总线：HomeViewModel._archives 不会自行刷新，详情屏
 * （PlaylistViewModel）改动经此回播收口——
 * - [deleteEvents]：srv_ 乐观删全生命周期单通道保序回播（Started → Succeeded/Failed），
 *   配合 [inFlightDeleteIds] 让 HomeViewModel 在 pop 前立即登记 pendingDeleteIds
 *   并藏行，失败时回滚；
 * - [changed]：nc_「导入到我的歌单」等列表内容已变的成功回播
 *   Unit，由 HomeViewModel 收集触发 refreshArchives 重拉（保内容路径，
 *   Ready 态不翻 Loading）。
 *
 * 非 suspend 通道（`tryEmit` + buffer）——VM/回调任意线程可投；
 * 无订阅者时事件丢弃（Home 不在场时下次 refreshArchives 凭 [inFlightDeleteIds] 兜底过滤）。
 */
object ServerPlaylistEvents {
    sealed interface DeleteEvent {
        val dbId: Long
        data class Started(override val dbId: Long) : DeleteEvent
        data class Succeeded(override val dbId: Long) : DeleteEvent
        data class Failed(override val dbId: Long) : DeleteEvent
    }

    private val _deleteEvents = MutableSharedFlow<DeleteEvent>(extraBufferCapacity = 16)
    val deleteEvents: SharedFlow<DeleteEvent> = _deleteEvents.asSharedFlow()

    private val _inFlightDeleteIds = MutableStateFlow<Set<Long>>(emptySet())
    val inFlightDeleteIds: StateFlow<Set<Long>> = _inFlightDeleteIds.asStateFlow()

    private val _changed = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val changed: SharedFlow<Unit> = _changed.asSharedFlow()

    /** 投递一条「服务端歌单乐观删除开始」事件（dbId）；在 pop 前即登记在途集 */
    fun postDeleteStarted(dbId: Long) {
        _inFlightDeleteIds.update { it + dbId }
        _deleteEvents.tryEmit(DeleteEvent.Started(dbId))
    }

    /** 投递一条「服务端歌单已删除」事件（dbId）；buffer 满时丢弃 */
    fun postDeleted(dbId: Long) {
        _inFlightDeleteIds.update { it - dbId }
        _deleteEvents.tryEmit(DeleteEvent.Succeeded(dbId))
    }

    /** 投递一条「服务端歌单删除失败/取消」事件（dbId），触发列表回滚 */
    fun postDeleteFailed(dbId: Long) {
        _inFlightDeleteIds.update { it - dbId }
        _deleteEvents.tryEmit(DeleteEvent.Failed(dbId))
    }

    /** 投递一条「服务端歌单列表已变化」事件（导入等新增成功）；buffer 满时丢弃 */
    fun postChanged() {
        _changed.tryEmit(Unit)
    }
}
