package com.rootdeck.bootdroid.disk.inspector

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class PartitionSchemeType(val label: String) {
    NONE("Unpartitioned / Raw"),
    MBR("DOS / MBR"),
    GPT("GUID Partition Table (GPT)"),
    ISO9660("ISO9660 Optical"),
    ISO_HYBRID_MBR("ISO9660 + MBR Hybrid"),
    ISO_HYBRID_GPT("ISO9660 + GPT Hybrid"),
    UDF("UDF Optical"),
    UNKNOWN("Unknown")
}

enum class FilesystemType(val label: String) {
    FAT12("FAT12"),
    FAT16("FAT16"),
    FAT32("FAT32"),
    EXFAT("exFAT"),
    NTFS("NTFS"),
    EXT2("ext2"),
    EXT3("ext3"),
    EXT4("ext4"),
    ISO9660("ISO9660"),
    UDF("UDF"),
    UNFORMATTED("Unformatted / Zeroed"),
    UNKNOWN("Unknown")
}

enum class BootCompatibilityStatus(val label: String) {
    BIOS_ONLY("BIOS Boot Indicators"),
    UEFI_ONLY("UEFI Boot Indicators"),
    BIOS_AND_UEFI("BIOS & UEFI Boot Indicators"),
    DATA_ONLY("Data Only (Not Bootable)"),
    UNSUPPORTED_WINDOWS_RAW("Windows Setup ISO (Raw Write Unsupported)"),
    UNKNOWN("Unknown Compatibility")
}

data class InspectedPartition(
    val partitionNumber: Int,
    val startSector: Long,
    val endSector: Long,
    val sizeBytes: Long,
    val partitionType: String,
    val filesystem: FilesystemType,
    val volumeLabel: String,
    val bootableFlag: Boolean,
    val isLogical: Boolean = false,
    val isEfiSystem: Boolean = false,
    val hasUefiFallbackBinary: Boolean = false,
    val notes: String = ""
)

data class ImageInspectionReport(
    val displayName: String,
    val totalSizeBytes: Long,
    val sectorSize: Int,
    val partitionScheme: PartitionSchemeType,
    val hasMbrSignature: Boolean,
    val hasProtectiveMbr: Boolean,
    val gptHeaderValid: Boolean?,
    val gptEntriesCrcValid: Boolean?,
    val hasBackupGptHeader: Boolean?,
    val hasIso9660: Boolean,
    val isoVolumeLabel: String?,
    val hasElToritoBootRecord: Boolean,
    val hasUdf: Boolean,
    val isHybridIso: Boolean,
    val isWindowsSetupIso: Boolean,
    val bootloaderIndicators: List<String>,
    val bootCompatibility: BootCompatibilityStatus,
    val rawUsbWriteSupported: Boolean,
    val rawUsbWriteNote: String,
    val partitions: List<InspectedPartition>,
    val rootFilesystem: FilesystemType?,
    val rootVolumeLabel: String?,
    val sha256: String? = null
) {
    fun summaryFilesystem(): String {
        val partFs = partitions.map { it.filesystem.label }.distinct()
        return when {
            partFs.isNotEmpty() -> partFs.joinToString(", ")
            rootFilesystem != null -> rootFilesystem.label
            hasIso9660 -> "ISO9660"
            hasUdf -> "UDF"
            else -> "Unformatted / Raw"
        }
    }
}

interface RandomAccessByteSource : Closeable {
    val sizeBytes: Long
    fun readAt(offset: Long, length: Int): ByteArray
}

class FileByteSource(private val file: File) : RandomAccessByteSource {
    private val raf = RandomAccessFile(file, "r")
    override val sizeBytes: Long = raf.length()

    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= sizeBytes || length <= 0) return ByteArray(0)
        val toRead = minOf(length.toLong(), sizeBytes - offset).toInt()
        val buf = ByteArray(toRead)
        raf.seek(offset)
        var total = 0
        while (total < toRead) {
            val r = raf.read(buf, total, toRead - total)
            if (r <= 0) break
            total += r
        }
        return if (total == toRead) buf else buf.copyOf(total)
    }

    override fun close() {
        raf.close()
    }
}

internal fun ByteArray.leUInt16(offset: Int): Int {
    if (offset + 2 > size) return 0
    return (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)
}

internal fun ByteArray.leUInt32(offset: Int): Long {
    if (offset + 4 > size) return 0L
    return ((this[offset].toLong() and 0xFF) or
        ((this[offset + 1].toLong() and 0xFF) shl 8) or
        ((this[offset + 2].toLong() and 0xFF) shl 16) or
        ((this[offset + 3].toLong() and 0xFF) shl 24))
}

internal fun ByteArray.leInt64(offset: Int): Long {
    if (offset + 8 > size) return 0L
    return ByteBuffer.wrap(this, offset, 8).order(ByteOrder.LITTLE_ENDIAN).long
}
