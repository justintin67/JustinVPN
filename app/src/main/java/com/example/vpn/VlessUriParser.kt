package com.example.vpn

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Parses VLESS URIs into a typed profile.
 *
 * Supports authenticated REALITY and verified TLS, including bounded CDN/XHTTP options.
 * Does not download subscriptions or perform network operations.
 */
object VlessUriParser {

    fun parse(uri: String): VlessRealityProfile = parse(uri, thirdParty = false)

    internal fun parse(uri: String, thirdParty: Boolean): VlessRealityProfile {
        val value = uri.trim()
        require(value.length <= 8_192) { "VLESS URI is too large" }
        require(value.startsWith("vless://", ignoreCase = true)) {
            "Unsupported URI scheme. Expected vless://"
        }

        val parsed = safeUri(value)
        val uuid = parsed.rawUserInfo?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("VLESS UUID is missing")

        val address = parsed.host?.removeSurrounding("[", "]")?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("VLESS server address is missing")

        val port = parsed.port.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("VLESS server port is invalid")

        val params = parseQuery(parsed.rawQuery, unique = thirdParty)
        require(unsupportedReason(value, thirdParty) == null) { "Unsupported VLESS options" }

        val security = if (params["security"].equals("tls", true)) StreamSecurity.TLS
            else StreamSecurity.REALITY
        require(params["security"].equals(security.name, true)) { "Unsupported VLESS security" }

        val type = transport(params["type"])
        require(type in REALITY_TRANSPORTS || (security == StreamSecurity.TLS && type == "ws")) {
            "Unsupported VLESS transport"
        }

        val publicKey = if (security == StreamSecurity.REALITY) {
            params["pbk"]?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Reality public key is missing")
        } else ""

        val shortId = params["sid"].orEmpty()
        require(security != StreamSecurity.REALITY || thirdParty || shortId.isNotBlank()) { "Reality short ID is missing" }

        val wsHost = if (type == "ws") params["host"]?.takeIf(String::isNotBlank)
            ?.let(ImportedTlsSettings::host).orEmpty() else ""
        val serverName = if (security == StreamSecurity.TLS) {
            ImportedTlsSettings.host(params["sni"].orEmpty().ifBlank { wsHost.ifBlank { address } })
        } else {
            params["sni"]?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Reality SNI is missing")
        }

        val fingerprint = if (security == StreamSecurity.TLS) {
            ImportedTlsSettings.fingerprint(params["fp"].orEmpty())
        } else params["fp"]?.takeIf { it.isNotBlank() } ?: "chrome"
        val flow = params["flow"] ?: ""
        val spiderX = params["spx"] ?: ""
        require(flow.isBlank() || type == "tcp" && flow in setOf("xtls-rprx-vision", "xtls-rprx-vision-udp443")) {
            "Unsupported VLESS flow"
        }
        val grpcMode = params["mode"]?.lowercase() ?: "gun"
        val grpcMultiMode = grpcMode == "multi" || params["multiMode"]?.equals("true", ignoreCase = true) == true

        val mode = params["mode"].orEmpty()
        val extra = params["extra"].orEmpty()
        val tuning = if (type == "xhttp") {
            XhttpTuning.canonicalize(extra, mode)
        } else ""
        val xPaddingBytes = if (type == "xhttp") {
            params["x_padding_bytes"]?.takeIf { it.isNotBlank() }
                ?: parseExtraPadding(extra)
        } else ""

        return VlessRealityProfile(
            uuid = decodeComponent(uuid),
            address = address,
            port = port,
            fingerprint = fingerprint,
            flow = flow,
            publicKey = publicKey,
            shortId = shortId,
            serverName = serverName,
            spiderX = spiderX,
            transport = type,
            xhttpMode = mode.ifBlank { "auto" },
            xhttpPath = params["path"] ?: "",
            xhttpHost = params["host"] ?: "",
            xPaddingBytes = xPaddingBytes,
            grpcServiceName = params["serviceName"] ?: params["service_name"] ?: "",
            grpcAuthority = params["authority"] ?: "",
            grpcMultiMode = grpcMultiMode,
            label = SubscriptionDisplayText.sanitize(parsed.fragment.orEmpty()),
            security = security,
            wsHost = wsHost,
            wsPath = if (type == "ws") ImportedTlsSettings.path(params["path"].orEmpty()) else "",
            tlsAlpn = if (security == StreamSecurity.TLS) ImportedTlsSettings.alpn(params["alpn"].orEmpty(), type) else "",
            xhttpTuning = tuning,
            vlessEncryption = VlessEncryption.canonicalize(params["encryption"].orEmpty())
        )
    }

