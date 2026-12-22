package com.example.ui.components

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class LiquidGlassLensTest {
    private fun sample(x: Float, y: Float, pressure: Float = 0f) = FloatArray(2).also {
        LiquidGlassLens.sample(x, y, 350f, 76f, 24f, 1f, pressure, it)
    }

    @Test fun bevelBendsTheReflectionWhileTheCentreStaysQuiet() {
        assertTrue(sample(2f, 38f)[0] < 2f)
        assertTrue(sample(348f, 38f)[0] > 348f)
        assertTrue(sample(175f, 2f)[1] < 2f)
        assertTrue(abs(sample(175f, 38f)[1] - 38f) < 0.1f)
    }

    @Test fun roundedCornersAreSymmetricAndFinite() {
        val top = sample(7f, 7f)
        val bottom = sample(343f, 69f)
        assertEquals(350f, top[0] + bottom[0], 0.001f)
        assertEquals(76f, top[1] + bottom[1], 0.001f)
        for (x in 0..350 step 7) for (y in 0..76 step 4) {
            val p = sample(x.toFloat(), y.toFloat())
            assertTrue(p.all { it.isFinite() })
            assertTrue(abs(p[0] - x) <= 5f && abs(p[1] - y) <= 5f)
        }
    }

    @Test fun pressureSoftensTheBevelWithoutChangingDirection() {
        val resting = sample(2f, 38f)[0]
        val pressed = sample(2f, 38f, 1f)[0]
        assertTrue(pressed > resting && pressed < 2f)
    }

    @Test fun densityScalesRefractionInDpAndSmallControlsStayFinite() {
        val a = sample(7f, 7f)
        val b = FloatArray(2)
        LiquidGlassLens.sample(21f, 21f, 1050f, 228f, 72f, 3f, 0f, b)
        assertEquals(a[0] * 3f, b[0], 0.001f)
        assertEquals(a[1] * 3f, b[1], 0.001f)
        LiquidGlassLens.sample(1f, 1f, 2f, 2f, 24f, 1f, 0f, b)
        assertTrue(b.all { it.isFinite() })
    }
}
