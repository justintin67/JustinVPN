package com.example

import android.app.Activity
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.model.ConnectionStatus
import com.example.ui.components.*
import com.example.ui.screens.*
import com.example.ui.theme.VpnAppTheme
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.ConnectionTarget
import com.example.vpn.HomeAction
import com.example.vpn.homeAction
import com.example.vpn.GuidedRoute
import com.example.vpn.PendingConsent
import com.example.vpn.ManagedFeedAuthority
import com.example.vpn.VpnRuntimeSettings
import com.example.vpn.target
import com.example.vpn.afterLocationUpdate
import androidx.compose.ui.graphics.Brush
import com.example.vpn.JUSTIN_SOURCE_ID
import com.example.vpn.JustinAccount
import com.example.vpn.SubscriptionDisplayText
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = getSharedPreferences("justinvpn_settings", MODE_PRIVATE)
        setContent {
            val systemDark = isSystemInDarkTheme()
            var themeMode by remember {
                val stored = preferences.getString("ui_theme_mode", null)
                val explicit = when (stored) {
                    "light" -> "light"
                    "dark" -> "dark"
                    "system" -> if (systemDark) "dark" else "light"
                    else -> if (preferences.getBoolean("dark_theme", true)) "dark" else "light"
                }
                mutableStateOf(explicit)
            }
            LaunchedEffect(Unit) {
                preferences.edit().putString("ui_theme_mode", themeMode).putBoolean("dark_theme", themeMode == "dark").apply()
            }
            var language by remember { mutableStateOf(preferences.getString("ui_language", "ru") ?: "ru") }
            val darkTheme = themeMode != "light"
            CompositionLocalProvider(LocalUiLanguage provides language, LocalGlassDark provides darkTheme, LocalStaticGlass provides true) {
                VpnAppTheme(darkTheme = darkTheme) {
                    val television = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) ==
                        android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
                    if (television) com.example.ui.tv.TvVpnRoot(themeMode = themeMode,
                        onThemeModeChange = { value ->
                            themeMode = value
                            preferences.edit().putString("ui_theme_mode", value).putBoolean("dark_theme", value == "dark").apply()
                        }, language = language, onLanguageChange = { value ->
                            language = value
                            preferences.edit().putString("ui_language", value).apply()
                        })
                    else VpnAppRoot(isDarkTheme = darkTheme, themeMode = themeMode,
                        onThemeModeChange = { value ->
                            themeMode = value
                            preferences.edit().putString("ui_theme_mode", value)
                                .putBoolean("dark_theme", value == "dark").apply()
                        }, language = language,
                        onLanguageChange = { value ->
                            language = value
                            preferences.edit().putString("ui_language", value).apply()
                        })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VpnAppRoot(
    viewModel: VpnViewModel = viewModel(), isDarkTheme: Boolean = true,
    themeMode: String = "dark", onThemeModeChange: (String) -> Unit = {},
    language: String = "ru", onLanguageChange: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("justinvpn_settings", android.content.Context.MODE_PRIVATE) }
    var mode by remember { mutableStateOf(PhoneMode.entries.firstOrNull { it.name == prefs.getString("phone_mode", null) }) }
    var modeDialog by rememberSaveable { mutableStateOf(false) }
    var guidedSource by remember { mutableStateOf(prefs.getString("guided_source", null) ?: JUSTIN_SOURCE_ID) }
    var route by remember { mutableStateOf(GuidedRoute.entries.firstOrNull { it.name == prefs.getString("guided_route", null) } ?: GuidedRoute.AUTO) }
    val beginner = mode == PhoneMode.BEGINNER
    fun rememberRoute(source: String, choice: GuidedRoute) {
        viewModel.cancelStartup()
        guidedSource = source
        route = choice
        prefs.edit().putString("guided_source", source).putString("guided_route", choice.name).apply()
    }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val renewalNotice by JustinAccount.notification.collectAsStateWithLifecycle()
    val selectedProfile by viewModel.selectedProfile.collectAsStateWithLifecycle()
    val selectedTarget by viewModel.selectedTarget.collectAsStateWithLifecycle()
    val activeTarget by viewModel.activeTarget.collectAsStateWithLifecycle()
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val importedSubscriptions by viewModel.importedSubscriptions.collectAsStateWithLifecycle()
    val startupConnection by viewModel.startupConnection.collectAsStateWithLifecycle()
    val notificationsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(uiState.autoConnectWifi) {
        if (uiState.autoConnectWifi && android.os.Build.VERSION.SDK_INT >= 33 &&
            !prefs.getBoolean("wifi_notification_prompted", false) &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("wifi_notification_prompted", true).apply()
            notificationsPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // A missing/deleted import must never silently start JustinVPN instead.
    val available = if (guidedSource == JUSTIN_SOURCE_ID) profiles else
        importedSubscriptions.items.firstOrNull { it.id == guidedSource }?.profiles.orEmpty()
    val verifiedLocations by viewModel.verifiedLocations.collectAsStateWithLifecycle()
    LaunchedEffect(guidedSource, route, verifiedLocations) {
        if (route == GuidedRoute.FI &&
            ConnectionTarget(guidedSource, "FI").afterLocationUpdate(verifiedLocations, verifiedLocations.isNotEmpty()).country == "ES") {
            route = GuidedRoute.ES
            prefs.edit().putString("guided_route", route.name).apply()
        }
    }
    val guidedTarget = remember(available, guidedSource, route) { route.target(guidedSource, available) }
    val homeTarget = if (!beginner) selectedTarget.homeSmart()
        else if (route == GuidedRoute.CDN) ConnectionTarget(guidedSource).homeSmart()
        else guidedTarget?.homeSmart()
    LaunchedEffect(Unit) {
        viewModel.loadConnectionSources(context)
        if (beginner) viewModel.editRoutingProfile(context, null)
    }
    if (mode == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            ModePicker(null, {}) { choice ->
                mode = choice
                com.example.vpn.VpnRuntimeSettings.changeMode(context, choice == PhoneMode.BEGINNER)
                if (choice == PhoneMode.BEGINNER) viewModel.editRoutingProfile(context, null)
            }
        }
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var subscriptionRefreshActive by remember {
        mutableStateOf(
            lifecycleOwner.lifecycle.currentState.isAtLeast(
                Lifecycle.State.STARTED
            )
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> subscriptionRefreshActive = true
                Lifecycle.Event.ON_STOP -> subscriptionRefreshActive = false
                Lifecycle.Event.ON_RESUME -> viewModel.refreshRuntimeSettings(context)
                else -> Unit
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(subscriptionRefreshActive) {
        if (subscriptionRefreshActive) {
            JustinAccount.checkNow()
            viewModel.refreshSubscription()

            while (isActive) {
                delay(30 * 60 * 1000L)
                viewModel.refreshSubscription()
            }
        }
    }

    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showServerPicker by rememberSaveable { mutableStateOf(false) }
    var guidedServerList by rememberSaveable { mutableStateOf(false) }
    var pendingAction by rememberSaveable { mutableStateOf<String?>(null) }
    fun savePermission(target: ConnectionTarget, wifi: Boolean, smart: Boolean) {
        val binding = JustinAccount.binding().takeIf { target.sourceId == JUSTIN_SOURCE_ID }
        pendingAction = PendingConsent(target, wifi, beginner, smart, VpnRuntimeSettings.revision(context),
            binding, ManagedFeedAuthority.proof(binding)).encode()
    }
    var switchTarget by remember { mutableStateOf<Pair<ConnectionTarget, Boolean>?>(null) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val action = PendingConsent.decode(pendingAction)
        pendingAction = null
        if (action != null && action.accepts(result.resultCode == Activity.RESULT_OK &&
                VpnService.prepare(context) == null, beginner, VpnRuntimeSettings.revision(context)) &&
                action.sameGrant(JustinAccount.binding(), ManagedFeedAuthority.proof(action.binding)) && viewModel.hasCandidates(action.target, beginner)) {
            if (action.wifi) viewModel.setAutoWifi(context, true, action.target, beginner)
            else viewModel.startConnection(context, action.target, forceSmart = action.smart, guided = beginner)
        } else {
            viewModel.cancelStartup()
            com.example.vpn.SimpleVpnService.automationFailure(context, "VPN_PERMISSION", false)
        }
    }

    val connect: (ConnectionTarget, Boolean) -> Unit = { target, smart ->
        if (!viewModel.hasCandidates(target, guided = beginner)) {
            showServerPicker = true
        } else {
            if (!beginner) viewModel.selectTarget(context, target)
            else if (target.sourceId != guidedSource || target.profileKey != null) rememberRoute(target.sourceId, GuidedRoute.AUTO)
            val permission = VpnService.prepare(context)
            if (permission == null) {
                viewModel.startConnection(context, target, forceSmart = smart, guided = beginner)
            } else {
                savePermission(target, false, smart)
                vpnPermissionLauncher.launch(permission)
            }
        }
    }
    val failure by com.example.vpn.SimpleVpnService.startFailure.collectAsStateWithLifecycle()
    failure?.let { rejected ->
        ConnectionStartFailureDialog(rejected, { com.example.vpn.SimpleVpnService.dismissStartFailure() }) {
            if (it.canRetry(uiState.status != ConnectionStatus.DISCONNECTED, beginner)) {
                connect(it.target, it.smart)
            }
        }
    }
    val managedReady by viewModel.managedStartupReady.collectAsStateWithLifecycle()
    LaunchedEffect(managedReady, profiles, importedSubscriptions.ready, importedSubscriptions.items, selectedTarget, guidedTarget, beginner) {
        val target = if (beginner) guidedTarget else selectedTarget
        if (target != null && target.profileKey == null && !target.addressCatalog && pendingAction == null)
            viewModel.onProfilesReady(context, target, beginner)
    }
    LaunchedEffect(startupConnection) {
        startupConnection?.let { target ->
            if (viewModel.consumeStartupConnection(target)) connect(target, true)
        }
    }
    var waitingToSwitch by remember { mutableStateOf<Pair<ConnectionTarget, Boolean>?>(null) }
    LaunchedEffect(uiState.status, waitingToSwitch) {
        val next = waitingToSwitch
        if (uiState.status == ConnectionStatus.DISCONNECTED && next != null) {
            waitingToSwitch = null
            connect(next.first, next.second)
        }
    }
    val waitingForAccess by com.example.vpn.SimpleVpnService.waiting.collectAsStateWithLifecycle()
    val isConnectionActive = waitingForAccess || uiState.status != ConnectionStatus.DISCONNECTED
    val onConnectToggle = {
        viewModel.cancelStartup()
        when (homeAction(uiState.status, waitingForAccess, pendingAction != null)) {
            HomeAction.STOP -> {
                pendingAction = null
                waitingToSwitch = null
                switchTarget = null
                com.example.vpn.SimpleVpnService.stopVpn(context)
            }
            HomeAction.START_SMART -> if (homeTarget != null && viewModel.hasCandidates(homeTarget, guided = beginner))
                connect(homeTarget, true) else { guidedServerList = false; showServerPicker = true }
            HomeAction.NONE -> Unit
        }
    }
    val shownTarget = activeTarget ?: selectedTarget
    val connected = uiState.status == ConnectionStatus.CONNECTED
    val shownProfile = if (connected) activeProfile else selectedProfile.takeIf { shownTarget.sourceId == JUSTIN_SOURCE_ID }
    val shownCountry = shownTarget.country
    val sourceName = when {
        shownCountry != null -> SubscriptionDisplayText.locationName(shownCountry, java.util.Locale.forLanguageTag(language),
            listOfNotNull(shownProfile?.label))
        shownTarget.sourceId != JUSTIN_SOURCE_ID ->
            importedSubscriptions.items.find { it.id == shownTarget.sourceId }?.name.orEmpty()
                .ifBlank { uiText(R.string.jv_sub_untitled) }
        else -> null
    }
    var showSubscriptionAccess by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    val screenState = rememberSaveableStateHolder()
    val pageReveal = remember { Animatable(1f) }
    LaunchedEffect(selectedTabIndex, showDiagnostics) {
        pageReveal.snapTo(0.72f)
        pageReveal.animateTo(1f, tween(180))
    }
    BackHandler(enabled = showDiagnostics || selectedTabIndex != 0) {
        if (showDiagnostics) showDiagnostics = false else selectedTabIndex = 0
    }
    val titles = listOf(R.string.jv_home, R.string.jv_bypass, R.string.jv_settings, R.string.jv_account)
    val navIcons = listOf(R.drawable.ic_shield, R.drawable.ic_route, R.drawable.ic_timer, R.drawable.ic_globe)
    val title = if (showDiagnostics) uiText(R.string.jv_diagnostics)
        else if (selectedTabIndex == 0) "JustinVPN" else uiText(titles[selectedTabIndex])
    val tint = if (isDarkTheme) Color(0xFF16352A) else Color(0xFFEDE5FA)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint, MaterialTheme.colorScheme.background)))) {
        Scaffold(
            modifier = Modifier.fillMaxSize(), containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = {
                        if (selectedTabIndex == 0 && !showDiagnostics) JustinBrandTitle()
                        else Text(title, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
                    },
                    navigationIcon = {
                        if (showDiagnostics) IconButton(onClick = { showDiagnostics = false }, modifier = Modifier.auraTouch()) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, uiText(R.string.jv_back))
                        }
                    },
                    actions = {
                        if (selectedTabIndex != 3 && !showDiagnostics) IconButton(onClick = { selectedTabIndex = 3 }, modifier = Modifier.size(48.dp).auraTouch().padding(3.dp).glassSurface(radius = 24)) {
                            Icon(Icons.Default.Person, uiText(R.string.jv_account), tint = MaterialTheme.colorScheme.primary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            },
            bottomBar = {
                Box(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).glassSurface(prominent = true)) {
                    NavigationBar(containerColor = Color.Transparent, tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0)) {
                        titles.forEachIndexed { index, label ->
                            NavigationBarItem(selected = selectedTabIndex == index,
                                onClick = { selectedTabIndex = index; showDiagnostics = false },
                                icon = {
                                    when (index) {
                                        2 -> Icon(Icons.Default.Settings, null)
                                        3 -> Icon(Icons.Default.Person, null)
                                        else -> Icon(painterResource(navIcons[index]), null, modifier = Modifier.size(23.dp))
                                    }
                                },
                                label = { Text(uiText(label), fontSize = 11.sp, maxLines = 1) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant),
                                modifier = Modifier.testTag(listOf("nav_protection", "nav_bypass", "nav_settings", "nav_account")[index]).auraTouch())
                        }
                    }
                }
            }
        ) { innerPadding ->
            screenState.SaveableStateProvider(if (showDiagnostics) "diagnostics" else "tab_$selectedTabIndex") {
                val pageModifier = Modifier.padding(innerPadding).graphicsLayer { alpha = pageReveal.value }
                if (showDiagnostics) {
                    DiagnosticsScreen(uiState, viewModel::runSpeedTest, viewModel::runDiagnostics, pageModifier,
                        onCancel = viewModel::cancelDiagnostics)
                } else when (selectedTabIndex) {
                    0 -> HomeScreen(state = uiState, waiting = waitingForAccess, onConnectToggle = onConnectToggle,
                        onOpenServers = { viewModel.cancelStartup(); guidedServerList = false; showServerPicker = true }, formatDuration = viewModel::formatDuration,
                        formatDataVolume = viewModel::formatDataVolume, isDarkTheme = isDarkTheme, modifier = pageModifier,
                        profileLabel = when {
                            connected -> actualServer(activeProfile, beginner)
                            waitingForAccess -> words("Ожидание восстановления VPN. Нажмите для отмены", "Waiting to reconnect VPN. Press to cancel")
                            uiState.startupScanRunning -> words("Проверяем узлы перед подключением…", "Checking nodes before connecting…")
                            beginner -> (if (route == GuidedRoute.CDN) GuidedRoute.AUTO else route).title()
                            else -> sourceName ?: shownProfile?.let { "${it.protocol} · ${it.transport.uppercase()}" }
                        },
                        profileEndpoint = shownProfile?.let { "${it.address}:${it.port}" },
                        showProfileEndpoint = !beginner && (connected || sourceName == null),
                        beginner = beginner, connectedSinceMs = viewModel.connectedSinceMs)
                    1 -> BypassScreen(state = uiState,
                        onToggleRuRouting = { viewModel.toggleRuRouting(context) },
                        onDirectDomainsChange = { domains -> viewModel.setDirectDomains(context, domains) },
                        modifier = pageModifier,
                        beginner = beginner, modeAction = {
                            GlassAction(words("Открыть настройки", "Open settings"),
                                words("Для доступа к продвинутым настройкам измените режим в настройках.",
                                    "For advanced controls, change your mode in Settings."),
                                { selectedTabIndex = 2; modeDialog = true })
                        },
                        routingControls = { RoutingProfileControls(viewModel) })
                    2 -> SettingsScreen(state = uiState,
                        onDnsSelect = viewModel::setDnsOption,
                        onOpenSystemVpn = {
                            runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_VPN_SETTINGS)) }
                                .recoverCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS)) }
                        },
                        onToggleAutoConnect = {
                            viewModel.cancelStartup()
                            val target = (if (beginner) guidedTarget else selectedTarget) ?: ConnectionTarget()
                            if (uiState.autoConnectWifi) viewModel.setAutoWifi(context, false, target, beginner)
                            else if (!viewModel.hasCandidates(target, beginner)) showServerPicker = true
                            else {
                                val permission = VpnService.prepare(context)
                                if (permission == null) viewModel.setAutoWifi(context, true, target, beginner)
                                else {
                                    savePermission(target, true, target.profileKey == null)
                                    vpnPermissionLauncher.launch(permission)
                                }
                            }
                        },
                        onToggleLaunchScan = viewModel::toggleScanOnLaunch,
                        onToggleLaunchConnect = viewModel::toggleConnectOnLaunch,
                        onToggleReconnect = viewModel::toggleReconnect,
                        onMtuChange = viewModel::setMtu,
                        onToggleAppBypass = { viewModel.toggleSplitTunneling(context) },
                        onBypassPackagesChange = { viewModel.setBypassPackages(context, it) },
                        themeMode = themeMode, onThemeModeChange = onThemeModeChange,
                        language = language, onLanguageChange = onLanguageChange,
                        onOpenDiagnostics = { showDiagnostics = true }, modifier = pageModifier,
                        beginner = beginner, modeAction = {
                            GlassAction(words("Режим", "Mode"), mode?.label(), { modeDialog = true }, Modifier.testTag("mode_settings"))
                        })
                    3 -> AccountScreen(
                        modifier = pageModifier, openSubscriptionAccess = showSubscriptionAccess,
                        onSubscriptionAccessOpened = { showSubscriptionAccess = false },
                        footer = {
                            if (beginner) GuidedImports(viewModel, guidedSource) { source ->
                                rememberRoute(source, GuidedRoute.AUTO)
                            }
                        }
                    )
                }
            }
        }
    if (modeDialog) ModePicker(mode, { modeDialog = false }) { choice ->
        if (choice != mode) {
            if (choice == PhoneMode.BEGINNER) {
                rememberRoute(selectedTarget.sourceId, if (selectedTarget.profileKey != null) GuidedRoute.AUTO
                    else com.example.vpn.guidedCountry(selectedTarget.country) ?: GuidedRoute.AUTO)
            } else {
                viewModel.selectTarget(context, (guidedTarget ?: ConnectionTarget(guidedSource, route.name.takeIf {
                    route == GuidedRoute.ES || route == GuidedRoute.SE || route == GuidedRoute.FI
                })).homeSmart())
            }
            mode = choice
            viewModel.changeMode(context, choice == PhoneMode.BEGINNER)
            viewModel.editRoutingProfile(context, null)
            viewModel.cancelLatencyScan()
            showDiagnostics = false
            showServerPicker = false
            waitingToSwitch = null
            switchTarget = null
        }
        modeDialog = false
    }
    if (showServerPicker && beginner && !guidedServerList) {
        GuidedPicker(guidedSource, available, route, dismiss = { showServerPicker = false },
            select = { choice, target ->
                showServerPicker = false
                if (uiState.status == ConnectionStatus.DISCONNECTED && !waitingForAccess) rememberRoute(guidedSource, choice)
                else if (connected && activeTarget != target) switchTarget = target to (target.profileKey == null)
            }, account = { showServerPicker = false; selectedTabIndex = 3 },
            servers = { guidedServerList = true; showServerPicker = true },
            connectWhitelist = { target ->
                viewModel.cancelStartup()
                when (uiState.status) {
                    ConnectionStatus.CONNECTED -> {
                        if (activeTarget != target) switchTarget = target to false
                        else showServerPicker = false
                    }
                    ConnectionStatus.DISCONNECTED -> {
                        showServerPicker = false
                        if (!waitingForAccess) connect(target, false)
                    }
                    else -> Unit
                }
            })
    } else if (showServerPicker) {
        ProfileBrowserDialog(title = uiText(R.string.jv_connection_picker),
            onDismiss = { showServerPicker = false }) {
                val closeThen = LocalModalCloseThen.current
                ConnectionPickerScreen(
                    viewModel = viewModel, profiles = profiles, selectedProfile = selectedProfile,
                    onChoose = { target -> closeThen {
                        viewModel.cancelStartup()
                        if (beginner) rememberRoute(target.sourceId, com.example.vpn.guidedCountry(target.country) ?: GuidedRoute.AUTO)
                        else viewModel.selectTarget(context, target)
                        showServerPicker = false
                    } },
                    allowCatalog = !beginner, phoneWhitelist = true,
                    onConnect = { target, smart -> closeThen {
                        viewModel.cancelStartup()
                        when (uiState.status) {
                            ConnectionStatus.CONNECTED -> {
                                if (activeTarget != target) switchTarget = target to smart
                                else showServerPicker = false
                            }
                            ConnectionStatus.DISCONNECTED -> {
                                showServerPicker = false
                                if (!waitingForAccess) connect(target, smart)
                            }
                            else -> Unit
                        }
                    } },
                    onSubscribe = { closeThen {
                        showServerPicker = false
                        selectedTabIndex = 3
                        showSubscriptionAccess = true
                    } },
                    modifier = Modifier.weight(1f),
                    isConnectionActive = isConnectionActive, showTitle = false
                )
        }
    }
    if (renewalNotice) {
        AlertDialog(
            onDismissRequest = JustinAccount::dismissNotification,
            title = { Text(uiText(R.string.jv_account_expired)) },
            text = { Text(uiText(R.string.jv_account_expired_offer)) },
            confirmButton = {
                TextButton(onClick = {
                    JustinAccount.dismissNotification()
                    showServerPicker = false
                    selectedTabIndex = 3
                    openJustinBot(context) { showSubscriptionAccess = true }
                }) { Text(uiText(R.string.jv_renew)) }
            },
            dismissButton = {
                TextButton(onClick = JustinAccount::dismissNotification) {
                    Text(uiText(R.string.jv_account_decline))
                }
            },
        )
    }
    switchTarget?.let { (target, smart) ->
        AlertDialog(
            onDismissRequest = { switchTarget = null },
            title = { Text(uiText(R.string.jv_sub_switch_title)) },
            text = { Text(uiText(R.string.jv_sub_switch_body)) },
            confirmButton = {
                TextButton(onClick = {
                    switchTarget = null
                    showServerPicker = false
                    if (beginner) rememberRoute(target.sourceId, when {
                        target.profileKey != null -> GuidedRoute.AUTO
                        target.country == "SE" -> GuidedRoute.SE
                        target.country == "ES" -> GuidedRoute.ES
                        target.country == "FI" -> GuidedRoute.FI
                        else -> GuidedRoute.AUTO
                    })
                    waitingToSwitch = target to smart
                    com.example.vpn.SimpleVpnService.stopVpn(context)
                }) { Text(uiText(R.string.jv_connect)) }
            },
            dismissButton = { TextButton(onClick = { switchTarget = null }) { Text(uiText(R.string.jv_close)) } }
        )
    }
    }
}
