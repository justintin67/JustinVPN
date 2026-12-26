package com.example.vpn

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicLong

class TunnelDiagnosticsTest {
    private val origin = checkNotNull(DiagnosticsOrigin.fromAccountApi("https://fi.example.invalid:8443/"))

    @Test fun noPrivateOrPlaintextDiagnosticOrigin() {
        for (base in listOf("http://fi.example.invalid/", "https://127.0.0.1/", "https://localhost/", "https://u:p@example.com/", "https://example.com/?x=1", "https://example.com/other")) {
            assertNull(base, DiagnosticsOrigin.fromAccountApi(base))
        }
        assertEquals("/justin-diagnostics/v1/", origin.url.encodedPath)
    }

    @Test fun speedUsesActualByteCountsAndWaitsForUploadReceipt() = runBlocking<Unit> {
        val sent = AtomicLong()
        val session = session(client = client(sent = sent))
        val stages = mutableListOf<String>()
        val result = session.speed(stages::add)
        assertEquals(listOf("PING", "DOWNLOAD", "UPLOAD"), stages)
        assertEquals(TunnelDiagnosticsSession.UPLOAD_BYTES.toLong(), sent.get())
        assertEquals(5L * 1024 * 1024, result.bytes)
        assertTrue(result.downloadMbps > 0 && result.uploadMbps > 0)
        assertEquals(8f, TunnelDiagnosticsSession.megabitsPerSecond(1_000_000, 1_000_000_000), 0.001f)
    }

    @Test fun missingOrWrongMeasurementServiceCannotGenerateSpeedResults() {
        for ((status, marker) in listOf(404 to "1", 200 to "wrong", 302 to "1")) {
            val checking = session(client(status = status, marker = marker))
            assertThrows(DiagnosticsFailure::class.java) { runBlocking { checking.speed {} } }
        }
    }

    @Test fun incompleteDownloadAndIncorrectReceiptAreRejected() {
        for (which in listOf("download", "upload")) {
            val checking = session(client(broken = which))
            assertThrows(DiagnosticsFailure::class.java) { runBlocking { checking.speed {} } }
        }
    }

    @Test fun generationChangeAndClosedSessionInvalidateResults() {
        var active = true
        val checking = session(client(), current = { active })
        active = false
        assertThrows(DiagnosticsFailure::class.java) { runBlocking { checking.latency() } }
        active = true
        checking.close()
        assertThrows(DiagnosticsFailure::class.java) { runBlocking { checking.speed {} } }
    }

    @Test fun dnsCodecRejectsForgedIdErrorTruncationAndMalformedMessages() {
        val answer = answer(42)
        assertEquals(listOf("192.0.2.14"), DnsWire.answers(answer, 42))
        assertThrows(IllegalArgumentException::class.java) { DnsWire.answers(answer, 43) }
        for (flags in listOf(0x0100, 0x8183, 0x8380)) {
            val modified = answer.clone()
            modified[2] = (flags shr 8).toByte(); modified[3] = flags.toByte()
            assertThrows(IllegalArgumentException::class.java) { DnsWire.answers(modified, 42) }
        }
        assertThrows(IllegalArgumentException::class.java) { DnsWire.answers(answer.copyOf(25), 42) }
        val forgedQuestion = answer.clone().also { it[13] = 'X'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) { DnsWire.answers(forgedQuestion, 42) }
    }

