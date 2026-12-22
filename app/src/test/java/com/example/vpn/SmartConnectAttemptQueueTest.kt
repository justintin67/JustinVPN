package com.example.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartConnectAttemptQueueTest {

    private fun profile(name: String, transport: String) = VlessRealityProfile(
        uuid = "00000000-0000-0000-0000-$name".take(36),
        address = "$name.example.com",
        port = 443,
        fingerprint = "firefox",
        publicKey = "testPublicKey",
        shortId = "1234",
        serverName = "$name.example.com",
        spiderX = "/",
        transport = transport
    )

    @Test
    fun returnsXhttpCandidatesBeforeTcpInStableOrder() {
        val tcp1 = profile("tcp1", "tcp")
        val xhttp1 = profile("xht1", "xhttp")
        val tcp2 = profile("tcp2", "tcp")
        val xhttp2 = profile("xht2", "XHTTP")
        val queue = SmartConnectAttemptQueue(listOf(tcp1, xhttp1, tcp2, xhttp2))

        assertEquals(listOf(xhttp1, xhttp2, tcp1, tcp2), listOf(
            queue.nextCandidate(),
            queue.nextCandidate(),
            queue.nextCandidate(),
            queue.nextCandidate()
        ))
    }

    @Test
    fun boundedQueuePrefersResponsiveCandidatesOverRecentFailures() {
        val failed = profile("failed", "xhttp")
        val slower = profile("slower", "tcp")
        val faster = profile("faster", "tcp")
        val queue = SmartConnectAttemptQueue(
            listOf(failed, slower, faster),
            preferredKey = SmartConnectProfileKey.of(failed),
            coolingDownKeys = setOf(SmartConnectProfileKey.of(failed)),
            measuredDelays = mapOf(SmartConnectProfileKey.of(faster) to 30L, SmartConnectProfileKey.of(slower) to 90L),
            maxCandidates = 2
        )

        assertEquals(faster, queue.nextCandidate())
        assertEquals(slower, queue.nextCandidate())
        assertNull(queue.nextCandidate())
    }

    @Test
    fun skipsCdnBeforeRankingAndBeforeTheAttemptLimit() {
        val cdn = profile("edge", "xhttp").copy(address = "just.example.invalid")
        val direct = profile("direct", "tcp")
        val preferred = SmartConnectProfileKey.of(cdn)
        val queue = SmartConnectAttemptQueue(
            listOf(cdn, direct),
            preferredKey = preferred,
            reliabilityScores = mapOf(preferred to 100),
            measuredDelays = mapOf(preferred to 1L),
            maxCandidates = 1
        )

        assertEquals(direct, queue.nextCandidate())
        assertNull(queue.nextCandidate())
    }

    @Test
    fun noAutomaticFallbackWhenOnlyCdnIsAvailable() {
        val cdn = profile("edge", "xhttp").copy(label = "JustinVPN CDN packet-up")
        val queue = SmartConnectAttemptQueue(listOf(cdn))

        assertFalse(queue.hasRemaining())
        assertNull(queue.nextCandidate())
    }

    @Test
    fun returnsNullWhenCandidatesAreExhausted() {
        val only = profile("only", "tcp")
        val queue = SmartConnectAttemptQueue(listOf(only))

        assertEquals(only, queue.nextCandidate())
        assertNull(queue.nextCandidate())
        assertFalse(queue.hasRemaining())
    }

    @Test
    fun cancellationPreventsFurtherCandidates() {
        val queue = SmartConnectAttemptQueue(
            listOf(profile("tcp1", "tcp"), profile("xht1", "xhttp"))
        )

        assertTrue(queue.hasRemaining())
        queue.cancel()

        assertTrue(queue.isCancelled())
        assertNull(queue.nextCandidate())
        assertFalse(queue.hasRemaining())
    }

    @Test
    fun emptyQueueReturnsNull() {
        val queue = SmartConnectAttemptQueue(emptyList())

        assertNull(queue.nextCandidate())
        assertFalse(queue.hasRemaining())
    }
}
