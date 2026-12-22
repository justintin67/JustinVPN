package com.example.vpn

/** Minimal structural checks before a subscription candidate reaches Xray. */
internal object VlessProfileValidator {
    fun isValid(profile: VlessRealityProfile): Boolean {
        if (profile.uuid.isBlank() || profile.address.isBlank() ||
            profile.serverName.isBlank() ||
            profile.port !in 1..65535
        ) return false

        val values = listOf(
            profile.uuid, profile.address, profile.fingerprint, profile.flow,
            profile.publicKey, profile.shortId, profile.serverName, profile.spiderX,
            profile.transport, profile.xhttpMode, profile.xhttpPath, profile.xhttpHost,
            profile.xPaddingBytes, profile.grpcServiceName, profile.grpcAuthority,
            profile.wsHost, profile.wsPath, profile.tlsAlpn, profile.xhttpTuning, profile.vlessEncryption
        )
        if (values.any { value -> value.any { it.isISOControl() } }) return false

        val transport = profile.transport.lowercase()
        if (!VlessEncryption.isValid(profile.vlessEncryption)) return false
        if (profile.protocol != OutboundProtocol.VLESS && profile.vlessEncryption != "none") return false
        if (profile.flow.isNotEmpty() && (transport != "tcp" ||
                profile.flow !in setOf("xtls-rprx-vision", "xtls-rprx-vision-udp443"))) return false
        if (transport == "xhttp" && runCatching {
                require(profile.xhttpPath.length <= 2_048)
                if (profile.xhttpHost.isNotBlank()) ImportedTlsSettings.host(profile.xhttpHost)
                XhttpTuning.config(profile.xhttpTuning, profile.xPaddingBytes, profile.xhttpMode)
            }.isFailure) return false
        if (profile.security == StreamSecurity.REALITY) {
            if (profile.publicKey.isBlank() || profile.protocol != OutboundProtocol.VLESS) return false
            return when (transport) {
                "tcp", "xhttp" -> true
                "grpc" -> profile.flow.isBlank()
                else -> false
            }
        }
        if (!ImportedTlsSettings.isValidId(profile.uuid)) return false
        if (profile.protocol == OutboundProtocol.VMESS &&
            (transport != "ws" || profile.vmessCipher !in ImportedTlsSettings.vmessCiphers)) return false
        return transport in setOf("tcp", "xhttp", "grpc", "ws") &&
            (transport != "ws" || runCatching {
                ImportedTlsSettings.path(profile.wsPath)
                if (profile.wsHost.isNotBlank()) ImportedTlsSettings.host(profile.wsHost)
            }.isSuccess)
    }
}
