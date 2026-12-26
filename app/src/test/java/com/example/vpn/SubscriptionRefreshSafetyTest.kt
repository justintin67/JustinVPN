package com.example.vpn

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRefreshSafetyTest {
    private val valid = "vless://00000000-0000-4000-8000-000000000001@example.invalid:443" +
        "?security=reality&type=tcp&pbk=test-key&sid=abcd&sni=example.invalid"
    private val broken = valid + "&path=%ZZ"
    private fun parse(content: String) = SubscriptionParser.parseResult(content)
    private fun profile(port: Int) = VlessUriParser.parse(valid).copy(port = port)

    @Test fun malformedLineDoesNotDiscardValidProfileInEitherEncoding() {
        val plain = "$valid\n$broken"
        for (content in listOf(plain, Base64.getEncoder().encodeToString(plain.toByteArray()))) {
            val result = parse(content)
            assertEquals(1, result.profiles.size)
            assertFalse(result.isComplete)
            assertEquals(listOf(SubscriptionIssue(2, SubscriptionIssue.Reason.INVALID_VLESS)), result.issues)
        }
    }

    @Test fun missingRequiredFieldIsRejectedIndividually() {
        val result = parse("${valid.replace("&pbk=test-key", "")}\n$valid")
        assertEquals(1, result.profiles.size)
        assertEquals(1, result.issues.single().lineNumber)
    }

    @Test fun controlCharactersInSettingsAreRejectedBeforeReachingCore() {
        val result = parse("$valid&path=%0Acredential-marker\n$valid")
        assertEquals(1, result.profiles.size)
        assertFalse(result.isComplete)
    }

    @Test fun partialDocumentRetainsMissingAndUpdatesExistingProfiles() {
        val old = profile(443)
        val absent = profile(8443)
        val updated = old.copy(publicKey = "new-test-key", xhttpPath = "/new")
        val update = SubscriptionParseResult(listOf(updated), listOf(SubscriptionIssue(2, SubscriptionIssue.Reason.INVALID_VLESS)))
        assertEquals(listOf(updated, absent), SubscriptionRefreshPolicy.reconcile(listOf(old, absent), update))
    }

    @Test fun completeDocumentAfterPartialRemovesMissingProfiles() {
        val old = listOf(profile(443), profile(8443))
        val partial = SubscriptionRefreshPolicy.reconcile(old, parse("$valid\n$broken"))
        assertEquals(2, partial.size)
        assertEquals(listOf(profile(443)), SubscriptionRefreshPolicy.reconcile(partial, parse(valid)))
    }

    @Test fun firstLoadUsesGoodEntriesFromPartialDocument() {
        assertEquals(listOf(profile(443)), SubscriptionRefreshPolicy.reconcile(emptyList(), parse("$broken\n$valid")))
    }

    @Test fun AllInvalidDocumentKeepsPreviousList() {
        val old = listOf(profile(8443))
        assertEquals(old, SubscriptionRefreshPolicy.reconcile(old, parse(broken)))
    }

    @Test fun unsupportedOnlyDoesNotConfirmRevocation() {
        val old = listOf(profile(8443))
        val result = parse(valid.replace("type=tcp", "type=ws"))
        assertTrue(result.isComplete)
        assertEquals(1, result.unsupportedCount)
        assertEquals(old, SubscriptionRefreshPolicy.reconcile(old, result))
    }

    @Test fun encodedSecurityAndTransportUseSameDecodingAsUriParser() {
        for (uri in listOf(valid.replace("security=reality", "security=%72eality"),
            valid.replace("type=tcp", "type=%74cp"))) {
            assertEquals(listOf(VlessUriParser.parse(uri)), parse(uri).profiles)
            assertTrue(parse(uri).isComplete)
        }
    }

    @Test fun unknownContentBesideValidProfileCannotConfirmDeletion() {
        for (line in listOf("garbage", "<html>error</html>", "vless:/broken")) {
            assertFalse(parse("$valid\n$line").isComplete)
        }
    }

    @Test fun commentsBlanksAndKnownOtherProtocolsDoNotCreateFalseErrors() {
        val result = parse("\n# comment\n\n$valid\nss://example\n")
        assertTrue(result.isComplete)
        assertEquals(1, result.unsupportedCount)
        assertEquals(listOf(profile(443)), result.profiles)
    }

    @Test fun diagnosticLineNumbersReferToOriginalDecodedDocument() {
        val result = parse("\n# comment\n$valid\n\n$broken")
        assertEquals(5, result.issues.single().lineNumber)
    }

    @Test fun resultDiagnosticsContainNoCredentialsOrUri() {
        val result = parse("$valid\n$broken")
        val diagnostic = "$result ${result.issues}"
        for (secret in listOf("vless://", "00000000-0000-4000-8000-000000000001", "test-key")) {
            assertFalse(diagnostic.contains(secret))
        }
    }

    @Test fun parserExceptionDoesNotCarryRejectedUriInMessageOrCause() {
        val error = assertThrows(IllegalArgumentException::class.java) { VlessUriParser.parse(broken) }
        assertNull(error.cause)
        assertFalse(error.stackTraceToString().contains("test-key"))
        assertFalse(error.stackTraceToString().contains("00000000-0000-4000-8000-000000000001"))
    }

    @Test fun changedAddressRemainsAlongsideOldOnlyUntilFullUpdate() {
        val old = listOf(profile(443))
        val new = old.single().copy(address = "new.example.invalid")
        val update = SubscriptionParseResult(listOf(new), listOf(SubscriptionIssue(2, SubscriptionIssue.Reason.INVALID_VLESS)))
        val partial = SubscriptionRefreshPolicy.reconcile(old, update)
        assertEquals(listOf(new) + old, partial)
        assertEquals(listOf(new), SubscriptionRefreshPolicy.reconcile(partial, SubscriptionParseResult(listOf(new))))
    }

    @Test fun mutableSettingsDoNotChangeSelectionIdentity() {
        val old = profile(443)
        assertTrue(SubscriptionRefreshPolicy.sameIdentity(old, old.copy(publicKey = "changed", transport = "TCP")))
        assertFalse(SubscriptionRefreshPolicy.sameIdentity(old, old.copy(port = 8443)))
    }

    @Test fun duplicateEntriesDoNotMultiplyProfiles() {
        assertEquals(listOf(profile(443)), SubscriptionRefreshPolicy.reconcile(emptyList(), parse("$valid\n$valid")))
    }

    @Test fun missingSecurityCannotTurnBrokenEntryIntoConfirmedRemoval() {
        assertFalse(parse("$valid\n${valid.replace("security=reality&", "")}").isComplete)
    }

    @Test fun grpcAndXhttpSiblingsRemainSelectableAfterReordering() {
        val g = profile(443).copy(transport = "grpc", grpcServiceName = "one")
        val x = profile(443).copy(transport = "xhttp", xhttpPath = "/one")
        val variants = listOf(g, g.copy(grpcServiceName = "two"), g.copy(grpcAuthority = "alt.invalid"),
            g.copy(grpcMultiMode = true), x, x.copy(xhttpPath = "/two"), x.copy(xhttpHost = "alt.invalid"),
            x.copy(xhttpMode = "stream-up"), x.copy(serverName = "other.invalid"))
        val policy = SubscriptionRefreshPolicy
        val out = policy.reconcile(emptyList(), SubscriptionParseResult(variants + g + x.copy(label = "renamed")))
        assertEquals(variants, out)
        assertEquals(variants.size, variants.map(policy::selectionKey).distinct().size)
        for (p in variants) assertEquals(p, policy.resolve(out.reversed(), policy.choiceKey(p)))
    }

    @Test fun legacySelectionRequiresExactlyOneMatch() {
        val a = profile(443).copy(transport = "grpc", grpcServiceName = "a")
        val b = a.copy(grpcServiceName = "b")
        val old = SmartConnectProfileKey.hashFields(listOf(a.uuid, a.address, "443", "grpc"))
        assertEquals(a, SubscriptionRefreshPolicy.resolve(listOf(a), old))
        assertNull(SubscriptionRefreshPolicy.resolve(listOf(b, a), old))
        assertNull(SubscriptionRefreshPolicy.resolve(listOf(b), SubscriptionRefreshPolicy.choiceKey(a)))
    }

    @Test fun rotationAndPartialDocumentsKeepUnrelatedRoutes() {
        val a = profile(443).copy(transport = "xhttp", xhttpPath = "/a")
        val b = a.copy(xhttpPath = "/b")
        val changed = a.copy(publicKey = "rotated", shortId = "abcd12", label = "renamed")
        val policy = SubscriptionRefreshPolicy
        val issues = listOf(SubscriptionIssue(2, SubscriptionIssue.Reason.INVALID_LINE))
        val partial = policy.reconcile(listOf(a,b), SubscriptionParseResult(listOf(changed), issues))
        assertEquals(listOf(changed,b), partial)
        assertEquals(changed, policy.resolve(partial, policy.choiceKey(a)))
        assertEquals(listOf(changed), policy.reconcile(partial, SubscriptionParseResult(listOf(changed))))
        val siblings = policy.reconcile(emptyList(), SubscriptionParseResult(listOf(a,changed)))
        assertEquals(2, siblings.size)
        assertEquals(a, policy.resolve(siblings, policy.choiceKey(a)))
        assertNull(policy.resolve(siblings, policy.choiceKey(a.copy(publicKey = "obsolete"))))
        assertEquals(siblings, policy.reconcile(siblings, SubscriptionParseResult(listOf(a), issues)))
    }

    @Test fun wifiDoesNotRecoverManualOnlyTargets() {
        val a = profile(443)
        val cdn = a.copy(label = "JustinVPN CDN")
        val pick = VpnResumeSelection(ConnectionTarget(profileKey = SubscriptionRefreshPolicy.choiceKey(a)), false)
        val restored = VpnResumeSelection.decode(pick.encode())
        assertEquals(listOf(a), restored.eligibleProfiles(listOf(profile(9443), a), true))
        assertTrue(restored.eligibleProfiles(listOf(profile(9443)), true).isEmpty())
        assertTrue(restored.eligibleProfiles(listOf(cdn), true).isEmpty())
        assertEquals(listOf(cdn), restored.eligibleProfiles(listOf(cdn), false))
        assertFalse(pick.copy(target = pick.target.copy(addressCatalog = true)).allowsWifi())
        val auto = VpnResumeSelection(ConnectionTarget(), true)
        assertEquals(listOf(a), auto.eligibleProfiles(listOf(cdn,a), true))
    }

    @Test fun measuredStartupBeatsHistoryButNotCooldown() {
        val a = profile(443)
        val b = profile(8443)
        val ka = SmartConnectProfileKey.of(a)
        val kb = SmartConnectProfileKey.of(b)
        fun first(start: Boolean, cooling: Set<String> = emptySet()) =
            SmartConnectAttemptQueue(listOf(a,b), reliabilityScores = mapOf(ka to 10),
                measuredDelays = mapOf(ka to 400L, kb to 45L), preferLowestDelay = start,
                coolingDownKeys = cooling).nextCandidate()
        assertEquals(b, first(true))
        assertEquals(a, first(true, setOf(kb)))
        assertEquals(a, first(false))
    }
}
