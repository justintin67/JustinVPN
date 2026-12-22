package com.example.vpn

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomDomainRoutingConfigTest {
    private fun profile() = VlessRealityProfile(
        uuid = "test-uuid", address = "example.net", port = 443,
        fingerprint = "chrome", flow = "", publicKey = "test-key",
        shortId = "12345678", serverName = "example.net", spiderX = "/"
    )

    @Test fun directDomainPrecedesRuAndProxyRules() {
        val root = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(
            profile(), ruBypassEnabled = true,
            directDomains = setOf("B.EXAMPLE.COM", "example.org", "https://invalid.com")
        ))
        val rules = root.getJSONObject("routing").getJSONArray("rules")
        val first = rules.getJSONObject(0)
        assertEquals("direct", first.getString("outboundTag"))
        assertEquals("domain:b.example.com", first.getJSONArray("domain").getString(0))
        assertEquals("domain:example.org", first.getJSONArray("domain").getString(1))
        assertEquals("direct", rules.getJSONObject(1).getString("outboundTag"))
        assertEquals("proxy", rules.getJSONObject(rules.length() - 1).getString("outboundTag"))
        val sniff = root.getJSONArray("inbounds").getJSONObject(0).getJSONObject("sniffing")
        assertTrue(sniff.getBoolean("routeOnly"))
    }

    @Test fun defaultConfigDoesNotEnableSniffing() {
        val root = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile()))
        assertFalse(root.getJSONArray("inbounds").getJSONObject(0).has("sniffing"))
    }

    @Test fun probeIsAuthenticatedAndUsesOnlyTheVpnForAllowedHosts() {
        val probe = XrayConnectivityProbe(41234, "test-password")
        val root = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(
            profile(),
            directDomains = setOf(XrayConnectivityProbe.PRIMARY_HOST),
            connectivityProbe = probe
        ))
        val inbound = root.getJSONArray("inbounds").getJSONObject(1)
        assertEquals("http", inbound.getString("protocol"))
        assertEquals("127.0.0.1", inbound.getString("listen"))
        assertEquals(probe.port, inbound.getInt("port"))
        val settings = inbound.getJSONObject("settings")
        assertFalse(settings.getBoolean("allowTransparent"))
        val account = settings.getJSONArray("accounts").getJSONObject(0)
        assertEquals(XrayConnectivityProbe.USER, account.getString("user"))
        assertEquals(probe.password, account.getString("pass"))

        val tag = inbound.getString("tag")
        val rules = root.getJSONObject("routing").getJSONArray("rules")
        val allow = rules.getJSONObject(0)
        assertEquals(tag, allow.getJSONArray("inboundTag").getString(0))
        assertEquals("443", allow.getString("port"))
        val hosts = allow.getJSONArray("domain")
        assertEquals(2, hosts.length())
        assertEquals("full:${XrayConnectivityProbe.PRIMARY_HOST}", hosts.getString(0))
        assertEquals("full:${XrayConnectivityProbe.FALLBACK_HOST}", hosts.getString(1))
        assertEquals("proxy", allow.getString("outboundTag"))

        val block = rules.getJSONObject(1)
        assertEquals(tag, block.getJSONArray("inboundTag").getString(0))
        val blackhole = root.getJSONArray("outbounds").getJSONObject(2)
        assertEquals("blackhole", blackhole.getString("protocol"))
        assertEquals(blackhole.getString("tag"), block.getString("outboundTag"))
        assertEquals("direct", rules.getJSONObject(2).getString("outboundTag"))
    }
}
