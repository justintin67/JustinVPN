package com.example.vpn

import android.content.Context
import android.os.SystemClock
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

internal class JustinAccountError(val status: Int, val suspended: Boolean = false) :
    IOException("Account request failed: HTTP $status")

private class ChangedAccount : IOException()
private class InvalidAccountPayload : IOException()

internal object JustinAccountApi {
    private val base = BuildConfig.JUSTIN_ACCOUNT_API.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }
    val available: Boolean get() = base != null
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    fun request(path: String, token: String? = null, json: JSONObject? = null, limit: Long = 32_768): String {
        val origin = checkNotNull(base)
        val url = origin.newBuilder().addPathSegments("api/v1/$path").build()
        val request = Request.Builder().url(url).header("Cache-Control", "no-store").apply {
            if (token != null) header("Authorization", "Bearer $token")
            if (json != null) post(json.toString().toRequestBody("application/json".toMediaType()))
        }.build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw JustinAccountError(response.code,
                token != null && GrantRetentionPolicy.isSuspended(response.code, response.header("X-JustinVPN-Device-Status")))
            val source = checkNotNull(response.body).source()
            if (source.request(limit + 1)) throw InvalidAccountPayload()
            source.readUtf8()
        }
    }
}

/** One account supervisor per application process, including when its VPN service is in the foreground. */
internal object JustinAccount {
    private const val CHECK_MS = 60_000L
    private const val MAX_LEASE_MS = 180_000L
    private val idPattern = Regex("[0-9a-f]{32}")
    private val tokenPattern = Regex("[0-9a-f]{64}")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val _access = MutableStateFlow(JustinAccess())
    val access = _access.asStateFlow()
    private val _notification = MutableStateFlow(false)
    val notification = _notification.asStateFlow()
    private val _deviceTrialUsed = MutableStateFlow(false)
    val deviceTrialUsed = _deviceTrialUsed.asStateFlow()
    private var context: Context? = null
    @Volatile private var token: String? = null
    private var rememberedDevice: String? = null
    private var dismissedExpiry: Long = 0
    private var persistedDenied = false
    private var persistedExpiry: Long = 0
    private var expiryElapsed = 0L
    private var expiryJob: Job? = null

