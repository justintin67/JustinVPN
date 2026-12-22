package com.example.ui.components

import org.junit.Assert.*
import org.junit.Test

class LiquidTouchFieldTest {
    private fun settled(x: Float = 100f, y: Float = 100f) = LiquidTouchField().apply {
        radius = 100f
        follow(x, y)
        repeat(90) { advance(1f / 60f) }
    }
    private fun LiquidTouchField.point(x: Float, y: Float) = FloatArray(2).also { displace(x, y, it, 0) }

    @Test fun contactPushesTheExistingSurfaceOutward() {
        val field = settled()
        assertTrue(field.point(150f, 100f)[0] > 150f)
        assertTrue(field.point(50f, 100f)[0] < 50f)
        assertTrue(field.point(100f, 150f)[1] > 150f)
        assertTrue(field.point(100f, 50f)[1] < 50f)
        assertEquals(100f, field.point(100f, 100f)[0], 0.001f)
        assertEquals(900f, field.point(900f, 900f)[0], 0.001f)
    }

    @Test fun releaseSettlesLocallyWithoutJumpingOrDisappearing() {
        val field = settled(400f, 600f)
        val before = field.point(450f, 600f)[0]
        field.release()
        assertEquals(before, field.point(450f, 600f)[0], 0.001f)
        repeat(15) { field.advance(1f / 60f) }
        val during = field.point(450f, 600f)[0]
        assertTrue(during > 450f && during < before)
        assertEquals(0f, field.point(0f, 0f)[0], 0.001f)
        repeat(300) { field.advance(1f / 60f) }
        assertEquals(450f, field.point(450f, 600f)[0], 0.01f)
        assertFalse(field.isSettling)
    }

    @Test fun draggingContinuesAfterTheFirstDown() {
        val field = settled()
        field.follow(400f, 500f)
        repeat(10) { field.advance(1f / 60f) }
        assertTrue(field.influence(390f, 490f, 20f, 20f) > 0.9f)
        assertTrue(field.influence(90f, 90f, 20f, 20f) < 0.01f)
        assertTrue(field.point(450f, 500f)[0] > 450f)
    }

    @Test fun aSecondTouchDoesNotMoveTheReleasedContact() {
        val field = settled()
        field.release()
        val previous = field.point(150f, 100f)[0]
        field.follow(700f, 800f)
        assertEquals(previous, field.point(150f, 100f)[0], 0.001f)
        repeat(10) { field.advance(1f / 60f) }
        assertTrue(field.influence(90f, 90f, 20f, 20f) > 0.3f)
        assertTrue(field.influence(690f, 790f, 20f, 20f) > 0.3f)
    }

    @Test fun rapidGesturesAndSlowFramesStayFiniteAndBounded() {
        val field = settled()
        repeat(40) { i ->
            field.follow(i * 17f, i * 23f)
            field.advance(if (i % 3 == 0) 0.8f else 1f / 120f)
            val x = i * 17f + 50f
            val y = i * 23f
            val point = field.point(x, y)
            assertTrue(point.all { it.isFinite() })
            assertTrue(kotlin.math.abs(point[0] - x) <= 28.001f)
            if (i % 4 == 0) field.release()
        }
    }

    @Test fun reducedMotionKeepsAStationaryHighlightWithoutDeformation() {
        val field = LiquidTouchField().apply { reducedMotion = true; radius = 100f }
        field.follow(100f, 100f)
        assertArrayEquals(floatArrayOf(150f, 100f), field.point(150f, 100f), 0f)
        assertEquals(1f, field.influence(80f, 80f, 40f, 40f), 0f)
        field.release()
        assertFalse(field.isSettling)
    }

    @Test fun invalidPointerCoordinatesDoNotPoisonTheField() {
        val field = settled()
        val before = field.point(150f, 100f)
        field.follow(Float.NaN, Float.POSITIVE_INFINITY)
        assertArrayEquals(before, field.point(150f, 100f), 0f)
    }
}
