package com.example.vpn

import org.json.JSONObject

internal data class VpnResumeSelection(val target: ConnectionTarget, val smart: Boolean, val guided: Boolean = false) {
    fun encode(): String = JSONObject().put("source", target.sourceId).put("country", target.country)
        .put("key", target.profileKey).put("catalog", target.addressCatalog)
        .put("smart", smart).put("guided", guided).toString()
    companion object {
        fun decode(raw: String): VpnResumeSelection {
            val data = JSONObject(raw)
            fun optional(key: String) = if (data.isNull(key)) null else data.getString(key)
            val source = data.getString("source")
            require(source == JUSTIN_SOURCE_ID || source.matches(Regex("[0-9a-fA-F-]{36}")))
            val country = optional("country")
            require(country == null || country.matches(Regex("[A-Z]{2}")))
            val key = optional("key")
            require(key == null || key.length in 1..512)
            return VpnResumeSelection(ConnectionTarget(source, country, key, data.optBoolean("catalog")),
                data.optBoolean("smart"), data.optBoolean("guided"))
        }
    }
}
