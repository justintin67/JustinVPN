package com.example.vpn

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayConfigBuilderTest {

    @Test
    fun buildsVlessRealityConfigFromProfile() {
        val profile = VlessRealityProfile(
            uuid = "test-uuid",
            address = "example.com",
            port = 443,
            fingerprint = "chrome",
            flow = "xtls-rprx-vision",
            publicKey = "test-public-key",
            shortId = "12345678",
            serverName = "example.com",
            spiderX = "/"
        )

        val json = XrayConfigBuilder().buildVlessRealityConfig(profile)

        assertContains(json, "\"inbounds\":[")
        assertContains(json, "\"tag\":\"tun-in\"")
        assertContains(json, "\"protocol\":\"tun\"")
        assertContains(json, "\"name\":\"tun0\"")
        assertContains(json, "\"mtu\":1500")

        assertContains(json, "\"outbounds\":[")
        assertContains(json, "\"tag\":\"proxy\"")
        assertContains(json, "\"protocol\":\"vless\"")

        assertContains(json, "\"address\":\"example.com\"")
        assertContains(json, "\"port\":443")
        assertContains(json, "\"id\":\"test-uuid\"")
        assertContains(json, "\"encryption\":\"none\"")
        assertContains(json, "\"flow\":\"xtls-rprx-vision\"")

        assertContains(json, "\"network\":\"tcp\"")
        assertContains(json, "\"security\":\"reality\"")

        assertContains(json, "\"serverName\":\"example.com\"")
        assertContains(json, "\"fingerprint\":\"chrome\"")
        assertContains(json, "\"password\":\"test-public-key\"")
        assertContains(json, "\"shortId\":\"12345678\"")
        assertContains(json, "\"spiderX\":\"/\"")

        assertContains(json, "\"tag\":\"direct\"")
        assertContains(json, "\"protocol\":\"freedom\"")

        assertContains(json, "\"routing\":{")
        assertContains(json, "\"domainStrategy\":\"IPIfNonMatch\"")
        assertContains(json, "\"inboundTag\":[\"tun-in\"]")
        assertContains(json, "\"outboundTag\":\"proxy\"")

        assertTrue(json.startsWith("{"))
        assertTrue(json.endsWith("}"))
        assertFalse(json.contains("null"))
    }

    @Test
    fun buildsKnownWorkingRealityProfileWithoutFlow() {
        val profile = VlessRealityProfile(
            uuid = "00000000-0000-4000-8000-000000000101",
            address = "192.0.2.10",
            port = 46678,
            fingerprint = "firefox",
            flow = "",
            publicKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA001",
            shortId = "e404c0ce21d4",
            serverName = "www.cloudflare.com",
            spiderX = "/e66c7819a2962c8"
        )

        val json = XrayConfigBuilder().buildVlessRealityConfig(profile)
        val root = JSONObject(json)
        val user = root
            .getJSONArray("outbounds")
            .getJSONObject(0)
            .getJSONObject("settings")
            .getJSONArray("vnext")
            .getJSONObject(0)
            .getJSONArray("users")
            .getJSONObject(0)

        assertTrue(root.has("inbounds"))
        assertTrue(root.has("outbounds"))
        assertTrue(root.has("routing"))
        assertTrue(json.contains("\"security\":\"reality\""))
        assertTrue(json.contains("\"serverName\":\"www.cloudflare.com\""))
        assertTrue(json.contains("\"shortId\":\"e404c0ce21d4\""))
        assertTrue(json.contains("\"spiderX\":\"/e66c7819a2962c8\""))
        assertTrue(user.getString("id") == profile.uuid)
        assertTrue(user.getString("encryption") == "none")
        assertFalse(user.has("flow"))
    }

    @Test
    fun buildsExpectedJsonStructure() {
        val profile = VlessRealityProfile(
            uuid = "structure-test-uuid",
            address = "example.com",
            port = 443,
            fingerprint = "chrome",
            flow = "xtls-rprx-vision",
            publicKey = "structure-test-key",
            shortId = "12345678",
            serverName = "example.com",
            spiderX = "/"
        )

        val root = JSONObject(
            XrayConfigBuilder().buildVlessRealityConfig(profile)
        )

        val inbounds = root.getJSONArray("inbounds")
        assertEquals(1, inbounds.length())

        val tunInbound = inbounds.getJSONObject(0)
        assertEquals("tun-in", tunInbound.getString("tag"))
        assertEquals(0, tunInbound.getInt("port"))
        assertEquals("tun", tunInbound.getString("protocol"))

        val tunSettings = tunInbound.getJSONObject("settings")
        assertEquals("tun0", tunSettings.getString("name"))
        assertEquals(1500, tunSettings.getInt("mtu"))

        val outbounds = root.getJSONArray("outbounds")
        assertEquals(2, outbounds.length())

        val proxy = outbounds.getJSONObject(0)
        assertEquals("proxy", proxy.getString("tag"))
        assertEquals("vless", proxy.getString("protocol"))

        val vnext = proxy
            .getJSONObject("settings")
            .getJSONArray("vnext")

        assertEquals(1, vnext.length())

        val server = vnext.getJSONObject(0)
        assertEquals("example.com", server.getString("address"))
        assertEquals(443, server.getInt("port"))

        val user = server
            .getJSONArray("users")
            .getJSONObject(0)

        assertEquals(1, server.getJSONArray("users").length())
        assertEquals("structure-test-uuid", user.getString("id"))
        assertEquals("none", user.getString("encryption"))
        assertEquals("xtls-rprx-vision", user.getString("flow"))

        val streamSettings = proxy.getJSONObject("streamSettings")
        assertEquals("tcp", streamSettings.getString("network"))
        assertEquals("reality", streamSettings.getString("security"))

        val reality = streamSettings.getJSONObject("realitySettings")
        assertEquals("example.com", reality.getString("serverName"))
        assertEquals("chrome", reality.getString("fingerprint"))
        assertEquals("structure-test-key", reality.getString("password"))
        assertEquals("12345678", reality.getString("shortId"))
        assertEquals("/", reality.getString("spiderX"))

        val direct = outbounds.getJSONObject(1)
        assertEquals("direct", direct.getString("tag"))
        assertEquals("freedom", direct.getString("protocol"))

        val routing = root.getJSONObject("routing")
        assertEquals("IPIfNonMatch", routing.getString("domainStrategy"))

        val rules = routing.getJSONArray("rules")
        assertEquals(1, rules.length())

        val routingRule = rules.getJSONObject(0)
        assertEquals("field", routingRule.getString("type"))
        assertEquals(
            "tun-in",
            routingRule.getJSONArray("inboundTag").getString(0)
        )
        assertEquals("proxy", routingRule.getString("outboundTag"))
    }

    @Test
    fun rejectsInvalidProfileValues() {
        val builder = XrayConfigBuilder()

        assertRejected {
            builder.buildVlessRealityConfig(
                VlessRealityProfile(
                    uuid = "",
                    address = "example.com",
                    port = 443,
                    fingerprint = "chrome",
                    flow = "",
                    publicKey = "key",
                    shortId = "sid",
                    serverName = "example.com",
                    spiderX = "/"
                )
            )
        }

        assertRejected {
            builder.buildVlessRealityConfig(
                VlessRealityProfile(
                    uuid = "uuid",
                    address = "example.com",
                    port = 0,
                    fingerprint = "chrome",
                    flow = "",
                    publicKey = "key",
                    shortId = "sid",
                    serverName = "example.com",
                    spiderX = "/"
                )
            )
        }

        assertRejected {
            builder.buildVlessRealityConfig(
                VlessRealityProfile(
                    uuid = "uuid",
                    address = "example.com",
                    port = 443,
                    fingerprint = "chrome",
                    flow = "",
                    publicKey = "",
                    shortId = "sid",
                    serverName = "example.com",
                    spiderX = "/"
                )
            )
        }
    }

    @Test
    fun buildsXhttpRealityConfigWithTransportSettings() {
        val profile = VlessRealityProfile(
            uuid = "xhttp-test-uuid",
            address = "xhttp.example.com",
            port = 443,
            fingerprint = "chrome",
            flow = "",
            publicKey = "xhttp-test-public-key",
            shortId = "abcd1234",
            serverName = "xhttp.example.com",
            spiderX = "",
            transport = "xhttp",
            xhttpMode = "packet-up",
            xhttpPath = "/test-path",
            xhttpHost = "cdn.example.com",
            xPaddingBytes = "100-1000"
        )

        val root = JSONObject(
            XrayConfigBuilder().buildVlessRealityConfig(profile)
        )
        val proxy = root.getJSONArray("outbounds").getJSONObject(0)
        val streamSettings = proxy.getJSONObject("streamSettings")

        assertEquals("xhttp", streamSettings.getString("network"))
        assertEquals("reality", streamSettings.getString("security"))

        val xhttp = streamSettings.getJSONObject("xhttpSettings")
        assertEquals("packet-up", xhttp.getString("mode"))
        assertEquals("/test-path", xhttp.getString("path"))
        assertEquals("cdn.example.com", xhttp.getString("host"))
        assertEquals(
            "100-1000",
            xhttp.getJSONObject("extra").getString("xPaddingBytes")
        )

        val reality = streamSettings.getJSONObject("realitySettings")
        assertEquals("xhttp.example.com", reality.getString("serverName"))
        assertEquals("xhttp-test-public-key", reality.getString("password"))
        assertEquals("abcd1234", reality.getString("shortId"))

        val tun = root.getJSONArray("inbounds").getJSONObject(0)
        assertEquals("tun-in", tun.getString("tag"))
        assertEquals("tun0", tun.getJSONObject("settings").getString("name"))
        assertEquals(1500, tun.getJSONObject("settings").getInt("mtu"))

        assertEquals(
            "proxy",
            root.getJSONObject("routing")
                .getJSONArray("rules")
                .getJSONObject(0)
                .getString("outboundTag")
        )
    }

    @Test
    fun xhttpConfigOmitsExtraWhenPaddingIsBlank() {
        val profile = VlessRealityProfile(
            uuid = "xhttp-no-padding-uuid",
            address = "example.com",
            port = 443,
            fingerprint = "chrome",
            publicKey = "test-key",
            shortId = "12345678",
            serverName = "example.com",
            spiderX = "",
            transport = "xhttp",
            xhttpMode = "auto",
            xhttpPath = "/test",
            xhttpHost = "cdn.example.com",
            xPaddingBytes = ""
        )

        val root = JSONObject(
            XrayConfigBuilder().buildVlessRealityConfig(profile)
        )
        val streamSettings = root
            .getJSONArray("outbounds")
            .getJSONObject(0)
            .getJSONObject("streamSettings")
        val xhttp = streamSettings.getJSONObject("xhttpSettings")

        assertEquals("xhttp", streamSettings.getString("network"))
        assertFalse(xhttp.has("extra"))
        assertEquals("/test", xhttp.getString("path"))
        assertEquals("cdn.example.com", xhttp.getString("host"))
    }

    @Test
    fun xhttpConfigEscapesSpecialCharactersInPath() {
        val specialPath = "/api/\"v1\"\\segment"
        val profile = VlessRealityProfile(
            uuid = "xhttp-escaping-uuid",
            address = "example.com",
            port = 443,
            fingerprint = "chrome",
            publicKey = "test-key",
            shortId = "12345678",
            serverName = "example.com",
            spiderX = "",
            transport = "xhttp",
            xhttpMode = "auto",
            xhttpPath = specialPath,
            xhttpHost = "cdn.example.com"
        )

        val json = XrayConfigBuilder().buildVlessRealityConfig(profile)
        val root = JSONObject(json)
        val xhttp = root
            .getJSONArray("outbounds")
            .getJSONObject(0)
            .getJSONObject("streamSettings")
            .getJSONObject("xhttpSettings")

        assertEquals(specialPath, xhttp.getString("path"))
        assertEquals("cdn.example.com", xhttp.getString("host"))
    }
    @Test
    fun tcpConfigDoesNotContainXhttpSettings() {
        val profile = VlessRealityProfile(
            uuid = "tcp-test-uuid",
            address = "tcp.example.com",
            port = 443,
            fingerprint = "chrome",
            flow = "",
            publicKey = "tcp-test-public-key",
            shortId = "tcp12345",
            serverName = "tcp.example.com",
            spiderX = "/"
        )

        val root = JSONObject(
            XrayConfigBuilder().buildVlessRealityConfig(profile)
        )
        val streamSettings = root
            .getJSONArray("outbounds")
            .getJSONObject(0)
            .getJSONObject("streamSettings")

        assertEquals("tcp", streamSettings.getString("network"))
        assertFalse(streamSettings.has("xhttpSettings"))
    }
    @Test
    fun ruBypassDisabledKeepsOriginalConfiguration() {
        val profile = routingTestProfile()
        val builder = XrayConfigBuilder()

        val original = builder.buildVlessRealityConfig(profile)
        val disabled = builder.buildVlessRealityConfig(
            profile,
            ruBypassEnabled = false
        )

        assertEquals(original, disabled)

        val rules = JSONObject(disabled)
            .getJSONObject("routing")
            .getJSONArray("rules")

        assertEquals(1, rules.length())
        assertEquals("proxy", rules.getJSONObject(0).getString("outboundTag"))
        assertFalse(disabled.contains("geosite:category-ru"))
        assertFalse(disabled.contains("geoip:ru"))
    }

    @Test
    fun ruBypassEnabledAddsDirectRulesBeforeProxy() {
        val config = XrayConfigBuilder().buildVlessRealityConfig(
            routingTestProfile(),
            ruBypassEnabled = true
        )

        val root = JSONObject(config)
        val rules = root.getJSONObject("routing").getJSONArray("rules")

        assertEquals(2, rules.length())

        val domainRule = rules.getJSONObject(0)
        assertEquals("direct", domainRule.getString("outboundTag"))
        assertEquals(
            JustinRuRoutingDomains.rules.first(),
            domainRule.getJSONArray("domain").getString(0)
        )

        assertFalse(config.contains("geosite:"))
        assertFalse(config.contains("geoip:"))

        val fallbackRule = rules.getJSONObject(1)
        assertEquals("proxy", fallbackRule.getString("outboundTag"))
        assertEquals(
            "tun-in",
            fallbackRule.getJSONArray("inboundTag").getString(0)
        )
    }

    @Test
    fun ruBypassPreservesXhttpTransport() {
        val profile = routingTestProfile().copy(
            transport = "xhttp",
            xhttpMode = "auto",
            xhttpPath = "/test",
            xhttpHost = "cdn.example.com"
        )

        val root = JSONObject(
            XrayConfigBuilder().buildVlessRealityConfig(
                profile,
                ruBypassEnabled = true
            )
        )

        val stream = root.getJSONArray("outbounds")
            .getJSONObject(0)
            .getJSONObject("streamSettings")

        assertEquals("xhttp", stream.getString("network"))
        assertEquals(
            2,
            root.getJSONObject("routing").getJSONArray("rules").length()
        )
    }

    private fun routingTestProfile() = VlessRealityProfile(
        uuid = "routing-test-uuid",
        address = "example.com",
        port = 443,
        fingerprint = "chrome",
        publicKey = "routing-test-key",
        shortId = "12345678",
        serverName = "example.com",
        spiderX = "/"
    )
    private fun assertContains(json: String, expected: String) {
        assertTrue(
            "Expected JSON to contain: $expected\nActual JSON:\n$json",
            json.contains(expected)
        )
    }

    private fun assertRejected(block: () -> Unit) {
        assertTrue(
            "Expected profile validation to reject the input",
            runCatching { block() }.isFailure
        )
    }
    @Test
    fun buildsGrpcRealityConfigPreservingRouting() {
        val profile = routingTestProfile().copy(
            transport = "grpc",
            grpcServiceName = "service/test",
            grpcAuthority = "cdn.example.com",
            grpcMultiMode = true
        )
        val json = XrayConfigBuilder().buildVlessRealityConfig(profile, ruBypassEnabled = true)
        val root = JSONObject(json)
        val stream = root.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings")
        assertEquals("grpc", stream.getString("network"))
        assertEquals("reality", stream.getString("security"))
        val grpc = stream.getJSONObject("grpcSettings")
        assertEquals("service/test", grpc.getString("serviceName"))
        assertEquals("cdn.example.com", grpc.getString("authority"))
        assertTrue(grpc.getBoolean("multiMode"))
        assertFalse(stream.has("xhttpSettings"))
        assertEquals(2, root.getJSONObject("routing").getJSONArray("rules").length())
    }

    @Test
    fun grpcRejectsVisionFlow() {
        val profile = routingTestProfile().copy(transport = "grpc", flow = "xtls-rprx-vision")
        assertRejected { XrayConfigBuilder().buildVlessRealityConfig(profile) }
    }
}
