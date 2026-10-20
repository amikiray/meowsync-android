package io.github.aimkiray.meowsync.core.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * `_queueState` 写通道（CAS 泵）——`QueueManager` 队列态唯一事实源的持有壳。
 *
 * 写纪律（与原 `QueueManager` 内联实现逐位同构）：
 * - 锁内直写：`state = s.copy(...)`（`QueueManager.mutex` 临界区内捕获式盲写——
 *   锁内无并发写者）；
 * - 锁外/跨线程：`update`/`mutate` CAS 读-改-写——`_queueState` 的跨线程写对
 *   只有一对：`playerListener.onItemTransition`（主线程）与 `updateTrack`
 *   （hydrator 在 Dispatchers.Default 调用）——两侧皆 CAS 才双向不丢写
 *   （盲写 read-modify-write 会把对方已提交的增量回退掉，revision 亦撞值）；
 * - 零增量不发射：transform 返回原实例/null → `StateFlow` 等值抑制，
 *   revision 不空转（mergeCover 同口径免扰）。
 */
internal class QueueStateStore {

    private val _state = MutableStateFlow(QueueState.EMPTY)

    /** 只读流口（`QueueManager.queueState` 投影面） */
    val flow: StateFlow<QueueState> = _state.asStateFlow()

    /** 锁内直写面——`mutex` 临界区内捕获式赋值（与 `_queueState.value` 同语义） */
    var state: QueueState
        get() = _state.value
        set(value) {
            _state.value = value
        }

    /** CAS 读-改-写——跨线程写者唯一合法通道（transform 在最新提交值上重算） */
    fun update(transform: (QueueState) -> QueueState) = _state.update(transform)

    /**
     * CAS 变更闸：transform 返回 `null` → 原样交回（零增量不发射）；非 null →
     * 提交并置命中位。返回「末次 CAS pass 是否落了新值」——与原内联
     * `var changed` + `update` 双段式逐位同构（被弃用 pass 的副作用位残留口径一致）。
     */
    fun mutate(transform: (QueueState) -> QueueState?): Boolean {
        var changed = false
        _state.update { s -> transform(s)?.also { changed = true } ?: s }
        return changed
    }
}
