package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Frame-scoped wheel target backed by a LIFO owner stack. Visible LCD screens
 * register; feature VMs do not know about the wheel.
 *
 * Stack semantics solve overlapping navigation transitions:
 * - A stale [unregister] for an older owner removes only that entry, leaving a
 *   newer top owner untouched.
 * - A quick push+pop before the previous screen's exit transition disposes it
 *   pops the transient top owner and immediately restores the retained owner
 *   beneath it instead of leaving [activeOwner] null.
 */
@OptIn(ExperimentalAtomicApi::class)
class IpodMenuController {
    private val owners = AtomicReference<List<IpodMenuOwner>>(emptyList())

    val activeOwner: IpodMenuOwner?
        get() {
            val list = owners.load()
            return list.lastOrNull { it.isOverlay } ?: list.lastOrNull()
        }

    val hasOverlayOwner: Boolean
        get() = owners.load().any { it.isOverlay }

    fun register(next: IpodMenuOwner): () -> Unit {
        while (true) {
            val current = owners.load()
            val updated = current.filterNot { it === next } + next
            if (owners.compareAndSet(current, updated)) break
        }
        return { unregister(next) }
    }

    fun unregister(target: IpodMenuOwner) {
        while (true) {
            val current = owners.load()
            val updated = current.filterNot { it === target }
            if (updated.size == current.size) return
            if (owners.compareAndSet(current, updated)) return
        }
    }

    fun step(rotation: IpodWheelRotation) {
        activeOwner?.onStep?.invoke(rotation)
    }

    fun activate() {
        activeOwner?.onActivate?.invoke()
    }

    /** Center long-press is a first-class owner action (upstream centerlongclick). */
    fun longActivate() {
        activeOwner?.onLongActivate?.invoke()
    }

    /** @return true if a local child page consumed MENU/Back. */
    fun localBack(): Boolean = activeOwner?.onLocalBack?.invoke() == true

    val hasOwner: Boolean get() = activeOwner != null
}

/**
 * Mutable synchronous holder for state reduced inside click-wheel callbacks.
 * A single fast touch sample can emit multiple synchronous ticks from
 * [WheelAngleAccumulator.advance] before Compose recomposes; updating this
 * holder immediately lets every tick reduce from the live state.
 */
internal class IpodLiveValue<T>(var value: T)

/**
 * Synchronous selection-index holder for click-wheel lists and menus. Synced to
 * the composition-resolved index on every recomposition, then advanced in place
 * on each synchronous tick so multi-tick bursts never drop steps.
 */
internal class IpodLiveSelectionIndex(initial: Int = -1) {
    var current: Int = initial

    fun sync(selectedIndex: Int) {
        current = selectedIndex
    }

    fun step(enabled: List<Boolean>, delta: Int): Int {
        val next = stepSelection(enabled, current, delta)
        current = next
        return next
    }

    fun stepClamped(size: Int, delta: Int): Int {
        if (size <= 0) {
            current = -1
            return -1
        }
        val next = (current.coerceIn(0, size - 1) + delta).coerceIn(0, size - 1)
        current = next
        return next
    }
}

@Composable
internal fun rememberLiveSelectionIndex(selectedIndex: Int): IpodLiveSelectionIndex {
    val holder = remember { IpodLiveSelectionIndex(selectedIndex) }
    SideEffect { holder.sync(selectedIndex) }
    return holder
}

class IpodMenuOwner(
    val onStep: (IpodWheelRotation) -> Unit,
    val onActivate: () -> Unit,
    val onLocalBack: () -> Boolean,
    val onLongActivate: () -> Unit = {},
    val isOverlay: Boolean = false,
)

val LocalIpodMenuController = staticCompositionLocalOf<IpodMenuController?> { null }

internal val LocalIpodInOverlay = staticCompositionLocalOf { false }

val LocalIpodPlaying = staticCompositionLocalOf { false }

/**
 * Whether the enclosing navigation destination is currently the active target
 * (`transition.targetState == EnterExitState.Visible`). Flipping to `false` on
 * frame 0 of `exitTransition`/`popExitTransition` lets [IpodRawMenuTarget]
 * relinquish wheel ownership immediately instead of hijacking input until exit
 * disposal finishes.
 */
val LocalIpodDestinationActive = compositionLocalOf { true }

class IpodHomePageHolder(
    initial: IpodHomePage = IpodHomePage.Main,
) {
    var page by mutableStateOf(initial)

    fun resetToMain() {
        page = IpodHomePage.Main
    }

    companion object {
        val Saver: Saver<IpodHomePageHolder, String> = Saver(
            save = { it.page.name },
            restore = { name ->
                IpodHomePageHolder(
                    IpodHomePage.entries.firstOrNull { it.name == name } ?: IpodHomePage.Main,
                )
            },
        )
    }
}

val LocalIpodHomePageHolder = staticCompositionLocalOf<IpodHomePageHolder?> { null }

/**
 * Raw wheel owner registration. Owners that are not row-selection menus
 * (Cover Flow, Now Playing scrub) must use this target so one emitted tick
 * stays exactly one owner step regardless of rotational velocity.
 */
@Composable
fun IpodRawMenuTarget(
    enabled: Boolean = true,
    onStep: (IpodWheelRotation) -> Unit,
    onActivate: () -> Unit,
    onLocalBack: () -> Boolean = { false },
    onLongActivate: () -> Unit = {},
) {
    val controller = LocalIpodMenuController.current
    val effectiveEnabled = enabled && LocalIpodDestinationActive.current
    val inOverlay = LocalIpodInOverlay.current
    val step = rememberUpdatedState(onStep)
    val activate = rememberUpdatedState(onActivate)
    val back = rememberUpdatedState(onLocalBack)
    val longActivate = rememberUpdatedState(onLongActivate)
    DisposableEffect(controller, effectiveEnabled, inOverlay) {
        if (controller == null || !effectiveEnabled) {
            return@DisposableEffect onDispose { }
        }
        val owner = IpodMenuOwner(
            onStep = { step.value(it) },
            onActivate = { activate.value() },
            onLocalBack = { back.value() },
            onLongActivate = { longActivate.value() },
            isOverlay = inOverlay,
        )
        val unregister = controller.register(owner)
        onDispose { unregister() }
    }
}

internal fun ipodMenuStepDelta(rotation: IpodWheelRotation, itemCount: Int): Int =
    if (itemCount <= 8) rotation.direction else wheelSelectionDelta(rotation)

/**
 * Row/list selection target. It receives raw rotations from the owner pipeline and
 * installs the upstream velocity skip locally (skipping acceleration on short menus
 * of <= 8 items to prevent accidental overshoot) before invoking the count-based owner.
 */
@Composable
fun IpodMenuTarget(
    enabled: Boolean = true,
    itemCount: Int = Int.MAX_VALUE,
    onStep: (Int) -> Unit,
    onActivate: () -> Unit,
    onLocalBack: () -> Boolean = { false },
    onLongActivate: () -> Unit = {},
) {
    val count = rememberUpdatedState(itemCount)
    IpodRawMenuTarget(
        enabled = enabled,
        onStep = { rotation -> onStep(ipodMenuStepDelta(rotation, count.value)) },
        onActivate = onActivate,
        onLocalBack = onLocalBack,
        onLongActivate = onLongActivate,
    )
}
