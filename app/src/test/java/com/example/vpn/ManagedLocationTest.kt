package com.example.vpn

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ManagedLocationTest {
    private val source = "https://fi.example.invalid:2096/fixture"
    private val madrid = "fi.example.invalid"
    private val sweden = "se.example.invalid"
    private val fi = ConnectionTarget(country = "FI")
    private val es = ConnectionTarget(country = "ES")
    private val se = ConnectionTarget(country = "SE")
    private fun line(host: String, port: Int, label: String, raw: Boolean = false): String {
        val fragment = if (raw) label else URLEncoder.encode(label, "UTF-8").replace("+", "%20")
        return "vless://00000000-0000-4000-8000-000000000001@$host:$port" +
            "?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=example.invalid#$fragment"
    }
    private val first = line(madrid,46666,"🇪🇸 Madrid — VLESS 0")
    private val second = line(sweden,46673,"🇸🇪 Sweden — VLESS 0")
    private val mixed = ((0..7).map { line(madrid,46666+it,"🇪🇸 Madrid — VLESS $it") } +
        (0..16).map { line(sweden,46673+it,"🇸🇪 Sweden — VLESS $it") }).joinToString("\n")
    private fun feed(body: String, url: String = source, managed: Boolean = true,
                     status: Int = 200, length: Long = body.toByteArray().size.toLong(),
                     range: Boolean = false) = runBlocking {
        val client = SubscriptionClient(openConnection = { u ->
            object : HttpURLConnection(u) {
                override fun connect() { connected = true }
                override fun disconnect() { connected = false }
                override fun usingProxy() = false
                override fun getResponseCode() = status
                override fun getContentLengthLong() = length
                override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
                override fun getHeaderField(name: String) =
                    if (range && name.equals("Content-Range",true)) "bytes 0-5/100" else null
            }
        })
        SubscriptionRepository(client).loadUpdate(url,managedDeviceId = if (managed) "a".repeat(32) else null)
    }
    private fun target(u: SubscriptionParseResult) =
        fi.afterLocationUpdate(SubscriptionRefreshPolicy.reconcile(emptyList(),u),u.authoritativeLocation())

    @Test fun automaticStartRequiresFreshCoherentFeed() {
        val full = feed(mixed)
        assertTrue(full.permitsManagedStartup(false, full.profiles))
        assertFalse(full.permitsManagedStartup(true, full.profiles))
        assertFalse(full.permitsManagedStartup(false, emptyList()))
        assertThrows(IllegalArgumentException::class.java) { feed(first, "https://example.invalid/") }
        for (u in listOf(feed(first, managed=false), feed(first, "https://example.invalid/", managed=false),
            feed("$first\nbroken"), feed("$first\nhy2://test@host:99999"),
            feed(line(madrid,46666,"🇸🇪 Madrid")))) {
            assertFalse(u.permitsManagedStartup(false, u.profiles))
        }
    }

    @Test fun exactPrettyLabels() {
        val u=feed("$first\n$second")
        assertEquals(listOf("ES","SE"),u.profiles.map { it.countryHint() })
        assertEquals(listOf("🇪🇸 Madrid — VLESS 0","🇸🇪 Sweden — VLESS 0"),u.profiles.map { it.label })
        assertEquals(es,target(u))
        assertEquals("Испания · Мадрид",SubscriptionDisplayText.locationName("ES",Locale.forLanguageTag("ru"),listOf(u.profiles.first().label)))
    }
    @Test fun plainFragmentAndBase64() {
        val p=line(madrid,443,"🇪🇸 Madrid — XHTTP",true)
        val a=feed(p)
        assertEquals(es,target(a))
        assertEquals(a.profiles,feed(java.util.Base64.getEncoder().encodeToString(p.toByteArray())).profiles)
        assertTrue(feed(p.replace("security=reality","security=real ity")).profiles.isEmpty())
    }
    @Test fun exactHostsNoIpOrSniGuess() {
        for (h in listOf("fi.example.invalid.evil.invalid","unknown.invalid","192.0.2.1")) {
            val p=feed(line(h,443,"🇪🇸 Madrid").replace("sni=example.invalid","sni=$madrid"))
            assertNull(p.profiles.single().countryHint())
            assertEquals(fi,target(p))
        }
        assertNull(feed(line(madrid,443,"Fast 1")).profiles.single().countryHint())
        assertEquals(es,target(feed(line(madrid.uppercase(),443,"Мадрид"))))
    }
    @Test fun noProvenanceNoRelocation() {
        for (url in listOf("https://third.invalid/","https://fi.example.invalid.example/")) {
            assertThrows(IllegalArgumentException::class.java) { feed(first,url) }
            assertNull(feed(first,url,managed=false).profiles.single().countryHint())
            assertEquals(fi,target(feed(line(madrid,443,"cc=ES|Madrid"),url,managed=false)))
        }
        assertNull(feed(first,managed=false).profiles.single().countryHint())
        assertFalse(SubscriptionParser.parseResult(line(madrid,443,"cc=ES|Madrid")).authoritativeLocation())
        assertFalse(ManagedLocation.trusted("https://user@$madrid/"))
        assertFalse(ManagedLocation.trusted("http://$madrid/"))
        assertEquals(fi,target(feed("$first\n"+line("other.invalid",443,"Location"))))
    }
    @Test fun explicitCodesAndTransportIdentity() {
        val tagged=feed(line(madrid,46666,"cc=ES|🇪🇸 Madrid — TCP",true)).profiles.single()
        val pretty=feed(first).profiles.single()
        assertEquals("ES",tagged.countryHint())
        assertEquals("🇪🇸 Madrid — TCP",SubscriptionDisplayText.profileName(tagged.label))
        assertEquals(SubscriptionRefreshPolicy.choiceKey(tagged),SubscriptionRefreshPolicy.choiceKey(pretty))
        assertEquals(SmartConnectProfileKey.of(tagged),SmartConnectProfileKey.of(pretty))
        assertEquals(madrid,pretty.address)
        assertEquals(pretty,VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(pretty)))
        assertNull(VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(VlessUriParser.parse(first))).managedRegion)
    }
    @Test fun importedFinnishIsIndependent() {
        val p=SubscriptionParser.parseResult(line(madrid,443,"cc=FI|🇫🇮 Helsinki"),true).profiles.single()
        assertEquals("FI",p.countryHint())
        assertFalse(p.policyConflict)
        assertNull(SubscriptionParser.parseResult(first,true).profiles.single().managedRegion)
        val other=fi.copy(sourceId="00000000-0000-4000-8000-000000000022")
        assertEquals(other,other.afterLocationUpdate(feed(mixed).profiles,true))
        assertEquals(listOf(p),ConnectionPolicy.savedCandidates(VpnResumeSelection(other,true,true),listOf(p),true))
    }
    @Test fun countsModesAndTv() {
        val u=feed(mixed)
        assertEquals(25,u.profiles.size)
        assertEquals(es,target(u))
        for ((t,n) in listOf(es to 8,se to 17)) {
            assertEquals(n,u.profiles.count(t::matchesManagedProfile))
            assertEquals(t,guidedCountry(t.country)!!.target(JUSTIN_SOURCE_ID,u.profiles))
            val tv=PendingConsent(t,false,false,true,"revision","account")
            assertEquals(tv,PendingConsent.decode(tv.encode()))
            for (g in listOf(false,true)) for (wifi in listOf(false,true)) {
                val s=VpnResumeSelection(t,true,g,"account","revision")
                val actual=ConnectionPolicy.savedCandidates(VpnResumeSelection.decode(s.encode()),u.profiles,wifi)
                assertEquals(n,actual.size)
                assertTrue(actual.all(t::matchesManagedProfile))
            }
        }
        assertEquals(25,SmartConnectProfileOrder.order(guidedProfiles(u.profiles,GuidedRoute.AUTO)).size)
    }
    @Test fun mixedHy2NotProofOfRelocation() {
        val u=feed("$mixed\nhysteria2://test@se.example.invalid:443/?sni=example.invalid#Sweden")
        assertEquals(1,u.unsupportedCount)
        assertEquals(25,u.profiles.size)
        assertTrue(u.isComplete)
        assertTrue(u.permitsManagedStartup(false,u.profiles))
        assertEquals(fi,target(u))
        assertEquals(8,ConnectionPolicy.savedCandidates(VpnResumeSelection(es,true,true),u.profiles,true).size)
        assertEquals(17,ConnectionPolicy.savedCandidates(VpnResumeSelection(se,true,false),u.profiles,true).size)
    }
    @Test fun partialCannotLoseOtherProfiles() {
        val old=feed(mixed).profiles
        for (bad in listOf("broken","hysteria2://","vless://broken",second.replace("type=tcp","type=unknown"))) {
            val u=feed("$first\n$bad")
            assertFalse(u.isComplete)
            assertEquals(fi,target(u))
            assertEquals(25,SubscriptionRefreshPolicy.reconcile(old,u).size)
        }
    }
    @Test fun conflictsStayManualInEitherOrder() {
        for (label in listOf("🇸🇪 Madrid","🇪🇸 Sweden","cc=FI|Helsinki","cc=ES|🇫🇮 Madrid",
            "🇺🇸 Madrid","cc=ES|Madrid cc=SE","🇪🇸 Madrid — CDN","🇪🇸 Madrid"+"a".repeat(80)+" Sweden")) {
            val b=line(madrid,46666,label)
            for (body in listOf("$first\n$b","$b\n$first")) {
                val u=feed(body)
                val p=SubscriptionRefreshPolicy.reconcile(emptyList(),u).single()
                assertTrue(p.policyConflict)
                assertTrue(SmartConnectProfileOrder.order(listOf(p)).isEmpty())
                assertEquals(fi,target(u))
            }
        }
    }
    @Test fun explicitFiAndCdnPreventFallback() {
        val realFi=line("helsinki.invalid",443,"cc=FI|Finland")
        assertEquals(fi,target(feed("$first\n$realFi")))
        val cdn=feed(line(madrid,443,"cc=ES|JustinVPN CDN"))
        assertEquals(fi,target(cdn))
        assertTrue(guidedProfiles(cdn.profiles,GuidedRoute.AUTO).isEmpty())
    }
    @Test fun oldPinsDoNotRetarget() {
        val old=VlessUriParser.parse(first)
        val pin=ConnectionTarget(profileKey=SubscriptionRefreshPolicy.choiceKey(old))
        val u=feed(mixed)
        assertEquals(1,u.profiles.count(pin::matchesManagedProfile))
        for (x in listOf(pin,fi.copy(profileKey=pin.profileKey),fi.copy(addressCatalog=true),se,es))
            assertEquals(x,x.afterLocationUpdate(u.profiles,u.authoritativeLocation()))
    }
    @Test fun rejectPartialHttpWithoutReturningSubscription() {
        for (probe in listOf({feed(first,status=206)},{feed(first,length=9999L)},{feed(first,range=true)})) {
            val e=assertThrows(java.io.IOException::class.java){probe()}
            assertFalse(e.message.orEmpty().contains("fixture"))
        }
    }
}
