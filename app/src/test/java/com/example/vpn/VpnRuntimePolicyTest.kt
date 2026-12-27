package com.example.vpn

import org.junit.Assert.*
import org.junit.Test

class VpnRuntimePolicyTest {
    @Test fun wifiPreparationFailsAtMostFiveTimesAndOnlyNewWifiEpochRearmsIt() {
        val budget = WifiPreparationBudget()
        repeat(RecoverySession.MAX_RETRIES) { i ->
            assertEquals(WifiPreparationBudget.Claim.ALLOWED, budget.claim(1000L + i, 1))
        }
        assertEquals(WifiPreparationBudget.Claim.EXHAUSTED, budget.claim(2000, 1))
        repeat(100) { assertEquals(WifiPreparationBudget.Claim.WAIT, budget.claim(3000, 1)) }
        assertEquals(WifiPreparationBudget.Claim.ALLOWED, budget.claim(4000, 2))
        repeat(RecoverySession.MAX_RETRIES - 1) { budget.claim(4000,2) }
        assertEquals(WifiPreparationBudget.Claim.EXHAUSTED,budget.claim(4000,2))
        budget.rearm()
        assertEquals(WifiPreparationBudget.Claim.ALLOWED,budget.claim(4000,2))
    }

    @Test fun wifiPreparationAlsoExpiresBeforeAttemptCountIsReached() {
        val budget = WifiPreparationBudget()
        assertEquals(WifiPreparationBudget.Claim.ALLOWED, budget.claim(1000, 9))
        assertEquals(WifiPreparationBudget.Claim.EXHAUSTED, budget.claim(1000 + RecoverySession.MAX_WAIT_MS, 9))
        assertEquals(WifiPreparationBudget.Claim.WAIT, budget.claim(1000 + RecoverySession.MAX_WAIT_MS + 1, 9))
    }

    @Test fun cleanupTimeoutDoesNotCancelNativeWorkerOrPermitSecondCore() = kotlinx.coroutines.runBlocking {
        val gate = NativeLifecycleGate()
        val simulatedBlockedNative = kotlinx.coroutines.CompletableDeferred<Unit>()
        assertTrue(gate.permitsStart())
        assertFalse(gate.observeCleanup(simulatedBlockedNative, 30))
        assertFalse(simulatedBlockedNative.isCancelled)
        assertFalse(simulatedBlockedNative.isCompleted)
        assertTrue(gate.quarantine())
        assertFalse(gate.permitsStart())
        assertFalse(gate.quarantine())
        simulatedBlockedNative.complete(Unit)
        assertTrue(gate.observeCleanup(simulatedBlockedNative, 30))
        assertFalse(gate.permitsStart()) // late callback/completion cannot rearm this process
        assertEquals(HomeAction.NONE, homeAction(com.example.data.model.ConnectionStatus.NATIVE_FAILED, false, false))
        assertTrue(NativeLifecycleGate().permitsStart()) // independent process lifecycle only
    }

    @Test fun cleanNativeShutdownBeforeDeadlineDoesNotQuarantine() = kotlinx.coroutines.runBlocking {
        val gate = NativeLifecycleGate()
        val finished = kotlinx.coroutines.CompletableDeferred<Unit>(Unit)
        assertTrue(gate.observeCleanup(finished, 30))
        assertTrue(gate.permitsStart())
    }

    @Test fun delayedDestroyCannotAdvertiseDisconnectOrPermitReplacementCore() = kotlinx.coroutines.runBlocking {
        val gate = NativeLifecycleGate()
        val nativeShutdown = kotlinx.coroutines.CompletableDeferred<Unit>()
        val ticket = checkNotNull(gate.beginDestroy())
        assertFalse(gate.canStartController())
        assertNull(gate.finishDestroy(ticket,nativeShutdown))
        assertNull(gate.beginDestroy()) // replacement service cannot claim the old retirement
        nativeShutdown.complete(Unit)
        assertEquals(com.example.data.model.ConnectionStatus.DISCONNECTED,gate.finishDestroy(ticket,nativeShutdown))
        assertFalse(ticket.completed.isCompleted) // service publishes its state before waking replacement
        ticket.completed.complete(Unit)
        assertTrue(gate.canStartController())
        val next = checkNotNull(gate.beginDestroy())
        assertNull(gate.finishDestroy(ticket,nativeShutdown)) // stale owner's callback
        assertSame(next,gate.pendingDestroy())
        assertFalse(gate.canStartController())
    }

