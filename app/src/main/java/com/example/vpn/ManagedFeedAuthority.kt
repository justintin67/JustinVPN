package com.example.vpn

import android.content.Context
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Scope is the authenticated account/session binding, not a mutable display name or feed URL.
 * Store only the hash binding and an opaque generation; never the token, URI or device ID. */
internal class ManagedFeedGate(
    private val read: (String) -> String?,
    private val write: (String, String) -> Boolean,
    private val generation: () -> String = { UUID.randomUUID().toString() },
) {
    companion object { const val LEGACY = "v1"; private const val DENIED = "denied" }
    private val memory = mutableMapOf<String, String>()
    private val serial = Mutex()
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    @Synchronized fun proof(binding: String?): String? {
        if (binding == null) return null
        val value = memory[binding] ?: try { read(binding) ?: LEGACY } catch (_: Exception) { DENIED }
        return value.takeUnless { it == DENIED }
    }

    @Synchronized private fun record(binding: String, value: String): Boolean {
        // Revoke immediately even if the device reports a storage error. Only a durably
        // persisted NEW grant may unblock the client or authorize replacement cache data.
        if (value == DENIED) memory[binding] = DENIED
        val saved = try { write(binding, value) } catch (_: Exception) { false }
        if (saved) memory[binding] = value
        revision.value++
        return saved
    }

    // Suspension may be learned independently from a status or catalog call.
    // Invalidate any full download which started before that decision.
    fun requireFresh(binding: String): Boolean = record(binding, DENIED)

    @Synchronized private fun grantIfCurrent(binding: String, epoch: Long, current: () -> Boolean): Boolean {
        if (revision.value != epoch || !current()) return false
        return record(binding, generation())
    }

    suspend fun refresh(binding: String, current: () -> Boolean,
        purged: suspend () -> Unit, sameSession: () -> Boolean = current,
        fetch: suspend () -> SubscriptionParseResult): Pair<SubscriptionParseResult, String?> =
        serial.withLock {
            if (!current()) throw IOException("Managed account changed")
            val epoch = revision.value
            val result = try { fetch() } catch (e: SubscriptionHttpException) {
                if (e.hwidFailure in setOf(SubscriptionHwidFailure.BLOCKED, SubscriptionHwidFailure.LIMIT) && sameSession()) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        record(binding, DENIED)
                        purged() // retry an interrupted or previously failed owner-specific cleanup
                    }
                }
                throw e
            }
            if (!current()) throw IOException("Managed account changed")
            if (proof(binding) == null && result.confirmedOrigin && result.isComplete && result.profiles.isNotEmpty() &&
                result.profiles.all { VlessProfileValidator.isValid(it) && !it.policyConflict } &&
                result.permitsManagedStartup(false, SubscriptionRefreshPolicy.reconcile(emptyList(), result))) {
                if (!withContext(Dispatchers.IO) { grantIfCurrent(binding, epoch, current) }) throw IOException("Managed authorization unavailable")
            }
            result to proof(binding)
        }
}

internal object ManagedFeedAuthority {
    const val LEGACY = ManagedFeedGate.LEGACY
    @Volatile private var real: ManagedFeedGate? = null
    @Synchronized fun initialize(context: Context) {
        if (real != null) return
        val prefs = context.getSharedPreferences("justin_managed_feed_access_v1", Context.MODE_PRIVATE)
        real = ManagedFeedGate({ key -> prefs.getString(key, null) },
            { key, value -> prefs.edit().putString(key, value).commit() })
    }
    fun requireFresh(binding: String) = checkNotNull(real).requireFresh(binding)
    fun proof(binding: String?) = real?.proof(binding)
    fun permits(binding: String?, proof: String?) = proof != null && proof == this.proof(binding)
    val changes get() = checkNotNull(real).changes
    suspend fun refresh(binding: String, current: () -> Boolean, purged: suspend () -> Unit,
        sameSession: () -> Boolean = current, fetch: suspend () -> SubscriptionParseResult) =
        checkNotNull(real).refresh(binding, current, purged, sameSession, fetch)
}

/** A per-source child, not the whole mixed scan. Denial cancels its in-flight request.
 * The caller also checks the immutable captured grant immediately before each IPC and publication. */
internal suspend fun <T> probeWhileAuthorized(
    authorized: () -> Boolean,
    changes: kotlinx.coroutines.flow.Flow<Unit>,
    work: suspend () -> T
): T? = kotlinx.coroutines.coroutineScope {
    if (!authorized()) return@coroutineScope null
    val cancelledForGrant = java.util.concurrent.atomic.AtomicBoolean(false)
    val worker = async(start = kotlinx.coroutines.CoroutineStart.LAZY) { if (authorized()) work() else null }
    val watcher = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        changes.collect {
            if (!authorized()) {
                cancelledForGrant.set(true)
                worker.cancel()
            }
        }
    }
    try { worker.await()?.takeIf { authorized() && !cancelledForGrant.get() } }
    catch (e: kotlinx.coroutines.CancellationException) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (cancelledForGrant.get() || !authorized()) null else throw e
    } finally { watcher.cancel() }
}
