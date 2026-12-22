package com.example.vpn

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Keeps the Xray geodata files byte-identical to the assets in the installed APK.
 *
 * No static asset sizes or digest constants: APK upgrades can change geodata.
 * The caller supplies an atomic same-directory replacement (Android Os.rename).
 */
internal object GeoDataIntegrity {
    private const val BUFFER_SIZE = 64 * 1024
    private val knownFiles = setOf("geoip.dat", "geosite.dat")

    @Synchronized
    fun ensureInstalled(
        directory: File,
        name: String,
        openPackagedAsset: () -> InputStream,
        atomicReplace: (File, File) -> Unit
    ): File {
        require(name in knownFiles) { "Unsupported geodata asset: $name" }
        check(directory.isDirectory || directory.mkdirs()) {
            "Cannot create Xray geodata directory: ${directory.absolutePath}"
        }

        // Calculate the checksum from the APK asset, not from a previous install.
        // This checks installed-file integrity, not publisher authenticity.
        val packaged = openPackagedAsset().use(::digest)
        check(packaged.bytes > 0L) { "Empty packaged geodata: $name" }

        val target = File(directory, name)
        if (target.isFile) {
            val existing = try {
                FileInputStream(target).use(::digest)
            } catch (_: IOException) {
                null // Unreadable/corrupt target: attempt to replace it from the APK.
            }
            if (existing != null && existing.sameContentAs(packaged)) {
                return target
            }
        }

        // A unique file in the SAME directory makes the final rename atomic.
        val temporary = File.createTempFile("$name.", ".tmp", directory)
        try {
            val copied = openPackagedAsset().use { input ->
                FileOutputStream(temporary).use { output ->
                    val hash = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(BUFFER_SIZE)
                    var bytes = 0L
                    while (true) {
                        val length = input.read(buffer)
                        if (length < 0) break
                        if (length == 0) continue
                        output.write(buffer, 0, length)
                        hash.update(buffer, 0, length)
                        bytes += length
                    }
                    output.fd.sync()
                    Digest(bytes, hash.digest())
                }
            }

            check(copied.sameContentAs(packaged)) {
                "Packaged geodata changed or copy was incomplete: $name"
            }
            // Verify the bytes actually on disk, not only bytes passed to write().
            val onDisk = FileInputStream(temporary).use(::digest)
            check(onDisk.sameContentAs(packaged)) {
                "Copied geodata failed SHA-256 verification: $name"
            }

            // On Android use Os.rename() to atomically replace an existing file.
            // A failure must leave the previous target untouched.
            atomicReplace(temporary, target)
            check(target.isFile) { "Geodata replacement did not create file: $name" }
            return target
        } finally {
            temporary.delete()
        }
    }

    private data class Digest(val bytes: Long, val sha256: ByteArray) {
        fun sameContentAs(other: Digest): Boolean =
            bytes == other.bytes && MessageDigest.isEqual(sha256, other.sha256)
    }

    private fun digest(input: InputStream): Digest {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var bytes = 0L
        while (true) {
            val length = input.read(buffer)
            if (length < 0) break
            if (length == 0) continue
            hash.update(buffer, 0, length)
            bytes += length
        }
        return Digest(bytes, hash.digest())
    }
}
