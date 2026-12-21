package com.rootdeck.bootdroid.disk.creator

import com.rootdeck.bootdroid.disk.inspector.ImageInspector
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32

/**
 * Pure-Kotlin MBR (including EBR logical partitions) and GPT partition-table builder.
 * Uses 1 MiB alignment by default and generates IEEE CRC32-verified primary + backup GPT headers.
 */
object PartitionTableWriter {

    private const val ONE_MIB = 1024L * 1024L
    private const val GPT_ENTRY_SIZE = 128
    private const val GPT_ENTRY_COUNT = 128

    fun computeAllocations(
        totalBytes: Long,
        sectorSize: Int,
        scheme: PartitionTableScheme,
        specs: List<PartitionSpec>
    ): List<AllocatedPartition> {
        if (scheme == PartitionTableScheme.NONE || specs.isEmpty()) return emptyList()
        require(sectorSize == 512 || sectorSize == 4096) { "Sector size must be 512 or 4096" }

        val totalSectors = totalBytes / sectorSize.toLong()
        val alignSectors = (ONE_MIB / sectorSize.toLong()).coerceAtLeast(1L)
        val gptReserveSectors = if (scheme == PartitionTableScheme.GPT) {
            1L + 1L + ((GPT_ENTRY_COUNT * GPT_ENTRY_SIZE + sectorSize - 1) / sectorSize).toLong()
        } else 0L

        val firstUsableLba = maxOf(alignSectors, gptReserveSectors)
        val lastUsableLba = if (scheme == PartitionTableScheme.GPT) {
            totalSectors - 1L - ((GPT_ENTRY_COUNT * GPT_ENTRY_SIZE + sectorSize - 1) / sectorSize).toLong() - 1L
        } else {
            totalSectors - 1L
        }

        require(lastUsableLba > firstUsableLba) { "Disk capacity is too small for $scheme partition headers" }

        if (scheme == PartitionTableScheme.MBR) {
            // MBR uses 32-bit LBA fields -> max 2 TiB on 512B sectors
            require(totalSectors <= 0xFFFFFFFFL) { "MBR supports at most 2 TiB on 512-byte sectors; use GPT instead" }
        }

        val allocations = mutableListOf<AllocatedPartition>()
        var cursorLba = alignUp(firstUsableLba, alignSectors)
        val useExtendedMbr = scheme == PartitionTableScheme.MBR && specs.size > 4

        specs.forEachIndexed { idx, spec ->
            val isLogical = useExtendedMbr && idx >= 3
            if (isLogical) {
                // Leave 1 MiB space ahead of each logical partition for its EBR sector
                cursorLba = alignUp(cursorLba + alignSectors, alignSectors)
            } else {
                cursorLba = alignUp(cursorLba, alignSectors)
            }
            val requestedSectors = (spec.sizeMiB * ONE_MIB) / sectorSize.toLong()
            require(requestedSectors > 0L) { "Partition ${idx + 1} size must be > 0 MiB" }
            val endLba = cursorLba + requestedSectors - 1L
            require(endLba <= lastUsableLba) {
                "Partition ${idx + 1} exceeds available disk capacity (${totalBytes / ONE_MIB} MiB)"
            }
            allocations += AllocatedPartition(
                partitionNumber = idx + 1,
                spec = spec,
                startLba = cursorLba,
                sectorCount = requestedSectors,
                isLogical = isLogical
            )
            cursorLba = endLba + 1L
        }
        return allocations
    }

    fun writePartitionTable(
        raf: RandomAccessFile,
        totalBytes: Long,
        sectorSize: Int,
        scheme: PartitionTableScheme,
        allocations: List<AllocatedPartition>
    ) {
        when (scheme) {
            PartitionTableScheme.NONE -> Unit
            PartitionTableScheme.MBR -> writeMbr(raf, sectorSize, allocations)
            PartitionTableScheme.GPT -> writeGpt(raf, totalBytes, sectorSize, allocations)
        }
    }

