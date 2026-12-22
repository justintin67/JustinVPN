package com.example.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class VlessRealityProfileJsonTest {

    @Test
    fun encodeAndDecode_preservesProfile() {
        val profile = VlessRealityProfile(
            uuid = "00000000-0000-4000-8000-000000000102",
            address = "192.0.2.10",
            port = 46678,
            fingerprint = "firefox",
            flow = "",
            publicKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA001",
            shortId = "d62f760a376fcf4",
            serverName = "www.cloudflare.com",
            spiderX = "/6fpy24x9MVKiOV8"
        )

        val encoded = VlessRealityProfileJson.encode(profile)
        val decoded = VlessRealityProfileJson.decode(encoded)

        assertEquals(profile, decoded)
    }
    @Test
    fun encodeAndDecode_preservesXhttpProfile() {
        val profile = VlessRealityProfile(
            uuid = "xhttp-test-uuid",
            address = "xhttp.example.com",
            port = 443,
            fingerprint = "chrome",
            flow = "",
            publicKey = "xhttp-test-key",
            shortId = "abcd1234",
            serverName = "xhttp.example.com",
            spiderX = "",
            transport = "xhttp",
            xhttpMode = "packet-up",
            xhttpPath = "/custom-path",
            xhttpHost = "cdn.example.com",
            xPaddingBytes = "100-1000"
        )

        val encoded = VlessRealityProfileJson.encode(profile)
        val decoded = VlessRealityProfileJson.decode(encoded)

        assertEquals(profile, decoded)
    }

    @Test
    fun decodeLegacyJsonDefaultsToTcpTransport() {
        val legacyJson = """{"uuid":"legacy-uuid","address":"legacy.example.com","port":443,"fingerprint":"chrome","flow":"","publicKey":"legacy-key","shortId":"abcd1234","serverName":"legacy.example.com","spiderX":"/"}"""

        val decoded = VlessRealityProfileJson.decode(legacyJson)

        assertEquals("tcp", decoded.transport)
        assertEquals("auto", decoded.xhttpMode)
        assertEquals("", decoded.xhttpPath)
        assertEquals("", decoded.xhttpHost)
        assertEquals("", decoded.xPaddingBytes)
    }
    @Test
    fun grpcProfileSurvivesIntentJsonRoundTrip() {
        val profile = VlessRealityProfile(
            uuid = "grpc-test-uuid",
            address = "grpc.example.com",
            port = 443,
            fingerprint = "chrome",
            publicKey = "test-public-key",
            shortId = "abcd1234",
            serverName = "grpc.example.com",
            spiderX = "",
            transport = "grpc",
            grpcServiceName = "service/test",
            grpcAuthority = "cdn.example.com",
            grpcMultiMode = true
        )
        assertEquals(profile, VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(profile)))
    }
}
