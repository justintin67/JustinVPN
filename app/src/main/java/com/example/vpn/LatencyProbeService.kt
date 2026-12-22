package com.example.vpn

import android.app.ActivityManager
import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** The manifest places this service in :latency; it never owns the actual VPN interface. */
internal class LatencyProbeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler by lazy { Handler(mainLooper) }
    private var active: Pair<String, Job>? = null
    private val messenger by lazy {
        Messenger(Handler(mainLooper) { message ->
            val id = message.data.getString(REQUEST_ID) ?: return@Handler false
            when (message.what) {
                MEASURE -> measure(id, message)
                CANCEL -> if (active?.first == id) active?.second?.cancel()
                else -> return@Handler false
            }
            true
        })
    }

    private fun measure(id: String, message: Message) {
        val reply = message.replyTo ?: return
        if (active != null) {
            respond(reply, id, BUSY)
            return
        }
        val remaining = (message.data.getLong(DEADLINE) - SystemClock.elapsedRealtime())
            .coerceAtMost(ConnectionLatency.MANUAL_NODE_TIMEOUT_MS)
        val profile = runCatching {
            VlessRealityProfileJson.decode(message.data.getString(PROFILE).orEmpty())
        }.getOrNull()
        if (profile == null || remaining <= 1) {
            respond(reply, id, NO_RESPONSE)
            return
        }
        val scan = message.data.getInt(SCAN_ID)
        val index = message.data.getInt(INDEX)
        val imported = message.data.getBoolean(IMPORTED)
        val watchdogMs = remaining - minOf(200L, remaining / 5)
        val watchdog = Runnable {
            Log.w(ConnectionLatency.TAG, "scan=$scan node=$index phase=worker-deadline")
            active?.second?.cancel()
            // Coroutines cannot interrupt native startLoop/stopLoop. Restart only this worker.
            if (isLatencyProcess()) Process.killProcess(Process.myPid())
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val httpMs = (watchdogMs - minOf(350L, watchdogMs / 4)).coerceAtLeast(1)
                val latency = ConnectionLatency.measure(applicationContext, profile, httpMs, scan, index, imported)
                respond(reply, id, latency ?: NO_RESPONSE)
            } finally {
                handler.removeCallbacks(watchdog)
                active = null
            }
        }
        active = id to job
        handler.postDelayed(watchdog, watchdogMs)
        job.start()
    }

    private fun isLatencyProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName() else
            getSystemService(ActivityManager::class.java)?.runningAppProcesses
                ?.firstOrNull { it.pid == Process.myPid() }?.processName
        return name == "$packageName:latency"
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        scope.cancel()
        // A stuck native call still needs the watchdog after the client unbinds.
        super.onDestroy()
    }

    private fun respond(reply: Messenger, id: String, latency: Long) {
        val data = Bundle().apply {
            putString(REQUEST_ID, id)
            putLong(LATENCY, latency)
        }
        try {
            reply.send(Message.obtain(null, RESULT).apply { this.data = data })
        } catch (_: RemoteException) {
            // The client stopped the scan.
        }
    }

    companion object {
        const val MEASURE = 1
        const val CANCEL = 2
        const val RESULT = 3
        const val NO_RESPONSE = -1L
        const val BUSY = -2L
        const val REQUEST_ID = "request"
        const val PROFILE = "profile"
        const val DEADLINE = "deadline"
        const val LATENCY = "latency"
        const val SCAN_ID = "scan"
        const val INDEX = "index"
        const val IMPORTED = "imported"
    }
}
