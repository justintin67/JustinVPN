package com.example.vpn

import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicitly opt in via environment; ordinary unit tests never contact a private subscription. */
class RealSubscriptionDiagnosticsTest {
    @Test
    fun inspectRealSubscriptionProfilesSafely() {
        val subscriptionUrl = System.getenv("JUSTINVPN_SUB_URL")
        assumeTrue("Live subscription check is not configured", !subscriptionUrl.isNullOrBlank())
        val result = SubscriptionParser.parseResult(SubscriptionClient().fetch(subscriptionUrl!!))
        assertFalse("Subscription contains no supported profiles", result.profiles.isEmpty())
        // No raw URI, query fields, credentials, or Throwable output in test reports.
        println("DIAGNOSTIC_PROFILES=${result.profiles.size}; REJECTED=${result.issues.size}; UNSUPPORTED=${result.unsupportedCount}")
    }
}
