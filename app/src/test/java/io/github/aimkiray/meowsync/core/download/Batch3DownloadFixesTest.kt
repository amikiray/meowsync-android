package io.github.aimkiray.meowsync.core.download

import io.github.aimkiray.meowsync.core.data.DownloadEntity
import io.github.aimkiray.meowsync.core.data.DownloadState
import io.github.aimkiray.meowsync.core.data.FakeDownloadDao
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch3DownloadFixesTest {

    @Test
    fun `DownloadProgressLedger persists initial zero-byte frame without signed Long MIN_VALUE overflow`() = runTest {
        val persisted = mutableListOf<Long>()
        val dao = object : io.github.aimkiray.meowsync.core.data.DownloadDao by FakeDownloadDao() {
            override suspend fun updateProgressIfRunning(
                trackId: String,
                progress: Float,
                bytes: Long,
                totalBytes: Long?,
            ): Int {
                persisted += bytes
                return 1
            }
        }
        var clockMs = 1_700_000_000_000L
        val ledger = DownloadProgressLedger(dao) { clockMs }

        // First callback with bytes=0 must persist (previously wrapped now - Long.MIN_VALUE < 0)
        ledger.persist("t1", bytes = 0L, total = 10_000L)
        assertEquals(listOf(0L), persisted)

        // Small update within 300ms & <256KB is throttled
        clockMs += 100L
        ledger.persist("t1", bytes = 1_024L, total = 10_000L)
        assertEquals(listOf(0L), persisted)

        // After 300ms elapsed, persists
        clockMs += 250L
        ledger.persist("t1", bytes = 2_048L, total = 10_000L)
        assertEquals(listOf(0L, 2_048L), persisted)
    }

    @Test
    fun `downloadErrorRetryable allows HTTP_429 and HTTP_408 while keeping 403 and 404 non-retryable`() {
        assertTrue(downloadErrorRetryable("HTTP_429"))
        assertTrue(downloadErrorRetryable("HTTP_408"))
        assertTrue(downloadErrorRetryable("HTTP_503"))
        assertFalse(downloadErrorRetryable("HTTP_403"))
        assertFalse(downloadErrorRetryable("HTTP_404"))
        assertFalse(downloadErrorRetryable("HTTP_401"))
    }

    @Test
    fun `DownloadWorkerSlots ignores completed job on register and skips onEvicted on mismatched unregister`() {
        var fgCalls = 0
        var stopCalls = 0
        var wakeAcq = 0
        var wakeRel = 0
        val slots = DownloadWorkerSlots(
            serviceController = object : DownloadServiceController {
                override fun ensureForeground() { fgCalls++ }
                override fun requestStop() { stopCalls++ }
            },
            wakeLock = object : DownloadWakeLock {
                override fun acquire() { wakeAcq++ }
                override fun release() { wakeRel++ }
            },
            logger = object : DownloadLogger {
                override fun info(msg: String) {}
                override fun warn(msg: String, e: Throwable?) {}
            },
        )

        val cancelledJob = Job().apply { cancel() }
        slots.register("t0", cancelledJob)
        assertEquals(0, slots.size)
        assertEquals(0, fgCalls)
        assertEquals(0, wakeAcq)

        val activeJob = Job()
        val staleJob = Job()
        slots.register("t1", activeJob)
        assertEquals(1, slots.size)
        var evicted = 0
        slots.unregister("t1", staleJob) { evicted++ }
        assertEquals(0, evicted)
        assertEquals(1, slots.size)

        slots.unregister("t1", activeJob) { evicted++ }
        assertEquals(1, evicted)
        assertEquals(0, slots.size)
        assertEquals(1, stopCalls)
        assertEquals(1, wakeRel)
    }
}
