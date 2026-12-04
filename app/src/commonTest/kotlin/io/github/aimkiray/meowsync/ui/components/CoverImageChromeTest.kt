package io.github.aimkiray.meowsync.ui.components

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.PixelCornerShape
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CoverImageChromeTest {
    @Test
    fun ipod_withoutExplicitShape_isRectangle() {
        assertEquals(RectangleShape, coverImageShape(true, null, 3, 8.dp))
        assertEquals(RectangleShape, coverImageShape(true, null, -1, 6.dp))
    }

    @Test
    fun ipod_explicitShape_isPreserved() {
        assertEquals(CircleShape, coverImageShape(true, CircleShape, -1, 6.dp))
        assertEquals(RectangleShape, coverImageShape(true, RectangleShape, 3, 8.dp))
    }

    @Test
    fun pixel_usesCornerSteps() {
        assertEquals(
            PixelCornerShape(steps = 3, step = 2.dp),
            coverImageShape(false, null, 3, 8.dp),
        )
        assertEquals(
            PixelCornerShape(steps = 2, step = 2.dp),
            coverImageShape(false, null, -1, 6.dp),
        )
        assertEquals(
            PixelCornerShape(steps = 3, step = 2.dp),
            coverImageShape(false, null, -1, 8.dp),
        )
        assertTrue(coverImageShape(false, CircleShape, -1, 6.dp) === CircleShape)
    }

    @Test
    fun filter_ipodIsNotNone() {
        assertEquals(FilterQuality.Low, coverImageFilterQuality(true))
        assertEquals(FilterQuality.None, coverImageFilterQuality(false))
        assertTrue(coverImageFilterQuality(true) != FilterQuality.None)
    }
}
