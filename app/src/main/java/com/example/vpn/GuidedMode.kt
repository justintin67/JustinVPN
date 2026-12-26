package com.example.vpn

/** Separate from ConnectionTarget: null country means "untagged" in the legacy picker. */
internal enum class GuidedRoute { AUTO, SE, ES, FI, CDN }

internal fun VlessRealityProfile.countryHint(): String? =
    SubscriptionDisplayText.managedCountry(this) ?: when (address.lowercase().trimEnd('.')) {
        "se.example.invalid", "cdn.example.invalid" -> "SE"
        else -> null
    }

internal fun VlessRealityProfile.shownCountry(): String? = ManagedLocation.display(this)

internal fun guidedProfiles(
    profiles: List<VlessRealityProfile>,
    route: GuidedRoute
): List<VlessRealityProfile> = profiles.filter {
    if (it.policyConflict) return@filter false
    val cdn = SmartConnectProfileOrder.isCdnProfile(it)
    when (route) {
        GuidedRoute.CDN -> cdn
        GuidedRoute.AUTO -> !cdn
        else -> !cdn && it.shownCountry() == route.name
    }
}

internal fun GuidedRoute.target(source: String, profiles: List<VlessRealityProfile>): ConnectionTarget? {
    val first = guidedProfiles(profiles, this).firstOrNull() ?: return null
    return when (this) {
        GuidedRoute.CDN -> ConnectionTarget(source, SubscriptionDisplayText.managedCountry(first),
            SubscriptionRefreshPolicy.choiceKey(first))
        GuidedRoute.AUTO -> ConnectionTarget(source)
        else -> ConnectionTarget(source, name)
    }
}

internal fun beginnerRules(domains: Set<String>) = ConnectionRoutingRules(
    smartRu = true, directDomains = domains, splitApps = false, bypassPackages = emptySet()
)
/** Only a complete, fresh managed feed may establish the absence of FI.
 * No DNS name or IP is treated as evidence of a move to Spain. */
internal fun ConnectionTarget.afterLocationUpdate(
    profiles: List<VlessRealityProfile>, authoritative: Boolean
): ConnectionTarget {
    if (!authoritative || sourceId != JUSTIN_SOURCE_ID || country != "FI" ||
        profileKey != null || addressCatalog) return this
    if (profiles.any { it.policyConflict || !VlessProfileValidator.isValid(it) ||
            SubscriptionDisplayText.managedCountry(it) == "FI" }) return this
    val enabled = profiles.any {
        SubscriptionDisplayText.managedCountry(it) == "ES" && !SmartConnectProfileOrder.manualOnly(it)
    }
    return if (enabled) copy(country = "ES") else this
}

internal fun SubscriptionParseResult.authoritativeLocation() =
    confirmedOrigin && isComplete && profiles.isNotEmpty() && unsupportedCount == 0 &&
        profiles.all { VlessProfileValidator.isValid(it) && ManagedLocation.supportsMigration(it) }

internal fun SubscriptionParseResult.permitsManagedStartup(
    cached: Boolean, resolved: List<VlessRealityProfile>
) = !cached && confirmedOrigin && isComplete && profiles.isNotEmpty() &&
    resolved.isNotEmpty() && resolved.none { it.policyConflict }
