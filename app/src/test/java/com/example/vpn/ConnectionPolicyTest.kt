package com.example.vpn

import org.junit.Assert.*
import org.junit.Test

class ConnectionPolicyTest {
    private val regular = VlessUriParser.parse("vless://00000000-0000-4000-8000-000000000001@example.invalid:443" +
        "?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=example.invalid#cc%3DSE%7CStockholm")
    private val cdn = regular.copy(label = "cc=SE|JustinVPN CDN")
    private val other = "00000000-0000-4000-8000-000000000003"
    private val permit = JustinAccess(deviceId = "owner", active = true, deadline = 180000, expiry = 500)
    private fun decision(access: JustinAccess, now: Long, owner: Boolean = true, requested: Boolean = true,
                         fresh: Boolean = false, valid: Boolean = true, recover: Boolean = true) =
        ConnectionPolicy.recovery(access, now, owner, requested, recover, fresh, valid)

    @Test fun outage120And240AndReturn() {
        val stale = permit.afterVerificationFailure(offline = true)
        assertEquals(RecoveryDecision.CONTINUE, decision(stale, 120000))
        assertTrue(stale.permits(179999))
        assertFalse(stale.permits(180000))
        val waiting = stale.afterTimeUpdate(240000, false)
        assertEquals(RecoveryDecision.WAIT, decision(waiting, 240000))
        assertEquals(RecoveryDecision.WAIT, decision(waiting, 240000, fresh = true))
        val confirmed = permit.copy(deadline = 420000)
        assertEquals(RecoveryDecision.CONTINUE, decision(confirmed, 240000))
        assertEquals(RecoveryDecision.RESTORE, decision(confirmed, 240000, fresh = true))
    }

    @Test fun manualStopNewOwnerRemovedTargetAndReconnectOff() {
        val stale = permit.afterVerificationFailure().afterTimeUpdate(240000, false)
        assertEquals(RecoveryDecision.CANCEL, decision(stale, 240000, recover = false))
        val ok = permit.copy(deadline = 420000)
        assertEquals(RecoveryDecision.CANCEL, decision(ok, 240000, fresh = true, requested = false))
        assertEquals(RecoveryDecision.CANCEL, decision(ok, 240000, fresh = true, owner = false))
        assertEquals(RecoveryDecision.CANCEL, decision(ok, 240000, fresh = true, valid = false))
    }

    @Test fun explicitRefusalIsNotTransient() {
        assertTrue(ConnectionPolicy.failure(401))
        assertTrue(ConnectionPolicy.failure(403))
        assertFalse(ConnectionPolicy.failure(503))
        assertFalse(ConnectionPolicy.failure(null))
        val loggedOut = JustinAccess()
        assertEquals(RecoveryDecision.CANCEL, decision(loggedOut, 100000))
        val no = permit.copy(active = false, deadline = 0, denied = true)
        val later = no.afterVerificationFailure(true)
        assertFalse(later.verificationPending)
        assertNull(later.profileOwner(2000))
        assertEquals(RecoveryDecision.CANCEL, decision(later, 2000, fresh = true))
    }

    @Test fun earlierExpiryAndLateCallback() {
        val short = permit.copy(deadline = 80000).afterVerificationFailure()
        val expired = short.afterTimeUpdate(81000, true)
        assertFalse(expired.permits(81000))
        assertEquals(RecoveryDecision.CANCEL, decision(expired, 81000))
        assertEquals(RecoveryDecision.CANCEL, decision(expired.afterVerificationFailure(), 240000))
    }

    @Test fun restoredSelectionBoundToModeAndSession() {
        val old = VpnResumeSelection(ConnectionTarget(country = "SE"), true, true, "tag", "old")
        val restored = VpnResumeSelection.decode(old.encode())
        assertEquals(old, restored)
        assertFalse(ConnectionPolicy.current(restored.guided, false, "old", "new"))
        assertFalse(ConnectionPolicy.current(true, true, "old", "new"))
        assertTrue(ConnectionPolicy.current(true, true, "new", "new"))
    }

