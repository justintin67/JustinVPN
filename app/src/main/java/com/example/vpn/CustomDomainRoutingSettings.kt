package com.example.vpn

import android.content.Context

object CustomDomainRoutingSettings {
    private const val PREFS = "justinvpn_routing"
    private const val KEY = "custom_direct_domains"

    fun getDomains(context: Context): Set<String> = CustomDomainRules.normalizeAll(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY, emptySet()).orEmpty()
    )

    fun setDomains(context: Context, domains: Collection<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY, CustomDomainRules.normalizeAll(domains)).apply()
    }
}