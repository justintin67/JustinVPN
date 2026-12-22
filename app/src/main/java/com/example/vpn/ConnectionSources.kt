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

    fun countryName(code: String, locale: Locale): String =
        Locale.Builder().setRegion(code).build().getDisplayCountry(locale)

    fun profileName(label: String): String =
        if (managedCountry(label) != null) label.substringAfter('|', "") else label

    private val COUNTRY_CODES = Locale.getISOCountries().toSet()
}

internal data class ConnectionTarget(
    val sourceId: String = JUSTIN_SOURCE_ID,
    val country: String? = null,
    val profileKey: String? = null,
    val addressCatalog: Boolean = false,
) {
    fun matchesManagedProfile(profile: VlessRealityProfile): Boolean =
        SubscriptionDisplayText.managedCountry(profile.label) == country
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
    val guided: Boolean = false
)
