package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ConnectionStatus
import com.example.ui.components.*
import com.example.ui.viewmodel.VpnUiState
import java.util.Locale

@Composable
internal fun diagnosticMessage(code: String): String = when (code) {
    "CONNECT_VPN_FIRST" -> words("Сначала подключите VPN.", "Connect the VPN first.")
    "VPN_CHANGED", "NETWORK_CHANGED" -> words("Соединение или сеть изменились. Повторите проверку.", "Connection or network changed. Run the check again.")
    "NO_MEASUREMENT_SERVER" -> words("Адрес сервиса измерения скорости не задан в этой сборке. DNS и узлы проверяются отдельно.", "This build has no measurement server configured. DNS and node checks remain available.")
    "MEASUREMENT_NOT_DEPLOYED" -> words("Сервер измерения скорости вернул HTTP 404. Требуется подключить серверный модуль диагностики. HTTPS, DNS и узлы проверяются отдельно.", "The measurement server returned HTTP 404. Its diagnostics module must be deployed. HTTPS, DNS and node checks remain available.")
    "BACKGROUND_START_DENIED" -> words("Android не разрешил фоновый запуск. Откройте приложение и включите настройку снова.", "Android denied background startup. Open the app and enable the setting again.")
    "VPN_PERMISSION" -> words("VPN не запущен. Для подключения нужно разрешение Android. Повторите вручную.", "VPN did not start. Grant Android VPN permission and retry manually.")
    "VERIFY_ACCOUNT" -> words("Проверьте доступ в аккаунте и заново выберите подключение.", "Check account access and select the connection again.")
    "PARTIAL_SUBSCRIPTION" -> words("Получена часть подписки. Сохранены предыдущие профили. Обновите список ещё раз.", "Partial subscription. Previous profiles retained. Refresh again.")
    "NATIVE_STATE_UNKNOWN" -> words("Не удалось подтвердить остановку VPN. Новый туннель не запускается. Принудительно остановите JustinVPN через настройки Android, затем откройте приложение. До этого состояние защиты неизвестно.", "VPN shutdown could not be verified. New tunnels are blocked. Force stop JustinVPN in Android settings, then reopen it. Protection state is unknown until then.")
    "WIFI_PREPARATION_EXHAUSTED" -> words("Автоподключение к этой сети Wi-Fi остановлено после нескольких неудачных проверок. Подключитесь вручную или смените сеть.", "Wi-Fi auto-connect stopped after repeated failed checks. Connect manually or change networks.")
    "WIFI_RESELECT" -> words("После обновления выберите профиль и включите автоподключение в Wi-Fi заново.", "After updating, select a profile and enable Wi-Fi auto-connect again.")
    "SELECT_PROFILE_FIRST" -> words("Сначала выберите доступный профиль и разрешите VPN.", "Select an available profile and grant VPN consent first.")
    "MANUAL_ONLY_PROFILE" -> words("Для автоподключения выберите обычный профиль. Узлы БС и каталог адресов запускаются вручную.", "Select a regular profile for automation. Bypass nodes and address catalogs are started manually.")
    "STORAGE_ERROR" -> words("Не удалось сохранить настройку. Попробуйте ещё раз.", "Could not save this setting. Try again.")
    "DNS_OK" -> words("Резолвер ответил через туннель. Это проверка доступности DNS, не тест всех возможных утечек.", "Resolver replied through the tunnel. This checks DNS reachability, not every possible leak.")
    "DNS_FAILED" -> words("Нет корректного DNS-ответа через туннель. Возможны таймаут или запрет DNS/TCP у узла.", "No valid DNS reply through the tunnel. The node may have timed out or blocked DNS/TCP.")
    "HTTPS_OK" -> words("Два независимых HTTPS-адреса ответили через активный VPN.", "Two independent HTTPS origins replied through the active VPN connection.")
    "CONNECTION_UNVERIFIED" -> words("Не удалось подтвердить соединение. Повторы остановлены. Выберите профиль или запустите Smart Connect снова.", "The connection could not be verified. Retries stopped. Choose a profile or start Smart Connect again.")
    "HTTPS_FAILED" -> words("HTTPS-проверка через туннель не завершилась успешно.", "HTTPS check through the tunnel did not succeed.")
    "VERIFIED_HTTPS" -> words("HTTPS через узел подтверждён", "HTTPS through this node verified")
    "NO_RESPONSE_6S" -> words("Нет ответа за 6 секунд; это не доказывает постоянную недоступность.", "No response within 6 seconds; this does not prove a permanent outage.")
    "TIMEOUT_OR_INTERRUPTED" -> words("Превышено время ожидания.", "Request timed out.")
    "DNS" -> words("Не удалось разрешить имя сервера.", "Could not resolve the server name.")
    "TLS" -> words("Не удалось проверить защищённое соединение с сервером.", "Could not verify the secure server connection.")
    "INVALID_DATA", "INVALID_RESPONSE", "INVALID_DNS_REPLY", "INVALID_PROXY_REPLY", "DNS_PROXY_REJECTED", "INCOMPLETE_DOWNLOAD", "INCOMPLETE_UPLOAD", "EMPTY_RESPONSE" ->
        words("Сервер не вернул ожидаемый ответ. Результат не засчитан.", "Server returned an unexpected response. No result was accepted.")
    else -> if (code.startsWith("HTTP_")) words("Сервер вернул ", "Server returned ") + code
        else words("Проверка не завершена. Повторите её.", "Check did not complete. Try again.")
}

