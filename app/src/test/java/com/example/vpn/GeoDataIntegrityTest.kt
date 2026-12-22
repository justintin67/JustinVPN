package com.example.vpn

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GeoDataIntegrityTest {
    private val replacement: (File, File) -> Unit = { source, target ->
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        Unit
    }

    private fun withDirectory(action: (File) -> Unit) {
        val directory = Files.createTempDirectory("geodata-v2-test-").toFile()
        try {
            action(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun installsAssetWithoutHardcodedLength() = withDirectory { directory ->
        val payload = "new-dataset-unexpected-size".toByteArray()
        val target = GeoDataIntegrity.ensureInstalled(
            directory, "geoip.dat", { ByteArrayInputStream(payload) }, replacement
        )
        assertArrayEquals(payload, target.readBytes())
        assertTrue(directory.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun validExistingAssetDoesNotGetReplaced() = withDirectory { directory ->
        val payload = "same-data".toByteArray()
        val target = File(directory, "geosite.dat")
        target.writeBytes(payload)
        var opens = 0
        var replacements = 0
        GeoDataIntegrity.ensureInstalled(directory, "geosite.dat", {
            opens++
            ByteArrayInputStream(payload)
        }, { _, _ -> replacements++ })
        assertEquals(1, opens)
        assertEquals(0, replacements)
        assertArrayEquals(payload, target.readBytes())
    }

    @Test
    fun replacesOldAssetWhenApkDataChanges() = withDirectory { directory ->
        val target = File(directory, "geoip.dat")
        target.writeText("old-version")
        val newPayload = "new-version-with-different-size".toByteArray()
        GeoDataIntegrity.ensureInstalled(
            directory, "geoip.dat", { ByteArrayInputStream(newPayload) }, replacement
        )
        assertArrayEquals(newPayload, target.readBytes())
    }

    @Test
    fun replacesCorruptAssetEvenWhenLengthMatches() = withDirectory { directory ->
        val target = File(directory, "geoip.dat")
        target.writeText("aaaaaaaa")
        val newPayload = "bbbbbbbb".toByteArray()
        GeoDataIntegrity.ensureInstalled(
            directory, "geoip.dat", { ByteArrayInputStream(newPayload) }, replacement
        )
        assertArrayEquals(newPayload, target.readBytes())
    }

    @Test
    fun failedCopyLeavesPreviousFileIntact() = withDirectory { directory ->
        val target = File(directory, "geoip.dat")
        val old = "working-previous-version".toByteArray()
        target.writeBytes(old)
        val fresh = "upgraded-data".toByteArray()
        var opens = 0
        try {
            GeoDataIntegrity.ensureInstalled(directory, "geoip.dat", {
                opens++
                if (opens == 1) ByteArrayInputStream(fresh) else object : InputStream() {
                    private var count = 0
                    override fun read(): Int {
                        if (count++ == 0) return fresh[0].toInt() and 0xFF
                        throw IOException("simulated source read failure")
                    }
                }
            }, replacement)
            fail("Expected IOException")
        } catch (_: IOException) {
            // Old file must remain available for a later retry.
        }
        assertArrayEquals(old, target.readBytes())
        assertTrue(directory.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun failedAtomicReplacementLeavesPreviousFileIntact() = withDirectory { directory ->
        val target = File(directory, "geosite.dat")
        val old = "good-old-data".toByteArray()
        target.writeBytes(old)
        try {
            GeoDataIntegrity.ensureInstalled(
                directory, "geosite.dat", { ByteArrayInputStream("new-data".toByteArray()) }
            ) { _, _ -> throw IOException("simulated rename failure") }
            fail("Expected IOException")
        } catch (_: IOException) {
            // The target must not be removed before successful replacement.
        }
        assertArrayEquals(old, target.readBytes())
        assertTrue(directory.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun emptyAssetIsRejectedWithoutReplacingOldOne() = withDirectory { directory ->
        val target = File(directory, "geoip.dat")
        target.writeText("old-data")
        try {
            GeoDataIntegrity.ensureInstalled(
                directory, "geoip.dat", { ByteArrayInputStream(byteArrayOf()) }, replacement
            )
            fail("Expected IllegalStateException")
        } catch (_: IllegalStateException) {
        }
        assertEquals("old-data", target.readText())
    }

    @Test
    fun unexpectedFilenameIsRejected() = withDirectory { directory ->
        try {
            GeoDataIntegrity.ensureInstalled(
                directory, "../outside.dat", { ByteArrayInputStream(byteArrayOf(1)) }, replacement
            )
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        assertFalse(File(directory.parentFile, "outside.dat").exists())
    }
}
