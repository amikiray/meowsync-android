package io.github.aimkiray.meowsync.ui.nav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking

/**
 * `StartServerUrlProbe` 的 iOS 消费契约钉测——`MainViewController.
 * decideStartDestination` 改调本探针后：上游抛错/超时 → null（→ 直落 home
 * 兜底，不送 onboarding 也不裸崩）；空串原样返回（未配置 → onboarding 由
 * 调用方判）；正常值直通。语义与 androidUnitTest `StartServerUrlProbeTest`
 * 同源——本件钉的是「iOS 侧消费同一探针」的行为面。
 */
class StartServerUrlProbeIosTest {

    @Test
    fun `probe - 正常值与空串直通（空串=未配置→onboarding 由调用方判）`() {
        runBlocking {
            assertEquals("http://a/", StartServerUrlProbe.read(flowOf("http://a/"), 5_000))
            assertEquals("", StartServerUrlProbe.read(flowOf(""), 5_000))
        }
    }

    @Test
    fun `probe - 上游抛错降级 null（DataStore 故障不崩壳）`() {
        runBlocking {
            val boom = flow<String> { throw kotlinx.io.IOException("datastore broken") }
            assertNull(StartServerUrlProbe.read(boom, 5_000))
        }
    }

    @Test
    fun `probe - 永不发射超时降级 null（不钉死 LoadingBox）`() {
        runBlocking {
            val never = flow<String> { awaitCancellation() }
            assertNull(StartServerUrlProbe.read(never, 100))
        }
    }

    @Test
    fun `probe - 协程取消不吞（对齐 android StartServerUrlProbeTest）`() {
        runBlocking {
            val cancelled = flow<String> { throw kotlinx.coroutines.CancellationException("bye") }
            var caught: Throwable? = null
            try {
                StartServerUrlProbe.read(cancelled, 5_000)
            } catch (e: Throwable) {
                caught = e
            }
            kotlin.test.assertTrue(caught is kotlinx.coroutines.CancellationException)
        }
    }
}
