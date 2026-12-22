package com.example.ui.components

import com.example.ui.screens.words

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch

/** Run selections only after the finite exit, avoiding an abrupt parent removal. */
val LocalModalCloseThen = staticCompositionLocalOf<((() -> Unit) -> Unit)> { { action -> action() } }

/** Finite layer-only motion: no animated layout size or persistent frame loop. */
@Composable
fun SmoothModal(
    onDismiss: () -> Unit,
    fullScreen: Boolean = false,
    secure: Boolean = false,
    dismissEnabled: Boolean = true,
    content: @Composable (close: () -> Unit) -> Unit
) {
    val reveal = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val dismiss by rememberUpdatedState(onDismiss)
    val closeThen: (() -> Unit) -> Unit = { action ->
        if (!closing && dismissEnabled) {
            closing = true
            scope.launch {
                reveal.animateTo(0f, tween(120, easing = FastOutSlowInEasing))
                dismiss()
                action()
            }
        }
    }
    val close: () -> Unit = { closeThen {} }
    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = !fullScreen,
        securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
    )) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            val previous = window?.attributes?.windowAnimations
            window?.setWindowAnimations(0)
            onDispose { if (previous != null) window?.setWindowAnimations(previous) }
        }
        LaunchedEffect(Unit) {
            // Lay out the content once before revealing it. Compose honours system duration scale.
            withFrameNanos { }
            reveal.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
        }
        CompositionLocalProvider(LocalStaticGlass provides true, LocalModalCloseThen provides closeThen) {
            Box(Modifier.graphicsLayer {
                alpha = reveal.value
                val scale = if (fullScreen) 1f else 0.985f + reveal.value * 0.015f
                scaleX = scale
                scaleY = scale
            }) { content(close) }
        }
    }
}

/** The label opens help; switches and other actions keep their independent meaning. */
@Composable
fun HelpTitle(
    title: String,
    explanation: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleMedium,
    showInline: Boolean = false
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClickLabel = words("Пояснение", "Explanation")) { open = true },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = style, modifier = Modifier.weight(1f))
        Text("ⓘ", color = MaterialTheme.colorScheme.primary)
    }
    if (showInline) GlassSubtitle(explanation)
    if (open) GlassDialog(title, { open = false }) { GlassSubtitle(explanation) }
}
