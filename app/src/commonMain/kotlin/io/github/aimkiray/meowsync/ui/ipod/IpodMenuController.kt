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

    fun step(delta: Int) {
        owner?.onStep?.invoke(delta)
    }

    fun activate() {
        owner?.onActivate?.invoke()
    }

    /** @return true if a local child page consumed MENU/Back. */
    fun localBack(): Boolean = owner?.onLocalBack?.invoke() == true

    val hasOwner: Boolean get() = owner != null
}

class IpodMenuOwner(
    val onStep: (Int) -> Unit,
    val onActivate: () -> Unit,
    val onLocalBack: () -> Boolean,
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

@Composable
fun IpodMenuTarget(
    enabled: Boolean = true,
    onStep: (Int) -> Unit,
    onActivate: () -> Unit,
    onLocalBack: () -> Boolean = { false },
) {
    val controller = LocalIpodMenuController.current
    val step = rememberUpdatedState(onStep)
    val activate = rememberUpdatedState(onActivate)
    val back = rememberUpdatedState(onLocalBack)
    DisposableEffect(controller, enabled) {
        if (controller == null || !enabled) {
            return@DisposableEffect onDispose { }
        }
        val owner = IpodMenuOwner(
            onStep = { step.value(it) },
            onActivate = { activate.value() },
            onLocalBack = { back.value() },
        )
        val unregister = controller.register(owner)
        onDispose { unregister() }
    }
}
