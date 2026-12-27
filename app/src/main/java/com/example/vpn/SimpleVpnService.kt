package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.MainActivity
import com.example.data.model.ConnectionStatus
import go.Seq
import libv2ray.CoreController
import libv2ray.Libv2ray
import libv2ray.ProcessFinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import com.example.BuildConfig



internal data class SystemVpnState(val alwaysOn: Boolean? = null, val lockdown: Boolean? = null)

class SimpleVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.example.vpn.CONNECT"
        const val ACTION_DISCONNECT = "com.example.vpn.DISCONNECT"
        const val ACTION_SMART_CONNECT = "com.example.vpn.SMART_CONNECT"
        private const val ACTION_AUTOMATION = "com.example.vpn.AUTOMATION"
        private const val EXTRA_CONNECTION_ID = "extra_connection_id"
        private const val EXTRA_WIFI_REARM = "extra_wifi_rearm"
        // This service runs in the app process. Keep large subscription lists and credentials
        // out of Android service intents and pass only a single-use request ID.
        private val pendingConnections = android.util.LruCache<String, VpnConnectionRequest>(4)

        private const val TAG = "SimpleVpnService"
        private const val NOTIFICATION_CHANNEL_ID = "vpn_status_channel"
        private const val NOTIFICATION_ID = 1001
        private const val SMART_PREFS = "smart_connect_profile_history"
        private const val PREF_LAST_VERIFIED_PROFILE = "last_verified_profile_sha256"
        private const val PREF_ADAPTIVE_HISTORY = "adaptive_history_v1"
        private const val PREF_IMPORTED_HISTORY = "adaptive_imported_history_v2"
        private const val IMPORTED_ATTEMPT_LIMIT = 6
        private const val IMPORTED_ATTEMPT_TIMEOUT_MS = 10_000L
        private const val IMPORTED_HTTP_TIMEOUT_MS = 7_000L
        private val failedProfileHistory = SmartConnectFailureHistory()
        // A destroyed Service may still be releasing its native Xray/TUN resources.
        // Wait for that cleanup before reusing them in the same process.
        @Volatile private var processCleanupJob: Deferred<Unit>? = null
        private val nativeGate = NativeLifecycleGate()
        // Serialize old and new Service instances as well as native cleanup completion.
        private val processLifecycleLock = Any()
        // If native shutdown throws or still reports running, retain the controller
        // and FD until process exit. Never close beneath potentially live native code.
        @Volatile private var retainedNativeResources: Pair<CoreController?, ParcelFileDescriptor?>? = null

        private val _serviceStatus = MutableStateFlow(ConnectionStatus.DISCONNECTED)
        val serviceStatus: StateFlow<ConnectionStatus> = _serviceStatus

        private val _currentServerName = MutableStateFlow("JustinVPN")
        val currentServerName: StateFlow<String> = _currentServerName

        private val _connectedProfile = MutableStateFlow<VlessRealityProfile?>(null)
        val connectedProfile: StateFlow<VlessRealityProfile?> = _connectedProfile

        private val _systemVpnState = MutableStateFlow(SystemVpnState())
        internal val systemVpnState: StateFlow<SystemVpnState> = _systemVpnState
        private val _diagnosticsSession = MutableStateFlow<TunnelDiagnosticsSession?>(null)
        internal val diagnosticsSession: StateFlow<TunnelDiagnosticsSession?> = _diagnosticsSession
        @Volatile private var runningService: SimpleVpnService? = null
        internal fun refreshSystemState() { runningService?.publishSystemState() }

        internal fun automationFailure(context: Context, reason: String, disableWifi: Boolean = true) {
            if (disableWifi) VpnRuntimeSettings.disableWifi(context)
            _startFailure.value = StartFailure(ConnectionTarget(), false, VpnRuntimeSettings.guided(context), reason, false)
        }

        internal fun policyChanged(context: Context, deleted: String? = null) {
            if (deleted != null) {
                for ((key, request) in pendingConnections.snapshot())
                    if (request.target.sourceId == deleted) pendingConnections.remove(key)
            }
            val service = runningService ?: return
            synchronized(service.lifecycleLock) {
                val old = service.activeRequest
                if (old != null && (deleted == old.target.sourceId ||
                        (deleted == null && !service.isCurrentMode(old)))) {
                    service.disconnectVpn(manual = false)
                } else if (_serviceStatus.value == ConnectionStatus.DISCONNECTED) {
                    service.lifecycleGeneration++
                    if (!VpnRuntimeSettings.resumeRequested(context)) {
                        service.wantConnection = false
                        service.recovery.stop()
                        _waiting.value = false
                    }
                    service.finishIfIdle()
                }
            }
        }

        internal fun updateAutomation(context: Context, rearmWifi: Boolean = false): Boolean {
            val ok = try {
            val intent = Intent(context, SimpleVpnService::class.java).setAction(ACTION_AUTOMATION)
            if (rearmWifi) intent.putExtra(EXTRA_WIFI_REARM, "explicit")
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                context.startForegroundService(intent) else context.startService(intent)
            started != null
            } catch (_: RuntimeException) { false }
            if (!ok) automationFailure(context, "BACKGROUND_START_DENIED")
            return ok
        }

        private val _waiting = MutableStateFlow(false)
        internal val waiting = _waiting.asStateFlow()
        private val _startFailure = MutableStateFlow<StartFailure?>(null)
        internal val startFailure = _startFailure.asStateFlow()
        internal fun reportStartFailure(target: ConnectionTarget, smart: Boolean, guided: Boolean) {
            _startFailure.value = StartFailure(target, smart, guided)
        }
        internal fun dismissStartFailure() { _startFailure.value = null }
        internal fun physicalNetwork(): Network? = runningService?.physicalNetworks?.entries
            ?.filter { it.value.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
            ?.maxByOrNull { it.value.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }?.key

        private val _connectedTarget = MutableStateFlow<ConnectionTarget?>(null)
        internal val connectedTarget: StateFlow<ConnectionTarget?> = _connectedTarget

        @Synchronized
        internal fun startConnection(context: Context, request: VpnConnectionRequest): Boolean {
            if (!nativeGate.permitsStart()) {
                automationFailure(context, "NATIVE_STATE_UNKNOWN", false)
                return true // handled terminally; do not overwrite with generic start failure
            }
            if (!nativeGate.canStartController()) return true
            if (request.profiles.isEmpty()) return false
            // A second tap before onStartCommand must not enqueue another start.
            if (_serviceStatus.value != ConnectionStatus.DISCONNECTED || _waiting.value || pendingConnections.snapshot().isNotEmpty()) return true
            dismissStartFailure()
            val id = java.util.UUID.randomUUID().toString()
            pendingConnections.put(id, request)
            val intent = Intent(context, SimpleVpnService::class.java).apply {
                action = if (request.smart) ACTION_SMART_CONNECT else ACTION_CONNECT
                putExtra(EXTRA_CONNECTION_ID, id)
            }
            return try {
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    context.startForegroundService(intent) else context.startService(intent)
                if (started == null) pendingConnections.remove(id)
                started != null
            } catch (error: RuntimeException) {
                pendingConnections.remove(id)
                Log.w(TAG, "Could not start VPN service; reason=${SafeDiagnostics.failureReason(error)}")
                false
            }
        }

        @Synchronized
        fun stopVpn(context: Context) {
            pendingConnections.evictAll()
            val intent = Intent(context, SimpleVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            VpnRuntimeSettings.setResumeRequested(context, false)
            runningService?.let { it.disconnectVpn(); return }
            try { context.startService(intent) }
            catch (_: RuntimeException) { automationFailure(context, "BACKGROUND_START_DENIED", false) }
        }
    }

    private val adaptiveHistory = SmartConnectAdaptiveHistory()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Cleanup must outlive serviceScope cancellation while native startup/stop runs.
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleLock = processLifecycleLock

    private var vpnInterface: ParcelFileDescriptor? = null
    private var coreController: CoreController? = null
    private var coreCallbackHandler: CoreCallbackHandler? = null
    private var vpnJob: Job? = null
    @Volatile private var activeRequest: VpnConnectionRequest? = null
    private fun isCurrentMode(request: VpnConnectionRequest) = ConnectionPolicy.current(
        request.guided, VpnRuntimeSettings.guided(this), request.revision, VpnRuntimeSettings.revision(this))

    private fun authorized(request: VpnConnectionRequest): Boolean {
        if (!isCurrentMode(request)) return false
        if (request.target.sourceId != JUSTIN_SOURCE_ID) return true
        val access = JustinAccount.access.value
        return request.binding != null && request.binding == JustinAccount.binding() &&
            request.managedDevice == access.deviceId && access.permits() &&
            request.matchesFeedGrant(JustinAccount.binding(), ManagedFeedAuthority.proof(request.binding))
    }

    private fun reviewGrant(request: VpnConnectionRequest, state: JustinAccess) {
        synchronized(lifecycleLock) {
            if (activeRequest !== request || stopping || revoked) return
            val decision = ConnectionPolicy.recovery(state, SystemClock.elapsedRealtime(),
                state.deviceId == request.managedDevice && request.binding != null && request.binding == JustinAccount.binding() &&
                    request.matchesFeedGrant(JustinAccount.binding(), ManagedFeedAuthority.proof(request.binding)),
                wantConnection, recovery.canRecover(VpnRuntimeSettings.load(this).reconnect, systemRecovery()),
                false, isCurrentMode(request))
            if (decision == RecoveryDecision.WAIT || decision == RecoveryDecision.CANCEL) {
                disconnectVpn(manual = false, preserveIntent = decision == RecoveryDecision.WAIT)
            }
        }
    }

    private var managedAccessJob: Job? = null
    private var smartConnectJob: Job? = null
    private var coreEnvInitialized = false
    @Volatile private var stopping = false
    @Volatile private var cleanupInProgress = false
    private var reservedConnectGeneration: Long? = null
    private var activeConnectivityProbe: Job? = null
    private var cleanupJob: Deferred<Unit>? = null
    private var lifecycleGeneration = 0L
    @Volatile private var wantConnection = false
    @Volatile private var revoked = false
    private var automationJob: Job? = null
    private val monitorWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    @Volatile private var preparingRequest: Job? = null
    private val backoff = ReconnectBackoff()
    private val recovery = RecoverySession()
    private var legacySystemRequest = false
    private fun systemRecovery() = _systemVpnState.value.alwaysOn == true || legacySystemRequest
    @Volatile private var nextAttemptAt = 0L
    @Volatile private var lastHealthAt = 0L
    private var lastSystemStatusAt = 0L
    private val healthWindow = TunnelHealthWindow()
    private var networkEpoch = 0L
    private var wifiEpoch = 0L
    private val wifiPreparation = WifiPreparationBudget()
    private val physicalNetworks = java.util.concurrent.ConcurrentHashMap<Network, NetworkCapabilities>()
    @Volatile private lateinit var wifiGate: WifiAutoConnectGate
    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            synchronized(lifecycleLock) {
                val previous = physicalNetworks.put(network, caps)
                if (previous == null || previous.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) !=
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) networkEpoch++
                // A temporary validation loss must not reset a Wi-Fi preparation budget.
                if (previous?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifiEpoch++
                monitorWake.trySend(Unit)
            }
        }
        override fun onLost(network: Network) {
            synchronized(lifecycleLock) {
                if (physicalNetworks.remove(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) wifiEpoch++
                wifiGate.lost(network.toString())
                VpnRuntimeSettings.setPausedWifi(this@SimpleVpnService, wifiGate.snapshot())
                networkEpoch++
                monitorWake.trySend(Unit)
            }
        }
    }

    private val processFinder = object : ProcessFinder {
        override fun findProcessByConnection(
            network: String,
            srcIP: String,
            srcPort: Long,
            destIP: String,
            destPort: Long
        ): Long {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                return -1L
            }

            val connectivityManager =
                getSystemService(ConnectivityManager::class.java)
                    ?: return -1L

            if (destIP.isBlank() || destPort == 0L) {
                return -1L
            }

            val protocol = when (network) {
                "tcp" -> OsConstants.IPPROTO_TCP
                "udp" -> OsConstants.IPPROTO_UDP
                else -> return -1L
            }

            return try {
                connectivityManager.getConnectionOwnerUid(
                    protocol,
                    InetSocketAddress(srcIP, srcPort.toInt()),
                    InetSocketAddress(destIP, destPort.toInt())
                ).toLong()
            } catch (e: Exception) {
                Log.d(TAG, "ProcessFinder lookup failed; reason=${SafeDiagnostics.failureReason(e)}")
                -1L
            }
        }
    }

    private fun prepareXrayGeoData(): String {
        val directory = java.io.File(filesDir, "xray")
        for (name in listOf("geoip.dat", "geosite.dat")) {
            val target = GeoDataIntegrity.ensureInstalled(
                directory = directory,
                name = name,
                openPackagedAsset = { assets.open(name) },
                atomicReplace = { temporary, destination ->
                    android.system.Os.rename(temporary.absolutePath, destination.absolutePath)
                }
            )
            Log.d(TAG, "Xray geodata ready: $name (${target.length()} bytes)")
        }
        return directory.absolutePath
    }
    override fun onCreate() {
        super.onCreate()
        Seq.setContext(this)
        createNotificationChannel()
        runningService = this
        wifiGate = WifiAutoConnectGate(VpnRuntimeSettings.pausedWifi(this))
        publishSystemState()
    }

    private fun publishSystemState() {
        _systemVpnState.value = if (Build.VERSION.SDK_INT >= 29) SystemVpnState(isAlwaysOn, isLockdownEnabled)
            else SystemVpnState()
    }

    private fun wifiNetworks(validatedOnly: Boolean = false): Set<String> = physicalNetworks.entries.filter { (_, caps) ->
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            (!validatedOnly || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }.mapTo(mutableSetOf()) { it.key.toString() }

    private fun hasPhysicalNetwork(): Boolean = physicalNetworks.values.any {
        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun startAutomationMonitor() {
        if (!networkCallbackRegistered) {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
            cm.registerNetworkCallback(request, networkCallback, Handler(Looper.getMainLooper()))
            networkCallbackRegistered = true
            // registerNetworkCallback delivers matching networks already present, too.
        }
        if (automationJob?.isActive == true) return
        automationJob = serviceScope.launch {
            while (isActive && !revoked && nativeGate.permitsStart()) {
                val now = SystemClock.elapsedRealtime()
                activeRequest?.takeIf { it.managedDevice != null && !JustinAccount.access.value.permits(now) }
                    ?.let { reviewGrant(it, JustinAccount.access.value) }
                if (now - lastSystemStatusAt >= 10_000L) {
                    publishSystemState()
                    lastSystemStatusAt = now
                }
                synchronized(lifecycleLock) {
                    if (wantConnection && _waiting.value && _serviceStatus.value == ConnectionStatus.DISCONNECTED &&
                        !recovery.allowed(now, VpnRuntimeSettings.load(this@SimpleVpnService).reconnect, systemRecovery())) {
                        endRecovery()
                        finishIfIdle()
                    }
                    val paused = wifiGate.snapshot()
                    if (VpnRuntimeSettings.pausedWifi(this@SimpleVpnService) != paused) {
                        VpnRuntimeSettings.setPausedWifi(this@SimpleVpnService, paused)
                    }
                }
                val retry = synchronized(lifecycleLock) {
                    if (_serviceStatus.value == ConnectionStatus.DISCONNECTED && !stopping && !cleanupInProgress &&
                        preparingRequest?.isActive != true && now >= nextAttemptAt && hasPhysicalNetwork()) {
                        val wifi = !wantConnection && wifiReady()
                        if (wifi) {
                            when (wifiPreparation.claim(now, wifiEpoch)) {
                                WifiPreparationBudget.Claim.ALLOWED -> RecoveryTicket(lifecycleGeneration, true, networkEpoch)
                                WifiPreparationBudget.Claim.EXHAUSTED -> {
                                    wifiGate.pause(wifiNetworks())
                                    VpnRuntimeSettings.setPausedWifi(this@SimpleVpnService, wifiGate.snapshot())
                                    automationFailure(this@SimpleVpnService, "WIFI_PREPARATION_EXHAUSTED", false)
                                    updateNotification("Wi-Fi auto-connect paused; connect manually or change networks")
                                    null
                                }
                                WifiPreparationBudget.Claim.WAIT -> null
                            }
                        } else if (wantConnection && recovery.claim(now, VpnRuntimeSettings.load(this@SimpleVpnService).reconnect, systemRecovery()))
                            RecoveryTicket(lifecycleGeneration, false, networkEpoch) else null
                    } else null
                }
                if (retry != null) {
                    val wifi = retry.wifi
                    if (VpnService.prepare(this@SimpleVpnService) != null) {
                        val rejected = synchronized(lifecycleLock) {
                            if (!retry.current(lifecycleGeneration, networkEpoch, stopping, revoked)) false else {
                                revoked = true
                                automationFailure(this@SimpleVpnService, "VPN_PERMISSION")
                                disconnectVpn(manual = false)
                                true
                            }
                        }
                        if (rejected) break else continue
                    }
                    var terminal: String? = null
                    val request = try { VpnResumeStore(this@SimpleVpnService, wifi).resolve() }
                        catch (e: CancellationException) { throw e }
                        catch (e: InvalidResume) { terminal = e.reason; null }
                        catch (e: JustinAccountError) {
                            if (ConnectionPolicy.failure(e.status)) terminal = "VERIFY_ACCOUNT"
                            null
                        }
                        catch (e: SubscriptionHttpException) {
                            if (e.statusCode in listOf(401, 403, 404, 410)) terminal = "VERIFY_ACCOUNT"
                            null
                        }
                        catch (_: java.io.IOException) { null }
                        catch (_: Exception) { terminal = "STORAGE_ERROR"; null }
                    synchronized(lifecycleLock) {
                        if (retry.current(lifecycleGeneration, networkEpoch, stopping, revoked) && hasPhysicalNetwork() &&
                            _serviceStatus.value == ConnectionStatus.DISCONNECTED &&
                            (if (wifi) !wantConnection && wifiReady() else wantConnection && recovery.canRecover(
                                VpnRuntimeSettings.load(this@SimpleVpnService).reconnect, systemRecovery()))) {
                            if (terminal != null) {
                                if (!wifi) {
                                    endRecovery()
                                }
                                automationFailure(this@SimpleVpnService, terminal, wifi)
                                finishIfIdle()
                            } else if (request == null) {
                                if (!wifi) attemptEnded() else {
                                    nextAttemptAt = SystemClock.elapsedRealtime() + backoff.nextDelayMs()
                                    updateNotification("Open JustinVPN: select a profile and verify subscription")
                                }
                            } else beginRequest(request, remember = wifi)
                        }
                    }
                }
                if (_serviceStatus.value == ConnectionStatus.CONNECTED && now - lastHealthAt >= 30_000L) {
                    lastHealthAt = now
                    if (MonitorPolicy.checkHealth(VpnRuntimeSettings.load(this@SimpleVpnService).reconnect,
                            systemRecovery(), hasPhysicalNetwork())) checkActiveTunnel()
                    else synchronized(lifecycleLock) { healthWindow.reset() }
                }
                val wait = MonitorPolicy.interval(_serviceStatus.value, wantConnection,
                    nextAttemptAt - SystemClock.elapsedRealtime())
                withTimeoutOrNull(wait) { monitorWake.receive() }
            }
        }
    }

    private fun wifiReady() = VpnRuntimeSettings.load(this).autoWifi &&
        wifiGate.update(wifiNetworks(), wifiNetworks(validatedOnly = true))

    private suspend fun checkActiveTunnel() {
        val (session, generation, epoch) = synchronized(lifecycleLock) {
            val current = _diagnosticsSession.value ?: return
            Triple(current, lifecycleGeneration, networkEpoch)
        }
        val reachable = try { session.reachableEndpoints() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { -1 } // invalidated session or local error, not two remote failures
        val (cleanup, after) = synchronized(lifecycleLock) {
            if (session !== _diagnosticsSession.value || generation != lifecycleGeneration ||
                stopping || revoked || !wantConnection || _serviceStatus.value != ConnectionStatus.CONNECTED) return
            if (!healthWindow.shouldRetry(reachable, epoch, epoch == networkEpoch && hasPhysicalNetwork(),
                    VpnRuntimeSettings.load(this).reconnect || systemRecovery())) return
            cleanupVpnResources(generation) to lifecycleGeneration
        }
        cleanup?.await()
        synchronized(lifecycleLock) {
            if (after != lifecycleGeneration || stopping || revoked || !wantConnection) return
            attemptEnded()
            _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
        }
    }

    private fun beginRequest(initial: VpnConnectionRequest, remember: Boolean = true) {
        val request = initial.copy(rules = VpnRuntimeSettings.rules(this, initial.target.sourceId, initial.guided),
            options = VpnRuntimeSettings.load(this).options)
        val device = request.managedDevice
        val job = synchronized(lifecycleLock) {
            if (!nativeGate.canStartController() || stopping || _serviceStatus.value != ConnectionStatus.DISCONNECTED || preparingRequest?.isActive == true) return
            if (!authorized(request)) {
                endRecovery()
                automationFailure(this, if (isCurrentMode(request)) "VERIFY_ACCOUNT" else "WIFI_RESELECT", false)
                finishIfIdle()
                return
            }
            if (request.target.sourceId == JUSTIN_SOURCE_ID) {
                val access = JustinAccount.access.value
                if (device == null || access.deviceId != device || !access.permits()) {
                    endRecovery(); finishIfIdle(); return
                }
            }
            // Reserve on the caller's thread before any IO: Wi-Fi callbacks and a manual tap
            // must never launch competing preparation jobs for different subscriptions.
            activeRequest = request
            wantConnection = true
            monitorWake.trySend(Unit)
            if (remember) {
                recovery.beginInitial()
                backoff.reset()
                VpnRuntimeSettings.setResumeRequested(this, false)
            }
            _serviceStatus.value = ConnectionStatus.CONNECTING
            _waiting.value = false
            serviceScope.launch(start = CoroutineStart.LAZY) {
                var selectionSaved = !remember
                try {
                    managedAccessJob?.cancel()
                    managedAccessJob = if (request.target.sourceId == JUSTIN_SOURCE_ID) {
                        serviceScope.launch(Dispatchers.Main.immediate) {
                            JustinAccount.access.combine(ManagedFeedAuthority.changes) { state, _ -> state }.collect { state ->
                                reviewGrant(request, state)
                            }
                        }
                    } else null
                    if (remember) withContext(Dispatchers.IO) {
                        val target = if (!request.smart && request.target.profileKey == null && request.profiles.size == 1) {
                            request.target.copy(profileKey = SubscriptionRefreshPolicy.choiceKey(request.profiles.single()))
                        } else request.target
                        VpnResumeStore(this@SimpleVpnService).save(VpnResumeSelection(target, request.smart, request.guided, request.binding, request.revision))
                        selectionSaved = true
                    }
                    processCleanupJob?.await()
                    synchronized(lifecycleLock) {
                        if (!nativeGate.permitsStart() || stopping || !wantConnection || preparingRequest !== coroutineContext[Job]) return@launch
                        if (!authorized(request)) {
                            if (request.managedDevice != null) reviewGrant(request, JustinAccount.access.value)
                            else disconnectVpn(manual = false)
                            return@launch
                        }
                    }
                    if (request.smart) {
                        startSmartConnectLoop(request)
                        synchronized(lifecycleLock) {
                            if (!stopping && activeRequest === request && smartConnectJob?.isActive != true &&
                                _serviceStatus.value == ConnectionStatus.CONNECTING) {
                                attemptEnded()
                                _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
                            }
                        }
                    } else {
                        val profile = request.profiles.firstOrNull() ?: throw IllegalArgumentException("No profile")
                        val name = request.displayName ?: "${profile.transport.uppercase()}: ${profile.address}:${profile.port}"
                        _currentServerName.value = name
                        if (connectVpn(name, profile, request) < 0) synchronized(lifecycleLock) {
                            if (!stopping && activeRequest === request && _serviceStatus.value == ConnectionStatus.CONNECTING) {
                                attemptEnded()
                                _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
                            }
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (!selectionSaved) {
                        automationFailure(this@SimpleVpnService, "STORAGE_ERROR", false)
                        // Never fall back to another subscription's old resume record after a failed save.
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val store = VpnResumeStore(this@SimpleVpnService)
                                if (request.target.sourceId == JUSTIN_SOURCE_ID) store.clearManagedBinding(request.binding)
                                else store.clear()
                            }
                        }
                        synchronized(lifecycleLock) {
                            endRecovery()
                        }
                    }
                    synchronized(lifecycleLock) {
                        if (!stopping && preparingRequest === coroutineContext[Job]) {
                            if (selectionSaved) attemptEnded() else finishIfIdle()
                            _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
                        }
                    }
                }
            }.also { preparingRequest = it }
        }
        job.invokeOnCompletion { synchronized(lifecycleLock) { if (preparingRequest === job) preparingRequest = null } }
        job.start()
    }

    /** lifecycleLock guards stop, retry budget and status publication. */
    private fun endRecovery() {
        wantConnection = false
        recovery.stop()
        activeRequest = null
        _waiting.value = false
        VpnRuntimeSettings.setResumeRequested(this, false)
        if (::wifiGate.isInitialized) {
            wifiGate.pause(wifiNetworks())
            VpnRuntimeSettings.setPausedWifi(this, wifiGate.snapshot())
        }
    }

    private fun attemptEnded() = synchronized(lifecycleLock) {
        if (!nativeGate.permitsStart() || stopping || revoked || !wantConnection) return@synchronized
        if (!recovery.waitForRetry(SystemClock.elapsedRealtime(), VpnRuntimeSettings.load(this).reconnect, systemRecovery())) {
            activeRequest?.let { request ->
                _startFailure.value = StartFailure(request.target, request.smart, request.guided, "CONNECTION_UNVERIFIED", false)
            }
            endRecovery()
            // Terminal initial failure or exhausted ordinary recovery. No fallback to a different source.
            finishIfIdle()
        } else {
            _waiting.value = true
            // Do not restart a fresh retry budget after process death mid-recovery.
            if (!systemRecovery()) VpnRuntimeSettings.setResumeRequested(this, false)
            nextAttemptAt = SystemClock.elapsedRealtime() + backoff.nextDelayMs()
            updateNotification("VPN unavailable; retry pending — open JustinVPN to cancel")
        }
    }

    private fun finishIfIdle() {
        if (!nativeGate.permitsStart()) {
            updateNotification("VPN state unknown; force stop JustinVPN in Android settings")
            return
        }
        if (nativeGate.pendingDestroy() != null) {
            updateNotification("Disconnecting; awaiting native cleanup")
            return
        }
        if (!revoked && (wantConnection || VpnRuntimeSettings.load(this).autoWifi)) {
            updateNotification(if (wantConnection) "VPN unavailable; waiting to reconnect" else
                "Wi-Fi auto-connect is waiting; open JustinVPN to manage")
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(latestStartId)
        }
    }

    @Volatile private var latestStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        publishSystemState()
        if (intent?.action != ACTION_DISCONNECT) {
            try {
                startForegroundCompat(NOTIFICATION_ID, createNotification(if (nativeGate.pendingDestroy() != null)
                    "Disconnecting; awaiting native cleanup" else "Preparing VPN"))
            } catch (_: RuntimeException) {
                val pending = intent?.getStringExtra(EXTRA_CONNECTION_ID)?.let(pendingConnections::remove)
                if (pending == null) automationFailure(this, "BACKGROUND_START_DENIED")
                else reportStartFailure(pending.target, pending.smart, pending.guided)
                if (_serviceStatus.value == ConnectionStatus.DISCONNECTED) stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        if (!nativeGate.permitsStart()) {
            pendingConnections.evictAll()
            VpnRuntimeSettings.setResumeRequested(this, false)
            _serviceStatus.value = ConnectionStatus.NATIVE_FAILED
            automationFailure(this, "NATIVE_STATE_UNKNOWN", false)
            finishIfIdle()
            return START_NOT_STICKY
        }
        val retiring = nativeGate.pendingDestroy()
        if (retiring != null) {
            // A replacement service may be created by Android while the old native worker
            // owns its TUN. It cannot enter connect/stop pathways until retirement finishes.
            pendingConnections.evictAll()
            if (intent?.action == ACTION_DISCONNECT) VpnRuntimeSettings.setResumeRequested(this, false)
            updateNotification("Disconnecting; awaiting native cleanup")
            serviceScope.launch(Dispatchers.Main.immediate) {
                retiring.completed.await()
                synchronized(lifecycleLock) {
                    if (runningService !== this@SimpleVpnService || stopping || latestStartId != startId) return@launch
                    if (!nativeGate.permitsStart()) {
                        finishIfIdle()
                        return@launch
                    }
                }
                // Restore only automation/system intents. An old user start is discarded.
                when (intent?.action) {
                    ACTION_AUTOMATION, null, VpnService.SERVICE_INTERFACE -> onStartCommand(intent, flags, startId)
                    else -> finishIfIdle()
                }
            }
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_CONNECT, ACTION_SMART_CONNECT -> {
                val request = intent.getStringExtra(EXTRA_CONNECTION_ID)?.let(pendingConnections::remove)
                if (request != null && !_waiting.value) {
                    beginRequest(request)
                } else if (_serviceStatus.value == ConnectionStatus.DISCONNECTED) {
                    finishIfIdle()
                }
            }

            ACTION_DISCONNECT -> {
                pendingConnections.evictAll()
                disconnectVpn()
            }
            ACTION_AUTOMATION -> {
                synchronized(lifecycleLock) {
                    wifiGate = WifiAutoConnectGate(VpnRuntimeSettings.pausedWifi(this))
                    if (intent.getStringExtra(EXTRA_WIFI_REARM) == "explicit" && VpnRuntimeSettings.load(this).autoWifi)
                        wifiPreparation.rearm()
                    if (_serviceStatus.value == ConnectionStatus.DISCONNECTED && !wantConnection) {
                        lifecycleGeneration++ // discard a Wi-Fi selection still being resolved
                        nextAttemptAt = 0L
                        monitorWake.trySend(Unit)
                    }
                }
                if (_serviceStatus.value == ConnectionStatus.DISCONNECTED) finishIfIdle()
            }
            null, VpnService.SERVICE_INTERFACE -> {
                synchronized(lifecycleLock) {
                    // API 26-28 have no isAlwaysOn(): an unflagged system start is its always-on request.
                    if (Build.VERSION.SDK_INT < 29 && intent?.action == VpnService.SERVICE_INTERFACE) legacySystemRequest = true
                    if (_serviceStatus.value == ConnectionStatus.DISCONNECTED && !wantConnection && !stopping) {
                        val verified = VpnRuntimeSettings.load(this).reconnect && VpnRuntimeSettings.resumeRequested(this)
                        wantConnection = recovery.beginRestored(systemRecovery(), verified)
                        if (wantConnection) recovery.waitForRetry(SystemClock.elapsedRealtime(), verified, systemRecovery())
                        if (wantConnection && !systemRecovery()) VpnRuntimeSettings.setResumeRequested(this, false)
                        _waiting.value = wantConnection
                        if (wantConnection) updateNotification("VPN unavailable; retry pending — open JustinVPN to cancel")
                    }
                }
                if (!wantConnection && !VpnRuntimeSettings.load(this).autoWifi) finishIfIdle()
            }
            else -> finishIfIdle()
        }

        if (intent?.action != ACTION_DISCONNECT && !revoked && !stopping) startAutomationMonitor()
        return if (!revoked && (wantConnection || VpnRuntimeSettings.load(this).autoWifi ||
            _systemVpnState.value.alwaysOn == true)) START_STICKY else START_NOT_STICKY
    }

    private fun startSmartConnectLoop(request: VpnConnectionRequest) {
        val profiles = request.profiles
        if (profiles.isEmpty()) {
            Log.e(TAG, "Smart Connect has no valid profiles")
            _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        synchronized(lifecycleLock) {
            if (!nativeGate.canStartController() || stopping || !wantConnection || activeRequest !== request || cleanupInProgress || processCleanupJob?.isCompleted == false ||
                smartConnectJob?.isActive == true ||
                reservedConnectGeneration != null || vpnJob?.isActive == true ||
                coreController != null) {
                Log.w(TAG, "Smart Connect ignored because a VPN lifecycle is already active")
                return
            }
        }

        smartConnectJob?.cancel()
        val preferences = getSharedPreferences(SMART_PREFS, Context.MODE_PRIVATE)
        val preferenceKey = if (request.target.sourceId == JUSTIN_SOURCE_ID && request.target.country == null) {
            PREF_LAST_VERIFIED_PROFILE
        } else {
            "${PREF_LAST_VERIFIED_PROFILE}_${request.target.sourceId}_${request.target.country.orEmpty()}"
        }
        val imported = request.target.sourceId != JUSTIN_SOURCE_ID
        val historyKey = if (imported) PREF_IMPORTED_HISTORY else PREF_ADAPTIVE_HISTORY
        val previousSuccess = preferences.getString(preferenceKey, null)
        adaptiveHistory.restore(preferences.getString(historyKey, null))
        val locallyFailed = if (imported) emptySet() else failedProfileHistory.coolingDownKeys()
        val queue = SmartConnectAttemptQueue(
            profiles,
            preferredKey = previousSuccess,
            coolingDownKeys = locallyFailed + adaptiveHistory.coolingDownKeys() + request.unresponsiveProfiles,
            reliabilityScores = adaptiveHistory.reliabilityScores(),
            measuredDelays = request.measuredDelays,
            maxCandidates = if (imported) IMPORTED_ATTEMPT_LIMIT else Int.MAX_VALUE,
            preferLowestDelay = request.preferLowestDelay
        )

        smartConnectJob = serviceScope.launch {
            var activeGeneration: Long? = null
            var attemptNumber = 0
            try {
                while (true) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val profile = queue.nextCandidate() ?: break
                    attemptNumber++
                    val serverName = request.displayName
                        ?: "${profile.transport.uppercase()}: ${profile.address}:${profile.port}"

                    _currentServerName.value = serverName
                    updateNotification("Connecting VPN")

                    val attemptResult = CompletableDeferred<Boolean>()
                    val generation = connectVpn(
                        serverName = serverName,
                        profile = profile,
                        request = request,
                        attemptResult = attemptResult,
                        verifyFallback = attemptNumber > 1
                    )

                    activeGeneration = generation.takeIf { it >= 0L }
                    if (generation < 0L) {
                        Log.w(TAG, "Smart Connect attempt was not started")
                        break
                    }

                    val attemptJob = synchronized(lifecycleLock) { vpnJob }
                    val attemptTimeout = if (imported) IMPORTED_ATTEMPT_TIMEOUT_MS else 20_000L
                    val callbackSucceeded = withTimeoutOrNull(attemptTimeout) {
                        attemptResult.await()
                    } ?: false
                    if (!callbackSucceeded) {
                        Log.w(TAG, "Smart Connect attempt failed or timed out")
                    }

                    // A callback can report a result while startLoop() is still unwinding.
                    // Do not recycle its controller/TUN while startup is still in native code.
                    val startupFinished = withTimeoutOrNull(5_000L) {
                        attemptJob?.join()
                        true
                    } ?: false
                    if (!startupFinished) {
                        Log.e(TAG, "Xray startup still active after attempt result; aborting Smart Connect")
                        disconnectVpn()
                        return@launch
                    }

                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val connected = callbackSucceeded &&
                        _serviceStatus.value == ConnectionStatus.CONNECTED &&
                        synchronized(lifecycleLock) {
                            !stopping &&
                                generation == lifecycleGeneration &&
                                coreController != null
                        }

                    if (connected) {
                        // Only a fully verified Smart Connect success becomes the preferred profile.
                        if (!imported) failedProfileHistory.markSucceeded(profile)
                        adaptiveHistory.markSucceeded(profile)
                        preferences.edit()
                            .putString(preferenceKey, SmartConnectProfileKey.of(profile))
                            .putString(historyKey, adaptiveHistory.serialize())
                            .apply()
                        activeGeneration = null
                        return@launch
                    }

                    // Invalidate this generation before reusing Xray/TUN, so late
                    // probe results cannot revive the failed connection.
                    cleanupVpnResources(generation)?.await()
                    activeGeneration = null
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (!imported) failedProfileHistory.markFailed(profile)
                    adaptiveHistory.markFailed(profile)
                    preferences.edit()
                        .putString(historyKey, adaptiveHistory.serialize())
                        .apply()

                    if (queue.hasRemaining()) synchronized(lifecycleLock) {
                        if (stopping || activeRequest !== request || !wantConnection) return@launch
                        Log.w(TAG, "Profile failed; moving to the next Smart Connect candidate")
                        _serviceStatus.value = ConnectionStatus.CONNECTING
                        updateNotification("Connection failed; trying next profile")
                    }
                }

                synchronized(lifecycleLock) {
                    if (!stopping && activeRequest === request && wantConnection) {
                        attemptEnded()
                        _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
                    }
                }
            } catch (e: CancellationException) {
                queue.cancel()
                // Cleanup cancels the in-flight HTTPS call before stopping Xray.
                activeGeneration?.let { cleanupVpnResources(it) }
                Log.d(TAG, "Smart Connect sequence cancelled")
                throw e
            }
        }
    }
    private fun connectVpn(
        serverName: String,
        profile: VlessRealityProfile,
        request: VpnConnectionRequest,
        attemptResult: CompletableDeferred<Boolean>? = null,
        verifyFallback: Boolean = false
    ): Long {
        val generation: Long
        synchronized(lifecycleLock) {
            if (!nativeGate.canStartController() || stopping || !wantConnection || activeRequest !== request || cleanupInProgress || processCleanupJob?.isCompleted == false ||
                reservedConnectGeneration != null ||
                (attemptResult == null && smartConnectJob?.isActive == true) ||
                vpnJob?.isActive == true || coreController != null) {
                Log.d(TAG, "Connect request ignored: VPN/Xray lifecycle is already active")
                attemptResult?.complete(false)
                return -1L
            }
            lifecycleGeneration += 1L
            generation = lifecycleGeneration
            // Reserve the lifecycle synchronously before the coroutine is started.
            reservedConnectGeneration = generation
            _connectedProfile.value = null
            _connectedTarget.value = null
            _serviceStatus.value = ConnectionStatus.CONNECTING
        }

        // onStartCommand already entered foreground. Keep the system notification generic.
        updateNotification("Connecting VPN")

        // The native startup callback can arrive from within startLoop(). Do not
        // publish CONNECTED until the native start function has actually returned.
        val startupReturned = CompletableDeferred<Unit>()
        val signals = CoreSignals()
        val startupJob = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!coreEnvInitialized) {
                    Libv2ray.initCoreEnv(prepareXrayGeoData(), "")
                    coreEnvInitialized = true
                }

                val endpoint = if (request.target.sourceId == JUSTIN_SOURCE_ID) profile.address else
                    kotlinx.coroutines.runInterruptible(Dispatchers.IO) { PublicEndpoint.tunnelAddress(profile.address) }
                val builder = Builder()
                    .setSession("JustinVPN")
                    .addAddress("10.8.0.2", 24)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer(request.options.dnsServer)
                    .setMtu(request.options.mtu)

                builder.addDisallowedApplication(packageName)

                if (request.rules.splitApps) {
                    for (appPackage in request.rules.bypassPackages) {
                        if (appPackage == packageName) continue
                        try {
                            builder.addDisallowedApplication(appPackage)
                        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                        }
                    }
                }

                if (!authorized(request)) {
                    if (request.managedDevice != null) reviewGrant(request, JustinAccount.access.value)
                    else if (activeRequest === request) disconnectVpn(manual = false)
                    return@launch
                }
                val establishedInterface = try { builder.establish() } catch (_: SecurityException) { null }
                    ?: run {
                        synchronized(lifecycleLock) {
                            if (generation == lifecycleGeneration && activeRequest === request) {
                                automationFailure(this@SimpleVpnService, "VPN_PERMISSION")
                                disconnectVpn(manual = false)
                            }
                        }
                        return@launch
                    }

                synchronized(lifecycleLock) {
                    if (stopping || generation != lifecycleGeneration) {
                        Log.d(TAG, "Connect attempt became stale before TUN registration")
                        try { establishedInterface.close() } catch (_: Exception) {
                            retainedNativeResources = null to establishedInterface
                            quarantineNative()
                        }
                        attemptResult?.complete(false)
                        return@launch
                    }
                    vpnInterface = establishedInterface
                }

                val tunFd = establishedInterface.fd
                if (tunFd < 0) {
                    throw IllegalStateException("Android VPN TUN returned an invalid file descriptor")
                }

                val connectivityProbe = if (request.target.sourceId != JUSTIN_SOURCE_ID) {
                    XrayConnectivityProbe.create(IMPORTED_HTTP_TIMEOUT_MS)
                } else XrayConnectivityProbe.create()
                val diagnosticOrigin = DiagnosticsOrigin.fromAccountApi(BuildConfig.JUSTIN_ACCOUNT_API)
                val configJson = XrayConfigBuilder().buildVlessRealityConfig(
                    profile,
                    ruBypassEnabled = request.rules.smartRu,
                    directDomains = request.rules.directDomains,
                    connectivityProbe = connectivityProbe,
                    endpoint = endpoint,
                    options = request.options,
                    diagnosticsOrigin = diagnosticOrigin,
                    allowDnsDiagnostic = true
                )

                lateinit var controller: CoreController
                val callback = CoreCallbackHandler(
                    onStartup = {
                        Log.d(TAG, "Xray core startup callback received; starting remote connectivity check")
                        // Install the probe job under the same lock used by cleanup.
                        // A lazy job prevents cleanup from missing a just-created probe.
                        val probeJob = synchronized(lifecycleLock) {
                            if (stopping || cleanupInProgress ||
                                generation != lifecycleGeneration || activeConnectivityProbe != null || !signals.claimStartup()) {
                                null
                            } else {
                                serviceScope.launch(start = CoroutineStart.LAZY) {
                                    startupReturned.await()
                                    runConnectivityProbe(
                                        signals = signals,
                                        probe = connectivityProbe,
                                        profile = profile,
                                        serverName = serverName,
                                        target = request.target,
                                        generation = generation,
                                        attemptResult = attemptResult,
                                        verifyFallback = verifyFallback,
                                        options = request.options, origin = diagnosticOrigin
                                    )
                                }.also { activeConnectivityProbe = it }
                            }
                        }
                        if (probeJob == null) {
                            // A repeated onStartup for the same generation must not
                            // fail a still-running, valid connectivity probe.
                            val stale = synchronized(lifecycleLock) {
                                stopping || cleanupInProgress || generation != lifecycleGeneration
                            }
                            Log.d(TAG, "Ignoring duplicate/stale Xray startup probe")
                            if (stale) attemptResult?.complete(false)
                        } else {
                            probeJob.invokeOnCompletion {
                                synchronized(lifecycleLock) {
                                    if (activeConnectivityProbe === probeJob) {
                                        activeConnectivityProbe = null
                                    }
                                }
                            }
                            probeJob.start()
                        }
                    },
                    onShutdown = {
                        synchronized(lifecycleLock) { signals.shutdown() }
                        Log.d(TAG, "Xray core shutdown callback received")
                        attemptResult?.complete(false)
                        serviceScope.launch shutdown@{
                            // A pending Smart Connect attempt owns its own failure. A verified
                            // controller can also exit long after the candidate loop returned.
                            if (attemptResult != null) {
                                val owner = synchronized(lifecycleLock) {
                                    if (generation != lifecycleGeneration || stopping ||
                                        _serviceStatus.value != ConnectionStatus.CONNECTED) return@shutdown
                                    smartConnectJob
                                }
                                owner?.join()
                            }
                            val (cleanup, after) = synchronized(lifecycleLock) {
                                if (stopping || generation != lifecycleGeneration) return@shutdown
                                cleanupVpnResources(generation) to lifecycleGeneration
                            }
                            cleanup?.await()
                            synchronized(lifecycleLock) {
                                if (stopping || after != lifecycleGeneration) return@shutdown
                                attemptEnded()
                                _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
                            }
                        }
                    },
                    onStatusChange = { _ -> Unit }
                )

                controller = Libv2ray.newCoreController(callback)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    controller.registerProcessFinder(processFinder)
                    Log.d(TAG, "Xray ProcessFinder registered")
                }

                synchronized(lifecycleLock) {
                    if (stopping || generation != lifecycleGeneration) {
                        Log.d(TAG, "Connect attempt became stale before Xray startup")
                        attemptResult?.complete(false)
                        // startLoop() was not called: do not enter native stopLoop().
                        return@launch
                    }
                    coreCallbackHandler = callback
                    coreController = controller
                }

                Log.d(TAG, "Starting Xray core")
                synchronized(lifecycleLock) {
                    if (stopping || generation != lifecycleGeneration) {
                        Log.d(TAG, "Connect attempt cancelled before startLoop()")
                        attemptResult?.complete(false)
                        return@launch
                    }
                }
                if (!authorized(request)) {
                    attemptResult?.complete(false)
                    synchronized(lifecycleLock) {
                        if (activeRequest === request && generation == lifecycleGeneration) {
                            if (request.managedDevice != null) reviewGrant(request, JustinAccount.access.value)
                            else disconnectVpn(manual = false)
                        }
                    }
                    return@launch
                }
                controller.startLoop(configJson, tunFd)

                val isCurrentGeneration = synchronized(lifecycleLock) {
                    !stopping && generation == lifecycleGeneration
                }

                if (!isCurrentGeneration) {
                    attemptResult?.complete(false)
                    Log.w(TAG, "Xray startLoop() returned after its lifecycle generation became stale; ordered cleanup owns shutdown")
                    return@launch
                }

                if (!controller.getIsRunning()) {
                    throw IllegalStateException(
                        "Xray startLoop() returned but CoreController reports not running"
                    )
                }

                startupReturned.complete(Unit)
                Log.d(
                    TAG,
                    "Xray core is running"
                )
            } catch (e: CancellationException) {
                Log.d(TAG, "VPN/Xray connect coroutine cancelled")
                throw e
            } catch (e: Exception) {
                val shouldCleanup: Boolean
                synchronized(lifecycleLock) {
                    shouldCleanup = generation == lifecycleGeneration
                }

                if (shouldCleanup) {
                    Log.e(TAG, "Failed to start Android VPN/Xray lifecycle; reason=${SafeDiagnostics.failureReason(e)}")
                    if (attemptResult == null) finishFailedGeneration(generation)
                    else cleanupVpnResources(generation)
                } else {
                    Log.d(TAG, "Ignoring stale VPN/Xray startup failure; reason=${SafeDiagnostics.failureReason(e)}")
                }

                // Release Smart Connect immediately when startup fails.
                attemptResult?.complete(false)
            }
        }

        synchronized(lifecycleLock) {
            if (stopping || generation != lifecycleGeneration) {
                startupJob.cancel()
                attemptResult?.complete(false)
                return -1L
            }
            vpnJob = startupJob
        }
        startupJob.start()
        if (attemptResult == null) {
            // Manual connection has no Smart Connect candidate watchdog. Bound the
            // startup + remote verification even if onStartup is never delivered.
            serviceScope.launch {
                delay(NativeLifecycleGate.MANUAL_START_TIMEOUT_MS)
                synchronized(lifecycleLock) {
                    if (generation == lifecycleGeneration && !stopping &&
                        _serviceStatus.value == ConnectionStatus.CONNECTING) finishFailedGeneration(generation)
                }
            }
        }
        return generation
    }

    private fun probeFailure(e: Exception): String =
        if (e is XrayConnectivityProbe.ProbeFailure) "reason=${e.reason}"
        else "reason=${SafeDiagnostics.failureReason(e)}"

    private suspend fun runConnectivityProbe(
        signals: CoreSignals,
        probe: XrayConnectivityProbe,
        profile: VlessRealityProfile,
        serverName: String,
        target: ConnectionTarget,
        generation: Long,
        attemptResult: CompletableDeferred<Boolean>?,
        verifyFallback: Boolean,
        options: VpnRuntimeOptions,
        origin: DiagnosticsOrigin?
    ) {
        try {
            val requireBoth = target.sourceId != JUSTIN_SOURCE_ID || verifyFallback
            if (requireBoth) probe.checkBoth() else probe.checkPrimary()
            val verifiedController = synchronized(lifecycleLock) {
                coreController?.takeIf { !stopping && generation == lifecycleGeneration }
            }
            // Do not call even native status getters under the watchdog/lifecycle lock.
            if (verifiedController?.getIsRunning() != true) {
                Log.d(TAG, "Ignoring stale Xray connectivity result")
                attemptResult?.complete(false)
                return
            }

            val connectedForGeneration = synchronized(lifecycleLock) {
                if (!stopping && generation == lifecycleGeneration &&
                    signals.canPublish() && nativeGate.canStartController() &&
                    activeRequest?.let(::authorized) == true && coreController === verifiedController) {
                    _connectedTarget.value = target
                    _connectedProfile.value = profile
                    _currentServerName.value = serverName
                    recovery.verified()
                    VpnRuntimeSettings.setResumeRequested(this, true)
                    _waiting.value = false
                    _serviceStatus.value = ConnectionStatus.CONNECTED
                    _diagnosticsSession.value?.close()
                    _diagnosticsSession.value = TunnelDiagnosticsSession(probe, options, origin) {
                        synchronized(lifecycleLock) {
                            !stopping && generation == lifecycleGeneration &&
                                _serviceStatus.value == ConnectionStatus.CONNECTED
                        }
                    }
                    backoff.reset()
                    healthWindow.reset()
                    lastHealthAt = SystemClock.elapsedRealtime()
                    updateNotification(
                        "VPN tunnel active; remote connectivity verified"
                    )
                    true
                } else {
                    false
                }
            }
            if (connectedForGeneration) {
                attemptResult?.complete(true)
            } else {
                attemptResult?.complete(false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val shouldCleanup: Boolean
            synchronized(lifecycleLock) {
                shouldCleanup = !stopping && generation == lifecycleGeneration
            }

            if (!shouldCleanup) {
                Log.d(TAG, "Ignoring stale Xray connectivity failure")
                attemptResult?.complete(false)
            } else if (attemptResult != null) {
                Log.i(TAG, "Smart Connect profile connectivity check failed; ${probeFailure(e)}")
                attemptResult.complete(false)
            } else {
                Log.i(TAG, "Xray remote connectivity check failed; ${probeFailure(e)}")
                finishFailedGeneration(generation)
            }
        }
    }

    private fun finishFailedGeneration(generation: Long) {
        val (finished, after) = synchronized(lifecycleLock) {
            if (stopping || generation != lifecycleGeneration || !wantConnection) return
            cleanupVpnResources(generation) to lifecycleGeneration
        }
        cleanupScope.launch {
            finished?.await()
            synchronized(lifecycleLock) {
                if (stopping || after != lifecycleGeneration || !wantConnection) return@launch
                attemptEnded()
                _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
            }
        }
    }

    private fun disconnectVpn(manual: Boolean = true, preserveIntent: Boolean = false) {
        val preparation = synchronized(lifecycleLock) {
            if (!nativeGate.permitsStart()) {
                automationFailure(this, "NATIVE_STATE_UNKNOWN", false)
                return
            }
            if (nativeGate.pendingDestroy() != null) {
                if (manual) {
                    pendingConnections.evictAll()
                    VpnRuntimeSettings.setResumeRequested(this, false)
                }
                return
            }
            val resume = !manual && preserveIntent && !revoked && wantConnection &&
                recovery.waitForRetry(SystemClock.elapsedRealtime(), VpnRuntimeSettings.load(this).reconnect, systemRecovery())
            activeRequest = null
            _waiting.value = resume
            wantConnection = resume
            if (!resume) recovery.stop()
            if (!resume || !systemRecovery()) VpnRuntimeSettings.setResumeRequested(this, false)
            if (resume) nextAttemptAt = SystemClock.elapsedRealtime() + backoff.nextDelayMs()
            if (manual) {
                wifiGate.pause(wifiNetworks())
                VpnRuntimeSettings.setPausedWifi(this, wifiGate.snapshot())
            }
            stopping = true
            lifecycleGeneration += 1L
            _serviceStatus.value = ConnectionStatus.DISCONNECTING
            updateNotification("Disconnecting; awaiting native cleanup")
            _connectedProfile.value = null
            _connectedTarget.value = null
            preparingRequest.also { preparingRequest = null }
        }
        preparation?.cancel()
        managedAccessJob?.cancel()
        managedAccessJob = null
        smartConnectJob?.cancel()
        smartConnectJob = null
        vpnJob?.cancel()
        // The cleanup job captures the startup and probe jobs before detaching
        // the controller; do not clear vpnJob before the snapshot.
        val (finished, disconnectGeneration) = synchronized(lifecycleLock) {
            cleanupVpnResources() to lifecycleGeneration
        }
        cleanupScope.launch {
            finished?.await()
            withContext(Dispatchers.Main.immediate) {
                synchronized(lifecycleLock) {
                    if (!nativeGate.permitsStart() || !stopping || lifecycleGeneration != disconnectGeneration) {
                        return@withContext
                    }
                    stopping = false
                    _serviceStatus.value = nativeGate.settledStatus(cleanupInProgress || processCleanupJob?.isCompleted == false)
                }
                // An ignored start request can still change the Android start ID.
                finishIfIdle()
            }
        }
    }

    /** The watchdog is independent of the blocked native worker. It cannot safely
     * kill it, so disable all process-local starts and expose an explicit unknown
     * protection state. Only a genuine process restart can clear this latch.
     */
    private fun quarantineNative() {
        synchronized(lifecycleLock) {
            if (!nativeGate.quarantine()) return
            stopping = true
            pendingConnections.evictAll()
            _connectedProfile.value = null
            _connectedTarget.value = null
            _serviceStatus.value = ConnectionStatus.NATIVE_FAILED
            // Terminal state is already visible even if durable disarm cannot be saved.
            if (!runCatching {
                    endRecovery()
                    VpnRuntimeSettings.persistNativeDisarm(this, wifiGate.snapshot())
                }.getOrDefault(false)) {
                Log.e(TAG, "Could not persist native failure disarm")
            }
            automationFailure(this, "NATIVE_STATE_UNKNOWN", false)
        }
        Log.e(TAG, "Native lifecycle could not be verified; process quarantined")
        updateNotification("VPN state unknown; force stop JustinVPN in Android settings")
    }

    /**
     * Requests a single ordered cleanup.  The generation is invalidated before
     * any wait, so no stale probe can publish CONNECTED. Cancel the HTTPS
     * call promptly, then wait for native startup before stopping the core.
     *
     * Cleanup is intentionally owned by cleanupScope: cancelling serviceScope
     * must not cancel this finalization while native startup is in flight.
     */
    private fun cleanupVpnResources(expectedGeneration: Long? = null): Deferred<Unit>? {
        val cleanup: Deferred<Unit>
        synchronized(lifecycleLock) {
            if (expectedGeneration != null && expectedGeneration != lifecycleGeneration) {
                return cleanupJob?.takeIf { cleanupInProgress }
            }
            if (cleanupInProgress) {
                return cleanupJob
            }
            lifecycleGeneration += 1L
            reservedConnectGeneration = null
            _diagnosticsSession.value?.close()
            _diagnosticsSession.value = null
            _connectedProfile.value = null
            _connectedTarget.value = null

            val previousController = coreController
            val previousInterface = vpnInterface
            val previousStartup = vpnJob
            val previousProbe = activeConnectivityProbe
            if (previousController == null && previousInterface == null &&
                previousStartup?.isCompleted != false && previousProbe?.isCompleted != false) {
                return null
            }
            cleanupInProgress = true
            // A health failure or native shutdown must not leave the UI claiming protection.
            if (_serviceStatus.value == ConnectionStatus.CONNECTED && nativeGate.permitsStart()) {
                _serviceStatus.value = ConnectionStatus.DISCONNECTING
                updateNotification("Disconnecting; awaiting native cleanup")
            }
            coreController = null
            coreCallbackHandler = null
            vpnInterface = null

            cleanup = cleanupScope.async(start = CoroutineStart.LAZY) {
                try {
                    val released = OrderedTunnelShutdown.release(previousStartup, previousProbe,
                        previousController?.let { controller -> { controller.getIsRunning() } },
                        stop = { previousController?.stopLoop() },
                        close = { previousInterface?.close() })
                    if (!released) {
                        retainedNativeResources = previousController to previousInterface
                        quarantineNative()
                    }
                } catch (failure: Throwable) {
                    // A linkage error or abnormal cleanup exit is not proof of shutdown.
                    retainedNativeResources = previousController to previousInterface
                    quarantineNative()
                    Log.e(TAG, "Ordered native cleanup failed; reason=${SafeDiagnostics.failureReason(failure)}")
                } finally {
                    synchronized(lifecycleLock) {
                        cleanupInProgress = false
                        cleanupJob = null
                    }
                }
            }
            cleanupJob = cleanup
            processCleanupJob = cleanup
        }
        cleanup.invokeOnCompletion { error ->
            if (error != null) quarantineNative()
        }
        cleanup.start()
        cleanupScope.launch {
            // Waiting has a deadline, not the cleanup task itself. A late return
            // may finish shutdown, but never rearm this process after quarantine.
            if (!nativeGate.observeCleanup(cleanup)) synchronized(lifecycleLock) {
                if (processCleanupJob === cleanup && !cleanup.isCompleted) quarantineNative()
            }
        }
        return cleanup
    }

    override fun onRevoke() {
        Log.w(TAG, "VPN permission revoked by the system")
        revoked = true
        pendingConnections.evictAll()
        automationFailure(this, "VPN_PERMISSION")
        val settings = VpnRuntimeSettings.load(this)
        VpnRuntimeSettings.save(this, settings.copy(autoWifi = false))
        disconnectVpn(manual = false)
        super.onRevoke()
    }

    override fun onDestroy() {
        Log.d(TAG, "Service destroyed")
        if (networkCallbackRegistered) {
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback) }
        }
        // Keep ownership, generation invalidation and cleanup reservation atomic.
        // Old service destruction may overlap Android creating/destroying a replacement.
        val retirement = synchronized(lifecycleLock) {
            stopping = true
            lifecycleGeneration += 1L
            val owner = runningService === this
            if (owner) {
                runningService = null
                _waiting.value = false
                _systemVpnState.value = SystemVpnState()
            }
            activeRequest = null
            smartConnectJob?.cancel()
            smartConnectJob = null
            vpnJob?.cancel()
            val ticket = if (owner) nativeGate.beginDestroy() else null
            if (ticket != null) {
                _serviceStatus.value = if (nativeGate.permitsStart()) ConnectionStatus.DISCONNECTING else ConnectionStatus.NATIVE_FAILED
                _connectedProfile.value = null
                _connectedTarget.value = null
                ticket to cleanupVpnResources()
            } else null
        }
        serviceScope.cancel()
        if (retirement != null) {
            val (ticket, finished) = retirement
            if (nativeGate.permitsStart()) updateNotification("Disconnecting; awaiting native cleanup")
            // Android may remove its own foreground notification when destroying this
            // service. The application cannot assert that native shutdown is complete.
            // Keep the UI state truthful; only the ticket-owning cleanup can publish completion.
            cleanupScope.launch {
                finished?.join()
                if (finished?.isCancelled == true) quarantineNative()
                withContext(Dispatchers.Main.immediate) {
                    val released = synchronized(lifecycleLock) {
                        val status = nativeGate.finishDestroy(ticket, finished)
                        if (status != null) {
                            _serviceStatus.value = status
                            if (runningService == null && status == ConnectionStatus.DISCONNECTED) {
                                runCatching { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID) }
                            }
                        }
                        status != null
                    }
                    // Release waiters only after publishing status. A Main.immediate
                    // waiter may otherwise reenter onStartCommand before this transition.
                    if (released) ticket.completed.complete(Unit)
                }
                cleanupScope.cancel()
            }
        } else {
            // A replacement service with no core can be destroyed while the original
            // cleanup is pending. Do not alter the original ticket or global state.
            cleanupScope.cancel()
        }
        Seq.setContext(applicationContext)
        super.onDestroy()
    }

    private fun startForegroundCompat(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                id,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(id, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "VPN Connection Status",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Displays the active VPN tunnel and Xray lifecycle status"
                setShowBadge(false)
            }

            val manager =
                getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(contentText: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("JustinVPN")
            .setContentText(contentText)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setContentTitle("JustinVPN")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setOngoing(true)
                .build())
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (_waiting.value) {
            val cancel = PendingIntent.getService(this, 1, Intent(this, SimpleVpnService::class.java).setAction(ACTION_DISCONNECT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel reconnect", cancel)
        }
        return builder.build()
    }

    private fun updateNotification(contentText: String) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, createNotification(contentText))
        } catch (_: RuntimeException) {
            // Notification failures cannot interrupt reservation of ordered native cleanup.
            Log.w(TAG, "VPN notification unavailable")
        }
    }
}
