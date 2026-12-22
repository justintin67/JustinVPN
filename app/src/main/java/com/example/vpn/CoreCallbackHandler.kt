package com.example.vpn

import android.util.Log
import libv2ray.CoreCallbackHandler as LibV2RayCallbackHandler

/**
 * Implementation of libv2ray CoreCallbackHandler.
 * 
 * This handler receives lifecycle callbacks from the Xray core.
 * Do NOT assume that startup() callback indicates a successful VPN connection to a remote server.
 * It only indicates that the core has started and is listening on the TUN interface.
 */
class CoreCallbackHandler(
    private val onStartup: () -> Unit = {},
    private val onShutdown: () -> Unit = {},
    private val onStatusChange: (status: Long) -> Unit = {}
) : LibV2RayCallbackHandler {

    companion object {
        private const val TAG = "CoreCallbackHandler"
    }

    override fun startup(): Long {
        Log.d(TAG, "Xray core startup callback received")
        onStartup()
        return 0
    }

    override fun shutdown(): Long {
        Log.d(TAG, "Xray core shutdown callback received")
        onShutdown()
        return 0
    }

    override fun onEmitStatus(status: Long, message: String?): Long {
        // Native text is untrusted and may include configuration/credentials.
        Log.d(TAG, "Xray status code: $status")
        onStatusChange(status)
        return 0
    }
}
