package com.example.vpn

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only selection metadata is added. Credentials remain in the existing Keystore-backed stores. */
internal class VpnResumeStore(private val context: Context) {
    companion object { private val storageLock = Any() }
    private val file = EncryptedSubscriptionFile(context, "vpn-resume-v1", "justinvpn.resume", 8192)
    fun save(selection: VpnResumeSelection) = synchronized(storageLock) {
        file.write(selection.encode().toByteArray(Charsets.UTF_8))
    }
    fun load(): VpnResumeSelection? = synchronized(storageLock) {
        file.read()?.let { VpnResumeSelection.decode(it.toString(Charsets.UTF_8)) }
    }
    fun clear() = synchronized(storageLock) { file.delete() }

    /** Re-read current profiles/rules and re-authorize the managed account after process death. */
    suspend fun resolve(): VpnConnectionRequest? {
        val saved = withContext(Dispatchers.IO) { load() } ?: return null
        val target = saved.target
        val managed = target.sourceId == JUSTIN_SOURCE_ID
        var device: String? = null
        val available = if (managed) {
            JustinAccount.start(context.applicationContext)
            if (!JustinAccount.refresh()) return null
            val access = JustinAccount.access.value
            val owner = access.deviceId?.takeIf { access.permits() } ?: return null
            device = owner
            withContext(Dispatchers.IO) { ManagedProfileCache(context).load(owner) }
        } else withContext(Dispatchers.IO) {
            ImportedSubscriptionStore(context).load().firstOrNull { it.id == target.sourceId }?.profiles.orEmpty()
        }
        var profiles = available.filter(VlessProfileValidator::isValid)
        profiles = when {
            saved.guided && target.profileKey == null -> guidedProfiles(profiles,
                when (target.country) { "FI" -> GuidedRoute.FI; "SE" -> GuidedRoute.SE; else -> GuidedRoute.AUTO })
            managed -> profiles.filter(target::matchesManagedProfile)
            else -> profiles
        }
        if (target.profileKey != null) profiles = profiles.filter {
            SubscriptionRefreshPolicy.selectionKey(it) == target.profileKey
        }.take(1)
        if (target.addressCatalog) {
            val base = profiles.singleOrNull() ?: return null
            val owner = device ?: return null
            profiles = withContext(Dispatchers.IO) {
                listOfNotNull(AddressCatalogStore(context, owner, SmartConnectProfileKey.of(base)).read()
                    ?.forProfile(owner, base, System.currentTimeMillis() / 1000))
            }
        } else if (saved.smart) profiles = profiles.filterNot(SmartConnectProfileOrder::isCdnProfile)
        if (profiles.isEmpty()) return null
        val shared = RoutingProfilesSettings.shared(context)
        val rules = if (saved.guided) beginnerRules(shared.directDomains)
            else RoutingProfilesSettings.load(context).resolve(target.sourceId, shared)
        return VpnConnectionRequest(target, null, profiles, saved.smart, rules, managedDevice = device,
            options = VpnRuntimeSettings.load(context).options, guided = saved.guided)
    }
}
