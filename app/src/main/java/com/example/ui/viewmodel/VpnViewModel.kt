package com.example.ui.viewmodel

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.example.BuildConfig
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.ConnectionStatus
import com.example.data.model.DnsOption
import com.example.data.model.EndpointPing
import com.example.data.model.LeakTestResult
import com.example.data.model.ServerCategory
import com.example.data.model.VpnProtocol
import com.example.data.model.VpnServer
import com.example.data.repository.VpnRepository
import com.example.vpn.*
import android.net.ConnectivityManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SpeedTestState(
    val isRunning: Boolean = false,
    val stage: String = "Idle",
    val pingMs: Int = 0,
    val downloadSpeedMbps: Float = 0f,
    val uploadSpeedMbps: Float = 0f,
    val progress: Float = 0f,
    val errorCode: String? = null,
    val bytesTransferred: Long = 0
)

data class VpnUiState(
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val selectedServer: VpnServer? = null,
    val durationSeconds: Long = 0,
    val downloadSpeedMbps: Float = 0f,
    val uploadSpeedMbps: Float = 0f,
    val totalDownloadedMb: Float = 0f,
    val totalUploadedMb: Float = 0f,
    val assignedIp: String = "—",
    val realIp: String = "—",
    val protocol: VpnProtocol = VpnProtocol.WIREGUARD,
    val dnsOption: DnsOption = DnsOption.CLOUDFLARE,
    val killSwitchEnabled: Boolean = false,
    val systemVpnStatusKnown: Boolean = false,
    val alwaysOnEnabled: Boolean = false,
    val autoConnectWifi: Boolean = false,
    val scanOnLaunch: Boolean = false,
    val connectOnLaunch: Boolean = false,
    val reconnectEnabled: Boolean = false,
    val mtu: Int = 1500,
    val settingsError: String? = null,
    val diagnosticError: String? = null,
    val startupScanRunning: Boolean = false,
    val ruRoutingEnabled: Boolean = false,
    val splitTunnelingEnabled: Boolean = false,
    val bypassPackages: Set<String> = emptySet(),
    val directDomains: Set<String> = emptySet(),
    val searchQuery: String = "",
    val activeCategory: ServerCategory = ServerCategory.ALL,
    val speedTestState: SpeedTestState = SpeedTestState(),
    val isDiagnosticRunning: Boolean = false,
    val endpoints: List<EndpointPing> = emptyList(),
    val leakResults: List<LeakTestResult> = emptyList()
)

