package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Two cached light maps and one shared mesh for the background and its glass reflections. */
internal class LiquidAuraRenderer {
    private val columns = 24
    private val rows = 40
    private val vertices = FloatArray((columns + 1) * (rows + 1) * 2)
    private val point = FloatArray(2)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var dark: Bitmap? = null
    private var light: Bitmap? = null
    private var darkShader: BitmapShader? = null
    private var lightShader: BitmapShader? = null
    private val glassPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var width = 0f
    private var height = 0f
    private var preparedFrame = -1L

    suspend fun resize(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        val textureHeight = (256f * h / w).roundToInt().coerceIn(256, 576)
        if (dark?.height == textureHeight) return
        val maps = withContext(Dispatchers.Default) { lightMaps(256, textureHeight) }
        dark = maps.first
        light = maps.second
        darkShader = BitmapShader(maps.first, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        lightShader = BitmapShader(maps.second, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        preparedFrame = -1L
    }

    fun drawGlass(scope: DrawScope, motion: AuraMotion, lightFraction: Float,
                  offset: Offset, mesh: LiquidGlassMesh, pressure: Float) {
        if (Build.VERSION.SDK_INT < 29 && scope.drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            // Android 7–9 cannot render drawVertices on the GPU. Keep shared reflections without a software layer.
            draw(scope, motion, lightFraction, offset, lens = 1.025f + pressure * 0.012f, opacity = 0.72f)
            return
        }
        val map = dark ?: return
        val shaderDark = darkShader ?: return
        val shaderLight = lightShader ?: return
        mesh.prepare(motion, offset, pressure, map.width, map.height)
        val canvas = scope.drawContext.canvas.nativeCanvas
        val mix = lightFraction.coerceIn(0f, 1f)
        val checkpoint = canvas.saveLayerAlpha(0f, 0f, scope.size.width, scope.size.height, 205)
        try {
            glassPaint.shader = if (mix >= 1f) shaderLight else shaderDark
            glassPaint.alpha = 255
            mesh.draw(canvas, glassPaint)
            if (mix > 0f && mix < 1f) {
                glassPaint.shader = shaderLight
                glassPaint.alpha = (mix * 255).roundToInt()
                mesh.draw(canvas, glassPaint)
            }
        } finally { canvas.restoreToCount(checkpoint) }
    }

    fun prepare(motion: AuraMotion, density: Float) {
        val w = motion.viewport.width
        val h = motion.viewport.height
        if (w <= 0f || h <= 0f) return
        if (width != w || height != h) {
            width = w; height = h
            preparedFrame = -1L
        }
        if (preparedFrame == motion.frame) return
        preparedFrame = motion.frame
        val phase = motion.phase
        val drift = if (motion.field.reducedMotion) 0f else 5f * density
        for (row in 0..rows) for (column in 0..columns) {
            // Overscan keeps the screen covered when the glass bends near an edge.
            val x = width * (-0.12f + 1.24f * column / columns)
            val y = height * (-0.08f + 1.16f * row / rows)
            motion.field.displace(x + motion.origin.x, y + motion.origin.y, point, 0)
            val i = (row * (columns + 1) + column) * 2
            vertices[i] = point[0] - motion.origin.x + sin(y / height * 5f + phase * 0.35f) * drift
            vertices[i + 1] = point[1] - motion.origin.y + cos(x / width * 4f - phase * 0.28f) * drift
        }
    }

    fun draw(scope: DrawScope, motion: AuraMotion, lightFraction: Float,
             offset: Offset = Offset.Zero, lens: Float = 1f, opacity: Float = 1f) {
        prepare(motion, scope.density)
        val darkMap = dark ?: return
        val lightMap = light ?: return
        val canvas = scope.drawContext.canvas.nativeCanvas
        val checkpoint = canvas.save()
        try {
            val mix = lightFraction.coerceIn(0f, 1f)
            val blendLayer = opacity < 1f && mix > 0f && mix < 1f
            if (blendLayer) canvas.saveLayerAlpha(0f, 0f, scope.size.width, scope.size.height,
                (opacity * 255f).roundToInt().coerceIn(0, 255))
            canvas.scale(lens, lens, scope.size.width / 2f, scope.size.height / 2f)
            canvas.translate(-offset.x, -offset.y)
            // Composite the maps first, then apply the glass opacity to keep the theme blend uniform.
            paint.alpha = if (blendLayer) 255 else (opacity * 255f).roundToInt().coerceIn(0, 255)
            canvas.drawBitmapMesh(if (mix >= 1f) lightMap else darkMap, columns, rows, vertices, 0, null, 0, paint)
            if (mix > 0f && mix < 1f) {
                paint.alpha = (mix * (if (blendLayer) 1f else opacity) * 255f).roundToInt().coerceIn(0, 255)
                canvas.drawBitmapMesh(lightMap, columns, rows, vertices, 0, null, 0, paint)
            }
        } finally { canvas.restoreToCount(checkpoint) }
    }

    private suspend fun lightMaps(w: Int, h: Int): Pair<Bitmap, Bitmap> {
        val darkPixels = IntArray(w * h)
        val lightPixels = IntArray(w * h)
        val aspect = w.toFloat() / h
        for (row in 0 until h) {
            currentCoroutineContext().ensureActive()
            val y = -0.08f + 1.16f * row / (h - 1)
            val c1 = 0.10f + 0.44f * sin(y * 4.7f - 0.5f)
            val c2 = 0.96f - 0.23f * sin(y * 5.1f + 0.8f)
            val d1 = 0.44f * 4.7f * cos(y * 4.7f - 0.5f)
            val d2 = -0.23f * 5.1f * cos(y * 5.1f + 0.8f)
            val band = 0.62f + 0.38f * sin(y * 3.1f + 0.3f).pow(2)
            for (column in 0 until w) {
                val x = -0.12f + 1.24f * column / (w - 1)
                val a = x - c1
                val b = x - c2
                val z1 = 0.18f * exp(-a * a / 0.0729f)
                val z2 = 0.16f * exp(-b * b / 0.0529f)
                val dx = -2f * a / 0.0729f * z1 - 2f * b / 0.0529f * z2
                val dy = (2f * a / 0.0729f * z1 * d1 + 2f * b / 0.0529f * z2 * d2) * aspect
                val length = sqrt(dx * dx + dy * dy + 1f)
                val nx = -dx / length
                val ny = -dy / length
                val nz = 1f / length
                // Reflections on a continuous folded surface, not luminous circles or particles.
                val green = (-nx * 0.64f - ny * 0.24f + nz * 0.73f).coerceAtLeast(0f).pow(18)
                val gold = (nx * 0.63f + ny * 0.36f + nz * 0.69f).coerceAtLeast(0f).pow(24)
                val shine = (-nx * 0.52f - ny * 0.42f + nz * 0.74f).coerceAtLeast(0f).pow(72)
                val shade = ((1f - nz) * 2.4f + nx.coerceAtLeast(0f) * 0.32f + ny.coerceAtLeast(0f) * 0.1f).coerceIn(0f, 0.9f)
                val i = row * w + column
                // Keep most of the field neutral; narrow reflections carry the reference colours.
                val reflection = green.pow(1.65f) * band
                val warm = gold.pow(1.55f)
                val fold = exp(-(a - 0.16f).pow(2) / 0.00044f) * (0.15f + 0.85f * sin(y * 5.4f).pow(4))
                val glint = exp(-(b + 0.13f).pow(2) / 0.00032f) * (0.15f + 0.85f * cos(y * 4.6f).pow(4))
                darkPixels[i] = rgb(8f + reflection * 26f + warm * 112f + shine * 90f + fold * 43f + glint * 84f,
                    13f + reflection * 92f + warm * 88f + shine * 108f + fold * 78f + glint * 70f,
                    10f + reflection * 51f + warm * 51f + shine * 95f + fold * 61f + glint * 45f)
                lightPixels[i] = rgb(242f - 47f * shade + reflection * 8f + shine * 10f - warm * 3f + fold * 15f + glint * 9f,
                    238f - 58f * shade + reflection * 3f + shine * 9f - warm * 3f + fold * 17f + glint * 10f,
                    247f - 32f * shade + reflection * 8f + shine * 8f + fold * 12f + glint * 7f)
            }
        }
        return Bitmap.createBitmap(darkPixels, w, h, Bitmap.Config.ARGB_8888) to
            Bitmap.createBitmap(lightPixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun rgb(r: Float, g: Float, b: Float): Int =
        (0xFF shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or
            (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)
}
