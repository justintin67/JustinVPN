package com.example.vpn

import okio.ByteString.Companion.decodeBase64

/** Reads the share-link fields for VMess AEAD over TLS/WebSocket. */
internal object VmessUriParser {
    fun parse(uri: String): VlessRealityProfile? {
        val input = uri.substringAfter("://").substringBefore('#')
        val encoded = input.substringBefore('?')
        val options = input.substringAfter('?', "")
        val suffixFingerprint = if (options.isEmpty()) "" else
            Regex("fp=([a-zA-Z0-9]{1,24})").matchEntire(options)?.groupValues?.get(1) ?: return null
        val body = encoded.decodeBase64()?.utf8() ?: throw IllegalArgumentException("Invalid VMess payload")
        val data = BoundedProfileJson.parse(body)
        if (!data.optString("net").equals("ws", true) || !data.optString("tls").equals("tls", true)) return null
        if (data.optString("type").let { it.isNotBlank() && !it.equals("none", true) }) return null
        if (!data.optString("aid").let { it.isBlank() || it == "0" }) return null
        if (data.keys().asSequence().any {
                it.lowercase() in setOf("allowinsecure", "insecure", "skipcertverify") &&
                    !ImportedTlsSettings.certificateCheckEnabled(data.optString(it))
            }) return null

        val address = ImportedTlsSettings.host(data.getString("add").removeSurrounding("[", "]"))
        val wsHost = data.optString("host").takeIf(String::isNotBlank)?.let(ImportedTlsSettings::host).orEmpty()
        val sni = ImportedTlsSettings.host(data.optString("sni").ifBlank { wsHost.ifBlank { address } })
        val fingerprint = data.optString("fp").ifBlank { suffixFingerprint }
        if (suffixFingerprint.isNotEmpty() && !fingerprint.equals(suffixFingerprint, true)) return null
        val cipher = data.optString("scy").lowercase().ifBlank { "auto" }
        require(cipher in ImportedTlsSettings.vmessCiphers)
        return VlessRealityProfile(
            uuid = data.getString("id").lowercase(),
            address = address,
            port = data.getStringOrNumber("port").toInt(),
            fingerprint = ImportedTlsSettings.fingerprint(fingerprint),
            publicKey = "", shortId = "", serverName = sni, spiderX = "",
            transport = "ws",
            label = SubscriptionDisplayText.sanitize(data.optString("ps")),
            protocol = OutboundProtocol.VMESS,
            security = StreamSecurity.TLS,
            wsHost = wsHost,
            wsPath = ImportedTlsSettings.path(data.optString("path")),
            tlsAlpn = ImportedTlsSettings.alpn(data.optString("alpn"), "ws"),
            vmessCipher = cipher
        )
    }

    private fun org.json.JSONObject.getStringOrNumber(name: String): String =
        when (val value = get(name)) {
            is String, is Int, is Long -> value.toString()
            else -> throw IllegalArgumentException("Invalid VMess port")
        }
}
