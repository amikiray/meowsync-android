package io.github.aimkiray.meowsync.ui.components

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 跨屏一次性提示总线：屏级 `SnackbarHostState` 随路由 pop 销毁——
 * 「删除成功」等 pop 后置提示经此投递，由 AppScaffold 的全局 snackbar 消费。
 *
 * 非 suspend 通道（`tryEmit` + buffer）——VM/回调任意线程可投；
 * 无订阅者时消息丢弃（用户不在场不补播）。
 */
object AppNotices {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    /** 投递一条提示；buffer 满时丢弃（提示非关键路径，不背压） */
    fun post(message: String) {
        _events.tryEmit(message)
    }
}
