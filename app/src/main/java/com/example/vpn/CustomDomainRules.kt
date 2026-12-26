package com.example.vpn

import java.util.Locale

/** Explicit hostnames, not URLs, wildcards, CIDRs or IP addresses. */
object CustomDomainRules {
    fun normalize(input: String): String? {
        val raw = input.trim()
        if (raw.any { it.code > 127 }) return null
        val host = raw.removeSuffix(".").lowercase(Locale.ROOT)
        if (host.length !in 4..253 || host.contains("://") || host.contains('/') || host.contains(':')) return null
        val parts = host.split('.')
        if (parts.size < 2 || parts.any { it.isEmpty() || it.length > 63 }) return null
        if (!parts.all { label ->
                label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                    label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
            }) return null
        if (!parts.last().any { it in 'a'..'z' }) return null
        return host
    }

    fun normalizeAll(values: Collection<String>): Set<String> = values.mapNotNull(::normalize).toSortedSet()
}