    private val initialized = kotlinx.coroutines.CompletableDeferred<Unit>()
    @Synchronized fun start(context: Context) {
        ManagedFeedAuthority.initialize(context.applicationContext)
        if (this.context != null) return
        this.context = context.applicationContext
        _deviceTrialUsed.value = context.getSharedPreferences(DeviceTrialHistory.PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(DeviceTrialHistory.USED, false)
        if (!JustinAccountApi.available) { initialized.complete(Unit); return }
        scope.launch {
            mutex.withLock {
                val saved = withContext(Dispatchers.IO) {
                    readIfAvailable { accountFile().read()?.let { JSONObject(it.toString(Charsets.UTF_8)) } }
                }
                if (saved != null) {
                    token = saved.optString("token").takeIf(tokenPattern::matches)
                    rememberedDevice = saved.optString("deviceId").takeIf(idPattern::matches)
                    persistedExpiry = saved.optLong("expiry")
                    dismissedExpiry = saved.optLong("dismissedExpiry")
                    persistedDenied = saved.optBoolean("denied")
                    _access.value = JustinAccess(denied = persistedDenied, deviceId = rememberedDevice, expiry = persistedExpiry,
                        requiresVerification = rememberedDevice != null && !persistedDenied)
                }
                if (persistedDenied) rememberedDevice?.let {
                    context.getSharedPreferences("justinvpn_runtime_v1", Context.MODE_PRIVATE)
                        .edit().putBoolean("managed_cache_require_binding", true).apply()
                    purgeGrantRecords(it, binding(), allManaged = true)
                }
                if (token == null) {
                    token = withContext(Dispatchers.IO) {
                        readIfAvailable { pendingFile().read()?.toString(Charsets.US_ASCII)?.takeIf(tokenPattern::matches) }
                    }
                }
            }
            initialized.complete(Unit)
            while (true) {
                checkStatus()
                delay(CHECK_MS)
            }
        }
    }

    fun checkNow() {
        scope.launch { checkStatus() }
    }

    suspend fun refresh(): Boolean = withContext(Dispatchers.Main.immediate) {
        initialized.await()
        checkStatus()
    }

    // A token change invalidates all old managed automatic intents, even on the same handset.
    private fun invalidatePreviousGrant() {
        if (context?.getSharedPreferences("justinvpn_runtime_v1", Context.MODE_PRIVATE)
                ?.edit()?.putString("session_epoch", java.util.UUID.randomUUID().toString())
                ?.putBoolean("managed_cache_require_binding", true)?.commit() == false) {
            android.util.Log.w("JustinAccount", "Managed grant retirement persistence pending")
        }
    }
    fun binding(): String? {
        val state = access.value
        val owner = state.deviceId ?: return null
        val credential = token ?: return null
        val epoch = context?.getSharedPreferences("justinvpn_runtime_v1", Context.MODE_PRIVATE)?.getString("session_epoch", "").orEmpty()
        return SmartConnectProfileKey.hashFields(listOf("resume-v1", owner, credential, epoch))
    }

    fun credential(deviceId: String): String? = token.takeIf { access.value.deviceId == deviceId }

    fun legacyCacheAllowed(): Boolean =
        context?.getSharedPreferences("justinvpn_runtime_v1", Context.MODE_PRIVATE)
            ?.getBoolean("managed_cache_require_binding", false) == false

    suspend fun activate(code: String) = mutex.withLock {
        val app = checkNotNull(context)
        withContext(Dispatchers.IO) {
            if (!AddressCatalogDevice.supported) error("Unsupported device")
            val pending = pendingFile()
            val newToken = pending.read()?.toString(Charsets.US_ASCII)?.takeIf(tokenPattern::matches)
                ?.takeIf { it != token } ?: newToken().also { pending.write(it.toByteArray(Charsets.US_ASCII)) }
            val enrollment = JSONObject().put("code", code.trim())
                .put("devicePublicKey", AddressCatalogDevice.publicPem(app))
                .put("deviceToken", newToken)
            val response = JSONObject(JustinAccountApi.request("auth/login-by-code", json = enrollment))
            require(response.getString("token") == newToken)
            val deviceId = response.getString("deviceId")
            require(idPattern.matches(deviceId))
            val expiry = response.getLong("expireDateTimestamp")
            Activation(newToken, deviceId, expiry)
        }.let { activation ->
            val previousOwner = rememberedDevice
            val previousBinding = binding()
            if (previousOwner != null) {
                // Invalidate old memory and delayed writes BEFORE deleting old records or installing the new session.
                invalidatePreviousGrant()
                _access.value = _access.value.copy(active = false, denied = true)
                purgeGrantRecords(previousOwner, previousBinding, allManaged = true)
            }
            if (previousOwner != activation.id) dismissedExpiry = 0
            withContext(Dispatchers.IO) {
                writeSession(activation.token, activation.id, activation.expiry, dismissedExpiry, false)
                pendingFile().delete()
            }
            persistedDenied = false
            expiryElapsed = 0L
            token = activation.token
            rememberedDevice = activation.id
            persistedExpiry = activation.expiry
            _access.value = JustinAccess(deviceId = activation.id, expiry = activation.expiry,
                requiresVerification = true)
            fetchStatus()
        }
    }

    fun dismissNotification() {
        _notification.value = false
        dismissedExpiry = persistedExpiry
        scope.launch {
            mutex.withLock {
                val saved = token ?: return@withLock
                readIfAvailable { withContext(Dispatchers.IO) { writeSession(saved, rememberedDevice, persistedExpiry, dismissedExpiry) } }
            }
        }
    }

    private suspend fun checkStatus() = mutex.withLock {
        if (token == null) return@withLock false
        fetchStatus()
    }

    private suspend fun fetchStatus(): Boolean {
        val current = token ?: return false
        val start = SystemClock.elapsedRealtime()
        try {
            val data = withContext(Dispatchers.IO) {
                JSONObject(JustinAccountApi.request("subscription/status", current))
            }
            // Reject incomplete/ill-typed snapshots before changing the session or purging anything.
            val status = VerifiedStatus.parse(data)
            val device = status.device
            if (ConnectionPolicy.changedAccount(rememberedDevice, device)) throw ChangedAccount()
            val expiry = status.expiry
            val remaining = status.remainingMs
            val active = status.active
            val previousBinding = binding()
            if (!active) {
                if (!persistedDenied) invalidatePreviousGrant()
                _access.value = JustinAccess(deviceId = device, expiry = expiry,
                    expired = remaining == 0L, denied = true)
            }
            expiryElapsed = start + remaining
            if (persistedExpiry != expiry || rememberedDevice != device || persistedDenied != !active) {
                persistedDenied = !active
                readIfAvailable {
                    withContext(Dispatchers.IO) {
                        writeSession(current, device, expiry, dismissedExpiry)
                        pendingFile().delete()
                    }
                }
                rememberedDevice = device
                persistedExpiry = expiry
            }
            if (!active) purgeGrantRecords(device, previousBinding, allManaged = true)
            val facts = AccountStatusDetails.fromJson(data)
            if (DeviceTrialHistory.rememberUsed(_deviceTrialUsed.value, facts)) {
                // Separate from the token; retry persistence after a transient storage failure.
                _deviceTrialUsed.value = true
                withContext(Dispatchers.IO) {
                    val history = checkNotNull(context).getSharedPreferences(DeviceTrialHistory.PREFERENCES, Context.MODE_PRIVATE)
                    if (!history.getBoolean(DeviceTrialHistory.USED, false) &&
                        !history.edit().putBoolean(DeviceTrialHistory.USED, true).commit()) {
                        android.util.Log.w("JustinAccount", "Device trial history persistence pending")
                    }
                }
            }
            _access.value = JustinAccess(
                deviceId = rememberedDevice,
                expiry = expiry,
                plan = data.optString("planName"),
                denied = !active,
                active = active,
                subscriptionDeadline = expiryElapsed,
                deadline = if (active) minOf(expiryElapsed, start + MAX_LEASE_MS) else 0,
                expired = remaining == 0L,
                details = facts,
            )
            updateTime()
            scheduleExpiry()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = if (e is JustinAccountError) "HTTP_${e.status}" else SafeDiagnostics.failureReason(e)
            android.util.Log.w("JustinAccount", "Status refresh failed; reason=$reason")
            if (e is JustinAccountError && e.suspended) {
                suspendCurrentDevice(current)
            } else if (e is ChangedAccount || (e is JustinAccountError && ConnectionPolicy.failure(e.status))) {
                val previousOwner = rememberedDevice
                val previousBinding = binding()
                invalidatePreviousGrant()
                token = null
                persistedDenied = true
                _access.value = JustinAccess()
                rememberedDevice = null
                persistedExpiry = 0L
                dismissedExpiry = 0L
                expiryElapsed = 0L
                _notification.value = false
                previousOwner?.let { purgeGrantRecords(it, previousBinding, allManaged = true) }
                readIfAvailable { withContext(NonCancellable + Dispatchers.IO) {
                    accountFile().write("{}".toByteArray())
                    // Do not discard a distinct pending enrollment from a transient login attempt.
                    val pending = pendingFile()
                    if (pending.read()?.toString(Charsets.US_ASCII) == current) pending.delete()
                } }
            } else {
                _access.value = _access.value.afterVerificationFailure(
                    offline = e is IOException && e !is InvalidAccountPayload && e !is JustinAccountError && e !is javax.net.ssl.SSLException
                )
            }
            updateTime()
            return false
        }
    }

    /** A first-party subscription/catalog request can report suspension before the status poll.
     * Ignore replies for an enrollment which has changed while its HTTP request was in flight. */
    suspend fun noteSuspension(device: String, expectedBinding: String, e: JustinAccountError) {
        if (!e.suspended) return
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            mutex.withLock {
                if (access.value.deviceId != device || binding() != expectedBinding) return@withLock
                token?.let { suspendCurrentDevice(it) }
            }
        }
    }

