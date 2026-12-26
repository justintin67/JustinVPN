package com.example.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService

/** Wi-Fi mode uses an observable foreground service; always-on is started by Android itself. */
class VpnBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) VpnRuntimeSettings.setPausedWifi(context, emptySet())
        if (VpnRuntimeSettings.load(context).autoWifi && VpnService.prepare(context) == null) {
            SimpleVpnService.updateAutomation(context)
        }
    }
}