    /** These legacy managed TLS variants are deliberately not connectable by this
     * client. Parse with the stricter imported TLS validator solely to prove
     * that skipping one is intentional, never to add it to managed profiles. */
    internal fun isKnownUnsupportedManagedTls(uri: String): Boolean = runCatching {
        require(uri.length <= 8192)
        val parsed = safeUri(uri)
        require(parsed.rawPath.isNullOrEmpty())
        val params = parseQuery(parsed.rawQuery, unique = true)
        require(params["security"].equals("tls", true))
        val explicitType = params["type"]?.lowercase()
        require(explicitType in setOf("tcp", "raw", "ws", "grpc"))
        val transportKeys = when (explicitType) {
            "ws" -> setOf("path", "host")
            "grpc" -> setOf("serviceName", "authority", "mode")
            else -> setOf("headerType")
        }
        val allowed = setOf("type", "security", "encryption", "sni", "fp", "alpn", "flow",
            "allowInsecure", "insecure", "skipCertVerify") + transportKeys
        require(params.keys.all { it in allowed })
        require(params.values.all { it.length <= 2048 && it.none(Char::isISOControl) })
        if (explicitType == "grpc") {
            require(params["mode"].orEmpty() in setOf("", "gun", "multi"))
            params["authority"]?.takeIf { it.isNotBlank() }?.let(ImportedTlsSettings::host)
        }
        val profile = parse(uri, thirdParty = true)
        require(VlessProfileValidator.isValid(profile))
        require(parsed.fragment.orEmpty().trim() == profile.label && '\uFFFD' !in parsed.fragment.orEmpty())
        require(!ManagedLocation.classify(profile).policyConflict)
        true
    }.getOrDefault(false)

    private val REALITY_TRANSPORTS = setOf("tcp", "xhttp", "grpc")

    internal fun unsupportedReason(uri: String, thirdParty: Boolean): String? {
        val params = parseQuery(safeUri(uri).rawQuery, unique = thirdParty)
        val security = params["security"]?.lowercase()
        require(!security.isNullOrBlank()) { "VLESS security is missing" }
        val type = transport(params["type"])
        val supported = security == "reality" && type in REALITY_TRANSPORTS ||
            security == "tls" && (type == "xhttp" || thirdParty && type in setOf("tcp", "ws", "grpc"))
        if (!supported) return "VLESS_TRANSPORT"

        if (!VlessEncryption.isValid(params["encryption"].orEmpty())) return "VLESS_ENCRYPTION"
        if (!params["headerType"].isNullOrEmpty() && !params["headerType"].equals("none", true)) return "VLESS_HEADER"
        if (params.any { (name, value) ->
                name.lowercase() in setOf("allowinsecure", "insecure", "skipcertverify") &&
                    !ImportedTlsSettings.certificateCheckEnabled(value)
            }) return "TLS_POLICY"
        if (type == "xhttp") {
            val mode = params["mode"].orEmpty()
            if (!XhttpTuning.supportsMode(mode)) return "XHTTP_MODE"
            if (!XhttpTuning.validatePadding(params["x_padding_bytes"].orEmpty())) return "XHTTP_PADDING"
            if (runCatching {
                    XhttpTuning.config(params["extra"].orEmpty(), params["x_padding_bytes"].orEmpty(), mode)
                }.isFailure) return "XHTTP_OPTIONS"
        }
        return null
    }

    private fun transport(type: String?): String = when (val normalized = type?.lowercase()) {
        "raw", null -> "tcp"
        "splithttp" -> "xhttp"
        else -> normalized
    }

    private fun safeUri(value: String): URI = try {
        URI(value)
    } catch (_: URISyntaxException) {
        // URISyntaxException includes the full credential-bearing input in its message.
        throw IllegalArgumentException("Invalid VLESS URI syntax")
    }

    private fun parseExtraPadding(extra: String?): String {
        if (extra.isNullOrBlank()) return ""

        return try {
            BoundedProfileJson.parse(extra).optString("xPaddingBytes", "")
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseQuery(rawQuery: String?, unique: Boolean): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()

        val values = linkedMapOf<String, String>()
        for (item in rawQuery.split('&')) {
            if (item.isBlank()) continue
            val name = decodeComponent(item.substringBefore('='))
            val value = decodeComponent(item.substringAfter('=', ""))
            require(!values.containsKey(name)) { "Duplicate VLESS parameter" }
            values[name] = value
        }
        return values
    }

    private fun decodeComponent(value: String): String {
        // In URI query components, a literal '+' must remain '+';
        // only percent-encoded bytes should be decoded.
        return try {
            URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid VLESS URI encoding")
        }
    }
}
