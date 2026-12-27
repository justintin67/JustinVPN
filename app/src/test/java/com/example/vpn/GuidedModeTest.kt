package com.example.vpn

import org.junit.Assert.*
import org.junit.Test

class GuidedModeTest {
    private val se = VlessRealityProfile("test", "se.example.invalid", 443, "chrome",
        publicKey = "demo", shortId = "", serverName = "example.org", spiderX = "")
    private val fi = se.copy(address = "fi.example.invalid", label = "cc=FI|Helsinki")
    private val cdn = se.copy(address = "cdn.example.invalid", security = StreamSecurity.TLS,
        transport = "xhttp", label = "cc=SE|JustinVPN CDN")
    private val all = listOf(cdn, fi, se)

    @Test fun smartAcrossCountriesSkipsCdn() {
        assertEquals(listOf(fi, se), guidedProfiles(all, GuidedRoute.AUTO))
        assertEquals(ConnectionTarget(), GuidedRoute.AUTO.target(JUSTIN_SOURCE_ID, all))
    }

    @Test fun selectedCountryDoesNotExpandIntoCdn() {
        assertEquals(listOf(se), guidedProfiles(all, GuidedRoute.SE))
        assertEquals(listOf(fi), guidedProfiles(all, GuidedRoute.FI))
    }

    @Test fun explicitCdnUsesItsRealKey() {
        assertEquals(ConnectionTarget(JUSTIN_SOURCE_ID, "SE", SubscriptionRefreshPolicy.choiceKey(cdn)),
            GuidedRoute.CDN.target(JUSTIN_SOURCE_ID, all))
        assertNull(GuidedRoute.AUTO.target(JUSTIN_SOURCE_ID, listOf(cdn)))
    }

    @Test fun beginnerWhitelistsUseExplicitValidUniqueManualProfilesOnly() {
        val valid = cdn.copy(uuid = "00000000-0000-4000-8000-000000000001")
        val second = valid.copy(port = 8443)
        val choices = guidedWhitelistProfiles(JUSTIN_SOURCE_ID, listOf(se, valid, valid, second,
            valid.copy(policyConflict = true), valid.copy(uuid = "broken")))
        assertEquals(listOf(valid, second), choices)
        assertTrue(guidedWhitelistProfiles("other", choices).isEmpty())
        assertNull(GuidedRoute.AUTO.target(JUSTIN_SOURCE_ID, choices))
        assertTrue(guidedProfiles(choices, GuidedRoute.SE).isEmpty())
        assertEquals(ConnectionTarget(JUSTIN_SOURCE_ID, "SE", SubscriptionRefreshPolicy.choiceKey(valid)),
            whitelistManualTarget(valid))
        assertNotEquals(whitelistManualTarget(valid), whitelistManualTarget(second))
    }

    @Test fun phoneCountryGroupsKeepSpainSwedenFirstAndLegacyCountriesSeparate() {
        assertEquals(listOf("ES", "SE") to listOf("FI", "DE"),
            phoneCountryGroups(listOf("SE", "FI", "ES", "DE", "SE")))
        assertEquals(listOf("SE") to emptyList<String>(), phoneCountryGroups(listOf("SE")))
        assertEquals(emptyList<String>() to emptyList<String>(), phoneCountryGroups(emptyList()))
    }

    @Test fun noSilentFallbackWhenGroupIsMissing() {
        assertNull(GuidedRoute.CDN.target(JUSTIN_SOURCE_ID, listOf(fi)))
        assertNull(GuidedRoute.SE.target(JUSTIN_SOURCE_ID, listOf(fi)))
        assertNull(GuidedRoute.AUTO.target(JUSTIN_SOURCE_ID, emptyList()))
    }

    @Test fun importedSourceStaysSeparate() {
        assertEquals(ConnectionTarget("other", "FI"), GuidedRoute.FI.target("other", all))
        assertEquals(ConnectionTarget("other"), GuidedRoute.AUTO.target("other", all))
    }

    @Test fun countryTagTakesPrecedenceAndUnknownNamesAreNotGuessed() {
        assertEquals("FI", se.copy(label = "cc=fi|test").countryHint())
        assertNull(se.copy(address = "se.example.org", label = "Stockholm").countryHint())
    }

    @Test fun guidedRulesEnableRuWithoutInheritingSplitApps() {
        val existing = ConnectionRoutingRules(false, setOf("example.org"), true, setOf("demo.app"))
        val rules = beginnerRules(existing.directDomains)
        assertTrue(rules.smartRu)
        assertEquals(setOf("example.org"), rules.directDomains)
        assertFalse(rules.splitApps)
        assertTrue(rules.bypassPackages.isEmpty())
        assertTrue(existing.splitApps)
        assertFalse(existing.smartRu)
    }
}
