package com.example.vpn

/** A partial document cannot prove deletion. Access revocation remains server-side. */
object SubscriptionRefreshPolicy {
    // Transport identity is stable across renames. Do not let the line order select
    // a country or grant automatic eligibility when the policy metadata disagree.
    private fun merge(a: VlessRealityProfile, b: VlessRealityProfile): VlessRealityProfile {
        val conflict = a.policyConflict || b.policyConflict ||
            SubscriptionDisplayText.managedCountry(a) != SubscriptionDisplayText.managedCountry(b) ||
            SmartConnectProfileOrder.isCdnProfile(a) != SmartConnectProfileOrder.isCdnProfile(b)
        return if (!conflict) a else minOf(a, b, compareBy({ it.address }, { it.label }))
            .copy(label = "⚠ Conflicting labels · manual only", policyConflict = true, managedRegion = null)
    }

    private fun grouped(items: List<VlessRealityProfile>): LinkedHashMap<String, VlessRealityProfile> {
        val result = linkedMapOf<String, VlessRealityProfile>()
        for (item in items) {
            val key = SmartConnectProfileKey.of(item)
            result[key] = result[key]?.let { merge(it, item) } ?: item
        }
        return result
    }

    fun reconcile(
        current: List<VlessRealityProfile>,
        update: SubscriptionParseResult
    ): List<VlessRealityProfile> {
        if (update.profiles.isEmpty()) return current
        val incoming = grouped(update.profiles)
        if (update.isComplete) return incoming.values.toList()
        val old = grouped(current)
        // Partial responses cannot clear a known policy conflict or silently
        // change a retained route's country. A complete refresh can.
        for ((key, profile) in old) {
            incoming[key]?.let { incoming[key] = merge(it, profile) }
        }
        val counts = old.values.groupingBy(::identity).eachCount()
        val replacements = incoming.entries.groupBy { identity(it.value) }
        for ((key, profile) in old) {
            if (key in incoming) continue
            val route = identity(profile)
            val rotated = replacements[route]
            if (counts[route] == 1 && rotated != null) {
                for (entry in rotated) {
                    val candidate = entry.value
                    val policy = merge(candidate, profile)
                    // Retain the new transport material even if its old policy was ambiguous.
                    if (policy.policyConflict) entry.setValue(candidate.copy(
                        label = policy.label, policyConflict = true, managedRegion = null))
                }
                continue
            }
            incoming[key] = profile
        }
        return incoming.values.toList()
    }

    fun sameIdentity(first: VlessRealityProfile, second: VlessRealityProfile): Boolean =
        identity(first) == identity(second)

    internal fun selectionKey(profile: VlessRealityProfile): String =
        SmartConnectProfileKey.hashFields(identity(profile))

    internal fun choiceKey(profile: VlessRealityProfile): String =
        "v2:" + selectionKey(profile) + ":" + SmartConnectProfileKey.of(profile)

    /** Old hashes cannot disambiguate sibling routes. Never use list order to guess. */
    internal fun resolve(profiles: List<VlessRealityProfile>, key: String?): VlessRealityProfile? {
        if (key == null) return null
        if (!key.startsWith("v2:")) return profiles.singleOrNull {
            SmartConnectProfileKey.hashFields(legacy(it)) == key
        }
        val fields = key.split(':')
        if (fields.size != 3 || fields[1].length != 64 || fields[2].length != 64) return null
        val routes = profiles.filter { selectionKey(it) == fields[1] }
        return routes.singleOrNull { SmartConnectProfileKey.of(it) == fields[2] }
            ?: routes.singleOrNull() // unique route after credential rotation
    }

    private fun identity(p: VlessRealityProfile): List<String> {
        val transport = p.transport.lowercase()
        val common = listOf(p.uuid, p.address.lowercase(), p.port.toString(), transport,
            p.protocol.name, p.security.name, p.serverName, p.flow, p.fingerprint, p.tlsAlpn, p.vmessCipher,
            p.vlessEncryption)
        return common + when (transport) {
            "grpc" -> listOf(p.grpcServiceName, p.grpcAuthority, p.grpcMultiMode.toString())
            "xhttp" -> listOf(p.xhttpHost, p.xhttpPath, p.xhttpMode, p.xPaddingBytes, p.xhttpTuning)
            "ws" -> listOf(p.wsHost, p.wsPath)
            else -> emptyList()
        }
    }

    private fun legacy(profile: VlessRealityProfile): List<String> = listOf(
        profile.uuid, profile.address, profile.port.toString(), profile.transport.lowercase()
    ).let { base ->
        if (profile.security == StreamSecurity.REALITY) base
        else if (profile.transport.equals("xhttp", true)) base + listOf(
            profile.protocol.name, profile.security.name, profile.serverName,
            profile.xhttpHost, profile.xhttpPath, profile.xhttpMode,
            SmartConnectProfileKey.hashFields(listOf(profile.xhttpTuning, profile.vlessEncryption))
        )
        else base + listOf(profile.protocol.name, profile.security.name, profile.serverName, profile.wsPath, profile.wsHost)
    }
}
