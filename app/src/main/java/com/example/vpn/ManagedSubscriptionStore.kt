package com.example.vpn

import android.content.Context
import java.net.URI

/** Reads the legacy debug URL for compatibility with existing imported subscriptions. */
internal class ManagedSubscriptionStore(context: Context) {
    private val backing = EncryptedSubscriptionFile(
        context, "managed-subscription-v1", "justinvpn_managed_subscription_v1", 16 * 1024
    )

    fun load(): String? = backing.read()?.toString(Charsets.UTF_8)

    companion object {
        fun validatedUrl(value: String): String {
            val text = value.trim()
            if (text.length > ImportedSubscriptionLoader.MAX_URL_LENGTH) {
                throw SubscriptionImportException(ImportError.TOO_LARGE)
            }
            val uri = runCatching { URI(text) }.getOrNull()
            if (uri?.scheme?.equals("https", true) != true || uri.host.isNullOrBlank() ||
                uri.rawUserInfo != null || uri.rawFragment != null || uri.port !in -1..65535 || uri.port == 0
            ) throw SubscriptionImportException(ImportError.INVALID_URL)
            return uri.toASCIIString()
        }
    }
}
