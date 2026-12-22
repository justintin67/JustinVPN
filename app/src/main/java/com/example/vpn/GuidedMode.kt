package com.example.vpn

/** Separate from ConnectionTarget: null country means "untagged" in the legacy picker. */
internal enum class GuidedRoute { AUTO, SE, FI, CDN }

internal fun VlessRealityProfile.countryHint(): String? =
    SubscriptionDisplayText.managedCountry(label) ?: when (address.lowercase().trimEnd('.')) {
        "fi.example.invalid" -> "FI"
        "se.example.invalid", "just.example.invalid" -> "SE"
        else -> null
    }

internal fun guidedProfiles(
    profiles: List<VlessRealityProfile>,
    route: GuidedRoute
): List<VlessRealityProfile> = profiles.filter {
    val cdn = SmartConnectProfileOrder.isCdnProfile(it)
    when (route) {
        GuidedRoute.CDN -> cdn
        GuidedRoute.AUTO -> !cdn
        else -> !cdn && it.countryHint() == route.name
    }
}

internal fun GuidedRoute.target(source: String, profiles: List<VlessRealityProfile>): ConnectionTarget? {
    val first = guidedProfiles(profiles, this).firstOrNull() ?: return null
    return when (this) {
        GuidedRoute.CDN -> ConnectionTarget(source, SubscriptionDisplayText.managedCountry(first.label),
            SubscriptionRefreshPolicy.selectionKey(first))
        GuidedRoute.AUTO -> ConnectionTarget(source)
        else -> ConnectionTarget(source, name)
    }
}

internal fun beginnerRules(domains: Set<String>) = ConnectionRoutingRules(
    smartRu = true, directDomains = domains, splitApps = false, bypassPackages = emptySet()
)
