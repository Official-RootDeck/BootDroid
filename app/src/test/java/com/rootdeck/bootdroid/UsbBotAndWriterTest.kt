package com.rootdeck.bootdroid

import com.rootdeck.bootdroid.usb.host.BotTransportException
import com.rootdeck.bootdroid.usb.host.RawBulkTransport
import com.rootdeck.bootdroid.usb.host.RawImageSource
import com.rootdeck.bootdroid.usb.host.RawImageWriter
import com.rootdeck.bootdroid.usb.host.UsbBotScsiDevice
import com.rootdeck.bootdroid.usb.host.VerificationStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

class UsbBotAndWriterTest {

    @Test
    fun `BOT enforces 16384 byte max chunk on Android 8_1 API 27`() {
        val backing = ByteArray(1024 * 512)
        val transport = FakeBotBulkTransport(backing = backing, maxTransfer = 65_536)
        val dev = UsbBotScsiDevice(transport = transport, apiLevel = 27)

        assertEquals(16_384, dev.effectiveTransferLimitBytes)
        val info = dev.initialize()
        assertEquals(1024L, info.totalBlocks)
        assertEquals(512, info.blockSizeBytes)

        val payload = ByteArray(40 * 512) { (it % 251).toByte() }
        dev.writeBlocks(0L, 40, payload, 0)
        assertTrue(transport.recordedBulkOutSizes.all { it <= 16_384 })

        val readBack = ByteArray(40 * 512)
        dev.readBlocks(0L, 40, readBack, 0)
        assertArrayEquals(payload, readBack)
        assertTrue(transport.recordedBulkInSizes.all { it <= 16_384 })
    }

    @Test
    fun `BOT issues READ CAPACITY 16 when READ CAPACITY 10 returns 0xFFFFFFFF sentinel`() {
        val transport = FakeBotBulkTransport(
            backing = ByteArray(512 * 16),
            simulateOver2TiB = true
        )
        val dev = UsbBotScsiDevice(transport = transport, apiLevel = 33)
        val info = dev.initialize()
        assertEquals(0x1_0000_0000L + 1L, info.totalBlocks)
    }

    @Test
    fun `BOT triggers reset recovery on CSW phase error`() {
        val transport = FakeBotBulkTransport(backing = ByteArray(512 * 32))
        transport.injectPhaseErrorOnNextCommand = true
        val dev = UsbBotScsiDevice(transport = transport, apiLevel = 33)

        var threwPhaseError = false
        try {
            dev.initialize()
        } catch (_: BotTransportException.PhaseError) {
            threwPhaseError = true
        }
        assertTrue(threwPhaseError)
        assertEquals(1, transport.resetRecoveryCount)
    }

    @Test
    fun `BOT issues REQUEST SENSE on SCSI Check Condition`() {
        val transport = FakeBotBulkTransport(backing = ByteArray(512 * 32))
        transport.injectCheckConditionOnNextWrite = true
        val dev = UsbBotScsiDevice(transport = transport, apiLevel = 33)
        dev.initialize()

        var thrown: BotTransportException.ScsiCheckCondition? = null
        try {
            dev.writeBlocks(0L, 1, ByteArray(512), 0)
        } catch (e: BotTransportException.ScsiCheckCondition) {
            thrown = e
        }
        assertEquals(0x07, thrown?.senseKey) // Data Protect (write-protected)
        assertEquals(0x27, thrown?.asc)
    }

    @Test
    fun `RawImageWriter writes full image flushes cache and verifies SHA-256 readback`() = runTest {
        val imageBytes = ByteArray(96 * 1024) { (it * 7 + 3).toByte() }
        val expectedSha = sha256Hex(imageBytes)

        val backing = ByteArray(256 * 1024)
        val transport = FakeBotBulkTransport(backing = backing)
        val scsi = UsbBotScsiDevice(transport = transport, apiLevel = 27)
        val writer = RawImageWriter()

        val source = InMemoryImageSource("kali-boot.img", imageBytes, imageBytes.size.toLong())
        val summary = writer.writeImage(
            source = source,
            device = scsi,
            targetLabel = "SanDisk USB",
            verifyReadback = true,
            isCancelled = { false },
            onProgress = {}
        )

        assertTrue(summary.success)
        assertFalse(summary.cancelled)
        assertEquals(VerificationStatus.VERIFIED, summary.verificationStatus)
        assertEquals(expectedSha, summary.sourceSha256)
        assertEquals(expectedSha, summary.readbackSha256)
        assertTrue(transport.syncCacheCalled)
        assertArrayEquals(imageBytes, backing.copyOfRange(0, imageBytes.size))
    }

