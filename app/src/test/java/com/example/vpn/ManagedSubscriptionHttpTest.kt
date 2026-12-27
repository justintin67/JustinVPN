package com.example.vpn

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map

class ManagedSubscriptionHttpTest {
    private val device = "a".repeat(32)

    private class Connection(
        url: URL,
        private val status: Int = 200,
        private val responseHeaders: Map<String, String> = emptyMap(),
        private val body: String = "synthetic-body",
    ) : HttpURLConnection(url) {
        val sent = mutableMapOf<String, String>()
        var closed = false
        override fun connect() { connected = true }
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
        override fun getContentLengthLong() = body.toByteArray().size.toLong()
        override fun getHeaderField(name: String): String? = responseHeaders.entries
            .firstOrNull { it.key.equals(name, true) }?.value
        override fun setRequestProperty(key: String, value: String) {
            sent[key] = value
            super.setRequestProperty(key, value)
        }
    }

    @Test fun managedDownloadSendsStableIdButNoSessionCredentialOrHardwareMetadata() {
        val requests = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url -> Connection(url).also(requests::add) })
        assertEquals("synthetic-body", client.fetchManaged("https://fi.example.invalid:2096/sub/one", device))
        client.fetchManaged("https://fi.example.invalid:2096/sub/one", device)
        assertEquals(requests[0].sent["X-HWID"], requests[1].sent["X-HWID"])
        assertEquals("jv1-$device", requests[0].sent["X-HWID"])
        assertNull(requests[0].sent["Authorization"])
        assertNull(requests[0].sent["Cookie"])
        assertNull(requests[0].sent["X-Device-Model"])
        assertTrue(requests.all { it.closed })
    }

    @Test fun importedDownloadDoesNotReceiveTheManagedIdentifierEvenAfterManagedUse() {
        val requests = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url -> Connection(url).also(requests::add) })
        client.fetchManaged("https://fi.example.invalid:2096/sub/one", device)
        client.fetch("https://external.example.invalid/import")
        assertNull(requests[1].sent["X-HWID"])
    }

    @Test fun distinctAccountDeviceGetsDistinctIdentifier() {
        val requests = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url -> Connection(url).also(requests::add) })
        client.fetchManaged("https://fi.example.invalid:2096/sub/one", device)
        client.fetchManaged("https://fi.example.invalid:2096/sub/two", "b".repeat(32))
        assertNotEquals(requests[0].sent["X-HWID"], requests[1].sent["X-HWID"])
    }

    @Test fun invalidDeviceIsRejectedBeforeOpeningConnection() {
        var opened = false
        val client = SubscriptionClient(openConnection = { url -> opened = true; Connection(url) })
        assertThrows(IllegalArgumentException::class.java) {
            client.fetchManaged("https://fi.example.invalid:2096/sub/one", "bad\r\nX-Test: value")
        }
        assertFalse(opened)
    }

    @Test fun hwidFailureFlagsRemainDistinctFromAnOrdinaryNotFound() {
        val cases = listOf(
            emptyMap<String, String>() to SubscriptionHwidFailure.NONE,
            mapOf("X-Hwid-Not-Supported" to "true") to SubscriptionHwidFailure.MISSING,
            mapOf("X-Hwid-Max-Devices-Reached" to "true") to SubscriptionHwidFailure.LIMIT,
            mapOf("X-Hwid-Limit" to "true") to SubscriptionHwidFailure.LIMIT,
            mapOf("X-Hwid-Blocked" to "true") to SubscriptionHwidFailure.BLOCKED,
        )
        for ((headers, expected) in cases) {
            val client = SubscriptionClient(openConnection = { url -> Connection(url, 404, headers) })
            val failure = assertThrows(SubscriptionHttpException::class.java) {
                client.fetchManaged("https://fi.example.invalid:2096/sub/private-value", device)
            }
            assertEquals(404, failure.statusCode)
            assertEquals(expected, failure.hwidFailure)
            assertFalse(failure.message.orEmpty().contains("private-value"))
            assertFalse(failure.message.orEmpty().contains(device))
        }
    }

    @Test fun redirectIsRejectedWithoutSendingIdentifierToAnotherHost() {
        val connections = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url ->
            Connection(url, 302, mapOf("Location" to "https://external.example.invalid/")).also(connections::add)
        })
        val failure = assertThrows(SubscriptionHttpException::class.java) {
            client.fetchManaged("https://fi.example.invalid:2096/sub/one", device)
        }
        assertEquals(302, failure.statusCode)
        assertEquals(1, connections.size)
        assertFalse(connections.single().instanceFollowRedirects)
        assertTrue(connections.single().closed)
    }

    @Test fun managedDownloadStillRequiresHttpsBeforeSendingIdentifier() {
        var opened = false
        val client = SubscriptionClient(openConnection = { url -> opened = true; Connection(url) })
        assertThrows(IllegalArgumentException::class.java) {
            client.fetchManaged("http://fi.example.invalid:2096/sub/one", device)
        }
        assertFalse(opened)
    }

    @Test fun onlyExplicitFeedOriginsMayReceiveDeviceIdentifier() {
        val requests = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url -> Connection(url).also(requests::add) })
        for (host in listOf("fi.example.invalid", "se.example.invalid")) {
            client.fetchManaged("https://$host:2096/custom-prefix/opaque", device)
        }
        assertEquals(2, requests.size)
        assertTrue(requests.all { it.sent["X-HWID"] == "jv1-$device" })
        for (url in listOf(
            "https://fi.example.invalid:8443/sub/id", "https://fi.example.invalid/sub/id",
            "https://fi.example.invalid.evil.invalid:2096/sub/id", "https://evil.invalid:2096/sub/id",
            "https://fi.example.invalid@evil.invalid:2096/sub/id",
            "https://user@fi.example.invalid:2096/sub/id", "https://fi.example.invalid:2096/sub/id#frag",
            "https://fi.example.invalid:2096/", "https://fi.example.invalid:2096/sub/../id",
            "https://fi.example.invalid:2096/sub/%2e%2e/id", "https://fi.example.invalid:2096//evil.invalid",
            "http://fi.example.invalid:2096/sub/id"
        )) assertThrows(IllegalArgumentException::class.java) { client.fetchManaged(url, device) }
        assertEquals(2, requests.size)
        client.fetch("https://fi.example.invalid:2096/sub/import")
        assertNull(requests.last().sent["X-HWID"])
    }

    private val feedUrl = "https://fi.example.invalid:2096/synthetic"
    private val goodBody = "vless://00000000-0000-4000-8000-000000000001@se.example.invalid:46673" +
        "?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=example.invalid#Sweden"

    private class Ledger {
        val records = mutableMapOf<String,String>()
        var purges = 0
        var persisted = true
        fun gate() = ManagedFeedGate(records::get, { k,v -> if (persisted) records[k]=v; persisted }, { "reissued" })
    }
    private suspend fun readManaged(g: ManagedFeedGate, l: Ledger, code:Int, headers: Map<String,String>,
        body:String=goodBody, owner:String="owner-A", current:()->Boolean={true}) =
        g.refresh(owner,current,{ l.purges++ }) {
            SubscriptionRepository(SubscriptionClient(openConnection={ u -> Connection(u, code, headers, body) }))
                .loadUpdate(feedUrl,managedDeviceId=device)
        }

    @Test fun alreadyRegisteredFull3xUiSlotRetainsGrantOnSuccessfulFeed() = kotlinx.coroutines.runBlocking {
        val l=Ledger(); val g=l.gate()
        val full = mapOf("X-Hwid-Active" to "true", "X-Hwid-Limit" to "true")
        val response = readManaged(g,l,200,full)
        assertTrue(response.first.profiles.isNotEmpty())
        assertEquals(ManagedFeedGate.LEGACY,response.second)
        assertEquals(0,l.purges)
        assertEquals(ManagedFeedGate.LEGACY,l.gate().proof("owner-A"))
    }

    @Test fun explicitDenialStillOverridesFullSlotHeaderAtAnyHttpStatus() {
        for ((code,headers,expected) in listOf(
            Triple(200,mapOf("X-Hwid-Limit" to "true","X-Hwid-Max-Devices-Reached" to "true"),SubscriptionHwidFailure.LIMIT),
            Triple(200,mapOf("X-Hwid-Limit" to "true","X-Hwid-Blocked" to "true"),SubscriptionHwidFailure.BLOCKED),
            Triple(404,mapOf("X-Hwid-Limit" to "true"),SubscriptionHwidFailure.LIMIT),
            Triple(404,mapOf("X-Hwid-Limit" to "true","X-Hwid-Max-Devices-Reached" to "true"),SubscriptionHwidFailure.LIMIT))) {
            val l=Ledger(); val g=l.gate()
            val failure=assertThrows(SubscriptionHttpException::class.java) {
                kotlinx.coroutines.runBlocking { readManaged(g,l,code,headers) } }
            assertEquals(expected,failure.hwidFailure)
            assertNull(g.proof("owner-A")); assertNull(l.gate().proof("owner-A"))
            assertEquals(1,l.purges)
        }
    }

    @Test fun freshFullRegisteredFeedRepairsPersistedFalseDenyWithoutUsingOldGrant() = kotlinx.coroutines.runBlocking {
        val l=Ledger(); val g=l.gate()
        runCatching { readManaged(g,l,404,mapOf("X-Hwid-Max-Devices-Reached" to "true")) }
        val reboot=l.gate()
        assertNull(reboot.proof("owner-A"))
        val full=mapOf("X-Hwid-Active" to "true","X-Hwid-Limit" to "true")
        assertNull(readManaged(reboot,l,200,full,goodBody+"\nbroken").second)
        assertNull(reboot.proof("owner-A"))
        assertEquals("reissued",readManaged(reboot,l,200,full).second)
        assertEquals("reissued",l.gate().proof("owner-A"))
        assertEquals(1,l.purges)
    }

    private val tlsPrefix = "vless://00000000-0000-4000-8000-000000000001@fi.example.invalid:46680?security=tls&encryption=none&"
    private val intentionalTls = listOf(
        tlsPrefix + "type=tcp&sni=example.invalid#Madrid",
        tlsPrefix + "type=grpc&sni=example.invalid&serviceName=test&mode=multi#Madrid",
        tlsPrefix + "type=ws&sni=example.invalid&host=example.invalid&path=%2Ftest#Madrid")
    private val hy2 = "hysteria2://test@fi.example.invalid:46684#Madrid"
    private fun mixedFeed() = ((46673..46695).map { goodBody.replace(":46673", ":$it") } +
        intentionalTls + hy2).joinToString("\n")

    @Test fun knownMixed27ProfileFeedRecoversAfterDenialWithoutEnablingSkippedTransports() = kotlinx.coroutines.runBlocking {
        val l = Ledger()
        assertTrue(runCatching { readManaged(l.gate(), l, 404, mapOf("X-Hwid-Max-Devices-Reached" to "true")) }.isFailure)
        val g = l.gate()
        assertNull(g.proof("owner-A"))
        val full = mapOf("X-Hwid-Active" to "true", "X-Hwid-Limit" to "true")
        val response = readManaged(g, l, 200, full, mixedFeed())
        assertTrue(response.first.isComplete)
        assertEquals(23, response.first.profiles.size)
        assertEquals(4, response.first.unsupportedCount)
        assertEquals(3, response.first.unsupportedReasons["MANAGED_UNSUPPORTED_TLS_TRANSPORT"])
        assertEquals("reissued", response.second)
        assertEquals("reissued", l.gate().proof("owner-A"))
        assertTrue(response.first.profiles.all { it.security == StreamSecurity.REALITY })
    }

    @Test fun mixedFeedNeverRecoversFromActualDenialOrMalformedSkippedRows() = kotlinx.coroutines.runBlocking {
        val l = Ledger(); val g = l.gate()
        for (marker in listOf("X-Hwid-Max-Devices-Reached", "X-Hwid-Blocked")) {
            assertTrue(runCatching { readManaged(g,l,200,mapOf(marker to "true"),mixedFeed()) }.isFailure)
            assertNull(g.proof("owner-A"))
        }
        val broken = listOf(
            intentionalTls[0].replace("00000000-0000-4000-8000-000000000001", "invalid"),
            intentionalTls[0].replace(":46680", ":0"),
            intentionalTls[0].replace("&type=tcp",""),
            intentionalTls[0].replace("type=tcp","type=unknown"),
            intentionalTls[0].replace("#Madrid","&allowInsecure=true#Madrid"),
            intentionalTls[0].replace("#Madrid","&unknownOption=yes#Madrid"),
            intentionalTls[0].replace("#Madrid","#Sweden"),
            intentionalTls[0].replace("#Madrid","&sni=duplicate.invalid#Madrid"),
            intentionalTls[1].replace("mode=multi","mode=invalid"),
            intentionalTls[2].replace("path=%2Ftest","path=%2F%2Ftest"),
            "hysteria2://broken")
        for (line in broken) {
            val result = readManaged(g,l,200,emptyMap(),goodBody+"\n"+line)
            assertFalse(result.first.isComplete)
            assertNull(result.second)
        }
        val foreign = SubscriptionParser.parseAccount(mixedFeed(), "https://foreign.invalid/sub")
        assertNull(g.refresh("owner-A", { true }, { fail() }) { foreign }.second)
        assertNull(g.proof("owner-A"))
        assertTrue(runCatching { readManaged(g,l,206,emptyMap(),mixedFeed()) }.isFailure)
        assertNull(g.proof("owner-A"))
    }

    @Test fun panelDenialOn200Or404InvalidatesCacheAndSurvivesProcessRestart() {
        for ((code,headers) in listOf(200 to mapOf("X-Hwid-Blocked" to "true"),
            404 to mapOf("X-Hwid-Max-Devices-Reached" to "true"))) {
            val l=Ledger(); val g=l.gate()
            assertEquals(ManagedFeedGate.LEGACY,g.proof("owner-A"))
            assertThrows(SubscriptionHttpException::class.java) {
                kotlinx.coroutines.runBlocking { readManaged(g,l,code,headers) } }
            assertNull(g.proof("owner-A")); assertNull(l.gate().proof("owner-A"))
            assertEquals(ManagedFeedGate.LEGACY,g.proof("owner-B"))
            assertEquals(1,l.purges)
        }
    }

    @Test fun transientFailureDoesNotAuthorizeForgetOrPurge() {
        val l=Ledger(); val g=l.gate()
        for (pair in listOf(503 to emptyMap(),403 to emptyMap(),400 to mapOf("X-Hwid-Not-Supported" to "true"))) {
            assertThrows(SubscriptionHttpException::class.java) {
                kotlinx.coroutines.runBlocking { readManaged(g,l,pair.first,pair.second) } }
            assertEquals(ManagedFeedGate.LEGACY,g.proof("owner-A")); assertEquals(0,l.purges)
        }
        assertThrows(SubscriptionHttpException::class.java) { kotlinx.coroutines.runBlocking {
            readManaged(g,l,403,mapOf("X-Hwid-Blocked" to "true")) } }
        assertThrows(SubscriptionHttpException::class.java) { kotlinx.coroutines.runBlocking { readManaged(g,l,503,emptyMap()) } }
        assertNull(g.proof("owner-A")); assertEquals(1,l.purges)
    }

    @Test fun onlyFreshCoherentTrustedDownloadUnlocksNewGeneration() = kotlinx.coroutines.runBlocking {
        val l=Ledger(); val g=l.gate()
        runCatching { readManaged(g,l,403,mapOf("X-Hwid-Limit" to "true")) }
        for (body in listOf("", "broken", goodBody+"\nbroken")) {
            try { assertNull(readManaged(g,l,200,emptyMap(),body).second) }
            catch (e: IllegalArgumentException) { assertTrue(body.isBlank() || body == "broken") }
            assertNull(g.proof("owner-A"))
        }
        val foreign = SubscriptionParser.parseResult(goodBody)
        assertNull(g.refresh("owner-A",{true},{fail()}) { foreign }.second)
        assertEquals("reissued",readManaged(g,l,200,emptyMap()).second)
        assertEquals("reissued",l.gate().proof("owner-A")); assertEquals(1,l.purges)
    }

    @Test fun cannotUnlockAfterAccountSwitchOrFailedPersistence() = kotlinx.coroutines.runBlocking {
        val l=Ledger(); val g=l.gate()
        runCatching { readManaged(g,l,403,mapOf("X-Hwid-Blocked" to "true")) }
        var checks=0
        assertTrue(runCatching { readManaged(g,l,200,emptyMap(),current={ ++checks==1 }) }.isFailure)
        assertNull(g.proof("owner-A"))
        l.persisted=false
        assertTrue(runCatching { readManaged(g,l,200,emptyMap()) }.isFailure)
        assertNull(g.proof("owner-A")); assertNull(l.gate().proof("owner-A"))
    }

    @Test fun managedAndImportedFeedsRemainSeparateOnExplicitSuccessHeaders() {
        val c=SubscriptionClient(openConnection={u -> Connection(u,200,mapOf("X-Hwid-Blocked" to "true"),goodBody)})
        assertEquals(goodBody,c.fetch("https://external.example.invalid/import"))
        assertThrows(SubscriptionHttpException::class.java) { c.fetchManaged(feedUrl,device) }
    }

    @Test fun queuedManualAndSmartRequestsCannotSurviveDenyAndRegrantButImportsAreUnaffected() = kotlinx.coroutines.runBlocking {
        val l=Ledger(); val g=l.gate()
        val manual=VpnConnectionRequest(ConnectionTarget(profileKey="my-selected-route"),null,emptyList(),false,
            ConnectionRoutingRules(),binding="owner-A",managedProof=g.proof("owner-A"))
        val smart=manual.copy(target=ConnectionTarget().homeSmart(),smart=true)
        val imported=manual.copy(target=ConnectionTarget(sourceId="imported-A"),binding=null,managedProof=null)
        assertTrue(manual.matchesFeedGrant("owner-A",g.proof("owner-A")))
        runCatching { readManaged(g,l,403,mapOf("X-Hwid-Blocked" to "true")) }
        for(r in listOf(manual,smart)) assertFalse(r.matchesFeedGrant("owner-A",g.proof("owner-A")))
        assertTrue(imported.matchesFeedGrant(null,null))
        val fresh=readManaged(g,l,200,emptyMap()).second
        assertFalse(manual.matchesFeedGrant("owner-A",fresh)); assertFalse(smart.matchesFeedGrant("owner-A",fresh))
        assertTrue(manual.copy(managedProof=fresh).matchesFeedGrant("owner-A",fresh))
        assertFalse(manual.copy(managedProof=fresh).matchesFeedGrant("owner-B",fresh))
    }

    @Test fun leaseTimingOutDuringRequestDoesNotDiscardDefinitiveDenyForSameSession() {
        val l=Ledger(); val g=l.gate()
        var access=true
        assertThrows(SubscriptionHttpException::class.java) {
            kotlinx.coroutines.runBlocking {
                g.refresh("owner-A",{access},{l.purges++}, {true}) {
                    access=false
                    throw SubscriptionHttpException(403,SubscriptionHwidFailure.BLOCKED)
                }
            }
        }
        assertNull(g.proof("owner-A")); assertEquals(1,l.purges)
    }

    @Test fun explicitDenyCancelsManagedProbeWithoutCancellingFollowingImport() = kotlinx.coroutines.runBlocking {
        val auth = kotlinx.coroutines.flow.MutableStateFlow(true)
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        var inFlightCancelled = false
        var processedImport = false
        val mixedScan = launch {
            val result = probeWhileAuthorized({auth.value},
                auth.map { Unit }) {
                try { started.complete(Unit); kotlinx.coroutines.awaitCancellation() }
                finally { inFlightCancelled = true }
            }
            assertNull(result)
            processedImport = true
        }
        started.await()
        auth.value = false
        mixedScan.join()
        assertTrue(inFlightCancelled)
        assertTrue(processedImport)
        assertNull(probeWhileAuthorized({false}, auth.map { Unit }) { fail("old grant sent probe") })
    }
}
