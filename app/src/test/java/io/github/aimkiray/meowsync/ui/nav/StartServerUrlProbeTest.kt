package io.github.aimkiray.meowsync.ui.nav

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * `StartServerUrlProbe`（MainActivity.decideStartDestination 的 serverUrl
 * 读取缝）回归：上游抛错/超时同走 null 降级（→ home 分支），协程取消不吞。
 */
class StartServerUrlProbeTest {

    @Test
    fun `read - 正常首值透传`() = runTest {
        assertEquals("http://a/", StartServerUrlProbe.read(flowOf("http://a/"), 5_000))
    }

    @Test
    fun `read - 空串透传（未配置判 onboarding 归调用方）`() = runTest {
        assertEquals("", StartServerUrlProbe.read(flowOf(""), 5_000))
    }

    @Test
    fun `read - 上游抛错收 null 不裸崩`() = runTest {
        // DataStore CorruptionException/IOException 直通路径——与超时同口径落 null
        val boom = flow<String> { throw IOException("datastore corrupt") }
        assertNull(StartServerUrlProbe.read(boom, 5_000))
    }

    @Test
    fun `read - 上游永挂超时收 null`() = runTest {
        val never = flow<String> { awaitCancellation() }
        assertNull(StartServerUrlProbe.read(never, 5_000))
    }

    @Test
    fun `read - 协程取消不吞`() = runTest {
        val cancelled = flow<String> { throw CancellationException("bye") }
        var caught: Throwable? = null
        try {
            StartServerUrlProbe.read(cancelled, 5_000)
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue(caught is CancellationException)
    }
}
