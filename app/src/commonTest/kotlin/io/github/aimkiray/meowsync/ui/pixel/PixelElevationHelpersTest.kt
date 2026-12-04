package io.github.aimkiray.meowsync.ui.pixel

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class PixelElevationHelpersTest {
    @Test
    fun iconButtonPressOffset_translatesOnlyWhenPressedEnabledBoxedAndElevated() {
        assertEquals(
            4.dp,
            pixelIconButtonPressOffsetDp(
                pressed = true,
                enabled = true,
                boxed = true,
                elevated = true,
                softChrome = false,
            ),
        )
        assertEquals(
            2.dp,
            pixelIconButtonPressOffsetDp(
                pressed = true,
                enabled = true,
                boxed = true,
                elevated = true,
                softChrome = true,
            ),
        )
        assertEquals(
            0.dp,
            pixelIconButtonPressOffsetDp(
                pressed = true,
                enabled = true,
                boxed = true,
                elevated = false,
                softChrome = false,
            ),
        )
        assertEquals(
            0.dp,
            pixelIconButtonPressOffsetDp(
                pressed = false,
                enabled = true,
                boxed = true,
                elevated = true,
                softChrome = false,
            ),
        )
        assertEquals(
            0.dp,
            pixelIconButtonPressOffsetDp(
                pressed = true,
                enabled = false,
                boxed = true,
                elevated = true,
                softChrome = false,
            ),
        )
        assertEquals(
            0.dp,
            pixelIconButtonPressOffsetDp(
                pressed = true,
                enabled = true,
                boxed = false,
                elevated = true,
                softChrome = false,
            ),
        )
    }

    @Test
    fun dialogShadowPadding_matchesSoftChromeShadowOffset() {
        assertEquals(4.dp, pixelDialogShadowPadding(softChrome = false))
        assertEquals(2.dp, pixelDialogShadowPadding(softChrome = true))
    }
}
