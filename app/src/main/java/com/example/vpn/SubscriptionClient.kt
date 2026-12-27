package com.example.vpn

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Downloads subscription content without changing VPN state.
 *
 * PHASE 3B.2 scope:
 * - HTTPS GET only
 * - bounded response size
 * - connection/read timeouts
 * - redirects disabled
 * - no parser or VPN side effects
 */
class SubscriptionClient(
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    private val openConnection: (URL) -> HttpURLConnection = { url ->
        (url.openConnection() as? HttpURLConnection)
            ?: throw IOException("Unable to open subscription connection")
    },
) {

    fun fetch(url: String): String = fetchResponse(url).body

    /** Only the account-managed source sends this per-account installation identifier. */
    internal fun fetchManaged(url: String, deviceId: String): String {
        require(Regex("[0-9a-f]{32}").matches(deviceId)) { "Invalid managed device identifier" }
        require(ManagedFeedOrigin.accepts(url)) { "Unapproved managed subscription origin" }
        return fetchResponse(url, "jv1-$deviceId").body
    }

    internal fun fetchResponse(url: String): DownloadedSubscription = fetchResponse(url, null)

    private fun fetchResponse(url: String, hwid: String?): DownloadedSubscription = try {
        fetchContent(url, hwid)
    } catch (error: SubscriptionHttpException) {
        throw error
    } catch (error: IllegalArgumentException) {
        throw IllegalArgumentException("Subscription request rejected (${SafeDiagnostics.failureReason(error)})")
    } catch (error: IOException) {
        throw IOException("Subscription request failed (${SafeDiagnostics.failureReason(error)})")
    }

    private fun fetchContent(url: String, hwid: String?): DownloadedSubscription {
        val uri = runCatching { URI(url.trim()) }
            .getOrElse { throw IllegalArgumentException("Invalid subscription URL") }

        require(uri.scheme.equals("https", ignoreCase = true)) {
            "Subscription URL must use HTTPS"
        }

        val connection = openConnection(uri.toURL())

        return try {
            if (hwid != null) connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "text/plain, text/*, */*")
            connection.setRequestProperty("User-Agent", "JustinVPN/1.0")
            if (hwid != null) connection.setRequestProperty("X-HWID", hwid)

            connection.connect()

            val statusCode = connection.responseCode
            if (hwid != null || statusCode !in 200..299) {
                val hwidFailure = when {
                    connection.getHeaderField("X-Hwid-Blocked").equals("true", true) -> SubscriptionHwidFailure.BLOCKED
                    connection.getHeaderField("X-Hwid-Max-Devices-Reached").equals("true", true) ||
                        (statusCode !in 200..299 && connection.getHeaderField("X-Hwid-Limit").equals("true", true)) -> SubscriptionHwidFailure.LIMIT
                    // 3X-UI uses X-Hwid-Limit on successful, already registered full slots.
                    // Only an explicit denial header or the legacy non-success response revokes access.
                    connection.getHeaderField("X-Hwid-Not-Supported").equals("true", true) -> SubscriptionHwidFailure.MISSING
                    else -> SubscriptionHwidFailure.NONE
                }
                if (statusCode !in 200..299 || hwidFailure != SubscriptionHwidFailure.NONE)
                    throw SubscriptionHttpException(statusCode, hwidFailure)
            }

            if (hwid != null && (statusCode != 200 || connection.getHeaderField("Content-Range") != null))
                throw IOException("Incomplete managed subscription")
            val declaredLength = connection.contentLengthLong
            require(declaredLength <= maxResponseBytes.toLong() || declaredLength < 0) {
                "Subscription response is too large"
            }

            val body = connection.inputStream.use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                val output = java.io.ByteArrayOutputStream()
                var total = 0

                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break

                    total += count
                    require(total <= maxResponseBytes) {
                        "Subscription response is too large"
                    }

                    output.write(buffer, 0, count)
                }

                if (hwid != null && declaredLength >= 0 && declaredLength != total.toLong())
                    throw IOException("Incomplete managed subscription")
                output.toString(Charsets.UTF_8.name())
            }
            DownloadedSubscription(body, connection.getHeaderField("profile-title"))
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        private const val DEFAULT_READ_TIMEOUT_MS = 15_000
        private const val DEFAULT_MAX_RESPONSE_BYTES = 1 * 1024 * 1024
    }
}

internal class DownloadedSubscription(val body: String, val title: String?)

internal enum class SubscriptionHwidFailure { NONE, MISSING, LIMIT, BLOCKED }

internal class SubscriptionHttpException(
    val statusCode: Int,
    val hwidFailure: SubscriptionHwidFailure,
) : IOException("Subscription HTTP $statusCode (${hwidFailure.name})")



/** Exact first-party feed origins. Do not follow redirects or infer new hosts from account data. */
internal object ManagedFeedOrigin {
    fun accepts(value: String): Boolean {
        val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return false
        val path = uri.rawPath ?: return false
        return uri.scheme.equals("https", true) &&
            (uri.host?.lowercase(java.util.Locale.ROOT) in setOf("fi.example.invalid", "se.example.invalid")) &&
            uri.port == 2096 && uri.rawUserInfo == null && uri.rawFragment == null &&
            path.length > 1 && path.startsWith("/") && !path.startsWith("//") &&
            uri.normalize().rawPath == path &&
            !Regex("%(?:2e|2f|5c)", RegexOption.IGNORE_CASE).containsMatchIn(path) && '\\' !in path
    }
}
