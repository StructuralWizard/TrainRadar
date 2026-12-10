package com.metranos.trainradar.nativeapp.ui.theme

import androidx.compose.animation.core.KeyframesSpec
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    private val on = Motion(reduced = false)
    private val off = Motion.fromScale(0f)

    @Test
    fun tokensAreTheSpecs() {
        assertEquals(120, (on.quick<Float>() as TweenSpec).durationMillis)
        assertEquals(220, (on.base<Float>() as TweenSpec).durationMillis)
        assertEquals(Motion.Emphasized, (on.base<Float>() as TweenSpec).easing)
        val sheet = on.sheet<Float>() as SpringSpec
        assertEquals(0.82f, sheet.dampingRatio)
        assertEquals(380f, sheet.stiffness)
        assertEquals(420, (on.pop() as KeyframesSpec).config.durationMillis)
        assertEquals(1200, (on.ping().animation as TweenSpec).durationMillis)
        assertTrue(on.loops)
    }

    @Test
    fun staggerIsThirtyMsForTheFirstEight() {
        assertEquals(listOf(0, 30, 60, 90, 120, 150, 180, 210, 240, 240), (0..9).map(on::staggerDelayMs))
    }

    @Test
    fun removeAnimationsMeansShortFadesAndNoLoops() {
        assertFalse(Motion.fromScale(1f).reduced)
        assertFalse(Motion.fromScale(0.5f).reduced)
        assertTrue(off.reduced)
        assertFalse(off.loops)
        for (spec in listOf(off.quick<Float>(), off.base<Float>(), off.sheet<Float>())) {
            val t = spec as TweenSpec
            assertTrue(t.durationMillis <= Motion.REDUCED_MS)
            assertEquals(0, t.delay)
        }
        assertTrue(off.pop() is SnapSpec)
        assertEquals(List(10) { 0 }, (0..9).map(off::staggerDelayMs))
    }
}