    @Test
    fun `RawImageWriter detects readback SHA-256 mismatch`() = runTest {
        val imageBytes = ByteArray(32 * 1024) { 0x5A }
        val backing = ByteArray(128 * 1024)
        val transport = FakeBotBulkTransport(backing = backing, corruptFirstReadByte = true)
        val scsi = UsbBotScsiDevice(transport = transport, apiLevel = 33)
        val writer = RawImageWriter()

        val summary = writer.writeImage(
            source = InMemoryImageSource("test.img", imageBytes, imageBytes.size.toLong()),
            device = scsi,
            targetLabel = "Corrupt Drive",
            verifyReadback = true,
            isCancelled = { false },
            onProgress = {}
        )

        assertFalse(summary.success)
        assertEquals(VerificationStatus.MISMATCH, summary.verificationStatus)
    }

    @Test
    fun `RawImageWriter rejects oversized image and handles unknown size stream and cancellation`() = runTest {
        val backing = ByteArray(32 * 1024) // 32 KiB target
        val transport = FakeBotBulkTransport(backing = backing)
        val scsi = UsbBotScsiDevice(transport = transport, apiLevel = 33)
        val writer = RawImageWriter()

        val tooBig = writer.writeImage(
            source = InMemoryImageSource("huge.img", ByteArray(64 * 1024), 64L * 1024L),
            device = scsi,
            targetLabel = "Small USB",
            verifyReadback = false,
            isCancelled = { false },
            onProgress = {}
        )
        assertFalse(tooBig.success)
        assertTrue(tooBig.errorMessage?.contains("exceeds USB target capacity") == true)

        // Unknown size (knownSizeBytes = null) succeeds when stream fits
        val streamBytes = ByteArray(16 * 1024) { 0x33 }
        val unknownOk = writer.writeImage(
            source = InMemoryImageSource("stream.img", streamBytes, null),
            device = UsbBotScsiDevice(FakeBotBulkTransport(ByteArray(32 * 1024)), apiLevel = 33),
            targetLabel = "Target",
            verifyReadback = false,
            isCancelled = { false },
            onProgress = {}
        )
        assertTrue(unknownOk.success)
        assertEquals(16L * 1024L, unknownOk.bytesWritten)

        // Cancellation mid-stream (128 KiB image in 16 KiB chunks -> cancels after chunk 1)
        val cancelFlag = AtomicBoolean(false)
        val cancelRes = writer.writeImage(
            source = InMemoryImageSource("cancel.img", ByteArray(128 * 1024), 128L * 1024L),
            device = UsbBotScsiDevice(FakeBotBulkTransport(ByteArray(256 * 1024)), apiLevel = 27),
            targetLabel = "Target",
            verifyReadback = false,
            isCancelled = { cancelFlag.get() },
            onProgress = { progress ->
                if (progress.bytesWritten > 0) cancelFlag.set(true)
            }
        )
        assertFalse(cancelRes.success)
        assertTrue(cancelRes.cancelled)
    }

