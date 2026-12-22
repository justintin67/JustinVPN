package com.example.vpn

import com.nimbusds.jose.EncryptionMethod
import com.nimbusds.jose.JWEAlgorithm
import com.nimbusds.jose.JWEObject
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSObject
import com.nimbusds.jose.crypto.ECDHDecrypter
import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.ECKey
import org.json.JSONObject
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Provider
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

internal data class AddressCatalogEntry(
    val nodeId: String,
    val address: String,
    val revision: Long,
    val expiresAt: Long,
    val signerId: String,
    val sourceId: String,
) {
    fun forProfile(source: String, profile: VlessRealityProfile, now: Long): VlessRealityProfile? {
        if (source != sourceId || now >= expiresAt || !AddressCatalog.supports(profile) ||
            nodeId != SmartConnectProfileKey.of(profile)
        ) return null
        return profile.copy(address = address)
    }

    override fun toString() = "AddressCatalogEntry(revision=$revision, expiresAt=$expiresAt)"
}

internal object AddressCatalog {
    const val MAX_FILE_BYTES = 16_384
    private const val TYPE = "justinvpn-address-catalog+jws"
    private const val MAX_REVISION = 9_007_199_254_740_991L
    private val nodeIdPattern = Regex("[0-9a-f]{64}")
    private val ipv4Pattern = Regex("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")
    private val fields = setOf("schemaVersion", "audience", "environment", "revision", "issuedAt", "expiresAt", "entries")
    private val encryptionHeader = setOf("alg", "enc", "cty", "kid", "epk")
    private val signatureHeader = setOf("alg", "typ", "kid")

    fun supports(profile: VlessRealityProfile): Boolean =
        profile.protocol == OutboundProtocol.VLESS && profile.serverName.isNotBlank() &&
            VlessProfileValidator.isValid(profile) && !SmartConnectProfileOrder.isCdnProfile(profile)

    fun publicKeyPem(key: ECPublicKey): String {
        val encoded = Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(key.encoded)
        return "-----BEGIN PUBLIC KEY-----\n$encoded\n-----END PUBLIC KEY-----\n"
    }

    fun readSigner(pem: String): ECPublicKey {
        require(pem.length in 1..4096)
        val value = pem.trim()
        require(value.startsWith("-----BEGIN PUBLIC KEY-----") && value.endsWith("-----END PUBLIC KEY-----"))
        val body = value.removePrefix("-----BEGIN PUBLIC KEY-----").removeSuffix("-----END PUBLIC KEY-----")
        val encoded = body.filterNot(Char::isWhitespace)
        val key = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(encoded))
        ) as ECPublicKey
        require(Curve.forECParameterSpec(key.params) == Curve.P_256)
        return key
    }

    fun open(
        compact: String,
        recipient: PrivateKey,
        recipientPublic: ECPublicKey,
        signer: ECPublicKey,
        sourceId: String,
        expectedNodeId: String,
        previous: AddressCatalogEntry?,
        now: Long,
        agreementProvider: Provider? = null,
        allowEqualRevision: Boolean = false,
    ): AddressCatalogEntry {
        require(compact.length in 1..MAX_FILE_BYTES && nodeIdPattern.matches(expectedNodeId))
        val recipientId = ECKey.Builder(Curve.P_256, recipientPublic).build().computeThumbprint().toString()
        val signerId = ECKey.Builder(Curve.P_256, signer).build().computeThumbprint().toString()
        require(recipientId != signerId && (previous == null || previous.signerId == signerId))

        val jwe = JWEObject.parse(compact.trim())
        val header = jwe.header
        require(header.includedParams == encryptionHeader && header.algorithm == JWEAlgorithm.ECDH_ES &&
            header.encryptionMethod == EncryptionMethod.A256GCM && header.contentType == TYPE &&
            header.keyID == recipientId)
        val ephemeral = header.ephemeralPublicKey as? ECKey ?: error("Invalid ephemeral key")
        require(ephemeral.curve == Curve.P_256 && !ephemeral.isPrivate)
        val decrypter = ECDHDecrypter(recipient, emptySet(), Curve.P_256)
        decrypter.jcaContext.keyEncryptionProvider = agreementProvider
        jwe.decrypt(decrypter)

        val signed = JWSObject.parse(jwe.payload.toString())
        require(signed.header.includedParams == signatureHeader &&
            signed.header.algorithm == JWSAlgorithm.ES256 && signed.header.type?.type == TYPE &&
            signed.header.keyID == signerId && signed.verify(ECDSAVerifier(signer)))

        val payload = JSONObject(signed.payload.toString())
        require(payload.keys().asSequence().toSet() == fields && payload.integer("schemaVersion") == 1L &&
            payload.get("audience") == "com.aistudio.vpn.vpxyzt" && payload.get("environment") == "pilot")
        val revision = payload.integer("revision")
        val issued = payload.integer("issuedAt")
        val expires = payload.integer("expiresAt")
        require(revision in 1..MAX_REVISION &&
            (previous == null || revision > previous.revision || allowEqualRevision && revision == previous.revision))
        require(issued in 1..(now + 120) && expires > now && expires in (issued + 1)..(issued + 604_800))
        val entries = payload.getJSONArray("entries")
        require(entries.length() == 1)
        val entry = entries.getJSONObject(0)
        require(entry.keys().asSequence().toSet() == setOf("nodeId", "address") && entry.get("nodeId") == expectedNodeId)
        val address = entry.get("address") as? String ?: error("Invalid address")
        require(ipv4Pattern.matches(address) && PublicEndpoint.allowsHost(address))
        val result = AddressCatalogEntry(expectedNodeId, address, revision, expires, signerId, sourceId)
        require(previous == null || revision != previous.revision || result == previous)
        return result
    }

    private fun JSONObject.integer(name: String): Long = when (val value = get(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Invalid integer")
    }
}
