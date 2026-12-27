package com.example.vpn

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class InvalidResume(val reason: String) : Exception()

/** Only selection metadata is added. Credentials remain in the existing Keystore-backed stores. */
internal class VpnResumeStore(private val context: Context, private val wifi: Boolean = false) {
    companion object { private val storageLock = Any() }
    private val file = if (wifi) EncryptedSubscriptionFile(context, "vpn-wifi-v2", "justinvpn.wifi.v2", 8192)
        else EncryptedSubscriptionFile(context, "vpn-resume-v1", "justinvpn.resume", 8192)
    fun save(selection: VpnResumeSelection) = synchronized(storageLock) {
        require(!wifi || selection.allowsWifi())
        if (selection.belongsTo(JUSTIN_SOURCE_ID)) {
            require(selection.binding != null && selection.binding == JustinAccount.binding() &&
                JustinAccount.access.value.permits() &&
                ManagedFeedAuthority.proof(selection.binding) != null)
        }
        file.write(selection.encode().toByteArray(Charsets.UTF_8))
    }
    fun load(): VpnResumeSelection? = synchronized(storageLock) {
        file.read()?.let { VpnResumeSelection.decode(it.toString(Charsets.UTF_8)) }
    }
    fun clear() = synchronized(storageLock) { file.delete() }

    fun clearSource(id: String): Boolean = synchronized(storageLock) {
        if (load()?.belongsTo(id) != true) false else { file.delete(); true }
    }

    /** Only managed selection metadata for the revoked session; never touches imported sources. */
    fun clearManagedBinding(binding: String?, allManaged: Boolean = false): Boolean = synchronized(storageLock) {
        val saved = load()
        if (saved?.belongsTo(JUSTIN_SOURCE_ID) == true && (allManaged || saved.binding == binding)) {
            file.delete(); true
        } else false
    }

    /** Re-read current profiles/rules and re-authorize the managed account after process death. */
    suspend fun resolve(): VpnConnectionRequest? {
        val saved = withContext(Dispatchers.IO) { load() } ?: throw InvalidResume("SELECT_PROFILE_FIRST")
        if ((wifi && !saved.allowsWifi()) || !VpnRuntimeSettings.current(context, saved))
            throw InvalidResume("WIFI_RESELECT")
        val original = saved.target
        val managed = original.sourceId == JUSTIN_SOURCE_ID
        var device: String? = null
        var managedProof: String? = null
        var complete = false
        val available = if (managed) {
            JustinAccount.start(context.applicationContext)
            val fresh = JustinAccount.refresh()
            val state = JustinAccount.access.value
            val decision = ConnectionPolicy.recovery(state, android.os.SystemClock.elapsedRealtime(),
                saved.binding != null && saved.binding == JustinAccount.binding(), true, true, fresh, true)
            if (decision == RecoveryDecision.CANCEL) throw InvalidResume("VERIFY_ACCOUNT")
            if (decision != RecoveryDecision.RESTORE) return null
            val owner = state.deviceId ?: throw InvalidResume("VERIFY_ACCOUNT")
            device = owner
            val token = JustinAccount.credential(owner) ?: throw InvalidResume("VERIFY_ACCOUNT")
            val binding = saved.binding ?: throw InvalidResume("VERIFY_ACCOUNT")
            val info = try {
                withContext(Dispatchers.IO) { org.json.JSONObject(JustinAccountApi.request("subscription", token)) }
            } catch (e: JustinAccountError) {
                if (e.suspended) JustinAccount.noteSuspension(owner, binding, e)
                throw e
            }
            if (!info.getBoolean("isActive")) throw InvalidResume("VERIFY_ACCOUNT")
            val url = ManagedSubscriptionStore.validatedUrl(info.getString("subscriptionUrl"))
            val (update, proof) = ManagedFeedAuthority.refresh(binding,
                { JustinAccount.access.value.permits() && JustinAccount.binding() == binding },
                { JustinAccount.purgeRetainedGrant(owner, binding) },
                { JustinAccount.binding() == binding && JustinAccount.access.value.deviceId == owner }) {
                SubscriptionRepository().loadUpdate(url, compareImport = false, managedDeviceId = owner)
            }
            managedProof = proof ?: throw InvalidResume("VERIFY_ACCOUNT")
            complete = update.authoritativeLocation()
            // An incomplete feed may omit a contradictory country or CDN marker.
            val resolved = SubscriptionRefreshPolicy.reconcile(emptyList(), update)
            if (!update.permitsManagedStartup(false, resolved)) return null
            resolved
        } else withContext(Dispatchers.IO) {
            ImportedSubscriptionStore(context).load().firstOrNull { it.id == original.sourceId }?.profiles
                ?: throw InvalidResume("SELECT_PROFILE_FIRST")
        }
        val valid = available.filter(VlessProfileValidator::isValid)
        val target = original.afterLocationUpdate(valid, managed && complete)
        val selection = saved.copy(target = target)
        var profiles = ConnectionPolicy.savedCandidates(selection, valid, wifi)
        if (profiles.isEmpty()) {
            if (!ConnectionPolicy.missingTarget(complete, managed)) return null
            throw InvalidResume("SELECT_PROFILE_FIRST")
        }
        val resolved = if (target.profileKey == null) target else
            target.copy(profileKey = SubscriptionRefreshPolicy.choiceKey(profiles.single()))
        if (target.addressCatalog) {
            val base = profiles.singleOrNull() ?: throw InvalidResume("SELECT_PROFILE_FIRST")
            val owner = device ?: throw InvalidResume("VERIFY_ACCOUNT")
            profiles = withContext(Dispatchers.IO) {
                listOfNotNull(AddressCatalogStore(context, owner, SmartConnectProfileKey.of(base)).read()
                    ?.forProfile(owner, base, System.currentTimeMillis() / 1000))
            }
        }
        if (profiles.isEmpty()) throw InvalidResume("SELECT_PROFILE_FIRST")
        if (withContext(Dispatchers.IO) { load() } != saved) return null
        if (managed && (saved.binding != JustinAccount.binding() || !JustinAccount.access.value.permits() ||
                JustinAccount.access.value.requiresVerification || !ManagedFeedAuthority.permits(saved.binding, managedProof))) return null
        if (target != original) {
            val changed = withContext(Dispatchers.IO) {
                synchronized(storageLock) {
                    if (load() != saved || !VpnRuntimeSettings.current(context, saved) ||
                        saved.binding != JustinAccount.binding() || !JustinAccount.access.value.permits()) false
                    else { save(selection); true }
                }
            }
            if (!changed) return null
        }
        return VpnConnectionRequest(resolved, null, profiles, saved.smart,
            VpnRuntimeSettings.rules(context, target.sourceId, saved.guided), managedDevice = device,
            options = VpnRuntimeSettings.load(context).options, guided = saved.guided,
            revision = saved.revision, binding = saved.binding, managedProof = managedProof)
    }
}