    private fun writeMbr(
        raf: RandomAccessFile,
        sectorSize: Int,
        allocations: List<AllocatedPartition>
    ) {
        val mbr = ByteArray(512)
        // Windows/Linux unique disk signature at 440..443
        val diskId = (System.currentTimeMillis() and 0xFFFFFFFFL).toInt()
        ByteBuffer.wrap(mbr, 440, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(diskId)

        val primary = allocations.filter { !it.isLogical }
        val logical = allocations.filter { it.isLogical }

        primary.take(4).forEachIndexed { idx, part ->
            writeMbrEntry(
                buf = mbr,
                offset = 446 + idx * 16,
                bootable = part.spec.bootable,
                typeByte = mbrPartitionType(part.spec),
                startLba = part.startLba,
                sectorCount = part.sectorCount
            )
        }

        if (logical.isNotEmpty()) {
            val alignSectors = (ONE_MIB / sectorSize.toLong()).coerceAtLeast(1L)
            val extStartLba = logical.first().startLba - alignSectors
            val extEndLba = logical.last().endLba
            val extSectors = (extEndLba - extStartLba + 1L).coerceAtLeast(1L)

            // Primary slot 4 (index 3) holds Extended partition (0x05)
            writeMbrEntry(
                buf = mbr,
                offset = 446 + 3 * 16,
                bootable = false,
                typeByte = 0x05,
                startLba = extStartLba,
                sectorCount = extSectors
            )

            // Write EBR chain
            logical.forEachIndexed { lIdx, part ->
                val ebrLba = part.startLba - alignSectors
                val ebr = ByteArray(512)
                // Entry 0: relative to this EBR LBA
                writeMbrEntry(
                    buf = ebr,
                    offset = 446,
                    bootable = part.spec.bootable,
                    typeByte = mbrPartitionType(part.spec),
                    startLba = part.startLba - ebrLba,
                    sectorCount = part.sectorCount
                )
                // Entry 1: relative to Extended container start LBA
                if (lIdx + 1 < logical.size) {
                    val nextPart = logical[lIdx + 1]
                    val nextEbrLba = nextPart.startLba - alignSectors
                    val nextSpan = nextPart.endLba - nextEbrLba + 1L
                    writeMbrEntry(
                        buf = ebr,
                        offset = 446 + 16,
                        bootable = false,
                        typeByte = 0x05,
                        startLba = nextEbrLba - extStartLba,
                        sectorCount = nextSpan
                    )
                }
                ebr[510] = 0x55
                ebr[511] = 0xAA.toByte()
                raf.seek(ebrLba * sectorSize.toLong())
                raf.write(ebr)
            }
        }

        mbr[510] = 0x55
        mbr[511] = 0xAA.toByte()
        raf.seek(0L)
        raf.write(mbr)
    }

    private fun writeGpt(
        raf: RandomAccessFile,
        totalBytes: Long,
        sectorSize: Int,
        allocations: List<AllocatedPartition>
    ) {
        val totalSectors = totalBytes / sectorSize.toLong()
        val entryTableSectors = ((GPT_ENTRY_COUNT * GPT_ENTRY_SIZE + sectorSize - 1) / sectorSize).toLong()
        val firstUsableLba = 2L + entryTableSectors
        val backupEntryStartLba = totalSectors - 1L - entryTableSectors
        val lastUsableLba = backupEntryStartLba - 1L
        val backupHeaderLba = totalSectors - 1L

        // 1. Protective MBR at LBA 0
        val pmbr = ByteArray(512)
        val pmbrSectors = minOf(totalSectors - 1L, 0xFFFFFFFFL)
        writeMbrEntry(
            buf = pmbr,
            offset = 446,
            bootable = false,
            typeByte = 0xEE,
            startLba = 1L,
            sectorCount = pmbrSectors
        )
        pmbr[510] = 0x55
        pmbr[511] = 0xAA.toByte()
        raf.seek(0L)
        raf.write(pmbr)

        // 2. Partition Entry Array (128 * 128 = 16384 bytes)
        val entriesBytes = ByteArray(GPT_ENTRY_COUNT * GPT_ENTRY_SIZE)
        allocations.take(GPT_ENTRY_COUNT).forEachIndexed { idx, part ->
            val off = idx * GPT_ENTRY_SIZE
            val typeGuid = gptTypeGuid(part.spec)
            val uniqueGuid = UUID.randomUUID().toString()
            writeMixedEndianGuid(entriesBytes, off, typeGuid)
            writeMixedEndianGuid(entriesBytes, off + 16, uniqueGuid)
            val bb = ByteBuffer.wrap(entriesBytes, off + 32, 24).order(ByteOrder.LITTLE_ENDIAN)
            bb.putLong(part.startLba)
            bb.putLong(part.endLba)
            bb.putLong(if (part.spec.bootable) 0x4L else 0L)

            val label = part.spec.volumeLabel.ifBlank { "Partition ${part.partitionNumber}" }.take(35)
            val utf16 = label.toByteArray(Charsets.UTF_16LE)
            System.arraycopy(utf16, 0, entriesBytes, off + 56, minOf(utf16.size, 72))
        }
        val entriesCrc = crc32(entriesBytes)
        val diskGuid = UUID.randomUUID().toString()

        // 3. Write Primary Entry Array & Primary GPT Header
        raf.seek(2L * sectorSize.toLong())
        raf.write(entriesBytes)

        val primaryHeader = buildGptHeader(
            sectorSize = sectorSize,
            currentLba = 1L,
            backupLba = backupHeaderLba,
            firstUsableLba = firstUsableLba,
            lastUsableLba = lastUsableLba,
            diskGuid = diskGuid,
            partitionEntryLba = 2L,
            entriesCrc = entriesCrc
        )
        raf.seek(1L * sectorSize.toLong())
        raf.write(primaryHeader)

        // 4. Write Backup Entry Array & Backup GPT Header
        raf.seek(backupEntryStartLba * sectorSize.toLong())
        raf.write(entriesBytes)

        val backupHeader = buildGptHeader(
            sectorSize = sectorSize,
            currentLba = backupHeaderLba,
            backupLba = 1L,
            firstUsableLba = firstUsableLba,
            lastUsableLba = lastUsableLba,
            diskGuid = diskGuid,
            partitionEntryLba = backupEntryStartLba,
            entriesCrc = entriesCrc
        )
        raf.seek(backupHeaderLba * sectorSize.toLong())
        raf.write(backupHeader)
    }

    private fun buildGptHeader(
        sectorSize: Int,
        currentLba: Long,
        backupLba: Long,
        firstUsableLba: Long,
        lastUsableLba: Long,
        diskGuid: String,
        partitionEntryLba: Long,
        entriesCrc: Long
    ): ByteArray {
        val header = ByteArray(sectorSize)
        val sig = "EFI PART".toByteArray(Charsets.US_ASCII)
        System.arraycopy(sig, 0, header, 0, 8)
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(8, 0x00010000)   // Revision 1.0
        bb.putInt(12, 92)          // Header size
        bb.putInt(16, 0)           // Header CRC32 placeholder
        bb.putInt(20, 0)           // Reserved
        bb.putLong(24, currentLba)
        bb.putLong(32, backupLba)
        bb.putLong(40, firstUsableLba)
        bb.putLong(48, lastUsableLba)
        writeMixedEndianGuid(header, 56, diskGuid)
        bb.putLong(72, partitionEntryLba)
        bb.putInt(80, GPT_ENTRY_COUNT)
        bb.putInt(84, GPT_ENTRY_SIZE)
        bb.putInt(88, entriesCrc.toInt())

        val headerCrc = crc32(header.copyOf(92))
        bb.putInt(16, headerCrc.toInt())
        return header
    }

    private fun writeMbrEntry(
        buf: ByteArray,
        offset: Int,
        bootable: Boolean,
        typeByte: Int,
        startLba: Long,
        sectorCount: Long
    ) {
        buf[offset] = if (bootable) 0x80.toByte() else 0x00
        // Standard LBA-mode CHS sentinel when beyond 1023 cylinders, or simple 255H/63S mapping
        encodeChs(startLba, buf, offset + 1)
        buf[offset + 4] = (typeByte and 0xFF).toByte()
        encodeChs(startLba + sectorCount - 1L, buf, offset + 5)
        val bb = ByteBuffer.wrap(buf, offset + 8, 8).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(startLba.toInt())
        bb.putInt(sectorCount.toInt())
    }

    private fun encodeChs(lba: Long, buf: ByteArray, offset: Int) {
        val heads = 255L
        val spt = 63L
        val cyl = lba / (heads * spt)
        if (cyl >= 1024L) {
            buf[offset] = 0xFE.toByte()
            buf[offset + 1] = 0xFF.toByte()
            buf[offset + 2] = 0xFF.toByte()
            return
        }
        val rem = lba % (heads * spt)
        val head = (rem / spt).toInt()
        val sector = ((rem % spt) + 1L).toInt()
        buf[offset] = (head and 0xFF).toByte()
        buf[offset + 1] = ((((cyl shr 8) and 0x03L).toInt() shl 6) or (sector and 0x3F)).toByte()
        buf[offset + 2] = (cyl and 0xFF).toByte()
    }

    private fun mbrPartitionType(spec: PartitionSpec): Int {
        if (spec.isEfiSystem) return 0xEF
        return when (spec.filesystem) {
            FilesystemBackendId.FAT16 -> 0x0E
            FilesystemBackendId.FAT32 -> 0x0C
            FilesystemBackendId.EXFAT, FilesystemBackendId.NTFS -> 0x07
            FilesystemBackendId.EXT4, FilesystemBackendId.RAW -> 0x83
        }
    }

    private fun gptTypeGuid(spec: PartitionSpec): String {
        if (spec.isEfiSystem) return ImageInspector.GPT_EFI_SYSTEM_GUID
        return when (spec.filesystem) {
            FilesystemBackendId.EXT4 -> ImageInspector.GPT_LINUX_FS_GUID
            else -> ImageInspector.GPT_BASIC_DATA_GUID
        }
    }

    private fun writeMixedEndianGuid(buf: ByteArray, offset: Int, guidStr: String) {
        val uuid = UUID.fromString(guidStr)
        val msb = uuid.mostSignificantBits
        val lsb = uuid.leastSignificantBits
        val bb = ByteBuffer.wrap(buf, offset, 16)
        bb.order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt((msb ushr 32).toInt())
        bb.putShort(((msb ushr 16) and 0xFFFFL).toShort())
        bb.putShort((msb and 0xFFFFL).toShort())
        bb.order(ByteOrder.BIG_ENDIAN)
        bb.putLong(lsb)
    }

    private fun alignUp(value: Long, alignment: Long): Long {
        if (alignment <= 1L) return value
        val rem = value % alignment
        return if (rem == 0L) value else value + (alignment - rem)
    }

    private fun crc32(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value
    }
}
