package com.example.vpn

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds Xray client configurations for the current development/test phase.
 *
 * Android VpnService creates the TUN interface and its file descriptor is
 * passed to AndroidLibXrayLite through CoreController.startLoop(config, tunFd).
 */
internal class XrayConfigBuilder {

    companion object {
        private const val PROBE_INBOUND = "health-probe-in"
        private const val PROBE_BLOCK = "health-probe-block"
    }

    fun buildVlessRealityConfig(
        profile: VlessRealityProfile,
        ruBypassEnabled: Boolean = false,
        directDomains: Set<String> = emptySet(),
        connectivityProbe: XrayConnectivityProbe? = null,
        endpoint: String = profile.address,
        options: VpnRuntimeOptions = VpnRuntimeOptions(),
        diagnosticsOrigin: DiagnosticsOrigin? = null,
        allowDnsDiagnostic: Boolean = false
    ): String {
        require(VlessProfileValidator.isValid(profile)) { "Invalid VPN profile" }
        require(endpoint.isNotBlank()) { "VPN endpoint is empty" }

        val config = buildString {
            append("{")

            append("\"log\":{")
            // Native logs bypass Kotlin's safe diagnostics; keep credential/traffic data out of stdout.
            append("\"access\":\"none\",\"error\":\"none\",\"loglevel\":\"none\",\"dnsLog\":false")
            append("},")

            append("\"inbounds\":[")
            append("{")
            append("\"tag\":\"tun-in\",")
            append("\"port\":0,")
            append("\"protocol\":\"tun\",")
            append("\"settings\":{")
            append("\"name\":\"tun0\",")
            append("\"mtu\":${options.mtu}")
            append("}")
            if (ruBypassEnabled || CustomDomainRules.normalizeAll(directDomains).isNotEmpty()) {
                append(",\"sniffing\":{\"enabled\":true,\"destOverride\":[\"http\",\"tls\",\"quic\"],\"routeOnly\":true}")
            }
            append("}")
            if (connectivityProbe != null) {
                append(",{\"tag\":\"$PROBE_INBOUND\",\"protocol\":\"http\",")
                append("\"listen\":\"${XrayConnectivityProbe.LISTEN_ADDRESS}\",")
                append("\"port\":${connectivityProbe.port},")
                append("\"settings\":{\"allowTransparent\":false,\"accounts\":[{")
                append("\"user\":\"${XrayConnectivityProbe.USER}\",")
                append("\"pass\":${jsonString(connectivityProbe.password)}}]}}")
            }
            append("],")

            append("\"outbounds\":[")
            append(proxyOutbound(profile, endpoint).toString())
            append(",{")
            append("\"tag\":\"direct\",")
            append("\"protocol\":\"freedom\"")
            append("}")
            if (connectivityProbe != null) {
                append(",{\"tag\":\"$PROBE_BLOCK\",\"protocol\":\"blackhole\"}")
            }

            append("],")

            append("\"routing\":{")
            append("\"domainStrategy\":\"${if (ruBypassEnabled) "AsIs" else "IPIfNonMatch"}\",")
            append("\"rules\":[")
            if (connectivityProbe != null) {
                // A health check must use the selected proxy even if the user bypasses these domains.
                append("{\"type\":\"field\",\"inboundTag\":[\"$PROBE_INBOUND\"],\"port\":\"443\",")
                append("\"domain\":[\"full:${XrayConnectivityProbe.PRIMARY_HOST}\",")
                append("\"full:${XrayConnectivityProbe.FALLBACK_HOST}\"],\"outboundTag\":\"proxy\"},")
                if (diagnosticsOrigin != null) {
                    append("{\"type\":\"field\",\"inboundTag\":[\"$PROBE_INBOUND\"],")
                    append("\"port\":${jsonString(diagnosticsOrigin.url.port.toString())},")
                    append("\"domain\":[${jsonString("full:" + diagnosticsOrigin.url.host)}],\"outboundTag\":\"proxy\"},")
                }
                if (allowDnsDiagnostic) {
                    append("{\"type\":\"field\",\"inboundTag\":[\"$PROBE_INBOUND\"],\"port\":\"53\",")
                    append("\"ip\":[${jsonString(options.dnsServer)}],\"outboundTag\":\"proxy\"},")
                }
                append("{\"type\":\"field\",\"inboundTag\":[\"$PROBE_INBOUND\"],")
                append("\"outboundTag\":\"$PROBE_BLOCK\"},")
            }
            val normalizedDomains = CustomDomainRules.normalizeAll(directDomains)
            if (normalizedDomains.isNotEmpty()) {
                append("{\"type\":\"field\",\"domain\":[")
                normalizedDomains.forEachIndexed { index, host ->
                    if (index > 0) append(",")
                    append(jsonString("domain:$host"))
                }
                append("],\"outboundTag\":\"direct\"},")
            }
            if (ruBypassEnabled) {
                append("{")
                append("\"type\":\"field\",")
                append("\"domain\":")
                append(JSONArray(JustinRuRoutingDomains.rules).toString())
                append(",")
                append("\"outboundTag\":\"direct\"")
                append("},")
            }
            append("{")
            append("\"type\":\"field\",")
            append("\"inboundTag\":[\"tun-in\"],")
            append("\"outboundTag\":\"proxy\"")
            append("}")
            append("]")
            append("}")

            append("}")
        }

        return config
    }

