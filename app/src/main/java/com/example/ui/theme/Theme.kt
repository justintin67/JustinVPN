package com.example.ui.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.lerp
import android.app.Activity
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val LocalGlassLight = staticCompositionLocalOf<State<Float>> { mutableStateOf(0f) }

private val DarkColorScheme = darkColorScheme(
    primary = JustinCyan,
    onPrimary = Color(0xFF0A2117),
    primaryContainer = Color(0xFF203D2C),
    onPrimaryContainer = JustinCyanBright,
    secondary = JustinBlue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF39321F),
    onSecondaryContainer = Color(0xFFE3D2AA),
    tertiary = JustinCyanBright,
    background = JustinBgDark,
    onBackground = JustinTextDark,
    surface = JustinSurfaceDark,
    onSurface = JustinTextDark,
    surfaceVariant = JustinSurfaceElevatedDark,
    onSurfaceVariant = JustinTextMutedDark,
    outline = JustinBorderDark,
    outlineVariant = Color(0xFF263C2D),
    error = JustinRedOffline,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = JustinPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6DDED),
    onPrimaryContainer = Color(0xFF3C2C50),
    secondary = JustinSecondaryLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFECE2F0),
    onSecondaryContainer = Color(0xFF46314F),
    tertiary = JustinCyanDark,
    background = JustinBgLight,
    onBackground = JustinTextLight,
    surface = JustinSurfaceLight,
    onSurface = JustinTextLight,
    surfaceVariant = JustinSurfaceElevatedLight,
    onSurfaceVariant = JustinTextMutedLight,
    outline = JustinBorderLight,
    outlineVariant = Color(0xFFE4DCEB),
    error = JustinRedOffline,
    onError = Color.White
)

@Composable
fun VpnAppTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val dark = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        dynamicDarkColorScheme(context) else DarkColorScheme
    val light = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        dynamicLightColorScheme(context) else LightColorScheme
    val blend = animateFloatAsState(if (darkTheme) 0f else 1f,
        spring(dampingRatio = 1f, stiffness = 110f), label = "glass_theme")
    val colorScheme = blendSchemes(dark, light, blend.value)
    val lightSystemIcons = blend.value >= 0.5f

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? Activity
            activity?.window?.let { window ->
                WindowCompat.getInsetsController(window, view)
                    .isAppearanceLightStatusBars = lightSystemIcons
                WindowCompat.getInsetsController(window, view)
                    .isAppearanceLightNavigationBars = lightSystemIcons
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalGlassLight provides blend,
                androidx.compose.material3.LocalContentColor provides colorScheme.onSurface
            ) { content() }
        }
    )
}
private fun blendSchemes(dark: ColorScheme, light: ColorScheme, amount: Float): ColorScheme = dark.copy(
    primary = lerp(dark.primary, light.primary, amount),
    onPrimary = lerp(dark.onPrimary, light.onPrimary, amount),
    primaryContainer = lerp(dark.primaryContainer, light.primaryContainer, amount),
    onPrimaryContainer = lerp(dark.onPrimaryContainer, light.onPrimaryContainer, amount),
    inversePrimary = lerp(dark.inversePrimary, light.inversePrimary, amount),
    secondary = lerp(dark.secondary, light.secondary, amount),
    onSecondary = lerp(dark.onSecondary, light.onSecondary, amount),
    secondaryContainer = lerp(dark.secondaryContainer, light.secondaryContainer, amount),
    onSecondaryContainer = lerp(dark.onSecondaryContainer, light.onSecondaryContainer, amount),
    tertiary = lerp(dark.tertiary, light.tertiary, amount),
    onTertiary = lerp(dark.onTertiary, light.onTertiary, amount),
    tertiaryContainer = lerp(dark.tertiaryContainer, light.tertiaryContainer, amount),
    onTertiaryContainer = lerp(dark.onTertiaryContainer, light.onTertiaryContainer, amount),
    background = lerp(dark.background, light.background, amount),
    onBackground = lerp(dark.onBackground, light.onBackground, amount),
    surface = lerp(dark.surface, light.surface, amount),
    onSurface = lerp(dark.onSurface, light.onSurface, amount),
    surfaceVariant = lerp(dark.surfaceVariant, light.surfaceVariant, amount),
    onSurfaceVariant = lerp(dark.onSurfaceVariant, light.onSurfaceVariant, amount),
    surfaceTint = lerp(dark.surfaceTint, light.surfaceTint, amount),
    inverseSurface = lerp(dark.inverseSurface, light.inverseSurface, amount),
    inverseOnSurface = lerp(dark.inverseOnSurface, light.inverseOnSurface, amount),
    error = lerp(dark.error, light.error, amount),
    onError = lerp(dark.onError, light.onError, amount),
    errorContainer = lerp(dark.errorContainer, light.errorContainer, amount),
    onErrorContainer = lerp(dark.onErrorContainer, light.onErrorContainer, amount),
    outline = lerp(dark.outline, light.outline, amount),
    outlineVariant = lerp(dark.outlineVariant, light.outlineVariant, amount),
    scrim = lerp(dark.scrim, light.scrim, amount),
    surfaceBright = lerp(dark.surfaceBright, light.surfaceBright, amount),
    surfaceDim = lerp(dark.surfaceDim, light.surfaceDim, amount),
    surfaceContainer = lerp(dark.surfaceContainer, light.surfaceContainer, amount),
    surfaceContainerHigh = lerp(dark.surfaceContainerHigh, light.surfaceContainerHigh, amount),
    surfaceContainerHighest = lerp(dark.surfaceContainerHighest, light.surfaceContainerHighest, amount),
    surfaceContainerLow = lerp(dark.surfaceContainerLow, light.surfaceContainerLow, amount),
    surfaceContainerLowest = lerp(dark.surfaceContainerLowest, light.surfaceContainerLowest, amount)
)
