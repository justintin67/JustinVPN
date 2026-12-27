package com.example.vpn

import com.example.data.model.ConnectionStatus
import kotlinx.coroutines.Job

/** Executed on the dedicated cleanup scope. Never close the TUN under a blocked worker.
 * A controller returning false is the library's report, not independent evidence of process death. */
internal object OrderedTunnelShutdown {
    suspend fun release(startup: Job?, probe: Job?, running: (() -> Boolean)?,
                        stop: () -> Unit, close: () -> Unit): Boolean {
        probe?.cancel()
        startup?.join()
        probe?.join()
        if (running != null) {
            if (running()) stop()
            if (running()) return false
        }
        close()
        return true
    }
}

/** Access only under the process lifecycle lock. A controller can report startup more than once. */
internal class CoreSignals {
    private var started = false
    private var ended = false
    fun claimStartup(): Boolean {
        if (started || ended) return false
        started = true
        return true
    }
    fun shutdown() { ended = true }
    fun canPublish() = started && !ended
}

internal object MonitorPolicy {
    fun checkHealth(reconnect: Boolean, system: Boolean, online: Boolean) = online && (reconnect || system)
    // Idle Wi-Fi listeners wake from the network callback. Keep short retry pacing while working.
    fun interval(status: ConnectionStatus, want: Boolean, untilRetry: Long = 0L): Long {
        if (status != ConnectionStatus.DISCONNECTED || want) return 1_000L
        return if (untilRetry > 0) minOf(10_000L, untilRetry) else 10_000L
    }
}

/** Small runtime options; no additional native engine or protocol is bundled. */
internal data class VpnRuntimeOptions(val dnsServer: String = "1.1.1.1", val mtu: Int = 1500) {
    init {
        require(dnsServer in DNS_SERVERS)
        require(mtu in MTU_RANGE)
    }
    companion object {
        val DNS_SERVERS = setOf("1.1.1.1", "8.8.8.8", "94.140.14.14", "9.9.9.9")
        val MTU_RANGE = 1280..1500
    }
}

internal data class VpnRuntimePreferences(
    val autoWifi: Boolean = false,
    val scanOnLaunch: Boolean = false,
    val connectOnLaunch: Boolean = false,
    val reconnect: Boolean = false,
    val options: VpnRuntimeOptions = VpnRuntimeOptions()
)

/** Manual disconnect suppresses the Wi-Fi networks that were present at that moment. */
internal class WifiAutoConnectGate(pausedNetworks: Set<String> = emptySet()) {
    private var paused = pausedNetworks.toSet()
    @Synchronized fun pause(networks: Set<String>) { paused = networks.toSet() }
    @Synchronized fun lost(network: String) { paused = paused - network }
    @Synchronized fun update(networks: Set<String>, eligibleNetworks: Set<String> = networks): Boolean {
        // A partial callback snapshot (e.g. LTE first) cannot prove Wi-Fi loss.
        return (eligibleNetworks.intersect(networks) - paused).isNotEmpty()
    }
    @Synchronized fun snapshot(): Set<String> = paused.toSet()
}

/** A Wi-Fi network gets a finite preparation budget, including failed subscription loads.
 * Reset only after the actual Wi-Fi network epoch changes (not LTE churn or UI refresh).
 */
internal class WifiPreparationBudget {
    enum class Claim { ALLOWED, EXHAUSTED, WAIT }
    private var epoch: Long? = null
    private var attempts = 0
    private var since = 0L
    private var reported = false
    /** Called only by an explicit new Wi-Fi selection, never an automatic UI/boot refresh. */
    fun rearm() { epoch = null }
    fun claim(now: Long, networkEpoch: Long): Claim {
        if (epoch != networkEpoch) {
            epoch = networkEpoch; attempts = 0; since = now; reported = false
        }
        if (attempts < RecoverySession.MAX_RETRIES && now - since < RecoverySession.MAX_WAIT_MS) {
            attempts++
            return Claim.ALLOWED
        }
        if (reported) return Claim.WAIT
        reported = true
        return Claim.EXHAUSTED
    }
}

/** A watchdog cannot interrupt native code. Once shutdown is uncertain, this process
 * may not start another controller or claim the existing TUN is safe to close.
 */
