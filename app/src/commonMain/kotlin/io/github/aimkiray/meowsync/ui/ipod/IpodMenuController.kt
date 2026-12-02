package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Frame-scoped wheel target. Visible LCD screens register; feature VMs
 * do not know about the wheel. Stale [unregister] must not clear a newer owner.
 */
class IpodMenuController {
    @Volatile
    private var owner: IpodMenuOwner? = null

    fun register(next: IpodMenuOwner): () -> Unit {
        owner = next
        return {
            if (owner === next) owner = null
        }
    }

    fun step(rotation: IpodWheelRotation) {
        owner?.onStep?.invoke(rotation)
    }

    fun activate() {
        owner?.onActivate?.invoke()
    }

    /** Center long-press is a first-class owner action (upstream centerlongclick). */
    fun longActivate() {
        owner?.onLongActivate?.invoke()
    }

    /** @return true if a local child page consumed MENU/Back. */
    fun localBack(): Boolean = owner?.onLocalBack?.invoke() == true

    val hasOwner: Boolean get() = owner != null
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

/**
 * Row/list selection target. It receives raw rotations from the owner pipeline and
 * installs the upstream velocity skip locally before invoking the count-based owner.
 */
@Composable
fun IpodMenuTarget(
    enabled: Boolean = true,
    onStep: (Int) -> Unit,
    onActivate: () -> Unit,
    onLocalBack: () -> Boolean = { false },
    onLongActivate: () -> Unit = {},
) {
    IpodRawMenuTarget(
        enabled = enabled,
        onStep = { rotation -> onStep(wheelSelectionDelta(rotation)) },
        onActivate = onActivate,
        onLocalBack = onLocalBack,
        onLongActivate = onLongActivate,
    )
}
