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
    val scanOnLaunch: Boolean = true,
    val connectOnLaunch: Boolean = true,
    val reconnect: Boolean = true,
    val options: VpnRuntimeOptions = VpnRuntimeOptions()
)

/** Manual disconnect suppresses the Wi-Fi networks that were present at that moment. */
internal class WifiAutoConnectGate(pausedNetworks: Set<String> = emptySet()) {
    private var paused = pausedNetworks.toSet()
    @Synchronized fun pause(networks: Set<String>) { paused = networks.toSet() }
    @Synchronized fun update(networks: Set<String>, eligibleNetworks: Set<String> = networks): Boolean {
        paused = paused.intersect(networks)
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
