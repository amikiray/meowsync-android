package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Frame-scoped wheel target. Visible LCD screens register; feature VMs
 * do not know about the wheel. Stale [unregister] must not clear a newer owner.
 */
@OptIn(ExperimentalAtomicApi::class)
class IpodMenuController {
    private val owner = AtomicReference<IpodMenuOwner?>(null)

    fun register(next: IpodMenuOwner): () -> Unit {
        owner.store(next)
        return {
            owner.compareAndSet(next, null)
        }
    }

    fun step(rotation: IpodWheelRotation) {
        owner.load()?.onStep?.invoke(rotation)
    }

    fun activate() {
        owner.load()?.onActivate?.invoke()
    }

    /** Center long-press is a first-class owner action (upstream centerlongclick). */
    fun longActivate() {
        owner.load()?.onLongActivate?.invoke()
    }

    /** @return true if a local child page consumed MENU/Back. */
    fun localBack(): Boolean = owner.load()?.onLocalBack?.invoke() == true

    val hasOwner: Boolean get() = owner.load() != null
}

class IpodMenuOwner(
    val onStep: (IpodWheelRotation) -> Unit,
    val onActivate: () -> Unit,
    val onLocalBack: () -> Boolean,
    val onLongActivate: () -> Unit = {},
)

val LocalIpodMenuController = staticCompositionLocalOf<IpodMenuController?> { null }

val LocalIpodPlaying = staticCompositionLocalOf { false }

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
    val step = rememberUpdatedState(onStep)
    val activate = rememberUpdatedState(onActivate)
    val back = rememberUpdatedState(onLocalBack)
    val longActivate = rememberUpdatedState(onLongActivate)
    DisposableEffect(controller, enabled) {
        if (controller == null || !enabled) {
            return@DisposableEffect onDispose { }
        }
        val owner = IpodMenuOwner(
            onStep = { step.value(it) },
            onActivate = { activate.value() },
            onLocalBack = { back.value() },
            onLongActivate = { longActivate.value() },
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
