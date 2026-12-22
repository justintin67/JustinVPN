package com.example.vpn

/** Process-local failure cooldown. An unavailable profile is demoted, never removed. */
internal class SmartConnectFailureHistory(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val cooldownMillis: Long = 120_000L
) {
    private val retryAfter = mutableMapOf<String, Long>()

    init {
        require(cooldownMillis > 0L)
    }

    @Synchronized
    fun markFailed(profile: VlessRealityProfile) {
        retryAfter[SmartConnectProfileKey.of(profile)] = nowMillis() + cooldownMillis
    }

    @Synchronized
    fun markSucceeded(profile: VlessRealityProfile) {
        retryAfter.remove(SmartConnectProfileKey.of(profile))
    }

    @Synchronized
    fun coolingDownKeys(): Set<String> {
        val now = nowMillis()
        retryAfter.entries.removeAll { (_, until) -> until <= now }
        return retryAfter.keys.toSet()
    }
}
