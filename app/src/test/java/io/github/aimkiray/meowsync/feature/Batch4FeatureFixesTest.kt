package io.github.aimkiray.meowsync.feature

import io.github.aimkiray.meowsync.core.lyrics.LyricLine
import io.github.aimkiray.meowsync.core.network.SessionManager
import io.github.aimkiray.meowsync.core.util.runSuspendCatching
import io.github.aimkiray.meowsync.feature.onboarding.normalizeServerUrl
import io.github.aimkiray.meowsync.feature.player.currentLyricIndex
import io.github.aimkiray.meowsync.feature.settings.AccountInfo
import io.github.aimkiray.meowsync.feature.settings.SettingsLeaf
import io.github.aimkiray.meowsync.feature.settings.SettingsViewModel
import io.github.aimkiray.meowsync.feature.settings.settingsAccountSummary
import io.github.aimkiray.meowsync.feature.settings.settingsSubRows
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException

class Batch4FeatureFixesTest {

    @Test
    fun `runSuspendCatching rethrows CancellationException and catches runtime errors`() {
        assertFailsWith<CancellationException> {
            runSuspendCatching { throw CancellationException("cancelled") }
        }
        val err = runSuspendCatching<Int> { error("boom") }
        assertTrue(err.isFailure)
        assertEquals("boom", err.exceptionOrNull()?.message)
    }

    @Test
    fun `normalizeServerUrl rejects query fragment and userinfo`() {
        assertNull(normalizeServerUrl("http://192.168.1.5:3101/?a=1").url)
        assertNotNull(normalizeServerUrl("http://192.168.1.5:3101/?a=1").error)

        assertNull(normalizeServerUrl("http://192.168.1.5:3101/#frag").url)
        assertNotNull(normalizeServerUrl("http://192.168.1.5:3101/#frag").error)

        assertNull(normalizeServerUrl("http://user:pass@192.168.1.5:3101").url)
        assertNotNull(normalizeServerUrl("http://user:pass@192.168.1.5:3101").error)

        assertEquals(
            "https://nas.lan/meowsync",
            normalizeServerUrl("https://nas.lan/meowsync").url,
        )
    }

    @Test
    fun `currentLyricIndex binary search handles sorted duplicates offsets and sentinels`() {
        val synced = listOf(
            LyricLine(1_000L, "a"),
            LyricLine(3_000L, "b1"),
            LyricLine(3_000L, "b2"),
            LyricLine(6_000L, "c"),
        )
        assertEquals(-1, currentLyricIndex(synced, 500L, 0L))
        assertEquals(0, currentLyricIndex(synced, 1_000L, 0L))
        // Duplicate timestamp selects last matching line, matching indexOfLast semantics
        assertEquals(2, currentLyricIndex(synced, 3_000L, 0L))
        assertEquals(3, currentLyricIndex(synced, 5_500L, 500L))
        assertEquals(3, currentLyricIndex(synced, 99_000L, 0L))

        val plain = listOf(LyricLine(-1L, "plain1"), LyricLine(-1L, "plain2"))
        assertEquals(-1, currentLyricIndex(plain, 10_000L, 0L))
    }

    @Test
    fun `settings account UI follows session precedence over stale account snapshot`() {
        val staleUi = SettingsViewModel.UiState(
            session = SessionManager.SessionState.LOGGED_OUT,
            account = AccountInfo(
                authEnabled = true,
                authenticated = true,
                username = "alice",
                role = "admin",
            ),
        )
        assertEquals("未登录", settingsAccountSummary(staleUi))
        val rows = settingsSubRows(SettingsLeaf.Account, staleUi)
        assertFalse(rows.any { it.id == "logout" })
        assertTrue(rows.any { it.id == "login" })
    }
}
