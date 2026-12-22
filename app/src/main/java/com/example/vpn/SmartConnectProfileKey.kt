package com.example.vpn

import java.security.MessageDigest

/**
 * Opaque, reproducible profile identifier. Credentials never enter logs or preferences.
 * Every connection-relevant field is included, so changed subscriptions cannot inherit
 * the success of a different REALITY configuration on the same address and port.
 */
internal object SmartConnectProfileKey {
    fun of(profile: VlessRealityProfile): String {
        val fields = listOf(
            profile.uuid,
            profile.address.lowercase(),
            profile.port.toString(),
            profile.transport.lowercase(),
            profile.fingerprint,
            profile.flow,
            profile.publicKey,
            profile.shortId,
            profile.serverName,
            profile.spiderX,
            profile.xhttpMode,
            profile.xhttpPath,
            profile.xhttpHost,
            profile.xPaddingBytes,
            profile.grpcServiceName,
            profile.grpcAuthority,
            profile.grpcMultiMode.toString()
        )
        val existing = if (profile.security == StreamSecurity.REALITY && profile.xhttpTuning.isEmpty()) fields
        else fields + listOf(
            profile.protocol.name, profile.security.name, profile.wsPath, profile.wsHost,
            profile.tlsAlpn, profile.vmessCipher, profile.xhttpTuning
        )
        // Preserve persisted identifiers for existing unencrypted VLESS profiles.
        return hashFields(if (profile.vlessEncryption == "none") existing
            else existing + profile.vlessEncryption)
    }

    fun hashFields(fields: List<String>): String {
        // Length prefixes avoid separator ambiguity.
        val encoded = fields.joinToString(separator = "") { "${it.length}:$it" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(encoded.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and 0xff
                append(hex[value ushr 4])
                append(hex[value and 0x0f])
            }
        }
    }
}
