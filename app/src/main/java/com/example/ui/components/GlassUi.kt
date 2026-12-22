package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.graphics.lerp
import com.example.ui.theme.LocalGlassLight
import com.example.R

/** Glass samples the shared light field; its surface and edge use the same theme transition. */
@Composable
fun Modifier.glassSurface(prominent: Boolean = false, radius: Int = 24): Modifier {
    val light = LocalGlassLight.current
    val motion = LocalAuraMotion.current
    val view = LocalView.current
    val position = remember { GlassPosition() }
    return onGloballyPositioned { position.offset = it.positionInWindow() + view.auraWindowOffset() }
        .clip(RoundedCornerShape(radius.dp)).drawWithCache {
            val mix = light.value
            val tint = lerp(Color(0xFF14231B), Color(0xFFFBF7FF), mix)
            val accent = lerp(Color(0xFFB6C8A6), Color(0xFFB3A1CB), mix)
            val r = CornerRadius(radius.dp.toPx())
            val mesh = motion?.let { LiquidGlassMesh(size.width, size.height, r.x, density) }
            val inset = 0.5.dp.toPx()
            val fill = Brush.linearGradient(listOf(
                tint.copy(alpha = if (motion == null && prominent) 0.98f else if (prominent) 0.22f else 0.10f),
                tint.copy(alpha = if (motion == null && prominent) 0.94f else if (prominent) 0.12f else 0.035f)), Offset.Zero, Offset(size.width, size.height))
            val shine = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.045f + mix * 0.10f),
                Color.Transparent, accent.copy(alpha = 0.035f)), Offset.Zero, Offset(size.width * 0.8f, size.height))
            val edge = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.24f + mix * 0.38f),
                accent.copy(alpha = 0.10f), Color.Transparent, accent.copy(alpha = 0.24f)),
                Offset.Zero, Offset(size.width, size.height))
            onDrawWithContent {
                var contact = 0f
                if (motion != null && mesh != null) {
                    motion.frame
                    contact = motion.field.influence(position.offset.x, position.offset.y, size.width, size.height)
                    motion.renderer.drawGlass(this, motion, mix, position.offset - motion.origin, mesh, contact)
                }
                drawRoundRect(fill, cornerRadius = r)
                drawRoundRect(shine, cornerRadius = r)
                drawContent()
                drawRoundRect(edge, topLeft = Offset(inset, inset),
                    size = Size((size.width - 2f * inset).coerceAtLeast(0f), (size.height - 2f * inset).coerceAtLeast(0f)),
                    cornerRadius = r, style = Stroke(1.dp.toPx()))
                if (contact > 0.004f) {
                    drawRoundRect(lerp(Color(0xFFB6C8A6), Color(0xFF8460BE), mix).copy(alpha = contact * 0.13f), topLeft = Offset(inset * 3f, inset * 3f),
                        size = Size((size.width - 6f * inset).coerceAtLeast(0f), (size.height - 6f * inset).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius((r.x - inset * 2f).coerceAtLeast(0f)), style = Stroke(1.5.dp.toPx()))
                }
            }
        }
}

@Composable
fun GlassButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                content: @Composable RowScope.() -> Unit) {
    Button(onClick = onClick, enabled = enabled,
        modifier = modifier.glassSurface(radius = 24),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)),
        elevation = null, content = content)
}

@Composable
fun GlassCard(modifier: Modifier = Modifier, prominent: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().glassSurface(prominent).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
fun GlassPage(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp), content = content)
}

@Composable
fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp))
}

@Composable
fun GlassSubtitle(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun GlassAction(title: String, subtitle: String? = null, onClick: () -> Unit, modifier: Modifier = Modifier,
    showChevron: Boolean = true, enabled: Boolean = true) {
    Row(modifier.fillMaxWidth().auraTouch().glassSurface().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(18.dp).heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) GlassSubtitle(subtitle)
        }
        if (showChevron) {
            Spacer(Modifier.width(12.dp))
            Text("›", fontSize = 26.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun GlassToggle(title: String, subtitle: String? = null, checked: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier,
    helpOnTitle: Boolean = false, showHelpInline: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (helpOnTitle && subtitle != null) HelpTitle(title, subtitle, showInline = showHelpInline)
            else {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle != null) GlassSubtitle(subtitle)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = { onToggle() }, modifier = modifier.auraTouch(),
            colors = SwitchDefaults.colors(uncheckedBorderColor = Color.Transparent))
    }
}

@Composable
fun GlassChoices(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (key, label) ->
            val active = key == selected
            Surface(onClick = { onSelect(key) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp).auraTouch().glassSurface(radius = 14),
                shape = RoundedCornerShape(14.dp),
                color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent,
                contentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) {
                Box(Modifier.padding(horizontal = 4.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
fun GlassDialog(
    title: String,
    onDismiss: () -> Unit,
    secure: Boolean = false,
    dismissEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    SmoothModal(onDismiss = onDismiss, secure = secure, dismissEnabled = dismissEnabled) { close ->
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(20.dp)
            .heightIn(max = 580.dp).glassSurface(prominent = true)
            .verticalScroll(rememberScrollState()).padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            content()
            TextButton(onClick = close, enabled = dismissEnabled, modifier = Modifier.align(Alignment.End).auraTouch()) {
                Text(uiText(R.string.jv_close))
            }
        }
    }
}

private class GlassPosition {
    var offset = Offset.Zero
}