    @Test fun delayedDestroyWatchdogNeverPublishesDisconnectedOnLateCleanup() = kotlinx.coroutines.runBlocking {
        val gate = NativeLifecycleGate()
        val nativeShutdown = kotlinx.coroutines.CompletableDeferred<Unit>()
        val ticket = checkNotNull(gate.beginDestroy())
        assertFalse(gate.observeCleanup(nativeShutdown,20))
        gate.quarantine()
        assertFalse(gate.canStartController())
        assertNull(gate.finishDestroy(ticket,nativeShutdown))
        nativeShutdown.complete(Unit)
        assertEquals(com.example.data.model.ConnectionStatus.NATIVE_FAILED,gate.finishDestroy(ticket,nativeShutdown))
        assertFalse(gate.canStartController())
    }

    @Test fun manualDisconnectDoesNotImmediatelyReconnectOnSameWifi() {
        val gate = WifiAutoConnectGate()
        assertTrue(gate.update(setOf("wifi-a")))
        gate.pause(setOf("wifi-a"))
        repeat(10) { assertFalse(gate.update(setOf("wifi-a"))) }
        assertFalse(gate.update(emptySet()))
        assertFalse(gate.update(setOf("wifi-a")))
        gate.lost("wifi-a")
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
        assertFalse(gate.update(setOf("wifi-a")))
        gate.lost("wifi-a")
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


    @Test fun initialManualOrSmartFailureNeverBecomesOrdinaryRecovery() {
        for (setting in listOf(false, true)) {
            val r = RecoverySession()
            r.beginInitial()
            assertFalse(r.waitForRetry(100, setting, false))
            assertFalse(r.claim(1000, setting, false))
            assertFalse(r.beginRestored(false, false))
        }
    }

    @Test fun verifiedRecoveryHasFiniteBudgetAndCanBeCancelledInBackoff() {
        val r = RecoverySession()
        r.beginInitial(); r.verified()
        assertTrue(r.waitForRetry(1000, true, false))
        assertEquals(HomeAction.STOP, homeAction(com.example.data.model.ConnectionStatus.DISCONNECTED, true, false))
        repeat(RecoverySession.MAX_RETRIES) { i -> assertTrue(r.claim(1001L + i, true, false)) }
        assertFalse(r.waitForRetry(2000, true, false))
        r.verified()
        assertTrue(r.waitForRetry(2000, true, false))
        r.stop()
        assertFalse(r.claim(3000, true, false))
        assertFalse(r.waitForRetry(4000, true, false))
    }

    @Test fun noNetworkDeadlineAndSettingOffRemainTerminal() {
        val r = RecoverySession()
        assertTrue(r.beginRestored(false, true))
        assertTrue(r.waitForRetry(1000, true, false))
        assertTrue(r.allowed(1000 + RecoverySession.MAX_WAIT_MS - 1, true, false))
        assertFalse(r.allowed(1000 + RecoverySession.MAX_WAIT_MS, true, false))
        assertFalse(r.allowed(1001, false, false))
        r.stop()
        assertFalse(r.beginRestored(false, false))
    }

    @Test fun systemPolicyDoesNotGrantUnverifiedOrdinaryRecovery() {
        val r = RecoverySession()
        assertTrue(r.beginRestored(true, false))
        repeat(20) { assertTrue(r.claim(it * 300_000L, false, true)) }
        assertFalse(r.waitForRetry(8_000_000, true, false))
        r.stop()
        assertFalse(r.claim(9_000_000, false, true))
    }

    @Test fun delayedResolutionCannotReviveStoppedOrOldNetworkGeneration() {
        for (wifi in listOf(false, true)) {
            val ticket = RecoveryTicket(8, wifi, 2)
            assertTrue(ticket.current(8, 2, false, false))
            assertFalse(ticket.current(9, 2, false, false))
            assertFalse(ticket.current(8, 3, false, false))
            assertFalse(ticket.current(8, 2, true, false))
            assertFalse(ticket.current(8, 2, false, true))
        }
    }
}
