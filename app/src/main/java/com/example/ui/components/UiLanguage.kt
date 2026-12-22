package com.example.ui.components

import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

val LocalUiLanguage = compositionLocalOf { "ru" }
val LocalGlassDark = compositionLocalOf { true }

/** Localized UI resources without recreating the Activity or VPN owner. */
@Composable
fun uiText(@StringRes id: Int, vararg args: Any): String {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val language = LocalUiLanguage.current
    val localized = remember(context, configuration, language) {
        val copy = Configuration(configuration)
        copy.setLocale(Locale.forLanguageTag(language))
        context.createConfigurationContext(copy)
    }
    return localized.getString(id, *args)
}
