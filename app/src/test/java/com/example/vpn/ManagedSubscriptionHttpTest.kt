package com.example.vpn

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class ManagedSubscriptionHttpTest {
    private val device = "a".repeat(32)

    private class Connection(
        url: URL,
        private val status: Int = 200,
        private val responseHeaders: Map<String, String> = emptyMap(),
        private val body: String = "synthetic-body",
    ) : HttpURLConnection(url) {
        val sent = mutableMapOf<String, String>()
        var closed = false
        override fun connect() { connected = true }
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
        override fun getContentLengthLong() = body.toByteArray().size.toLong()
        override fun getHeaderField(name: String): String? = responseHeaders.entries
            .firstOrNull { it.key.equals(name, true) }?.value
        override fun setRequestProperty(key: String, value: String) {
            sent[key] = value
            super.setRequestProperty(key, value)
        }
    }

    @Test fun managedDownloadSendsStableIdButNoSessionCredentialOrHardwareMetadata() {
        val requests = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url -> Connection(url).also(requests::add) })
        assertEquals("synthetic-body", client.fetchManaged("https://example.invalid/sub/one", device))
        client.fetchManaged("https://example.invalid/sub/one", device)
        assertEquals(requests[0].sent["X-HWID"], requests[1].sent["X-HWID"])
        assertEquals("jv1-$device", requests[0].sent["X-HWID"])
        assertNull(requests[0].sent["Authorization"])
        assertNull(requests[0].sent["Cookie"])
        assertNull(requests[0].sent["X-Device-Model"])
        assertTrue(requests.all { it.closed })
    }

    @Test fun importedDownloadDoesNotReceiveTheManagedIdentifierEvenAfterManagedUse() {
        val requests = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url -> Connection(url).also(requests::add) })
        client.fetchManaged("https://example.invalid/sub/one", device)
        client.fetch("https://external.example.invalid/import")
        assertNull(requests[1].sent["X-HWID"])
    }

    @Test fun distinctAccountDeviceGetsDistinctIdentifier() {
        val requests = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url -> Connection(url).also(requests::add) })
        client.fetchManaged("https://example.invalid/sub/one", device)
        client.fetchManaged("https://example.invalid/sub/two", "b".repeat(32))
        assertNotEquals(requests[0].sent["X-HWID"], requests[1].sent["X-HWID"])
    }

    @Test fun invalidDeviceIsRejectedBeforeOpeningConnection() {
        var opened = false
        val client = SubscriptionClient(openConnection = { url -> opened = true; Connection(url) })
        assertThrows(IllegalArgumentException::class.java) {
            client.fetchManaged("https://example.invalid/sub/one", "bad\r\nX-Test: value")
        }
        assertFalse(opened)
    }

    @Test fun hwidFailureFlagsRemainDistinctFromAnOrdinaryNotFound() {
        val cases = listOf(
            emptyMap<String, String>() to SubscriptionHwidFailure.NONE,
            mapOf("X-Hwid-Not-Supported" to "true") to SubscriptionHwidFailure.MISSING,
            mapOf("X-Hwid-Max-Devices-Reached" to "true") to SubscriptionHwidFailure.LIMIT,
            mapOf("X-Hwid-Limit" to "true") to SubscriptionHwidFailure.LIMIT,
            mapOf("X-Hwid-Blocked" to "true") to SubscriptionHwidFailure.BLOCKED,
        )
        for ((headers, expected) in cases) {
            val client = SubscriptionClient(openConnection = { url -> Connection(url, 404, headers) })
            val failure = assertThrows(SubscriptionHttpException::class.java) {
                client.fetchManaged("https://example.invalid/sub/private-value", device)
            }
            assertEquals(404, failure.statusCode)
            assertEquals(expected, failure.hwidFailure)
            assertFalse(failure.message.orEmpty().contains("private-value"))
            assertFalse(failure.message.orEmpty().contains(device))
        }
    }

    @Test fun redirectIsRejectedWithoutSendingIdentifierToAnotherHost() {
        val connections = mutableListOf<Connection>()
        val client = SubscriptionClient(openConnection = { url ->
            Connection(url, 302, mapOf("Location" to "https://external.example.invalid/")).also(connections::add)
        })
        val failure = assertThrows(SubscriptionHttpException::class.java) {
            client.fetchManaged("https://example.invalid/sub/one", device)
        }
        assertEquals(302, failure.statusCode)
        assertEquals(1, connections.size)
        assertFalse(connections.single().instanceFollowRedirects)
        assertTrue(connections.single().closed)
    }

    @Test fun managedDownloadStillRequiresHttpsBeforeSendingIdentifier() {
        var opened = false
        val client = SubscriptionClient(openConnection = { url -> opened = true; Connection(url) })
        assertThrows(IllegalArgumentException::class.java) {
            client.fetchManaged("http://example.invalid/sub/one", device)
        }
        assertFalse(opened)
    }
}
