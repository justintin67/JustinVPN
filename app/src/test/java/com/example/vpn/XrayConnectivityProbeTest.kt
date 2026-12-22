package com.example.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class XrayConnectivityProbeTest {
    @Test
    fun aSingleSuccessDoesNotVerifyAnImportedNode() {
        val probe = testProbe(primaryStatus = 204, fallbackStatus = 503)
        val failure = assertThrows(XrayConnectivityProbe.ProbeFailure::class.java) {
            runBlocking { probe.checkBoth() }
        }
        assertEquals(XrayConnectivityProbe.FALLBACK_HOST, failure.checkHost)
        assertEquals("HTTP_503", failure.reason)
    }

    @Test
    fun anUnexpectedSuccessfulHttpStatusDoesNotPassTheProbe() {
        val probe = testProbe(primaryStatus = 200, fallbackStatus = 204)
        val failure = assertThrows(XrayConnectivityProbe.ProbeFailure::class.java) {
            runBlocking { probe.checkBoth() }
        }
        assertEquals(XrayConnectivityProbe.PRIMARY_HOST, failure.checkHost)
        assertEquals("HTTP_200", failure.reason)
    }

    @Test
    fun verificationContactsBothFixedHttpsOrigins() = runBlocking<Unit> {
        val hosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val probe = testProbe(primaryStatus = 204, fallbackStatus = 204, hosts = hosts)
        assertTrue(probe.checkBoth() >= 0)
        assertEquals(setOf(XrayConnectivityProbe.PRIMARY_HOST, XrayConnectivityProbe.FALLBACK_HOST), hosts)
    }

    private fun testProbe(
        primaryStatus: Int, fallbackStatus: Int, hosts: MutableSet<String>? = null
    ): XrayConnectivityProbe {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            require(request.url.isHttps && request.url.encodedPath == "/generate_204")
            val host = request.url.host
            hosts?.add(host)
            val code = when (host) {
                XrayConnectivityProbe.PRIMARY_HOST -> primaryStatus
                XrayConnectivityProbe.FALLBACK_HOST -> fallbackStatus
                else -> throw AssertionError("Unexpected probe host")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture")
                .body((if (code == 200) "<html>Not a connectivity response</html>" else "").toResponseBody())
                .build()
        }.build()
        return XrayConnectivityProbe(18080, "test-password", baseClient = client)
    }

    @Test(timeout = 10_000)
    fun cancellingStalledHttpsCheckClosesItsSocket() = runBlocking<Unit> {
        val loopback = InetAddress.getByName(XrayConnectivityProbe.LISTEN_ADDRESS)
        ServerSocket(0, 1, loopback).use { listener ->
            listener.soTimeout = 2_000
            val password = "test-password"
            val probe = XrayConnectivityProbe(listener.localPort, password)

            // A second attempt must work after the first one's socket is cancelled.
            repeat(2) {
                val checking = async { probe.checkPrimary() }
                withContext(Dispatchers.IO) { listener.accept() }.use { peer ->
                    peer.soTimeout = 2_000
                    val input = peer.getInputStream()
                    withContext(Dispatchers.IO) {
                        val reader = input.bufferedReader(Charsets.US_ASCII)
                        assertEquals(
                            "CONNECT ${XrayConnectivityProbe.PRIMARY_HOST}:443 HTTP/1.1",
                            reader.readLine()
                        )
                        val credentials = Credentials.basic(XrayConnectivityProbe.USER, password)
                        val headers = generateSequence { reader.readLine() }
                            .takeWhile { it.isNotEmpty() }
                            .toList()
                        assertTrue(headers.any { it.equals("Proxy-Authorization: $credentials", true) })

                        // The proxy accepts CONNECT but never answers the TLS handshake.
                        peer.getOutputStream().write(
                            "HTTP/1.1 200 Connection Established\r\n\r\n"
                                .toByteArray(Charsets.US_ASCII)
                        )
                        assertEquals(0x16, input.read()) // TLS handshake record.
                    }

                    withTimeout(1_000) { checking.cancelAndJoin() }
                    assertTrue(checking.isCancelled)
                    withContext(Dispatchers.IO) {
                        // Drain the remaining ClientHello bytes. EOF must arrive
                        // before the socket read timeout, not the 12-second call timeout.
                        input.readBytes()
                    }
                }
            }
        }
    }
}
