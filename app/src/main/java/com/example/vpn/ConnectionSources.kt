package com.example.vpn

import java.util.Locale

internal const val JUSTIN_SOURCE_ID = "justinvpn"

internal data class ImportedSubscription(
    val id: String,
    val name: String,
    val url: String?,
    val profiles: List<VlessRealityProfile>,
    val updatedAt: Long,
    val skipped: Int = 0,
    val pinned: Boolean = false
) {
    override fun toString() = "ImportedSubscription(profileCount=${profiles.size}, skipped=$skipped)"
}

internal object SubscriptionDisplayText {
    fun sanitize(text: String, maxLength: Int = 80): String =
        text.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            .trim().take(maxLength)

    // JustinVPN labels country endpoints explicitly, e.g. #cc%3DSE%7CStockholm.
    fun managedCountry(label: String): String? =
        label.substringBefore('|').takeIf { it.startsWith("cc=", ignoreCase = true) }
            ?.substringAfter('=')?.uppercase(Locale.ROOT)?.takeIf(COUNTRY_CODES::contains)

    fun managedCountry(profile: VlessRealityProfile): String? =
        managedCountry(profile.label) ?: profile.managedRegion

    fun countryName(code: String, locale: Locale): String =
        Locale.Builder().setRegion(code).build().getDisplayCountry(locale)

    // A country code alone does not establish a city for a third-party profile.
    private val madrid = Regex("""(?:^|[^\p{L}])(madrid|мадрид)(?:$|[^\p{L}])""", RegexOption.IGNORE_CASE)

    fun locationName(code: String, locale: Locale, labels: List<String>): String {
        val country = countryName(code, locale)
        if (code != "ES" || labels.isEmpty() || !labels.all {
                (managedCountry(it) ?: code) == "ES" && madrid.containsMatchIn(profileName(it))
            }) return country
        return country + if (locale.language == "ru") " · Мадрид" else " · Madrid"
    }

    fun badge(code: String, locale: Locale): String {
        if (code !in COUNTRY_CODES) return ""
        val flag = code.map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("")
        return "$flag ${countryName(code, locale)}"
    }

    fun profileName(label: String): String =
        if (managedCountry(label) != null) label.substringAfter('|', "") else label

    private val COUNTRY_CODES = Locale.getISOCountries().toSet()
}

internal data class ConnectionTarget(
    val sourceId: String = JUSTIN_SOURCE_ID,
    val country: String? = null,
    val profileKey: String? = null,
    val addressCatalog: Boolean = false,
    val sourceWide: Boolean = false, // explicit Smart source: null country in legacy selections means untagged only
) {
    fun homeSmart(): ConnectionTarget = if (profileKey != null || addressCatalog || country == null)
        ConnectionTarget(sourceId = sourceId, sourceWide = true) else this

    fun matchesCandidate(profile: VlessRealityProfile): Boolean = when {
        sourceWide && profileKey == null && country == null && !addressCatalog -> true
        country != null && profileKey == null && !addressCatalog -> profile.shownCountry() == country
        else -> matchesManagedProfile(profile)
    }

    fun matchesManagedProfile(profile: VlessRealityProfile): Boolean =
        SubscriptionDisplayText.managedCountry(profile) == country ||
            (country == null && profileKey != null && profile.managedRegion != null &&
                profileKey == SubscriptionRefreshPolicy.choiceKey(profile))
}

internal data class VpnConnectionRequest(
    val target: ConnectionTarget,
    val displayName: String?,
    val profiles: List<VlessRealityProfile>,
    val smart: Boolean,
    val rules: ConnectionRoutingRules,
    val measuredDelays: Map<String, Long> = emptyMap(),
    val unresponsiveProfiles: Set<String> = emptySet(),
    val managedDevice: String? = null,
    val options: VpnRuntimeOptions = VpnRuntimeOptions(),
    val preferLowestDelay: Boolean = false,
    val revision: String = "",
    val binding: String? = null,
    val guided: Boolean = false,
    val managedProof: String? = null
)

/** Shared by service start and active grant reviews; imports have no managed grant. */
internal fun VpnConnectionRequest.matchesFeedGrant(currentBinding: String?, currentProof: String?): Boolean =
    target.sourceId != JUSTIN_SOURCE_ID || (binding != null && binding == currentBinding &&
        managedProof != null && managedProof == currentProof)
