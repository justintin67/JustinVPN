package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R

/** A full-window profile browser with the same reflections and glass controls as the app. */
@Composable
fun ProfileBrowserDialog(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    SmoothModal(onDismiss = onDismiss, fullScreen = true) { close ->
        AuraMotionHost(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            AuroraScreenReflections(isDarkTheme = LocalGlassDark.current, modifier = Modifier.matchParentSize())
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(12.dp).glassSurface(prominent = true)
                    .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, modifier = Modifier.weight(1f), maxLines = 2,
                        style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).auraTouch()) {
                        Text(uiText(R.string.jv_close))
                    }
                }
                content()
            }
        }
    }
}
