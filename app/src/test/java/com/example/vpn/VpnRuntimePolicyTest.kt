package com.example.vpn

import org.junit.Assert.*
import org.junit.Test

class VpnRuntimePolicyTest {
    @Test fun manualDisconnectDoesNotImmediatelyReconnectOnSameWifi() {
        val gate = WifiAutoConnectGate()
        assertTrue(gate.update(setOf("wifi-a")))
        gate.pause(setOf("wifi-a"))
        repeat(10) { assertFalse(gate.update(setOf("wifi-a"))) }
        assertFalse(gate.update(emptySet()))
        assertTrue(gate.update(setOf("wifi-a")))
    }
    @Test fun switchingWifiRearmsWithoutDependingOnSsidOrLocationPermission() {
        val gate = WifiAutoConnectGate(setOf("net-1"))
        assertFalse(gate.update(setOf("net-1")))
        assertTrue(gate.update(setOf("net-1", "net-2")))
    }
    @Test fun pauseStateSurvivesMonitorRecreation() {
        val first = WifiAutoConnectGate()
        first.pause(setOf("x"))
        val restored = WifiAutoConnectGate(first.snapshot())
        assertFalse(restored.update(setOf("x")))
    }
    @Test fun transientWifiValidationLossDoesNotUndoManualPause() {
        val gate = WifiAutoConnectGate(setOf("wifi-a"))
        assertFalse(gate.update(setOf("wifi-a"), emptySet()))
        assertFalse(gate.update(setOf("wifi-a"), setOf("wifi-a")))
        assertFalse(gate.update(emptySet(), emptySet()))
        assertTrue(gate.update(setOf("wifi-a"), setOf("wifi-a")))
    }
    @Test fun retriesBackOffAndResetAfterVerifiedConnection() {
        val retry = ReconnectBackoff()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 32000L, 60000L, 60000L), List(8) { retry.nextDelayMs() })
        retry.reset()
        assertEquals(1000L, retry.nextDelayMs())
    }
    @Test fun runtimePreferencesRoundTripAndKeepExplicitDisabledChoices() {
        val settings = VpnRuntimePreferences(autoWifi = true, scanOnLaunch = false, connectOnLaunch = false,
            reconnect = false, options = VpnRuntimeOptions("9.9.9.9", 1280))
        assertEquals(settings, VpnRuntimeSettings.decode(VpnRuntimeSettings.encode(settings)))
    }
    @Test fun corruptOptionsCannotSetPrivateDnsOrUnsafeMtu() {
        val value = VpnRuntimeSettings.decode("{\"dns\":\"127.0.0.1\",\"mtu\":65535,\"connectOnLaunch\":false}")
        assertEquals(VpnRuntimeOptions(), value.options)
        assertFalse(value.connectOnLaunch)
        assertEquals(VpnRuntimePreferences(), VpnRuntimeSettings.decode("broken"))
        assertThrows(IllegalArgumentException::class.java) { VpnRuntimeOptions("192.168.1.1", 1500) }
        assertThrows(IllegalArgumentException::class.java) { VpnRuntimeOptions(mtu = 1279) }
    }
    @Test fun resumeMetadataDoesNotContainProfileCredentials() {
        val selected = VpnResumeSelection(ConnectionTarget("justinvpn", "FI", "selection-key"), true, true)
        assertEquals(selected, VpnResumeSelection.decode(selected.encode()))
        assertFalse(selected.encode().contains("uuid"))
        assertFalse(selected.encode().contains("password"))
        assertThrows(IllegalArgumentException::class.java) {
            VpnResumeSelection.decode("{\"source\":\"../../other\",\"country\":null,\"key\":null}")
        }
    }
    @Test fun startupCanPreferMeasuredLatencyWithoutChangingNormalSmartConnect() {
        fun profile(port: Int) = VlessRealityProfile("test-uuid", "example.com", port, "chrome", "", "test-key", "1234", "example.com", "/")
        val slow = profile(444); val fast = profile(445)
        val history = mapOf(SmartConnectProfileKey.of(slow) to 100)
        val delays = mapOf(SmartConnectProfileKey.of(slow) to 500L, SmartConnectProfileKey.of(fast) to 50L)
        assertEquals(slow, SmartConnectProfileOrder.order(listOf(slow, fast), reliabilityScores = history, measuredDelays = delays).first())
        assertEquals(fast, SmartConnectProfileOrder.order(listOf(slow, fast), reliabilityScores = history, measuredDelays = delays, preferLowestDelay = true).first())
    }
    @Test fun diagnosticsRulesCannotBecomeAnOpenProxyOrBypassCustomRules() {
        val profile = VlessRealityProfile("test-uuid", "example.com", 443, "chrome", "", "test-key", "1234", "example.com", "/")
        val config = org.json.JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile,
            directDomains = setOf("fi.example.invalid", "example.com"),
            connectivityProbe = XrayConnectivityProbe(18080, "secret"), options = VpnRuntimeOptions("9.9.9.9", 1280),
            diagnosticsOrigin = DiagnosticsOrigin.fromAccountApi("https://fi.example.invalid:8443/"), allowDnsDiagnostic = true))
        assertEquals(1280, config.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").getInt("mtu"))
        val rules = config.getJSONObject("routing").getJSONArray("rules")
        assertEquals("8443", rules.getJSONObject(1).getString("port"))
        assertEquals("full:fi.example.invalid", rules.getJSONObject(1).getJSONArray("domain").getString(0))
        assertEquals("9.9.9.9", rules.getJSONObject(2).getJSONArray("ip").getString(0))
        assertEquals("health-probe-block", rules.getJSONObject(3).getString("outboundTag"))
        assertEquals("direct", rules.getJSONObject(4).getString("outboundTag"))
    }
    @Test fun eachSelectedDnsSurvivesPersistenceAndUsesTheTunnel() {
        val profile = VlessRealityProfile("test-uuid", "example.com", 443, "chrome", "", "test-key", "1234", "example.com", "/")
        for (resolver in VpnRuntimeOptions.DNS_SERVERS) {
            val original = VpnRuntimePreferences(options = VpnRuntimeOptions(resolver, 1400))
            val options = VpnRuntimeSettings.decode(VpnRuntimeSettings.encode(original)).options
            assertEquals(resolver, options.dnsServer)
            val config = org.json.JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile,
                connectivityProbe = XrayConnectivityProbe(18080, "secret"), options = options, allowDnsDiagnostic = true))
            val rules = config.getJSONObject("routing").getJSONArray("rules")
            val dnsRule = rules.getJSONObject(1)
            assertEquals("53", dnsRule.getString("port"))
            assertEquals(resolver, dnsRule.getJSONArray("ip").getString(0))
            assertEquals("proxy", dnsRule.getString("outboundTag"))
            assertEquals("health-probe-block", rules.getJSONObject(2).getString("outboundTag"))
        }
    }

}
