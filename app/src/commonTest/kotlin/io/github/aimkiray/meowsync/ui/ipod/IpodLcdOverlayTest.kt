package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import io.github.aimkiray.meowsync.ui.pixel.ipodDialogInitialFocusIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IpodLcdOverlayTest {

    @Test
    fun host_maintainsLifoOrderUpdatesInPlaceAndUnregistersTarget() {
        val host = IpodLcdOverlayHost()
        assertTrue(host.entries.isEmpty())

        val first: @Composable () -> Unit = {}
        val second: @Composable () -> Unit = {}
        val firstUpdated: @Composable () -> Unit = {}

        host.register("a", first)
        host.register("b", second)
        assertEquals(listOf("a", "b"), host.entries.map { it.id })
        assertSame(first, host.entries[0].contentState.value)
        assertSame(second, host.entries[1].contentState.value)

        // Updating an existing id refreshes content in place without reordering.
        host.register("a", firstUpdated)
        assertEquals(listOf("a", "b"), host.entries.map { it.id })
        assertSame(firstUpdated, host.entries[0].contentState.value)
        assertSame(second, host.entries[1].contentState.value)

        // Unregister removes only the targeted entry.
        host.unregister("a")
        assertEquals(listOf("b"), host.entries.map { it.id })
        assertSame(second, host.entries[0].contentState.value)

        // Unregistering a missing id is a safe no-op.
        host.unregister("missing")
        assertEquals(listOf("b"), host.entries.map { it.id })

        host.unregister("b")
        assertTrue(host.entries.isEmpty())
    }

    @Test
    fun dialogInitialFocusIndex_protectsDestructiveAndFocusesConfirmOtherwise() {
        assertEquals(
            0,
            ipodDialogInitialFocusIndex(
                hasDismiss = true,
                hasConfirm = true,
                confirmDestructive = true,
            ),
        )
        assertEquals(
            1,
            ipodDialogInitialFocusIndex(
                hasDismiss = true,
                hasConfirm = true,
                confirmDestructive = false,
            ),
        )
        assertEquals(
            0,
            ipodDialogInitialFocusIndex(
                hasDismiss = true,
                hasConfirm = false,
                confirmDestructive = false,
            ),
        )
        assertEquals(
            0,
            ipodDialogInitialFocusIndex(
                hasDismiss = false,
                hasConfirm = true,
                confirmDestructive = true,
            ),
        )
        assertEquals(
            -1,
            ipodDialogInitialFocusIndex(
                hasDismiss = false,
                hasConfirm = false,
                confirmDestructive = false,
            ),
        )
    }
}
