package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IpodClickWheelTest {
    @Test
    fun angleDelta_wrapsToShortestArc() {
        assertNear(0f, wheelAngleDelta(0f, 0f))
        assertNear(0.2f, wheelAngleDelta(1f, 1.2f))
        val pi = PI.toFloat()
        val prev = pi - 0.1f
        val next = -pi + 0.1f
        val delta = wheelAngleDelta(prev, next)
        assertTrue(delta > 0f, "crossing +π → −π should be a short positive step, was $delta")
        assertNear(0.2f, delta, 0.02f)
        val back = wheelAngleDelta(next, prev)
        assertTrue(back < 0f)
        assertNear(-0.2f, back, 0.02f)
    }

    @Test
    fun rotateTicks_oneStepAndRemainder() {
        val step = wheelStepRadians(WHEEL_POINTER_STEP_DEG)
        val (acc0, tick0) = wheelRotateTicks(0f, step * 0.5f, step)
        assertEquals(0, tick0)
        assertNear(step * 0.5f, acc0)
        val (acc1, tick1) = wheelRotateTicks(acc0, step * 0.6f, step)
        assertEquals(1, tick1)
        assertNear(step * 0.1f, acc1, 0.001f)
        val (accN, tickN) = wheelRotateTicks(0f, -step, step)
        assertEquals(-1, tickN)
        assertNear(0f, accN)
        val (held, none) = wheelRotateTicks(1f, 1f, 0f)
        assertEquals(0, none)
        assertNear(2f, held)
        assertTrue(wheelStepRadians(WHEEL_TOUCH_STEP_DEG) > step)
    }

    @Test
    fun stepDegrees_matchTannervThresholds() {
        assertEquals(15f, WHEEL_POINTER_STEP_DEG)
        assertEquals(23f, WHEEL_TOUCH_STEP_DEG)
        assertEquals(400, WHEEL_MENU_LONG_PRESS_MS)
    }

    @Test
    fun menuGlyph_keepsSvgViewBoxAspect() {
        val menu = IpodClickWheelIcons.Menu
        assertEquals(61.dp, menu.defaultWidth)
        assertEquals(17.dp, menu.defaultHeight)
        assertEquals(61f, menu.viewportWidth)
        assertEquals(17f, menu.viewportHeight)
        assertEquals(45.dp, WheelMenuBox.first)
        assertEquals(17.dp, WheelMenuBox.second)
        val (inkW, inkH) = wheelSvgMeetSize(45f, 17f, 61f, 17f)
        assertEquals(45f, inkW)
        assertNear(45f * 17f / 61f, inkH, 0.001f)
        val rewind = IpodClickWheelIcons.Rewind
        assertEquals(rewind.viewportWidth / rewind.viewportHeight, rewind.defaultWidth.value / rewind.defaultHeight.value)
        val play = IpodClickWheelIcons.PlayPause
        assertEquals(play.viewportWidth / play.viewportHeight, play.defaultWidth.value / play.defaultHeight.value)
    }

    @Test
    fun regions_centerRingAndOutside() {
        val outer = 100f
        val inner = 40f
        assertEquals(WheelRegion.Center, wheelPointerRegion(0f, 0f, outer, inner))
        assertEquals(WheelRegion.None, wheelPointerRegion(0f, 120f, outer, inner))
        assertEquals(WheelRegion.None, wheelPointerRegion(10f, 10f, 0f, 0f))
        assertEquals(WheelRegion.Next, wheelPointerRegion(80f, 0f, outer, inner))
        assertEquals(WheelRegion.Previous, wheelPointerRegion(-80f, 0f, outer, inner))
        assertEquals(WheelRegion.PlayPause, wheelPointerRegion(0f, 80f, outer, inner))
        assertEquals(WheelRegion.Menu, wheelPointerRegion(0f, -80f, outer, inner))
        assertEquals(WheelRegion.Center, wheelPointerRegion(30f, 0f, outer, inner))
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