    fun buildLatencyProbeConfig(
        profile: VlessRealityProfile, probe: XrayConnectivityProbe, endpoint: String = profile.address
    ): String {
        val config = JSONObject(buildVlessRealityConfig(profile, connectivityProbe = probe, endpoint = endpoint))
        config.put("inbounds", JSONArray().put(config.getJSONArray("inbounds").getJSONObject(1)))
        val outbounds = config.getJSONArray("outbounds")
        config.put("outbounds", JSONArray().put(outbounds.getJSONObject(0)).put(outbounds.getJSONObject(2)))
        val routing = config.getJSONObject("routing")
        val rules = routing.getJSONArray("rules")
        routing.put("rules", JSONArray().put(rules.getJSONObject(0)).put(rules.getJSONObject(1)))
        // AndroidLibXrayLite expects Xray's StatsManager, including for an HTTP-only probe.
        config.put("stats", JSONObject())
        return config.toString()
    }

    private fun proxyOutbound(profile: VlessRealityProfile, endpoint: String): JSONObject {
        val user = JSONObject().put("id", profile.uuid)
        when (profile.protocol) {
            OutboundProtocol.VLESS -> {
                user.put("encryption", VlessEncryption.canonicalize(profile.vlessEncryption))
                if (profile.flow.isNotBlank()) user.put("flow", profile.flow)
            }
            OutboundProtocol.VMESS -> user.put("security", profile.vmessCipher).put("alterId", 0)
        }
        val peer = JSONObject().put("address", endpoint).put("port", profile.port)
            .put("users", JSONArray().put(user))
        val transport = profile.transport.lowercase()
        val stream = JSONObject().put("network", transport).put("security", profile.security.name.lowercase())
        when (profile.security) {
            StreamSecurity.REALITY -> stream.put("realitySettings", JSONObject()
                .put("serverName", profile.serverName).put("fingerprint", profile.fingerprint)
                .put("password", profile.publicKey).put("shortId", profile.shortId)
                .put("spiderX", profile.spiderX))
            StreamSecurity.TLS -> {
                val tls = JSONObject().put("serverName", profile.serverName)
                    .put("fingerprint", profile.fingerprint).put("allowInsecure", false)
                if (profile.tlsAlpn.isNotBlank()) tls.put("alpn", JSONArray(profile.tlsAlpn.split(',')))
                stream.put("tlsSettings", tls)
            }
        }

        when (transport) {
            "xhttp" -> {
                val settings = JSONObject().put("mode", profile.xhttpMode)
                    .put("path", profile.xhttpPath).put("host", profile.xhttpHost)
                XhttpTuning.config(profile.xhttpTuning, profile.xPaddingBytes, profile.xhttpMode)
                    ?.let { settings.put("extra", it) }
                stream.put("xhttpSettings", settings)
            }
            "grpc" -> {
                val settings = JSONObject().put("serviceName", profile.grpcServiceName)
                    .put("multiMode", profile.grpcMultiMode)
                if (profile.grpcAuthority.isNotBlank()) settings.put("authority", profile.grpcAuthority)
                stream.put("grpcSettings", settings)
            }
            "ws" -> {
                val settings = JSONObject().put("path", profile.wsPath.ifBlank { "/" })
                if (profile.wsHost.isNotBlank()) settings.put("host", profile.wsHost)
                stream.put("wsSettings", settings)
            }
        }
        return JSONObject().put("tag", "proxy")
            .put("protocol", profile.protocol.name.lowercase())
            .put("settings", JSONObject().put("vnext", JSONArray().put(peer)))
            .put("streamSettings", stream)
    }

    private fun jsonString(value: String): String {
        val result = StringBuilder(value.length + 2)
        result.append('"')

        for (char in value) {
            when (char) {
                '\\' -> result.append("\\\\")
                '"' -> result.append("\\\"")
                '\b' -> result.append("\\b")
                '\u000C' -> result.append("\\f")
                '\n' -> result.append("\\n")
                '\r' -> result.append("\\r")
                '\t' -> result.append("\\t")
                else -> {
                    if (char.code < 0x20) {
                        result.append("\\u")
                        result.append(char.code.toString(16).padStart(4, '0'))
                    } else {
                        result.append(char)
                    }
                }
            }
        }

        result.append('"')
        return result.toString()
    }
}
