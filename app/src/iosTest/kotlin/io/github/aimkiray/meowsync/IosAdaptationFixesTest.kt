@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.aimkiray.meowsync

import io.github.aimkiray.meowsync.core.data.applicationSupportDirectoryPath
import io.github.aimkiray.meowsync.core.util.platformCoverFileUrl
import io.github.aimkiray.meowsync.core.util.shouldSkipIosCacheEntry
import io.github.aimkiray.meowsync.feature.settings.ipodFullscreenSupported
import io.github.aimkiray.meowsync.ui.theme.IosStatusBarAppearance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey

class IosAdaptationFixesTest {

    @Test
    fun ipodFullscreenIsSupportedOnIos() {
        assertTrue(ipodFullscreenSupported)
    }

    @Test
    fun statusBarBridgeSeparatesWindowSchemeFromContentSchemeAndUnsubscribesCleanly() {
        val prevDark = IosStatusBarAppearance.darkTheme
        val prevScheme = IosStatusBarAppearance.schemeOverride
        val prevHidden = IosStatusBarAppearance.statusBarHidden
        var calls = 0
        lateinit var unsubscribe: () -> Unit
        unsubscribe = IosStatusBarAppearance.addListener {
            calls++
        }
        try {
            // Light LCD + Black iPod chassis: content stays light (false), status bar window must be dark (true).
            IosStatusBarAppearance.update(dark = true, schemeOverride = false)
            assertTrue(IosStatusBarAppearance.darkTheme)
            assertEquals(false, IosStatusBarAppearance.schemeOverride)
            assertEquals(true, IosStatusBarAppearance.windowSchemeOverride)

            // Dark LCD + Silver iPod chassis: content stays dark (true), status bar window must be light (false).
            IosStatusBarAppearance.update(dark = false, schemeOverride = true)
            assertFalse(IosStatusBarAppearance.darkTheme)
            assertEquals(true, IosStatusBarAppearance.schemeOverride)
            assertEquals(false, IosStatusBarAppearance.windowSchemeOverride)

            // System theme mode: windowSchemeOverride stays null so isSystemInDarkTheme() never self-locks.
            IosStatusBarAppearance.update(dark = true, schemeOverride = null)
            assertTrue(IosStatusBarAppearance.darkTheme)
            assertNull(IosStatusBarAppearance.schemeOverride)
            assertNull(IosStatusBarAppearance.windowSchemeOverride)

            // Fullscreen toggle notifies only on change.
            val beforeFs = calls
            IosStatusBarAppearance.updateFullscreen(!prevHidden)
            assertEquals(!prevHidden, IosStatusBarAppearance.statusBarHidden)
            assertEquals(beforeFs + 1, calls)
            IosStatusBarAppearance.updateFullscreen(!prevHidden)
            assertEquals(beforeFs + 1, calls)

            // Unsubscribe stops further notifications and is idempotent.
            unsubscribe()
            unsubscribe()
            val afterUnsub = calls
            IosStatusBarAppearance.updateFullscreen(prevHidden)
            assertEquals(afterUnsub, calls)
        } finally {
            unsubscribe()
            IosStatusBarAppearance.update(prevDark, prevScheme)
            IosStatusBarAppearance.updateFullscreen(prevHidden)
        }
    }

    @Test
    fun coverFileUrlEncodesSlashesInsideTrackId() {
        val url = platformCoverFileUrl("https://music.example.com", "file_dir/sub/song", 42L)
        assertEquals(
            "https://music.example.com/downloads/songs/file_dir%2Fsub%2Fsong/file?playlistId=local_uploads&kind=cover&v=42",
            url,
        )
    }

    @Test
    fun cacheClearSkipsSystemManagedDirectoriesOnly() {
        assertTrue(shouldSkipIosCacheEntry("Snapshots"))
        assertTrue(shouldSkipIosCacheEntry("com.apple.nsurlsessiond"))
        assertTrue(shouldSkipIosCacheEntry("com.apple.dyld"))
        assertFalse(shouldSkipIosCacheEntry("coil3_disk_cache"))
        assertFalse(shouldSkipIosCacheEntry("themepack-scratch"))
        assertFalse(shouldSkipIosCacheEntry("io.github.aimkiray.meowsync.ios"))
    }

    @Test
    fun applicationSupportDirectoryIsExcludedFromBackup() {
        val path = applicationSupportDirectoryPath()
        val url = NSURL.fileURLWithPath(path)
        val excluded = memScoped {
            val out = alloc<ObjCObjectVar<Any?>>()
            val ok = url.getResourceValue(out.ptr, forKey = NSURLIsExcludedFromBackupKey, error = null)
            assertTrue(ok)
            (out.value as? NSNumber)?.boolValue ?: false
        }
        assertTrue(excluded)
    }
}
