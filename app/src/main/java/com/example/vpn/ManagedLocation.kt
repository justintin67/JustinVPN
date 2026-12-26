package com.example.vpn

import java.net.URI
import java.util.Locale

/** Only called for the device-bound download. No DNS, IP lookup or SNI inference. */
internal object ManagedLocation {
    private fun endpoint(address: String) = when (address.lowercase(Locale.ROOT).removeSuffix(".")) {
        "fi.example.invalid" -> "ES"
        "se.example.invalid" -> "SE"
        else -> null
    }

    fun trusted(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) && uri.rawUserInfo == null && uri.rawFragment == null &&
            uri.host?.let(::endpoint) != null && (uri.port == -1 || uri.port in 1..65535)
    }

    private val words = Regex("""(?<![\p{L}\p{N}])(madrid|spain|españa|мадрид|испания|sweden|sverige|stockholm|швеция|стокгольм|finland|helsinki|suomi|финляндия|хельсинки)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
    private val flag = Regex("""[\x{1F1E6}-\x{1F1FF}]{2}""")
    private val embedded = Regex("""(?i)(?:^|[^\p{L}\p{N}])cc\s*=""")
    private val cdn = Regex("""(?i)(?:^|[^\p{L}\p{N}])(?:cdn|бс)(?![\p{L}\p{N}])""")
    private fun flags(value: String): String {
        val first = value.codePointAt(0)
        val second = value.codePointAt(Character.charCount(first))
        return "" + ('A' + (first - 0x1F1E6)) + ('A' + (second - 0x1F1E6))
    }

    // A displayed publisher label is not authenticated feed provenance. Never use
    // this result to migrate a saved FI selection, issue access, or bypass a probe.
    fun display(p: VlessRealityProfile): String? {
        if (p.policyConflict) return null
        val name = SubscriptionDisplayText.profileName(p.label)
        if (embedded.containsMatchIn(name)) return null
        val labelFlags = flag.findAll(name).map { flags(it.value) }.toSet()
        val wordsFound = wordHints(name)
        val declared = SubscriptionDisplayText.managedCountry(p)
        val hints = labelFlags + wordsFound + listOfNotNull(declared)
        if (hints.size > 1) return null
        if (declared != null) return declared
        val hint = hints.singleOrNull()
        if (hint != null) {
            // Flag plus matching name also works on imported links and pre-1.0.10
            // cached profiles; never turn that display evidence into managedRegion.
            if (hint in labelFlags && hint in wordsFound) return hint
            if (endpoint(p.address) == hint && (hint in labelFlags || hint in wordsFound)) return hint
            return null
        }
        return p.countryHint() // retain the established Swedish alias; legacy fi host alone is NOT Spain
    }

    private fun wordHints(name: String): Set<String> = words.findAll(name).map {
        when (it.value.lowercase(Locale.ROOT)) {
            "madrid","spain","españa","мадрид","испания" -> "ES"
            "sweden","sverige","stockholm","швеция","стокгольм" -> "SE"
            else -> "FI"
        }
    }.toSet()

    fun classify(p: VlessRealityProfile): VlessRealityProfile {
        val tag = SubscriptionDisplayText.managedCountry(p.label)
        val name = SubscriptionDisplayText.profileName(p.label)
        val host = endpoint(p.address)
        val hints = mutableSetOf<String>()
        if (tag != null) hints.add(tag)
        for (f in flag.findAll(name)) hints.add(flags(f.value))
        hints.addAll(wordHints(name))
        val country = hints.singleOrNull()
        val conflict = p.policyConflict || hints.size > 1 || embedded.containsMatchIn(name) ||
            (country != null && host != null && country != host) ||
            (cdn.containsMatchIn(name) && !SmartConnectProfileOrder.isCdnProfile(p))
        if (conflict) return p.copy(policyConflict = true, managedRegion = null)
        return if (tag == null && host != null && country == host) p.copy(managedRegion = host) else p
    }

    /** Unknown nodes must not be used as evidence that Finland disappeared. */
    fun supportsMigration(p: VlessRealityProfile): Boolean =
        !p.policyConflict && endpoint(p.address)?.let { it == SubscriptionDisplayText.managedCountry(p) } == true
}
