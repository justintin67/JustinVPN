package com.example.vpn

import com.example.data.model.ConnectionStatus
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class Candidate1014Test {
    @Test fun startupFinishesBeforeStopAndDescriptorIsLast() = runBlocking {
        val startup = CompletableDeferred<Unit>()
        val probe = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val worker = async(start = CoroutineStart.UNDISPATCHED) {
            OrderedTunnelShutdown.release(startup, probe,
                { events += "read"; "stop" !in events }, { events += "stop" }, { events += "close" })
        }
        assertTrue(probe.isCancelled)
        assertTrue(events.isEmpty())
        startup.complete(Unit)
        assertTrue(worker.await())
        assertEquals(listOf("read", "stop", "read", "close"), events)
    }

    @Test fun blockingStopDoesNotCloseTunOrAllowSecondStartEvenOnLateReturn() = runBlocking {
        val gate = NativeLifecycleGate()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val closed = AtomicBoolean()
        val running = AtomicBoolean(true)
        val worker = async(Dispatchers.IO) {
            OrderedTunnelShutdown.release(null, null, running::get,
                { entered.countDown(); check(unblock.await(5, TimeUnit.SECONDS)); running.set(false) },
                { closed.set(true) })
        }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertFalse(gate.observeCleanup(worker, 40))
            assertFalse(worker.isCancelled)
            assertFalse(closed.get())
            gate.quarantine()
            assertFalse(gate.canStartController())
        } finally { unblock.countDown() }
        assertTrue(worker.await())
        assertTrue(closed.get())
        assertEquals(ConnectionStatus.NATIVE_FAILED, gate.settledStatus(false))
        assertFalse(gate.canStartController())
    }

    @Test fun stillRunningOrNativeErrorNeverClosesDescriptor() = runBlocking {
        var closed = false
        assertFalse(OrderedTunnelShutdown.release(null, null, { true }, {}, { closed = true }))
        assertTrue(runCatching {
            OrderedTunnelShutdown.release(null, null, { true }, { error("stop") }, { closed = true })
        }.isFailure)
        assertTrue(runCatching {
            OrderedTunnelShutdown.release(null, null, { throw UnsatisfiedLinkError() }, {}, { closed = true })
        }.isFailure)
        assertFalse(closed)
    }

    @Test fun closeFailureDoesNotReturnSuccess() = runBlocking {
        val failure = runCatching { OrderedTunnelShutdown.release(null,null,null, { fail() }, { error("close") }) }
        assertTrue(failure.isFailure)
    }

    @Test fun cancelledCleanupIsNotAConfirmationOfShutdown() {
        val gate = NativeLifecycleGate()
        val ticket = checkNotNull(gate.beginDestroy())
        val cancelled = CompletableDeferred<Unit>().apply { cancel() }
        assertEquals(ConnectionStatus.DISCONNECTING, gate.settledStatus(false))
        assertEquals(ConnectionStatus.NATIVE_FAILED, gate.finishDestroy(ticket, cancelled))
        assertFalse(gate.canStartController())
    }

    @Test fun duplicateAndReorderedCallbacksDoNotReviveTheTunnel() {
        val first = CoreSignals()
        assertFalse(first.canPublish())
        assertTrue(first.claimStartup())
        assertTrue(first.canPublish())
        assertFalse(first.claimStartup())
        first.shutdown()
        assertFalse(first.canPublish())
        val late = CoreSignals()
        late.shutdown()
        assertFalse(late.claimStartup())
        assertFalse(late.canPublish())
    }

    @Test fun cleanupAndQuarantineOverrideDisconnectWhileWaiting() {
        val gate = NativeLifecycleGate()
        assertEquals(ConnectionStatus.DISCONNECTING, gate.settledStatus(true))
        assertEquals(HomeAction.NONE, homeAction(gate.settledStatus(true), true, false))
        assertEquals(HomeAction.STOP, homeAction(gate.settledStatus(false), true, false))
        gate.quarantine()
        assertEquals(HomeAction.NONE, homeAction(gate.settledStatus(false), true, false))
    }

    @Test fun idleAndNetworkLossAvoidUnnecessaryHealthRequests() {
        assertFalse(MonitorPolicy.checkHealth(false, false, true))
        assertFalse(MonitorPolicy.checkHealth(true, true, false))
        assertTrue(MonitorPolicy.checkHealth(true, false, true))
        assertTrue(MonitorPolicy.checkHealth(false, true, true))
        assertEquals(10_000L, MonitorPolicy.interval(ConnectionStatus.DISCONNECTED, false))
        assertEquals(1_000L, MonitorPolicy.interval(ConnectionStatus.DISCONNECTED, true))
        assertEquals(800L, MonitorPolicy.interval(ConnectionStatus.DISCONNECTED, false, 800L))
    }

    @Test fun consentIsTiedToFeedGenerationAndModeOnPhoneAndTv() {
        for (wifi in listOf(false, true)) for (guided in listOf(false, true)) {
            val request = PendingConsent(ConnectionTarget(country = "ES"), wifi, guided, true, "r", "acct", "old")
            val restored = checkNotNull(PendingConsent.decode(request.encode()))
            assertTrue(restored.accepts(true, guided, "r"))
            assertFalse(restored.accepts(true, !guided, "r"))
            assertTrue(restored.sameGrant("acct", "old"))
            assertFalse(restored.sameGrant("acct", "new"))
            assertFalse(restored.sameGrant("acct", null))
            assertFalse(restored.sameGrant("other", "old"))
            assertFalse(restored.copy(proof=null).sameGrant("acct",null))
            assertTrue(restored.copy(target=ConnectionTarget("imported")).sameGrant(null,null))
        }
    }

    private fun status() = JSONObject().put("deviceId", "a".repeat(32))
        .put("serverTime", 10000).put("expireDateTimestamp", 10100).put("isActive", true)
        .put("devicesActive", 99)

    @Test fun fullUnknownPartialAndUnlimitedSlotsDoNotAlterLease() {
        val expected = VerifiedStatus.parse(status())
        assertTrue(expected.active)
        assertEquals(100000L, expected.remainingMs)
        for ((used, limit) in listOf(null to null, 3 to 3, 1 to null, null to 2, 8 to 0)) {
            val data = status().put("devicesRegistered", used ?: JSONObject.NULL)
                .put("devicesLimit", limit ?: JSONObject.NULL)
            val facts = AccountStatusDetails.fromJson(data)
            assertEquals(used, facts.devicesRegistered)
            assertEquals(limit, facts.devicesLimit)
            assertEquals(expected, VerifiedStatus.parse(data))
        }
    }

    @Test fun corruptedDisplayValuesCannotBecomeZeroOrInventSlots() {
        for (value in listOf(-1, false, "0", 3.5, 4294967296L, JSONObject.NULL)) {
            val data = status().put("devicesRegistered", value).put("devicesLimit", value)
            val details = AccountStatusDetails.fromJson(data)
            assertNull(details.devicesRegistered)
            assertNull(details.devicesLimit)
            assertTrue(VerifiedStatus.parse(data).active)
        }
    }

    @Test fun malformedStatusDoesNotAuthorizeOrErasePriorFacts() {
        val last = JustinAccess(deviceId = "a".repeat(32), expiry = 10100, active = true,
            deadline = 80000, subscriptionDeadline = 90000)
        for ((key, value) in listOf("deviceId" to "wrong", "serverTime" to -1,
            "serverTime" to 0, "isActive" to "false", "expireDateTimestamp" to 0.1,
            "expireDateTimestamp" to JSONObject.NULL)) {
            val bad = status().put(key, value)
            assertThrows(IllegalArgumentException::class.java) { VerifiedStatus.parse(bad) }
            val kept = last.afterVerificationFailure()
            assertTrue(kept.permits(79999))
            assertFalse(kept.permits(80000))
            assertEquals(last.expiry, kept.expiry)
        }
        assertFalse(VerifiedStatus.parse(status().put("isActive", false)).active)
        assertFalse(VerifiedStatus.parse(status().put("expireDateTimestamp", 10000)).active)
    }

    @Test fun repeatedTransientStatusFailuresNeverExtendLeaseOrForgetOwner() {
        var last = JustinAccess(deviceId = "a".repeat(32), active = true, deadline = 100, subscriptionDeadline = 200)
        for (status in listOf(408, 429, 500, 502, 503, 504, null)) {
            assertFalse(ConnectionPolicy.failure(status))
            last = last.afterVerificationFailure(status == null)
            assertTrue(last.permits(99))
            assertFalse(last.permits(100))
            assertEquals(100L, last.deadline)
            assertEquals("a".repeat(32),last.afterTimeUpdate(100,false).profileOwner(100))
        }
    }

    @Test fun staleDownloadCannotUndoNewerSuspension() = runBlocking {
        val disk = mutableMapOf<String,String>()
        val gate = ManagedFeedGate(disk::get, { k,v -> disk[k] = v; true }, { "reissued" })
        val body = "vless://00000000-0000-4000-8000-000000000001@se.example.invalid:46673" +
            "?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=example.invalid#Sweden"
        val feed = SubscriptionParser.parseAccount(body, "https://fi.example.invalid:2096/synthetic")
        val response = runCatching {
            gate.refresh("session", { true }, { fail() }) {
                assertTrue(gate.requireFresh("session"))
                feed
            }
        }
        assertTrue(response.isFailure)
        assertNull(gate.proof("session"))
        val restarted = ManagedFeedGate(disk::get, { k,v -> disk[k] = v; true }, { "reissued" })
        assertNull(restarted.proof("session"))
        assertNull(restarted.refresh("session", { true }, { fail() }) { SubscriptionParseResult(emptyList()) }.second)
        val one = feed.profiles.single()
        val conflict = SubscriptionParseResult(listOf(one.copy(managedRegion = "ES"),
            one.copy(managedRegion = "SE")), confirmedOrigin = true)
        assertNull(restarted.refresh("session", { true }, { fail() }) { conflict }.second)
        assertEquals("reissued", restarted.refresh("session", { true }, { fail() }) { feed }.second)
    }
}
