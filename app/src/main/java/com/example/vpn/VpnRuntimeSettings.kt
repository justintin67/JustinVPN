package com.example.vpn

import android.content.Context
import org.json.JSONObject

internal object VpnRuntimeSettings {
    private const val PREFS = "justinvpn_runtime_v1"
    private const val RECORD = "options"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun guided(context: Context) =
        context.getSharedPreferences("justinvpn_settings", Context.MODE_PRIVATE)
            .getString("phone_mode", null) == "BEGINNER"

    fun revision(context: Context) = prefs(context).getString("mode_revision", "").orEmpty()

    fun current(context: Context, selection: VpnResumeSelection) =
        ConnectionPolicy.current(selection.guided, guided(context), selection.revision, revision(context))

    fun changeMode(context: Context, beginner: Boolean) {
        if (guided(context) != beginner) {
            // Different semantics for null country and per-app routing. Require explicit re-arming.
            prefs(context).edit().putString("mode_revision", java.util.UUID.randomUUID().toString())
                .putBoolean("resume_verified_v2", false).putBoolean("wifi_target_v2", false).apply()
        }
        context.getSharedPreferences("justinvpn_settings", Context.MODE_PRIVATE).edit()
            .putString("phone_mode", if (beginner) "BEGINNER" else "PRO").apply()
    }

    fun rules(context: Context, source: String, beginner: Boolean) =
        ConnectionPolicy.rules(beginner, source, RoutingProfilesSettings.shared(context), RoutingProfilesSettings.load(context))

    fun disableWifi(context: Context) {
        prefs(context).edit().putBoolean("wifi_target_v2", false).apply()
    }

    fun load(context: Context): VpnRuntimePreferences =
        decode(prefs(context).getString(RECORD, null)).let { saved ->
            // The original shared slot might contain an unrelated manual profile.
            if (saved.autoWifi && !prefs(context).getBoolean("wifi_target_v2", false))
                saved.copy(autoWifi = false) else saved
        }

    fun needsWifiSelection(context: Context): Boolean =
        !prefs(context).getBoolean("wifi_target_v2", false) &&
            decode(prefs(context).getString(RECORD, null)).autoWifi

    fun markWifiSelected(context: Context) {
        check(prefs(context).edit().putBoolean("wifi_target_v2", true).commit())
    }

    fun save(context: Context, value: VpnRuntimePreferences) =
        prefs(context).edit().putString(RECORD, encode(value)).apply()

    // 1.0.11 stored intent before proof; never treat that legacy bit as a verified tunnel.
    fun resumeRequested(context: Context) = prefs(context).getBoolean("resume_verified_v2", false)
    fun setResumeRequested(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("resume_requested", false).putBoolean("resume_verified_v2", enabled).apply()
    }
    /** Native state is unknown: persist disarmed intent before any process recovery. */
    fun persistNativeDisarm(context: Context, networks: Set<String>): Boolean =
        prefs(context).edit().putBoolean("resume_requested", false).putBoolean("resume_verified_v2", false)
            .putStringSet("paused_wifi", networks).commit()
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
        VpnRuntimePreferences(data.optBoolean("autoWifi", false), data.optBoolean("scanOnLaunch", false),
            data.optBoolean("connectOnLaunch", false), data.optBoolean("reconnect", false), VpnRuntimeOptions(dns, mtu))
    }.getOrDefault(VpnRuntimePreferences())
}
