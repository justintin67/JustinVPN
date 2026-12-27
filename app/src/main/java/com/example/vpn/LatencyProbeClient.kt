package com.example.vpn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** One binding per scan. Android reconnects the binding if the isolated process restarts. */
internal class LatencyProbeClient(private val context: Context) : AutoCloseable {
    private val remote = MutableStateFlow<Messenger?>(null)
    private var request: Pair<String, CompletableDeferred<Long>>? = null
    private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
        val completion = request
        if (message.what == LatencyProbeService.RESULT && completion != null &&
            completion.first == message.data.getString(LatencyProbeService.REQUEST_ID)
        ) {
            completion.second.complete(message.data.getLong(LatencyProbeService.LATENCY))
        }
        true
    })
    private val connection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            remote.value = Messenger(binder)
        }

        override fun onServiceDisconnected(name: ComponentName) = disconnected()
        override fun onBindingDied(name: ComponentName) {
            disconnected()
            if (bound) {
                context.unbindService(this)
                bound = bind()
            }
        }
        override fun onNullBinding(name: ComponentName) = disconnected()

        private fun disconnected() {
            remote.value = null
            request?.second?.complete(LatencyProbeService.NO_RESPONSE)
        }
    }
    private var bound: Boolean = bind()

    private fun bind(): Boolean = context.bindService(
        Intent(context, LatencyProbeService::class.java), connection, Context.BIND_AUTO_CREATE
    )

    suspend fun measure(
        profile: VlessRealityProfile,
        timeoutMs: Long,
        scanId: Int,
        index: Int,
        imported: Boolean,
        authorized: () -> Boolean = { true }
    ): Long? {
        if (!bound || !authorized()) return null
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        return withTimeoutOrNull(timeoutMs) {
            var result: Long
            do {
                val service = remote.filterNotNull().first()
                result = send(service, profile, deadline, scanId, index, imported, authorized)
                if (result == LatencyProbeService.BUSY) delay(80)
            } while (result == LatencyProbeService.BUSY)
            result.takeIf { it >= 0 }
        }
    }

    private suspend fun send(
        service: Messenger, profile: VlessRealityProfile, deadline: Long,
        scanId: Int, index: Int, imported: Boolean, authorized: () -> Boolean
    ): Long {
        if (!authorized() || SystemClock.elapsedRealtime() >= deadline) return LatencyProbeService.NO_RESPONSE
        val id = UUID.randomUUID().toString()
        val answer = CompletableDeferred<Long>()
        val data = Bundle().apply {
            putString(LatencyProbeService.REQUEST_ID, id)
            putString(LatencyProbeService.PROFILE, VlessRealityProfileJson.encode(profile))
            putLong(LatencyProbeService.DEADLINE, deadline)
            putInt(LatencyProbeService.SCAN_ID, scanId)
            putInt(LatencyProbeService.INDEX, index)
            putBoolean(LatencyProbeService.IMPORTED, imported)
        }
        if (!authorized()) return LatencyProbeService.NO_RESPONSE
        request = id to answer
        return try {
            service.send(Message.obtain(null, LatencyProbeService.MEASURE).apply {
                this.data = data
                replyTo = replies
            })
            answer.await()
        } catch (_: RemoteException) {
            LatencyProbeService.NO_RESPONSE
        } finally {
            if (!answer.isCompleted) {
                val cancel = Bundle().apply { putString(LatencyProbeService.REQUEST_ID, id) }
                runCatching { service.send(Message.obtain(null, LatencyProbeService.CANCEL).apply { this.data = cancel }) }
            }
            request = null
        }
    }

    override fun close() {
        if (bound) {
            bound = false
            context.unbindService(connection)
        }
    }
}