@Composable
fun DiagnosticsScreen(state: VpnUiState, onRunSpeedTest: () -> Unit, onRunDiagnostics: () -> Unit,
    modifier: Modifier = Modifier, onCancel: () -> Unit = {}) {
    DisposableEffect(Unit) { onDispose { onCancel() } }
    val speed = state.speedTestState
    val locale = Locale.forLanguageTag(LocalUiLanguage.current)
    val busy = speed.isRunning || state.isDiagnosticRunning
    GlassPage(modifier) {
        GlassCard { GlassSubtitle(words(
            "Только измеренные результаты. Проверки активного соединения идут через VPN, узлы проверяются отдельно. WebRTC и полный анализ утечек здесь не выполняются.",
            "Only measured results. Active-connection checks go through VPN; nodes are checked separately. WebRTC and a comprehensive leak audit are not performed here.")) }
        GlassCard(Modifier.testTag("speed_test_card")) {
            Text(uiText(R.string.jv_speed_test), style = MaterialTheme.typography.titleLarge)
            GlassSubtitle(words(
                "Короткий замер до сервера JustinVPN: 4 МиБ загрузки и 1 МиБ отправки, плюс служебный трафик. Включает задержку, не равен максимальной скорости линии.",
                "Short test to the JustinVPN measurement server: 4 MiB download and 1 MiB upload, plus overhead. Includes latency, not the maximum line speed."))
            if (speed.isRunning) {
                LinearProgressIndicator(progress = { speed.progress }, modifier = Modifier.fillMaxWidth())
                GlassSubtitle(when (speed.stage) {
                    "DOWNLOAD" -> words("Измеряем загрузку…", "Measuring download…")
                    "UPLOAD" -> words("Измеряем отправку…", "Measuring upload…")
                    else -> words("Проверяем задержку…", "Checking latency…")
                })
            }
            DiagnosticMetric(words("Задержка HTTPS", "HTTPS latency"), if (speed.pingMs > 0) speed.pingMs.toString() + " ms" else "—")
            DiagnosticMetric(uiText(R.string.jv_download), if (speed.downloadSpeedMbps > 0) String.format(locale, "%.1f Mbps", speed.downloadSpeedMbps) else "—")
            DiagnosticMetric(uiText(R.string.jv_upload), if (speed.uploadSpeedMbps > 0) String.format(locale, "%.1f Mbps", speed.uploadSpeedMbps) else "—")
            speed.errorCode?.let { GlassSubtitle(diagnosticMessage(it)) }
            if (state.status == ConnectionStatus.NATIVE_FAILED) GlassSubtitle(diagnosticMessage("NATIVE_STATE_UNKNOWN"))
            else if (state.status != ConnectionStatus.CONNECTED) GlassSubtitle(diagnosticMessage("CONNECT_VPN_FIRST"))
            GlassButton(onClick = onRunSpeedTest, enabled = !busy && state.status == ConnectionStatus.CONNECTED,
                modifier = Modifier.fillMaxWidth().testTag("run_speed_test_button").auraTouch(!busy)) { Text(uiText(R.string.jv_start_test)) }
        }
        DiagnosticDetails("HTTPS / DNS", words(
            "HTTPS проверяет ответ двух независимых адресов через активный VPN. Время включает установление защищённого соединения. DNS отправляет запрос выбранному резолверу через туннель. Это проверка ответа, а не полный тест утечек или собственных DoH-настроек приложений. Проверка не меняет DNS и не переподключает VPN.",
            "HTTPS checks two independent origins through the active VPN and includes secure connection setup. DNS queries the active tunnel's selected resolver. This checks replies, not every leak or app-specific DoH. It does not change DNS or reconnect the VPN.")) {
            if (state.leakResults.isEmpty()) GlassSubtitle(uiText(R.string.jv_not_checked))
            state.leakResults.forEach { result ->
                Text(result.title, style = MaterialTheme.typography.titleMedium)
                GlassSubtitle(result.detectedIp)
                GlassSubtitle(diagnosticMessage(result.statusText))
            }
            state.diagnosticError?.let { GlassSubtitle(diagnosticMessage(it)) }
            DiagnosticsRunButton(busy, onRunDiagnostics)
            if (busy) TextButton(onClick = onCancel) { Text(words("Остановить проверку", "Stop checks")) }
        }
        DiagnosticDetails(uiText(R.string.jv_endpoints), words(
            "До 16 узлов выбранного подключения, до 6 секунд на каждый. Проверяет настоящий HTTPS-ответ через отдельное тестовое соединение каждого узла. Проверка не меняет активный VPN. Чтобы проверить другую подписку или страну, выберите её в списке подключений. Меньшая задержка не гарантирует большую скорость; таймаут не доказывает постоянную недоступность. Кнопка запуска также обновляет HTTPS и DNS.",
            "Checks real HTTPS replies using a separate test connection for up to 16 selected nodes, up to 6 seconds each. It does not replace the active VPN. Select another subscription or country to check its nodes. Lower latency does not guarantee more bandwidth; a timeout does not prove a permanent outage. Running checks also refreshes HTTPS and DNS.")) {
            if (state.endpoints.isEmpty()) GlassSubtitle(uiText(R.string.jv_not_checked))
            state.endpoints.forEach { endpoint ->
                Text(endpoint.name, style = MaterialTheme.typography.titleMedium)
                DiagnosticMetric(endpoint.host, if (endpoint.pingMs > 0) endpoint.pingMs.toString() + " ms" else "—")
                GlassSubtitle(diagnosticMessage(endpoint.status))
            }
            state.diagnosticError?.let { GlassSubtitle(diagnosticMessage(it)) }
            DiagnosticsRunButton(busy, onRunDiagnostics)
            if (busy) TextButton(onClick = onCancel) { Text(words("Остановить проверку", "Stop checks")) }
        }
        if (busy) OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().auraTouch()) {
            Text(words("Остановить проверку", "Stop checks"))
        }
    }
}