    /** Caller owns mutex. Keep enrollment for an eventual authorized restoration, not its VPN credentials. */
    private suspend fun suspendCurrentDevice(current: String) {
        val previousBinding = binding()
        if (!persistedDenied) invalidatePreviousGrant()
        persistedDenied = true
        _access.value = _access.value.copy(active = false, deadline = 0, denied = true,
            requiresVerification = false, verificationOffline = false)
        // The rotated binding must not inherit the implicit legacy proof after a status-only unlock.
        withContext(NonCancellable + Dispatchers.IO) {
            binding()?.let { if (!ManagedFeedAuthority.requireFresh(it))
                android.util.Log.w("JustinAccount", "Feed suspension persistence pending") }
        }
        readIfAvailable { withContext(NonCancellable + Dispatchers.IO) {
            writeSession(current, rememberedDevice, persistedExpiry, dismissedExpiry, true)
        } }
        rememberedDevice?.let { purgeGrantRecords(it, previousBinding, allManaged = true) }
    }

    private suspend fun updateTime() {
        val state = _access.value
        val now = SystemClock.elapsedRealtime()
        val expired = state.expired || (expiryElapsed > 0 && now >= expiryElapsed) ||
            (expiryElapsed == 0L && state.expiry > 0 && System.currentTimeMillis() / 1000 >= state.expiry)
        if (expired || state.active && now >= state.deadline) {
            // The local wall clock alone is not authoritative. Do not erase recoverable
            // credentials until a validated server lease actually expires.
            val retire = expired && !state.expired && expiryElapsed > 0L && now >= expiryElapsed
            val previousBinding = if (retire) binding() else null
            if (retire) {
                invalidatePreviousGrant()
                persistedDenied = true
            }
            val expiry = state.expiry.takeIf { it > 0 } ?: persistedExpiry
            _access.value = state.afterTimeUpdate(now, expired).copy(expiry = expiry, denied = state.denied || retire)
            if (retire) {
                token?.let { saved -> readIfAvailable { withContext(Dispatchers.IO) {
                    writeSession(saved, rememberedDevice, persistedExpiry, dismissedExpiry, true)
                } } }
                rememberedDevice?.let { purgeGrantRecords(it, previousBinding, allManaged = true) }
            }
            if (expired && expiry > dismissedExpiry) _notification.value = true
        } else if (state.active) {
            _notification.value = false
        }
    }