class VpnViewModel(
    private val repository: VpnRepository = VpnRepository(),
    private val subscriptionRepository: SubscriptionRepository = SubscriptionRepository()
) : ViewModel() {

    private val _profiles = MutableStateFlow<List<VlessRealityProfile>>(emptyList())
    private val _selectedProfile = MutableStateFlow<VlessRealityProfile?>(null)
    private val _selectedTarget = MutableStateFlow(ConnectionTarget())
    internal val selectedTarget = _selectedTarget.asStateFlow()
    internal val activeTarget = SimpleVpnService.connectedTarget
    internal val activeProfile = SimpleVpnService.connectedProfile

    private val imported = ImportedSubscriptions(viewModelScope)
    internal val importedSubscriptions = imported.state
    private var addressCatalog: AddressCatalogEntry? = null
    private var accountContext: Context? = null
    private var managedOwner: String? = null
    private val addressCatalogMutex = Mutex()
    private val _routingProfiles = MutableStateFlow(RoutingProfiles())
    internal val routingProfiles = _routingProfiles.asStateFlow()
    private val _routingEditor = MutableStateFlow<String?>(null)
    internal val routingEditor = _routingEditor.asStateFlow()

    private val _latency = MutableStateFlow<Map<ConnectionTarget, LatencyScanState>>(emptyMap())
    internal val latency = _latency.asStateFlow()
    private var latencyJob: Job? = null
    private var scanSequence = 0
    private val lastScans = mutableMapOf<ConnectionTarget, Long>()
    private var latencyNetwork: android.net.Network? = null
    private var initialized = false
    private var startupHandled = false
    private var startupManaged = false
    private var startupJob: Job? = null
    private val _verifiedLocations = MutableStateFlow<List<VlessRealityProfile>>(emptyList())
    private val _managedStartupReady = MutableStateFlow(false)
    internal val managedStartupReady = _managedStartupReady.asStateFlow()
    internal val verifiedLocations = _verifiedLocations.asStateFlow()
    private val startupTicket = StartupTicket()
    private var measuredStartupTarget: ConnectionTarget? = null
    private val _startupConnection = MutableStateFlow<ConnectionTarget?>(null)
    internal val startupConnection = _startupConnection.asStateFlow()

    val profiles: StateFlow<List<VlessRealityProfile>> = _profiles.asStateFlow()
    val selectedProfile: StateFlow<VlessRealityProfile?> = _selectedProfile.asStateFlow()
    private val _uiState = MutableStateFlow(
        VpnUiState(
            status = SimpleVpnService.serviceStatus.value,
            endpoints = emptyList(),
        )
    )
    val uiState: StateFlow<VpnUiState> = _uiState.asStateFlow()

    val servers: StateFlow<List<VpnServer>> = repository.servers

    val filteredServers: StateFlow<List<VpnServer>> = combine(
        servers,
        _uiState
    ) { serverList, state ->
        serverList.filter { server ->
            val matchesCategory = if (state.activeCategory == ServerCategory.ALL) {
                true
            } else {
                server.categories.contains(state.activeCategory)
            }
            val matchesQuery = if (state.searchQuery.isBlank()) {
                true
            } else {
                server.city.contains(state.searchQuery, ignoreCase = true) ||
                    server.country.contains(state.searchQuery, ignoreCase = true)
            }
            matchesCategory && matchesQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())


    private val subscriptionRefreshMutex = Mutex()
    private val _justinRefreshing = MutableStateFlow(false)
    internal val justinRefreshing = _justinRefreshing.asStateFlow()
    private val _managedDownloadFailure = MutableStateFlow<SubscriptionHwidFailure?>(null)
    internal val managedDownloadFailure = _managedDownloadFailure.asStateFlow()
    private var lastSubscriptionRefreshMs: Long = 0L

    var connectedSinceMs by androidx.compose.runtime.mutableLongStateOf(0L)
        private set
    private var speedTestJob: Job? = null
    private var diagnosticJob: Job? = null

    init {
        viewModelScope.launch {
            SimpleVpnService.systemVpnState.collect { state ->
                _uiState.update { it.copy(killSwitchEnabled = state.lockdown == true,
                    systemVpnStatusKnown = state.lockdown != null, alwaysOnEnabled = state.alwaysOn == true) }
            }
        }
        // Reflect the profile actually verified by the VPN service, not the first candidate.
        viewModelScope.launch {
            SimpleVpnService.connectedProfile.collect { connected ->
                if (connected != null && activeTarget.value?.sourceId == JUSTIN_SOURCE_ID &&
                    _selectedTarget.value == activeTarget.value
                ) {
                    _selectedProfile.value = SubscriptionRefreshPolicy.resolve(
                        _profiles.value, SubscriptionRefreshPolicy.choiceKey(connected)
                    ) ?: connected
                }
            }
        }

        // Collect SimpleVpnService state
        viewModelScope.launch {
            SimpleVpnService.serviceStatus.collect { serviceStatus ->
                _uiState.update { current ->
                    current.copy(
                        status = serviceStatus
                    )
                }

                if (serviceStatus == ConnectionStatus.CONNECTED) {
                    if (connectedSinceMs == 0L) connectedSinceMs = SystemClock.elapsedRealtime()
                } else if (serviceStatus == ConnectionStatus.DISCONNECTED) {
                    connectedSinceMs = 0L
                }
                if (serviceStatus != ConnectionStatus.CONNECTED) {
                    speedTestJob?.cancel()
                    _uiState.update { current -> current.copy(speedTestState = SpeedTestState(
                        errorCode = "VPN_CHANGED".takeIf { current.speedTestState.isRunning }), leakResults = emptyList()) }
                }
            }
        }
    }

    fun refreshSubscription(force: Boolean = false) {
        val context = accountContext ?: return
        val access = JustinAccount.access.value
        val device = access.deviceId?.takeIf { access.permits() } ?: return
        val token = JustinAccount.credential(device) ?: return
        val ownerSession = JustinAccount.binding() ?: return
        fun stillOwner() = JustinAccount.access.value.permits() && JustinAccount.binding() == ownerSession
        viewModelScope.launch {
            subscriptionRefreshMutex.withLock {
                if (!stillOwner()) return@withLock
                val now = SystemClock.elapsedRealtime()
                if (!force && lastSubscriptionRefreshMs > 0 && now - lastSubscriptionRefreshMs < 60_000) {
                    return@withLock
                }
                lastSubscriptionRefreshMs = now
                invalidateManagedStartup()
                _justinRefreshing.value = true
                _managedDownloadFailure.value = null
                val cache = ManagedProfileCache(context)
                try {
                    val cachedProof = ManagedFeedAuthority.proof(ownerSession)
                    if (cachedProof != null && _profiles.value.isEmpty()) {
                        val saved = withContext(Dispatchers.IO) { runCatching { cache.load(device, cachedProof) }.getOrDefault(emptyList()) }
                        if (saved.isNotEmpty() && stillOwner()) {
                            val target = _selectedTarget.value.takeIf { it.addressCatalog && it.sourceId == JUSTIN_SOURCE_ID }
                            val base = target?.let { choice ->
                                SubscriptionRefreshPolicy.resolve(saved.filter(choice::matchesManagedProfile), choice.profileKey)
                            }
                            val previous = if (base != null) {
                                withContext(Dispatchers.IO) {
                                    runCatching { AddressCatalogStore(context, device, SmartConnectProfileKey.of(base)).read() }.getOrNull()
                                }
                            } else null
                            if (stillOwner() && ManagedFeedAuthority.permits(ownerSession, cachedProof)) {
                                profilesBinding = ownerSession
                                profilesProof = cachedProof
                                addressCatalog = previous
                                applyManagedUpdate(SubscriptionParseResult(saved), saved, cached = true)
                            }
                        }
                    }
                    val url = withContext(Dispatchers.IO) {
                        val response = org.json.JSONObject(JustinAccountApi.request("subscription", token))
                        if (!response.getBoolean("isActive")) return@withContext null
                        ManagedSubscriptionStore.validatedUrl(response.getString("subscriptionUrl"))
                    } ?: run { JustinAccount.checkNow(); return@withLock }
                    val (update, proof) = ManagedFeedAuthority.refresh(ownerSession, ::stillOwner,
                        { JustinAccount.purgeRetainedGrant(device, ownerSession) },
                        { JustinAccount.binding() == ownerSession && JustinAccount.access.value.deviceId == device }) {
                        subscriptionRepository.loadUpdate(url, compareImport = force, managedDeviceId = device)
                    }
                    if (proof == null) return@withLock
                    if (stillOwner() && update.profiles.isNotEmpty()) {
                        val snapshot = _profiles.value
                        val stored = withContext(Dispatchers.Default) {
                            SubscriptionRefreshPolicy.reconcile(if (profilesBinding == ownerSession && profilesProof == proof) snapshot else emptyList(), update)
                        }
                        if (!stillOwner() || _profiles.value !== snapshot) return@withLock
                        withContext(Dispatchers.IO) { cache.save(device, stored, ownerSession, proof) }
                        if (stillOwner() && ManagedFeedAuthority.permits(ownerSession, proof)) {
                            if (proof != profilesProof || profilesBinding != ownerSession) addressCatalog = null
                            profilesBinding = ownerSession
                            profilesProof = proof
                            applyManagedUpdate(update, stored)
                        }
                    } else if (stillOwner()) {
                        _managedDownloadFailure.value = SubscriptionHwidFailure.NONE
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = if (e is SubscriptionHttpException) "HTTP_${e.statusCode}; hwid=${e.hwidFailure.name}"
                        else SafeDiagnostics.failureReason(e)
                    android.util.Log.w("VpnViewModel", "Managed subscription refresh failed; reason=$reason")
                    if (stillOwner()) {
                        if (ManagedFeedAuthority.proof(ownerSession) == null) {
                            invalidateManagedStartup()
                            profilesBinding = null
                            profilesProof = null
                            _profiles.value = emptyList()
                            addressCatalog = null
                            if (_selectedTarget.value.sourceId == JUSTIN_SOURCE_ID) _selectedProfile.value = null
                        }
                        _managedDownloadFailure.value = (e as? SubscriptionHttpException)?.hwidFailure
                            ?: SubscriptionHwidFailure.NONE
                    }
                    if (e is JustinAccountError && e.suspended) JustinAccount.noteSuspension(device, ownerSession, e)
                    else if (e is JustinAccountError && e.status in listOf(401, 403)) JustinAccount.checkNow()
                } finally {
                    _justinRefreshing.value = false
                }
            }
        }
    }

    private var profilesBinding: String? = null
    private var profilesProof: String? = null

    private fun canUseManaged(device: String? = JustinAccount.access.value.deviceId): Boolean {
        val access = JustinAccount.access.value
        return device != null && access.deviceId == device && access.permits() &&
            profilesBinding == JustinAccount.binding() && ManagedFeedAuthority.permits(profilesBinding, profilesProof)
    }

    private fun applyManagedUpdate(update: SubscriptionParseResult, updated: List<VlessRealityProfile>,
                                   cached: Boolean = false) {
        if (update.profiles.isEmpty()) {
            android.util.Log.w("VpnViewModel", "Managed subscription has no accepted profiles")
            return
        }
        if (!cached) _uiState.update {
            if (!update.isComplete) it.copy(settingsError = "PARTIAL_SUBSCRIPTION")
            else if (it.settingsError == "PARTIAL_SUBSCRIPTION") it.copy(settingsError = null) else it
        }
        val previousSelection = _selectedProfile.value
        _profiles.value = updated
        _managedStartupReady.value = update.permitsManagedStartup(cached, updated)
        _verifiedLocations.value = if (!cached && update.authoritativeLocation()) updated else emptyList()
        if (_selectedTarget.value.sourceId == JUSTIN_SOURCE_ID)
            restoreChoice(_selectedTarget.value, updated.filter(_selectedTarget.value::matchesManagedProfile))
        adoptManagedCountryIfNeeded()
        val target = _selectedTarget.value
        // A managed refresh must not replace the visible selection of another provider.
        if (target.sourceId != JUSTIN_SOURCE_ID) return
        val displayProfiles = candidates(target)
        _selectedProfile.value = previousSelection?.let {
            SubscriptionRefreshPolicy.resolve(displayProfiles, SubscriptionRefreshPolicy.choiceKey(it))
        } ?: displayProfiles.firstOrNull()
    }

    internal fun loadConnectionSources(context: Context) {
        if (!initialized) {
            val prefs = context.getSharedPreferences("justinvpn_settings", Context.MODE_PRIVATE)
            _selectedTarget.value = ConnectionTarget(
                sourceId = prefs.getString("selected_source", JUSTIN_SOURCE_ID) ?: JUSTIN_SOURCE_ID,
                country = prefs.getString("selected_country", null),
                profileKey = prefs.getString("selected_profile_key", null),
                addressCatalog = prefs.getBoolean("selected_address_catalog", false),
                sourceWide = prefs.getBoolean("selected_source_wide", false),
            )
            adoptManagedCountryIfNeeded()
            _routingProfiles.value = RoutingProfilesSettings.load(context)
            loadRoutingSettings(context)
            val app = context.applicationContext
            accountContext = app
            JustinAccount.start(app)
            initialized = true
            refreshRuntimeSettings(app)
            if (VpnRuntimeSettings.needsWifiSelection(app))
                _uiState.update { it.copy(settingsError = "WIFI_RESELECT") }
            viewModelScope.launch {
                importedSubscriptions.collect { state ->
                    val target = _selectedTarget.value
                    state.items.firstOrNull { it.id == target.sourceId }?.let {
                        restoreChoice(target, it.profiles)
                    }
                }
            }
            viewModelScope.launch {
                SimpleVpnService.startFailure.collect { failure ->
                    if (failure != null && !failure.retryable) refreshRuntimeSettings(app)
                }
            }
            if (VpnRuntimeSettings.load(app).autoWifi && android.net.VpnService.prepare(app) == null) {
                SimpleVpnService.updateAutomation(app)
            }
            // The service can also receive a denial while restoring a saved request.
            viewModelScope.launch {
                ManagedFeedAuthority.changes.collect {
                    val oldBinding = profilesBinding ?: return@collect
                    if (!ManagedFeedAuthority.permits(oldBinding, profilesProof)) {
                        invalidateManagedStartup()
                        profilesBinding = null
                        profilesProof = null
                        _profiles.value = emptyList()
                        addressCatalog = null
                        if (_selectedTarget.value.sourceId == JUSTIN_SOURCE_ID) _selectedProfile.value = null
                    }
                }
            }
            viewModelScope.launch {
                var lastExpiry = 0L
                JustinAccount.access.collect { access ->
                    val owner = access.profileOwner()
                    if (owner != managedOwner || profilesBinding != null && profilesBinding != JustinAccount.binding()) {
                        if (owner == null && _selectedTarget.value.sourceId == JUSTIN_SOURCE_ID) {
                            selectTarget(app, ConnectionTarget())
                        }
                        managedOwner = owner
                        profilesBinding = null
                        profilesProof = null
                        _managedDownloadFailure.value = null
                        invalidateManagedStartup()
                        _profiles.value = emptyList()
                        if (_selectedTarget.value.sourceId == JUSTIN_SOURCE_ID) _selectedProfile.value = null
                        addressCatalog = null
                        lastSubscriptionRefreshMs = 0L
                    }
                    if (owner != null && (_profiles.value.isEmpty() || lastExpiry != access.expiry)) {
                        refreshSubscription()
                    }
                    lastExpiry = access.expiry
                }
            }
        }
        imported.initialize(context.applicationContext)
    }

    private fun restoreChoice(target: ConnectionTarget, available: List<VlessRealityProfile>) {
        val key = target.profileKey ?: return
        val match = SubscriptionRefreshPolicy.resolve(available, key)
        if (match == null) {
            _uiState.update { it.copy(settingsError = "SELECT_PROFILE_FIRST") }
            return
        }
        val updated = SubscriptionRefreshPolicy.choiceKey(match)
        if (updated != key) accountContext?.let { selectTarget(it, target.copy(profileKey = updated)) }
    }

    private fun adoptManagedCountryIfNeeded() {
        val current = _selectedTarget.value
        if (current.sourceId != JUSTIN_SOURCE_ID || _profiles.value.isEmpty()) return
        if (current.profileKey != null || current.addressCatalog || current.sourceWide) return
        val relocated = current.afterLocationUpdate(_verifiedLocations.value, _verifiedLocations.value.isNotEmpty())
        if (relocated != current) {
            accountContext?.let { selectTarget(it, relocated) }
            return
        }
        // Do not turn the first feed row into an implicit country preference.
        // Home normalizes an unpinned default into an explicit source-wide Smart request.
    }

    internal fun selectTarget(context: Context, target: ConnectionTarget) {
        if (target != _selectedTarget.value &&
            (startupJob?.isActive == true || _startupConnection.value != null)) cancelStartup()
        _selectedTarget.value = target
        _uiState.update { if (it.settingsError == "SELECT_PROFILE_FIRST") it.copy(settingsError = null) else it }
        context.getSharedPreferences("justinvpn_settings", Context.MODE_PRIVATE).edit()
            .putString("selected_source", target.sourceId)
            .putString("selected_country", target.country)
            .putString("selected_profile_key", target.profileKey)
            .putBoolean("selected_address_catalog", target.addressCatalog)
            .putBoolean("selected_source_wide", target.sourceWide)
            .apply()
    }

    internal fun selectProfile(context: Context, profile: VlessRealityProfile) {
        _selectedProfile.value = profile
        selectTarget(context, ConnectionTarget(
            country = SubscriptionDisplayText.managedCountry(profile),
            profileKey = SubscriptionRefreshPolicy.choiceKey(profile)
        ))
    }

    internal fun toggleConnection(context: Context) {
        when (homeAction(SimpleVpnService.serviceStatus.value, SimpleVpnService.waiting.value, false)) {
            HomeAction.STOP -> SimpleVpnService.stopVpn(context)
            HomeAction.NONE -> Unit
            HomeAction.START_SMART -> startConnection(context, _selectedTarget.value.homeSmart(), forceSmart = true,
                guided = VpnRuntimeSettings.guided(context))
        }
    }

    internal fun hasCandidates(target: ConnectionTarget, guided: Boolean = false) =
        candidates(target, guided = guided).isNotEmpty()

    private fun candidates(
        target: ConnectionTarget,
        includeCdn: Boolean = target.profileKey != null, guided: Boolean = false
    ): List<VlessRealityProfile> {
        val available = if (target.sourceId == JUSTIN_SOURCE_ID) {
            if (!canUseManaged()) return emptyList()
            if (guided) _profiles.value else _profiles.value.filter(target::matchesCandidate)
        } else {
            importedSubscriptions.value.items.firstOrNull { it.id == target.sourceId }?.profiles.orEmpty()
                .filter { target.country == null || target.profileKey != null || it.shownCountry() == target.country }
        }
        if (guided) {
            if (target.addressCatalog) return emptyList()
            if (target.profileKey != null) return listOfNotNull(SubscriptionRefreshPolicy.resolve(available, target.profileKey))
            val route = guidedCountry(target.country) ?: return emptyList()
            return guidedProfiles(available, route)
        }
        val profiles = if (includeCdn) available else available.filterNot(SmartConnectProfileOrder::manualOnly)
        if (target.addressCatalog) {
            if (target.sourceId != JUSTIN_SOURCE_ID || !canUseManaged()) return emptyList()
            val base = SubscriptionRefreshPolicy.resolve(profiles, target.profileKey)
                ?: return emptyList()
            val device = JustinAccount.access.value.deviceId ?: return emptyList()
            return listOfNotNull(addressCatalog?.forProfile(device, base, System.currentTimeMillis() / 1000))
        }
        val key = target.profileKey ?: return profiles
        return listOfNotNull(SubscriptionRefreshPolicy.resolve(available, key)).filter { it in profiles }
    }

    internal fun startConnection(context: Context, target: ConnectionTarget, forceSmart: Boolean = false, guided: Boolean = false) {
        if (SimpleVpnService.serviceStatus.value != ConnectionStatus.DISCONNECTED) return
        if (target.addressCatalog && forceSmart) return
        val smart = if (guided) target.profileKey == null else forceSmart || (target.profileKey == null &&
            (target.country != null || target.sourceId != JUSTIN_SOURCE_ID))
        var profiles = candidates(target, includeCdn = !smart && target.profileKey != null, guided = guided)
        if (profiles.isEmpty()) {
            SimpleVpnService.automationFailure(context, "SELECT_PROFILE_FIRST", false)
            return
        }
        val importedName = importedSubscriptions.value.items.find { it.id == target.sourceId }?.name
            ?.ifBlank { context.getString(com.example.R.string.jv_sub_untitled) }
        val countryName = target.country?.let {
            val settings = context.getSharedPreferences("justinvpn_settings", Context.MODE_PRIVATE)
            val locale = java.util.Locale.forLanguageTag(settings.getString("ui_language", "ru") ?: "ru")
            SubscriptionDisplayText.locationName(it, locale, profiles.map { profile -> profile.label })
        }
        if (!smart && target.profileKey == null) {
            profiles = listOf(_selectedProfile.value?.takeIf(profiles::contains) ?: profiles.first())
        }
        val checks = if (smart && network(context) == latencyNetwork) {
            recentChecksFor(target.copy(profileKey = null))
        } else emptyMap()
        val recentDelays = checks.mapNotNull { (key, delay) -> delay?.let { key to it } }.toMap()
        val unresponsive = checks.filterValues { it == null }.keys
        cancelLatencyScan()
        if (guided != VpnRuntimeSettings.guided(context)) return
        val rules = VpnRuntimeSettings.rules(context, target.sourceId, guided)
        val accepted = SimpleVpnService.startConnection(
            context, VpnConnectionRequest(
                target, countryName ?: importedName, profiles, smart, rules, recentDelays, unresponsive,
                managedDevice = JustinAccount.access.value.deviceId.takeIf { target.sourceId == JUSTIN_SOURCE_ID },
                options = VpnRuntimeSettings.load(context).options,
                preferLowestDelay = target == measuredStartupTarget && recentDelays.isNotEmpty(),
                guided = guided, revision = VpnRuntimeSettings.revision(context),
                binding = profilesBinding.takeIf { target.sourceId == JUSTIN_SOURCE_ID },
                managedProof = profilesProof.takeIf { target.sourceId == JUSTIN_SOURCE_ID }
            )
        )
        measuredStartupTarget = null
        if (!accepted) {
            cancelStartup()
            SimpleVpnService.reportStartFailure(target, smart, guided)
        }
    }

    internal suspend fun updateAddressCatalog(context: Context, profile: VlessRealityProfile): ConnectionTarget =
        addressCatalogMutex.withLock {
            val device = JustinAccount.access.value.deviceId?.takeIf { canUseManaged(it) }
                ?: throw JustinAccountError(403)
            val ownerSession = JustinAccount.binding() ?: throw JustinAccountError(401)
            val proof = profilesProof ?: throw JustinAccountError(403)
            check(profile in _profiles.value && AddressCatalog.supports(profile))
            val token = JustinAccount.credential(device) ?: throw JustinAccountError(401)
            val target = ConnectionTarget(
                country = SubscriptionDisplayText.managedCountry(profile),
                profileKey = SubscriptionRefreshPolicy.choiceKey(profile),
                addressCatalog = true,
            )
            val entry = withContext(Dispatchers.IO) {
                val node = SmartConnectProfileKey.of(profile)
                val keys = AddressCatalogDevice.keys(context.applicationContext)
                val store = AddressCatalogStore(context.applicationContext, device, node)
                val previous = store.read()
                val payload = try {
                    JustinAccountApi.request("address-catalog/$node", token, limit = AddressCatalog.MAX_FILE_BYTES.toLong())
                } catch (e: JustinAccountError) {
                    if (e.suspended) JustinAccount.noteSuspension(device, ownerSession, e)
                    throw e
                }
                val signer = AddressCatalog.readSigner(BuildConfig.JUSTIN_CATALOG_SIGNER.replace("\\n", "\n"))
                val now = System.currentTimeMillis() / 1000
                val next = AddressCatalog.open(
                    payload, keys.pair.private, keys.pair.public as java.security.interfaces.ECPublicKey,
                    signer, device, node, previous, now, keys.agreementProvider, allowEqualRevision = true,
                )
                if (next != previous) store.write(next, ownerSession, proof)
                next
            }
            if (!canUseManaged(device) || JustinAccount.binding() != ownerSession ||
                !ManagedFeedAuthority.permits(ownerSession, proof)) throw JustinAccountError(403)
            addressCatalog = entry
            target
        }

    internal fun clearImportError() = imported.clearError()

    internal fun importSubscription(context: Context, input: String, name: String, done: () -> Unit) =
        imported.add(context.applicationContext, input, name, done)

    internal fun refreshImportedSubscription(context: Context, id: String) =
        imported.refresh(context.applicationContext, id)

    internal fun editImportedSubscription(context: Context, id: String, name: String, input: String, done: () -> Unit) =
        imported.edit(context.applicationContext, id, name, input, done)

    internal fun setImportedSubscriptionPinned(context: Context, id: String, pinned: Boolean) =
        imported.setPinned(context.applicationContext, id, pinned)

    internal fun removeImportedSubscription(context: Context, id: String, done: () -> Unit) =
        imported.remove(context.applicationContext, id) {
            cancelStartup()
            // The import has already been removed atomically. Invalidate in-flight reads too.
            SimpleVpnService.policyChanged(context, id)
            viewModelScope.launch {
                try {
                    val wifiRemoved = withContext(Dispatchers.IO) {
                        if (VpnResumeStore(context).clearSource(id)) VpnRuntimeSettings.setResumeRequested(context, false)
                        VpnResumeStore(context, wifi = true).clearSource(id)
                    }
                    if (wifiRemoved) {
                        VpnRuntimeSettings.disableWifi(context)
                        refreshRuntimeSettings(context)
                        _uiState.update { it.copy(settingsError = "WIFI_RESELECT") }
                    }
                    SimpleVpnService.policyChanged(context, id)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { _uiState.update { it.copy(settingsError = "STORAGE_ERROR") } }
            }
            // Keep an unavailable selection inert until the user chooses another source.
            updateRoutingProfiles(context) { it.copy(assignments = it.assignments - id) }
            _latency.update { scans -> scans.filterKeys { it.sourceId != id } }
            lastScans.keys.removeAll { it.sourceId == id }
            done()
        }

    private fun managedProbeAuthorization(target: ConnectionTarget): () -> Boolean {
        if (target.sourceId != JUSTIN_SOURCE_ID) return { true }
        val binding = profilesBinding
        val proof = profilesProof
        return { binding != null && binding == JustinAccount.binding() &&
            JustinAccount.access.value.permits() && ManagedFeedAuthority.permits(binding, proof) }
    }
    private suspend fun <T> scanAuthorized(target: ConnectionTarget, valid: () -> Boolean, work: suspend () -> T): T? =
        if (target.sourceId == JUSTIN_SOURCE_ID) probeWhileAuthorized(valid,
            JustinAccount.access.combine(ManagedFeedAuthority.changes) { _, _ -> Unit }, work)
        else work()

    internal fun scanLatency(context: Context, targets: List<ConnectionTarget>, force: Boolean = false) {
        if (!force && latencyJob?.isActive == true) return
        cancelLatencyScan()
        val currentNetwork = network(context)
        updateLatencyNetwork(currentNetwork)
        val expired = lastScans.filterValues { SystemClock.elapsedRealtime() - it >= LATENCY_TTL_MS }.keys
        lastScans.keys.removeAll(expired)
        _latency.update { it - expired }
        val eligible = targets.distinct().filter { target ->
            force || SystemClock.elapsedRealtime() - (lastScans[target] ?: -600_000L) >= LATENCY_TTL_MS
        }.associateWith { target ->
            candidates(target, includeCdn = force).distinctBy(SmartConnectProfileKey::of)
        }.filterValues { it.isNotEmpty() }
        if (eligible.isEmpty()) return
        val grants = eligible.keys.associateWith(::managedProbeAuthorization)
        val scan = ++scanSequence
        latencyJob = viewModelScope.launch {
            _latency.update { existing ->
                existing + eligible.mapValues { (_, profiles) ->
                    LatencyScanState(running = true, total = profiles.size.takeIf { force })
                }
            }
            try {
                LatencyProbeClient(context.applicationContext).use { probe ->
                    for ((target, profiles) in eligible) {
                        if (network(context) != currentNetwork) break
                        val maxDelay = when {
                            force -> ConnectionLatency.MANUAL_NODE_TIMEOUT_MS
                            target.country != null -> ConnectionLatency.COUNTRY_MAX_LATENCY_MS
                            else -> ConnectionLatency.IMPORT_MAX_LATENCY_MS
                        }
                        val authorized = grants.getValue(target)
                        var index = 0
                        scanAuthorized(target, authorized) {
                            ConnectionLatency.scan(
                            profiles, SystemClock::elapsedRealtime,
                            measure = { profile, timeout ->
                                index++
                                probe.measure(profile, timeout, scan, index, target.sourceId != JUSTIN_SOURCE_ID, authorized)
                            },
                            publish = { sample ->
                                if (network(context) == currentNetwork && authorized()) {
                                    val ms = sample.milliseconds
                                    lastScans[target] = SystemClock.elapsedRealtime()
                                    _latency.update { scans ->
                                        val state = scans[target] ?: return@update scans
                                        val result = if (ms == null) {
                                            state.copy(noResponse = state.noResponse + sample.profileKey)
                                        } else {
                                            state.copy(results = state.results + (sample.profileKey to ms))
                                        }
                                        scans + (target to result)
                                    }
                                }
                            },
                            maxLatencyMs = maxDelay,
                            budgetMs = if (force) Long.MAX_VALUE else ConnectionLatency.SCAN_BUDGET_MS,
                            profileLimit = if (force) profiles.size else ConnectionLatency.SCAN_PROFILE_LIMIT,
                            reportNoResponse = force,
                            shouldContinue = { network(context) == currentNetwork && authorized() }
                            )
                        }
                        if (!authorized()) {
                            lastScans.remove(target)
                            _latency.update { it - target }
                            continue
                        }
                        lastScans[target] = SystemClock.elapsedRealtime()
                        _latency.update { scans ->
                            val state = scans[target] ?: return@update scans
                            scans + (target to state.copy(running = false))
                        }
                    }
                }
            } finally {
                if (kotlinx.coroutines.currentCoroutineContext().isActive) clearRunningScans()
            }
        }
    }

    private fun recentChecksFor(target: ConnectionTarget): Map<String, Long?> {
        val now = SystemClock.elapsedRealtime()
        return buildMap {
            lastScans.asSequence()
                .filter { (key, timestamp) ->
                    key.copy(profileKey = null) == target && now - timestamp < LATENCY_TTL_MS
                }
                .sortedBy { it.value }
                .forEach { (key, _) ->
                    val scanned = _latency.value[key] ?: return@forEach
                    scanned.noResponse.forEach { put(it, null) }
                    putAll(scanned.results)
                }
        }
    }

    internal fun cancelLatencyScan() {
        latencyJob?.cancel()
        latencyJob = null
        clearRunningScans()
    }

    private fun clearRunningScans() {
        _latency.update { scans -> scans.mapValues { (_, state) -> state.copy(running = false) } }
    }

    internal fun updateLatencyNetwork(context: Context) = updateLatencyNetwork(network(context))

    private fun updateLatencyNetwork(network: android.net.Network?) {
        if (network == latencyNetwork) return
        cancelLatencyScan()
        lastScans.clear()
        _latency.value = emptyMap()
        latencyNetwork = network
    }

    private fun network(context: Context): android.net.Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val active = cm.activeNetwork
        if (active != null && cm.getNetworkCapabilities(active)?.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true) return active
        return SimpleVpnService.physicalNetwork()
    }

    private companion object {
        const val LATENCY_TTL_MS = 120_000L
    }

    fun selectServer(server: VpnServer, context: Context?) {
        _uiState.update { it.copy(selectedServer = server) }
    }

    fun toggleFavorite(serverId: String) {
        repository.toggleFavorite(serverId)
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setCategory(category: ServerCategory) {
        _uiState.update { it.copy(activeCategory = category) }
    }

    fun setDnsOption(dnsOption: DnsOption) {
        changeRuntime { it.copy(options = it.options.copy(dnsServer = dnsOption.primaryIp)) }
    }

    fun setMtu(mtu: Int) {
        if (mtu in VpnRuntimeOptions.MTU_RANGE) changeRuntime { it.copy(options = it.options.copy(mtu = mtu)) }
    }

    fun toggleScanOnLaunch() = changeRuntime { it.copy(scanOnLaunch = !it.scanOnLaunch) }
    fun toggleConnectOnLaunch() = changeRuntime { it.copy(connectOnLaunch = !it.connectOnLaunch) }
    fun toggleReconnect() {
        changeRuntime { it.copy(reconnect = !it.reconnect) }
        accountContext?.let { app ->
            if (!VpnRuntimeSettings.load(app).reconnect && SimpleVpnService.waiting.value &&
                SimpleVpnService.systemVpnState.value.alwaysOn != true)
                SimpleVpnService.stopVpn(app)
        }
    }

    internal fun refreshRuntimeSettings(context: Context) {
        val settings = VpnRuntimeSettings.load(context)
        _uiState.update { it.copy(autoConnectWifi = settings.autoWifi, scanOnLaunch = settings.scanOnLaunch,
            connectOnLaunch = settings.connectOnLaunch, reconnectEnabled = settings.reconnect, mtu = settings.options.mtu,
            dnsOption = DnsOption.entries.first { dns -> dns.primaryIp == settings.options.dnsServer }) }
        SimpleVpnService.refreshSystemState()
    }

    private fun changeRuntime(change: (VpnRuntimePreferences) -> VpnRuntimePreferences) {
        val context = accountContext ?: return
        VpnRuntimeSettings.save(context, change(VpnRuntimeSettings.load(context)))
        refreshRuntimeSettings(context)
    }

    internal fun changeMode(context: Context, beginner: Boolean) {
        cancelStartup()
        cancelLatencyScan()
        VpnRuntimeSettings.changeMode(context, beginner)
        SimpleVpnService.policyChanged(context)
        refreshRuntimeSettings(context)
        if (VpnRuntimeSettings.needsWifiSelection(context)) _uiState.update { it.copy(settingsError = "WIFI_RESELECT") }
    }

    internal fun setAutoWifi(context: Context, enabled: Boolean, target: ConnectionTarget, guided: Boolean) {
        viewModelScope.launch {
            try {
                if (enabled) {
                    if (android.net.VpnService.prepare(context) != null || !hasCandidates(target, guided)) {
                        _uiState.update { it.copy(settingsError = "SELECT_PROFILE_FIRST") }; return@launch
                    }
                    if (target.addressCatalog || candidates(target, guided = guided).all(SmartConnectProfileOrder::manualOnly)) {
                        _uiState.update { it.copy(settingsError = "MANUAL_ONLY_PROFILE") }; return@launch
                    }
                    val smart = target.profileKey == null && !target.addressCatalog
                    val selection = VpnResumeSelection(target, smart, guided,
                        JustinAccount.binding().takeIf { target.sourceId == JUSTIN_SOURCE_ID },
                        VpnRuntimeSettings.revision(context))
                    if (!VpnRuntimeSettings.current(context, selection)) return@launch
                    withContext(Dispatchers.IO) { VpnResumeStore(context, wifi = true).save(selection) }
                    if (!VpnRuntimeSettings.current(context, selection) || !hasCandidates(target, guided)) return@launch
                    VpnRuntimeSettings.markWifiSelected(context)
                    VpnRuntimeSettings.setPausedWifi(context, emptySet())
                }
                changeRuntime { it.copy(autoWifi = enabled) }
                if (!SimpleVpnService.updateAutomation(context, rearmWifi = enabled)) {
                    changeRuntime { it.copy(autoWifi = false) }
                    _uiState.update { it.copy(settingsError = "BACKGROUND_START_DENIED") }
                } else _uiState.update { it.copy(settingsError = null) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _uiState.update { it.copy(settingsError = "STORAGE_ERROR") } }
        }
    }

    private fun invalidateManagedStartup() {
        _managedStartupReady.value = false
        _verifiedLocations.value = emptyList()
        if (startupManaged && (startupJob?.isActive == true || _startupConnection.value != null)) cancelStartup()
    }

    internal fun cancelStartup() {
        startupHandled = true
        startupTicket.cancel()
        startupJob?.cancel()
        startupJob = null
        _startupConnection.value = null
        measuredStartupTarget = null
        _uiState.update { it.copy(startupScanRunning = false) }
    }

    internal fun consumeStartupConnection(target: ConnectionTarget): Boolean {
        if (_startupConnection.value != target) return false
        _startupConnection.value = null
        return target.sourceId != JUSTIN_SOURCE_ID || (_managedStartupReady.value && canUseManaged())
    }

    internal fun onProfilesReady(context: Context, target: ConnectionTarget, guided: Boolean) {
        if (target.sourceId == JUSTIN_SOURCE_ID && !_managedStartupReady.value) return
        if (SimpleVpnService.waiting.value || startupHandled || !initialized || !ConnectionPolicy.ready(target, importedSubscriptions.value.ready) ||
            guided != VpnRuntimeSettings.guided(context)) return
        if (target.addressCatalog) return
        val available = candidates(target, guided = guided).filterNot(SmartConnectProfileOrder::manualOnly)
            .distinctBy(SmartConnectProfileKey::of)
        if (available.isEmpty()) return
        startupHandled = true
        val settings = VpnRuntimeSettings.load(context)
        if ((!settings.scanOnLaunch && !settings.connectOnLaunch) || SimpleVpnService.serviceStatus.value != ConnectionStatus.DISCONNECTED) return
        startupManaged = target.sourceId == JUSTIN_SOURCE_ID
        val startupOwner = JustinAccount.binding().takeIf { startupManaged }
        val startupGrant = managedProbeAuthorization(target)
        val ticket = startupTicket.issue()
        val revision = VpnRuntimeSettings.revision(context)
        fun stillCurrent() = startupTicket.accepts(ticket,
            (target.sourceId != JUSTIN_SOURCE_ID || (_managedStartupReady.value && canUseManaged() &&
                startupOwner != null && startupOwner == JustinAccount.binding() && startupGrant())) &&
                ConnectionPolicy.current(guided, VpnRuntimeSettings.guided(context), revision, VpnRuntimeSettings.revision(context)),
            SimpleVpnService.serviceStatus.value == ConnectionStatus.DISCONNECTED)
        startupJob = viewModelScope.launch {
            try {
                if (settings.scanOnLaunch) {
                    _uiState.update { it.copy(startupScanRunning = true) }
                    val currentNetwork = network(context)
                    updateLatencyNetwork(currentNetwork)
                    val measurements = mutableMapOf<String, Long>()
                    val scan = ++scanSequence
                    LatencyProbeClient(context.applicationContext).use { probe ->
                        var index = 0
                        scanAuthorized(target, startupGrant) {
                            ConnectionLatency.scan(available, SystemClock::elapsedRealtime,
                            measure = { profile, timeout -> probe.measure(profile, timeout, scan, ++index, target.sourceId != JUSTIN_SOURCE_ID, ::stillCurrent) },
                            publish = { sample -> if (stillCurrent()) sample.milliseconds?.let { measurements[sample.profileKey] = it } },
                            maxLatencyMs = 3_000, budgetMs = 12_000, profileLimit = 8,
                            shouldContinue = { network(context) == currentNetwork && stillCurrent() })
                        }
                    }
                    if (!stillCurrent() || network(context) != currentNetwork) return@launch
                    val key = target.copy(profileKey = null)
                    _latency.update { it + (key to LatencyScanState(results = measurements.toMap())) }
                    lastScans[key] = SystemClock.elapsedRealtime()
                    if (measurements.isNotEmpty() && settings.connectOnLaunch) measuredStartupTarget = target
                }
                if (stillCurrent() && VpnRuntimeSettings.load(context).connectOnLaunch && hasCandidates(target, guided)) {
                    _startupConnection.value = target
                }
            } finally {
                if (startupTicket.accepts(ticket, true, true)) _uiState.update { it.copy(startupScanRunning = false) }
            }
        }
    }

    private fun loadRoutingSettings(context: Context) {
        val shared = RoutingProfilesSettings.shared(context)
        val rules = _routingProfiles.value.profiles.firstOrNull { it.id == _routingEditor.value }?.rules ?: shared
        _uiState.update {
            it.copy(
                ruRoutingEnabled = rules.smartRu,
                splitTunnelingEnabled = rules.splitApps,
                bypassPackages = rules.bypassPackages,
                directDomains = shared.directDomains
            )
        }
    }

    internal fun updateRoutingProfiles(context: Context, change: (RoutingProfiles) -> RoutingProfiles) {
        val next = change(_routingProfiles.value)
        RoutingProfilesSettings.save(context, next)
        _routingProfiles.value = next
        if (!next.separate || next.profiles.none { it.id == _routingEditor.value }) _routingEditor.value = null
        loadRoutingSettings(context)
    }

    internal fun editRoutingProfile(context: Context, id: String?) {
        _routingEditor.value = id
        loadRoutingSettings(context)
    }

    internal fun createRoutingProfile(context: Context, name: String): String? {
        val previous = _routingProfiles.value
        val updated = previous.create(name, RoutingProfilesSettings.shared(context))
        if (updated == previous) return null
        val id = updated.profiles.last().id
        updateRoutingProfiles(context) { updated }
        editRoutingProfile(context, id)
        return id
    }

    fun toggleRuRouting(context: Context) {
        val id = _routingEditor.value
        if (id == null) {
            RuRoutingSettings.setEnabled(context, !_uiState.value.ruRoutingEnabled)
            loadRoutingSettings(context)
        } else updateRoutingProfiles(context) { it.updateRules(id) { rule -> rule.copy(smartRu = !rule.smartRu) } }
    }

    fun setDirectDomains(context: Context, domains: Set<String>) {
        val normalized = CustomDomainRules.normalizeAll(domains)
        // This screen edits global additions. Profile-only additions live in its editor.
        CustomDomainRoutingSettings.setDomains(context, normalized)
        loadRoutingSettings(context)
    }

    fun toggleSplitTunneling(context: Context) {
        val id = _routingEditor.value
        if (id == null) {
            SplitTunnelingSettings.setEnabled(context, !_uiState.value.splitTunnelingEnabled)
            loadRoutingSettings(context)
        } else updateRoutingProfiles(context) { it.updateRules(id) { rule -> rule.copy(splitApps = !rule.splitApps) } }
    }

    fun setBypassPackages(context: Context, packages: Set<String>) {
        val safePackages = packages.filter { it.isNotBlank() && it != context.packageName }.toSet()
        val id = _routingEditor.value
        if (id == null) {
            SplitTunnelingSettings.setPackages(context, safePackages)
            loadRoutingSettings(context)
        } else updateRoutingProfiles(context) { it.updateRules(id) { rule -> rule.copy(bypassPackages = safePackages) } }
    }

    fun cancelDiagnostics() {
        speedTestJob?.cancel()
        diagnosticJob?.cancel()
        _uiState.update { it.copy(isDiagnosticRunning = false,
            speedTestState = it.speedTestState.copy(isRunning = false, stage = "CANCELLED")) }
    }

    fun runSpeedTest() {
        if (_uiState.value.speedTestState.isRunning || _uiState.value.isDiagnosticRunning) return
        val session = SimpleVpnService.diagnosticsSession.value
        if (session == null) {
            _uiState.update { it.copy(speedTestState = SpeedTestState(errorCode = "CONNECT_VPN_FIRST")) }; return
        }
        speedTestJob = viewModelScope.launch {
            _uiState.update { it.copy(speedTestState = SpeedTestState(isRunning = true, stage = "PING", progress = 0.1f)) }
            try {
                val sample = session.speed { stage ->
                    _uiState.update { it.copy(speedTestState = it.speedTestState.copy(stage = stage,
                        progress = when (stage) { "DOWNLOAD" -> 0.3f; "UPLOAD" -> 0.7f; else -> 0.1f })) }
                }
                _uiState.update { it.copy(speedTestState = SpeedTestState(stage = "COMPLETE", pingMs = sample.pingMs.toInt(),
                    downloadSpeedMbps = sample.downloadMbps, uploadSpeedMbps = sample.uploadMbps, progress = 1f,
                    bytesTransferred = sample.bytes)) }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(speedTestState = it.speedTestState.copy(isRunning = false, stage = "CANCELLED")) }
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(speedTestState = it.speedTestState.copy(isRunning = false, stage = "FAILED",
                    errorCode = (e as? DiagnosticsFailure)?.code ?: SafeDiagnostics.failureReason(e))) }
            }
        }
    }

    fun runDiagnostics() {
        if (_uiState.value.isDiagnosticRunning || _uiState.value.speedTestState.isRunning) return
        val context = accountContext ?: return
        val target = _selectedTarget.value
        diagnosticJob = viewModelScope.launch {
            _uiState.update { it.copy(isDiagnosticRunning = true, endpoints = emptyList(), leakResults = emptyList(), diagnosticError = null) }
            val currentNetwork = network(context)
            val session = SimpleVpnService.diagnosticsSession.value
            val results = mutableListOf<LeakTestResult>()
            try {
                if (session == null) results += LeakTestResult("VPN", "—", "CONNECT_VPN_FIRST", false)
                else {
                    try {
                        val delay = session.latency()
                        results += LeakTestResult("HTTPS", "${delay} ms", "HTTPS_OK", true, true)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { results += LeakTestResult("HTTPS", "—", "HTTPS_FAILED", false, true) }
                    try {
                        val answers = session.dns()
                        results += LeakTestResult("DNS · ${session.options.dnsServer}", answers.joinToString(", "), "DNS_OK", true, true)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { results += LeakTestResult("DNS · ${session.options.dnsServer}", "—", "DNS_FAILED", false, true) }
                }
                if (session != null && session !== SimpleVpnService.diagnosticsSession.value) throw DiagnosticsFailure("VPN_CHANGED")
                _uiState.update { it.copy(leakResults = results.toList()) }
                val nodes = candidates(target, includeCdn = true).distinctBy(SmartConnectProfileKey::of).take(16)
                val measured = mutableListOf<EndpointPing>()
                val authorized = managedProbeAuthorization(target)
                if (nodes.isNotEmpty()) scanAuthorized(target, authorized) {
                    LatencyProbeClient(context).use { probe ->
                    val scan = ++scanSequence
                    for ((index, profile) in nodes.withIndex()) {
                        if (network(context) != currentNetwork) throw DiagnosticsFailure("NETWORK_CHANGED")
                        if (!authorized()) break
                        val delay = probe.measure(profile, 6_000, scan, index + 1, target.sourceId != JUSTIN_SOURCE_ID, authorized)
                        if (!authorized()) break
                        if (network(context) != currentNetwork) throw DiagnosticsFailure("NETWORK_CHANGED")
                        measured += EndpointPing(SubscriptionDisplayText.profileName(profile.label).ifBlank { profile.transport.uppercase() },
                            "${profile.address}:${profile.port}", delay?.toInt() ?: 0, if (delay == null) "NO_RESPONSE_6S" else "VERIFIED_HTTPS")
                        _uiState.update { it.copy(endpoints = measured.toList()) }
                    }
                    }
                }
                if (!authorized()) _uiState.update { it.copy(endpoints = emptyList()) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _uiState.update { it.copy(diagnosticError = (e as? DiagnosticsFailure)?.code ?: SafeDiagnostics.failureReason(e)) }
            } finally { _uiState.update { it.copy(isDiagnosticRunning = false) } }
        }
    }

    fun formatDuration(totalSeconds: Long): String {
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return String.format("%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun formatDataVolume(megabytes: Float): String {
        return if (megabytes >= 1024f) {
            String.format("%.2f GB", megabytes / 1024f)
        } else {
            String.format("%.1f MB", megabytes)
        }
    }
}
