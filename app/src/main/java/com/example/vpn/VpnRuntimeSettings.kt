package com.example.vpn

import android.content.Context
import org.json.JSONObject

internal object VpnRuntimeSettings {
    private const val PREFS = "justinvpn_runtime_v1"
    private const val RECORD = "options"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): VpnRuntimePreferences =
        decode(prefs(context).getString(RECORD, null))

    fun save(context: Context, value: VpnRuntimePreferences) =
        prefs(context).edit().putString(RECORD, encode(value)).apply()

    fun resumeRequested(context: Context) = prefs(context).getBoolean("resume_requested", false)
    fun setResumeRequested(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("resume_requested", enabled).apply()
    }
    fun pausedWifi(context: Context): Set<String> =
        prefs(context).getStringSet("paused_wifi", emptySet()).orEmpty().toSet()
    fun setPausedWifi(context: Context, networks: Set<String>) {
        prefs(context).edit().putStringSet("paused_wifi", networks).apply()
    }

    fun encode(value: VpnRuntimePreferences): String = JSONObject()
        .put("autoWifi", value.autoWifi).put("scanOnLaunch", value.scanOnLaunch)
        .put("connectOnLaunch", value.connectOnLaunch).put("reconnect", value.reconnect)
        .put("dns", value.options.dnsServer).put("mtu", value.options.mtu).toString()

    fun decode(raw: String?): VpnRuntimePreferences = runCatching {
        if (raw == null) return VpnRuntimePreferences()
        val data = JSONObject(raw)
        val dns = data.optString("dns", "1.1.1.1").takeIf(VpnRuntimeOptions.DNS_SERVERS::contains) ?: "1.1.1.1"
        val mtu = data.optInt("mtu", 1500).takeIf { it in VpnRuntimeOptions.MTU_RANGE } ?: 1500
        VpnRuntimePreferences(data.optBoolean("autoWifi", false), data.optBoolean("scanOnLaunch", true),
            data.optBoolean("connectOnLaunch", true), data.optBoolean("reconnect", true), VpnRuntimeOptions(dns, mtu))
    }.getOrDefault(VpnRuntimePreferences())
}
