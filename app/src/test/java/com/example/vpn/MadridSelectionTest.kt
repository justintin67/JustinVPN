package com.example.vpn

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class MadridSelectionTest {
    private val source = "00000000-0000-4000-8000-000000000022"
    private val base = "vless://00000000-0000-4000-8000-000000000001@fi.example.invalid:443" +
        "?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=example.invalid"
    private val es = VlessUriParser.parse(base + "#cc%3DES%7CMadrid")
    private val fi = VlessUriParser.parse(base.replace("fi.example.invalid","helsinki.example") + "#cc%3DFI%7CHelsinki", true)
    private val se = VlessUriParser.parse(base.replace("fi.example.invalid","se.example.invalid") + "#cc%3DSE%7CStockholm")
    private val previous = ConnectionTarget(country = "FI")
    private val spanish = ConnectionTarget(country = "ES")

    @Test fun managedSpainUsesLabelAndKeepsEndpoint() {
        assertEquals("ES",es.countryHint())
        assertEquals("fi.example.invalid",es.address)
        assertNull(es.copy(label = "").countryHint())
        assertNull(es.copy(label = "Madrid").countryHint())
        assertEquals("Испания · Мадрид",SubscriptionDisplayText.locationName("ES", Locale.forLanguageTag("ru"), listOf(es.label)))
        assertEquals("Spain · Madrid",SubscriptionDisplayText.locationName("ES",Locale.ENGLISH,listOf(es.label)))
        assertEquals("Spain",SubscriptionDisplayText.locationName("ES",Locale.ENGLISH,listOf("cc=ES|Valencia")))
        assertEquals(SmartConnectProfileKey.of(es), SmartConnectProfileKey.of(es.copy(label = "cc=FI|Helsinki")))
    }

    @Test fun migrateManagedCountryOnlyAfterCompleteConfirmation() {
        val update = SubscriptionParser.parseAccount(base + "#cc%3DES%7CMadrid", "https://fi.example.invalid:2096/fixture")
        assertTrue(update.authoritativeLocation())
        assertEquals(spanish,previous.afterLocationUpdate(update.profiles,update.authoritativeLocation()))
        assertEquals(previous,previous.afterLocationUpdate(listOf(es),false))
        assertEquals(previous,previous.afterLocationUpdate(listOf(se),true))
        assertEquals(previous,previous.afterLocationUpdate(listOf(es,fi),true))
        assertEquals(previous,previous.afterLocationUpdate(listOf(es.copy(label = "cc=ES|JustinVPN CDN")),true))
        assertEquals(previous,previous.afterLocationUpdate(listOf(es.copy(policyConflict = true)),true))
        assertEquals(previous,previous.afterLocationUpdate(listOf(es.copy(port = 0)),true))
    }

    @Test fun partialUnknownAndConflictingFeedsDoNotTriggerMove() {
        val incomplete = SubscriptionParseResult(listOf(es),listOf(SubscriptionIssue(2,SubscriptionIssue.Reason.INVALID_LINE)))
        val unknown = SubscriptionParseResult(listOf(es),unsupportedCount = 1)
        for (u in listOf(incomplete,unknown,SubscriptionParseResult(emptyList()))) {
            assertFalse(u.authoritativeLocation())
            assertEquals(previous,previous.afterLocationUpdate(u.profiles,u.authoritativeLocation()))
        }
        val both = SubscriptionParseResult(listOf(es, es.copy(label = "cc=FI|Old")))
        val merged = SubscriptionRefreshPolicy.reconcile(emptyList(),both)
        assertTrue(merged.single().policyConflict)
        assertEquals(previous,previous.afterLocationUpdate(merged,both.authoritativeLocation()))
    }

    @Test fun importedFinnishSourceRetainsCountryAndPin() {
        val target = ConnectionTarget(source,"FI")
        val item = ImportedSubscription(source,"Finland",null,listOf(fi),1L,pinned = true)
        assertEquals(target,target.afterLocationUpdate(listOf(es),true))
        assertEquals(target,GuidedRoute.FI.target(source,item.profiles))
        assertTrue(item.pinned)
        assertEquals(listOf(fi),ConnectionPolicy.savedCandidates(VpnResumeSelection(target,true,true),listOf(fi,es),true))
        assertEquals(listOf(fi),guidedProfiles(listOf(es,fi,se), GuidedRoute.FI))
    }

    @Test fun noSilentPinCatalogOrStockholmRemap() {
        for (target in listOf(previous.copy(profileKey = "pinned"),previous.copy(addressCatalog = true),
            ConnectionTarget(country = "SE"),ConnectionTarget(),ConnectionTarget(source,"FI"))) {
            assertEquals(target,target.afterLocationUpdate(listOf(es,se),true))
        }
        assertEquals("SE",se.countryHint())
        assertEquals(listOf(se),guidedProfiles(listOf(es,se), GuidedRoute.SE))
        assertEquals(ConnectionTarget(country = "SE"),GuidedRoute.SE.target(JUSTIN_SOURCE_ID,listOf(es,se)))
    }

    @Test fun tvProfessionalWifiAndGuidedRestoreSpain() {
        val profiles = listOf(se,es)
        for (guided in listOf(true,false)) for (wifi in listOf(true,false)) {
            val saved = VpnResumeSelection(previous,true,guided,"owner","mode")
            val decoded = VpnResumeSelection.decode(saved.encode())
            val latest = decoded.copy(target = decoded.target.afterLocationUpdate(profiles,true))
            assertEquals("owner",latest.binding)
            assertEquals("mode",latest.revision)
            assertEquals(listOf(es),ConnectionPolicy.savedCandidates(latest,profiles,wifi))
            assertTrue(ConnectionPolicy.savedCandidates(decoded,profiles,wifi).isEmpty())
        }
        assertEquals(spanish,GuidedRoute.ES.target(JUSTIN_SOURCE_ID,profiles))
        assertEquals(listOf(es),profiles.filter(spanish::matchesManagedProfile))
        assertEquals(setOf(es,se),SmartConnectProfileOrder.order(profiles).toSet())
    }
}
