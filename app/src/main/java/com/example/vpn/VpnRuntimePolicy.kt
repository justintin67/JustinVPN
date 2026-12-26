package com.example.vpn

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
