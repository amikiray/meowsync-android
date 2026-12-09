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
    fun statusBarBridgeTracksAppearanceAndSupportsReentrantUnsubscribe() {
        val prevDark = IosStatusBarAppearance.darkTheme
        val prevScheme = IosStatusBarAppearance.schemeOverride
        val prevHidden = IosStatusBarAppearance.statusBarHidden
        var calls = 0
        var reentrantCalls = 0
        lateinit var unsubscribe: () -> Unit
        lateinit var selfRemoving: () -> Unit
        unsubscribe = IosStatusBarAppearance.addListener {
            calls++
        }
        selfRemoving = IosStatusBarAppearance.addListener {
            reentrantCalls++
            // Must not deadlock or throw ConcurrentModificationException when unsubscribing inside callback.
            selfRemoving()
            assertEquals(IosStatusBarAppearance.darkTheme, IosStatusBarAppearance.darkTheme)
        }
        try {
            // Light LCD + Black iPod chassis: content stays light (false), status bar background is dark (true).
            IosStatusBarAppearance.update(dark = true, schemeOverride = false)
            assertTrue(IosStatusBarAppearance.darkTheme)
            assertEquals(false, IosStatusBarAppearance.schemeOverride)
            assertEquals(1, reentrantCalls)

            // Dark LCD + Silver iPod chassis: content stays dark (true), status bar background is light (false).
            IosStatusBarAppearance.update(dark = false, schemeOverride = true)
            assertFalse(IosStatusBarAppearance.darkTheme)
            assertEquals(true, IosStatusBarAppearance.schemeOverride)
            assertEquals(1, reentrantCalls) // selfRemoving stayed unsubscribed

            // System theme mode: darkTheme tracks chassis/letterbox orthogonally while schemeOverride stays null.
            IosStatusBarAppearance.update(dark = true, schemeOverride = null)
            assertTrue(IosStatusBarAppearance.darkTheme)
            assertNull(IosStatusBarAppearance.schemeOverride)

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
            selfRemoving()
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
    fun cacheClearSkipsSystemAndLiveUrlCacheDirectoriesOnly() {
        val bundleId = "io.github.aimkiray.meowsync.ios"
        assertTrue(shouldSkipIosCacheEntry("Snapshots", bundleId))
        assertTrue(shouldSkipIosCacheEntry("com.apple.nsurlsessiond", bundleId))
        assertTrue(shouldSkipIosCacheEntry("com.apple.dyld", bundleId))
        assertTrue(shouldSkipIosCacheEntry(bundleId, bundleId))
        assertFalse(shouldSkipIosCacheEntry("coil3_disk_cache", bundleId))
        assertFalse(shouldSkipIosCacheEntry("themepack-scratch", bundleId))
        assertFalse(shouldSkipIosCacheEntry(bundleId, null))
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
