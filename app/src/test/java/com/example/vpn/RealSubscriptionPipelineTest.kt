package com.example.vpn

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RealSubscriptionPipelineTest {

    @Test
    fun realSubscriptionBuildsValidXrayConfig() {
        val subscriptionUrl = System.getenv("JUSTINVPN_SUB_URL")

        assumeTrue(
            "JUSTINVPN_SUB_URL is not set",
            !subscriptionUrl.isNullOrBlank()
        )

        try {
            validateSubscription(subscriptionUrl!!)
        } catch (error: Exception) {
            throw AssertionError("Live subscription validation failed (${SafeDiagnostics.failureReason(error)})")
        } catch (_: AssertionError) {
            // JUnit comparisons can include expected/actual configuration values on failure.
            throw AssertionError("Live subscription validation failed a configuration assertion")
        }
    }

    private fun validateSubscription(subscriptionUrl: String) {
        val downloaded = SubscriptionClient().fetch(subscriptionUrl)
        assertFalse("Subscription response is empty", downloaded.isBlank())

        val profiles = SubscriptionParser.parse(downloaded)
        assertFalse("Subscription contains no supported profiles", profiles.isEmpty())

        println("REAL_SUBSCRIPTION_HTTP_OK=true")
        println("REAL_SUBSCRIPTION_PROFILES=${profiles.size}")

        profiles.forEachIndexed { index, profile ->
            val root = JSONObject(
                XrayConfigBuilder().buildVlessRealityConfig(profile)
            )

            val inbounds = root.getJSONArray("inbounds")
            val tun = inbounds.getJSONObject(0)

            assertEquals("Profile $index: wrong inbound tag", "tun-in", tun.getString("tag"))
            assertEquals("Profile $index: wrong inbound protocol", "tun", tun.getString("protocol"))
            assertEquals(
                "Profile $index: wrong TUN name",
                "tun0",
                tun.getJSONObject("settings").getString("name")
            )
            assertEquals(
                "Profile $index: wrong MTU",
                1500,
                tun.getJSONObject("settings").getInt("mtu")
            )

            val outbounds = root.getJSONArray("outbounds")
            val proxy = (0 until outbounds.length())
                .asSequence()
                .map { outbounds.getJSONObject(it) }
                .firstOrNull { it.optString("tag") == "proxy" }

            assertTrue("Profile $index: missing proxy outbound", proxy != null)
            proxy!!

            assertEquals("Profile $index: wrong protocol", "vless", proxy.getString("protocol"))

            val settings = proxy.getJSONObject("settings")
            val server = settings.getJSONArray("vnext").getJSONObject(0)
            val user = server.getJSONArray("users").getJSONObject(0)

            assertEquals("Profile $index: wrong encryption", profile.vlessEncryption, user.getString("encryption"))
            assertEquals("Profile $index: wrong server address", profile.address, server.getString("address"))
            assertEquals("Profile $index: wrong server port", profile.port, server.getInt("port"))

            val stream = proxy.getJSONObject("streamSettings")
            assertEquals(
                "Profile $index: transport mismatch",
                profile.transport.lowercase(),
                stream.getString("network").lowercase()
            )
            assertEquals(
                "Profile $index: security mismatch",
                profile.security.name.lowercase(),
                stream.getString("security").lowercase()
            )

            val routingRules = root.getJSONObject("routing").getJSONArray("rules")
            assertTrue(
                "Profile $index: missing TUN-to-proxy routing rule",
                (0 until routingRules.length()).any { ruleIndex ->
                    val rule = routingRules.getJSONObject(ruleIndex)
                    rule.optJSONArray("inboundTag")?.let { tags ->
                        (0 until tags.length()).any { tags.optString(it) == "tun-in" } &&
                            rule.optString("outboundTag") == "proxy"
                    } ?: false
                }
            )

            println(
                "PROFILE_$index=transport=${profile.transport.lowercase()} config_valid=true"
            )
        }
    }
}
