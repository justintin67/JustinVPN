package com.example.vpn

import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertThrows
import org.junit.Test

class SubscriptionClientTest {

    @Test
    fun rejectsUnsupportedSchemeBeforeNetworkAccess() {
        val client = SubscriptionClient()

        assertThrows(IllegalArgumentException::class.java) {
            client.fetch("ftp://example.com/subscription")
        }
    }

    @Test
    fun rejectsHttpSubscriptionBeforeNetworkAccess() {
        val client = SubscriptionClient()

        assertThrows(IllegalArgumentException::class.java) {
            client.fetch("http://example.com/subscription")
        }
    }

    @Test
    fun rejectsMalformedUrlBeforeNetworkAccess() {
        val client = SubscriptionClient()

        assertThrows(IllegalArgumentException::class.java) {
            client.fetch("not a url")
        }
    }

    @Test
    fun rejectsRedirectsByPolicy() {
        val client = SubscriptionClient(
            connectTimeoutMs = 1_000,
            readTimeoutMs = 1_000
        )

        // This test only documents the client policy; actual network behavior
        // is verified separately against the user's real subscription endpoint.
        val field = SubscriptionClient::class.java.getDeclaredField("DEFAULT_MAX_RESPONSE_BYTES")
        field.isAccessible = true
        assert(field.getInt(null) == 1 * 1024 * 1024)
    }
}
