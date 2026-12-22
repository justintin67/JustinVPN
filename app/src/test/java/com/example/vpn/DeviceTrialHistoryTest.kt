package com.example.vpn

import org.junit.Assert.*
import org.junit.Test

class DeviceTrialHistoryTest {
    @Test fun serverHistoryHidesOfferAfterSessionIsLost() {
        val recorded = DeviceTrialHistory.rememberUsed(false, AccountStatusDetails(trialUsed = true))
        assertFalse(DeviceTrialHistory.mayOffer(recorded, AccountStatusDetails(), false, false))
    }
    @Test fun anActualTrialIsEvidenceForOlderStatusReplies() {
        assertTrue(DeviceTrialHistory.rememberUsed(false, AccountStatusDetails(planKind = AccountPlanKind.TRIAL)))
    }
    @Test fun switchingToAnotherAccountCannotResetTheDeviceHistory() {
        var used = DeviceTrialHistory.rememberUsed(false, AccountStatusDetails(trialUsed = true))
        used = DeviceTrialHistory.rememberUsed(used, AccountStatusDetails(trialUsed = false, planKind = AccountPlanKind.PAID))
        assertTrue(used)
        assertFalse(DeviceTrialHistory.mayOffer(used, AccountStatusDetails(trialUsed = false), false, false))
    }
    @Test fun failureOrMissingFactsDoNotEraseVerifiedHistory() {
        assertTrue(DeviceTrialHistory.rememberUsed(true, AccountStatusDetails()))
    }
    @Test fun paidAccessDoesNotInventTrialUse() {
        assertFalse(DeviceTrialHistory.rememberUsed(false, AccountStatusDetails(planKind = AccountPlanKind.PAID)))
    }
    @Test fun sessionAndAccessStillSuppressTrialOfferWithoutDeviceEvidence() {
        assertFalse(DeviceTrialHistory.mayOffer(false, AccountStatusDetails(), true, false))
        assertFalse(DeviceTrialHistory.mayOffer(false, AccountStatusDetails(), false, true))
        assertTrue(DeviceTrialHistory.mayOffer(false, AccountStatusDetails(trialUsed = false), false, false))
    }
}
