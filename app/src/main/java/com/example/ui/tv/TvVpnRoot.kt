package com.example.ui.tv

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.data.model.ConnectionStatus
import com.example.ui.components.*
import com.example.ui.screens.*
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Landscape shell with real remote focus; the VPN engine is shared with the phone. */
@Composable
fun TvVpnRoot(
    viewModel: VpnViewModel = viewModel(),
    themeMode: String, onThemeModeChange: (String) -> Unit,
    language: String, onLanguageChange: (String) -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val selected by viewModel.selectedTarget.collectAsStateWithLifecycle()
    val active by viewModel.activeProfile.collectAsStateWithLifecycle()
    val imports by viewModel.importedSubscriptions.collectAsStateWithLifecycle()
    val startup by viewModel.startupConnection.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf("home") }
    var picker by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var consentGranted by rememberSaveable { mutableStateOf(false) }
    val waiting by SimpleVpnService.waiting.collectAsStateWithLifecycle()
    val access by JustinAccount.access.collectAsStateWithLifecycle()
    fun rememberAction(target: ConnectionTarget, wifi: Boolean) {
        consentGranted = false
        val binding = JustinAccount.binding().takeIf { target.sourceId == JUSTIN_SOURCE_ID }
        pending = PendingConsent(target, wifi, false, target.profileKey == null,
            VpnRuntimeSettings.revision(context), binding, ManagedFeedAuthority.proof(binding)).encode()
    }
    val busy = waiting || state.status != ConnectionStatus.DISCONNECTED
    val focus = remember { FocusRequester() }
    val controlsLocked = state.status == ConnectionStatus.DISCONNECTING ||
        state.status == ConnectionStatus.NATIVE_FAILED
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && pending != null) consentGranted = true
        else {
            pending = null
            consentGranted = false
            viewModel.cancelStartup()
            SimpleVpnService.automationFailure(context, "VPN_PERMISSION", false)
        }
    }
    // A result may arrive before the restored process has loaded profiles.
    LaunchedEffect(pending, consentGranted, profiles, imports, access, busy) {
        if (!consentGranted || pending == null) return@LaunchedEffect
        val action = PendingConsent.decode(pending)
        if (action == null || !action.accepts(VpnService.prepare(context) == null,
                VpnRuntimeSettings.guided(context), VpnRuntimeSettings.revision(context)) || busy) {
            pending = null
            consentGranted = false
            SimpleVpnService.automationFailure(context, "VPN_PERMISSION", false)
            return@LaunchedEffect
        }
        if (!viewModel.hasCandidates(action.target)) {
            if (action.target.sourceId == JUSTIN_SOURCE_ID && !access.denied && !access.expired ||
                action.target.sourceId != JUSTIN_SOURCE_ID && !imports.ready && imports.error == null) {
                val expected = pending
                delay(15_000)
                if (pending != expected) return@LaunchedEffect
            }
            pending = null
            consentGranted = false
            SimpleVpnService.automationFailure(context, "SELECT_PROFILE_FIRST", false)
            return@LaunchedEffect
        }
        pending = null
        consentGranted = false
        if (!action.sameGrant(JustinAccount.binding(), ManagedFeedAuthority.proof(action.binding))) {
            SimpleVpnService.automationFailure(context, "VERIFY_ACCOUNT", false)
            return@LaunchedEffect
        }
        if (action.wifi) viewModel.setAutoWifi(context, true, action.target, false)
        else viewModel.startConnection(context, action.target, forceSmart = action.smart)
    }
    fun connect(target: ConnectionTarget, automatic: Boolean = false) {
        if (!automatic) {
            pending = null
            consentGranted = false
            viewModel.cancelStartup()
        }
        if (!viewModel.hasCandidates(target)) { viewModel.cancelStartup(); page = "account"; return }
        if (busy) { viewModel.cancelStartup(); return } // A running VPN is never silently replaced from the remote.
        viewModel.selectTarget(context, target)
        val consent = VpnService.prepare(context)
        if (consent == null) viewModel.startConnection(context, target, forceSmart = target.profileKey == null)
        else { rememberAction(target, false); permission.launch(consent) }
    }
    val failure by SimpleVpnService.startFailure.collectAsStateWithLifecycle()
    failure?.let { rejected ->
        ConnectionStartFailureDialog(rejected, { SimpleVpnService.dismissStartFailure() }) {
            if (it.canRetry(busy, false)) connect(it.target)
        }
    }
    LaunchedEffect(Unit) {
        if (VpnRuntimeSettings.guided(context)) viewModel.changeMode(context, false)
        viewModel.loadConnectionSources(context)
        if (pending != null) viewModel.cancelStartup()
    }
    val managedReady by viewModel.managedStartupReady.collectAsStateWithLifecycle()
    LaunchedEffect(managedReady, profiles, imports.ready, imports.items, selected) {
        if (pending == null && selected.profileKey == null && !selected.addressCatalog)
            viewModel.onProfilesReady(context, selected, false)
    }
    LaunchedEffect(startup) {
        startup?.let { target -> if (viewModel.consumeStartupConnection(target)) connect(target, automatic = true) }
    }
    val owner = LocalLifecycleOwner.current
    var foreground by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) foreground = true
            if (event == Lifecycle.Event.ON_STOP) foreground = false
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshRuntimeSettings(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(foreground) {
        if (foreground) while (isActive) {
            viewModel.refreshSubscription()
            viewModel.updateLatencyNetwork(context)
            delay(60_000)
        }
    }
    LaunchedEffect(page, picker, controlsLocked) {
        if (page == "home" && !picker) { withFrameNanos { }; focus.requestFocus() }
    }
    BackHandler(enabled = page != "home") { page = "home" }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JustinBrandTitle()
            Spacer(Modifier.weight(1f))
            if (page != "home") TvAction(uiText(R.string.jv_home), { page = "home" })
            TvAction(uiText(R.string.jv_account), { page = "account" })
            TvAction(uiText(R.string.jv_settings), { page = "settings" })
        }
        when (page) {
            "account" -> AccountScreen(Modifier.weight(1f), footer = {
                GuidedImports(viewModel, selected.sourceId) { source ->
                    if (!busy) viewModel.selectTarget(context, ConnectionTarget(sourceId = source))
                }
            })
            "diagnostics" -> DiagnosticsScreen(state, viewModel::runSpeedTest, viewModel::runDiagnostics,
                Modifier.weight(1f), viewModel::cancelDiagnostics)
            "settings" -> SettingsScreen(state = state,
                onDnsSelect = viewModel::setDnsOption,
                onOpenSystemVpn = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                        .recoverCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                },
                onToggleAutoConnect = {
                    if (state.autoConnectWifi) viewModel.setAutoWifi(context, false, selected, false)
                    else if (!viewModel.hasCandidates(selected)) page = "account"
                    else {
                        val consent = VpnService.prepare(context)
                        if (consent == null) viewModel.setAutoWifi(context, true, selected, false)
                        else { rememberAction(selected, true); permission.launch(consent) }
                    }
                },
                onToggleLaunchScan = viewModel::toggleScanOnLaunch,
                onToggleLaunchConnect = viewModel::toggleConnectOnLaunch,
                onToggleReconnect = viewModel::toggleReconnect,
                onMtuChange = viewModel::setMtu,
                themeMode = themeMode, onThemeModeChange = onThemeModeChange,
                language = language, onLanguageChange = onLanguageChange,
                onOpenDiagnostics = { page = "diagnostics" }, modifier = Modifier.weight(1f),
                onToggleAppBypass = { viewModel.toggleSplitTunneling(context) },
                onBypassPackagesChange = { viewModel.setBypassPackages(context, it) })
            "bypass" -> BypassScreen(state, { viewModel.toggleRuRouting(context) },
                { viewModel.setDirectDomains(context, it) }, Modifier.weight(1f),
                routingControls = { RoutingProfileControls(viewModel) })
            else -> Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                GlassCard(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Text(when (state.status) {
                        ConnectionStatus.CONNECTED -> words("Подключено", "Connected")
                        ConnectionStatus.DISCONNECTING -> uiText(R.string.jv_disconnecting)
                        ConnectionStatus.NATIVE_FAILED -> uiText(R.string.jv_native_failed)
                        ConnectionStatus.CONNECTING -> words("Подключение…", "Connecting…")
                        ConnectionStatus.DISCONNECTED -> if (waiting) words("Ожидание сети или доступа", "Waiting for network or access")
                            else words("Отключено", "Disconnected")
                    }, style = MaterialTheme.typography.headlineMedium)
                    if (state.status == ConnectionStatus.CONNECTED) Text(actualServer(active, beginner = false), style = MaterialTheme.typography.titleLarge)
                    if (waiting) Text(words("Ожидание восстановления VPN", "Waiting to reconnect VPN"))
                    val actionLabel = when {
                        state.status == ConnectionStatus.NATIVE_FAILED -> uiText(R.string.jv_native_help)
                        state.status == ConnectionStatus.DISCONNECTING -> uiText(R.string.jv_disconnecting)
                        waiting || state.status == ConnectionStatus.CONNECTING -> uiText(R.string.jv_cancel_connection)
                        busy -> words("Отключиться", "Disconnect")
                        else -> "Smart Connect"
                    }
                    TvAction(actionLabel, {
                        when (homeAction(state.status, waiting, pending != null)) {
                            HomeAction.STOP -> {
                                pending = null; consentGranted = false
                                viewModel.cancelStartup(); SimpleVpnService.stopVpn(context)
                            }
                            HomeAction.START_SMART -> connect(selected.homeSmart())
                            HomeAction.NONE -> Unit
                        }
                    }, Modifier.fillMaxWidth().then(if (controlsLocked) Modifier else Modifier.focusRequester(focus)),
                        enabled = !controlsLocked)
                    TvAction(words("Выбрать подключение", "Choose connection"), {
                        pending = null; consentGranted = false
                        viewModel.cancelStartup(); picker = true
                    }, Modifier.fillMaxWidth().then(if (controlsLocked) Modifier.focusRequester(focus) else Modifier))
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvAction(uiText(R.string.jv_bypass), { page = "bypass" }, Modifier.fillMaxWidth())
                    TvAction(uiText(R.string.jv_diagnostics), { page = "diagnostics" }, Modifier.fillMaxWidth())
                    HelpTitle(words("Пульт и подключение", "Remote and connection"), words(
                        "Стрелки перемещают фокус, OK выбирает, Назад закрывает окно. Войдите по коду из бота в разделе «Аккаунт» или импортируйте подписку. Smart Connect проверяет обычные узлы. Для ручной смены работающего сервера сначала отключите VPN. Некоторые прошивки ТВ ограничивают VPN и фоновые службы.",
                        "Use arrows to focus, OK to select and Back to close. Enter your bot code in Account or import a subscription. Smart Connect checks regular nodes. Disconnect before manually replacing a running connection. Some TV firmware limits VPN and background services."))
                }
            }
        }
    }
    if (picker) ProfileBrowserDialog(uiText(R.string.jv_connection_picker), { picker = false }) {
        val closeThen = LocalModalCloseThen.current
        ConnectionPickerScreen(viewModel, profiles, null,
            onChoose = { target -> closeThen { viewModel.cancelStartup(); viewModel.selectTarget(context, target); picker = false } },
            onConnect = { target, _ -> if (!busy) closeThen { picker = false; connect(target) } },
            onSubscribe = { closeThen { picker = false; page = "account" } },
            modifier = Modifier.weight(1f), isConnectionActive = busy, showTitle = false)
    }
}

@Composable
private fun TvAction(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 56.dp).onFocusChanged { focused = it.hasFocus },
        border = BorderStroke(if (focused) 3.dp else 1.dp,
            if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = if (focused)
            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surface)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}
