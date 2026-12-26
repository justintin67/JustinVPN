package com.example.vpn

import org.junit.Assert.*
import org.junit.Test

/**
 * Offline checks for the next release. Synthetic profiles only.
 * Place in app/src/test/java/com/example/vpn/ in a development checkout.
 */
class Audit109Test {
    private fun base() = VlessRealityProfile(
        uuid = "00000000-0000-4000-8000-000000000001",
        address = "node.example", port = 443, fingerprint = "chrome",
        publicKey = "test-key", shortId = "abcd", serverName = "node.example",
        spiderX = "/", transport = "grpc", grpcServiceName = "one"
    )

    private fun checkDistinct(a: VlessRealityProfile, b: VlessRealityProfile) {
        assertTrue(VlessProfileValidator.isValid(a))
        assertTrue(VlessProfileValidator.isValid(b))
        assertNotEquals(SmartConnectProfileKey.of(a), SmartConnectProfileKey.of(b))
        val result = SubscriptionRefreshPolicy.reconcile(emptyList(), SubscriptionParseResult(listOf(a, b)))
        assertEquals("Two simultaneous routes must survive a complete refresh", 2, result.size)
        assertEquals(setOf(a, b), result.toSet())
        assertNotEquals(SubscriptionRefreshPolicy.selectionKey(a), SubscriptionRefreshPolicy.selectionKey(b))
    }

    @Test fun grpcServicesStayDistinct() {
        val a = base()
        checkDistinct(a, a.copy(grpcServiceName = "two"))
    }

    @Test fun realityXhttpPathsStayDistinct() {
        val a = base().copy(transport = "xhttp", grpcServiceName = "", xhttpPath = "/one")
        checkDistinct(a, a.copy(xhttpPath = "/two"))
    }

    @Test fun exactCopiesAreStillDeduplicated() {
        val a = base()
        val out = SubscriptionRefreshPolicy.reconcile(emptyList(), SubscriptionParseResult(listOf(a, a.copy())))
        assertEquals(listOf(a), out)
    }

    @Test fun oneTerminalDotIsValidButMultipleAreRejected() {
        assertEquals("node.example", CustomDomainRules.normalize("Node.Example."))
        assertNull(CustomDomainRules.normalize("node.example..."))
    }

    @Test fun domainsAreSharedAndLocalAdditionsStayScoped() {
        val shared = ConnectionRoutingRules(directDomains = setOf("2ip.io"))
        val local = ConnectionRoutingRules(directDomains = setOf("node.example"))
        val routes = RoutingProfiles(true, listOf(RoutingProfile("p","Example",local)), mapOf("a" to "p"))
        assertEquals(setOf("node.example", "2ip.io"), routes.resolve("a",shared).directDomains)
        assertEquals(setOf("2ip.io"), routes.resolve("b",shared).directDomains)
    }

    @Test fun startupLatencyTakesPriorityOutsideCooldown() {
        val a = base()
        val b = a.copy(address = "fast.example")
        val ka = SmartConnectProfileKey.of(a)
        val kb = SmartConnectProfileKey.of(b)
        val queue = SmartConnectAttemptQueue(listOf(a,b), reliabilityScores = mapOf(ka to 10),
            measuredDelays = mapOf(ka to 400L, kb to 45L), preferLowestDelay = true)
        assertEquals(b, queue.nextCandidate())
    }
}