    @Test fun manualStartupAndResumeUseSameRules() {
        val shared = ConnectionRoutingRules(false, setOf("test.example"), true, setOf("app.one"))
        val scoped = ConnectionRoutingRules(false, setOf("local.example"), true, setOf("app.two"))
        val profiles = RoutingProfiles(true, listOf(RoutingProfile("p","P",scoped)), mapOf(other to "p"))
        assertEquals(beginnerRules(shared.directDomains), ConnectionPolicy.rules(true,other,shared,profiles))
        assertEquals(scoped.copy(directDomains = scoped.directDomains + shared.directDomains),
            ConnectionPolicy.rules(false,other,shared,profiles))
        assertEquals(shared, ConnectionPolicy.rules(false,JUSTIN_SOURCE_ID,shared,profiles))
    }

    @Test fun countryAndCdnConflictsAreOrderIndependentAndPersisted() {
        for (different in listOf(cdn, regular.copy(label = "cc=FI|Helsinki"))) {
            val outputs = listOf(listOf(regular,different),listOf(different,regular)).map {
                SubscriptionRefreshPolicy.reconcile(emptyList(),SubscriptionParseResult(it)).single()
            }
            assertEquals(outputs.first(), outputs.last())
            val stored = VlessRealityProfileJson.decode(VlessRealityProfileJson.encode(outputs.first()))
            assertTrue(stored.policyConflict)
            assertEquals(SmartConnectProfileKey.of(regular), SmartConnectProfileKey.of(stored))
            assertTrue(SmartConnectProfileOrder.order(listOf(stored)).isEmpty())
            assertTrue(guidedProfiles(listOf(stored), GuidedRoute.AUTO).isEmpty())
            assertTrue(VpnResumeSelection(ConnectionTarget(), true).eligibleProfiles(listOf(stored),true).isEmpty())
        }
    }

    @Test fun partialCannotResetConflictAndFullCan() {
        val bad = SubscriptionIssue(2, SubscriptionIssue.Reason.INVALID_LINE)
        val conflict = SubscriptionRefreshPolicy.reconcile(listOf(regular), SubscriptionParseResult(listOf(cdn),listOf(bad)))
        assertTrue(conflict.single().policyConflict)
        val partial = SubscriptionRefreshPolicy.reconcile(conflict,SubscriptionParseResult(listOf(regular),listOf(bad)))
        assertTrue(partial.single().policyConflict)
        assertEquals(listOf(regular),SubscriptionRefreshPolicy.reconcile(partial,SubscriptionParseResult(listOf(regular))))
    }

    @Test fun wifiPauseSurvivesUpdateAndLteCallbacks() {
        val wifi = setOf("w")
        val first = WifiAutoConnectGate()
        first.pause(wifi)
        val restarted = WifiAutoConnectGate(first.snapshot())
        assertFalse(restarted.update(emptySet()))
        assertFalse(restarted.update(wifi))
        restarted.lost("lte")
        assertFalse(restarted.update(wifi))
        restarted.lost("w")
        assertFalse(restarted.update(emptySet()))
        assertTrue(restarted.update(wifi))
    }

    @Test fun importedFailureDoesNotBlockManaged() {
        assertTrue(ConnectionPolicy.ready(ConnectionTarget(),false))
        assertFalse(ConnectionPolicy.ready(ConnectionTarget(other),false))
        assertTrue(ConnectionPolicy.ready(ConnectionTarget(other),true))
    }

    @Test fun deletedSourceAndMissingCompleteOrPartial() {
        val selection = VpnResumeSelection(ConnectionTarget(other), true)
        assertTrue(selection.belongsTo(other))
        assertFalse(selection.belongsTo(JUSTIN_SOURCE_ID))
        assertTrue(ConnectionPolicy.savedCandidates(selection, emptyList(), true).isEmpty())
        assertTrue(ConnectionPolicy.missingTarget(false, false))
        assertFalse(ConnectionPolicy.missingTarget(false, true))
        assertTrue(ConnectionPolicy.missingTarget(true, true))
    }