    @Test(timeout = 10_000) fun dnsTravelsThroughAuthenticatedProxyAndCancellationClosesSocket() = runBlocking<Unit> {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 2_000
            val probe = XrayConnectivityProbe(listener.localPort, "fixture-password")
            val checking = TunnelDiagnosticsSession(probe, VpnRuntimeOptions("9.9.9.9"), origin) { true }
            val result = async { checking.dns() }
            withContext(Dispatchers.IO) { listener.accept() }.use { peer ->
                peer.soTimeout = 2_000
                withContext(Dispatchers.IO) {
                    val input = DataInputStream(peer.getInputStream())
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) header.append(input.readUnsignedByte().toChar())
                    assertTrue(header.startsWith("CONNECT 9.9.9.9:53 HTTP/1.1"))
                    assertTrue(header.contains("Proxy-Authorization: Basic "))
                    val out = DataOutputStream(peer.getOutputStream())
                    out.writeBytes("HTTP/1.1 200 Connection Established\r\n\r\n"); out.flush()
                    val query = ByteArray(input.readUnsignedShort()).also(input::readFully)
                    val id = ((query[0].toInt() and 255) shl 8) or (query[1].toInt() and 255)
                    val reply = answer(id)
                    out.writeShort(reply.size); out.write(reply); out.flush()
                }
                assertEquals(listOf("192.0.2.14"), result.await())
            }
            val stalled = async { checking.dns() }
            withContext(Dispatchers.IO) { listener.accept() }.use { peer ->
                peer.soTimeout = 2_000
                withContext(Dispatchers.IO) {
                    val input = peer.getInputStream()
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) header.append(input.read().toChar())
                }
                withTimeout(1_000) { stalled.cancelAndJoin() }
                assertEquals(-1, withContext(Dispatchers.IO) { peer.getInputStream().read() })
            }
            checking.close()
        }
    }

    private fun answer(id: Int): ByteArray {
        val query = DnsWire.query(id)
        query[2] = 0x81.toByte(); query[3] = 0x80.toByte(); query[7] = 1
        return query + byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 30, 0, 4, 192.toByte(), 0, 2, 14)
    }

    @Test(timeout = 10_000) fun closingSessionCancelsBothPendingHttpsChecks() = runBlocking<Unit> {
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 2_000
            val probe = XrayConnectivityProbe(listener.localPort, "fixture-password")
            val session = TunnelDiagnosticsSession(probe, VpnRuntimeOptions(), origin) { true }
            val checking = async { runCatching { session.latency() } }
            val peers = mutableListOf<java.net.Socket>()
            try {
                repeat(2) {
                    val peer = withContext(Dispatchers.IO) { listener.accept() }
                    peers += peer
                    peer.soTimeout = 2_000
                    withContext(Dispatchers.IO) {
                        val input = peer.getInputStream()
                        val header = StringBuilder()
                        while (!header.endsWith("\r\n\r\n")) header.append(input.read().toChar())
                        peer.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                        assertEquals(0x16, input.read())
                    }
                }
                session.close()
                assertTrue(withTimeout(1_000) { checking.await() }.isFailure)
                peers.forEach { peer -> withContext(Dispatchers.IO) { peer.getInputStream().readBytes() } }
            } finally { peers.forEach { it.close() }; session.close() }
        }
    }

    private fun session(client: OkHttpClient, current: () -> Boolean = { true }) =
        TunnelDiagnosticsSession(XrayConnectivityProbe(18080, "fixture-password", baseClient = client), VpnRuntimeOptions(), origin, current)

    private fun client(status: Int = 200, marker: String = "1", broken: String = "", sent: AtomicLong = AtomicLong()): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            var code = status
            val payload = when (request.url.host) {
                XrayConnectivityProbe.PRIMARY_HOST, XrayConnectivityProbe.FALLBACK_HOST -> { code = 204; byteArrayOf() }
                origin.url.host -> when (request.url.pathSegments.last()) {
                    "download" -> ByteArray(if (broken == "download") 1 else TunnelDiagnosticsSession.DOWNLOAD_BYTES)
                    "upload" -> {
                        val buffer = Buffer()
                        checkNotNull(request.body).writeTo(buffer)
                        sent.set(buffer.size)
                        ("{\"received\":" + if (broken == "upload") "0}" else buffer.size.toString() + "}").toByteArray()
                    }
                    else -> throw AssertionError("Unexpected measurement path")
                }
                else -> throw AssertionError("Unexpected measurement host")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
                .header("X-Justin-Diagnostics", marker).body(payload.toResponseBody()).build()
        }.build()

    private fun endpoints(primary: Int, secondary: Int, current: () -> Boolean = { true }) =
        session(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val status = when (request.url.host) {
                XrayConnectivityProbe.PRIMARY_HOST -> primary
                XrayConnectivityProbe.FALLBACK_HOST -> secondary
                else -> throw AssertionError()
            }
            if (status == 0) throw java.net.SocketTimeoutException()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("test").body(byteArrayOf().toResponseBody()).build()
        }.build(), current)

    @Test fun partialReachabilityPreservesTunnelButNotStrictDiagnosis() = runBlocking<Unit> {
        for (a in listOf(204,503,0)) for (b in listOf(204,503,0)) {
            endpoints(a,b).use { session ->
                val expected = listOf(a,b).count { it == 204 }
                val window = TunnelHealthWindow()
                repeat(10) { index ->
                    val count = session.reachableEndpoints()
                    assertEquals(expected, count)
                    assertEquals(expected == 0 && index % 2 == 1, window.shouldRetry(count, 7L, true, true))
                }
                assertEquals(expected == 2, runCatching { session.latency() }.isSuccess)
            }
        }
    }

    @Test fun staleHealthResultsCannotCountAsOutage() {
        val session = endpoints(503,503) { false }
        assertThrows(DiagnosticsFailure::class.java) { runBlocking { session.reachableEndpoints() } }
        session.close()
    }

    @Test fun healthMissesCannotCrossNetworkChangeOrDisabledRecovery() {
        val w = TunnelHealthWindow()
        assertFalse(w.shouldRetry(0,1,true,true))
        assertFalse(w.shouldRetry(0,2,true,true))
        assertFalse(w.shouldRetry(0,2,false,true))
        assertFalse(w.shouldRetry(0,2,true,true))
        repeat(5) { assertFalse(w.shouldRetry(0,2,true,false)) }
        assertFalse(w.shouldRetry(0,2,true,true))
        assertFalse(w.shouldRetry(1,2,true,true))
        assertFalse(w.shouldRetry(0,2,true,true))
        assertTrue(w.shouldRetry(0,2,true,true))
    }
}
