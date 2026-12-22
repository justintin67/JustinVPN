package com.example.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VlessUriParserTest {

    private val validUri =
        "vless://00000000-0000-4000-8000-000000000102@192.0.2.10:46678" +
            "?encryption=none&fp=firefox&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA000" +
            "&sid=0123456789abcdef&sni=www.cloudflare.com&spx=%2Ff19e1a3b99df2c3" +
            "&type=tcp&security=reality"

    @Test
    fun parsesWorkingRealityProfile() {
        val profile = VlessUriParser.parse(validUri)

        assertEquals("00000000-0000-4000-8000-000000000102", profile.uuid)
        assertEquals("192.0.2.10", profile.address)
        assertEquals(46678, profile.port)
        assertEquals("firefox", profile.fingerprint)
        assertEquals("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA000", profile.publicKey)
        assertEquals("0123456789abcdef", profile.shortId)
        assertEquals("www.cloudflare.com", profile.serverName)
        assertEquals("/f19e1a3b99df2c3", profile.spiderX)
    }

    @Test
    fun parsesXhttpRealityTransportSettings() {
        val uri = validUri
            .replace("type=tcp", "type=xhttp")
            .replace(
                "security=reality",
                "security=reality&mode=packet-up&path=%2Fcustom&host=cdn.example.com&x_padding_bytes=100-1000"
            )

        val profile = VlessUriParser.parse(uri)

        assertEquals("xhttp", profile.transport)
        assertEquals("packet-up", profile.xhttpMode)
        assertEquals("/custom", profile.xhttpPath)
        assertEquals("cdn.example.com", profile.xhttpHost)
        assertEquals("100-1000", profile.xPaddingBytes)
    }

    @Test
    fun parsesXhttpPaddingFromExtraWhenDirectParameterIsMissing() {
        val encodedExtra = "%7B%22xPaddingBytes%22%3A%2250-500%22%7D"
        val uri = validUri
            .replace("type=tcp", "type=xhttp")
            .replace(
                "security=reality",
                "security=reality&extra=$encodedExtra"
            )

        val profile = VlessUriParser.parse(uri)

        assertEquals("xhttp", profile.transport)
        assertEquals("auto", profile.xhttpMode)
        assertEquals("", profile.xhttpPath)
        assertEquals("", profile.xhttpHost)
        assertEquals("50-500", profile.xPaddingBytes)
    }

    @Test
    fun decodesPercentEncodedPlusInXhttpPath() {
        val uri = validUri
            .replace("type=tcp", "type=xhttp")
            .replace(
                "security=reality",
                "security=reality&path=%2Ffoo%2Bbar"
            )

        val profile = VlessUriParser.parse(uri)

        assertEquals("/foo+bar", profile.xhttpPath)
    }

    @Test
    fun parsesXhttpParametersWithoutChangingTcpDefaults() {
        val tcpProfile = VlessUriParser.parse(validUri)

        assertEquals("tcp", tcpProfile.transport)
        assertEquals("auto", tcpProfile.xhttpMode)
        assertEquals("", tcpProfile.xhttpPath)
        assertEquals("", tcpProfile.xhttpHost)
        assertEquals("", tcpProfile.xPaddingBytes)
    }

    @Test
    fun preservesLiteralPlusInXhttpPath() {
        val uri = validUri
            .replace("type=tcp", "type=xhttp")
            .replace(
                "security=reality",
                "security=reality&path=%2Ffoo+bar"
            )

        val profile = VlessUriParser.parse(uri)

        assertEquals("/foo+bar", profile.xhttpPath)
    }
    @Test
    fun rejectsAmbiguousRepeatedQueryParameters() {
        val uri = validUri
            .replace("type=tcp", "type=xhttp")
            .replace(
                "security=reality",
                "security=reality&path=%2Ffirst&path=%2Flast"
            )

        assertThrows(IllegalArgumentException::class.java) { VlessUriParser.parse(uri) }
    }

    @Test
    fun rejectsMalformedExtraRatherThanSilentlyChangingTheTransport() {
        val uri = validUri
            .replace("type=tcp", "type=xhttp")
            .replace("security=reality", "security=reality&extra=%7Bnot-json")

        assertThrows(IllegalArgumentException::class.java) { VlessUriParser.parse(uri) }
    }
    @Test
    fun rejectsNonVlessUri() {
        assertThrows(IllegalArgumentException::class.java) {
            VlessUriParser.parse("https://example.com")
        }
    }

    @Test
    fun acceptsManagedTlsWithoutRequiringRealityKeys() {
        val uri = validUri.replace("security=reality", "security=tls").replace("type=tcp", "type=xhttp")
        assertEquals(StreamSecurity.TLS, VlessUriParser.parse(uri).security)
    }
    @Test
    fun parsesGrpcRealityTransportSettings() {
        val uri = validUri
            .replace("type=tcp", "type=grpc")
            .replace("security=reality", "security=reality&serviceName=example%2Fgrpc&authority=cdn.example.com&mode=multi")

        val profile = VlessUriParser.parse(uri)
        assertEquals("grpc", profile.transport)
        assertEquals("example/grpc", profile.grpcServiceName)
        assertEquals("cdn.example.com", profile.grpcAuthority)
        assertEquals(true, profile.grpcMultiMode)
    }

    @Test
    fun grpcRejectsVisionFlow() {
        val uri = validUri
            .replace("type=tcp", "type=grpc")
            .replace("security=reality", "security=reality&flow=xtls-rprx-vision")
        assertThrows(IllegalArgumentException::class.java) {
            VlessUriParser.parse(uri)
        }
    }
}
