package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.example.ui.theme.LocalGlassLight

@Composable
fun AuroraScreenReflections(isDarkTheme: Boolean = true, modifier: Modifier = Modifier) {
    val motion = LocalAuraMotion.current
    val light = LocalGlassLight.current
    Canvas(modifier.fillMaxSize()) {
        if (motion == null) drawRect(if (isDarkTheme) Color(0xFF080D0A) else Color(0xFFF2EEF7))
        else motion.renderer.draw(this, motion, light.value)
    }
}
