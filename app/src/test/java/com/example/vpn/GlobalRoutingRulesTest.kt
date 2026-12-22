package com.example.vpn

import org.junit.Assert.*
import org.junit.Test

class GlobalRoutingRulesTest {
    @Test fun globalDomainsApplyEvenToAnAssignedProfileWithSmartRuOff() {
        val global = ConnectionRoutingRules(smartRu = true, directDomains = setOf("global.example"))
        val custom = ConnectionRoutingRules(smartRu = false, directDomains = setOf("local.example"))
        val routing = RoutingProfiles(separate = true,
            profiles = listOf(RoutingProfile("p", "Profile", custom)), assignments = mapOf("subscription" to "p"))
        val actual = routing.resolve("subscription", global)
        assertEquals(setOf("global.example", "local.example"), actual.directDomains)
        assertFalse(actual.smartRu)
        assertEquals(setOf("global.example"), routing.resolve("unassigned", global).directDomains)
    }

    @Test fun savingOrRemovingGlobalDomainDoesNotRequireRecreatingProfiles() {
        val profile = RoutingProfile("p", "Profile", ConnectionRoutingRules(directDomains = setOf("profile.example")))
        val routing = RoutingProfiles(separate = true, profiles = listOf(profile), assignments = mapOf("a" to "p", "b" to "p"))
        for (source in listOf("a", "b")) {
            assertEquals(setOf("profile.example", "global.example"), routing.resolve(source,
                ConnectionRoutingRules(directDomains = setOf("global.example"))).directDomains)
            assertEquals(setOf("profile.example"), routing.resolve(source, ConnectionRoutingRules()).directDomains)
        }
    }

    @Test fun newProfilesDoNotCaptureCopiesOfGlobalDomains() {
        val shared = ConnectionRoutingRules(directDomains = setOf("global.example"))
        val routing = RoutingProfiles(separate = true).create("New", shared)
        val profile = routing.profiles.single()
        assertTrue(profile.rules.smartRu)
        assertTrue(profile.rules.directDomains.isEmpty())
        val assigned = routing.assign(setOf("subscription"), profile.id)
        assertEquals(shared.directDomains, assigned.resolve("subscription", shared).directDomains)
        assertTrue(assigned.resolve("subscription", shared.copy(directDomains = emptySet())).directDomains.isEmpty())
    }

    @Test fun profileAdditionsSurviveSerializationAndDoNotReplaceGlobalDomains() {
        val original = RoutingProfiles(separate = true).create("New", ConnectionRoutingRules())
        val id = original.profiles.single().id
        val saved = original.updateRules(id) { it.copy(directDomains = setOf("one.example")) }
            .updateRules(id) { it.copy(directDomains = it.directDomains + "two.example") }
            .assign(setOf("a"), id)
        val restored = RoutingProfilesSettings.decode(RoutingProfilesSettings.encode(saved))
        assertEquals(setOf("one.example", "two.example", "global.example"),
            restored.resolve("a", ConnectionRoutingRules(directDomains = setOf("global.example"))).directDomains)
    }
}
