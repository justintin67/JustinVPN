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

    fun parseResult(content: String, thirdParty: Boolean = false): SubscriptionParseResult {
        val normalized = decodeSubscriptionContent(content, thirdParty)
        val profiles = mutableListOf<VlessRealityProfile>()
        val issues = mutableListOf<SubscriptionIssue>()
        val seen = mutableSetOf<String>()
        val unsupported = linkedMapOf<String, Int>()
        fun skip(reason: String) { unsupported[reason] = (unsupported[reason] ?: 0) + 1 }

        normalized.lineSequence().forEachIndexed { index, line ->
            val uri = line.trim()
            if (uri.isEmpty() || uri.startsWith("#") || !seen.add(uri)) return@forEachIndexed
            val vless = uri.startsWith("vless://", ignoreCase = true)
            val vmess = thirdParty && uri.startsWith("vmess://", ignoreCase = true)
            if (!vless && !vmess) {
                if (OTHER_PROTOCOL.matchesAt(uri, 0) ||
                    thirdParty && (EXTERNAL_SCHEME.matchesAt(uri, 0) || uri.startsWith("://routing/"))
                ) {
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
                    skip(reason ?: "VMESS_OPTIONS")
                } else {
                    require(VlessProfileValidator.isValid(profile))
                    profiles += profile
                }
            } catch (_: IllegalArgumentException) {
                issues += SubscriptionIssue(index + 1, invalid)
            } catch (_: org.json.JSONException) {
                issues += SubscriptionIssue(index + 1, invalid)
            }
        }
        return SubscriptionParseResult(profiles, issues, unsupported.values.sum(), unsupported)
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
