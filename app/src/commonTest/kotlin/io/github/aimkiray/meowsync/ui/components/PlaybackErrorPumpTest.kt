package io.github.aimkiray.meowsync.ui.components

import io.github.aimkiray.meowsync.core.playback.PlaybackUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * S1：播放错误「取值 + 立即清 + 非阻塞入队」——展示窗口内后到的错误必须
 * 仍被采集并串行展示，不得被展示尾部的盲清连带抹掉。
 *
 * 旧实现 `p.error?.let { snackbarHostState.showSnackbar(it); clearError() }`
 * 在 snackbar 挂起 4s 期间由 StateFlow conflate 后到错误；醒来后无参
 * `clearError()` 盲清当前值 → 展示窗口内后到的错误（含 §8.8 连续失败 ≥3
 * 停播终态通知）连同状态一起被清，收集器只看到 `error=null`。
 */
class PlaybackErrorPumpTest {

    @Test
    fun `展示窗口内后到错误不被清掉 - 连续多条全量排队展示`() = runTest {
        var state = PlaybackUiState(error = "连接中断")
        var clears = 0
        val queue = Channel<String>(Channel.UNLIMITED)
        val shown = mutableListOf<String>()
        val firstShown = CompletableDeferred<Unit>()
        val windowEnd = CompletableDeferred<Unit>()

        // 采集点（等价 AppScaffold LaunchedEffect）：首条入队后立即清源，
        // 展示端正在「展示窗口」里挂起（模拟 showSnackbar 4s）也不阻塞采集。
        drainPlaybackError(
            state = state,
            clearError = {
                clears++
                state = state.copy(error = null)
            },
            channel = queue,
        )

        // 展示端：取首条 → 挂起在展示窗口 → 醒来再逐条取后续
        val presenter = launch {
            shown += queue.receive()
            firstShown.complete(Unit)
            windowEnd.await()
            shown += queue.receive()
            shown += queue.receive()
        }

        firstShown.await() // 首条展示中（窗口内）
        for (error in listOf("重试失败", "已停止播放")) {
            state = state.copy(error = error)
            drainPlaybackError(
                state = state,
                clearError = {
                    clears++
                    state = state.copy(error = null)
                },
                channel = queue,
            )
        }
        windowEnd.complete(Unit)
        presenter.join()

        // 首条展示窗口内后到两条仍被采集/排队/展示，未随尾部盲清被吞
        assertEquals(listOf("连接中断", "重试失败", "已停止播放"), shown)
        assertEquals(3, clears)
        assertNull(state.error)
        queue.close()
    }

    @Test
    fun `同文案短窗内去重 - 清源照做 不同文案或超窗仍入队`() {
        var now = 0L
        val dedup = PlaybackErrorDedup(nowMs = { now })
        var clears = 0
        val queue = Channel<String>(Channel.UNLIMITED)
        var state = PlaybackUiState()

        fun pump(error: String, atMs: Long) {
            now = atMs
            state = state.copy(error = error)
            drainPlaybackError(
                state = state,
                clearError = {
                    clears++
                    state = state.copy(error = null)
                },
                channel = queue,
                dedup = dedup,
            )
        }

        pump("网络中断，稍后自动重试", atMs = 0)
        // combine 心跳/PAUSE_NETWORK 重试在窗内重发同文案 → 清源照做、跳过入队
        pump("网络中断，稍后自动重试", atMs = 500)
        pump("网络中断，稍后自动重试", atMs = 999)
        // 窗内不同文案照入队
        pump("已停止播放", atMs = 1000)
        // 同文案超窗（距上次入队 ≥1s）→ 再次入队
        pump("已停止播放", atMs = 2100)

        val enqueued = generateSequence { queue.tryReceive().getOrNull() }.toList()
        assertEquals(
            listOf("网络中断，稍后自动重试", "已停止播放", "已停止播放"),
            enqueued,
        )
        // 去重只压入队：5 次摘取全部清源
        assertEquals(5, clears)
        assertNull(state.error)
        queue.close()
    }

    @Test
    fun `无错误不触发清源 - 清源只随已采集错误发生`() {
        val state = PlaybackUiState(isPlaying = true)
        var clears = 0
        val queue = Channel<String>(Channel.UNLIMITED)
        val taken = drainPlaybackError(
            state = state,
            clearError = { clears++ },
            channel = queue,
        )
        assertNull(taken)
        assertEquals(0, clears)
        queue.close()
    }
}
