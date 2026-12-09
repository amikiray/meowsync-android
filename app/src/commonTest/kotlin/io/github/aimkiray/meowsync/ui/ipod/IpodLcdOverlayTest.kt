package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import io.github.aimkiray.meowsync.ui.pixel.ipodDialogInitialFocusIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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

    @Test
    fun menuController_prioritizesOverlayOwnersOverLaterScreenOwnersAndRestoresLifo() {
        val controller = IpodMenuController()
        assertFalse(controller.hasOwner)
        assertFalse(controller.hasOverlayOwner)
        assertNull(controller.activeOwner)

        val events = mutableListOf<String>()
        val baseScreen = IpodMenuOwner(
            onStep = { events += "base:step" },
            onActivate = { events += "base:activate" },
            onLocalBack = {
                events += "base:back"
                true
            },
            isOverlay = false,
        )
        val overlay1 = IpodMenuOwner(
            onStep = { events += "overlay1:step" },
            onActivate = { events += "overlay1:activate" },
            onLocalBack = {
                events += "overlay1:back"
                true
            },
            isOverlay = true,
        )
        val laterScreen = IpodMenuOwner(
            onStep = { events += "later:step" },
            onActivate = { events += "later:activate" },
            onLocalBack = {
                events += "later:back"
                true
            },
            isOverlay = false,
        )
        val overlay2 = IpodMenuOwner(
            onStep = { events += "overlay2:step" },
            onActivate = { events += "overlay2:activate" },
            onLocalBack = {
                events += "overlay2:back"
                true
            },
            isOverlay = true,
        )

        val unregBase = controller.register(baseScreen)
        assertSame(baseScreen, controller.activeOwner)
        assertFalse(controller.hasOverlayOwner)

        val unregOverlay1 = controller.register(overlay1)
        assertSame(overlay1, controller.activeOwner)
        assertTrue(controller.hasOverlayOwner)

        // A non-overlay screen registering AFTER an open overlay must not steal wheel focus.
        val unregLater = controller.register(laterScreen)
        assertSame(overlay1, controller.activeOwner)
        assertTrue(controller.hasOverlayOwner)
        controller.activate()
        controller.localBack()
        assertEquals(listOf("overlay1:activate", "overlay1:back"), events)

        // A second overlay stacked on top wins via LIFO within the overlay tier.
        val unregOverlay2 = controller.register(overlay2)
        assertSame(overlay2, controller.activeOwner)
        assertTrue(controller.hasOverlayOwner)
        controller.activate()
        assertEquals(listOf("overlay1:activate", "overlay1:back", "overlay2:activate"), events)

        // Unregistering top overlay falls back to previous overlay.
        unregOverlay2()
        assertSame(overlay1, controller.activeOwner)
        assertTrue(controller.hasOverlayOwner)

        // Once all overlays unregister, control returns to the newest underlying non-overlay owner.
        unregOverlay1()
        assertFalse(controller.hasOverlayOwner)
        assertSame(laterScreen, controller.activeOwner)
        controller.activate()
        assertEquals(
            listOf("overlay1:activate", "overlay1:back", "overlay2:activate", "later:activate"),
            events,
        )

        unregLater()
        assertSame(baseScreen, controller.activeOwner)
        assertFalse(controller.hasOverlayOwner)

        unregBase()
        assertNull(controller.activeOwner)
        assertFalse(controller.hasOwner)
        assertFalse(controller.hasOverlayOwner)
    }
}
