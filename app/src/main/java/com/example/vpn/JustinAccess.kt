package com.example.vpn

import android.os.SystemClock

/** Last verified facts are separate from the short-lived permission to connect. */
internal data class JustinAccess(
    val deviceId: String? = null,
    val expiry: Long = 0,
    val plan: String = "",
    val active: Boolean = false,
    val deadline: Long = 0,
    val expired: Boolean = false,
    val details: AccountStatusDetails = AccountStatusDetails(),
    val requiresVerification: Boolean = false,
    val denied: Boolean = false,
    val verificationOffline: Boolean = false,
    val subscriptionDeadline: Long = Long.MAX_VALUE,
) {
    fun permits(now: Long = SystemClock.elapsedRealtime()) = active && !expired && !denied && deviceId != null && now < deadline && now < subscriptionDeadline

    val verificationPending: Boolean get() = requiresVerification && deviceId != null && !expired && !denied

    fun profileOwner(now: Long = SystemClock.elapsedRealtime()): String? =
        deviceId.takeIf { permits(now) || verificationPending }

    fun afterVerificationFailure(offline: Boolean = false): JustinAccess =
        if (expired || denied || (deviceId != null && !active && !requiresVerification)) this
        else copy(requiresVerification = true, verificationOffline = offline)

    fun afterTimeUpdate(now: Long, subscriptionExpired: Boolean): JustinAccess =
        if (subscriptionExpired || active && now >= deadline)
            copy(active = false, expired = subscriptionExpired,
                requiresVerification = requiresVerification || !subscriptionExpired)
        else this
}
