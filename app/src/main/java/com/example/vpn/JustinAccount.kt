package com.example.vpn

import android.content.Context
import android.os.SystemClock
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

internal class JustinAccountError(val status: Int) : IOException("Account request failed: HTTP $status")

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
            if (!response.isSuccessful) throw JustinAccountError(response.code)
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
        context?.getSharedPreferences("justinvpn_runtime_v1", Context.MODE_PRIVATE)
            ?.edit()?.putString("session_epoch", java.util.UUID.randomUUID().toString())?.apply()
    }
    fun binding(): String? {
        val state = access.value
        val owner = state.deviceId ?: return null
        val credential = token ?: return null
        val epoch = context?.getSharedPreferences("justinvpn_runtime_v1", Context.MODE_PRIVATE)?.getString("session_epoch", "").orEmpty()
        return SmartConnectProfileKey.hashFields(listOf("resume-v1", owner, credential, epoch))
    }

    fun credential(deviceId: String): String? = token.takeIf { access.value.deviceId == deviceId }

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
            writeSession(newToken, deviceId, expiry, if (rememberedDevice == deviceId) dismissedExpiry else 0, false)
            pending.delete()
            Activation(newToken, deviceId, expiry)
        }.let { activation ->
            if (rememberedDevice != activation.id) dismissedExpiry = 0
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
            val device = data.getString("deviceId")
            require(idPattern.matches(device))
            if (ConnectionPolicy.changedAccount(rememberedDevice, device)) throw ChangedAccount()
            val expiry = data.getLong("expireDateTimestamp")
            val remaining = (expiry - data.getLong("serverTime")).coerceIn(0L, 10L * 365 * 86400) * 1000
            val active = data.getBoolean("isActive") && remaining > 0
            if (!active && !persistedDenied) invalidatePreviousGrant()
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
            if (!active) {
                _access.value = JustinAccess(deviceId = device, expiry = expiry,
                    expired = remaining == 0L, denied = true)
            }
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
            if (e is ChangedAccount || (e is JustinAccountError && ConnectionPolicy.failure(e.status))) {
                invalidatePreviousGrant()
                token = null
                persistedDenied = true
                if (rememberedDevice != null) {
                    _access.value = JustinAccess()
                    rememberedDevice = null
                    persistedExpiry = 0L
                    dismissedExpiry = 0L
                    expiryElapsed = 0L
                    readIfAvailable { withContext(Dispatchers.IO) { accountFile().write("{}".toByteArray()) } }
                    _access.value = JustinAccess()
                    _notification.value = false
                }
            } else {
                _access.value = _access.value.afterVerificationFailure(
                    offline = e is IOException && e !is InvalidAccountPayload && e !is JustinAccountError && e !is javax.net.ssl.SSLException
                )
            }
            updateTime()
            return false
        }
    }

    private fun updateTime() {
        val state = _access.value
        val now = SystemClock.elapsedRealtime()
        val expired = state.expired || (expiryElapsed > 0 && now >= expiryElapsed) ||
            (expiryElapsed == 0L && state.expiry > 0 && System.currentTimeMillis() / 1000 >= state.expiry)
        if (expired || state.active && now >= state.deadline) {
            if (expired && !state.expired) invalidatePreviousGrant()
            val expiry = state.expiry.takeIf { it > 0 } ?: persistedExpiry
            _access.value = state.afterTimeUpdate(now, expired).copy(expiry = expiry)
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
                updateTime()
            }
            if (!_access.value.expired && expiryElapsed > 0) {
                delay((expiryElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                updateTime()
            }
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

    fun load(device: String): List<VlessRealityProfile> {
        val data = file.read()?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: return emptyList()
        if (data.getString("deviceId") != device) return emptyList()
        val profiles = data.getJSONArray("profiles")
        return List(profiles.length()) { VlessRealityProfileJson.decode(profiles.getString(it)) }
            .filter(VlessProfileValidator::isValid)
    }

    fun save(device: String, profiles: List<VlessRealityProfile>) {
        val data = JSONObject().put("deviceId", device).put("profiles", org.json.JSONArray(profiles.map(VlessRealityProfileJson::encode)))
        file.write(data.toString().toByteArray(Charsets.UTF_8))
    }
}
