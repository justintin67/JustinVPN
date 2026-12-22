package com.example.vpn

import android.content.Context
import android.os.SystemClock
import android.util.Log
import go.Seq
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.Libv2ray

internal data class LatencyResult(val profileKey: String, val milliseconds: Long?)

internal data class LatencyScanState(
    val running: Boolean = false,
    val results: Map<String, Long> = emptyMap(),
    val noResponse: Set<String> = emptySet(),
    val total: Int? = null
) {
    val best: Long? get() = results.values.minOrNull()
    val completed: Int get() = results.size + noResponse.size
}

internal object ConnectionLatency {
    const val TAG = "JustinLatency"
    const val COUNTRY_MAX_LATENCY_MS = 500L
    const val IMPORT_MAX_LATENCY_MS = 3_000L
    const val SCAN_BUDGET_MS = 4_000L
    const val SCAN_PROFILE_LIMIT = 8
    const val MANUAL_NODE_TIMEOUT_MS = 6_000L

    private val coreLock = Mutex()

    suspend fun measure(
        context: Context, profile: VlessRealityProfile, maxLatencyMs: Long,
        scanId: Int, index: Int, imported: Boolean
    ): Long? = coreLock.withLock {
        withContext(Dispatchers.IO) {
            val startedAt = SystemClock.elapsedRealtime()
            fun log(phase: String) = Log.i(TAG, "scan=$scanId node=$index phase=$phase elapsedMs=" +
                (SystemClock.elapsedRealtime() - startedAt))
            try {
                log("resolve")
                val endpoint = if (imported) PublicEndpoint.tunnelAddress(profile.address)
                    else profile.address
                Seq.setContext(context.applicationContext)
                Libv2ray.initCoreEnv("", "")
                val probe = XrayConnectivityProbe.create(maxLatencyMs)
                val controller = Libv2ray.newCoreController(CoreCallbackHandler())
                try {
                    log("start")
                    controller.startLoop(XrayConfigBuilder().buildLatencyProbeConfig(profile, probe, endpoint), 0)
                    log("http")
                    val remaining = maxLatencyMs - (SystemClock.elapsedRealtime() - startedAt)
                    if (remaining <= 0) return@withContext null
                    withTimeoutOrNull(remaining) {
                        if (imported) probe.checkBoth() else probe.checkPrimary()
                    }?.takeIf { it in 0..maxLatencyMs }
                } finally {
                    log("stop")
                    controller.stopLoop()
                    log("stopped")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: XrayConnectivityProbe.ProbeFailure) {
                log("failed host=${e.checkHost} reason=${e.reason}")
                null
            } catch (_: Exception) {
                log("failed")
                null
            }
        }
    }

    suspend fun scan(
        profiles: List<VlessRealityProfile>,
        clock: () -> Long,
        measure: suspend (VlessRealityProfile, Long) -> Long?,
        publish: (LatencyResult) -> Unit,
        maxLatencyMs: Long,
        budgetMs: Long = SCAN_BUDGET_MS,
        profileLimit: Int = SCAN_PROFILE_LIMIT,
        reportNoResponse: Boolean = false,
        shouldContinue: () -> Boolean = { true }
    ) {
        val start = clock()
        for (profile in profiles.take(profileLimit)) {
            val remaining = budgetMs - (clock() - start)
            if (remaining <= 0 || !shouldContinue()) break
            val deadline = minOf(remaining, maxLatencyMs)
            val delay = withTimeoutOrNull(deadline) { measure(profile, deadline) }
                ?.takeIf { it in 0..deadline }
            if (delay != null || reportNoResponse) {
                publish(LatencyResult(SmartConnectProfileKey.of(profile), delay))
            }
        }
    }
}
