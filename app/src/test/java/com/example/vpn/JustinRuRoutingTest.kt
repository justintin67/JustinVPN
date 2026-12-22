package com.example.vpn

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JustinRuRoutingTest {
    private fun profile() = VlessRealityProfile(
        uuid = "routing-test-uuid", address = "example.net", port = 443,
        fingerprint = "chrome", flow = "", publicKey = "test-key",
        shortId = "12345678", serverName = "example.net", spiderX = "/"
    )

    @Test fun smartRuAloneEnablesRouteOnlySniffing() {
        val root = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile(), ruBypassEnabled = true))
        val sniff = root.getJSONArray("inbounds").getJSONObject(0).getJSONObject("sniffing")
        assertTrue(sniff.getBoolean("enabled"))
        assertTrue(sniff.getBoolean("routeOnly"))
        assertEquals(listOf("http", "tls", "quic"), sniff.getJSONArray("destOverride").let {
            List(it.length(), it::getString)
        })
    }

    @Test fun rejectedCustomInputDoesNotTurnOnSniffing() {
        val root = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile(), directDomains = setOf("https://invalid.example")))
        assertFalse(root.getJSONArray("inbounds").getJSONObject(0).has("sniffing"))
        assertEquals(1, root.getJSONObject("routing").getJSONArray("rules").length())
    }

    @Test fun happAndAndroidHaveExactlyTheSameReviewedDomainRules() {
        val path = System.getProperty("justin.routing.profile")
            ?: File("../routing/Justin-RU-Routing.happ.json").takeIf { it.isFile }?.path
            ?: "routing/Justin-RU-Routing.happ.json"
        val happ = JSONObject(File(path).readText())
        val list = happ.getJSONArray("DirectSites")
        val expected = List(list.length(), list::getString)
        assertEquals(expected, JustinRuRoutingDomains.rules)
        val config = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile(), ruBypassEnabled = true))
        val actual = config.getJSONObject("routing").getJSONArray("rules").getJSONObject(0).getJSONArray("domain")
        assertEquals(expected, List(actual.length(), actual::getString))
        assertEquals("true", happ.getString("GlobalProxy"))
        assertEquals(0, happ.getJSONArray("DirectIp").length())
    }

    @Test fun unknownAndLookalikeDomainsUseTheProxy() {
        val rules = JustinRuRoutingDomains.rules
        fun direct(host: String) = rules.any { rule ->
            val name = rule.substringAfter(':')
            if (rule.startsWith("full:")) host == name else host == name || host.endsWith(".$name")
        }
        for (host in listOf("vk.ru", "api.vk.com", "r1.vkuservideo.ru", "esia.gosuslugi.ru", "school.gosuslugi.ru", "culture.gosuslugi.ru", "school.mos.ru")) {
            assertTrue(host, direct(host))
        }
        for (host in listOf("not-vk.ru", "vk.ru.attacker.example", "gosuslugi.ru.attacker.example", "gosuslugi-login.example", "unreviewed.ru", "youtube.com", "storage.googleapis.com", "bucket.storage.yandexcloud.net")) {
            assertFalse(host, direct(host))
        }
        assertTrue(direct("stacks.vk-portal.net"))
        assertFalse(direct("other.vk-portal.net"))
        assertFalse(direct("child.stacks.vk-portal.net"))
        val root = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile(), ruBypassEnabled = true))
        val all = root.getJSONObject("routing").getJSONArray("rules")
        assertEquals("proxy", all.getJSONObject(all.length() - 1).getString("outboundTag"))
    }

    @Test fun newRoutingProfileEnablesSmartRuAndCopiesOtherSharedSettings() {
        val shared = ConnectionRoutingRules(smartRu = false, directDomains = setOf("example.test"),
            splitApps = true, bypassPackages = setOf("com.example.shop"))
        val created = RoutingProfiles().create("New", shared)
        assertTrue(created.profiles.single().rules.smartRu)
        assertEquals(shared.copy(smartRu = true, directDomains = emptySet()), created.profiles.single().rules)
        assertFalse(shared.smartRu)
    }

    @Test fun creationNeverReenablesAnExistingDisabledProfile() {
        val off = ConnectionRoutingRules(smartRu = false)
        val old = RoutingProfile("old", "Existing", off)
        val created = RoutingProfiles(separate = true, profiles = listOf(old), assignments = mapOf("source" to "old"))
            .create("New", off)
        val restored = RoutingProfilesSettings.decode(RoutingProfilesSettings.encode(created))
        assertFalse(restored.profiles.first().rules.smartRu)
        assertTrue(restored.profiles.last().rules.smartRu)
        assertEquals("old", restored.assignments["source"])
        assertEquals(off, restored.resolve("source", off))
    }

    @Test fun invalidCreationAndProfileLimitCannotChangeExistingSettings() {
        val off = ConnectionRoutingRules(smartRu = false)
        val initial = RoutingProfiles()
        assertSame(initial, initial.create("   ", off))
        val full = initial.copy(profiles = List(32) { RoutingProfile("$it", "Name", off) })
        assertSame(full, full.create("New", off))
    }

    @Test fun existingSavedFalseStaysFalseAcrossSerialization() {
        val old = RoutingProfiles(profiles = listOf(RoutingProfile("old", "Existing", ConnectionRoutingRules(smartRu = false))))
        assertFalse(RoutingProfilesSettings.decode(RoutingProfilesSettings.encode(old)).profiles.single().rules.smartRu)
    }
}
