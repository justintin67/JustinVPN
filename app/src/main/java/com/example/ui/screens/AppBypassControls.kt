package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.*
import com.example.ui.viewmodel.VpnUiState

private val SPLIT_TUNNELING_APP_CATALOG = listOf(
        "com.vkontakte.android" to "VK",
        "ru.ok.android" to "Одноклассники",
        "ru.yandex.searchplugin" to "Яндекс",
        "ru.yandex.uber" to "Яндекс Go",
        "ru.yandex.market" to "Яндекс Маркет",
        "ru.ozon.app.android" to "Ozon",
        "com.wildberries.ru" to "Wildberries",
        "ru.avito.android" to "Авито",
        "com.idamob.tinkoff.android" to "Т-Банк",
        "ru.sberbankmobile" to "СберБанк",
        "ru.vtb24.mobilebanking.android" to "ВТБ",
        "ru.rostel" to "Госуслуги",
        "ru.mts.mymts" to "Мой МТС",
        "ru.megafon.mlk" to "МегаФон",
        "ru.beeline.services" to "Мой Билайн",
        "ru.tele2.app" to "T2",
        "ru.pyaterochka.app" to "Пятёрочка",
        "ru.magnit.app" to "Магнит",
        "org.telegram.messenger" to "Telegram",
        "com.whatsapp" to "WhatsApp",
        "com.google.android.youtube" to "YouTube",
        "ru.kinopoisk" to "Кинопоиск",
        "ru.ivi.client" to "Иви",
        "ru.rutube.app" to "RUTUBE",
        "ru.mts.kion" to "KION",
        "com.netflix.mediaclient" to "Netflix",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.android.chrome" to "Chrome",
        "com.google.android.apps.maps" to "Google Карты",
        "com.google.android.gm" to "Gmail"
)

@Composable
internal fun AppBypassControls(state: VpnUiState, onToggle: () -> Unit, onPackages: (Set<String>) -> Unit) {
    val context = LocalContext.current
    val installed = remember(context) {
        SPLIT_TUNNELING_APP_CATALOG.mapNotNull { (id, fallback) ->
            runCatching {
                val info = context.packageManager.getApplicationInfo(id, 0)
                id to context.packageManager.getApplicationLabel(info).toString().ifBlank { fallback }
            }.getOrNull()
        }.filter { it.first != context.packageName }.sortedBy { it.second.lowercase() }
    }
    val apps = remember(installed, state.bypassPackages) {
        val known = installed.mapTo(mutableSetOf()) { it.first }
        installed + state.bypassPackages.filter { it !in known && it != context.packageName }.sorted().map { it to it }
    }
    GlassToggle(uiText(R.string.jv_app_bypass_title), uiText(R.string.jv_split_hint) + "\n\n" +
        uiText(R.string.jv_app_bypass_scope), state.splitTunnelingEnabled, onToggle, helpOnTitle = true)
    if (state.splitTunnelingEnabled) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
            items(apps, key = { it.first }) { (id, label) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f))
                    Checkbox(id in state.bypassPackages, { checked ->
                        onPackages(if (checked) state.bypassPackages + id else state.bypassPackages - id)
                    })
                }
            }
        }
        GlassSubtitle(uiText(R.string.jv_next_connection))
    }
}
