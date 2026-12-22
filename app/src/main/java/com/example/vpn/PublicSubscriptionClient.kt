package com.example.vpn

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

internal class PublicSubscriptionClient {
    private val client = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = PublicEndpoint.resolve(hostname)
        })
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    fun fetch(url: String): DownloadedSubscription {
        val original = PublicSubscriptionUrl.parse(url) ?: fail(ImportError.INVALID_URL)
        var current = original
        val seen = mutableSetOf(original)
        repeat(MAX_REDIRECTS + 1) {
            val request = Request.Builder().url(current)
                .header("Accept", "text/plain, text/*, */*")
                .header("User-Agent", "JustinVPN/1.0")
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isRedirect) {
                        val target = PublicSubscriptionUrl.redirect(original, current, response.header("Location"))
                            ?.takeIf(seen::add) ?: fail(ImportError.REDIRECT)
                        current = target
                    } else {
                        if (!response.isSuccessful) {
                            throw SubscriptionImportException(ImportError.HTTP, "http=" + response.code)
                        }
                        val body = response.body ?: fail(ImportError.NO_SUPPORTED_PROFILES)
                        if (body.contentLength() > ImportedSubscriptionLoader.MAX_BODY_SIZE) fail(ImportError.TOO_LARGE)
                        val bytes = body.byteStream().use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            var count = input.read(buffer)
                            while (count != -1) {
                                if (count > ImportedSubscriptionLoader.MAX_BODY_SIZE - output.size()) {
                                    fail(ImportError.TOO_LARGE)
                                }
                                output.write(buffer, 0, count)
                                count = input.read(buffer)
                            }
                            output.toByteArray()
                        }
                        val text = bytes.toString(Charsets.UTF_8)
                        if (text.removePrefix("\uFEFF").trimStart().startsWith('<')) fail(ImportError.OTHER_DOCUMENT)
                        return DownloadedSubscription(text, response.header("profile-title"))
                    }
                }
            } catch (error: IOException) {
                throw SubscriptionImportException(ImportError.NETWORK, SafeDiagnostics.failureReason(error))
            }
        }
        fail(ImportError.REDIRECT)
    }

    private fun fail(error: ImportError): Nothing = throw SubscriptionImportException(error)

    private companion object {
        const val MAX_REDIRECTS = 2
    }
}

internal object PublicSubscriptionUrl {
    fun parse(value: String): HttpUrl? = value.trim().toHttpUrlOrNull()?.takeIf(::allowed)

    fun redirect(original: HttpUrl, from: HttpUrl, location: String?): HttpUrl? {
        val next = location?.takeIf { it.length <= 8_192 }?.let(from::resolve)?.takeIf(::allowed) ?: return null
        return next.takeIf {
            next.host == from.host && next.port == from.port ||
                (from == original && isKnownMirror(original, next))
        }
    }

    private fun allowed(url: HttpUrl): Boolean = url.scheme == "https" && url.username.isEmpty() &&
        url.password.isEmpty() && url.fragment == null && PublicEndpoint.allowsHost(url.host)

    private fun isKnownMirror(original: HttpUrl, next: HttpUrl): Boolean {
        if (original.host != "translate.yandex.ru" || original.port != 443 ||
            original.encodedPath != "/translate" || next.host != "translated.turbopages.org" ||
            next.port != 443 || !next.encodedPath.startsWith("/proxy_u/")
        ) return false
        val raw = original.queryParameter("url")?.let(::parse) ?: return false
        return raw.host == "bitbucket.org" && raw.port == 443 && raw.query == null &&
            raw.pathSegments.take(4) == listOf("igareck", "vpn-configs-for-russia", "raw", "main") &&
            raw.pathSegments.lastOrNull()?.endsWith(".txt", ignoreCase = true) == true
    }
}
