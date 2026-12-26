package com.example.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal class DiagnosticsFailure(val code: String) : IOException("Diagnostic failed: $code")

internal class DiagnosticsOrigin private constructor(val url: HttpUrl) {
    companion object {
        /** The measurement service is hosted beside the configured account API. */
        fun fromAccountApi(base: String): DiagnosticsOrigin? {
            val parsed = base.toHttpUrlOrNull() ?: return null
            if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
                parsed.query != null || parsed.fragment != null || parsed.encodedPath != "/" ||
                !PublicEndpoint.allowsHost(parsed.host)) return null
            return DiagnosticsOrigin(parsed.newBuilder().encodedPath("/justin-diagnostics/v1/").build())
        }
    }
}

internal data class TunnelSpeedSample(val pingMs: Long, val downloadMbps: Float, val uploadMbps: Float, val bytes: Long)

/** All requests go through the authenticated loopback inbound of the running Xray generation. */
internal class TunnelDiagnosticsSession(
    private val probe: XrayConnectivityProbe,
    val options: VpnRuntimeOptions,
    val origin: DiagnosticsOrigin?,
    private val isCurrent: () -> Boolean
) : AutoCloseable {
    companion object {
        const val DOWNLOAD_BYTES = 4 * 1024 * 1024
        const val UPLOAD_BYTES = 1024 * 1024
        fun megabitsPerSecond(bytes: Long, elapsedNs: Long): Float {
            require(bytes > 0 && elapsedNs > 0)
            return (bytes.toDouble() * 8_000.0 / elapsedNs).toFloat()
        }
    }
    @Volatile private var closed = false
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val random = SecureRandom()
    private val client = probe.tunnelClient.newBuilder().callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

    fun requireCurrent() {
        if (closed || !isCurrent()) throw DiagnosticsFailure("VPN_CHANGED")
    }
    suspend fun latency(): Long = coroutineScope {
        requireCurrent()
        val fallback = async { measureHttps(XrayConnectivityProbe.FALLBACK_HOST) }
        maxOf(measureHttps(XrayConnectivityProbe.PRIMARY_HOST), fallback.await()).also { requireCurrent() }
    }

    /** Runtime liveness only. latency() and the startup gate retain their strict criteria. */
    suspend fun reachableEndpoints(): Int = coroutineScope {
        requireCurrent()
        suspend fun checkHost(host: String): Int = try {
            measureHttps(host)
            1
        } catch (failure: IOException) {
            requireCurrent()
            0
        }
        val second = async { checkHost(XrayConnectivityProbe.FALLBACK_HOST) }
        val count = checkHost(XrayConnectivityProbe.PRIMARY_HOST) + second.await()
        requireCurrent()
        count
    }

    private suspend fun measureHttps(host: String): Long {
        val started = System.nanoTime()
        return request(Request.Builder().url("https://$host/generate_204").build(), 8_000) { response ->
            if (response.code != 204 || (response.body?.contentLength() ?: -1) > 0) throw DiagnosticsFailure("HTTP_${response.code}")
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        }
    }

    suspend fun speed(progress: (String) -> Unit): TunnelSpeedSample {
        requireCurrent()
        val endpoint = origin ?: throw DiagnosticsFailure("NO_MEASUREMENT_SERVER")
        progress("PING")
        val ping = latency()
        progress("DOWNLOAD")
        val startedDown = System.nanoTime()
        val down = request(Request.Builder().url(endpoint.url.newBuilder().addPathSegment("download")
            .addQueryParameter("bytes", DOWNLOAD_BYTES.toString()).build()).get().build()) { response ->
            verifyResponse(response)
            val body = response.body ?: throw DiagnosticsFailure("EMPTY_RESPONSE")
            if (body.contentLength() != DOWNLOAD_BYTES.toLong()) throw DiagnosticsFailure("INVALID_RESPONSE")
            val source = body.byteStream()
            val buffer = ByteArray(32 * 1024)
            var count = 0L
            while (true) {
                requireCurrent()
                val read = source.read(buffer)
                if (read < 0) break
                count += read
                if (count > DOWNLOAD_BYTES) throw DiagnosticsFailure("INVALID_RESPONSE")
            }
            if (count != DOWNLOAD_BYTES.toLong()) throw DiagnosticsFailure("INCOMPLETE_DOWNLOAD")
            count
        }
        val download = megabitsPerSecond(down, System.nanoTime() - startedDown)
        progress("UPLOAD")
        val chunk = ByteArray(32 * 1024).also(random::nextBytes)
        val payload = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = UPLOAD_BYTES.toLong()
            override fun writeTo(sink: BufferedSink) {
                var remaining = UPLOAD_BYTES
                while (remaining > 0) {
                    requireCurrent()
                    val size = minOf(chunk.size, remaining)
                    sink.write(chunk, 0, size)
                    remaining -= size
                }
            }
        }
        val startedUp = System.nanoTime()
        request(Request.Builder().url(endpoint.url.newBuilder().addPathSegment("upload").build()).post(payload).build()) { response ->
            verifyResponse(response)
            val body = response.body ?: throw DiagnosticsFailure("EMPTY_RESPONSE")
            val source = body.source()
            if (source.request(1025)) throw DiagnosticsFailure("INVALID_RESPONSE")
            if (JSONObject(source.readUtf8()).getLong("received") != UPLOAD_BYTES.toLong()) {
                throw DiagnosticsFailure("INCOMPLETE_UPLOAD")
            }
        }
        requireCurrent()
        return TunnelSpeedSample(ping, download, megabitsPerSecond(UPLOAD_BYTES.toLong(), System.nanoTime() - startedUp),
            down + UPLOAD_BYTES)
    }

    private fun verifyResponse(response: Response) {
        if (response.code != 200) throw DiagnosticsFailure(if (response.code == 404) "MEASUREMENT_NOT_DEPLOYED" else "HTTP_${response.code}")
        if (response.header("X-Justin-Diagnostics") != "1" || response.header("Content-Encoding")?.let { it != "identity" } == true) {
            throw DiagnosticsFailure("INVALID_RESPONSE")
        }
    }

    private suspend fun <T> request(request: Request, timeoutMs: Long = 20_000, read: (Response) -> T): T = coroutineScope {
        requireCurrent()
        val call = client.newCall(request.newBuilder().header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-store").build())
        calls += call
        try {
            requireCurrent()
            call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) { continuation.resumeWith(Result.failure(e)) }
                    override fun onResponse(call: Call, response: Response) {
                        continuation.resumeWith(runCatching { response.use { read(it).also { requireCurrent() } } })
                    }
                })
            }
        } finally { calls -= call }
    }

    suspend fun dns(): List<String> = coroutineScope {
        requireCurrent()
        val socket = Socket()
        sockets += socket
        try {
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { runCatching { socket.close() } }
                launch(Dispatchers.IO) {
                    continuation.resumeWith(runCatching {
                        requireCurrent()
                        socket.soTimeout = 5_000
                        socket.connect(InetSocketAddress(XrayConnectivityProbe.LISTEN_ADDRESS, probe.port), 1_000)
                        val output = DataOutputStream(socket.getOutputStream())
                        val auth = Credentials.basic(XrayConnectivityProbe.USER, probe.password)
                        output.writeBytes("CONNECT ${options.dnsServer}:53 HTTP/1.1\r\nHost: ${options.dnsServer}:53\r\n" +
                            "Proxy-Authorization: $auth\r\n\r\n")
                        output.flush()
                        val input = DataInputStream(socket.getInputStream())
                        val header = StringBuilder()
                        while (!header.endsWith("\r\n\r\n")) {
                            if (header.length >= 4096) throw DiagnosticsFailure("INVALID_PROXY_REPLY")
                            val next = input.read()
                            if (next < 0) throw DiagnosticsFailure("INVALID_PROXY_REPLY")
                            header.append(next.toChar())
                        }
                        if (!header.lineSequence().first().matches(Regex("HTTP/1\\.[01] 200(?: .*)?"))) {
                            throw DiagnosticsFailure("DNS_PROXY_REJECTED")
                        }
                        val id = random.nextInt(65536)
                        val query = DnsWire.query(id)
                        output.writeShort(query.size); output.write(query); output.flush()
                        val size = input.readUnsignedShort()
                        if (size !in 12..DnsWire.MAX_REPLY) throw DiagnosticsFailure("INVALID_DNS_REPLY")
                        val reply = ByteArray(size).also(input::readFully)
                        DnsWire.answers(reply, id).also { requireCurrent() }
                    })
                }
            }
        } finally { sockets -= socket; runCatching { socket.close() } }
    }

    override fun close() {
        closed = true
        calls.forEach(Call::cancel)
        sockets.forEach { runCatching { it.close() } }
    }
}