    private class InMemoryImageSource(
        override val displayName: String,
        private val bytes: ByteArray,
        override val knownSizeBytes: Long?
    ) : RawImageSource {
        override fun openInputStream(): InputStream = ByteArrayInputStream(bytes)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * Simulated USB Mass Storage Bulk-Only Transport state machine (CBW -> Data -> CSW)
     * backed by an in-memory block array.
     */
    private class FakeBotBulkTransport(
        private val backing: ByteArray,
        private val maxTransfer: Int = 65_536,
        private val simulateOver2TiB: Boolean = false,
        private val corruptFirstReadByte: Boolean = false
    ) : RawBulkTransport {

        override val maxTransferBytes: Int = maxTransfer
        val recordedBulkOutSizes = mutableListOf<Int>()
        val recordedBulkInSizes = mutableListOf<Int>()
        var resetRecoveryCount = 0
        var syncCacheCalled = false
        var injectPhaseErrorOnNextCommand = false
        var injectCheckConditionOnNextWrite = false

        private val sectorSize = 512
        private var currentTag = 0
        private var currentOpcode: Int = 0
        private var currentLba: Long = 0
        private var expectedDataLen: Int = 0
        private var pendingDataOut: ByteArray? = null
        private var dataOutWritten = 0
        private var pendingDataIn: ByteArray? = null
        private var dataInOffset = 0
        private var nextStatus = 0x00

        override fun bulkOut(data: ByteArray, length: Int, timeoutMs: Int): Int {
            recordedBulkOutSizes += length
            if (pendingDataOut != null && dataOutWritten < expectedDataLen) {
                val target = pendingDataOut!!
                val copyLen = minOf(length, expectedDataLen - dataOutWritten)
                System.arraycopy(data, 0, target, dataOutWritten, copyLen)
                dataOutWritten += copyLen
                if (dataOutWritten == expectedDataLen) {
                    if (injectCheckConditionOnNextWrite) {
                        injectCheckConditionOnNextWrite = false
                        nextStatus = 0x01
                    } else {
                        val byteOffset = (currentLba * sectorSize).toInt()
                        System.arraycopy(target, 0, backing, byteOffset, expectedDataLen)
                        nextStatus = 0x00
                    }
                    pendingDataOut = null
                }
                return length
            }

            // Parse CBW (31 bytes)
            val bb = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN)
            currentTag = bb.getInt(4)
            expectedDataLen = bb.getInt(8)
            val cdb = data.copyOfRange(15, 31)
            currentOpcode = cdb[0].toInt() and 0xFF
            pendingDataIn = null
            pendingDataOut = null
            dataInOffset = 0
            dataOutWritten = 0
            nextStatus = 0x00

            if (injectPhaseErrorOnNextCommand) {
                injectPhaseErrorOnNextCommand = false
                nextStatus = 0x02
                return length
            }

            when (currentOpcode) {
                0x12 -> { // INQUIRY
                    val resp = ByteArray(36)
                    "BOOTDROID".take(8).toByteArray().copyInto(resp, 8)
                    "TEST USB".toByteArray().copyInto(resp, 16)
                    "1.0 ".toByteArray().copyInto(resp, 32)
                    pendingDataIn = resp
                }
                0x00 -> Unit // TEST UNIT READY
                0x25 -> { // READ CAPACITY(10)
                    val resp = ByteArray(8)
                    val rbb = ByteBuffer.wrap(resp).order(ByteOrder.BIG_ENDIAN)
                    val lastLba = if (simulateOver2TiB) -1 else (backing.size / sectorSize) - 1
                    rbb.putInt(lastLba)
                    rbb.putInt(sectorSize)
                    pendingDataIn = resp
                }
                0x9E -> { // READ CAPACITY(16)
                    val resp = ByteArray(32)
                    val rbb = ByteBuffer.wrap(resp).order(ByteOrder.BIG_ENDIAN)
                    rbb.putLong(0x1_0000_0000L)
                    rbb.putInt(sectorSize)
                    pendingDataIn = resp
                }
                0x28 -> { // READ(10)
                    val lba = ByteBuffer.wrap(cdb, 2, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
                    val slice = backing.copyOfRange((lba * sectorSize).toInt(), (lba * sectorSize).toInt() + expectedDataLen)
                    if (corruptFirstReadByte && slice.isNotEmpty()) {
                        slice[0] = (slice[0].toInt() xor 0xFF).toByte()
                    }
                    pendingDataIn = slice
                }
                0x2A -> { // WRITE(10)
                    currentLba = ByteBuffer.wrap(cdb, 2, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
                    pendingDataOut = ByteArray(expectedDataLen)
                }
                0x35 -> { // SYNCHRONIZE CACHE
                    syncCacheCalled = true
                }
                0x03 -> { // REQUEST SENSE
                    val resp = ByteArray(18)
                    resp[0] = 0x70
                    resp[2] = 0x07 // Data Protect
                    resp[12] = 0x27 // Write Protected
                    pendingDataIn = resp
                }
            }
            return length
        }

        override fun bulkIn(buffer: ByteArray, length: Int, timeoutMs: Int): Int {
            recordedBulkInSizes += length
            val dataSrc = pendingDataIn
            if (dataSrc != null && dataInOffset < dataSrc.size) {
                val n = minOf(length, dataSrc.size - dataInOffset)
                System.arraycopy(dataSrc, dataInOffset, buffer, 0, n)
                dataInOffset += n
                return n
            }

            // Return 13-byte CSW
            val csw = ByteBuffer.wrap(buffer, 0, 13).order(ByteOrder.LITTLE_ENDIAN)
            csw.putInt(0, 0x53425355)
            csw.putInt(4, currentTag)
            csw.putInt(8, 0)
            buffer[12] = nextStatus.toByte()
            return 13
        }

        override fun resetRecovery() {
            resetRecoveryCount++
        }

        override fun close() = Unit
    }
}
