package com.example.vpn

import android.content.Context

object RuRoutingSettings {
    private const val PREFERENCES_NAME = "justinvpn_settings"
    private const val KEY_ENABLED = "ru_routing_enabled"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(
            PREFERENCES_NAME,
            Context.MODE_PRIVATE
        ).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(
            PREFERENCES_NAME,
            Context.MODE_PRIVATE
        ).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}