package com.example.ui.components

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Rounded-rectangle lens: refraction lives at the bevel, never in the text layer. */
internal object LiquidGlassLens {
    fun sample(x: Float, y: Float, width: Float, height: Float, radius: Float,
               density: Float, pressure: Float, out: FloatArray) {
        val r = radius.coerceIn(0f, min(width, height) * 0.5f)
        val cx = x - width * 0.5f
        val cy = y - height * 0.5f
        val qx = abs(cx) - (width * 0.5f - r)
        val qy = abs(cy) - (height * 0.5f - r)
        val px = max(qx, 0f)
        val py = max(qy, 0f)
        val length = sqrt(px * px + py * py)
        val distance = length + min(max(qx, qy), 0f) - r
        val sx = if (cx < 0f) -1f else 1f
        val sy = if (cy < 0f) -1f else 1f
        val nx = if (length > 0.0001f) px / length * sx else if (qx > qy) sx else 0f
        val ny = if (length > 0.0001f) py / length * sy else if (qy >= qx) sy else 0f
        val bevel = max(7f * density, r * 0.35f)
        val bend = 5f * density * exp(-abs(distance) / bevel) * (1f - pressure.coerceIn(0f, 1f) * 0.28f)
        out[0] = x + nx * bend
        out[1] = y + ny * bend
    }
}
