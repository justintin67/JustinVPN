package com.example.vpn

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class ConnectionRoutingRules(
    val smartRu: Boolean = false,
    val directDomains: Set<String> = emptySet(),
    val splitApps: Boolean = false,
    val bypassPackages: Set<String> = emptySet()
)

internal data class RoutingProfile(val id: String, val name: String, val rules: ConnectionRoutingRules)

internal data class RoutingProfiles(
    val separate: Boolean = false,
    val profiles: List<RoutingProfile> = emptyList(),
    val assignments: Map<String, String> = emptyMap()
) {
    fun resolve(sourceId: String, shared: ConnectionRoutingRules): ConnectionRoutingRules {
        val selected = if (separate) profiles.find { it.id == assignments[sourceId] }?.rules ?: shared else shared
        // Global exceptions always apply, including sources with their own profile.
        return selected.copy(directDomains = selected.directDomains + shared.directDomains)
    }

    fun create(name: String, shared: ConnectionRoutingRules): RoutingProfiles {
        val cleanName = SubscriptionDisplayText.sanitize(name, 48)
        if (cleanName.isEmpty() || profiles.size >= 32) return this
        // A newly created bypass profile starts with Smart RU enabled. Copy the
        // remaining shared settings; never rewrite an existing profile's choice.
        return copy(profiles = profiles + RoutingProfile(
            UUID.randomUUID().toString(), cleanName,
            shared.copy(smartRu = true, directDomains = emptySet())
        ))
    }

    fun rename(id: String, name: String): RoutingProfiles {
        val cleanName = SubscriptionDisplayText.sanitize(name, 48).ifEmpty { return this }
        return copy(profiles = profiles.map { if (it.id == id) it.copy(name = cleanName) else it })
    }

    fun updateRules(id: String, change: (ConnectionRoutingRules) -> ConnectionRoutingRules): RoutingProfiles =
        copy(profiles = profiles.map { if (it.id == id) it.copy(rules = change(it.rules)) else it })

    fun remove(id: String): RoutingProfiles =
        copy(profiles = profiles.filterNot { it.id == id }, assignments = assignments.filterValues { it != id })

    fun assign(sourceIds: Set<String>, profileId: String): RoutingProfiles =
        copy(assignments = assignments.filterValues { it != profileId } + sourceIds.associateWith { profileId })
}

internal object RoutingProfilesSettings {
    private const val PREFS = "justinvpn_routing"
    private const val ROUTING_PROFILES = "routing_profiles_v1"

    fun shared(context: Context) = ConnectionRoutingRules(
        smartRu = RuRoutingSettings.isEnabled(context),
        directDomains = CustomDomainRoutingSettings.getDomains(context),
        splitApps = SplitTunnelingSettings.isEnabled(context),
        bypassPackages = SplitTunnelingSettings.getPackages(context)
    )

    fun load(context: Context): RoutingProfiles {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ROUTING_PROFILES, null)
            ?: return RoutingProfiles()
        return runCatching { decode(raw) }.getOrDefault(RoutingProfiles())
    }

    fun save(context: Context, routing: RoutingProfiles) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(ROUTING_PROFILES, encode(routing)).apply()
    }

    fun encode(routing: RoutingProfiles): String {
        val profiles = JSONArray()
        routing.profiles.forEach { profile ->
            profiles.put(JSONObject().apply {
                put("id", profile.id)
                put("name", profile.name)
                put("smartRu", profile.rules.smartRu)
                put("direct", JSONArray(profile.rules.directDomains))
                put("split", profile.rules.splitApps)
                put("packages", JSONArray(profile.rules.bypassPackages))
            })
        }
        return JSONObject().put("separate", routing.separate)
            .put("profiles", profiles).put("assignments", JSONObject(routing.assignments)).toString()
    }

    fun decode(raw: String): RoutingProfiles {
        val data = JSONObject(raw)
        val savedProfiles = data.getJSONArray("profiles")
        val profiles = List(savedProfiles.length()) { index ->
            val saved = savedProfiles.getJSONObject(index)
            RoutingProfile(
                id = saved.getString("id"),
                name = saved.getString("name"),
                rules = ConnectionRoutingRules(
                    smartRu = saved.optBoolean("smartRu"),
                    directDomains = CustomDomainRules.normalizeAll(readStrings(saved.getJSONArray("direct"))),
                    splitApps = saved.optBoolean("split"),
                    bypassPackages = readStrings(saved.getJSONArray("packages"))
                )
            )
        }
        val assignments = data.getJSONObject("assignments")
        val knownIds = profiles.mapTo(mutableSetOf()) { it.id }
        return RoutingProfiles(
            separate = data.optBoolean("separate"),
            profiles = profiles,
            assignments = assignments.keys().asSequence().associateWith(assignments::getString)
                .filterValues(knownIds::contains)
        )
    }

    private fun readStrings(values: JSONArray): Set<String> =
        (0 until values.length()).mapTo(mutableSetOf(), values::getString)
}
