package com.rootdeck.bootdroid.usb.host

import java.io.Closeable

data class BlockDeviceInfo(
    val vendor: String,
    val product: String,
    val revision: String,
    val blockSizeBytes: Int,
    val totalBlocks: Long,
    val maxTransferBytes: Int
) {
    val totalBytes: Long get() = totalBlocks * blockSizeBytes.toLong()
}

sealed class BotTransportException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    class Disconnected(message: String, cause: Throwable? = null) :
        BotTransportException(message, cause)

    class ShortTransfer(message: String) : BotTransportException(message)

    class PhaseError(message: String) : BotTransportException(message)

    class ScsiCheckCondition(
        val senseKey: Int,
        val asc: Int,
        val ascq: Int,
        message: String
    ) : BotTransportException(message)
}

/**
 * Raw USB Bulk-Only Transport pipe abstraction.
 * Real USB hardware uses UsbDeviceConnection.bulkTransfer; JVM unit tests
 * implement this interface directly to simulate short writes, CSW faults, and disconnects.
 */
interface RawBulkTransport : Closeable {
    val maxTransferBytes: Int
    fun bulkOut(data: ByteArray, length: Int, timeoutMs: Int): Int
    fun bulkIn(buffer: ByteArray, length: Int, timeoutMs: Int): Int
    fun resetRecovery()
}

interface ScsiBlockDevice : Closeable {
    fun initialize(): BlockDeviceInfo
    fun readCapacity(): BlockDeviceInfo
    fun readBlocks(startLba: Long, blockCount: Int, dest: ByteArray, destOffset: Int = 0)
    fun writeBlocks(startLba: Long, blockCount: Int, src: ByteArray, srcOffset: Int = 0)
    fun synchronizeCache()
}
