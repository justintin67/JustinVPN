package com.example.vpn

/**
 * Sequential Smart Connect candidate queue.
 * This class selects candidates only; it does not start or stop VPN resources.
 */
internal class SmartConnectAttemptQueue(
    profiles: List<VlessRealityProfile>,
    preferredKey: String? = null,
    coolingDownKeys: Set<String> = emptySet(),
    reliabilityScores: Map<String, Int> = emptyMap(),
    measuredDelays: Map<String, Long> = emptyMap(),
    maxCandidates: Int = Int.MAX_VALUE,
    preferLowestDelay: Boolean = false
) {
    private val candidates = SmartConnectProfileOrder.order(
        profiles, preferredKey, coolingDownKeys, reliabilityScores, measuredDelays, preferLowestDelay
    ).take(maxCandidates)
    private var nextIndex = 0
    private var cancelled = false

    @Synchronized
    fun nextCandidate(): VlessRealityProfile? {
        if (cancelled || nextIndex >= candidates.size) return null
        return candidates[nextIndex++]
    }

    @Synchronized
    fun cancel() {
        cancelled = true
    }

    @Synchronized
    fun isCancelled(): Boolean = cancelled

    @Synchronized
    fun hasRemaining(): Boolean = !cancelled && nextIndex < candidates.size
}
