package com.example.vpn

import com.nimbusds.jose.EncryptionMethod
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWEAlgorithm
import com.nimbusds.jose.JWEHeader
import com.nimbusds.jose.JWEObject
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.JWSObject
import com.nimbusds.jose.Payload
import com.nimbusds.jose.crypto.ECDHEncrypter
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.ECKey
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AddressCatalogTest {
    private val now = 1_800_000_000L
    private val type = "justinvpn-address-catalog+jws"
    private val profile = VlessRealityProfile(
        uuid = "00000000-0000-4000-8000-000000000001", address = "8.8.8.8", port = 443,
        fingerprint = "chrome", publicKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA001",
        shortId = "0123abcd", serverName = "vpn.example.org", spiderX = "/",
    )
    private val node = SmartConnectProfileKey.of(profile)
    private val signer = ECKeyGenerator(Curve.P_256).generate()
    private val recipient = ECKeyGenerator(Curve.P_256).generate()

    @Test
    fun appliesOnlyToTheSelectedUnexpiredProfile() {
        val entry = open(issue())
        assertEquals(profile.copy(address = "1.1.1.1"), entry.forProfile("source", profile, now))
        assertNull(entry.forProfile("another", profile, now))
        assertNull(entry.forProfile("source", profile.copy(port = 8443), now))
        assertNull(entry.forProfile("source", profile, now + 86400))
    }

    @Test
    fun rejectsExpiredWrongNodeAndPrivateAddress() {
        assertThrows(Exception::class.java) { open(issue(expires = now)) }
        assertThrows(Exception::class.java) { open(issue(nodeId = "a".repeat(64))) }
        assertThrows(Exception::class.java) { open(issue(address = "127.0.0.1")) }
    }

    @Test
    fun rejectsReplayWrongSignerAndWrongRecipient() {
        val entry = open(issue())
        assertThrows(Exception::class.java) { open(issue(), entry) }
        assertThrows(Exception::class.java) { open(issue(publisher = ECKeyGenerator(Curve.P_256).generate())) }
        assertThrows(Exception::class.java) { open(issue(receiver = ECKeyGenerator(Curve.P_256).generate())) }
    }

    private fun open(token: String, previous: AddressCatalogEntry? = null) = AddressCatalog.open(
        token, recipient.toECPrivateKey(), recipient.toECPublicKey(),
        AddressCatalog.readSigner(AddressCatalog.publicKeyPem(signer.toECPublicKey())),
        "source", node, previous, now,
    )

    private fun issue(
        expires: Long = now + 86400,
        nodeId: String = node,
        address: String = "1.1.1.1",
        publisher: ECKey = signer,
        receiver: ECKey = recipient,
    ): String {
        val document = JSONObject()
            .put("schemaVersion", 1).put("audience", "com.aistudio.vpn.vpxyzt").put("environment", "pilot")
            .put("revision", 2).put("issuedAt", now - 10).put("expiresAt", expires)
            .put("entries", JSONArray().put(JSONObject().put("nodeId", nodeId).put("address", address)))
        val signed = JWSObject(
            JWSHeader.Builder(JWSAlgorithm.ES256).type(JOSEObjectType(type))
                .keyID(publisher.computeThumbprint().toString()).build(),
            Payload(document.toString()),
        )
        signed.sign(ECDSASigner(publisher))
        val encrypted = JWEObject(
            JWEHeader.Builder(JWEAlgorithm.ECDH_ES, EncryptionMethod.A256GCM).contentType(type)
                .keyID(receiver.computeThumbprint().toString()).build(),
            Payload(signed.serialize()),
        )
        encrypted.encrypt(ECDHEncrypter(receiver.toECPublicKey()))
        return encrypted.serialize()
    }
}
