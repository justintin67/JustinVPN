package com.example.vpn

import java.net.URI
import okio.ByteString.Companion.decodeBase64

internal enum class ImportError { INVALID_URL, NO_SUPPORTED_PROFILES, TOO_LARGE, DUPLICATE, NETWORK, STORAGE, REDIRECT, HTTP, OTHER_DOCUMENT }

internal class SubscriptionImportException(val error: ImportError, val reason: String = "") : Exception(error.name)

internal class ImportedSubscriptionLoader(private val client: PublicSubscriptionClient = PublicSubscriptionClient()) {

    fun subscriptionUrl(input: String): String {
        val text = input.trim()
        if (text.length > MAX_URL_LENGTH) throw SubscriptionImportException(ImportError.TOO_LARGE)
        val uri = runCatching { URI(text) }.getOrNull()
        if (uri?.scheme?.equals("https", true) != true || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.rawFragment != null || uri.port !in -1..65535 || uri.port == 0 ||
            PublicSubscriptionUrl.parse(text) == null
        ) throw SubscriptionImportException(ImportError.INVALID_URL)
        return uri.toASCIIString()
    }

    fun isUrl(input: String): Boolean =
        input.startsWith("https:", ignoreCase = true) || input.startsWith("http:", ignoreCase = true)

    fun download(url: String, configuredManagedUrl: String?): SubscriptionParseResult =
        downloadForImport(url, configuredManagedUrl).first

    fun downloadForImport(url: String, configuredManagedUrl: String?): Pair<SubscriptionParseResult, String> {
        val verifiedUrl = subscriptionUrl(url)
        val response = client.fetch(verifiedUrl)
        return parse(response.body, verifiedUrl, configuredManagedUrl) to displayTitle(response.title)
    }

    private fun displayTitle(header: String?): String {
        val raw = header.orEmpty().take(512)
        val text = if (raw.startsWith("base64:", ignoreCase = true)) {
            raw.substringAfter(':').decodeBase64()?.utf8().orEmpty()
        } else raw
        return SubscriptionDisplayText.sanitize(text)
    }

    fun parse(
        text: String, verifiedUrl: String? = null, configuredManagedUrl: String? = null
    ): SubscriptionParseResult {
        if (text.length > MAX_BODY_SIZE || text.toByteArray(Charsets.UTF_8).size > MAX_BODY_SIZE) {
            throw SubscriptionImportException(ImportError.TOO_LARGE)
        }
        // Only the exact locally configured JustinVPN URL uses its built-in parser.
        // The HTTPS download and later dialing still follow the imported source guards.
        val sameAsManaged = verifiedUrl != null && verifiedUrl == configuredManagedUrl
        val result = try {
            SubscriptionParser.parseResult(text, thirdParty = !sameAsManaged)
        } catch (_: IllegalArgumentException) {
            throw SubscriptionImportException(ImportError.NO_SUPPORTED_PROFILES)
        }
        if (result.profiles.isEmpty()) {
            throw SubscriptionImportException(ImportError.NO_SUPPORTED_PROFILES)
        }
        if (result.profiles.size > MAX_PROFILES) throw SubscriptionImportException(ImportError.TOO_LARGE)
        return result
    }

    companion object {
        const val MAX_URL_LENGTH = 4_096
        const val MAX_BODY_SIZE = 1024 * 1024
        const val MAX_PROFILES = 512
        const val MAX_SUBSCRIPTIONS = 32
    }
}
