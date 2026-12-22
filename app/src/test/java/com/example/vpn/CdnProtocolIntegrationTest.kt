package com.example.vpn

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder
import java.util.Base64
import java.io.File

class CdnProtocolIntegrationTest {
    private val id = "00000000-0000-4000-8000-000000000001"
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val encryption = "mlkem768x25519plus.native.1rtt.$key"
    private val base = "vless://$id@edge.example.test:443?security=tls&type=xhttp&sni=cert.example.test&host=edge.example.test&path=%2Fapi%2Ftransport&mode=packet-up"
    private val options = """{"uplinkHTTPMethod":"GET","uplinkDataPlacement":"header","uplinkDataKey":"X-Payload","uplinkChunkSize":"2048-4096","sessionIDPlacement":"header","sessionIDKey":"X-Session-Id","seqPlacement":"header","seqKey":"X-Sequence","xPaddingObfsMode":true,"xPaddingPlacement":"cookie","xPaddingKey":"padding","xPaddingMethod":"tokenish","sessionIDTable":"Base62","sessionIDLength":"16-24"}"""

    @Test fun managedAndThirdPartyCdnProfilesPreserveEncryptionAndTransportThroughStorage() {
        val uri = base + "&encryption=$encryption&extra=" + encode(options)
        for (feed in listOf(uri, Base64.getEncoder().encodeToString(uri.toByteArray()))) {
            val managed = SubscriptionParser.parseResult(feed).profiles.single()
            val imported = SubscriptionParser.parseResult(feed, thirdParty = true).profiles.single()
            assertEquals(managed, imported)
            val restored = VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(imported))
            assertEquals(imported, restored)
            val outbound = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(restored, endpoint = "1.1.1.1"))
                .getJSONArray("outbounds").getJSONObject(0)
            val settings = outbound.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
            assertEquals(encryption, settings.getJSONArray("users").getJSONObject(0).getString("encryption"))
            val stream = outbound.getJSONObject("streamSettings")
            assertFalse(stream.getJSONObject("tlsSettings").getBoolean("allowInsecure"))
            assertEquals("cert.example.test", stream.getJSONObject("tlsSettings").getString("serverName"))
            assertEquals("1.1.1.1", settings.getString("address"))
            val xhttp = stream.getJSONObject("xhttpSettings")
            assertEquals("edge.example.test", xhttp.getString("host"))
            assertEquals("/api/transport", xhttp.getString("path"))
            assertEquals("GET", xhttp.getJSONObject("extra").getString("uplinkHTTPMethod"))
            assertEquals("header", xhttp.getJSONObject("extra").getString("uplinkDataPlacement"))
        }
    }

    @Test fun managedCdnAndExistingRealityWorkWithoutAddingDeprecatedTransports() {
        val tls = listOf("tcp", "ws", "grpc", "xhttp").map {
            base.replace("type=xhttp", "type=$it").replace("&mode=packet-up", "")
        }
        val reality = "vless://$id@node.example.test:443?security=reality&pbk=fixture&sid=abcd&sni=cert.example.test&type=tcp&flow=xtls-rprx-vision"
        assertEquals(2, SubscriptionParser.parseResult((tls + reality).joinToString("\n")).profiles.size)
        assertEquals(5, SubscriptionParser.parseResult((tls + reality).joinToString("\n"), thirdParty = true).profiles.size)
        val profile = VlessUriParser.parse(reality)
        assertEquals("none", profile.vlessEncryption)
        assertEquals(profile, VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(profile)))
    }

    @Test fun incompatibleModesAndRequestFramingCannotReachTheCore() {
        val invalid = listOf(
            """{"uplinkHTTPMethod":"GET"}""",
            """{"uplinkHTTPMethod":"CONNECT"}""",
            """{"uplinkDataKey":"Host"}""",
            """{"uplinkDataPlacement":"header","uplinkChunkSize":1000000}""",
            """{"sessionIDPlacement":"header","seqPlacement":"header","sessionIDKey":"X-Same","seqKey":"x-same"}""",
            """{"sessionIDTable":"number","sessionIDLength":2}""",
            """{"downloadSettings":{"address":"127.0.0.1"}}""",
            """{"headers":{"Host":"untrusted.example.test"}}""",
            """{"xmux":{"maxConcurrency":4,"maxConnections":4}}""",
            """{"xPaddingBytes":0}""",
            """{"uplinkDataKey":"X-Foo\r\nHost"}"""
        )
        for (extra in invalid) for (thirdParty in listOf(false, true)) {
            assertTrue(SubscriptionParser.parseResult(base + "&extra=" + encode(extra), thirdParty).profiles.isEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) {
            XhttpTuning.canonicalize(options, "stream-up")
        }
    }

    @Test fun unsafeTlsAndUnprotectedPublicConnectionsAreRejectedForBothSources() {
        for (thirdParty in listOf(false, true)) {
            for (uri in listOf(base + "&allowInsecure=1", base.replace("security=tls", "security=none"),
                base + "&flow=xtls-rprx-vision", base + "&security=reality")) {
                assertTrue(SubscriptionParser.parseResult(uri, thirdParty).profiles.isEmpty())
            }
        }
    }

    @Test fun encryptionIsNeverSilentlyRemovedOrDowngraded() {
        for (invalid in listOf("aes-128-cfb", "mlkem768x25519plus.native.1rtt.invalid",
            "mlkem768x25519plus.native.1rtt.100-0-10.$key", "$encryption.$key")) {
            for (thirdParty in listOf(false, true)) {
                val result = SubscriptionParser.parseResult(base + "&encryption=" + encode(invalid), thirdParty)
                assertTrue(result.profiles.isEmpty())
                assertEquals(1, result.unsupportedReasons["VLESS_ENCRYPTION"])
            }
        }
        assertEquals(encryption, VlessUriParser.parse(base + "&encryption=$encryption").vlessEncryption)
    }

    @Test fun mlkemAuthenticationSurvivesUriAndStorageWithinTheBoundedFormat() {
        val publicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(1184) { (it % 251).toByte() })
        val value = "mlkem768x25519plus.native.1rtt.$publicKey"
        for (thirdParty in listOf(false, true)) {
            val profile = SubscriptionParser.parseResult(base + "&encryption=$value", thirdParty).profiles.single()
            assertEquals(value, VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(profile)).vlessEncryption)
            assertTrue(VlessProfileValidator.isValid(profile))
        }
    }

    @Test fun existingTcpVisionUdp443IsNotLostDuringCdnAdaptation() {
        val uri = "vless://$id@node.example.test:443?security=reality&pbk=fixture&sid=abcd&sni=cert.example.test&type=tcp&flow=xtls-rprx-vision-udp443"
        for (thirdParty in listOf(false, true)) {
            val profile = SubscriptionParser.parseResult(uri, thirdParty).profiles.single()
            assertEquals("xtls-rprx-vision-udp443", profile.flow)
            assertTrue(VlessProfileValidator.isValid(profile))
        }
    }

    @Test fun changingOriginKeyChangesProbeIdentityWithoutInvalidatingLegacyKeys() {
        val profile = VlessUriParser.parse(base)
        assertNotEquals(SmartConnectProfileKey.of(profile), SmartConnectProfileKey.of(profile.copy(vlessEncryption = encryption)))
        assertEquals(SmartConnectProfileKey.of(profile), SmartConnectProfileKey.of(profile.copy()))
        val legacyJson = JSONObject(VlessRealityProfileJson.encode(profile)).apply { remove("vlessEncryption") }.toString()
        assertEquals("none", VlessRealityProfileJson.decode(legacyJson).vlessEncryption)
    }

    @Test fun cdnVariantsOnOneAddressSurviveRefreshAsSeparateCandidates() {
        val first = VlessUriParser.parse(base)
        val second = VlessUriParser.parse(base.replace("mode=packet-up", "mode=stream-up"))
        val third = VlessUriParser.parse(base + "&extra=" + encode(options))
        val update = SubscriptionParseResult(listOf(first, second, third))
        assertEquals(3, SubscriptionRefreshPolicy.reconcile(emptyList(), update).size)
    }

    @Test fun paddingValuesCannotConflictAcrossUriAndExtra() {
        val extra = encode("""{"xPaddingBytes":"100-1000"}""")
        for (thirdParty in listOf(false, true)) {
            assertTrue(SubscriptionParser.parseResult(base + "&x_padding_bytes=10-20&extra=$extra", thirdParty).profiles.isEmpty())
        }
    }

    @Test fun serverRendererOutputIsUsableByBothClientSubscriptionPaths() {
        val path = System.getProperty("justin.cdn.contract")
        org.junit.Assume.assumeTrue("Run tools/run_protocol_tests.py for the generated server contract", path != null)
        val contracts = JSONArray(File(path!!).readText())
        assertEquals(3, contracts.length())
        for (index in 0 until contracts.length()) {
            val contract = contracts.getJSONObject(index)
            val expected = contract.getJSONObject("client").getJSONArray("outbounds").getJSONObject(0)
            val origin = contract.getJSONObject("origin").getJSONArray("inbounds").getJSONObject(0)
            for (thirdParty in listOf(false, true)) {
                val profile = SubscriptionParser.parseResult(contract.getString("uri"), thirdParty).profiles.single()
                assertEquals("SE", SubscriptionDisplayText.managedCountry(profile.label))
                val actual = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile))
                    .getJSONArray("outbounds").getJSONObject(0)
                assertEquals(jsonStructure(expected.getJSONObject("settings")), jsonStructure(actual.getJSONObject("settings")))
                val settings = actual.getJSONObject("streamSettings").getJSONObject("xhttpSettings")
                val expectedSettings = expected.getJSONObject("streamSettings").getJSONObject("xhttpSettings")
                assertEquals(expectedSettings.getString("path"), settings.getString("path"))
                assertEquals(origin.getJSONObject("streamSettings").getJSONObject("xhttpSettings").getString("host"), settings.getString("host"))
                val extra = expectedSettings.getJSONObject("extra")
                if (extra.length() > 0) assertEquals(jsonStructure(extra), jsonStructure(settings.getJSONObject("extra")))
                assertFalse(actual.getJSONObject("streamSettings").getJSONObject("tlsSettings").getBoolean("allowInsecure"))
            }
        }
    }

    @Test fun threeXuiSessionAliasesAreValidatedAndPreserved() {
        val options = """{"mode":"packet-up","uplinkHTTPMethod":"GET","uplinkDataPlacement":"header","uplinkDataKey":"X-Payload","sessionIDPlacement":"header","sessionIDKey":"X-Session-Id","sessionPlacement":"header","sessionKey":"X-Session-Id","seqPlacement":"header","seqKey":"X-Sequence"}"""
        for (thirdParty in listOf(false, true)) {
            val result = SubscriptionParser.parseResult(base + "&extra=" + encode(options), thirdParty)
            assertEquals(0, result.unsupportedCount)
            val profile = result.profiles.single()
            val extra = JSONObject(profile.xhttpTuning)
            assertEquals("header", extra.getString("sessionIDPlacement"))
            assertEquals("X-Session-Id", extra.getString("sessionIDKey"))
            assertFalse(extra.has("sessionPlacement"))
            assertFalse(extra.has("sessionKey"))
            val outbound = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile))
                .getJSONArray("outbounds").getJSONObject(0)
                .getJSONObject("streamSettings").getJSONObject("xhttpSettings").getJSONObject("extra")
            assertEquals("GET", outbound.getString("uplinkHTTPMethod"))
            assertEquals("X-Session-Id", outbound.getString("sessionIDKey"))
        }
        val legacy = JSONObject(XhttpTuning.canonicalize(
            """{"sessionPlacement":"header","sessionKey":"X-Session-Id"}""", "packet-up"
        ))
        assertEquals("header", legacy.getString("sessionIDPlacement"))
        assertEquals("X-Session-Id", legacy.getString("sessionIDKey"))
        for (extra in listOf(
            """{"sessionIDPlacement":"header","sessionPlacement":"query"}""",
            """{"sessionIDKey":"X-One","sessionKey":"X-Two"}""",
            """{"sessionPlacement":"header","sessionKey":"Host"}"""
        )) {
            assertEquals(
                1,
                SubscriptionParser.parseResult(base + "&extra=" + encode(extra))
                    .unsupportedReasons["XHTTP_OPTIONS"]
            )
        }
    }

    @Test fun rejectedCdnOptionsDoNotDeleteThePreviouslyWorkingCandidate() {
        val good = VlessUriParser.parse(base)
        val update = SubscriptionParser.parseResult(base.replace("edge.example.test:443", "other.example.test:443") +
            "\n" + base + "&extra=" + encode("""{"unsupportedFutureOption":true}"""))
        assertFalse(update.isComplete)
        assertEquals(2, SubscriptionRefreshPolicy.reconcile(listOf(good), update).size)
    }

    // JSONObject.similar is not part of Android's compile API. Compare trees using common APIs.
    private fun jsonStructure(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().sorted().associateWith { jsonStructure(value.get(it)) }
        is JSONArray -> List(value.length()) { jsonStructure(value.get(it)) }
        JSONObject.NULL -> null
        else -> value
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
}
