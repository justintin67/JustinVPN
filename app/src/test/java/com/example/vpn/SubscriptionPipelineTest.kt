package com.example.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionPipelineTest {

    @Test
    fun subscriptionContentBuildsValidXrayConfig() {
        val subscriptionContent = """
            # JustinVPN test subscription
            $validUri
        """.trimIndent()

        val profiles = SubscriptionParser.parse(subscriptionContent)

        assertEquals(1, profiles.size)

        val profile = profiles.single()
        val json = XrayConfigBuilder().buildVlessRealityConfig(profile)

        assertTrue(json.contains("\"protocol\":\"vless\""))
        assertTrue(json.contains("\"network\":\"tcp\""))
        assertTrue(json.contains("\"security\":\"reality\""))
        assertTrue(json.contains("\"encryption\":\"none\""))

        assertTrue(json.contains("\"tag\":\"tun-in\""))
        assertTrue(json.contains("\"protocol\":\"tun\""))
        assertTrue(json.contains("\"name\":\"tun0\""))
        assertTrue(json.contains("\"mtu\":1500"))
        assertTrue(json.contains("\"inboundTag\":[\"tun-in\"]"))
        assertTrue(json.contains("\"outboundTag\":\"proxy\""))
    }

    companion object {
        private const val validUri =
            "vless://00000000-0000-4000-8000-000000000102@192.0.2.10:46678" +
                "?encryption=none&fp=firefox&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA000" +
                "&sid=0123456789abcdef&sni=www.cloudflare.com&spx=%2Ff19e1a3b99df2c3" +
                "&type=tcp&security=reality"
    }
}