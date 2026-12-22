package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.*

@Composable
fun AuroraGlow(
    isActive: Boolean, color: Color, secondaryColor: Color, modifier: Modifier = Modifier,
    isConnected: Boolean = false, expandedDiameter: Dp = 360.dp
) {
    val motion = LocalAuraMotion.current
    val diameter = animateFloatAsState(if (isConnected) expandedDiameter.value.coerceAtLeast(256f) else 256f,
        tween(1000), label = "aura_spread")
    val intensity = animateFloatAsState(if (isConnected) 0.94f else if (isActive) 0.55f else 0.32f,
        tween(750), label = "aura_intensity")
    Canvas(modifier.size(256.dp)) {
        val phase = motion?.phase ?: 0f
        val center = Offset(size.width / 2f, size.height / 2f)
        val extent = diameter.value.dp.toPx() / 2f
        val flicker = 0.96f + 0.04f * sin(phase * 2.1f)
        val energy = intensity.value * flicker
        // Separate from the interaction aura: the power halo never follows a finger.
        drawCircle(Brush.radialGradient(0f to Color.Transparent,
            0.43f to color.copy(alpha = 0.025f * energy),
            0.65f to color.copy(alpha = 0.22f * energy),
            1f to Color.Transparent, center = center, radius = extent), radius = extent, center = center)
        repeat(10) { index ->
            val angle = index * (2f * PI.toFloat() / 10f) + phase * 0.24f
            val distance = extent * (0.48f + 0.07f * sin(phase + index * 1.8f))
            val point = center + Offset(cos(angle) * distance, sin(angle) * distance * (1f + 0.08f * cos(phase)))
            val radius = extent * (0.40f + 0.07f * cos(phase * 1.3f + index))
            val tint = if (index % 4 == 0) secondaryColor else color
            drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = 0.22f * energy),
                color.copy(alpha = 0.07f * energy), Color.Transparent), point, radius), radius = radius, center = point)
        }
    }
}
