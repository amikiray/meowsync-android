package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpodClickWheelTest {
    @Test
    fun constants_matchUpstreamInputModel() {
        assertEquals(15f, WHEEL_POINTER_STEP_DEG)
        assertEquals(23f, WHEEL_TOUCH_STEP_DEG)
        assertEquals(5f, WHEEL_CLICK_SLOP_PX)
        assertEquals(15f, WHEEL_TOUCH_CLICK_SLOP_PX)
        assertEquals(500, WHEEL_LONG_PRESS_MS)
        assertEquals(500, WHEEL_MENU_LONG_PRESS_MS)
        assertEquals(250L, WHEEL_VELOCITY_TIMEOUT_MS)
        assertEquals(50L, WHEEL_CLICK_SUPPRESS_RESET_MS)
    }

    @Test
    fun roundedAngles_matchCssCoordinateConvention() {
        val center = Offset(110f, 110f)
        assertEquals(0, wheelAngleDegrees(Offset(210f, 110f), center))
        assertEquals(90, wheelAngleDegrees(Offset(110f, 210f), center))
        assertEquals(-90, wheelAngleDegrees(Offset(110f, 10f), center))
        assertEquals(180, wheelAngleDegrees(Offset(10f, 110f), center))
    }

    @Test
    fun normalizedAngleDelta_wrapsToShortestCircularStep() {
        assertEquals(0, wheelNormalizedAngleDelta(0))
        assertEquals(55, wheelNormalizedAngleDelta(55))
        assertEquals(-55, wheelNormalizedAngleDelta(-55))
        assertEquals(180, wheelNormalizedAngleDelta(180))
        assertEquals(180, wheelNormalizedAngleDelta(-180))
        assertEquals(-179, wheelNormalizedAngleDelta(181))
        assertEquals(179, wheelNormalizedAngleDelta(-181))
        assertEquals(-10, wheelNormalizedAngleDelta(350))
        assertEquals(10, wheelNormalizedAngleDelta(-350))
        assertEquals(0, wheelNormalizedAngleDelta(360))
        assertEquals(0, wheelNormalizedAngleDelta(-360))
    }

    @Test
    fun scrollDirection_preservesFastSpinAndHandlesWraparound() {
        assertEquals(1, wheelScrollDirection(17, WHEEL_POINTER_STEP_DEG))
        assertEquals(-1, wheelScrollDirection(-17, WHEEL_POINTER_STEP_DEG))
        // Brisk spins past 2×threshold must keep their true direction (not invert).
        assertEquals(1, wheelScrollDirection(55, WHEEL_TOUCH_STEP_DEG))
        assertEquals(-1, wheelScrollDirection(-55, WHEEL_TOUCH_STEP_DEG))
        assertEquals(1, wheelScrollDirection(179, WHEEL_POINTER_STEP_DEG))
        assertEquals(-1, wheelScrollDirection(-179, WHEEL_POINTER_STEP_DEG))
        // Real ±180° wraparound deltas (> 180° raw) step along the short arc.
        assertEquals(-1, wheelScrollDirection(350, WHEEL_TOUCH_STEP_DEG))
        assertEquals(1, wheelScrollDirection(-350, WHEEL_TOUCH_STEP_DEG))
    }

    @Test
    fun angleAccumulator_preservesRemainderAndEmitsMultiTickFastSpin() {
        val acc = WheelAngleAccumulator(WHEEL_TOUCH_STEP_DEG)
        val ticks = mutableListOf<Int>()
        acc.advance(0) { ticks += it }
        acc.advance(15) { ticks += it }
        assertEquals(emptyList(), ticks)
        // +15 more => 30° accumulated => 1 tick, 7° remainder preserved.
        acc.advance(30) { ticks += it }
        assertEquals(listOf(1), ticks)
        // +16 more => 23° accumulated => 2nd tick fires cleanly without dropped remainder.
        acc.advance(46) { ticks += it }
        assertEquals(listOf(1, 1), ticks)

        // Fast single-frame spin (+55° from 46° -> 101°) emits 2 ticks and keeps 9° remainder.
        ticks.clear()
        acc.advance(101) { ticks += it }
        assertEquals(listOf(1, 1), ticks)
        acc.advance(115) { ticks += it } // +14 + 9 = 23° => 1 more tick
        assertEquals(listOf(1, 1, 1), ticks)
    }

    @Test
    fun angleAccumulator_handlesWraparoundResetAndDefensiveCap() {
        val acc = WheelAngleAccumulator(WHEEL_TOUCH_STEP_DEG)
        val ticks = mutableListOf<Int>()
        // Clockwise across +180/-180 seam: 170° -> -165° is +25°.
        acc.advance(170) { ticks += it }
        acc.advance(-165) { ticks += it }
        assertEquals(listOf(1), ticks)

        // Counter-clockwise across -180/+180 seam: -170° -> 165° is -25°.
        acc.reset()
        ticks.clear()
        acc.advance(-170) { ticks += it }
        acc.advance(165) { ticks += it }
        assertEquals(listOf(-1), ticks)

        // Defensive cap limits emitted ticks per sample and clears excess remainder
        // so stationary or slightly reversed follow-up samples emit zero phantom ticks.
        val fineAcc = WheelAngleAccumulator(5f)
        val burst = mutableListOf<Int>()
        fineAcc.advance(0) { burst += it }
        fineAcc.advance(120) { burst += it }
        assertEquals(WHEEL_ACCUMULATOR_MAX_TICKS_PER_SAMPLE, burst.size)
        assertTrue(burst.all { it == 1 })
        assertTrue(abs(fineAcc.accumulatedDeg) < 5f)
        assertEquals(0f, fineAcc.accumulatedDeg)

        burst.clear()
        fineAcc.advance(120) { burst += it }
        fineAcc.advance(118) { burst += it }
        assertEquals(emptyList(), burst)
    }

    @Test
    fun angleDeadZone_guardsCenterSingularityMicroJitter() {
        val center = Offset(110f, 110f)
        val centerRadiusPx = 45f
        val boundary = centerRadiusPx * WHEEL_CENTER_DEAD_ZONE_RATIO // 20.25f
        assertTrue(wheelInAngleDeadZone(center, center, centerRadiusPx))
        assertTrue(wheelInAngleDeadZone(Offset(113f, 108f), center, centerRadiusPx))
        assertTrue(wheelInAngleDeadZone(Offset(110f + boundary - 0.5f, 110f), center, centerRadiusPx))
        assertFalse(wheelInAngleDeadZone(Offset(110f + boundary, 110f), center, centerRadiusPx))
        assertFalse(wheelInAngleDeadZone(Offset(180f, 110f), center, centerRadiusPx))
        assertFalse(wheelInAngleDeadZone(center, center, 0f))
    }

    @Test
    fun trackAngleSample_deadZoneEntryResetsAnchorAcrossCenter() {
        val center = Offset(110f, 110f)
        val centerRadiusPx = 45f
        val acc = WheelAngleAccumulator(WHEEL_TOUCH_STEP_DEG)
        val ticks = mutableListOf<Int>()

        // Start on ring at right (0°), nudge slightly below threshold (~12°).
        wheelTrackAngleSample(Offset(180f, 110f), center, centerRadiusPx, acc) { ticks += it }
        wheelTrackAngleSample(Offset(178f, 125f), center, centerRadiusPx, acc) { ticks += it }
        assertEquals(emptyList(), ticks)

        // Drag through center dead-zone: resets anchor and remainder.
        wheelTrackAngleSample(center, center, centerRadiusPx, acc) { ticks += it }
        assertEquals(0f, acc.accumulatedDeg)

        // Exit on opposite side (180°): re-anchors with zero phantom jump ticks.
        wheelTrackAngleSample(Offset(40f, 110f), center, centerRadiusPx, acc) { ticks += it }
        assertEquals(emptyList(), ticks)

        // Continue rotating clockwise ~25° from 180° (-155°): emits one clean tick.
        wheelTrackAngleSample(Offset(46f, 80f), center, centerRadiusPx, acc) { ticks += it }
        assertEquals(listOf(1), ticks)
    }

    @Test
    fun velocityTiers_matchRockboxUpstream() {
        assertEquals(1, wheelVelocitySkip(0f))
        assertEquals(1, wheelVelocitySkip(5.99f))
        assertEquals(3, wheelVelocitySkip(6f))
        assertEquals(3, wheelVelocitySkip(9.99f))
        assertEquals(5, wheelVelocitySkip(10f))
        assertEquals(5, wheelVelocitySkip(13.99f))
        assertEquals(8, wheelVelocitySkip(14f))
    }

    @Test
    fun velocitySkip_isScopedToSelectionOwners_notRawOwners() {
        val fast = IpodWheelRotation(direction = 1, velocity = 14f)
        assertEquals(8, wheelSelectionDelta(fast))
        assertEquals(-8, wheelSelectionDelta(fast.copy(direction = -1)))

        // Cover Flow consumes the raw direction. Even at the highest velocity tier,
        // one emitted wheel tick moves exactly one album rather than 3/5/8 albums.
        assertEquals(5, stepCoverIndex(count = 10, current = 4, delta = fast.direction))
        assertEquals(3, stepCoverIndex(count = 10, current = 4, delta = -fast.direction))
    }

    @Test
    fun velocitySmoothing_matchesUpstreamFormulaAndResets() {
        var now = 0L
        val tracker = WheelVelocityTracker { now }
        assertEquals(0f, tracker.tick(1))

        now = 100
        assertNear(0.625f, tracker.tick(1))
        now = 200
        assertNear((15f * 0.625f + 10f) / 16f, tracker.tick(1))

        now = 300
        assertEquals(0f, tracker.tick(-1), "direction reversal resets velocity")
        now = 551
        assertEquals(0f, tracker.tick(-1), "gap over 250 ms resets velocity")
    }

    @Test
    fun velocitySmoothing_sameMillisecondBurstStaysFiniteAndDecays() {
        var now = 0L
        val tracker = WheelVelocityTracker { now }
        assertEquals(0f, tracker.tick(1))

        // Synchronous multi-tick burst within the same millisecond (elapsed == 0L).
        val burst1 = tracker.tick(1)
        val burst2 = tracker.tick(1)
        assertTrue(burst1.isFinite() && burst1 > 0f)
        assertNear(WHEEL_VELOCITY_MAX_INSTANT_RATE / 16f, burst1)
        assertTrue(burst2.isFinite() && burst2 > burst1)

        // Subsequent slower tick (elapsed = 200ms => instantRate 5f) decays cleanly.
        now = 200L
        val decayed = tracker.tick(1)
        assertTrue(decayed.isFinite() && decayed < burst2)
    }

    @Test
    fun hitboxes_arePaddedRectanglesNotRingSectors() {
        val boxes = wheelHitboxes(220f, 90f)
        assertNear(69f, boxes.menu.right - boxes.menu.left)
        assertNear(41f, boxes.menu.bottom - boxes.menu.top)
        assertNear(49f, boxes.previous.right - boxes.previous.left)
        assertNear(40f, boxes.previous.bottom - boxes.previous.top)
        assertNear(49f, boxes.next.right - boxes.next.left)
        assertNear(40f, boxes.next.bottom - boxes.next.top)
        assertNear(51f, boxes.playPause.right - boxes.playPause.left)
        assertNear(39f, boxes.playPause.bottom - boxes.playPause.top)

        assertEquals(WheelRegion.Menu, wheelPointerRegion(110f, 20f, 220f, 90f))
        assertEquals(WheelRegion.Previous, wheelPointerRegion(48f, 90f, 220f, 90f))
        assertEquals(WheelRegion.None, wheelPointerRegion(50f, 90f, 220f, 90f))
        assertEquals(WheelRegion.Next, wheelPointerRegion(210f, 110f, 220f, 90f))
        assertEquals(WheelRegion.PlayPause, wheelPointerRegion(110f, 210f, 220f, 90f))
        assertEquals(WheelRegion.Center, wheelPointerRegion(110f, 110f, 220f, 90f))
        assertEquals(WheelRegion.None, wheelPointerRegion(221f, 110f, 220f, 90f))
    }

    @Test
    fun hitboxes_scaleProportionallyWithWheelDiameterWithoutCenterOverlap() {
        for (diameter in listOf(176f, 220f, 288f)) {
            val centerDiameter = diameter * IpodCenterRatio
            val scale = diameter / WHEEL_GLYPH_REF_DP
            val boxes = wheelHitboxes(diameter, centerDiameter)
            assertNear(69f * scale, boxes.menu.right - boxes.menu.left, tol = 0.01f)
            assertNear(41f * scale, boxes.menu.bottom - boxes.menu.top, tol = 0.01f)
            assertNear(49f * scale, boxes.previous.right - boxes.previous.left, tol = 0.01f)
            assertNear(51f * scale, boxes.playPause.right - boxes.playPause.left, tol = 0.01f)

            // No edge hitbox may intrude into the center button disc.
            val centerTop = boxes.centerY - boxes.centerRadius
            val centerBottom = boxes.centerY + boxes.centerRadius
            val centerLeft = boxes.centerX - boxes.centerRadius
            val centerRight = boxes.centerX + boxes.centerRadius
            assertTrue(boxes.menu.bottom < centerTop, "menu overlaps center at diameter=$diameter")
            assertTrue(boxes.playPause.top > centerBottom, "playPause overlaps center at diameter=$diameter")
            assertTrue(boxes.previous.right < centerLeft, "previous overlaps center at diameter=$diameter")
            assertTrue(boxes.next.left > centerRight, "next overlaps center at diameter=$diameter")

            // Points near the inner half of each scaled button still resolve to that button.
            assertEquals(WheelRegion.Menu, wheelPointerRegion(boxes.centerX, boxes.menu.bottom - 1f, diameter, centerDiameter))
            assertEquals(WheelRegion.Previous, wheelPointerRegion(boxes.previous.right - 1f, boxes.centerY, diameter, centerDiameter))
            assertEquals(WheelRegion.Next, wheelPointerRegion(boxes.next.left + 1f, boxes.centerY, diameter, centerDiameter))
            assertEquals(WheelRegion.PlayPause, wheelPointerRegion(boxes.centerX, boxes.playPause.top + 1f, diameter, centerDiameter))
            assertEquals(WheelRegion.Center, wheelPointerRegion(boxes.centerX, boxes.centerY, diameter, centerDiameter))
        }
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
    }

    @Test
    fun centerButtonInsetStops_areSmoothMonotonicGaussianCurve() {
        val silver = ipodCenterButtonInsetStops(IpodSilverChrome.wheelInnerTop)
        val black = ipodCenterButtonInsetStops(IpodBlackChrome.wheelInnerTop)
        for ((label, stops, expectedRgb) in listOf(
            Triple("silver", silver, IpodSilverChrome.wheelInnerTop),
            Triple("black", black, IpodBlackChrome.wheelInnerTop),
        )) {
            assertEquals(11, stops.size, "$label stop count")
            assertNear(0f, stops.first().first)
            assertNear(0.19f, stops.first().second.alpha, tol = 0.003f)
            assertNear(1f, stops.last().first)
            assertNear(0.785f, stops.last().second.alpha, tol = 0.003f)
            for (i in stops.indices) {
                val (pos, color) = stops[i]
                assertTrue(pos in 0f..1f, "$label stop $i pos=$pos")
                assertTrue(color.alpha in 0f..1f, "$label stop $i alpha=${color.alpha}")
                assertNear(expectedRgb.red, color.red)
                assertNear(expectedRgb.green, color.green)
                assertNear(expectedRgb.blue, color.blue)
                if (i > 0) {
                    val (prevPos, prevColor) = stops[i - 1]
                    assertTrue(pos > prevPos, "$label stop $i pos must strictly increase")
                    val deltaAlpha = color.alpha - prevColor.alpha
                    assertTrue(deltaAlpha > 0f, "$label stop $i alpha must strictly increase")
                    assertTrue(deltaAlpha <= 0.10f, "$label stop $i deltaAlpha=$deltaAlpha too abrupt")
                }
            }
        }
        // Silver (#BFBFBF) and Black (#323232) share the exact CSS `0px 1em 3em inset` profile.
        for (i in silver.indices) {
            assertNear(silver[i].first, black[i].first)
            assertNear(silver[i].second.alpha, black[i].second.alpha)
        }
    }

    private fun assertNear(expected: Float, actual: Float, tol: Float = 0.0001f) {
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")
    }
}
