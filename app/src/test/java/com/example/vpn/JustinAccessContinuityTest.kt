package com.example.vpn

import org.junit.Assert.*
import org.junit.Test

class JustinAccessContinuityTest {
    @Test fun offlineStatusDoesNotGrantTimeOrSurviveAConfirmedRefresh() {
        val lost = confirmed().afterVerificationFailure(offline = true)
        assertTrue(lost.verificationOffline)
        assertTrue(lost.permits(120_000L))
        assertFalse(lost.permits(180_000L))
        assertFalse(lost.afterTimeUpdate(240_000L, false).permits(240_000L))
        assertFalse(lost.afterTimeUpdate(1_000L, true).verificationPending)
        assertFalse(confirmed().verificationOffline)
        assertFalse(JustinAccess().afterVerificationFailure(true).permits(1L))
    }

    private val device = "a".repeat(32)
    private fun confirmed() = JustinAccess(
        deviceId = device, expiry = 1_800_000_000L, plan = "trial",
        active = true, deadline = 180_000L,
        details = AccountStatusDetails(
            daysLeft = 3, devicesRegistered = 1, devicesLimit = 1,
            planKind = AccountPlanKind.TRIAL, durationSeconds = 259_200L,
            includedTrafficBytes = 0, trafficUsedBytes = 1234,
            trafficLimitBytes = 0, trafficUpdatedAt = 1_799_740_800L,
        ),
    )

    @Test fun failed_refresh_keeps_the_existing_lease_and_last_known_facts() {
        val original = confirmed()
        val failed = original.afterVerificationFailure()
        assertTrue(failed.permits(179_999L))
        assertEquals(original.deadline, failed.deadline)
        assertSame(original.details, failed.details)
        assertTrue(failed.verificationPending)
        assertEquals(device, failed.profileOwner(179_999L))
    }

    @Test fun expired_lease_blocks_connection_but_preserves_the_account_and_profile_owner() {
        val original = confirmed()
        val unavailable = original.afterVerificationFailure().afterTimeUpdate(180_000L, false)
        assertFalse(unavailable.permits(180_000L))
        assertFalse(unavailable.active)
        assertFalse(unavailable.expired)
        assertTrue(unavailable.verificationPending)
        assertEquals(device, unavailable.profileOwner(180_000L))
        assertSame(original.details, unavailable.details)
        assertEquals(original.expiry, unavailable.expiry)
    }

    @Test fun deadline_without_a_completed_refresh_is_also_unverified_and_never_renewed() {
        val original = confirmed()
        assertSame(original, original.afterTimeUpdate(179_999L, false))
        val unavailable = original.afterTimeUpdate(180_000L, false)
        assertTrue(unavailable.verificationPending)
        assertEquals(180_000L, unavailable.deadline)
        assertFalse(unavailable.permits(180_001L))
    }

    @Test fun real_subscription_expiry_still_removes_managed_access() {
        val expired = confirmed().afterVerificationFailure().afterTimeUpdate(180_000L, true)
        assertTrue(expired.expired)
        assertFalse(expired.permits(180_000L))
        assertFalse(expired.verificationPending)
        assertNull(expired.profileOwner(180_000L))
    }

    @Test fun server_confirmed_inactive_account_is_not_treated_as_an_outage() {
        val inactive = confirmed().copy(active = false, deadline = 0)
        assertFalse(inactive.verificationPending)
        assertFalse(inactive.permits(1L))
        assertNull(inactive.profileOwner(1L))
    }

    @Test fun cleared_credentials_do_not_keep_an_old_account_visible() {
        val loggedOut = JustinAccess()
        assertFalse(loggedOut.verificationPending)
        assertFalse(loggedOut.permits(1L))
        assertNull(loggedOut.profileOwner(1L))
    }

    @Test fun a_new_successful_confirmation_restores_permission_with_a_new_bounded_lease() {
        val unavailable = confirmed().afterVerificationFailure().afterTimeUpdate(180_000L, false)
        val recovered = unavailable.copy(active = true, deadline = 360_000L, requiresVerification = false)
        assertFalse(recovered.verificationPending)
        assertTrue(recovered.permits(180_001L))
        assertFalse(recovered.permits(360_000L))
        assertEquals(device, recovered.profileOwner(180_001L))
    }
}
