package com.example.vpn

/** Shared decisions for UI requests, consent results and foreground service restarts. */
internal enum class HomeAction { START_SMART, STOP, NONE }

internal fun homeAction(status: com.example.data.model.ConnectionStatus, waiting: Boolean, consentPending: Boolean): HomeAction {
    return when {
        status == com.example.data.model.ConnectionStatus.DISCONNECTING ||
            status == com.example.data.model.ConnectionStatus.NATIVE_FAILED -> HomeAction.NONE
        waiting || status == com.example.data.model.ConnectionStatus.CONNECTING ||
            status == com.example.data.model.ConnectionStatus.CONNECTED -> HomeAction.STOP
        consentPending -> HomeAction.NONE
        else -> HomeAction.START_SMART
    }
}

internal enum class RecoveryDecision { CONTINUE, WAIT, RESTORE, CANCEL }

internal object ConnectionPolicy {
    fun restoreAfterRestart(systemAlwaysOn: Boolean, reconnect: Boolean, savedIntent: Boolean) =
        systemAlwaysOn || (reconnect && savedIntent)

    fun rules(guided: Boolean, source: String, shared: ConnectionRoutingRules, profiles: RoutingProfiles) =
        if (guided) beginnerRules(shared.directDomains) else profiles.resolve(source, shared)

    fun changedAccount(expected: String?, received: String) = expected != null && received != expected

    fun failure(status: Int?) = when (status) {
        401, 403 -> true
        else -> false
    }

    fun missingTarget(complete: Boolean, managed: Boolean) = !managed || complete

    fun ready(target: ConnectionTarget, importsReady: Boolean) =
        target.sourceId == JUSTIN_SOURCE_ID || importsReady

    fun current(guided: Boolean, mode: Boolean, revision: String, latest: String) =
        guided == mode && revision == latest

    fun recovery(access: JustinAccess, now: Long, sameOwner: Boolean, requested: Boolean,
                 recover: Boolean, fresh: Boolean, targetValid: Boolean): RecoveryDecision {
        if (!sameOwner || !requested || !targetValid || access.denied || access.expired ||
            access.deviceId == null || now >= access.subscriptionDeadline) return RecoveryDecision.CANCEL
        if (access.permits(now)) {
            return if (fresh && !access.requiresVerification) RecoveryDecision.RESTORE else RecoveryDecision.CONTINUE
        }
        return if (recover && (access.verificationPending || (access.active && now >= access.deadline))) RecoveryDecision.WAIT else RecoveryDecision.CANCEL
    }

    fun savedCandidates(selection: VpnResumeSelection, profiles: List<VlessRealityProfile>,
                        wifi: Boolean): List<VlessRealityProfile> {
        val target = selection.target
        val group = when {
            selection.guided && target.profileKey == null -> {
                val route = guidedCountry(target.country) ?: return emptyList()
                guidedProfiles(profiles, route)
            }
            target.sourceId == JUSTIN_SOURCE_ID -> profiles.filter(target::matchesCandidate)
            else -> profiles.filter { target.country == null || target.profileKey != null || it.shownCountry() == target.country }
        }
        return selection.eligibleProfiles(group, wifi)
    }
}

internal fun guidedCountry(code: String?): GuidedRoute? = when (code) {
    null -> GuidedRoute.AUTO
    "ES" -> GuidedRoute.ES
    "FI" -> GuidedRoute.FI
    "SE" -> GuidedRoute.SE
    else -> null
}

/** Android saved state holds only selection identifiers, never subscription URLs or credentials. */
internal data class PendingConsent(val target: ConnectionTarget, val wifi: Boolean, val guided: Boolean,
                                  val smart: Boolean, val revision: String, val binding: String? = null,
                                  val proof: String? = null) {
    fun encode(): String = org.json.JSONObject()
        .put("request", VpnResumeSelection(target, smart, guided, binding, revision).encode())
        .put("wifi", wifi).put("proof", proof).toString()
    fun sameGrant(current: String?, currentProof: String?) =
        target.sourceId != JUSTIN_SOURCE_ID || (sameSession(current) && proof != null && proof == currentProof)
    fun sameSession(current: String?) =
        target.sourceId != JUSTIN_SOURCE_ID || (binding != null && binding == current)
    fun accepts(granted: Boolean, currentMode: Boolean, latest: String) =
        granted && ConnectionPolicy.current(guided, currentMode, revision, latest)
    companion object {
        fun decode(raw: String?): PendingConsent? = runCatching {
            val obj = org.json.JSONObject(raw ?: return null)
            val state = VpnResumeSelection.decode(obj.getString("request"))
            PendingConsent(state.target, obj.getBoolean("wifi"), state.guided, state.smart, state.revision, state.binding,
                if (obj.isNull("proof")) null else obj.getString("proof"))
        }.getOrNull()
    }
}

internal class StartupTicket {
    private var generation = 0L
    fun issue() = ++generation
    fun cancel() { ++generation }
    fun accepts(ticket: Long, sameNetwork: Boolean, disconnected: Boolean) =
        ticket == generation && sameNetwork && disconnected
}
internal data class StartFailure(val target: ConnectionTarget, val smart: Boolean, val guided: Boolean,
    val reason: String = "START", val retryable: Boolean = true) {
    fun canRetry(busy: Boolean, beginner: Boolean) = retryable && !busy && beginner == guided
}
