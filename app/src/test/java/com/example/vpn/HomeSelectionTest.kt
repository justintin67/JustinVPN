package com.example.vpn

import com.example.data.model.ConnectionStatus
import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder
import java.util.Locale

class HomeSelectionTest {
    private val source = "00000000-0000-4000-8000-000000000022"
    private val madrid = "🇪🇸 Madrid — TCP"
    private val sweden = "🇸🇪 Sweden — TCP"
    private fun uri(label: String, host: String) =
        "vless://00000000-0000-4000-8000-000000000001@$host:443?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=example.invalid#" +
            URLEncoder.encode(label, "UTF-8").replace("+", "%20")
    private val raw = uri(madrid,"fi.example.invalid") + "\n" + uri(sweden,"se.example.invalid")
    private val mixed = raw + "\nhy2://test@se.example.invalid:444"
    private val managed get() = SubscriptionParser.parseAccount(mixed, "https://fi.example.invalid:2096/fixture")
    private val imported get() = SubscriptionParser.parseResult(raw, thirdParty = true).profiles

    @Test fun explicitHomeRemovesManualPinButKeepsSourceAndExplicitCountry() {
        for (src in listOf(JUSTIN_SOURCE_ID,source)) for (guided in listOf(true,false)) {
            val available = if (src == source) imported else managed.profiles
            val country = ConnectionTarget(src, "ES")
            assertEquals(country, country.homeSmart())
            val home = country.copy(profileKey=SubscriptionRefreshPolicy.choiceKey(available.last()), addressCatalog=true).homeSmart()
            assertEquals(src,home.sourceId)
            assertNull(home.profileKey); assertFalse(home.addressCatalog); assertTrue(home.sourceWide)
            val s = VpnResumeSelection(home,true,guided,"owner","revision")
            assertEquals(s,VpnResumeSelection.decode(s.encode()))
            val candidates = ConnectionPolicy.savedCandidates(s,available,false)
            assertEquals(2,candidates.size)
            val cdn = available.first().copy(address="cdn.example.invalid")
            assertEquals(candidates,ConnectionPolicy.savedCandidates(s,available + cdn,false))
            assertEquals(listOf(available.first()),ConnectionPolicy.savedCandidates(s.copy(target=country),available,false))
        }
    }

    @Test fun oldUntaggedSelectorIsNotSilentlyWidened() {
        assertTrue(ConnectionPolicy.savedCandidates(VpnResumeSelection(ConnectionTarget(), true), managed.profiles,false).isEmpty())
        assertEquals(2,ConnectionPolicy.savedCandidates(VpnResumeSelection(ConnectionTarget().homeSmart(),true),managed.profiles,false).size)
    }
    @Test fun actualImportedAndOldCacheLabelsSurviveRoundTripWithoutTrustUpgrade() {
        val (es,se) = imported.map { VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(it)) }
        assertNull(es.managedRegion); assertNull(SubscriptionDisplayText.managedCountry(es))
        assertEquals("ES",es.shownCountry()); assertEquals("SE",se.shownCountry())
        assertEquals("🇪🇸 Испания",SubscriptionDisplayText.badge(es.shownCountry()!!,Locale.forLanguageTag("ru")))
        assertEquals("🇸🇪 Sweden",SubscriptionDisplayText.badge(se.shownCountry()!!,Locale.ENGLISH))
        assertEquals(ConnectionTarget(source,"ES"),GuidedRoute.ES.target(source,listOf(se,es)))
        assertFalse(managed.authoritativeLocation()); assertEquals(1,managed.unsupportedCount)
        assertEquals(listOf(es),guidedProfiles(listOf(se,es),GuidedRoute.ES))
    }
    @Test fun ambiguousUnknownAndRealFinlandNeverTurnIntoSpain() {
        val es = imported.first()
        assertNull(es.copy(label="🇸🇪 Madrid").shownCountry())
        assertNull(es.copy(label="🇪🇸 Madrid",policyConflict=true).shownCountry())
        assertNull(es.copy(address="203.0.113.1",label="Fast").shownCountry())
        assertNull(es.copy(address="other.invalid",label="Madrid").shownCountry())
        assertEquals("FI",es.copy(label="cc=FI|🇫🇮 Helsinki").shownCountry())
        assertNull(es.copy(label="cc=US|🇪🇸 Madrid").shownCountry())
        assertFalse(SubscriptionParser.parseResult(raw,true).authoritativeLocation())
    }
    @Test fun fourDefaultSwitchesOffEvenForPartialOldRecords() {
        for (raw in listOf(null,"{}","broken","{\"mtu\":1400}")) {
            val v = VpnRuntimeSettings.decode(raw)
            assertFalse(v.autoWifi || v.scanOnLaunch || v.connectOnLaunch || v.reconnect)
        }
        for (mask in 0..15) {
            val prefs=VpnRuntimePreferences(mask and 1 != 0,mask and 2 != 0,mask and 4 != 0,mask and 8 != 0)
            assertEquals(prefs,VpnRuntimeSettings.decode(VpnRuntimeSettings.encode(prefs)))
        }
    }
    @Test fun staleResumeBitCannotOverrideAnOptOutAfterProcessDeath() {
        for (on in listOf(false,true)) for (setting in listOf(false,true)) for (intent in listOf(false,true))
            assertEquals(on || setting && intent,ConnectionPolicy.restoreAfterRestart(on,setting,intent))
    }
    @Test fun homeNeverStartsWhenBusyOrConsentPending() {
        assertEquals(HomeAction.START_SMART,homeAction(ConnectionStatus.DISCONNECTED,false,false))
        assertEquals(HomeAction.NONE,homeAction(ConnectionStatus.DISCONNECTED,false,true))
        for (s in listOf(ConnectionStatus.CONNECTED,ConnectionStatus.CONNECTING))
            assertEquals(HomeAction.STOP,homeAction(s,false,false))
        assertEquals(HomeAction.STOP,homeAction(ConnectionStatus.DISCONNECTED,true,false))
        assertEquals(HomeAction.NONE,homeAction(ConnectionStatus.DISCONNECTING,false,false))
    }
}