    @Test fun recreatedTvActionCannotSwitchSourceOrRequestType() {
        for (wifi in listOf(false,true)) {
            val before = PendingConsent(ConnectionTarget(other, profileKey = "opaque"),wifi,false,false,"v1")
            val restored = requireNotNull(PendingConsent.decode(before.encode()))
            assertEquals(before,restored)
            assertTrue(restored.accepts(true,false,"v1"))
            assertFalse(restored.accepts(false,false,"v1"))
            assertFalse(restored.accepts(true,false,"v2"))
        }
        assertNull(PendingConsent.decode("bad"))
    }

    @Test fun startupCannotPublishAfterModeChange() {
        val scan = StartupTicket()
        val id = scan.issue()
        assertTrue(scan.accepts(id,true,true))
        scan.cancel()
        assertFalse(scan.accepts(id,true,true))
        val current = scan.issue()
        assertFalse(scan.accepts(current,false,true))
        assertFalse(scan.accepts(current,true,false))
    }

    @Test fun automatedFailureDoesNotRetryDefaultTarget() {
        val denied = StartFailure(ConnectionTarget(),false,false,"VPN_PERMISSION",false)
        assertFalse(denied.canRetry(false,false))
        val manual = StartFailure(ConnectionTarget(other),true,false)
        assertFalse(manual.canRetry(false,true))
        assertFalse(manual.canRetry(true,false))
        assertTrue(manual.canRetry(false,false))
    }

    @Test fun delayedExpiryCallbackDoesNotGrantExtraTimeOrDiscardIntent() {
        val valid = permit.copy(subscriptionDeadline = 300000)
        assertFalse(valid.permits(180000))
        assertEquals(RecoveryDecision.WAIT,decision(valid,180000))
        assertEquals(RecoveryDecision.WAIT,decision(valid,240000))
        assertEquals(RecoveryDecision.CANCEL,decision(valid,300000))
        assertEquals(RecoveryDecision.CANCEL,decision(valid.copy(subscriptionDeadline = 5000),5001))
    }

    @Test fun consentCannotTransferToAnotherSession() {
        val consent = PendingConsent(ConnectionTarget(country = "ES"),false,false,true,"revision","session")
        val copy = requireNotNull(PendingConsent.decode(consent.encode()))
        assertTrue(copy.sameSession("session"))
        assertFalse(copy.sameSession(null))
        assertFalse(copy.sameSession("other"))
        assertFalse(copy.copy(binding = null).sameSession(null))
        assertTrue(copy.copy(target = ConnectionTarget(other)).sameSession(null))
    }

    @Test fun partialRotationKeepsNewTransportButDoesNotEraseConflict() {
        val old = regular.copy(policyConflict = true)
        val rotated = regular.copy(publicKey = "rotated")
        val update = SubscriptionParseResult(listOf(rotated),listOf(SubscriptionIssue(2,SubscriptionIssue.Reason.INVALID_LINE)))
        val result = SubscriptionRefreshPolicy.reconcile(listOf(old),update).single()
        assertTrue(result.policyConflict)
        assertEquals("rotated", result.publicKey)
        assertTrue(SmartConnectProfileOrder.order(listOf(result)).isEmpty())
    }

    @Test fun initialOwnerAndDifferentAccountResponse() {
        assertFalse(ConnectionPolicy.changedAccount(null,"a"))
        assertFalse(ConnectionPolicy.changedAccount("a","a"))
        assertTrue(ConnectionPolicy.changedAccount("a","b"))
    }

    @Test fun ambiguousPartialIsNotDeletion() {
        val siblings = listOf(regular, regular.copy(publicKey = "second"))
        val latest = regular.copy(publicKey = "third")
        val partial = SubscriptionParseResult(listOf(latest),listOf(SubscriptionIssue(2,SubscriptionIssue.Reason.INVALID_LINE)))
        val retained = SubscriptionRefreshPolicy.reconcile(siblings,partial)
        assertEquals(3,retained.size)
        assertEquals(listOf(latest),SubscriptionRefreshPolicy.reconcile(retained,SubscriptionParseResult(listOf(latest))))
    }
}
