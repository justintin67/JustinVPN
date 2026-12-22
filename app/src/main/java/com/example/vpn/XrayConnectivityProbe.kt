package com.example.vpn

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** Checks HTTPS through the active Xray outbound using a cancellable socket. */
internal class XrayConnectivityProbe(
    val port: Int,
    val password: String,
    timeoutMs: Long = 12_000L,
    baseClient: OkHttpClient = clientTemplate
) {
    companion object {
        const val LISTEN_ADDRESS = "127.0.0.1"
        const val USER = "justinvpn-probe"
        const val PRIMARY_HOST = "cp.cloudflare.com"
        const val FALLBACK_HOST = "www.gstatic.com"

        private val random = SecureRandom()
        private val clientTemplate = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .build()

        fun create(timeoutMs: Long = 12_000L): XrayConnectivityProbe {
            val port = ServerSocket(0, 1, InetAddress.getByName(LISTEN_ADDRESS)).use {
                it.localPort
            }
            val password = ByteArray(24).also(random::nextBytes).joinToString("") {
                "%02x".format(it)
            }
            return XrayConnectivityProbe(port, password, timeoutMs)
        }
    }

    init {
        require(port in 1..65535)
        require(password.isNotBlank())
    }

    private val client = baseClient.newBuilder()
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(LISTEN_ADDRESS, port)))
        .proxyAuthenticator { _, response ->
            if (response.request.header("Proxy-Authorization") != null) {
                null
            } else {
                response.request.newBuilder()
                    .header("Proxy-Authorization", Credentials.basic(USER, password))
                    .build()
            }
        }
        .build()

    internal val tunnelClient: OkHttpClient get() = client

    suspend fun checkPrimary(): Long = measureDelay(PRIMARY_HOST)

    suspend fun checkFallback(): Long = measureDelay(FALLBACK_HOST)

    /** Both independent HTTPS origins must confirm internet access through the same proxy. */
    suspend fun checkBoth(): Long = coroutineScope {
        val fallback = async { checkFallback() }
        maxOf(checkPrimary(), fallback.await())
    }

    private suspend fun measureDelay(host: String): Long =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url("https://$host/generate_204").build()
            val call = client.newCall(request)
            val startedAt = System.nanoTime()
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(ProbeFailure(host, SafeDiagnostics.failureReason(e)))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (it.code != 204 || (it.body?.contentLength() ?: -1) > 0) {
                                throw ProbeFailure(host, "HTTP_${it.code}")
                            }
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                        }
                    })
                }
            })
        }

    class ProbeFailure(val checkHost: String, val reason: String) : IOException("Connectivity check failed")
}
