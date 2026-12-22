package com.example.vpn

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.net.URLEncoder
import java.util.Base64

class SubscriptionImportRegressionTest {
    private val id = "00000000-0000-4000-8000-000000000001"
    private val node = "vless://$id@node.example.test"
    private val reality = "security=reality&pbk=test-key&sid=abcd&sni=cert.example.test"
    private val loader = ImportedSubscriptionLoader()

    @Test fun theSameTwelveRealityNodesSurviveBothParsers() {
        val extra = encode("""{"noGRPCHeader":false,"scMaxEachPostBytes":"10000-20000","xmux":{"maxConcurrency":"4-8"}}""")
        val feed = (0 until 12).joinToString("\n") { i ->
            val port = 443 + i
            val transport = when {
                i < 2 -> "tcp"
                i == 11 -> "grpc&serviceName=fixture"
                else -> "xhttp&path=%2Fxray&extra=$extra"
            }
            "$node:$port?$reality&type=$transport"
        }
        // A consistent HTTPS response must give the same usable profiles to either entry point.
        val managed = SubscriptionParser.parseResult(feed).profiles
        val imported = loader.parse(feed).profiles
        assertEquals(12, managed.size)
        assertEquals(managed, imported)
        assertTrue(imported[2].xhttpTuning.contains("noGRPCHeader"))
    }

    @Test fun panelXhttpModeAndPaddingSurviveImportedRefresh() {
        val tcp = List(2) { "$node:${443 + it}?$reality&type=tcp" }
        val modes = listOf("auto", "packet-up", "stream-up", "stream-one")
        val xhttp = List(10) { index ->
            val mode = modes[index % modes.size]
            val extra = encode("""{"mode":"$mode","xPaddingBytes":"100-1000"}""")
            "$node:${445 + index}?$reality&type=xhttp&path=%2Fsp" +
                "&mode=$mode&x_padding_bytes=100-1000&extra=$extra"
        }
        val saved = loader.parse(tcp.joinToString("\n")).profiles
        val update = loader.parse((tcp + xhttp).joinToString("\n"))
        val refreshed = SubscriptionRefreshPolicy.reconcile(saved, update)

        assertEquals((443..454).toList(), refreshed.map { it.port })
        assertEquals(0, update.unsupportedCount)
        assertTrue(update.issues.isEmpty())
        val builder = XrayConfigBuilder()
        for ((index, profile) in refreshed.drop(2).withIndex()) {
            val settings = JSONObject(builder.buildVlessRealityConfig(profile))
                .getJSONArray("outbounds").getJSONObject(0)
                .getJSONObject("streamSettings").getJSONObject("xhttpSettings")
            assertEquals(modes[index % modes.size], settings.getString("mode"))
            assertEquals("/sp", settings.getString("path"))
            assertEquals("100-1000", settings.getJSONObject("extra").getString("xPaddingBytes"))
            assertFalse(settings.getJSONObject("extra").has("mode"))
        }
    }

    @Test fun redundantXhttpModeMustMatchTheUriMode() {
        val match = "$node:443?$reality&type=xhttp&extra=" + encode("""{"mode":"auto"}""")
        val conflicting = listOf(
            "$node:444?$reality&type=xhttp&mode=packet-up&extra=" + encode("""{"mode":"auto"}"""),
            "$node:445?$reality&type=xhttp&extra=" + encode("""{"mode":null}"""),
            "$node:446?$reality&type=xhttp&mode=auto&extra=" +
                encode("""{"mode":"auto","downloadSettings":{}}""")
        )
        val result = loader.parse((listOf(match) + conflicting).joinToString("\n"))

        assertEquals(443, result.profiles.single().port)
        assertEquals("auto", result.profiles.single().xhttpMode)
        assertTrue(result.profiles.single().xhttpTuning.isEmpty())
        assertEquals(3, result.unsupportedReasons["XHTTP_OPTIONS"])
    }

    @Test fun neitherParserSilentlyDiscardsUnknownXhttpOptions() {
        val managedUrl = "https://panel.example.test/managed-fixture"
        val otherUrl = "https://panel.example.test/other-fixture"
        val extra = encode("""{"headers":{}}""")
        val feed = (0 until 12).joinToString("\n") { index ->
            val port = 443 + index
            val transport = if (index < 2) "tcp" else "xhttp&path=%2Fxray&extra=$extra"
            "$node:$port?$reality&type=$transport"
        }
        val expected = SubscriptionParser.parseResult(feed).profiles
        assertEquals(2, expected.size)
        assertEquals(expected, loader.parse(feed, managedUrl, managedUrl).profiles)
        assertEquals(2, loader.parse(feed, otherUrl, managedUrl).profiles.size)
        assertEquals(2, loader.parse(feed).profiles.size)
        assertFalse(SubscriptionParser.parseResult(feed).isComplete)
    }

