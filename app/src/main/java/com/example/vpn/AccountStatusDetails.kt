package com.example.vpn

import org.json.JSONObject

/** Server-reported account facts; registered devices are not online VPN sessions. */
internal data class AccountStatusDetails(
    val daysLeft: Int? = null,
    val devicesRegistered: Int? = null,
    val devicesLimit: Int? = null,
    val planKind: AccountPlanKind? = null,
    val durationSeconds: Long? = null,
    val includedTrafficBytes: Long? = null,
    val trialUsed: Boolean? = null,
    val trafficUsedBytes: Long? = null,
    val trafficLimitBytes: Long? = null,
    val trafficUpdatedAt: Long? = null,
    val trafficStale: Boolean = false,
) {
    fun mayOfferTrial(hasSession: Boolean, hasActiveAccess: Boolean) =
        !hasSession && !hasActiveAccess && trialUsed != true

    companion object {
        fun fromJson(data: JSONObject): AccountStatusDetails {
            val seconds = (data.getLong("expireDateTimestamp") - data.getLong("serverTime"))
                .coerceIn(0L, 10L * 365 * 86400)
            // Display-only counts. Never coerce null, a decimal, or a numeric string to a slot.
            fun count(name: String): Int? = when (val value = data.opt(name)) {
                is Int -> value.takeIf { it >= 0 }
                is Long -> value.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
                else -> null
            }
            fun number(name: String): Long? = if (data.has(name) && !data.isNull(name))
                data.optLong(name, -1).takeIf { it >= 0 } else null
            val duration = number("planDurationSeconds")?.takeIf { it > 0 }
            val included = number("includedTrafficBytes")
            val kind = if (duration != null && included != null) when (data.optString("planKind")) {
                "trial" -> AccountPlanKind.TRIAL
                "paid" -> AccountPlanKind.PAID
                "test" -> AccountPlanKind.TEST
                else -> null
            } else null
            val used = number("trafficUsedBytes")
            val limit = number("trafficLimitBytes")
            val updated = number("trafficUpdatedAt")?.takeIf { it > 0 }
            val hasTraffic = used != null && limit != null && updated != null
            return AccountStatusDetails(
                daysLeft = ((seconds + 86399) / 86400).toInt(),
                devicesRegistered = count("devicesRegistered"),
                devicesLimit = count("devicesLimit"),
                planKind = kind,
                durationSeconds = duration.takeIf { kind != null },
                includedTrafficBytes = included.takeIf { kind != null },
                trialUsed = if (data.has("trialUsed") && !data.isNull("trialUsed"))
                    data.optBoolean("trialUsed") else null,
                trafficUsedBytes = used.takeIf { hasTraffic },
                trafficLimitBytes = limit.takeIf { hasTraffic },
                trafficUpdatedAt = updated.takeIf { hasTraffic },
                trafficStale = hasTraffic && data.getLong("serverTime") - updated!! > 180,
            )
        }
    }
}

internal enum class AccountPlanKind { TRIAL, PAID, TEST }


/** Validate the authorization facts as one unit. Optional display facts cannot grant or revoke access. */
internal data class VerifiedStatus(val device: String, val expiry: Long, val remainingMs: Long, val active: Boolean) {
    companion object {
        fun parse(data: JSONObject): VerifiedStatus {
            fun seconds(key: String): Long = when (val value = data.opt(key)) {
                is Long -> value
                is Int -> value.toLong()
                else -> throw IllegalArgumentException("Invalid status time")
            }.also { require(it >= 0L) }
            val device = data.opt("deviceId")
            require(device is String && device.matches(Regex("[0-9a-f]{32}")))
            val active = data.opt("isActive")
            require(active is Boolean)
            val expiry = seconds("expireDateTimestamp")
            val serverTime = seconds("serverTime")
            require(serverTime > 0L)
            val remaining = (expiry - serverTime).coerceIn(0, 10L * 365 * 86400) * 1000
            return VerifiedStatus(device, expiry, remaining, active && remaining > 0L)
        }
    }
}
