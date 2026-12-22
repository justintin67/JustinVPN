package com.example.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartConnectAdaptiveHistoryTest {
    private fun profile(port: Int, transport: String = "xhttp") = VlessRealityProfile(
        uuid = "00000000-0000-4000-8000-000000000001",
        address = "example.com",
        port = port,
        fingerprint = "chrome",
        publicKey = "test-key",
        shortId = "abcd",
        serverName = "www.cloudflare.com",
        spiderX = "/",
        transport = transport
    )

    @Test fun unknownProfilesRetainOriginalOrder() {
        val a = profile(46676, "tcp")
        val b = profile(46682)
        assertEquals(listOf(b, a), SmartConnectProfileOrder.order(listOf(a, b)))
    }

    @Test fun stableProfileBeatsRecentlySuccessfulButFlakyProfile() {
        var now = 1_000_000L
        val history = SmartConnectAdaptiveHistory { now }
        val flaky = profile(46679)
        val stable = profile(46682)
        history.markSucceeded(flaky)
        history.markFailed(flaky)
        history.markSucceeded(stable)
        history.markSucceeded(stable)
        val order = SmartConnectProfileOrder.order(
            listOf(flaky, stable),
            preferredKey = SmartConnectProfileKey.of(flaky),
            coolingDownKeys = history.coolingDownKeys(),
            reliabilityScores = history.reliabilityScores()
        )
        assertEquals(listOf(stable, flaky), order)
        now += 120_001L
        // Reputation continues to help after the short cooldown has expired.
        val afterCooldown = SmartConnectProfileOrder.order(
            listOf(flaky, stable),
            preferredKey = SmartConnectProfileKey.of(flaky),
            coolingDownKeys = history.coolingDownKeys(),
            reliabilityScores = history.reliabilityScores()
        )
        assertEquals(listOf(stable, flaky), afterCooldown)
    }

    @Test fun cooldownSurvivesProcessRestartAndEventuallyExpires() {
        var now = 5_000_000L
        val original = SmartConnectAdaptiveHistory { now }
        val a = profile(46679)
        original.markFailed(a)
        val restored = SmartConnectAdaptiveHistory { now }
        restored.restore(original.serialize())
        assertTrue(SmartConnectProfileKey.of(a) in restored.coolingDownKeys())
        now += 120_001L
        assertFalse(SmartConnectProfileKey.of(a) in restored.coolingDownKeys())
    }

    @Test fun repeatedFailuresIncreaseCooldownWithoutRemovingCandidate() {
        var now = 10_000_000L
        val history = SmartConnectAdaptiveHistory { now }
        val a = profile(46679)
        val b = profile(46682)
        history.markFailed(a)
        now += 121_000L
        history.markFailed(a)
        now += 121_000L
        assertTrue(SmartConnectProfileKey.of(a) in history.coolingDownKeys())
        assertEquals(listOf(b, a), SmartConnectProfileOrder.order(
            listOf(a, b), coolingDownKeys = history.coolingDownKeys(),
            reliabilityScores = history.reliabilityScores()
        ))
        val only = SmartConnectAttemptQueue(
            listOf(a), coolingDownKeys = history.coolingDownKeys(),
            reliabilityScores = history.reliabilityScores()
        )
        assertEquals(a, only.nextCandidate())
        now += 600_000L
        assertFalse(SmartConnectProfileKey.of(a) in history.coolingDownKeys())
    }

    @Test fun aSuccessfulAttemptClearsBackoffAndResetsStreak() {
        var now = 2_000_000L
        val history = SmartConnectAdaptiveHistory { now }
        val a = profile(46679)
        history.markFailed(a)
        history.markFailed(a)
        assertTrue(history.coolingDownKeys().isNotEmpty())
        history.markSucceeded(a)
        assertTrue(history.coolingDownKeys().isEmpty())
        history.markFailed(a)
        now += 120_001L
        assertTrue(history.coolingDownKeys().isEmpty())
    }

    @Test fun corruptAndObsoleteDataIsIgnored() {
        val h = SmartConnectAdaptiveHistory { 100_000_000L }
        h.restore("broken|1|1|1|0|0\n" + "z".repeat(64) + "|2|1|0|999|1200")
        assertTrue(h.reliabilityScores().isEmpty())
        val old = SmartConnectAdaptiveHistory { 1_000L }
        old.markFailed(profile(46679))
        h.restore(old.serialize())
        assertTrue(h.reliabilityScores().isNotEmpty())
        val expired = SmartConnectAdaptiveHistory { 1_000L + 15L * 24L * 60L * 60L * 1000L }
        expired.restore(old.serialize())
        assertTrue(expired.reliabilityScores().isEmpty())
    }

    @Test fun changedCredentialsDoNotInheritReputation() {
        val a = profile(46679)
        val changed = a.copy(publicKey = "new-test-key")
        val history = SmartConnectAdaptiveHistory { 9_000_000L }
        history.markFailed(a)
        assertFalse(SmartConnectProfileKey.of(changed) in history.coolingDownKeys())
        assertFalse(history.reliabilityScores().containsKey(SmartConnectProfileKey.of(changed)))
    }

    @Test fun invalidProfilesAreFilteredBeforeRanking() {
        val invalid = profile(0).copy(uuid = "", address = "")
        val valid = profile(46682)
        assertEquals(listOf(valid), SmartConnectProfileOrder.order(
            listOf(invalid, valid),
            preferredKey = SmartConnectProfileKey.of(invalid),
            reliabilityScores = mapOf(SmartConnectProfileKey.of(invalid) to 40)
        ))
    }

    @Test fun scoreNeverOverridesAnActiveCooldown() {
        val a = profile(46679)
        val b = profile(46682)
        val keyA = SmartConnectProfileKey.of(a)
        val keyB = SmartConnectProfileKey.of(b)
        assertEquals(listOf(b, a), SmartConnectProfileOrder.order(
            listOf(a, b),
            preferredKey = keyA,
            coolingDownKeys = setOf(keyA),
            reliabilityScores = mapOf(keyA to 40, keyB to 0)
        ))
    }
}
