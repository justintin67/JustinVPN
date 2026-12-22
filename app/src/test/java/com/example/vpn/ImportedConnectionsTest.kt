package com.example.vpn

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class ImportedConnectionsTest {
    private val link = "vless://00000000-0000-4000-8000-000000000001@node.example.test:443" +
        "?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=site.example.test"
    private val loader = ImportedSubscriptionLoader()

    @Test fun mixedSubscriptionIsFilteredInBothPlainAndBase64Formats() {
        val mixed = listOf(link.replace("type=tcp", "type=raw"),
            link.replace("type=tcp", "type=xhttp") + "&path=%2Ftransport",
            link.replace("type=tcp", "type=grpc") + "&serviceName=example",
            "trojan://example", "hysteria2://unsupported-example", "ss://example", "happ://routing/onadd/fixture",
            "://routing/off", link.replace("security=reality", "security=none"),
            link.replace("type=tcp", "type=xhttp") + "&extra=%7B%22unimplemented%22%3Atrue%7D"
        ).joinToString("\n")
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(mixed.toByteArray(StandardCharsets.UTF_8))
        for (input in listOf(mixed, encoded)) {
            val result = loader.parse(input)
            assertEquals(listOf("tcp", "xhttp", "grpc"), result.profiles.map { it.transport })
            assertEquals(7, result.unsupportedCount)
            assertFalse(result.isComplete) // A rejected XHTTP configuration cannot prove deletion.
        }
    }

    @Test fun unsupportedSubscriptionCannotReplaceAWorkingGroup() {
        val data = "trojan://fixture\nss://fixture"
        val encoded = Base64.getEncoder().encodeToString(data.toByteArray())
        for (body in listOf(data, encoded)) {
            assertEquals(ImportError.NO_SUPPORTED_PROFILES,
                assertThrows(SubscriptionImportException::class.java) { loader.parse(body) }.error)
        }
    }

    @Test fun aPartialUpdateKeepsPriorProfilesInThatSubscriptionOnly() {
        val old = loader.parse(link).profiles.single().copy(port = 8443)
        val otherSubscription = listOf(loader.parse(link).profiles.single().copy(port = 9443))
        val incoming = loader.parse("$link\nvless://bad%ZZ")
        val partial = SubscriptionRefreshPolicy.reconcile(listOf(old), incoming)
        assertEquals(listOf(443, 8443), partial.map { it.port })
        assertEquals(listOf(9443), otherSubscription.map { it.port })
        assertEquals(listOf(443), SubscriptionRefreshPolicy.reconcile(partial, loader.parse(link)).map { it.port })
        for (invalid in listOf("", "<html>error</html>", "vless://bad%ZZ")) {
            val error = assertThrows(SubscriptionImportException::class.java) { loader.parse(invalid) }
            assertEquals(ImportError.NO_SUPPORTED_PROFILES, error.error)
        }
    }

    @Test fun tlsUrlValidationRejectsUnexpectedSchemesAndEmbeddedCredentials() {
        assertEquals("https://node.example.test:2096/path?token=test", loader.subscriptionUrl(" https://node.example.test:2096/path?token=test "))
        for (value in listOf("http://node.example.test/", "https://user:secret@node.example.test/", "https://node.example.test/#secret",
            "https:///missing", "https://node.example.test:0/", "https://node.example.test:65536/")) {
            val error = assertThrows(SubscriptionImportException::class.java) { loader.subscriptionUrl(value) }
            assertEquals(ImportError.INVALID_URL, error.error)
            assertFalse(error.stackTraceToString().contains("node.example.test"))
        }
    }

    @Test fun manualGrpcKeepsEscapedParametersAndAnEmptyShortId() {
        val input = ManualVlessInput(
            ManualTransport.GRPC, "00000000-0000-4000-8000-000000000001",
            "2001:db8::1", "443", "test-key", "site.example.test", "", "chrome",
            "", "", "", "", "service+/test", "site.example.test", true
        )
        val profile = loader.parse(input.shareLink()).profiles.single()
        assertEquals("grpc", profile.transport)
        assertEquals("service+/test", profile.grpcServiceName)
        assertTrue(profile.grpcMultiMode)
        assertEquals("", profile.shortId)
        assertEquals("2001:db8::1", profile.address.removeSurrounding("[", "]"))
    }

    @Test fun countryRequiresAnExplicitIsoCodeInTheManagedLabel() {
        val endpoint = loader.parse("$link#cc%3DSE%7CStockholm").profiles.single()
        assertEquals("SE", SubscriptionDisplayText.managedCountry(endpoint.label))
        assertNull(SubscriptionDisplayText.managedCountry("🇸🇪 Test server"))
        assertNull(SubscriptionDisplayText.managedCountry("cc=ZZ|Unknown"))
        assertEquals(endpoint.label, VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(endpoint)).label)
        assertFalse(endpoint.toString().contains("node.example.test"))
    }

    @Test fun managedCountryAndManualSelectionSurviveConfigRefresh() {
        val old = loader.parse("$link#cc%3DSE%7CStockholm").profiles.single()
        val refreshed = old.copy(publicKey = "new-key", label = "cc=SE|New name")
        val manual = old.copy(label = "test")
        assertEquals(SubscriptionRefreshPolicy.selectionKey(old), SubscriptionRefreshPolicy.selectionKey(refreshed))
        assertNotEquals(SmartConnectProfileKey.of(old), SmartConnectProfileKey.of(refreshed))
        assertTrue(ConnectionTarget(country = "SE").matchesManagedProfile(refreshed))
        assertFalse(ConnectionTarget(country = "US").matchesManagedProfile(refreshed))
        assertTrue(ConnectionTarget().matchesManagedProfile(manual))
        assertFalse(ConnectionTarget().matchesManagedProfile(refreshed))
    }

    @Test fun providerRoutingDirectivesAloneCannotEmptyAWorkingSubscription() {
        assertThrows(SubscriptionImportException::class.java) {
            loader.parse("happ://routing/onadd/fixture")
        }
    }

    @Test fun independentRoutingProfilesUseSharedRulesWhenDisabledOrUnassigned() {
        val shared = ConnectionRoutingRules(directDomains = setOf("example.test"))
        val justinRules = shared.copy(smartRu = true, directDomains = setOf("ozon.ru"))
        val otherRules = shared.copy(splitApps = true, bypassPackages = setOf("com.example.shop"))
        val initial = RoutingProfiles(separate = true, profiles = listOf(
            RoutingProfile("a", "JustinVPN", justinRules), RoutingProfile("b", "Partner", otherRules)
        ))
        val assigned = initial.assign(setOf(JUSTIN_SOURCE_ID), "a").assign(setOf("imported"), "b")
        val restored = RoutingProfilesSettings.decode(RoutingProfilesSettings.encode(assigned))
        assertEquals(justinRules.copy(directDomains = justinRules.directDomains + shared.directDomains), restored.resolve(JUSTIN_SOURCE_ID, shared))
        assertEquals(otherRules.copy(directDomains = shared.directDomains), restored.resolve("imported", shared))
        assertEquals(shared, restored.resolve("unknown", shared))
        assertEquals(shared, restored.copy(separate = false).resolve("imported", shared))
        assertEquals(shared, restored.remove("b").resolve("imported", shared))
        assertEquals(justinRules.copy(directDomains = justinRules.directDomains + shared.directDomains), restored.assign(setOf(JUSTIN_SOURCE_ID, "imported"), "a").resolve("imported", shared))
    }

    @Test fun delayScanPublishesOnlyMeasurementsAtOrBelowThreshold() = runBlocking {
        val profiles = listOf(443, 444, 445, 446, 447).map { port ->
            loader.parse(link).profiles.single().copy(port = port)
        }
        val results = mutableListOf<Long>()
        val visited = mutableListOf<Int>()
        var elapsed = 0L
        ConnectionLatency.scan(profiles, { elapsed }, measure = { p, _ ->
            visited += p.port
            elapsed += 100
            when (p.port) {
                443 -> 510
                444 -> 250
                445 -> 88
                446 -> 500
                else -> 1
            }
        }, publish = { results += requireNotNull(it.milliseconds) }, maxLatencyMs = 500, profileLimit = 4)
        assertEquals(listOf(443, 444, 445, 446), visited)
        assertEquals(listOf(250L, 88L, 500L), results)
        assertEquals(listOf(250L, 88L, 88L), results.indices.map { results.take(it + 1).min() })
    }

    @Test fun delayMeasurementBudgetPreventsProbingEveryProfile() = runBlocking {
        val profiles = List(15) { loader.parse(link).profiles.single().copy(port = 443 + it) }
        val budgets = mutableListOf<Long>()
        var elapsed = 0L
        ConnectionLatency.scan(profiles, { elapsed }, measure = { _, timeout ->
            budgets += timeout
            elapsed += timeout
            null
        }, publish = { fail("Timed out candidates must be omitted") }, maxLatencyMs = 500, budgetMs = 1_200)
        assertEquals(listOf(500L, 500L, 200L), budgets)
    }

    @Test fun rankingUsesLatencyAmongEquallyReliableProfilesAndRetainsFallbacks() {
        val slow = loader.parse(link).profiles.single()
        val fast = slow.copy(port = 8443)
        val unmeasured = slow.copy(port = 9443)
        val candidates = listOf(slow, fast, unmeasured)
        val delays = mapOf(SmartConnectProfileKey.of(slow) to 450L, SmartConnectProfileKey.of(fast) to 70L)
        assertEquals(listOf(fast, slow, unmeasured), SmartConnectProfileOrder.order(candidates, measuredDelays = delays))
        assertEquals(slow, SmartConnectProfileOrder.order(candidates,
            reliabilityScores = mapOf(SmartConnectProfileKey.of(slow) to 1), measuredDelays = delays).first())
    }

    @Test fun isolatedProbeHasNoTunOrDirectOutbound() {
        val profile = loader.parse(link).profiles.single()
        val config = JSONObject(XrayConfigBuilder().buildLatencyProbeConfig(profile, XrayConnectivityProbe(18080, "fixture")))
        val inbounds = config.getJSONArray("inbounds")
        assertEquals(1, inbounds.length())
        assertEquals("127.0.0.1", inbounds.getJSONObject(0).getString("listen"))
        assertEquals("http", inbounds.getJSONObject(0).getString("protocol"))
        val outbounds = config.getJSONArray("outbounds")
        assertEquals(listOf("vless", "blackhole"),
            (0 until outbounds.length()).map { outbounds.getJSONObject(it).getString("protocol") })
    }
}