    @Test fun supportedTlsTransportsAndVmessRoundTripIntoXray() {
        val ws = "$node:443?security=tls&type=ws&host=ws.example.test&sni=cert.example.test&path=test&alpn=http%2525252f1.1"
        val vmess = "vmess://" + base64(
            """{"v":"2","ps":"Fixture","add":"node.example.test","port":"443","id":"$id","aid":"0","net":"ws","tls":"tls","sni":"cert.example.test","host":"ws.example.test","path":"/test"}"""
        ) + "?fp=firefox"
        val feed = listOf(ws, "$node:444?security=tls&type=tcp",
            "$node:445?security=tls&type=grpc&serviceName=test",
            "$node:446?security=tls&type=xhttp&path=%2Ftest", vmess).joinToString("\n")
        val profiles = loader.parse(base64(feed)).profiles
        assertEquals(listOf("ws", "tcp", "grpc", "xhttp", "ws"), profiles.map { it.transport })
        assertEquals("http/1.1", profiles.first().tlsAlpn)
        assertEquals("/test", profiles.first().wsPath)
        assertEquals("firefox", profiles.last().fingerprint)
        assertEquals(5, SubscriptionRefreshPolicy.reconcile(emptyList(), loader.parse(feed)).size)
        for (profile in profiles) {
            assertEquals(profile, VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(profile)))
            val root = JSONObject(XrayConfigBuilder().buildVlessRealityConfig(profile, endpoint = "1.1.1.1"))
            val outbound = root.getJSONArray("outbounds").getJSONObject(0)
            val stream = outbound.getJSONObject("streamSettings")
            assertEquals("tls", stream.getString("security"))
            assertFalse(stream.getJSONObject("tlsSettings").getBoolean("allowInsecure"))
            assertEquals(profile.protocol.name.lowercase(), outbound.getString("protocol"))
            if (profile.transport == "ws") {
                assertEquals("ws.example.test", stream.getJSONObject("wsSettings").getString("host"))
                assertEquals("cert.example.test", stream.getJSONObject("tlsSettings").getString("serverName"))
            }
            assertEquals("1.1.1.1", outbound.getJSONObject("settings").getJSONArray("vnext")
                .getJSONObject(0).getString("address"))
        }
    }

    @Test fun unsafeOrOversizedOptionsAreKeptOutOfGeneratedConfigs() {
        val good = "$node:443?$reality&type=tcp"
        val unwanted = listOf(
            "$node:444?security=tls&type=ws&allowInsecure=1",
            "$node:445?$reality&type=xhttp&extra=" + encode("""{"downloadSettings":{}}"""),
            "$node:446?$reality&type=xhttp&extra=" + encode("""{"xmux":{"maxConcurrency":"1-1000000"}}"""),
            "$node:447?security=tls&security=reality&type=tcp",
            "vmess://not-json", "ss://unsupported-fixture"
        )
        val result = loader.parse((listOf(good) + unwanted).joinToString("\n"))
        assertEquals(listOf(443), result.profiles.map { it.port })
        assertEquals(4, result.unsupportedCount)
        assertEquals(2, result.issues.size)
        assertEquals(2, result.unsupportedReasons["XHTTP_OPTIONS"])
        assertThrows(IllegalArgumentException::class.java) {
            BoundedProfileJson.parse("""{"option": [[[[]]]]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BoundedProfileJson.parse("""{"option": /* comment */ true}""")
        }
        assertEquals(ImportError.TOO_LARGE, assertThrows(SubscriptionImportException::class.java) {
            loader.parse("X".repeat(ImportedSubscriptionLoader.MAX_BODY_SIZE + 1))
        }.error)
    }

    @Test fun publicUrlsCheckEveryRedirectAndAllowTheVerifiedMirror() {
        val raw = "https://bitbucket.org/igareck/vpn-configs-for-russia/raw/main/fixture.txt"
        val original = PublicSubscriptionUrl.parse("https://translate.yandex.ru/translate?url=" + encode(raw))!!
        val mirror = "https://translated.turbopages.org/proxy_u/fixture/translated"
        assertEquals("translated.turbopages.org", PublicSubscriptionUrl.redirect(original, original, mirror)?.host)
        assertEquals("translate.yandex.ru", PublicSubscriptionUrl.redirect(original, original, "/another")?.host)
        for (target in listOf("https://other.example.test/source", "http://translate.yandex.ru/text",
            "https://127.0.0.1/fixture", "https://user:pass@translate.yandex.ru/fixture")) {
            assertNull(PublicSubscriptionUrl.redirect(original, original, target))
        }
        val other = PublicSubscriptionUrl.parse("https://not-the-mirror.example.test/fixture")!!
        assertNull(PublicSubscriptionUrl.redirect(other, other, mirror))
    }

    @Test fun aPublicDnsAnswerMayNotContainPrivateAddresses() {
        val publicAddress = InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))
        val internalAddress = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        assertEquals(listOf(publicAddress), PublicEndpoint.verified(listOf(publicAddress)))
        assertThrows(UnknownHostException::class.java) { PublicEndpoint.verified(listOf(publicAddress, internalAddress)) }
        for (url in listOf("https://127.0.0.1/fixture", "https://[::1]/fixture",
            "https://10.0.0.1/fixture", "https://service.local/fixture")) {
            assertNull(PublicSubscriptionUrl.parse(url))
        }
    }

    @Test fun aTimedOutNodeDoesNotStopTheManualQueue() = runBlocking {
        val fixture = loader.parse("$node:443?$reality&type=tcp").profiles.single()
        val profiles = List(15) { fixture.copy(port = 443 + it) }
        val outcomes = mutableListOf<LatencyResult>()
        ConnectionLatency.scan(
            profiles, { System.nanoTime() / 1_000_000 },
            measure = { profile, _ ->
                if (profile == profiles[12]) delay(Long.MAX_VALUE)
                8L
            },
            publish = { outcomes += it },
            maxLatencyMs = 75, budgetMs = Long.MAX_VALUE, profileLimit = profiles.size, reportNoResponse = true
        )
        assertEquals(profiles.map(SmartConnectProfileKey::of), outcomes.map { it.profileKey })
        assertNull(outcomes[12].milliseconds)
        assertEquals(8L, outcomes.last().milliseconds)
    }

    private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8.name())

    private fun base64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray())
}