@Composable
private fun DiagnosticMetric(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun DiagnosticDetails(title: String, explanation: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    GlassAction(title, onClick = { open = true })
    if (open) GlassDialog(title, { open = false }) {
        GlassSubtitle(explanation)
        content()
    }
}

@Composable
private fun DiagnosticsRunButton(busy: Boolean, onRun: () -> Unit) {
    OutlinedButton(onClick = onRun, enabled = !busy, modifier = Modifier.fillMaxWidth().auraTouch(!busy)) {
        Text(words("Проверить HTTPS, DNS и узлы", "Check HTTPS, DNS and nodes"))
    }
}

@Composable
internal fun ConnectionStartFailureDialog(
    failure: com.example.vpn.StartFailure,
    onDismiss: () -> Unit,
    retry: (com.example.vpn.StartFailure) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(words("VPN не запущен", "VPN did not start")) },
        text = { Text(if (!failure.retryable) diagnosticMessage(failure.reason) else words(
            "Android не разрешил запуск службы или служба недоступна. Оставьте приложение открытым и повторите попытку. Если ошибка повторится, проверьте разрешение VPN и ограничения фоновой работы.",
            "Android refused the service start or the service is unavailable. Keep the app open and retry. If this persists, check VPN permission and background restrictions."
        )) },
        confirmButton = {
            if (failure.retryable) TextButton(onClick = { onDismiss(); retry(failure) }) { Text(words("Повторить", "Retry")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(words("Закрыть", "Close")) } }
    )
}
