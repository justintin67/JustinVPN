package com.example.vpn

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountStatusDetailsTest {
    private fun status(seconds: Long) = JSONObject()
        .put("serverTime", 100000L).put("expireDateTimestamp", 100000L + seconds)

    @Test fun daysUseServerClockAndRoundPartialDaysUp() {
        assertEquals(2, AccountStatusDetails.fromJson(status(2 * 86400L)).daysLeft)
        assertEquals(3, AccountStatusDetails.fromJson(status(2 * 86400L + 1)).daysLeft)
        assertEquals(1, AccountStatusDetails.fromJson(status(1)).daysLeft)
    }

    @Test fun expiryHasZeroDays() {
        assertEquals(0, AccountStatusDetails.fromJson(status(0)).daysLeft)
        assertEquals(0, AccountStatusDetails.fromJson(status(-5)).daysLeft)
    }

    @Test fun oldDevicesActiveFieldDoesNotInventRegisteredDeviceCount() {
        val details = AccountStatusDetails.fromJson(status(100).put("devicesActive", 1))
        assertNull(details.devicesRegistered)
        assertNull(details.devicesLimit)
    }

    @Test fun newApiProvidesActualRegisteredCountAndUnlimitedLimit() {
        val details = AccountStatusDetails.fromJson(status(100)
            .put("devicesRegistered", 2).put("devicesLimit", 0))
        assertEquals(2, details.devicesRegistered)
        assertEquals(0, details.devicesLimit)
    }

    @Test fun invalidCountsRemainUnknown() {
        val details = AccountStatusDetails.fromJson(status(100)
            .put("devicesRegistered", -1).put("devicesLimit", JSONObject.NULL))
        assertNull(details.devicesRegistered)
        assertNull(details.devicesLimit)
    }

    @Test fun trialOfferIsHiddenForAuthenticatedActiveExpiredAndOfflineAccounts() {
        val details = AccountStatusDetails()
        assertFalse(details.mayOfferTrial(hasSession = true, hasActiveAccess = true))
        assertFalse(details.mayOfferTrial(hasSession = true, hasActiveAccess = false))
        assertFalse(details.mayOfferTrial(hasSession = false, hasActiveAccess = true))
        assertTrue(details.mayOfferTrial(hasSession = false, hasActiveAccess = false))
        assertFalse(details.copy(trialUsed = true).mayOfferTrial(false, false))
    }

    @Test fun metadataDistinguishesARealFreeTrialFromAPaidTestPlan() {
        fun facts(kind: String, bytes: Long) = status(100)
            .put("planKind", kind).put("planDurationSeconds", 259200L)
            .put("includedTrafficBytes", bytes)
        val trial = AccountStatusDetails.fromJson(facts("trial", 0))
        val test = AccountStatusDetails.fromJson(facts("test", 19_000_000_000L))
        assertEquals(AccountPlanKind.TRIAL, trial.planKind)
        assertEquals(0L, trial.includedTrafficBytes)
        assertEquals(AccountPlanKind.TEST, test.planKind)
        assertEquals(19_000_000_000L, test.includedTrafficBytes)
    }

    @Test fun incompletePlanFactsDoNotInventATrialFromExpiry() {
        assertNull(AccountStatusDetails.fromJson(status(259200).put("planKind", "trial")).planKind)
    }

    @Test fun trafficRequiresACompleteVerifiedSnapshotAndTracksItsAge() {
        val source = status(100).put("trafficUsedBytes", 1024L).put("trafficLimitBytes", 0L)
        assertNull(AccountStatusDetails.fromJson(source).trafficUsedBytes)
        source.put("trafficUpdatedAt", 99999L)
        assertEquals(1024L, AccountStatusDetails.fromJson(source).trafficUsedBytes)
        assertEquals(0L, AccountStatusDetails.fromJson(source).trafficLimitBytes)
        assertFalse(AccountStatusDetails.fromJson(source).trafficStale)
        source.put("trafficUpdatedAt", 99000L)
        assertTrue(AccountStatusDetails.fromJson(source).trafficStale)
    }
}

