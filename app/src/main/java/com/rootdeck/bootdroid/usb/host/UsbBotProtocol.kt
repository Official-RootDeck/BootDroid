package com.rootdeck.bootdroid.usb.host

import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * USB Mass Storage Bulk-Only Transport (CBW -> Data -> CSW) and SCSI command engine.
 * Enforces API 24-27 <= 16,384-byte bulk transfer limits for Android 8.1 and earlier compatibility.
 */
class UsbBotScsiDevice(
    private val transport: RawBulkTransport,
    private val apiLevel: Int = Build.VERSION.SDK_INT,
    private val lun: Byte = 0
) : ScsiBlockDevice {

    private var nextTag = 1
    private var cachedInfo: BlockDeviceInfo? = null

    val effectiveTransferLimitBytes: Int
        get() {
            val apiCap = if (apiLevel < Build.VERSION_CODES.P) MAX_PRE_API28_TRANSFER_BYTES else MAX_MODERN_TRANSFER_BYTES
            return minOf(transport.maxTransferBytes, apiCap).coerceAtLeast(512)
        }

    override fun initialize(): BlockDeviceInfo {
        val inquiry = executeInquiry()
        waitUntilReady()
        val cap = readCapacityInternal(inquiry)
        cachedInfo = cap
        return cap
    }

    override fun readCapacity(): BlockDeviceInfo {
        val existing = cachedInfo
        return readCapacityInternal(
            InquiryResult(
                vendor = existing?.vendor ?: "USB",
                product = existing?.product ?: "Storage",
                revision = existing?.revision ?: "1.0"
            )
        ).also { cachedInfo = it }
    }

    override fun readBlocks(startLba: Long, blockCount: Int, dest: ByteArray, destOffset: Int) {
        val info = cachedInfo ?: initialize()
        val blockSize = info.blockSizeBytes
        require(blockCount >= 0) { "Negative blockCount" }
        require(startLba >= 0 && startLba + blockCount <= info.totalBlocks) {
            "Read LBA range [$startLba, ${startLba + blockCount}) out of bounds (total=${info.totalBlocks})"
        }
        if (blockCount == 0) return

        val maxBlocksPerCmd = (effectiveTransferLimitBytes / blockSize).coerceAtLeast(1)
        var remaining = blockCount
        var currentLba = startLba
        var outOff = destOffset

        while (remaining > 0) {
            val chunkBlocks = minOf(remaining, maxBlocksPerCmd)
            val byteLen = chunkBlocks * blockSize
            val chunkBuf = ByteArray(byteLen)
            val cdb = if (currentLba + chunkBlocks > 0xFFFFFFFFL || chunkBlocks > 0xFFFF) {
                buildRead16Cdb(currentLba, chunkBlocks)
            } else {
                buildRead10Cdb(currentLba, chunkBlocks)
            }
            executeScsiCommandWithSense(
                cdb = cdb,
                dataOut = null,
                dataIn = chunkBuf,
                expectedDataLen = byteLen
            )
            System.arraycopy(chunkBuf, 0, dest, outOff, byteLen)
            remaining -= chunkBlocks
            currentLba += chunkBlocks
            outOff += byteLen
        }
    }

    override fun writeBlocks(startLba: Long, blockCount: Int, src: ByteArray, srcOffset: Int) {
        val info = cachedInfo ?: initialize()
        val blockSize = info.blockSizeBytes
        require(blockCount >= 0) { "Negative blockCount" }
        require(startLba >= 0 && startLba + blockCount <= info.totalBlocks) {
            "Write LBA range [$startLba, ${startLba + blockCount}) out of bounds (total=${info.totalBlocks})"
        }
        if (blockCount == 0) return

        val maxBlocksPerCmd = (effectiveTransferLimitBytes / blockSize).coerceAtLeast(1)
        var remaining = blockCount
        var currentLba = startLba
        var inOff = srcOffset

        while (remaining > 0) {
            val chunkBlocks = minOf(remaining, maxBlocksPerCmd)
            val byteLen = chunkBlocks * blockSize
            val chunkBuf = src.copyOfRange(inOff, inOff + byteLen)
            val cdb = if (currentLba + chunkBlocks > 0xFFFFFFFFL || chunkBlocks > 0xFFFF) {
                buildWrite16Cdb(currentLba, chunkBlocks)
            } else {
                buildWrite10Cdb(currentLba, chunkBlocks)
            }
            executeScsiCommandWithSense(
                cdb = cdb,
                dataOut = chunkBuf,
                dataIn = null,
                expectedDataLen = byteLen
            )
            remaining -= chunkBlocks
            currentLba += chunkBlocks
            inOff += byteLen
        }
    }

    override fun synchronizeCache() {
        val cdb = ByteArray(10)
        cdb[0] = SCSI_SYNCHRONIZE_CACHE_10
        executeScsiCommandWithSense(
            cdb = cdb,
            dataOut = null,
            dataIn = null,
            expectedDataLen = 0
        )
    }

    override fun close() {
        transport.close()
    }

    private data class InquiryResult(
        val vendor: String,
        val product: String,
        val revision: String
    )

    private fun executeInquiry(): InquiryResult {
        val cdb = ByteArray(6)
        cdb[0] = SCSI_INQUIRY
        cdb[4] = 36
        val resp = ByteArray(36)
        executeScsiCommandWithSense(cdb = cdb, dataOut = null, dataIn = resp, expectedDataLen = 36)
        val vendor = String(resp, 8, 8, Charsets.US_ASCII).trim().ifBlank { "USB" }
        val product = String(resp, 16, 16, Charsets.US_ASCII).trim().ifBlank { "Mass Storage" }
        val rev = String(resp, 32, 4, Charsets.US_ASCII).trim().ifBlank { "1.0" }
        return InquiryResult(vendor, product, rev)
    }

    private fun waitUntilReady() {
        val cdb = ByteArray(6)
        cdb[0] = SCSI_TEST_UNIT_READY
        var lastError: BotTransportException? = null
        repeat(6) { attempt ->
            try {
                executeScsiCommandWithSense(cdb = cdb, dataOut = null, dataIn = null, expectedDataLen = 0)
                return
            } catch (e: BotTransportException.ScsiCheckCondition) {
                lastError = e
                // Unit Attention (0x06) or Becoming Ready (0x02 / ASC 0x04) warrants brief retry
                if (e.senseKey != 0x06 && e.senseKey != 0x02) throw e
                if (attempt < 5) Thread.sleep(250)
            }
        }
        throw lastError ?: BotTransportException.ShortTransfer("USB storage unit not ready")
    }

    private fun readCapacityInternal(inquiry: InquiryResult): BlockDeviceInfo {
        val cdb10 = ByteArray(10)
        cdb10[0] = SCSI_READ_CAPACITY_10
        val resp10 = ByteArray(8)
        executeScsiCommandWithSense(cdb = cdb10, dataOut = null, dataIn = resp10, expectedDataLen = 8)
        val bb10 = ByteBuffer.wrap(resp10).order(ByteOrder.BIG_ENDIAN)
        val lastLba10 = bb10.int.toLong() and 0xFFFFFFFFL
        val blockSize10 = bb10.int

        return if (lastLba10 == 0xFFFFFFFFL) {
            val cdb16 = ByteArray(16)
            cdb16[0] = SCSI_SERVICE_ACTION_IN_16
            cdb16[1] = 0x10 // READ CAPACITY(16)
            cdb16[13] = 32
            val resp16 = ByteArray(32)
            executeScsiCommandWithSense(cdb = cdb16, dataOut = null, dataIn = resp16, expectedDataLen = 32)
            val bb16 = ByteBuffer.wrap(resp16).order(ByteOrder.BIG_ENDIAN)
            val lastLba16 = bb16.long
            val blockSize16 = bb16.int
            BlockDeviceInfo(
                vendor = inquiry.vendor,
                product = inquiry.product,
                revision = inquiry.revision,
                blockSizeBytes = blockSize16.coerceAtLeast(512),
                totalBlocks = (lastLba16 + 1L).coerceAtLeast(0L),
                maxTransferBytes = effectiveTransferLimitBytes
            )
        } else {
            BlockDeviceInfo(
                vendor = inquiry.vendor,
                product = inquiry.product,
                revision = inquiry.revision,
                blockSizeBytes = blockSize10.coerceAtLeast(512),
                totalBlocks = (lastLba10 + 1L).coerceAtLeast(0L),
                maxTransferBytes = effectiveTransferLimitBytes
            )
        }
    }

    private fun executeScsiCommandWithSense(
        cdb: ByteArray,
        dataOut: ByteArray?,
        dataIn: ByteArray?,
        expectedDataLen: Int
    ) {
        val status = sendBotCommand(cdb, dataOut, dataIn, expectedDataLen)
        when (status) {
            CSW_STATUS_PASSED -> return
            CSW_STATUS_PHASE_ERROR -> {
                transport.resetRecovery()
                throw BotTransportException.PhaseError("USB BOT phase error (status=0x02); bus reset issued")
            }
            CSW_STATUS_FAILED -> {
                if (cdb[0] == SCSI_REQUEST_SENSE) {
                    throw BotTransportException.ScsiCheckCondition(0xFF, 0, 0, "REQUEST SENSE failed")
                }
                val sense = requestSense()
                throw BotTransportException.ScsiCheckCondition(
                    senseKey = sense.first,
                    asc = sense.second,
                    ascq = sense.third,
                    message = "SCSI Check Condition (SK=0x%02X, ASC=0x%02X, ASCQ=0x%02X)".format(
                        sense.first,
                        sense.second,
                        sense.third
                    )
                )
            }
            else -> {
                transport.resetRecovery()
                throw BotTransportException.PhaseError("Unexpected CSW status byte: $status")
            }
        }
    }

    private fun requestSense(): Triple<Int, Int, Int> {
        val cdb = ByteArray(6)
        cdb[0] = SCSI_REQUEST_SENSE
        cdb[4] = 18
        val buf = ByteArray(18)
        val status = sendBotCommand(cdb, dataOut = null, dataIn = buf, expectedDataLen = 18)
        if (status != CSW_STATUS_PASSED) return Triple(0xFF, 0, 0)
        val senseKey = buf[2].toInt() and 0x0F
        val asc = buf[12].toInt() and 0xFF
        val ascq = buf[13].toInt() and 0xFF
        return Triple(senseKey, asc, ascq)
    }

    private fun sendBotCommand(
        cdb: ByteArray,
        dataOut: ByteArray?,
        dataIn: ByteArray?,
        expectedDataLen: Int
    ): Int {
        val tag = nextTag++
        val isDataIn = dataIn != null
        val cbw = ByteArray(31)
        val bb = ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, CBW_SIGNATURE)
        bb.putInt(4, tag)
        bb.putInt(8, expectedDataLen)
        cbw[12] = if (isDataIn && expectedDataLen > 0) 0x80.toByte() else 0x00
        cbw[13] = lun
        cbw[14] = cdb.size.toByte()
        System.arraycopy(cdb, 0, cbw, 15, minOf(cdb.size, 16))

        val cbwSent = transport.bulkOut(cbw, 31, TIMEOUT_MS)
        if (cbwSent < 0) {
            throw BotTransportException.Disconnected("USB device disconnected or bulk OUT failed while sending CBW")
        }
        if (cbwSent != 31) {
            throw BotTransportException.ShortTransfer("Short CBW transfer ($cbwSent/31 bytes)")
        }

        if (expectedDataLen > 0) {
            if (dataOut != null) {
                var offset = 0
                while (offset < expectedDataLen) {
                    val chunk = minOf(effectiveTransferLimitBytes, expectedDataLen - offset)
                    val slice = if (offset == 0 && chunk == dataOut.size) {
                        dataOut
                    } else {
                        dataOut.copyOfRange(offset, offset + chunk)
                    }
                    val sent = transport.bulkOut(slice, chunk, TIMEOUT_MS)
                    if (sent < 0) {
                        throw BotTransportException.Disconnected("USB write interrupted or device disconnected")
                    }
                    if (sent != chunk) {
                        throw BotTransportException.ShortTransfer("Short USB bulk OUT write ($sent/$chunk bytes)")
                    }
                    offset += sent
                }
            } else if (dataIn != null) {
                var offset = 0
                while (offset < expectedDataLen) {
                    val chunk = minOf(effectiveTransferLimitBytes, expectedDataLen - offset)
                    val tmp = ByteArray(chunk)
                    val received = transport.bulkIn(tmp, chunk, TIMEOUT_MS)
                    if (received < 0) {
                        throw BotTransportException.Disconnected("USB read interrupted or device disconnected")
                    }
                    if (received == 0) {
                        throw BotTransportException.ShortTransfer("Zero-byte USB bulk IN response")
                    }
                    System.arraycopy(tmp, 0, dataIn, offset, minOf(received, chunk))
                    offset += received
                    if (received < chunk) break // Device sent fewer bytes (check CSW residue)
                }
            }
        }

        val csw = ByteArray(13)
        val cswRead = transport.bulkIn(csw, 13, TIMEOUT_MS)
        if (cswRead < 0) {
            throw BotTransportException.Disconnected("USB device disconnected before CSW status")
        }
        if (cswRead != 13) {
            transport.resetRecovery()
            throw BotTransportException.ShortTransfer("Incomplete CSW response ($cswRead/13 bytes)")
        }

        val cswBb = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        val cswSig = cswBb.getInt(0)
        val cswTag = cswBb.getInt(4)
        val residue = cswBb.getInt(8)
        val cswStatus = csw[12].toInt() and 0xFF

        if (cswSig != CSW_SIGNATURE || cswTag != tag) {
            transport.resetRecovery()
            throw BotTransportException.PhaseError("Invalid CSW signature/tag (sig=0x%08X, tag=%d expected=%d)".format(cswSig, cswTag, tag))
        }

        if (cswStatus == CSW_STATUS_PASSED && dataOut != null && residue > 0) {
            throw BotTransportException.ShortTransfer("Device reported non-zero write residue ($residue bytes unwritten)")
        }

        return cswStatus
    }

    private fun buildRead10Cdb(lba: Long, blocks: Int): ByteArray = ByteArray(10).apply {
        val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
        this[0] = SCSI_READ_10
        bb.putInt(2, lba.toInt())
        bb.putShort(7, blocks.toShort())
    }

    private fun buildWrite10Cdb(lba: Long, blocks: Int): ByteArray = ByteArray(10).apply {
        val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
        this[0] = SCSI_WRITE_10
        bb.putInt(2, lba.toInt())
        bb.putShort(7, blocks.toShort())
    }

    private fun buildRead16Cdb(lba: Long, blocks: Int): ByteArray = ByteArray(16).apply {
        val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
        this[0] = SCSI_READ_16
        bb.putLong(2, lba)
        bb.putInt(10, blocks)
    }

    private fun buildWrite16Cdb(lba: Long, blocks: Int): ByteArray = ByteArray(16).apply {
        val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
        this[0] = SCSI_WRITE_16
        bb.putLong(2, lba)
        bb.putInt(10, blocks)
    }

    companion object {
        const val MAX_PRE_API28_TRANSFER_BYTES = 16_384
        const val MAX_MODERN_TRANSFER_BYTES = 65_536
        private const val TIMEOUT_MS = 10_000

        private const val CBW_SIGNATURE = 0x43425355
        private const val CSW_SIGNATURE = 0x53425355

        private const val CSW_STATUS_PASSED = 0x00
        private const val CSW_STATUS_FAILED = 0x01
        private const val CSW_STATUS_PHASE_ERROR = 0x02

        private const val SCSI_TEST_UNIT_READY: Byte = 0x00
        private const val SCSI_REQUEST_SENSE: Byte = 0x03
        private const val SCSI_INQUIRY: Byte = 0x12
        private const val SCSI_READ_CAPACITY_10: Byte = 0x25
        private const val SCSI_READ_10: Byte = 0x28
        private const val SCSI_WRITE_10: Byte = 0x2A
        private const val SCSI_SYNCHRONIZE_CACHE_10: Byte = 0x35
        private const val SCSI_READ_16: Byte = 0x88.toByte()
        private const val SCSI_WRITE_16: Byte = 0x8A.toByte()
        private const val SCSI_SERVICE_ACTION_IN_16: Byte = 0x9E.toByte()
    }
}
