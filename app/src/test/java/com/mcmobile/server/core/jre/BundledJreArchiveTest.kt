package com.mcmobile.server.core.jre

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BundledJreArchiveTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun copiesStoredAndDeflatedEntriesDirectlyFromApkWithoutTouchingAssetFallback() {
        val storedPayload = ByteArray(128 * 1024) { (it * 31).toByte() }
        val deflatedPayload = "jre-payload-".repeat(4096).toByteArray()
        val storedApk = createApk(
            name = "stored.apk",
            entryName = "assets/jre/arm64-v8a/25.zip",
            payload = storedPayload,
            stored = true,
        )
        val deflatedApk = createApk(
            name = "deflated.apk",
            entryName = "assets/jre/arm64-v8a/21.zip",
            payload = deflatedPayload,
            stored = false,
        )

        val outStored = File(temp.root, "out-25.zip")
        BundledJreArchive.copyTo(
            apkPaths = listOf(storedApk.absolutePath),
            assetPath = "jre/arm64-v8a/25.zip",
            destination = outStored,
        ) { error("AssetManager fallback should not be called when APK entry succeeds") }
        assertArrayEquals(storedPayload, outStored.readBytes())

        val outDeflated = File(temp.root, "out-21.zip")
        BundledJreArchive.copyTo(
            apkPaths = listOf(deflatedApk.absolutePath),
            assetPath = "jre/arm64-v8a/21.zip",
            destination = outDeflated,
        ) { error("AssetManager fallback should not be called when APK entry succeeds") }
        assertArrayEquals(deflatedPayload, outDeflated.readBytes())
    }

    @Test
    fun locatesEntryAcrossSplitApks() {
        val payload = "split-jre-content".repeat(512).toByteArray()
        val baseApk = createApk("base.apk", "AndroidManifest.xml", "manifest".toByteArray(), stored = false)
        val splitApk = createApk("split_arm64.apk", "assets/jre/arm64-v8a/25.zip", payload, stored = true)
        val dest = File(temp.root, "split-out.zip")

        BundledJreArchive.copyTo(
            apkPaths = listOf(baseApk.absolutePath, splitApk.absolutePath),
            assetPath = "jre/arm64-v8a/25.zip",
            destination = dest,
        ) { error("Fallback should not be used") }

        assertArrayEquals(payload, dest.readBytes())
    }

    @Test
    fun fallsBackToAssetManagerWhenApkReadFails() {
        val brokenApk = File(temp.root, "broken.apk").apply { writeText("not a valid zip") }
        val fallbackPayload = "from-asset-manager".toByteArray()
        val dest = File(temp.root, "fallback.zip")

        BundledJreArchive.copyTo(
            apkPaths = listOf(brokenApk.absolutePath),
            assetPath = "jre/arm64-v8a/25.zip",
            destination = dest,
        ) { ByteArrayInputStream(fallbackPayload) }

        assertArrayEquals(fallbackPayload, dest.readBytes())
    }

    @Test
    fun preservesDetailedDiagnosticsAndDeletesPartialOutputWhenBothPathsFail() {
        val payload = "corruptible-deflate-stream-".repeat(2048).toByteArray()
        val apk = createApk("corrupt.apk", "assets/jre/arm64-v8a/25.zip", payload, stored = false)
        // Corrupt bytes inside the compressed entry payload while leaving ZIP central directory intact.
        val bytes = apk.readBytes()
        for (i in 120 until minOf(bytes.size - 120, 320)) {
            bytes[i] = (bytes[i].toInt() xor 0xFF).toByte()
        }
        apk.writeBytes(bytes)

        val dest = File(temp.root, "corrupt-out.zip")
        try {
            BundledJreArchive.copyTo(
                apkPaths = listOf(apk.absolutePath),
                assetPath = "jre/arm64-v8a/25.zip",
                destination = dest,
            ) { throw IOException("") }
            fail("Expected IOException for corrupted APK entry and failing fallback")
        } catch (e: IOException) {
            assertFalse("Partial temporary file must be deleted on failure", dest.exists())
            val msg = e.message.orEmpty()
            assertTrue("Expected APK direct-read diagnostics in: $msg", msg.contains("APK 直读失败"))
            assertTrue("Expected AssetManager fallback diagnostics in: $msg", msg.contains("AssetManager 回退亦失败"))
            assertTrue("Expected entry metadata in: $msg", msg.contains("assets/jre/arm64-v8a/25.zip"))
            assertTrue("Expected suppressed AssetManager exception", e.suppressed.isNotEmpty())
        }
    }

    @Test
    fun wrapsBlankAssetManagerIoExceptionWhenNoApkContainsEntry() {
        val dest = File(temp.root, "missing-out.zip")
        try {
            BundledJreArchive.copyTo(
                apkPaths = emptyList(),
                assetPath = "jre/arm64-v8a/25.zip",
                destination = dest,
            ) { throw IOException("") }
            fail("Expected IOException")
        } catch (e: IOException) {
            assertFalse(dest.exists())
            assertTrue(e.message.orEmpty().contains("jre/arm64-v8a/25.zip"))
        }
    }

    private fun createApk(name: String, entryName: String, payload: ByteArray, stored: Boolean): File {
        val file = File(temp.root, name)
        ZipOutputStream(file.outputStream()).use { zos ->
            val entry = ZipEntry(entryName)
            if (stored) {
                entry.method = ZipEntry.STORED
                entry.size = payload.size.toLong()
                entry.compressedSize = payload.size.toLong()
                entry.crc = CRC32().apply { update(payload) }.value
            }
            zos.putNextEntry(entry)
            zos.write(payload)
            zos.closeEntry()
        }
        return file
    }
}
