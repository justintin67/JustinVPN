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
) {
    fun permits(now: Long = SystemClock.elapsedRealtime()) = active && deviceId != null && now < deadline

    val verificationPending: Boolean get() = requiresVerification && deviceId != null && !expired

    fun profileOwner(now: Long = SystemClock.elapsedRealtime()): String? =
        deviceId.takeIf { permits(now) || verificationPending }

    fun afterVerificationFailure(): JustinAccess = copy(requiresVerification = true)

    fun afterTimeUpdate(now: Long, subscriptionExpired: Boolean): JustinAccess =
        if (subscriptionExpired || active && now >= deadline)
            copy(active = false, expired = subscriptionExpired,
                requiresVerification = requiresVerification || !subscriptionExpired)
        else this
}
