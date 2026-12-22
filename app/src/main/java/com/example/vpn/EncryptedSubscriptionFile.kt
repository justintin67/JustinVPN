package com.example.vpn

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Atomic AEAD records under noBackupFilesDir. The key remains in Android Keystore. */
internal class EncryptedSubscriptionFile(
    context: Context,
    name: String,
    private val keyAlias: String,
    private val maxStoredBytes: Int
) {
    private val file = AtomicFile(File(context.noBackupFilesDir, name))

    fun read(): ByteArray? {
        val encrypted = try {
            file.openRead().use { input ->
                val size = input.channel.size()
                require(size in (1L + IV_SIZE + TAG_BYTES)..maxStoredBytes.toLong())
                ByteArray(size.toInt()).also { DataInputStream(input).readFully(it) }
            }
        } catch (_: FileNotFoundException) {
            return null
        }
        require(encrypted[0] == VERSION)
        return Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, encrypted, 1, IV_SIZE))
            updateAAD(byteArrayOf(VERSION))
            doFinal(encrypted, 1 + IV_SIZE, encrypted.size - 1 - IV_SIZE)
        }
    }

    fun write(plaintext: ByteArray) {
        if (plaintext.size > maxStoredBytes - (1 + IV_SIZE + TAG_BYTES)) {
            throw SubscriptionImportException(ImportError.TOO_LARGE)
        }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key(create = true))
            updateAAD(byteArrayOf(VERSION))
        }
        require(cipher.iv.size == IV_SIZE)
        val encrypted = byteArrayOf(VERSION) + cipher.iv + cipher.doFinal(plaintext)
        val output = file.startWrite()
        try {
            output.write(encrypted)
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }

    fun delete() = file.delete()

    private fun key(create: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(
                keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val IV_SIZE = 12
        const val TAG_BYTES = 16
    }
}
