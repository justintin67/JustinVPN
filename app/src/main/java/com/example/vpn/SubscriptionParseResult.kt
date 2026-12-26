package com.example.vpn

/** Diagnostics contain only positions and fixed reason codes, never input or exceptions. */
data class SubscriptionIssue(val lineNumber: Int, val reason: Reason) {
    enum class Reason { INVALID_LINE, INVALID_VLESS, INVALID_VMESS }
}

class SubscriptionParseResult(
    val profiles: List<VlessRealityProfile>,
    val issues: List<SubscriptionIssue> = emptyList(),
    val unsupportedCount: Int = 0,
    internal val unsupportedReasons: Map<String, Int> = emptyMap(),
    internal val confirmedOrigin: Boolean = false,
    internal val incompleteManaged: Boolean = false
) {
    // An unsupported protocol is an intentional filter; rejected settings of a
    // supported protocol can be a partial/forward-version response, not a deletion.
    val isComplete: Boolean get() = !incompleteManaged && issues.isEmpty() && unsupportedReasons.keys.none {
        it in setOf("XHTTP_OPTIONS", "XHTTP_MODE", "XHTTP_PADDING", "VLESS_ENCRYPTION", "TLS_POLICY")
    }

    override fun toString(): String =
        "SubscriptionParseResult(profiles=${profiles.size}, rejected=${issues.size}, unsupported=$unsupportedCount)"
}
