package com.example.vpn

/**
 * Smart Connect weighs reliability before recent measured delay.
 * Recent failures go last, known reliable profiles first, and the last verified
 * success wins ties. With no history, XHTTP comes first in subscription order.
 */
internal object SmartConnectProfileOrder {
    private const val CDN_HOST = "cdn.example.invalid"
    private const val CDN_LABEL = "JustinVPN CDN"

    fun manualOnly(profile: VlessRealityProfile) = profile.policyConflict || isCdnProfile(profile)

    fun isCdnProfile(profile: VlessRealityProfile): Boolean {
        val name = SubscriptionDisplayText.profileName(profile.label)
        if (name.equals(CDN_LABEL, ignoreCase = true) ||
            name.startsWith("$CDN_LABEL ", ignoreCase = true)
        ) return true

        return matchesCdnHost(profile.address) ||
            (profile.security == StreamSecurity.TLS && profile.transport.equals("xhttp", ignoreCase = true) &&
                (matchesCdnHost(profile.serverName) || matchesCdnHost(profile.xhttpHost)))
    }

    private fun matchesCdnHost(host: String): Boolean =
        host.trimEnd('.').equals(CDN_HOST, ignoreCase = true)

    fun order(
        profiles: List<VlessRealityProfile>,
        preferredKey: String? = null,
        coolingDownKeys: Set<String> = emptySet(),
        reliabilityScores: Map<String, Int> = emptyMap(),
        measuredDelays: Map<String, Long> = emptyMap(),
        preferLowestDelay: Boolean = false
    ): List<VlessRealityProfile> = profiles.withIndex()
        .filter { !manualOnly(it.value) && VlessProfileValidator.isValid(it.value) }
        .map { it to SmartConnectProfileKey.of(it.value) }
        .sortedWith(
            compareBy<Pair<IndexedValue<VlessRealityProfile>, String>> { (_, key) ->
                if (key in coolingDownKeys) 1 else 0
            }.thenBy { (_, key) ->
                if (preferLowestDelay) measuredDelays[key] ?: Long.MAX_VALUE else 0L
            }.thenByDescending { (_, key) ->
                reliabilityScores[key] ?: 0
            }.thenBy { (_, key) ->
                measuredDelays[key] ?: Long.MAX_VALUE
            }.thenBy { (_, key) ->
                // Existing last-verified preference is a tie-breaker, not an override
                // for a profile that has since accumulated failures.
                if (key == preferredKey) 0 else 1
            }.thenBy { (entry, _) ->
                if (entry.value.transport.equals("xhttp", ignoreCase = true)) 0 else 1
            }.thenBy { (entry, _) -> entry.index }
        )
        .map { (entry, _) -> entry.value }
}
