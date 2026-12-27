package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.*
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.*
import java.util.Locale

internal enum class PhoneMode { BEGINNER, PRO }

@Composable
internal fun words(ru: String, en: String): String = if (LocalUiLanguage.current == "en") en else ru

@Composable
internal fun PhoneMode.label() = if (this == PhoneMode.PRO)
    words("Профессионал", "Professional") else words("Новичок", "Beginner")

@Composable
internal fun GuidedRoute.title() = when (this) {
    GuidedRoute.AUTO -> "Smart Connect"
    GuidedRoute.SE -> words("🇸🇪 Швеция", "🇸🇪 Sweden")
    GuidedRoute.ES -> words("🇪🇸 Испания", "🇪🇸 Spain")
    GuidedRoute.FI -> words("🇫🇮 Финляндия", "🇫🇮 Finland")
    GuidedRoute.CDN -> words("Обход №1 БС", "Bypass #1")
}

@Composable
internal fun actualServer(profile: VlessRealityProfile?, beginner: Boolean): String {
    if (profile == null) return words("Уточняем сервер…", "Checking server…")
    val country = profile.shownCountry()?.let {
        SubscriptionDisplayText.badge(it, Locale.forLanguageTag(LocalUiLanguage.current))
    }
    val name = if (SmartConnectProfileOrder.isCdnProfile(profile))
        listOfNotNull(GuidedRoute.CDN.title(), country).joinToString(" · ")
    else country ?: words("Страна не указана", "Country not specified")
    return if (beginner) name else "$name · ${profile.protocol} / ${profile.transport.uppercase()} · ${profile.security}"
}

@Composable
internal fun ModePicker(current: PhoneMode?, onDismiss: () -> Unit, choose: (PhoneMode) -> Unit) {
    AlertDialog(
        onDismissRequest = { if (current != null) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = current != null, dismissOnClickOutside = current != null),
        title = { Text(words("Как пользоваться JustinVPN?", "How will you use JustinVPN?")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                GlassSubtitle(words("Режим можно изменить в разделе «Настройки → Режим».",
                    "You can change this later in Settings → Mode."))
                PhoneMode.entries.forEach { option ->
                    val mark = if (current == option) "✓  " else ""
                    GlassAction(mark + option.label(),
                        if (option == PhoneMode.BEGINNER) words(
                            "Smart Connect выбирает сервер. Ресурсы из списка RU и ваши исключения идут без VPN.",
                            "Smart Connect picks a server. RU list sites and your exceptions bypass the VPN.")
                        else words("Все профили, настройки подключений и правила обхода.",
                            "All profiles, connection details and routing options."),
                        { choose(option) }, Modifier.testTag("mode_${option.name}"))
                }
                GlassSubtitle(uiText(R.string.jv_next_connection))
            }
        },
        confirmButton = { if (current != null) TextButton(onClick = onDismiss) { Text(uiText(R.string.jv_close)) } }
    )
}

@Composable
internal fun GuidedPicker(source: String, available: List<VlessRealityProfile>, selected: GuidedRoute,
    dismiss: () -> Unit, select: (GuidedRoute, ConnectionTarget) -> Unit, account: () -> Unit, servers: () -> Unit = {}, connectWhitelist: ((ConnectionTarget) -> Unit)? = null) {
    GlassDialog(words("Выбор подключения", "Choose connection"), dismiss) {
        val closeThen = LocalModalCloseThen.current
        val choices = remember(source, available, selected) {
            listOf(GuidedRoute.AUTO, GuidedRoute.ES, GuidedRoute.SE, GuidedRoute.FI).map { it to it.target(source, available) }
                .filter { (route, target) -> route !in setOf(GuidedRoute.FI, GuidedRoute.ES) ||
                    target != null || route == selected }
        }
        val routeAction: @Composable (Pair<GuidedRoute, ConnectionTarget?>) -> Unit = { (route, target) ->
            val mark = if (selected == route && target != null) "✓  " else ""
            GlassAction(mark + route.title(),
                if (target == null) words("Нет в подписке", "Not in subscription") else null,
                { if (target != null) closeThen { select(route, target) } },
                Modifier.testTag("route_${route.name}"), enabled = target != null)
        }
        choices.filterNot { it.first == GuidedRoute.FI }.forEach { routeAction(it) }
        if (connectWhitelist != null && source == JUSTIN_SOURCE_ID) {
            val whitelist = remember(available) { guidedWhitelistProfiles(source, available) }
            if (whitelist.isEmpty()) {
                GlassAction(words("🏳 Белые списки", "🏳 Whitelists"),
                    words("Нет в подписке", "Not in subscription"), {}, Modifier.testTag("route_whitelist_empty"), enabled = false)
            } else {
                whitelist.forEachIndexed { index, profile ->
                    GlassAction(words("🏳 Белые списки", "🏳 Whitelists") +
                        if (whitelist.size > 1) " · ${index + 1}" else "",
                        SubscriptionDisplayText.profileName(profile.label).ifBlank { profile.transport.uppercase() },
                        { closeThen { connectWhitelist(whitelistManualTarget(profile)) } },
                        Modifier.testTag("route_whitelist_$index"))
                }
            }
        }
        choices.filter { it.first == GuidedRoute.FI }.forEach { routeAction(it) }
        TextButton(onClick = { closeThen(servers) }) { Text(words("Список серверов", "Server list")) }
        if (choices.none { it.second != null }) {
            TextButton(onClick = { closeThen(account) }) { Text(uiText(R.string.jv_account)) }
        }
    }
}

@Composable
internal fun GuidedImports(model: VpnViewModel, source: String, select: (String) -> Unit) {
    val context = LocalContext.current
    val imports by model.importedSubscriptions.collectAsStateWithLifecycle()
    var edit by rememberSaveable { mutableStateOf(false) }
    if (imports.items.isNotEmpty() || source != JUSTIN_SOURCE_ID) {
        SectionLabel(words("Подписка для подключения", "Connection subscription"))
        GlassAction((if (source == JUSTIN_SOURCE_ID) "✓  " else "") + "JustinVPN",
            onClick = { select(JUSTIN_SOURCE_ID) })
        imports.items.forEach { sub ->
            GlassAction((if (source == sub.id) "✓  " else "") + sub.name.ifBlank { uiText(R.string.jv_sub_untitled) },
                onClick = { select(sub.id) })
        }
        GlassSubtitle(uiText(R.string.jv_next_connection))
    }
    if (!imports.ready && !imports.busy) TextButton(onClick = { model.loadConnectionSources(context) }) {
        Text(uiText(R.string.jv_import_retry))
    }
    GlassAction(uiText(R.string.jv_import_title), onClick = { model.clearImportError(); edit = true },
        modifier = Modifier.testTag("account_import"), enabled = imports.ready && !imports.busy)
    if (edit) SubscriptionEditorDialog(item = null, allowManual = false, busy = imports.busy, error = imports.error,
        onResetError = model::clearImportError, onDismiss = { model.clearImportError(); edit = false },
        onSave = { name, input ->
            model.importSubscription(context, input, name) {
                edit = false
                model.importedSubscriptions.value.items.lastOrNull()?.let { select(it.id) }
            }
        })
}