internal class NativeLifecycleGate {
    // The ticket spans Android Service instances; an old owner may finish only its own destruction.
    class DestroyTicket internal constructor() {
        val completed = kotlinx.coroutines.CompletableDeferred<Unit>()
    }
    @Volatile private var destruction: DestroyTicket? = null
    fun pendingDestroy(): DestroyTicket? = destruction
    fun canStartController() = permitsStart() && destruction == null
    @Synchronized fun beginDestroy(): DestroyTicket? {
        if (destruction != null) return null
        return DestroyTicket().also { destruction = it }
    }
    @Synchronized fun finishDestroy(ticket: DestroyTicket, cleanup: kotlinx.coroutines.Job?): com.example.data.model.ConnectionStatus? {
        if (destruction !== ticket || cleanup?.isCompleted == false) return null
        if (cleanup?.isCancelled == true) quarantine()
        destruction = null
        return settledStatus(false)
    }
    fun settledStatus(releasing: Boolean) = when {
        failed -> ConnectionStatus.NATIVE_FAILED
        releasing || pendingDestroy() != null -> ConnectionStatus.DISCONNECTING
        else -> ConnectionStatus.DISCONNECTED
    }
    @Volatile private var failed = false
    fun permitsStart() = !failed
    // Cancel only the bounded observer; never cancel/join the native worker as a child.
    suspend fun observeCleanup(worker: kotlinx.coroutines.Job, timeoutMs: Long = CLEANUP_TIMEOUT_MS): Boolean =
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { worker.join(); true } ?: false
    @Synchronized fun quarantine(): Boolean {
        if (failed) return false
        failed = true
        return true
    }
    companion object {
        const val MANUAL_START_TIMEOUT_MS = 35_000L
        const val CLEANUP_TIMEOUT_MS = 12_000L
    }
}

internal class ReconnectBackoff {
    private var failures = 0
    @Synchronized fun reset() { failures = 0 }
    @Synchronized fun nextDelayMs(): Long = (1_000L shl failures.coerceAtMost(6)).coerceAtMost(60_000L)
        .also { failures = (failures + 1).coerceAtMost(6) }
}

/** Called under the service lifecycle lock. Never combine misses across different networks. */
internal class TunnelHealthWindow {
    private var failedOn: Long? = null
    fun reset() { failedOn = null }
    fun shouldRetry(reachable: Int, networkEpoch: Long, online: Boolean, reconnect: Boolean): Boolean {
        if (reachable != 0 || !online || !reconnect) {
            reset()
            return false
        }
        val retry = failedOn == networkEpoch
        failedOn = if (retry) null else networkEpoch
        return retry
    }
}


/** Owned by lifecycleLock. Initial attempts cannot become recovery before proof of connectivity. */
internal class RecoverySession {
    enum class Phase { IDLE, INITIAL, VERIFIED, RECOVERING, SYSTEM }
    var phase = Phase.IDLE
        private set
    private var retries = 0
    private var wasVerified = false
    private var since: Long? = null
    fun beginInitial() { stop(); phase = Phase.INITIAL }
    fun beginRestored(system: Boolean, verified: Boolean): Boolean {
        stop()
        wasVerified = verified
        phase = if (system) Phase.SYSTEM else if (verified) Phase.VERIFIED else Phase.IDLE
        return phase != Phase.IDLE
    }
    fun verified() { phase = Phase.VERIFIED; wasVerified = true; retries = 0; since = null }
    fun stop() { phase = Phase.IDLE; wasVerified = false; retries = 0; since = null }
    fun canRecover(enabled: Boolean, system: Boolean): Boolean =
        phase != Phase.IDLE && (system || enabled && wasVerified)
    fun waitForRetry(now: Long, enabled: Boolean, system: Boolean): Boolean {
        if (!canRecover(enabled, system)) return false
        if (phase != Phase.RECOVERING && phase != Phase.SYSTEM) {
            phase = Phase.RECOVERING
            since = now
        }
        if (since == null) since = now
        return allowed(now, enabled, system)
    }
    fun allowed(now: Long, enabled: Boolean, system: Boolean): Boolean =
        canRecover(enabled, system) && (system || retries < MAX_RETRIES &&
            (since?.let { now - it < MAX_WAIT_MS } ?: true))
    fun claim(now: Long, enabled: Boolean, system: Boolean): Boolean {
        if (!waitForRetry(now, enabled, system)) return false
        if (!system) retries++
        return true
    }
    companion object {
        const val MAX_RETRIES = 5
        const val MAX_WAIT_MS = 300_000L
    }
}


internal data class RecoveryTicket(val generation: Long, val wifi: Boolean, val epoch: Long) {
    fun current(generation: Long, epoch: Long, stopping: Boolean, revoked: Boolean) =
        this.generation == generation && this.epoch == epoch && !stopping && !revoked
}
