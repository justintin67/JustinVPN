package com.example.vpn

import okio.ByteString.Companion.decodeBase64

/**
 * Extracts supported VLESS and VMess profiles from subscription content.
 *
 * Supports plain and Base64-encoded line-based subscriptions.
 * Keeps TCP, XHTTP, and gRPC transports; unsupported transports are skipped.
 * Does not perform network requests or modify the VPN.
 */
object SubscriptionParser {

    fun parse(content: String): List<VlessRealityProfile> {
        return parseResult(content).profiles
    }

    fun parseResult(content: String, thirdParty: Boolean = false): SubscriptionParseResult =
        parseLines(content, thirdParty, account = false, confirmed = false)

    internal fun parseAccount(content: String, url: String): SubscriptionParseResult =
        parseLines(content, thirdParty = false, account = true, confirmed = ManagedLocation.trusted(url))

    private fun parseLines(content: String, thirdParty: Boolean, account: Boolean, confirmed: Boolean): SubscriptionParseResult {
        var incomplete = false
        val normalized = decodeSubscriptionContent(content, thirdParty)
        val profiles = mutableListOf<VlessRealityProfile>()
        val issues = mutableListOf<SubscriptionIssue>()
        val seen = mutableSetOf<String>()
        val unsupported = linkedMapOf<String, Int>()
        fun skip(reason: String) { unsupported[reason] = (unsupported[reason] ?: 0) + 1 }

        normalized.lineSequence().forEachIndexed { index, line ->
            val raw = line.trim()
            // Some panels do not percent-escape the display fragment. Never repair the transport URI.
            val uri = if (confirmed && '#' in raw && raw.length <= 8192) {
                raw.substringBefore('#') + "#" + raw.substringAfter('#').replace(" ", "%20").replace("|", "%7C")
            } else raw
            if (uri.isEmpty() || uri.startsWith("#") || !seen.add(uri)) return@forEachIndexed
            val vless = uri.startsWith("vless://", ignoreCase = true)
            val vmess = thirdParty && uri.startsWith("vmess://", ignoreCase = true)
            if (!vless && !vmess) {
                if (OTHER_PROTOCOL.matchesAt(uri, 0) ||
                    thirdParty && (EXTERNAL_SCHEME.matchesAt(uri, 0) || uri.startsWith("://routing/"))
                ) {
                    if (account && !knownHy2(uri)) incomplete = true
                    skip("FORMAT")
                } else {
                    issues += SubscriptionIssue(index + 1, SubscriptionIssue.Reason.INVALID_LINE)
                }
                return@forEachIndexed
            }

            val invalid = if (vmess) SubscriptionIssue.Reason.INVALID_VMESS else SubscriptionIssue.Reason.INVALID_VLESS
            try {
                require(!thirdParty || uri.length <= 8_192)
                val reason = if (vmess) null else VlessUriParser.unsupportedReason(uri, thirdParty)
                val profile = when {
                    reason != null -> null
                    vmess -> VmessUriParser.parse(uri)
                    else -> VlessUriParser.parse(uri, thirdParty)
                }
                if (profile == null) {
                    val intentionalTlsSkip = account && confirmed && reason == "VLESS_TRANSPORT" &&
                        VlessUriParser.isKnownUnsupportedManagedTls(uri)
                    if (account && !intentionalTlsSkip) incomplete = true
                    skip(if (intentionalTlsSkip) "MANAGED_UNSUPPORTED_TLS_TRANSPORT" else reason ?: "VMESS_OPTIONS")
                } else {
                    require(VlessProfileValidator.isValid(profile))
                    if (confirmed) {
                        val fragment = java.net.URI(uri).fragment.orEmpty()
                        // Never let truncation or formatting controls erase contradictory evidence.
                        val normalized = if (fragment.trim() != profile.label || '\uFFFD' in fragment)
                            profile.copy(policyConflict = true) else ManagedLocation.classify(profile)
                        if (normalized.policyConflict) incomplete = true
                        profiles += normalized
                    } else profiles += profile
                }
            } catch (_: IllegalArgumentException) {
                issues += SubscriptionIssue(index + 1, invalid)
            } catch (_: org.json.JSONException) {
                issues += SubscriptionIssue(index + 1, invalid)
            }
        }
        return SubscriptionParseResult(profiles, issues, unsupported.values.sum(), unsupported, confirmed, incomplete)
    }

    private fun knownHy2(uri: String): Boolean {
        if (uri.length > 8192 || !(uri.startsWith("hy2://", true) || uri.startsWith("hysteria2://", true))) return false
        val parsed = runCatching { java.net.URI(uri) }.getOrNull() ?: return false
        return !parsed.rawUserInfo.isNullOrBlank() && !parsed.host.isNullOrBlank() && parsed.port in 1..65535
    }
    private val EXTERNAL_SCHEME = Regex("(?i)[a-z][a-z0-9+.-]{0,31}://")
    private val OTHER_PROTOCOL = Regex("(?i)(ss|ssr|vmess|trojan|hysteria2?|hy2|tuic|wireguard|amneziawg|socks5?|anytls)://")

    private fun decodeSubscriptionContent(content: String, thirdParty: Boolean): String {
        val trimmed = content.removePrefix("\uFEFF").trim()
        require(trimmed.isNotEmpty()) { "Subscription content is empty" }

        val plainLines = trimmed.lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toList()

        if (plainLines.any {
            it.startsWith("vless://", ignoreCase = true) ||
                thirdParty && EXTERNAL_SCHEME.matchesAt(it, 0)
        }) {
            return content.removePrefix("\uFEFF")
        }

        val compact = plainLines.joinToString("")
        val decoded = decodeBase64(compact, thirdParty)

        require(decoded != null) {
            "Subscription content does not contain supported VLESS URIs"
        }

        return decoded
    }

    private fun decodeBase64(value: String, thirdParty: Boolean): String? {
        val normalized = value
            .replace("\r", "")
            .replace("\n", "")
            .trim()

        if (normalized.isEmpty()) return null

        return normalized.decodeBase64()?.utf8()
            ?.takeIf { decoded ->
                if (thirdParty) decoded.lineSequence().any { EXTERNAL_SCHEME.matchesAt(it.trim(), 0) }
                else decoded.contains("vless://", ignoreCase = true)
            }
    }
}
