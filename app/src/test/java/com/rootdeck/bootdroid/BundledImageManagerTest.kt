package com.rootdeck.bootdroid

import com.rootdeck.bootdroid.storage.BundledAssetSource
import com.rootdeck.bootdroid.storage.BundledImageManager
import com.rootdeck.bootdroid.storage.BundledImageStatus
import com.rootdeck.bootdroid.storage.BundledMetadataStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class BundledImageManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryMetadataStore : BundledMetadataStore {
        private var version: Long = -1L
        private var size: Long = -1L
        private var sha: String? = null

        override fun getVersionCode(): Long = version
        override fun getSizeBytes(): Long = size
        override fun getSha256(): String? = sha

        override fun save(versionCode: Long, sizeBytes: Long, sha256: String) {
            version = versionCode
            size = sizeBytes
            sha = sha256
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `missing asset returns AssetMissing cleanly without crashing`() = runTest {
        val dir = File(tempFolder.root, "bundled_images")
        val metadata = InMemoryMetadataStore()
        val missingAsset = object : BundledAssetSource {
            override fun exists(): Boolean = false
            override fun declaredLength(): Long? = null
            override fun openStream(): InputStream = throw AssertionError("Should not open missing asset")
        }

        val manager = BundledImageManager(dir, missingAsset, metadata, appVersionCode = 14812L)
        val status = manager.ensureExtracted()

        assertTrue(status is BundledImageStatus.AssetMissing)
        val missing = status as BundledImageStatus.AssetMissing
        assertNull(missing.preservedExistingFile)
        assertTrue(missing.message.contains("BOOTDROID_INFO.img"))
    }

    @Test
    fun `first launch extracts verifies size and sha256 then second launch skips recopy`() = runTest {
        val dir = File(tempFolder.root, "bundled_images")
        val metadata = InMemoryMetadataStore()
        val payload = ByteArray(8192) { (it * 31 + 7).toByte() }
        var openCalls = 0

        val asset = object : BundledAssetSource {
            override fun exists(): Boolean = true
            override fun declaredLength(): Long = payload.size.toLong()
            override fun openStream(): InputStream {
                openCalls++
                return ByteArrayInputStream(payload)
            }
        }

        val manager = BundledImageManager(dir, asset, metadata, appVersionCode = 14812L)
        val first = manager.ensureExtracted()
        assertTrue(first is BundledImageStatus.Ready)
        val ready1 = first as BundledImageStatus.Ready
        assertTrue(ready1.newlyExtracted)
        assertEquals(payload.size.toLong(), ready1.sizeBytes)
        assertEquals(sha256Hex(payload), ready1.sha256)
        assertArrayEquals(payload, ready1.file.readBytes())
        assertEquals(1, openCalls)

        // Second launch with matching version & checksum must not re-open asset stream
        val second = manager.ensureExtracted()
        assertTrue(second is BundledImageStatus.Ready)
        val ready2 = second as BundledImageStatus.Ready
        assertFalse(ready2.newlyExtracted)
        assertEquals(ready1.sha256, ready2.sha256)
        assertEquals(1, openCalls)
    }

    @Test
    fun `failed extraction preserves existing valid image and cleans temp file`() = runTest {
        val dir = File(tempFolder.root, "bundled_images")
        val metadata = InMemoryMetadataStore()
        val originalPayload = ByteArray(4096) { 0x5A }

        val initialAsset = object : BundledAssetSource {
            override fun exists(): Boolean = true
            override fun declaredLength(): Long = originalPayload.size.toLong()
            override fun openStream(): InputStream = ByteArrayInputStream(originalPayload)
        }
        val initial = BundledImageManager(dir, initialAsset, metadata, appVersionCode = 14812L).ensureExtracted()
        assertTrue(initial is BundledImageStatus.Ready)

        // Simulate an app upgrade whose stream throws mid-copy
        val brokenAsset = object : BundledAssetSource {
            override fun exists(): Boolean = true
            override fun declaredLength(): Long = 16384L
            override fun openStream(): InputStream = object : InputStream() {
                private var count = 0
                override fun read(): Int {
                    if (count++ >= 512) throw IOException("Simulated read failure")
                    return 0x11
                }
            }
        }

        val upgradeResult = BundledImageManager(dir, brokenAsset, metadata, appVersionCode = 14813L).ensureExtracted()
        assertTrue(upgradeResult is BundledImageStatus.Error)
        val err = upgradeResult as BundledImageStatus.Error
        assertEquals(File(dir, "BOOTDROID_INFO.img").absolutePath, err.preservedExistingFile?.absolutePath)
        assertArrayEquals(originalPayload, File(dir, "BOOTDROID_INFO.img").readBytes())
        assertFalse(File(dir, "BOOTDROID_INFO.img.tmp").exists())
    }

    @Test
    fun `app upgrade with updated asset replaces cleanly and updates sha256`() = runTest {
        val dir = File(tempFolder.root, "bundled_images")
        val metadata = InMemoryMetadataStore()
        val v1Bytes = ByteArray(4096) { 0x10 }
        val v2Bytes = ByteArray(6144) { 0x20 }

        val v1Asset = object : BundledAssetSource {
            override fun exists(): Boolean = true
            override fun declaredLength(): Long = v1Bytes.size.toLong()
            override fun openStream(): InputStream = ByteArrayInputStream(v1Bytes)
        }
        BundledImageManager(dir, v1Asset, metadata, appVersionCode = 14812L).ensureExtracted()

        val v2Asset = object : BundledAssetSource {
            override fun exists(): Boolean = true
            override fun declaredLength(): Long = v2Bytes.size.toLong()
            override fun openStream(): InputStream = ByteArrayInputStream(v2Bytes)
        }
        val upgraded = BundledImageManager(dir, v2Asset, metadata, appVersionCode = 14813L).ensureExtracted()
        assertTrue(upgraded is BundledImageStatus.Ready)
        val ready = upgraded as BundledImageStatus.Ready
        assertTrue(ready.newlyExtracted)
        assertEquals(v2Bytes.size.toLong(), ready.sizeBytes)
        assertEquals(sha256Hex(v2Bytes), ready.sha256)
        assertArrayEquals(v2Bytes, ready.file.readBytes())
        assertFalse(File(dir, "BOOTDROID_INFO.img.bak").exists())
    }
}
