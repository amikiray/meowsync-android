package io.github.aimkiray.meowsync.core.playback

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.exhausted
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * `StreamPrefetcher.drainBodyCapped`（iosMain 侧 `ByteReadChannel` 版）截断界
 * 钉测——对照 androidUnitTest `StreamPrefetcherTest` 同名三件：
 * Content-Length ≤cap 读尽（task 正常完成释槽）、超 cap/未知长度只消费前缀
 * 即 cancel（放弃该次连接复用，换「服务端不理 Range 回 200」整曲不入内存）。
 *
 * `ByteReadChannel(ByteArray)` 把整段内容预置进 `SourceByteReadChannel` 的
 * source（等价"已到达"段）：小响应断言 `exhausted`+无 cause（干净 EOF）；
 * 截断支断言 `closedCause` 非空 + 续读 `awaitContent` 抛（`cancel()` 扩展
 * 以 `IOException("Channel was cancelled")` 落 cause=早断流标记）。
 * 注意 `SourceByteReadChannel.isClosedForRead` 只反映 `source.exhausted()`
 * （残留缓冲未读尽时恒 false，不随 cancel 翻转）——不能当取消观测量，
 * 首轮实现误断言它导致两例恒挂。
 *
 * 注：K/N 测试函数须 Unit 返回——`runBlocking { }` 块体包裹（`assertNotNull`
 * 返回值非 Unit，不能挂 `= runBlocking` 表达式体）。
 */
class StreamPrefetcherIosTest {

    private val bigSize = (StreamPrefetcher.WARM_DRAIN_CAP_BYTES * 4).toInt()

    @Test
    fun `drainBodyCapped - Content-Length 超 cap 只抽前缀即 cancel`() {
        runBlocking {
            val channel = ByteReadChannel(ByteArray(bigSize))
            StreamPrefetcher.drainBodyCapped(channel, bigSize.toLong())
            // cancel 观测量 = closedCause 落因 + 续读抛（isClosedForRead 对
            // SourceByteReadChannel 只反映 source 耗尽，残留缓冲下恒 false）
            assertNotNull(channel.closedCause, "超 cap 放弃复用——cancel 应带 cause")
            assertTrue(
                runCatching { channel.awaitContent(1) }.isFailure,
                "cancel 后续读应抛 closedCause",
            )
        }
    }

    @Test
    fun `drainBodyCapped - 小响应读尽（206 单字节语义，干净 EOF）`() {
        runBlocking {
            val channel = ByteReadChannel(ByteArray(1))
            StreamPrefetcher.drainBodyCapped(channel, 1L)
            assertNull(channel.closedCause, "读尽关闭不应带 cancel cause")
            assertTrue(channel.exhausted(), "小响应应读到 EOF")
        }
    }

    @Test
    fun `drainBodyCapped - 未知长度（chunked）按 cap 截断 cancel`() {
        runBlocking {
            val channel = ByteReadChannel(ByteArray(bigSize))
            StreamPrefetcher.drainBodyCapped(channel, null)
            assertNotNull(channel.closedCause)
            assertTrue(runCatching { channel.awaitContent(1) }.isFailure)
        }
    }
}
