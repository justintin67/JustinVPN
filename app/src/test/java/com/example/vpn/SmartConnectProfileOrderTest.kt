package com.example.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class SmartConnectProfileOrderTest {

    private fun profile(address: String, transport: String) = VlessRealityProfile(
        uuid = "00000000-0000-4000-8000-000000000001",
        address = address,
        port = 443,
        fingerprint = "chrome",
        publicKey = "test-key",
        shortId = "abcd",
        serverName = address,
        spiderX = "/",
        transport = transport
    )

    @Test
    fun putsXhttpBeforeTcpAndPreservesOrderWithinEachTransport() {
        val tcpFirst = profile("tcp-one.example", "tcp")
        val xhttpFirst = profile("xhttp-one.example", "xhttp")
        val tcpSecond = profile("tcp-two.example", "TCP")
        val xhttpSecond = profile("xhttp-two.example", "XHTTP")

        val ordered = SmartConnectProfileOrder.order(
            listOf(tcpFirst, xhttpFirst, tcpSecond, xhttpSecond)
        )

        assertEquals(
            listOf(xhttpFirst, xhttpSecond, tcpFirst, tcpSecond),
            ordered
        )
    }

    @Test
    fun excludesCdnEndpointsAndRendererLabelsFromAutomaticOrder() {
        val edge = "just.example.invalid"
        val direct = profile("direct.example", "xhttp").copy(security = StreamSecurity.TLS)
        val byAddress = direct.copy(address = "JUST.example.invalid.")
        val bySni = direct.copy(serverName = edge)
        val byHost = direct.copy(xhttpHost = edge)
        val byLabel = direct.copy(label = "cc=SE|JustinVPN CDN packet-up")
        val similarHost = direct.copy(address = "just.example.invalid.example")
        val similarLabel = direct.copy(label = "JustinVPN CDNs are explained here")

        val ordered = SmartConnectProfileOrder.order(
            listOf(byAddress, bySni, byHost, byLabel, similarHost, similarLabel, direct)
        )

        assertEquals(listOf(similarHost, similarLabel, direct), ordered)
    }

    @Test
    fun emptyInputReturnsEmptyList() {
        assertEquals(emptyList<VlessRealityProfile>(), SmartConnectProfileOrder.order(emptyList()))
    }

    @Test
    fun oneProfileRemainsUnchanged() {
        val only = profile("only.example", "tcp")

        assertEquals(listOf(only), SmartConnectProfileOrder.order(listOf(only)))
    }
}
