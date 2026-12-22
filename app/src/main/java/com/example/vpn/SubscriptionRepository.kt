package com.example.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Loads HTTPS subscription profiles by default.
 *
 * Explicit localContent can be supplied for offline tests.
 * This class does not start or control the VPN.
 */
class SubscriptionRepository(
    private val client: SubscriptionClient = SubscriptionClient(),
    private val localContent: String? = null
) {

    suspend fun loadUpdate(subscriptionUrl: String, compareImport: Boolean = false,
        managedDeviceId: String? = null): SubscriptionParseResult =
        withContext(Dispatchers.IO) {
            val content = localContent ?: run {
                require(subscriptionUrl.isNotBlank()) {
                    "JustinVPN subscription URL is not configured"
                }
                if (managedDeviceId != null) client.fetchManaged(subscriptionUrl, managedDeviceId)
                else client.fetch(subscriptionUrl)
            }

            val managed = SubscriptionParser.parseResult(content)
            if (compareImport) {
                runCatching { SubscriptionParser.parseResult(content, thirdParty = true) }
                    .onSuccess { imported ->
                        android.util.Log.i("JustinImport", "same-response: managed=${managed.profiles.size} " +
                            "imported=${imported.profiles.size} malformed=${imported.issues.size} unsupported=${imported.unsupportedReasons}")
                    }
                    .onFailure { android.util.Log.w("JustinImport", "same-response: parse rejected") }
            }
            managed
        }
}

