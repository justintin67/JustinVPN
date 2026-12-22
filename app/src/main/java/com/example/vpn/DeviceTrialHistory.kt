package com.example.vpn

/** Sticky UI evidence for this installation. The server still authorizes every trial. */
internal object DeviceTrialHistory {
    const val PREFERENCES = "justinvpn_device_trial_v1"
    const val USED = "trial_used"
    fun rememberUsed(previous: Boolean, facts: AccountStatusDetails): Boolean =
        previous || facts.trialUsed == true || facts.planKind == AccountPlanKind.TRIAL
    fun mayOffer(usedOnDevice: Boolean, facts: AccountStatusDetails, hasSession: Boolean, active: Boolean): Boolean =
        !usedOnDevice && facts.mayOfferTrial(hasSession, active)
}
