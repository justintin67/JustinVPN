package com.example.vpn

import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionParserTest {

    private val validUri =
        "vless://00000000-0000-4000-8000-000000000102@192.0.2.10:46678" +
            "?encryption=none&fp=firefox&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA000" +
            "&sid=0123456789abcdef&sni=www.cloudflare.com&spx=%2Ff19e1a3b99df2c3" +
            "&type=tcp&security=reality"

    private fun realityUri(
        type: String,
        uuid: String = "00000000-0000-4000-8000-000000000001"
    ): String =
        "vless://$uuid@example.com:443" +
            "?encryption=none&fp=chrome&pbk=test-public-key&sid=abcd1234" +
            "&sni=example.com&type=$type&security=reality"

    private fun vlessUri(security: String, type: String): String =
        "vless://00000000-0000-4000-8000-000000000002@example.com:443" +
            "?encryption=none&type=$type&security=$security"

    @Test
    fun parsesPlainSubscription() {
        val content = """
            # JustinVPN
            $validUri
        """.trimIndent()

        val profiles = SubscriptionParser.parse(content)

        assertEquals(1, profiles.size)
        assertEquals("192.0.2.10", profiles.single().address)
        assertEquals(46678, profiles.single().port)
    }

    @Test
    fun parsesBase64Subscription() {
        val encoded = Base64.getEncoder()
            .encodeToString(validUri.toByteArray(StandardCharsets.UTF_8))

        val profiles = SubscriptionParser.parse(encoded)

        assertEquals(1, profiles.size)
        assertEquals(
            "00000000-0000-4000-8000-000000000102",
            profiles.single().uuid
        )
    }

    @Test
    fun ignoresUnsupportedLines() {
        val content = """
            ss://unsupported
            vmess://unsupported
            $validUri
        """.trimIndent()

        val profiles = SubscriptionParser.parse(content)

        assertEquals(1, profiles.size)
    }

    @Test
    fun removesDuplicateUris() {
        val content = "$validUri\n$validUri"

        val profiles = SubscriptionParser.parse(content)

        assertEquals(1, profiles.size)
    }

    @Test
    fun rejectsUnsupportedContent() {
        assertThrows(IllegalArgumentException::class.java) {
            SubscriptionParser.parse("not a subscription")
        }
    }

    @Test
    fun keepsTcpXhttpGrpcAndFiltersUnsupportedTransports() {
        val content = listOf(
            realityUri(
                type = "tcp",
                uuid = "00000000-0000-4000-8000-000000000001"
            ),
            realityUri("xhttp").replace("security=reality", "security=reality&mode=packet-up&path=%2Fxhttp&host=cdn.example.com&x_padding_bytes=10-20"),
            realityUri("grpc"),
            vlessUri("none", "tcp"),
            realityUri(
                type = "tcp",
                uuid = "00000000-0000-4000-8000-000000000003"
            )
        ).joinToString("\n")

        val profiles = SubscriptionParser.parse(content)

        println("FILTER_TEST_PROFILES=${profiles.size}")
        profiles.forEachIndexed { index, profile ->
            println(
                "FILTER_TEST_PROFILE_$index=${profile.address}:${profile.port}"
            )
        }

        assertEquals(4, profiles.size)
        assertTrue(
            profiles.all {
                it.address == "example.com" &&
                    it.port == 443
            }
        )
        val xhttpProfile = profiles.single { it.transport == "xhttp" }
        assertEquals("packet-up", xhttpProfile.xhttpMode)
        assertEquals("/xhttp", xhttpProfile.xhttpPath)
        assertEquals("cdn.example.com", xhttpProfile.xhttpHost)
        assertEquals("10-20", xhttpProfile.xPaddingBytes)
        assertEquals(2, profiles.count { it.transport == "tcp" })
        assertEquals(1, profiles.count { it.transport == "grpc" })
    }

    @Test
    fun parsedRealityProfileBuildsValidXrayConfig() {
        val content = """
            # JustinVPN
            $validUri
        """.trimIndent()

        val profiles = SubscriptionParser.parse(content)

        assertEquals(1, profiles.size)

        val profile = profiles.single()
        val json = XrayConfigBuilder().buildVlessRealityConfig(profile)

        assertTrue(json.contains("\"protocol\":\"vless\""))
        assertTrue(json.contains("\"address\":\"192.0.2.10\""))
        assertTrue(json.contains("\"port\":46678"))
        assertTrue(
            json.contains(
                "\"id\":\"00000000-0000-4000-8000-000000000102\""
            )
        )
        assertTrue(json.contains("\"encryption\":\"none\""))

        assertTrue(json.contains("\"network\":\"tcp\""))
        assertTrue(json.contains("\"security\":\"reality\""))
        assertTrue(json.contains("\"serverName\":\"www.cloudflare.com\""))
        assertTrue(json.contains("\"fingerprint\":\"firefox\""))
        assertTrue(
            json.contains(
                "\"password\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA000\""
            )
        )
        assertTrue(json.contains("\"shortId\":\"0123456789abcdef\""))
        assertTrue(json.contains("\"spiderX\":\"/f19e1a3b99df2c3\""))

        assertTrue(json.contains("\"tag\":\"tun-in\""))
        assertTrue(json.contains("\"protocol\":\"tun\""))
        assertTrue(json.contains("\"name\":\"tun0\""))
        assertTrue(json.contains("\"mtu\":1500"))
        assertTrue(json.contains("\"inboundTag\":[\"tun-in\"]"))
        assertTrue(json.contains("\"outboundTag\":\"proxy\""))
    }
}
