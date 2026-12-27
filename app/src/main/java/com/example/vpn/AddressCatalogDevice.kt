package com.example.vpn

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Provider
import java.security.Security
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

internal object AddressCatalogDevice {
    private const val ALIAS = "justinvpn.address-catalog.recipient"
    private val curve = ECGenParameterSpec("secp256r1")
    val supported: Boolean get() = Build.VERSION.SDK_INT >= 26

    class RecipientKeys(val pair: KeyPair, val agreementProvider: Provider? = null)

    @Synchronized
    fun keys(context: Context): RecipientKeys {
        check(supported)
        val wrapped = EncryptedSubscriptionFile(
            context, "address-catalog-recipient.v1", "$ALIAS.wrap", 4096
        )
        wrapped.read()?.let { return RecipientKeys(readWrappedPair(it)) }
        if (Build.VERSION.SDK_INT < 31) return RecipientKeys(createWrappedPair(wrapped))

        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val certificate = store.getCertificate(ALIAS)
        val pair = if (certificate != null) KeyPair(
            certificate.publicKey, store.getKey(ALIAS, null) as PrivateKey
        ) else KeyPairGenerator.getInstance("EC", "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_AGREE_KEY)
                .setAlgorithmParameterSpec(curve).build())
            generateKeyPair()
        }
        return RecipientKeys(pair, checkNotNull(Security.getProvider("AndroidKeyStore")))
    }

    private fun createWrappedPair(file: EncryptedSubscriptionFile): KeyPair {
        val pair = KeyPairGenerator.getInstance("EC").run {
            initialize(curve)
            generateKeyPair()
        }
        val public = pair.public.encoded
        val private = pair.private.encoded
        val record = ByteBuffer.allocate(Short.SIZE_BYTES + public.size + private.size).array()
        try {
            ByteBuffer.wrap(record).putShort(public.size.toShort()).put(public).put(private)
            file.write(record)
            return pair
        } finally {
            private.fill(0)
            record.fill(0)
        }
    }

    private fun readWrappedPair(record: ByteArray): KeyPair {
        try {
            val input = ByteBuffer.wrap(record)
            val publicSize = input.short.toInt()
            require(publicSize in 1 until input.remaining())
            val public = ByteArray(publicSize).also { input.get(it) }
            val private = ByteArray(input.remaining()).also { input.get(it) }
            try {
                val factory = KeyFactory.getInstance("EC")
                return KeyPair(factory.generatePublic(X509EncodedKeySpec(public)),
                    factory.generatePrivate(PKCS8EncodedKeySpec(private)))
            } finally {
                private.fill(0)
            }
        } finally {
            record.fill(0)
        }
    }

    fun publicPem(context: Context): String = AddressCatalog.publicKeyPem(keys(context).pair.public as ECPublicKey)
}

internal class AddressCatalogStore(context: Context, private val device: String, node: String) {
    init {
        require(device.matches(Regex("[0-9a-f]{32}")) && node.matches(Regex("[0-9a-f]{64}")))
    }
    private val file = EncryptedSubscriptionFile(
        context, "address-catalog-$device-$node.v1", "justinvpn.address-catalog.storage", 4096
    )

    fun read(): AddressCatalogEntry? = GrantRetentionPolicy.serialized {
        val bytes = file.read() ?: return@serialized null
        val value = JSONObject(bytes.toString(Charsets.UTF_8))
        val binding = JustinAccount.binding()
        val proof = ManagedFeedAuthority.proof(binding) ?: return@serialized null
        if (!GrantRetentionPolicy.cachedGrantMatches(
                value.optString("grantBinding", "").ifBlank { null },
                value.optString("feedProof", ManagedFeedAuthority.LEGACY), binding, proof,
                JustinAccount.legacyCacheAllowed())) return@serialized null
        AddressCatalogEntry(
            value.getString("nodeId"), value.getString("address"), value.getLong("revision"),
            value.getLong("expiresAt"), value.getString("signerId"), value.getString("sourceId"),
        )
    }

    fun write(entry: AddressCatalogEntry, binding: String, proof: String) {
        val value = JSONObject().put("grantBinding", binding).put("feedProof", proof)
            .put("nodeId", entry.nodeId).put("address", entry.address).put("revision", entry.revision)
            .put("expiresAt", entry.expiresAt).put("signerId", entry.signerId).put("sourceId", entry.sourceId)
        check(GrantRetentionPolicy.writeIfCurrent(
            { JustinAccount.access.value.deviceId == device && JustinAccount.access.value.permits() &&
                JustinAccount.binding() == binding && ManagedFeedAuthority.permits(binding, proof) }
        ) { file.write(value.toString().toByteArray(Charsets.UTF_8)) }) { "Managed grant changed" }
    }

    companion object {
        fun purgeOwner(context: Context, device: String) = GrantRetentionPolicy.serialized {
            val names = checkNotNull(context.noBackupFilesDir.list())
            val records = GrantRetentionPolicy.catalogRecordNames(device, names.asList())
            for (record in records) {
                EncryptedSubscriptionFile(context, record, "justinvpn.address-catalog.storage", 4096).delete()
            }
            check(GrantRetentionPolicy.catalogRecordNames(device,
                checkNotNull(context.noBackupFilesDir.list()).asList()).isEmpty()) { "Catalog cleanup pending" }
        }
    }
}
