package com.example.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartConnectSelectionHistoryTest {
    private fun profile(port: Int, transport: String = "xhttp", key: String = "pk") =
        VlessRealityProfile(
            uuid = "00000000-0000-4000-8000-000000000001",
            address = "example.com",
            port = port,
            fingerprint = "chrome",
            publicKey = key,
            shortId = "abcd",
            serverName = "www.cloudflare.com",
            spiderX = "/",
            transport = transport
        )

    @Test
    fun lastVerifiedWorkingProfileTakesPriority() {
        val a = profile(46676)
        val b = profile(46679)
        val tcp = profile(46681, "tcp")
        val result = SmartConnectAttemptQueue(
            listOf(a, b, tcp),
            preferredKey = SmartConnectProfileKey.of(tcp)
        )
        assertEquals(listOf(tcp, a, b), listOf(
            result.nextCandidate(), result.nextCandidate(), result.nextCandidate()
        ))
    }

    @Test
    fun failedPreferredProfileIsDemotedUntilCooldownExpires() {
        var now = 1_000L
        val failures = SmartConnectFailureHistory({ now }, 120_000L)
        val a = profile(46676)
        val b = profile(46679)
        val preferred = SmartConnectProfileKey.of(a)
        failures.markFailed(a)
        assertTrue(preferred in failures.coolingDownKeys())
        assertEquals(listOf(b, a), SmartConnectProfileOrder.order(
            listOf(a, b), preferred, failures.coolingDownKeys()
        ))
        now += 120_001L
        assertFalse(preferred in failures.coolingDownKeys())
        assertEquals(listOf(a, b), SmartConnectProfileOrder.order(
            listOf(a, b), preferred, failures.coolingDownKeys()
        ))
    }

    @Test
    fun coolingDownNeverEliminatesTheOnlyCandidate() {
        val a = profile(46676)
        val failures = SmartConnectFailureHistory({ 1L })
        failures.markFailed(a)
        val queue = SmartConnectAttemptQueue(
            listOf(a), coolingDownKeys = failures.coolingDownKeys()
        )
        assertEquals(a, queue.nextCandidate())
    }

    @Test
    fun aSuccessfulAttemptClearsItsFailure() {
        val a = profile(46676)
        val failures = SmartConnectFailureHistory({ 1L })
        failures.markFailed(a)
        assertTrue(failures.coolingDownKeys().isNotEmpty())
        failures.markSucceeded(a)
        assertTrue(failures.coolingDownKeys().isEmpty())
    }

    @Test
    fun changedRealityKeyIsNewProfileIdentity() {
        val original = profile(46676)
        val changed = profile(46676, key = "new-key")
        assertNotEquals(SmartConnectProfileKey.of(original), SmartConnectProfileKey.of(changed))
        assertEquals(SmartConnectProfileKey.of(original), SmartConnectProfileKey.of(original.copy()))
    }

    @Test
    fun unknownPersistedPreferredProfileDoesNotAffectOrder() {
        val a = profile(46676, "tcp")
        val b = profile(46679)
        assertEquals(listOf(b, a), SmartConnectProfileOrder.order(
            listOf(a, b), "obsolete-profile-key"
        ))
    }
}
