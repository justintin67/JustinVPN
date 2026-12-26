package com.example.vpn

import org.json.JSONObject

internal data class VpnResumeSelection(val target: ConnectionTarget, val smart: Boolean, val guided: Boolean = false,
    val binding: String? = null, val revision: String = "") {
    fun belongsTo(sourceId: String) = target.sourceId == sourceId

    fun allowsWifi() = !target.addressCatalog && (smart == (target.profileKey == null)) &&
        !(guided && target.profileKey != null)

    fun eligibleProfiles(profiles: List<VlessRealityProfile>, wifi: Boolean): List<VlessRealityProfile> {
        if (wifi && !allowsWifi()) return emptyList()
        val selected = if (target.profileKey == null) profiles else
            listOfNotNull(SubscriptionRefreshPolicy.resolve(profiles, target.profileKey))
        return if (wifi || smart) selected.filterNot(SmartConnectProfileOrder::manualOnly) else selected
    }

    fun encode(): String = JSONObject().put("source", target.sourceId).put("country", target.country)
        .put("key", target.profileKey).put("catalog", target.addressCatalog).put("sourceWide", target.sourceWide)
        .put("smart", smart).put("guided", guided).put("binding", binding).put("revision", revision).toString()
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
            val catalog = data.optBoolean("catalog")
            val wide = data.optBoolean("sourceWide")
            require(!wide || (key == null && country == null && !catalog && data.optBoolean("smart")))
            return VpnResumeSelection(ConnectionTarget(source, country, key, catalog, wide),
                data.optBoolean("smart"), data.optBoolean("guided"), optional("binding"), data.optString("revision", ""))
        }
    }
}
