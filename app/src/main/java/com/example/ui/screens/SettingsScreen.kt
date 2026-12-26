package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.data.model.DnsOption
import com.example.ui.components.*
import com.example.ui.viewmodel.VpnUiState

@Composable
fun SettingsScreen(
    state: VpnUiState, onDnsSelect: (DnsOption) -> Unit,
    onOpenSystemVpn: () -> Unit, onToggleAutoConnect: () -> Unit,
    onToggleLaunchScan: () -> Unit, onToggleLaunchConnect: () -> Unit, onToggleReconnect: () -> Unit,
    onMtuChange: (Int) -> Unit,
    themeMode: String, onThemeModeChange: (String) -> Unit,
    language: String, onLanguageChange: (String) -> Unit,
    onOpenDiagnostics: () -> Unit, modifier: Modifier = Modifier,
    beginner: Boolean = false, modeAction: @Composable () -> Unit = {},
    onToggleAppBypass: () -> Unit = {}, onBypassPackagesChange: (Set<String>) -> Unit = {}
) {
    var advanced by rememberSaveable { mutableStateOf(false) }
    GlassPage(modifier) {
        modeAction()
        SectionLabel(words("Подключение", "Connection"))
        GlassCard {
            GlassToggle(words("Проверять задержку при запуске", "Measure latency on launch"),
                words("Проверяет до 8 обычных узлов выбранного подключения, не дольше 12 секунд. Измеряется HTTPS через каждый узел.",
                    "Checks up to 8 regular nodes in the selected connection, for up to 12 seconds. Measures HTTPS through each node."),
                state.scanOnLaunch, onToggleLaunchScan, helpOnTitle = true)
            GlassToggle(words("Подключаться при открытии", "Connect when opened"),
                words("После загрузки профилей и разрешения Android. При включённой проверке первым пробуется узел с наименьшей измеренной задержкой. Узлы БС подключаются вручную. Меньшая задержка не гарантирует большую скорость.",
                    "After profiles load and Android grants VPN consent. With launch checks enabled, tries the lowest measured latency first. Bypass nodes remain manual. Lower latency does not guarantee higher bandwidth."),
                state.connectOnLaunch, onToggleLaunchConnect, helpOnTitle = true)
            if (state.startupScanRunning) GlassSubtitle(words("Проверяем узлы перед подключением…", "Checking nodes before connecting…"))
            GlassToggle(words("Автоподключение в Wi-Fi", "Auto-connect on Wi-Fi"),
                words("Подключает выбранную подписку, когда Wi-Fi получил доступ в интернет. Служба работает с постоянным уведомлением. Ручное отключение приостанавливает запуск до следующего подключения Wi-Fi. При уходе с Wi-Fi работающий VPN сохраняется. После принудительной остановки откройте приложение; после перезагрузки запуск зависит и от ограничений телефона.",
                    "Connects the selected subscription when Wi-Fi gains internet access. Uses a foreground notification. Manual disconnect pauses until Wi-Fi reconnects. An active VPN remains connected when Wi-Fi is lost. Reopen after force-stop; device restrictions can affect restart after reboot."),
                state.autoConnectWifi, onToggleAutoConnect, helpOnTitle = true)
            GlassToggle(words("Восстанавливать соединение", "Reconnect automatically"),
                words("Проверяет активный туннель каждые 30 секунд. Если оба адреса не ответили успешно два раза подряд в одной сети, повторяет подключение с паузой до 60 секунд. Одного успешного ответа достаточно, чтобы сохранить туннель. Ручное отключение прекращает повторы. Постоянная VPN Android действует независимо.",
                    "Checks the active tunnel every 30 seconds. Reconnects with backoff up to 60 seconds if both checks fail twice in a row on the same network. One successful response keeps the tunnel active. Manual disconnect stops retries. Android always-on operates independently."),
                state.reconnectEnabled, onToggleReconnect, helpOnTitle = true)
            state.settingsError?.let { GlassSubtitle(diagnosticMessage(it)) }
        }
        SectionLabel(uiText(R.string.jv_security))
        GlassCard(Modifier.testTag("kill_switch_settings")) {
            HelpTitle("Kill Switch", words("Настраивается в Android: JustinVPN → «Постоянная VPN» и «Блокировать соединения без VPN». Системная блокировка сохраняется при остановке приложения. Если VPN недоступен, интернет будет заблокирован.",
                "Configure in Android: JustinVPN → Always-on VPN and Block connections without VPN. System lockdown also covers an app crash. Internet is blocked while the VPN is unavailable.") + "\n\n" +
                words("Постоянная VPN подключается во всех сетях и имеет приоритет над условием автозапуска в Wi-Fi. Исключённые из VPN приложения могут потерять интернет при блокировке.",
                    "Always-on connects on all networks and takes priority over the Wi-Fi startup condition. Apps excluded from VPN may lose internet access under lockdown."),
                style = MaterialTheme.typography.titleLarge)
            GlassSubtitle(when {
                !state.systemVpnStatusKnown -> words("Состояние блокировки не определено. Подключитесь и проверьте настройки Android.", "Lockdown state is unknown. Connect and check Android settings.")
                state.killSwitchEnabled -> words("Android сообщает: блокировка без VPN включена.", "Android reports: VPN lockdown is enabled.")
                state.alwaysOnEnabled -> words("Постоянная VPN включена, блокировка без VPN выключена.", "Always-on is enabled; VPN lockdown is disabled.")
                else -> words("Android сообщает: постоянная VPN и блокировка выключены.", "Android reports: always-on and lockdown are disabled.")
            })
            OutlinedButton(onClick = onOpenSystemVpn, modifier = Modifier.fillMaxWidth().auraTouch()) {
                Text(words("Открыть настройки VPN Android", "Open Android VPN settings"))
            }
        }
        SectionLabel(uiText(R.string.jv_appearance))
        GlassCard {
            Text(uiText(R.string.jv_theme), style = MaterialTheme.typography.titleMedium)
            GlassChoices(listOf("dark" to uiText(R.string.jv_dark), "light" to uiText(R.string.jv_light)), themeMode, onThemeModeChange)
        }
        GlassCard {
            Text(uiText(R.string.jv_language), style = MaterialTheme.typography.titleMedium)
            GlassChoices(listOf("ru" to "Русский", "en" to "English"), language, onLanguageChange)
        }
        GlassAction(uiText(R.string.jv_diagnostics), onClick = onOpenDiagnostics)
        if (!beginner) GlassAction(uiText(R.string.jv_advanced), onClick = { advanced = true })
        GlassCard {
            Text("JustinVPN", style = MaterialTheme.typography.titleLarge)
            GlassSubtitle(uiText(R.string.jv_version, BuildConfig.VERSION_NAME))
        }
    }
    if (!beginner && advanced) GlassDialog(uiText(R.string.jv_advanced), { advanced = false }) {
        Column(Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HelpTitle(words("Применение параметров", "Applying parameters"), words("Применяются при следующем подключении. Протокол и транспорт берутся из выбранного профиля подписки; WireGuard/OpenVPN этот клиент не поддерживает.",
                "Applied on the next connection. Protocol and transport come from the selected subscription profile; this client does not support WireGuard/OpenVPN."))
            HelpTitle("DNS", words("Резолвер для VPN-интерфейса. Запросы к нему проходят внутри туннеля. DNS самих приложений (DoH) и прямых исключений может отличаться.",
                "Resolver advertised by the VPN interface; its queries travel inside the tunnel. App-specific DoH and bypassed traffic can use other resolvers."))
            DnsOption.entries.forEach { dns ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(state.dnsOption == dns, { onDnsSelect(dns) }, modifier = Modifier.auraTouch())
                    Text(dns.title)
                }
            }
            HelpTitle("MTU", words("Максимальный размер пакета TUN. Обычно 1500; 1400 или 1280 можно проверить при зависаниях на мобильной сети. Это не настройка скорости.",
                "Maximum TUN packet size. Usually 1500; try 1400 or 1280 for mobile-network stalls. This is not a speed setting."))
            GlassChoices(listOf(1280, 1400, 1500).map { it.toString() to it.toString() }, state.mtu.toString(),
                { value -> value.toIntOrNull()?.let(onMtuChange) })
            HorizontalDivider()
            AppBypassControls(state, onToggleAppBypass, onBypassPackagesChange)
        }
    }
}