    private fun scheduleExpiry() {
        expiryJob?.cancel()
        expiryJob = scope.launch {
            val access = _access.value
            if (access.active) {
                delay((access.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                mutex.withLock { updateTime() }
            }
            if (!_access.value.expired && expiryElapsed > 0) {
                delay((expiryElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                mutex.withLock { updateTime() }
            }
        }
    }

    /** Invoked by the serialized, authoritative feed denial operation. Keep its account binding intact. */
    suspend fun purgeRetainedGrant(device: String, previousBinding: String?) {
        purgeGrantRecords(device, previousBinding, onlyCurrentBinding = true)
    }

    private suspend fun purgeGrantRecords(device: String, previousBinding: String?, allManaged: Boolean = false,
                                          onlyCurrentBinding: Boolean = false) =
        withContext(NonCancellable + Dispatchers.IO) {
            val app = checkNotNull(context)
            GrantRetentionPolicy.serialized {
                if (onlyCurrentBinding && (binding() != previousBinding || access.value.deviceId != device)) return@serialized
                // Separate actions: a damaged record must not prevent cleaning unrelated records.
                fun clean(action: () -> Unit) {
                    try { action() } catch (_: Exception) {
                        android.util.Log.w("JustinAccount", "Retired managed record cleanup pending")
                    }
                }
                clean { ManagedProfileCache(app).purgeOwner(device) }
                clean { AddressCatalogStore.purgeOwner(app, device) }
                clean {
                    if (VpnResumeStore(app).clearManagedBinding(previousBinding, allManaged))
                        VpnRuntimeSettings.setResumeRequested(app, false)
                }
                clean { VpnResumeStore(app, wifi = true).clearManagedBinding(previousBinding, allManaged) }
            }
        }

    private inline fun <T> readIfAvailable(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun newToken(): String = ByteArray(32).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private fun writeSession(value: String, device: String?, expiry: Long, dismissed: Long, denied: Boolean = persistedDenied) {
        val data = JSONObject().put("token", value).put("deviceId", device).put("expiry", expiry)
            .put("dismissedExpiry", dismissed).put("denied", denied)
        accountFile().write(data.toString().toByteArray(Charsets.UTF_8))
    }

    private fun accountFile() = EncryptedSubscriptionFile(checkNotNull(context), "account-v1", "justinvpn.account", 8192)
    private fun pendingFile() = EncryptedSubscriptionFile(checkNotNull(context), "account-pending-v1", "justinvpn.account.pending", 1024)

    private class Activation(val token: String, val id: String, val expiry: Long)
}

internal class ManagedProfileCache(context: Context) {
    private val file = EncryptedSubscriptionFile(context, "account-profiles-v1", "justinvpn.account.profiles", 2 * 1024 * 1024)

    fun load(device: String, proof: String): List<VlessRealityProfile> = GrantRetentionPolicy.serialized {
        val data = file.read()?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: return@serialized emptyList()
        if (data.getString("deviceId") != device ||
            !GrantRetentionPolicy.cachedGrantMatches(
                data.optString("grantBinding", "").ifBlank { null },
                data.optString("feedProof", ManagedFeedAuthority.LEGACY),
                JustinAccount.binding(), proof, JustinAccount.legacyCacheAllowed())) return@serialized emptyList()
        val profiles = data.getJSONArray("profiles")
        List(profiles.length()) { VlessRealityProfileJson.decode(profiles.getString(it)) }
            .filter(VlessProfileValidator::isValid)
    }

    fun save(device: String, profiles: List<VlessRealityProfile>, binding: String, proof: String) {
        val data = JSONObject().put("deviceId", device).put("feedProof", proof).put("grantBinding", binding)
            .put("profiles", org.json.JSONArray(profiles.map(VlessRealityProfileJson::encode)))
        check(GrantRetentionPolicy.writeIfCurrent(
            { JustinAccount.access.value.deviceId == device && JustinAccount.access.value.permits() &&
                JustinAccount.binding() == binding && ManagedFeedAuthority.permits(binding, proof) }
        ) { file.write(data.toString().toByteArray(Charsets.UTF_8)) }) { "Managed grant changed" }
    }

    fun purgeOwner(device: String) = GrantRetentionPolicy.serialized {
        val data = file.read()?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: return@serialized
        if (data.getString("deviceId") == device) {
            file.delete()
            check(file.read() == null) { "Profile cleanup pending" }
        }
    }
}
