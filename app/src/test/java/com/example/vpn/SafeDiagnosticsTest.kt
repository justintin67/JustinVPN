package com.example.vpn

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

class SafeDiagnosticsTest {
    private val marker = "private-subscription-token-test-only"

    @Test fun errorClassificationNeverReadsExceptionMessagesOrCauses() {
        val errors = listOf(
            UnknownHostException(marker) to "DNS",
            SSLException(marker) to "TLS",
            SocketTimeoutException(marker) to "TIMEOUT_OR_INTERRUPTED",
            IOException(marker) to "IO",
            IllegalArgumentException(marker, IOException(marker)) to "INVALID_DATA",
            RuntimeException(marker) to "INTERNAL"
        )
        errors.forEach { (error, expected) -> assertEquals(expected, SafeDiagnostics.failureReason(error)) }
    }

    @Test fun malformedSubscriptionUrlNeverEscapesInExceptionChain() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            SubscriptionClient().fetch("https://example.invalid/$marker/%ZZ")
        }
        assertFalse(error.stackTraceToString().contains(marker))
        assertNull(error.cause)
    }

    @Test fun nativeConfigurationDisablesUnfilteredLogs() {
        val profile = VlessUriParser.parse("vless://00000000-0000-4000-8000-000000000001@example.invalid:443" +
            "?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=example.invalid")
        val log = org.json.JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile)).getJSONObject("log")
        assertEquals("none", log.getString("access"))
        assertEquals("none", log.getString("error"))
        assertEquals("none", log.getString("loglevel"))
        assertFalse(log.getBoolean("dnsLog"))
    }
}
