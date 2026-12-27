package com.example.vpn

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class GrantRetentionPolicyTest {
    private val a = "a".repeat(32)
    private val b = "b".repeat(32)
    private val node = "c".repeat(64)

    @Test fun onlyRetiredOwnerCatalogFilesAndAtomicSidecarsAreSelected() {
        val owned = "address-catalog-$a-$node.v1"
        val other = "address-catalog-$b-$node.v1"
        val keep = listOf(other, "$other.bak", "address-catalog-recipient.v1",
            "legacy-import", "account-v1", "$owned.invalid", "path/$owned")
        val dir = Files.createTempDirectory("retention-fixture").toFile()
        try {
            val names = listOf(owned, "$owned.bak", "$owned.new")
            (names + keep.filterNot { it.contains('/') }).forEach { dir.resolve(it).writeText("fixture") }
            val records = GrantRetentionPolicy.catalogRecordNames(a, dir.list()!!.asList())
            assertEquals(setOf(owned), records)
            // Model AtomicFile.delete() in the local fixture; no real user data.
            for (record in records) listOf(record, "$record.bak", "$record.new").forEach {
                assertTrue(dir.resolve(it).delete())
            }
            assertEquals(keep.filterNot { it.contains('/') }.toSet(), dir.list()!!.toSet())
            assertTrue(GrantRetentionPolicy.catalogRecordNames(a, listOf("path/$owned")).isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun delayedWriteAfterExplicitDenialCannotResurrectOldProfiles() {
        val current = AtomicBoolean(true)
        val cache = AtomicReference<String?>("old")
        current.set(false)
        GrantRetentionPolicy.serialized { cache.set(null) }
        assertFalse(GrantRetentionPolicy.writeIfCurrent(current::get) { cache.set("stale") })
        assertNull(cache.get())
    }

    @Test fun inFlightWriteCompletesBeforePurgeAndIsRemoved() {
        val current = AtomicBoolean(true)
        val cache = AtomicReference<String?>(null)
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val writer = thread {
            GrantRetentionPolicy.writeIfCurrent(current::get) {
                entered.countDown()
                if (finish.await(3, TimeUnit.SECONDS)) cache.set("old")
            }
        }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            current.set(false)
            val purger = thread { GrantRetentionPolicy.serialized { cache.set(null) } }
            finish.countDown()
            writer.join(3000); purger.join(3000)
            assertFalse(writer.isAlive)
            assertFalse(purger.isAlive)
            assertNull(cache.get())
        } finally { finish.countDown(); writer.join(3000) }
    }

    @Test fun cacheProofAndAccountEpochBothMatchAndLegacyMigrationIsBounded() {
        val policy = GrantRetentionPolicy
        assertTrue(policy.cachedGrantMatches(null, "v1", "first", "v1", true))
        assertFalse(policy.cachedGrantMatches(null, "v1", "second", "v1", false))
        assertFalse(policy.cachedGrantMatches("first", "v1", "second", "v1", true))
        assertFalse(policy.cachedGrantMatches("first", "v1", "first", "v2", true))
        assertTrue(policy.cachedGrantMatches("second", "v2", "second", "v2", false))
        assertFalse(policy.cachedGrantMatches(null, "v1", null, "v1", true))
    }

    @Test fun onlyExplicitSuspensionContractPreservesEnrollmentOnDenial() {
        assertTrue(GrantRetentionPolicy.isSuspended(403, "suspended"))
        assertTrue(GrantRetentionPolicy.isSuspended(403, "SUSPENDED"))
        assertFalse(GrantRetentionPolicy.isSuspended(403, null))
        assertFalse(GrantRetentionPolicy.isSuspended(401, "suspended"))
        assertFalse(GrantRetentionPolicy.isSuspended(503, "suspended"))
        assertFalse(GrantRetentionPolicy.isSuspended(403, "other"))
    }
}
