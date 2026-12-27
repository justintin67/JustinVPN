package com.example.vpn

/** Shared lock for old-account file erasure and delayed writes. Never logs filenames or identifiers. */
internal object GrantRetentionPolicy {
    private val lock = Any()

    fun <T> serialized(action: () -> T): T = synchronized(lock, action)

    fun writeIfCurrent(allowed: () -> Boolean, write: () -> Unit): Boolean = serialized {
        if (!allowed()) false else { write(); true }
    }

    /** Only this owner's account-scoped catalog records, including AtomicFile sidecars. */
    fun catalogRecordNames(owner: String, names: Collection<String>): Set<String> {
        require(owner.matches(Regex("[0-9a-f]{32}")))
        val pattern = Regex("address-catalog-" + owner + "-[0-9a-f]{64}\\.v1(?:\\.(?:new|bak))?")
        return names.filter { pattern.matches(it) }.map { it.removeSuffix(".new").removeSuffix(".bak") }.toSet()
    }

    /** Legacy records are accepted only before this install has retired its first managed grant. */
    fun cachedGrantMatches(storedBinding: String?, storedProof: String, currentBinding: String?, currentProof: String,
                           allowLegacy: Boolean) = currentBinding != null && storedProof == currentProof &&
        (storedBinding == currentBinding || storedBinding == null && allowLegacy)

    /** Only an authenticated request carrying the explicit suspension response contract. */
    fun isSuspended(status: Int, header: String?) = status == 403 && header.equals("suspended", true)
}
