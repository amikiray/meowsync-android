package app.meowsync.core.playback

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
 * `ByteReadChannel(ByteArray)` 把整段内容预置进 readBuffer（等价"已到达"段）：
 * 小响应断言 `exhausted`+无 cause（干净 EOF）；截断支断言 `closedCause`
 * 落 IOException（`cancel()` 语义——早断流标记，非干净关闭）。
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
            assertTrue(channel.isClosedForRead, "截断后 channel 应关闭")
            assertNotNull(channel.closedCause, "超 cap 放弃复用——cancel 应带 cause")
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
            assertTrue(channel.isClosedForRead)
            assertNotNull(channel.closedCause)
        }
    }
}
