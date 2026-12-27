package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import com.example.data.model.ConnectionStatus
import com.example.ui.components.*
import com.example.ui.viewmodel.VpnUiState

@Composable
fun HomeScreen(
    state: VpnUiState,
    onConnectToggle: () -> Unit,
    onOpenServers: () -> Unit,
    formatDuration: (Long) -> String,
    formatDataVolume: (Float) -> String,
    isDarkTheme: Boolean = true,
    modifier: Modifier = Modifier,
    profileLabel: String? = null,
    profileEndpoint: String? = null,
    showProfileEndpoint: Boolean = true,
    beginner: Boolean = false,
    waiting: Boolean = false,
    connectedSinceMs: Long = 0L
) {
    val connected = state.status == ConnectionStatus.CONNECTED
    val connecting = state.status == ConnectionStatus.CONNECTING
    val statusText = uiText(when (state.status) {
        ConnectionStatus.CONNECTED -> R.string.jv_connected
        ConnectionStatus.CONNECTING -> R.string.jv_connecting
        ConnectionStatus.DISCONNECTING -> R.string.jv_disconnecting
        ConnectionStatus.NATIVE_FAILED -> R.string.jv_native_failed
        ConnectionStatus.DISCONNECTED -> if (waiting) R.string.jv_recovery_wait else R.string.jv_disconnected
    })
    val action = if (waiting && state.status == ConnectionStatus.DISCONNECTED) uiText(R.string.jv_cancel_connection) else uiText(when (state.status) {
        ConnectionStatus.CONNECTED -> R.string.jv_disconnect
        ConnectionStatus.CONNECTING -> R.string.jv_cancel_connection
        ConnectionStatus.DISCONNECTING -> R.string.jv_disconnecting
        ConnectionStatus.NATIVE_FAILED -> R.string.jv_native_failed
        ConnectionStatus.DISCONNECTED -> R.string.jv_smart_action
    })
    val accent by animateColorAsState(
        when {
            connecting || state.status == ConnectionStatus.DISCONNECTING -> if (isDarkTheme) Color(0xFFFFD166) else Color(0xFF8A5900)
            connected -> if (isDarkTheme) Color(0xFF54F2B4) else Color(0xFF08795F)
            isDarkTheme -> Color(0xFF99A2AA)
            else -> Color(0xFF8460BE)
        }, tween(320), label = "power_accent")
    val badgeColor = if (state.status == ConnectionStatus.DISCONNECTED && isDarkTheme) Color(0xFFFFD166) else accent
    BoxWithConstraints(modifier.fillMaxSize()) {
        val pageHeight = maxHeight
        val compact = pageHeight < 530.dp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .heightIn(min = pageHeight).padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(color = badgeColor.copy(alpha = 0.10f), shape = CircleShape) {
                Text(statusText, Modifier.padding(horizontal = 18.dp, vertical = 8.dp).testTag("connection_status_badge"),
                    color = badgeColor, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(if (compact) 14.dp else 36.dp))
            Box(Modifier.size(if (compact) 192.dp else 240.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.matchParentSize()) {
                    drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.18f),
                        accent.copy(alpha = 0.07f), Color.Transparent), radius = size.minDimension / 2f))
                }
                val interactions = remember { MutableInteractionSource() }
                val pressed by interactions.collectIsPressedAsState()
                val scale = animateFloatAsState(if (pressed) 0.96f else 1f, tween(160), label = "press")
                val symbol = MaterialTheme.colorScheme.onSurface
                Box(Modifier.size(172.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                    .clip(CircleShape).clickable(interactionSource = interactions, indication = null,
                        enabled = state.status != ConnectionStatus.DISCONNECTING && state.status != ConnectionStatus.NATIVE_FAILED,
                        role = Role.Button, onClickLabel = action, onClick = onConnectToggle)
                    .semantics { contentDescription = action }.testTag("vpn_power_button"),
                    contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        drawCircle(Brush.radialGradient(listOf(Color.Transparent, accent.copy(alpha = 0.035f))), radius = r)
                        drawCircle(Brush.sweepGradient(listOf(accent.copy(alpha = 0.12f), accent,
                            Color.White.copy(alpha = 0.85f), accent.copy(alpha = 0.18f), accent)),
                            radius = r - 3.dp.toPx(), style = Stroke(2.5.dp.toPx()))
                        drawCircle(accent.copy(alpha = 0.22f), radius = r - 8.dp.toPx(), style = Stroke(0.8.dp.toPx()))
                        drawArc(Color.White.copy(alpha = if (isDarkTheme) 0.78f else 0.95f), 215f, 72f, false,
                            Offset(6.dp.toPx(), 6.dp.toPx()), Size(size.width - 12.dp.toPx(), size.height - 12.dp.toPx()),
                            style = Stroke(1.3.dp.toPx(), cap = StrokeCap.Round))
                    }
                    Canvas(Modifier.size(62.dp)) {
                        val stroke = 4.dp.toPx()
                        drawArc(symbol, 315f, 270f, false, Offset(stroke / 2f, stroke / 2f),
                            Size(size.width - stroke, size.height - stroke), style = Stroke(stroke, cap = StrokeCap.Round))
                        drawLine(symbol, Offset(size.width / 2f, size.height * 0.06f),
                            Offset(size.width / 2f, size.height * 0.49f), stroke, StrokeCap.Round)
                    }
                }
            }
            Text(action, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            if (state.status == ConnectionStatus.NATIVE_FAILED) GlassSubtitle(uiText(R.string.jv_native_help))
            else if (connected && !beginner) SessionDuration(connectedSinceMs, formatDuration)
            else if (beginner) GlassSubtitle(if (connected) words("Соединение установлено", "Connected")
                else words("Выберите направление или доверьте выбор Smart Connect", "Choose a destination or let Smart Connect decide"))
            Spacer(Modifier.height(if (compact) 16.dp else 32.dp))
            Row(Modifier.fillMaxWidth().auraTouch().glassSurface().clickable(role = Role.Button, onClick = onOpenServers)
                .testTag("selected_server_card").padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_globe), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(when {
                        connected -> words("Сервер подключения", "Connected server")
                        beginner -> words("Направление", "Destination")
                        else -> uiText(R.string.jv_choose_server)
                    }, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(profileLabel ?: uiText(R.string.jv_profiles_title),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (showProfileEndpoint) {
                        Text(profileEndpoint ?: uiText(R.string.jv_no_data), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Icon(painterResource(R.drawable.ic_chevron_right), null, tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Keep the clock local to this label. No updates on other tabs or while stopped. */
@Composable
private fun SessionDuration(start: Long, format: (Long) -> String) {
    val owner = LocalLifecycleOwner.current
    var elapsed by remember(start) { mutableLongStateOf(0L) }
    LaunchedEffect(owner, start) {
        if (start > 0L) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(0L) / 1000
                delay(1_000)
            }
        }
    }
    GlassSubtitle("${uiText(R.string.jv_session)} · ${format(elapsed)}")
}
