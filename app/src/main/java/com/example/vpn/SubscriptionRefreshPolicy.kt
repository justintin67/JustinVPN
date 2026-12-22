package com.example.vpn

/** A partial document cannot prove deletion. Access revocation remains server-side. */
object SubscriptionRefreshPolicy {
    fun reconcile(
        current: List<VlessRealityProfile>,
        update: SubscriptionParseResult
    ): List<VlessRealityProfile> {
        if (update.profiles.isEmpty()) return current
        val incoming = update.profiles.distinctBy(::identity)
        if (update.isComplete) return incoming
        val incomingKeys = incoming.map(::identity).toSet()
        return incoming + current.filterNot { identity(it) in incomingKeys }
    }

    fun sameIdentity(first: VlessRealityProfile, second: VlessRealityProfile): Boolean =
        identity(first) == identity(second)

    internal fun selectionKey(profile: VlessRealityProfile): String =
        SmartConnectProfileKey.hashFields(identity(profile))

    private fun identity(profile: VlessRealityProfile): List<String> = listOf(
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
