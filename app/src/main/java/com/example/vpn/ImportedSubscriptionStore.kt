package com.example.vpn

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Stores subscription URLs and credentials outside system backup. Call from an IO dispatcher. */
internal class ImportedSubscriptionStore(context: Context) {
    private val file = EncryptedSubscriptionFile(
        context, "third-party-subscriptions-v1", "justinvpn_imported_subscriptions_v1", 12 * 1024 * 1024
    )

    fun load(): List<ImportedSubscription> {
        val bytes = file.read() ?: return emptyList()
        val records = JSONArray(bytes.toString(Charsets.UTF_8))
        return List(records.length()) { index ->
            val record = records.getJSONObject(index)
            val profiles = record.getJSONArray("profiles")
            ImportedSubscription(
                id = record.getString("id"),
                name = record.getString("name"),
                url = if (record.isNull("url")) null else record.getString("url"),
                profiles = List(profiles.length()) { VlessRealityProfileJson.decode(profiles.getString(it)) },
                updatedAt = record.getLong("updatedAt"),
                skipped = record.optInt("skipped"),
                pinned = record.optBoolean("pinned", false)
            )
        }
    }

    fun save(subscriptions: List<ImportedSubscription>) {
        val records = JSONArray()
        subscriptions.forEach { item ->
            val profiles = JSONArray()
            item.profiles.forEach { profiles.put(VlessRealityProfileJson.encode(it)) }
            records.put(JSONObject().apply {
                put("id", item.id)
                put("name", item.name)
                put("url", item.url ?: JSONObject.NULL)
                put("profiles", profiles)
                put("updatedAt", item.updatedAt)
                put("skipped", item.skipped)
                put("pinned", item.pinned)
            })
        }
        file.write(records.toString().toByteArray(Charsets.UTF_8))
    }
}
