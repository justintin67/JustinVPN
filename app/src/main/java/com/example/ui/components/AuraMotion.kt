package com.example.ui.components

import android.provider.Settings
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.ui.theme.LocalGlassLight
import kotlinx.coroutines.isActive
import kotlinx.coroutines.awaitCancellation

val LocalStaticGlass = staticCompositionLocalOf { false }
val LocalAuraMotion = staticCompositionLocalOf<AuraMotion?> { null }

@Stable
class AuraMotion internal constructor() {
    internal val field = LiquidTouchField()
    internal val renderer = LiquidAuraRenderer()
    var phase by mutableFloatStateOf(0f)
        private set
    var frame by mutableLongStateOf(0L)
        private set
    var origin by mutableStateOf(Offset.Zero)
    var viewport by mutableStateOf(Size.Zero)

    fun follow(position: Offset) { field.follow(position.x, position.y); frame++ }
    fun lift() { field.release(); frame++ }
    internal fun invalidate() { frame++ }
    internal fun advance(dt: Float) {
        field.advance(dt)
        if (!field.reducedMotion) phase += dt * 0.52f
        frame++
    }
}

@Composable
fun AuraMotionHost(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    if (LocalStaticGlass.current) {
        Box(modifier, content = content)
        return
    }
    val inherited = LocalAuraMotion.current
    if (inherited != null) {
        Box(modifier.auraPointerField(inherited), content = content)
        return
    }
    val motion = remember { AuraMotion() }
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current.density
    LaunchedEffect(motion, motion.viewport) {
        motion.renderer.resize(motion.viewport.width, motion.viewport.height)
        motion.invalidate()
    }
    LaunchedEffect(owner, motion, density) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            motion.field.radius = 96f * density
            motion.field.reducedMotion = Settings.Global.getFloat(context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            var previous = 0L
            try {
                if (motion.field.reducedMotion) awaitCancellation()
                while (isActive) {
                    withFrameNanos { now ->
                        if (previous == 0L) previous = now
                        val elapsed = now - previous
                        // Idle light is 30 fps; gestures and settling use the display clock.
                        if (elapsed >= 32_000_000L || motion.field.isSettling) {
                            if (!motion.field.reducedMotion || motion.field.isSettling) {
                                motion.advance((elapsed / 1_000_000_000f).coerceAtMost(0.064f))
                            }
                            previous = now
                        }
                    }
                }
            } finally { motion.lift() }
        }
    }
    CompositionLocalProvider(LocalAuraMotion provides motion) {
        Box(modifier.onGloballyPositioned {
            motion.origin = it.positionInWindow() + view.auraWindowOffset()
            motion.viewport = Size(it.size.width.toFloat(), it.size.height.toFloat())
        }.auraPointerField(motion), content = content)
    }
}

private class AuraPosition { var offset = Offset.Zero }

/** Observe every move, including scrolling, without consuming a control's gestures. */
@Composable
private fun Modifier.auraPointerField(motion: AuraMotion): Modifier {
    val view = LocalView.current
    val position = remember { AuraPosition() }
    return onGloballyPositioned { position.offset = it.positionInWindow() + view.auraWindowOffset() }
        .pointerInput(motion) {
            var tracked: PointerId? = null
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val finger = if (tracked == null) event.changes.firstOrNull { it.pressed }
                            else event.changes.firstOrNull { it.id == tracked }
                        if (finger != null && finger.pressed) {
                            tracked = finger.id
                            motion.follow(position.offset + finger.position)
                        } else if (tracked != null) {
                            motion.lift()
                            tracked = null
                        }
                    }
                }
            } finally { motion.lift() }
        }
}

/** The rim reads the same field as the background instead of starting an independent animation. */
@Composable
fun Modifier.auraTouch(enabled: Boolean = true): Modifier {
    val motion = LocalAuraMotion.current ?: return this
    if (!enabled) return this
    val light = LocalGlassLight.current
    val view = LocalView.current
    val position = remember { AuraPosition() }
    return onGloballyPositioned { position.offset = it.positionInWindow() + view.auraWindowOffset() }
        .drawWithCache {
            val spread = 5.dp.toPx()
            val radius = CornerRadius(minOf(24.dp.toPx(), size.height / 2f))
            onDrawWithContent {
                motion.frame
                val strength = motion.field.influence(position.offset.x, position.offset.y, size.width, size.height)
                if (strength > 0.004f) {
                    val tint = lerp(Color(0xFFB8D4AE), Color(0xFF8460BE), light.value)
                    val rim = Brush.linearGradient(listOf(tint.copy(alpha = 0.035f * strength),
                        tint.copy(alpha = 0.16f * strength), Color.Transparent), Offset.Zero, Offset(size.width, size.height))
                    drawRoundRect(rim, topLeft = Offset(-spread, -spread),
                        size = Size(size.width + spread * 2f, size.height + spread * 2f),
                        cornerRadius = CornerRadius(radius.x + spread), style = Stroke(spread * 2f))
                }
                drawContent()
            }
        }
}

internal fun View.auraWindowOffset(): Offset {
    val screen = IntArray(2)
    val window = IntArray(2)
    getLocationOnScreen(screen)
    getLocationInWindow(window)
    return Offset((screen[0] - window[0]).toFloat(), (screen[1] - window[1]).toFloat())
}
