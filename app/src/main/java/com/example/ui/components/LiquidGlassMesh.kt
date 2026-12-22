package com.example.ui.components

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.ceil

/** Small reusable mesh per surface. No bitmaps or arrays are allocated during a draw. */
internal class LiquidGlassMesh(private val width: Float, private val height: Float,
                               private val radius: Float, private val density: Float) {
    private val columns = ceil(width / (12f * density)).toInt().coerceIn(6, 32)
    private val rows = ceil(height / (12f * density)).toInt().coerceIn(4, 36)
    private val vertices = FloatArray((columns + 1) * (rows + 1) * 2)
    private val texture = FloatArray(vertices.size)
    private val sample = FloatArray(2)
    private val displaced = FloatArray(2)
    private val indices = ShortArray(columns * rows * 6)

    init {
        for (row in 0..rows) for (column in 0..columns) {
            val index = (row * (columns + 1) + column) * 2
            vertices[index] = width * column / columns
            vertices[index + 1] = height * row / rows
        }
        var index = 0
        for (row in 0 until rows) for (column in 0 until columns) {
            val a = row * (columns + 1) + column
            val b = a + columns + 1
            for (v in intArrayOf(a, a + 1, b, b, a + 1, b + 1)) indices[index++] = v.toShort()
        }
    }

    fun prepare(motion: AuraMotion, offset: Offset, pressure: Float, textureWidth: Int, textureHeight: Int) {
        val w = motion.viewport.width.coerceAtLeast(1f)
        val h = motion.viewport.height.coerceAtLeast(1f)
        val drift = if (motion.field.reducedMotion) 0f else 5f * density
        for (i in vertices.indices step 2) {
            LiquidGlassLens.sample(vertices[i], vertices[i + 1], width, height, radius, density, pressure, sample)
            val targetX = sample[0] + offset.x
            val targetY = sample[1] + offset.y
            var x = targetX
            var y = targetY
            // Invert the shared displacement so reflections stay registered with the background.
            repeat(3) {
                motion.field.displace(x + motion.origin.x, y + motion.origin.y, displaced, 0)
                val dx = displaced[0] - motion.origin.x - x + sin(y / h * 5f + motion.phase * 0.35f) * drift
                val dy = displaced[1] - motion.origin.y - y + cos(x / w * 4f - motion.phase * 0.28f) * drift
                x = targetX - dx
                y = targetY - dy
            }
            texture[i] = ((x / w + 0.12f) / 1.24f).coerceIn(0f, 1f) * (textureWidth - 1)
            texture[i + 1] = ((y / h + 0.08f) / 1.16f).coerceIn(0f, 1f) * (textureHeight - 1)
        }
    }

    fun draw(canvas: Canvas, paint: Paint) {
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, vertices.size, vertices, 0,
            texture, 0, null, 0, indices, 0, indices.size, paint)
    }
}
