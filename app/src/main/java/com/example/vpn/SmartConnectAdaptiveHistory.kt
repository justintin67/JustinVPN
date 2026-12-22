package com.example.vpn

/**
 * Bounded, credential-free Smart Connect reputation, persisted between service/process starts.
 *
 * A failed candidate is only demoted, never removed. We do NOT shorten/cancel the native
 * CoreController.measureDelay() call: the AndroidLibXrayLite implementation owns its timeout.
 *
 * All stored keys are SHA-256 identifiers produced by SmartConnectProfileKey.
 */
internal class SmartConnectAdaptiveHistory(
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private data class Record(
        val successes: Int,
        val failures: Int,
        val streak: Int,
        val updatedAt: Long,
        val retryAfter: Long
    )

    private val records = mutableMapOf<String, Record>()

    companion object {
        private const val MAX_RECORDS = 128
        private const val MAX_ENCODED_LENGTH = 32_768
        private const val HISTORY_TTL_MS = 14L * 24L * 60L * 60L * 1000L
        private const val MAX_BACKOFF_MS = 30L * 60L * 1000L
        private val VALID_KEY = Regex("[0-9a-f]{64}")

        /** Backoff grows for repeat failures, never exceeding 30 minutes. */
        fun backoffMillis(consecutiveFailures: Int): Long = when {
            consecutiveFailures <= 1 -> 120_000L
            consecutiveFailures == 2 -> 600_000L
            else -> MAX_BACKOFF_MS
        }
    }

    @Synchronized
    fun restore(encoded: String?) {
        records.clear()
        val now = nowMillis()
        if (encoded.isNullOrBlank() || encoded.length > MAX_ENCODED_LENGTH) return
        for (line in encoded.lineSequence().take(MAX_RECORDS)) {
            val parts = line.split('|')
            if (parts.size != 6 || !VALID_KEY.matches(parts[0])) continue
            val success = parts[1].toIntOrNull() ?: continue
            val failure = parts[2].toIntOrNull() ?: continue
            val streak = parts[3].toIntOrNull() ?: continue
            val updatedAt = parts[4].toLongOrNull() ?: continue
            val retryAfter = parts[5].toLongOrNull() ?: continue
            if (success !in 0..20 || failure !in 0..20 || streak !in 0..20) continue
            if (updatedAt < 0L || updatedAt > now || now - updatedAt > HISTORY_TTL_MS) continue
            if (retryAfter < 0L || retryAfter > updatedAt + MAX_BACKOFF_MS) continue
            records[parts[0]] = Record(success, failure, streak, updatedAt, retryAfter)
        }
    }

    @Synchronized
    fun serialize(): String {
        prune()
        return records.entries
            .sortedByDescending { it.value.updatedAt }
            .take(MAX_RECORDS)
            .joinToString("\n") { (key, r) ->
                "$key|${r.successes}|${r.failures}|${r.streak}|${r.updatedAt}|${r.retryAfter}"
            }
    }

    @Synchronized
    fun markFailed(profile: VlessRealityProfile) {
        val now = nowMillis()
        prune()
        val key = SmartConnectProfileKey.of(profile)
        val previous = records[key]
        val streak = ((previous?.streak ?: 0) + 1).coerceAtMost(20)
        records[key] = Record(
            successes = previous?.successes ?: 0,
            failures = ((previous?.failures ?: 0) + 1).coerceAtMost(20),
            streak = streak,
            updatedAt = now,
            retryAfter = now + backoffMillis(streak)
        )
        enforceLimit()
    }

    @Synchronized
    fun markSucceeded(profile: VlessRealityProfile) {
        val now = nowMillis()
        prune()
        val key = SmartConnectProfileKey.of(profile)
        val previous = records[key]
        records[key] = Record(
            successes = ((previous?.successes ?: 0) + 1).coerceAtMost(20),
            failures = previous?.failures ?: 0,
            streak = 0,
            updatedAt = now,
            retryAfter = 0L
        )
        enforceLimit()
    }

    @Synchronized
    fun coolingDownKeys(): Set<String> {
        prune()
        val now = nowMillis()
        return records.filterValues { it.retryAfter > now }.keys.toSet()
    }

    /** Higher is better. Unknown candidates have neutral score 0. */
    @Synchronized
    fun reliabilityScores(): Map<String, Int> {
        prune()
        return records.mapValues { (_, r) -> 2 * r.successes - 5 * r.failures }
    }

    private fun prune() {
        val now = nowMillis()
        records.entries.removeAll { (_, r) ->
            r.updatedAt > now || now - r.updatedAt > HISTORY_TTL_MS
        }
    }

    private fun enforceLimit() {
        if (records.size <= MAX_RECORDS) return
        val oldest = records.entries.minByOrNull { it.value.updatedAt } ?: return
        records.remove(oldest.key)
    }
}
