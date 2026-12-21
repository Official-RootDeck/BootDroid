package com.rootdeck.bootdroid.disk.inspector

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * Binary disk-image and filesystem inspector.
 * Parses MBR/EBR, GPT (with IEEE CRC32 validation), ISO9660/El Torito/UDF,
 * FAT12/FAT16/FAT32, exFAT, NTFS, and ext2/3/4 signatures directly from
 * image offsets without mounting loop devices or guessing from filenames.
 */
class ImageInspector {

    suspend fun inspectFile(file: File, computeSha256: Boolean = false): Result<ImageInspectionReport> =
        withContext(Dispatchers.IO) {
            runCatching {
                FileByteSource(file).use { source ->
                    val report = inspectSource(source, file.name)
                    if (computeSha256) {
                        report.copy(sha256 = computeSha256(file))
                    } else {
                        report
                    }
                }
            }
        }

    suspend fun inspectUri(
        context: Context,
        uri: Uri,
        displayName: String
    ): Result<ImageInspectionReport> = withContext(Dispatchers.IO) {
        runCatching {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalStateException("Unable to open image descriptor")
            pfd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).channel.use { channel ->
                    val size = channel.size()
                    val channelSource = object : RandomAccessByteSource {
                        override val sizeBytes: Long = size
                        override fun readAt(offset: Long, length: Int): ByteArray {
                            if (offset < 0 || offset >= sizeBytes || length <= 0) return ByteArray(0)
                            val toRead = minOf(length.toLong(), sizeBytes - offset).toInt()
                            val bb = ByteBuffer.allocate(toRead)
                            channel.position(offset)
                            while (bb.hasRemaining()) {
                                if (channel.read(bb) <= 0) break
                            }
                            return bb.array().copyOf(bb.position())
                        }
                        override fun close() = Unit
                    }
                    inspectSource(channelSource, displayName)
                }
            }
        }
    }

    fun inspectSource(source: RandomAccessByteSource, displayName: String): ImageInspectionReport {
        val totalSize = source.sizeBytes
        val sector0 = source.readAt(0, 512)
        val hasMbrSignature = sector0.size >= 512 &&
            (sector0[510].toInt() and 0xFF) == 0x55 &&
            (sector0[511].toInt() and 0xFF) == 0xAA

        // Probe ISO9660 / El Torito / UDF starting at sector 16 (offset 32768)
        val isoProbe = inspectOpticalDescriptors(source)

        // Probe GPT at 512B (LBA 1 = 512) or 4096B (LBA 1 = 4096)
        val gpt512 = probeGpt(source, 512)
        val gpt4k = if (gpt512 == null) probeGpt(source, 4096) else null
        val gptInfo = gpt512 ?: gpt4k
        val sectorSize = gptInfo?.sectorSize ?: 512

        val mbrEntries = if (hasMbrSignature) parseMbrEntries(sector0) else emptyList()
        val hasProtectiveMbr = mbrEntries.any { it.typeByte == 0xEE }

        // Detect filesystem directly at offset 0 (superfloppy / unpartitioned raw image)
        val offset0Fs = detectFilesystem(source, 0L, totalSize)
        val isSuperfloppyAtZero = offset0Fs.filesystem in setOf(
            FilesystemType.FAT12,
            FilesystemType.FAT16,
            FilesystemType.FAT32,
            FilesystemType.EXFAT,
            FilesystemType.NTFS,
            FilesystemType.EXT2,
            FilesystemType.EXT3,
            FilesystemType.EXT4
        )

        val partitions = mutableListOf<InspectedPartition>()
        if (gptInfo != null && gptInfo.entries.isNotEmpty()) {
            gptInfo.entries.forEachIndexed { idx, entry ->
                val offsetBytes = entry.firstLba * sectorSize.toLong()
                val partSize = ((entry.lastLba - entry.firstLba) + 1L).coerceAtLeast(0L) * sectorSize.toLong()
                val fsProbe = detectFilesystem(source, offsetBytes, partSize)
                val efiSys = entry.typeGuid.equals(GPT_EFI_SYSTEM_GUID, ignoreCase = true)
                val efiBinary = if (fsProbe.filesystem in setOf(FilesystemType.FAT12, FilesystemType.FAT16, FilesystemType.FAT32)) {
                    hasUefiBootBinaryInFat(source, offsetBytes, fsProbe.filesystem)
                } else false

                partitions += InspectedPartition(
                    partitionNumber = idx + 1,
                    startSector = entry.firstLba,
                    endSector = entry.lastLba,
                    sizeBytes = partSize,
                    partitionType = gptGuidLabel(entry.typeGuid),
                    filesystem = fsProbe.filesystem,
                    volumeLabel = fsProbe.volumeLabel.ifBlank { entry.name },
                    bootableFlag = entry.legacyBootable || efiSys,
                    isLogical = false,
                    isEfiSystem = efiSys,
                    hasUefiFallbackBinary = efiBinary,
                    notes = if (efiBinary) "UEFI fallback loader found" else ""
                )
            }
        } else if (hasMbrSignature && !isSuperfloppyAtZero && mbrEntries.any { !it.isEmpty && it.typeByte != 0xEE }) {
            var num = 1
            for (entry in mbrEntries) {
                if (entry.isEmpty || entry.typeByte == 0xEE) continue
                if (entry.typeByte in setOf(0x05, 0x0F, 0x85)) {
                    val logicalList = parseEbrChain(source, entry.startLba, sectorSize)
                    for (logEntry in logicalList) {
                        val off = logEntry.startLba * sectorSize.toLong()
                        val sz = logEntry.sectorCount * sectorSize.toLong()
                        val fsProbe = detectFilesystem(source, off, sz)
                        val efiBinary = if (fsProbe.filesystem in setOf(FilesystemType.FAT12, FilesystemType.FAT16, FilesystemType.FAT32)) {
                            hasUefiBootBinaryInFat(source, off, fsProbe.filesystem)
                        } else false
                        partitions += InspectedPartition(
                            partitionNumber = num++,
                            startSector = logEntry.startLba,
                            endSector = (logEntry.startLba + logEntry.sectorCount - 1L).coerceAtLeast(logEntry.startLba),
                            sizeBytes = sz,
                            partitionType = "${mbrTypeLabel(logEntry.typeByte)} (Logical)",
                            filesystem = fsProbe.filesystem,
                            volumeLabel = fsProbe.volumeLabel,
                            bootableFlag = logEntry.bootable,
                            isLogical = true,
                            isEfiSystem = logEntry.typeByte == 0xEF,
                            hasUefiFallbackBinary = efiBinary,
                            notes = if (efiBinary) "UEFI fallback loader found" else ""
                        )
                    }
                } else {
                    val off = entry.startLba * sectorSize.toLong()
                    val sz = entry.sectorCount * sectorSize.toLong()
                    val fsProbe = detectFilesystem(source, off, sz)
                    val isEfi = entry.typeByte == 0xEF
                    val efiBinary = if (fsProbe.filesystem in setOf(FilesystemType.FAT12, FilesystemType.FAT16, FilesystemType.FAT32)) {
                        hasUefiBootBinaryInFat(source, off, fsProbe.filesystem)
                    } else false
                    partitions += InspectedPartition(
                        partitionNumber = num++,
                        startSector = entry.startLba,
                        endSector = (entry.startLba + entry.sectorCount - 1L).coerceAtLeast(entry.startLba),
                        sizeBytes = sz,
                        partitionType = mbrTypeLabel(entry.typeByte),
                        filesystem = fsProbe.filesystem,
                        volumeLabel = fsProbe.volumeLabel,
                        bootableFlag = entry.bootable,
                        isLogical = false,
                        isEfiSystem = isEfi,
                        hasUefiFallbackBinary = efiBinary,
                        notes = if (efiBinary) "UEFI fallback loader found" else ""
                    )
                }
            }
        }

        val scheme = when {
            isoProbe.hasIso9660 && gptInfo != null -> PartitionSchemeType.ISO_HYBRID_GPT
            isoProbe.hasIso9660 && partitions.isNotEmpty() -> PartitionSchemeType.ISO_HYBRID_MBR
            gptInfo != null -> PartitionSchemeType.GPT
            partitions.isNotEmpty() -> PartitionSchemeType.MBR
            isoProbe.hasIso9660 -> PartitionSchemeType.ISO9660
            isoProbe.hasUdf -> PartitionSchemeType.UDF
            totalSize > 0 -> PartitionSchemeType.NONE
            else -> PartitionSchemeType.UNKNOWN
        }

        val isHybridIso = scheme == PartitionSchemeType.ISO_HYBRID_MBR ||
            scheme == PartitionSchemeType.ISO_HYBRID_GPT

        val bootIndicators = mutableListOf<String>()
        val mbrBootText = extractBootCodeHints(sector0)
        bootIndicators.addAll(mbrBootText)
        if (isoProbe.hasElTorito) bootIndicators += "El Torito Boot Catalog"
        if (partitions.any { it.isEfiSystem }) bootIndicators += "EFI System Partition"
        if (partitions.any { it.hasUefiFallbackBinary }) bootIndicators += "UEFI Removable Fallback Binary (EFI/BOOT/BOOT*.EFI)"
        if (isoProbe.isWindowsSetupIso) bootIndicators += "Windows Setup Media Markers (BOOTMGR / INSTALL.WIM|ESD)"

        val hasBiosIndicator = isoProbe.hasElTorito ||
            mbrBootText.any { it.contains("ISOLINUX", true) || it.contains("SYSLINUX", true) || it.contains("GRUB", true) || it.contains("BOOTMGR", true) } ||
            partitions.any { it.partitionType.contains("BIOS Boot", ignoreCase = true) }
        val hasUefiIndicator = partitions.any { it.hasUefiFallbackBinary } ||
            (isHybridIso && partitions.any { it.isEfiSystem }) ||
            isoProbe.hasUefiElTorito

        val bootCompatibility = when {
            isoProbe.isWindowsSetupIso -> BootCompatibilityStatus.UNSUPPORTED_WINDOWS_RAW
            hasBiosIndicator && hasUefiIndicator -> BootCompatibilityStatus.BIOS_AND_UEFI
            hasUefiIndicator -> BootCompatibilityStatus.UEFI_ONLY
            hasBiosIndicator -> BootCompatibilityStatus.BIOS_ONLY
            scheme == PartitionSchemeType.MBR || scheme == PartitionSchemeType.GPT || isSuperfloppyAtZero ->
                if (bootIndicators.isEmpty()) BootCompatibilityStatus.DATA_ONLY else BootCompatibilityStatus.UNKNOWN
            else -> BootCompatibilityStatus.UNKNOWN
        }

        val (rawSupported, rawNote) = when {
            isoProbe.isWindowsSetupIso -> false to
                "Official Windows Setup ISOs contain UDF/BOOTMGR/install.wim (>4 GiB FAT32 limit) and require a UEFI:NTFS + WIM split pipeline; raw DD writing will not produce standard Rufus-compatible Windows boot media."
            isHybridIso -> true to
                "ISOHybrid structure detected (ISO9660 + ${if (gptInfo != null) "GPT" else "MBR"}). Compatible with raw sector-by-sector USB writing."
            isoProbe.hasIso9660 || isoProbe.hasUdf -> false to
                "Standard optical ISO without hybrid MBR/GPT partition table. Use USB Gadget CD-ROM emulation instead of raw USB flash writing."
            scheme == PartitionSchemeType.MBR || scheme == PartitionSchemeType.GPT || isSuperfloppyAtZero -> true to
                "Disk image structure compatible with raw sector-by-sector USB writing."
            else -> false to
                "Unrecognized or unpartitioned binary stream; inspect carefully before writing to physical USB storage."
        }

        return ImageInspectionReport(
            displayName = displayName,
            totalSizeBytes = totalSize,
            sectorSize = sectorSize,
            partitionScheme = scheme,
            hasMbrSignature = hasMbrSignature,
            hasProtectiveMbr = hasProtectiveMbr,
            gptHeaderValid = gptInfo?.headerCrcValid,
            gptEntriesCrcValid = gptInfo?.entriesCrcValid,
            hasBackupGptHeader = gptInfo?.backupHeaderValid,
            hasIso9660 = isoProbe.hasIso9660,
            isoVolumeLabel = isoProbe.volumeLabel,
            hasElToritoBootRecord = isoProbe.hasElTorito,
            hasUdf = isoProbe.hasUdf,
            isHybridIso = isHybridIso,
            isWindowsSetupIso = isoProbe.isWindowsSetupIso,
            bootloaderIndicators = bootIndicators.distinct(),
            bootCompatibility = bootCompatibility,
            rawUsbWriteSupported = rawSupported,
            rawUsbWriteNote = rawNote,
            partitions = partitions,
            rootFilesystem = if (partitions.isEmpty()) offset0Fs.filesystem else null,
            rootVolumeLabel = if (partitions.isEmpty()) offset0Fs.volumeLabel.ifBlank { isoProbe.volumeLabel } else null
        )
    }

    suspend fun computeSha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            var read: Int
            while (fis.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class OpticalProbeResult(
        val hasIso9660: Boolean,
        val volumeLabel: String?,
        val hasElTorito: Boolean,
        val hasUefiElTorito: Boolean,
        val hasUdf: Boolean,
        val isWindowsSetupIso: Boolean
    )

    private fun inspectOpticalDescriptors(source: RandomAccessByteSource): OpticalProbeResult {
        if (source.sizeBytes < 34816L) {
            return OpticalProbeResult(false, null, false, false, false, false)
        }
        var hasIso9660 = false
        var volumeLabel: String? = null
        var hasElTorito = false
        var hasUefiElTorito = false
        var hasUdf = false
        var hasWindowsMarkers = false
        var rootExtentLba = -1L
        var rootExtentLen = 0

        for (sector in 16..32) {
            val block = source.readAt(sector * 2048L, 2048)
            if (block.size < 8) break
            val type = block[0].toInt() and 0xFF
            val id = String(block, 1, 5, Charsets.US_ASCII)
            if (id == "CD001") {
                hasIso9660 = true
                if (type == 1 && block.size >= 190) {
                    volumeLabel = String(block, 40, 32, Charsets.US_ASCII).trim()
                    rootExtentLba = block.leUInt32(158) // little-endian at offset 156+2=158
                    rootExtentLen = block.leUInt32(166).toInt()
                } else if (type == 0 && block.size >= 75) {
                    val bootSysId = String(block, 7, 32, Charsets.US_ASCII)
                    if (bootSysId.contains("EL TORITO SPECIFICATION")) {
                        hasElTorito = true
                        val catalogLba = block.leUInt32(71)
                        val catalog = source.readAt(catalogLba * 2048L, 2048)
                        if (catalog.size >= 64) {
                            // Check Validation Entry platform ID (0xEF = EFI) or Section Header entries
                            for (off in 0 until (catalog.size - 32) step 32) {
                                val headerId = catalog[off].toInt() and 0xFF
                                val platform = catalog[off + 1].toInt() and 0xFF
                                if ((headerId == 0x01 || headerId == 0x90 || headerId == 0x91) && platform == 0xEF) {
                                    hasUefiElTorito = true
                                }
                            }
                        }
                    }
                } else if (type == 255) {
                    break
                }
            } else if (id in setOf("BEA01", "NSR02", "NSR03", "TEA01")) {
                hasUdf = true
            }
        }

        // Inspect ISO9660 root directory for Windows Setup indicators (BOOTMGR, SOURCES)
        if (hasIso9660 && rootExtentLba > 0 && rootExtentLen > 0) {
            val rootBytes = source.readAt(rootExtentLba * 2048L, minOf(rootExtentLen, 16384))
            val entries = parseIso9660Directory(rootBytes)
            val upperNames = entries.map { it.first.uppercase() }
            if ("BOOTMGR" in upperNames || "BOOTMGR.EFI" in upperNames) {
                val sourcesDir = entries.firstOrNull { it.first.equals("SOURCES", ignoreCase = true) && it.second > 0 }
                if (sourcesDir != null) {
                    val srcBytes = source.readAt(sourcesDir.second * 2048L, minOf(sourcesDir.third, 32768))
                    val srcNames = parseIso9660Directory(srcBytes).map { it.first.uppercase() }
                    if (srcNames.any { it.startsWith("INSTALL.WIM") || it.startsWith("INSTALL.ESD") || it == "BOOT.WIM" }) {
                        hasWindowsMarkers = true
                    }
                }
            }
        }

        // Also check UDF-only Windows ISOs (Windows 8/10/11 UDF bridge with CDFS stub readme)
        if (!hasWindowsMarkers && hasUdf && (volumeLabel?.contains("CCCOMA", true) == true ||
                volumeLabel?.contains("ESD-ISO", true) == true ||
                volumeLabel?.contains("WIN", true) == true)
        ) {
            val probeText = String(source.readAt(32768L, 32768), Charsets.ISO_8859_1)
            if (probeText.contains("UDF", true) && probeText.contains("Windows", true)) {
                hasWindowsMarkers = true
            }
        }

        return OpticalProbeResult(
            hasIso9660 = hasIso9660,
            volumeLabel = volumeLabel?.ifBlank { null },
            hasElTorito = hasElTorito,
            hasUefiElTorito = hasUefiElTorito,
            hasUdf = hasUdf,
            isWindowsSetupIso = hasWindowsMarkers
        )
    }

    private fun parseIso9660Directory(dirBytes: ByteArray): List<Triple<String, Long, Int>> {
        val result = mutableListOf<Triple<String, Long, Int>>()
        var offset = 0
        while (offset < dirBytes.size) {
            val recordLen = dirBytes[offset].toInt() and 0xFF
            if (recordLen == 0) {
                val nextSector = ((offset / 2048) + 1) * 2048
                if (nextSector <= offset || nextSector >= dirBytes.size) break
                offset = nextSector
                continue
            }
            if (offset + recordLen > dirBytes.size || recordLen < 34) break
            val extentLba = dirBytes.leUInt32(offset + 2)
            val dataLen = dirBytes.leUInt32(offset + 10).toInt()
            val nameLen = dirBytes[offset + 32].toInt() and 0xFF
            if (nameLen > 0 && offset + 33 + nameLen <= dirBytes.size) {
                val rawName = String(dirBytes, offset + 33, nameLen, Charsets.US_ASCII)
                    .substringBefore(';')
                result += Triple(rawName, extentLba, dataLen)
            }
            offset += recordLen
        }
        return result
    }

    private data class RawMbrEntry(
        val bootable: Boolean,
        val typeByte: Int,
        val startLba: Long,
        val sectorCount: Long
    ) {
        val isEmpty: Boolean get() = typeByte == 0 || sectorCount == 0L
    }

    private fun parseMbrEntries(sector0: ByteArray): List<RawMbrEntry> {
        if (sector0.size < 512) return emptyList()
        return (0 until 4).map { idx ->
            val off = 446 + idx * 16
            val bootFlag = sector0[off].toInt() and 0xFF
            val typeByte = sector0[off + 4].toInt() and 0xFF
            val startLba = sector0.leUInt32(off + 8)
            val sectorCount = sector0.leUInt32(off + 12)
            RawMbrEntry(
                bootable = bootFlag == 0x80,
                typeByte = typeByte,
                startLba = startLba,
                sectorCount = sectorCount
            )
        }
    }

    private fun parseEbrChain(
        source: RandomAccessByteSource,
        extendedStartLba: Long,
        sectorSize: Int
    ): List<RawMbrEntry> {
        val logical = mutableListOf<RawMbrEntry>()
        var currentEbrLba = extendedStartLba
        val visited = mutableSetOf<Long>()
        while (currentEbrLba > 0 && visited.add(currentEbrLba) && logical.size < 64) {
            val ebr = source.readAt(currentEbrLba * sectorSize.toLong(), 512)
            if (ebr.size < 512 || (ebr[510].toInt() and 0xFF) != 0x55 || (ebr[511].toInt() and 0xFF) != 0xAA) {
                break
            }
            val entries = parseMbrEntries(ebr)
            val first = entries[0]
            if (!first.isEmpty) {
                logical += first.copy(startLba = currentEbrLba + first.startLba)
            }
            val next = entries[1]
            if (next.isEmpty || next.typeByte !in setOf(0x05, 0x0F, 0x85)) break
            currentEbrLba = extendedStartLba + next.startLba
        }
        return logical
    }

    private data class RawGptEntry(
        val typeGuid: String,
        val firstLba: Long,
        val lastLba: Long,
        val legacyBootable: Boolean,
        val name: String
    )

    private data class GptProbeResult(
        val sectorSize: Int,
        val headerCrcValid: Boolean,
        val entriesCrcValid: Boolean,
        val backupHeaderValid: Boolean,
        val entries: List<RawGptEntry>
    )

    private fun probeGpt(source: RandomAccessByteSource, sectorSize: Int): GptProbeResult? {
        if (source.sizeBytes < sectorSize * 34L) return null
        val header = source.readAt(sectorSize.toLong(), sectorSize)
        if (header.size < 92) return null
        val signature = String(header, 0, 8, Charsets.US_ASCII)
        if (signature != "EFI PART") return null

        val headerSize = header.leUInt32(12).toInt().coerceIn(92, sectorSize)
        val expectedHeaderCrc = header.leUInt32(16)
        val headerCopy = header.copyOf(headerSize)
        headerCopy[16] = 0
        headerCopy[17] = 0
        headerCopy[18] = 0
        headerCopy[19] = 0
        val actualHeaderCrc = crc32(headerCopy)
        val headerCrcValid = actualHeaderCrc == expectedHeaderCrc

        val backupLba = header.leInt64(32)
        val partEntryLba = header.leInt64(72)
        val numEntries = header.leUInt32(80).toInt().coerceIn(0, 1024)
        val entrySize = header.leUInt32(84).toInt().coerceIn(128, 512)
        val expectedEntriesCrc = header.leUInt32(88)

        val entriesOffset = partEntryLba * sectorSize.toLong()
        val entriesBytes = source.readAt(entriesOffset, numEntries * entrySize)
        val entriesCrcValid = entriesBytes.size == numEntries * entrySize &&
            crc32(entriesBytes) == expectedEntriesCrc

        val entries = mutableListOf<RawGptEntry>()
        for (i in 0 until numEntries) {
            val off = i * entrySize
            if (off + 128 > entriesBytes.size) break
            val typeGuid = readMixedEndianGuid(entriesBytes, off)
            if (typeGuid == GPT_EMPTY_GUID) continue
            val firstLba = entriesBytes.leInt64(off + 32)
            val lastLba = entriesBytes.leInt64(off + 40)
            val attrs = entriesBytes.leInt64(off + 48)
            val nameBytes = entriesBytes.copyOfRange(off + 56, off + 128)
            val name = String(nameBytes, Charsets.UTF_16LE).trimEnd('\u0000').trim()
            entries += RawGptEntry(
                typeGuid = typeGuid,
                firstLba = firstLba,
                lastLba = lastLba,
                legacyBootable = (attrs and 0x4L) != 0L,
                name = name
            )
        }

        val backupHeaderValid = if (backupLba > 0 && (backupLba + 1L) * sectorSize <= source.sizeBytes) {
            val bHdr = source.readAt(backupLba * sectorSize.toLong(), headerSize)
            if (bHdr.size == headerSize && String(bHdr, 0, 8, Charsets.US_ASCII) == "EFI PART") {
                val exp = bHdr.leUInt32(16)
                val cp = bHdr.copyOf()
                cp[16] = 0; cp[17] = 0; cp[18] = 0; cp[19] = 0
                crc32(cp) == exp
            } else false
        } else false

        return GptProbeResult(
            sectorSize = sectorSize,
            headerCrcValid = headerCrcValid,
            entriesCrcValid = entriesCrcValid,
            backupHeaderValid = backupHeaderValid,
            entries = entries
        )
    }

    private data class FsProbe(
        val filesystem: FilesystemType,
        val volumeLabel: String
    )

    private fun detectFilesystem(
        source: RandomAccessByteSource,
        offsetBytes: Long,
        partitionSize: Long
    ): FsProbe {
        if (offsetBytes < 0 || offsetBytes >= source.sizeBytes) {
            return FsProbe(FilesystemType.UNKNOWN, "")
        }
        val head = source.readAt(offsetBytes, 4096)
        if (head.isEmpty()) return FsProbe(FilesystemType.UNKNOWN, "")

        if (head.size >= 512) {
            val oem = String(head, 3, 8, Charsets.US_ASCII)
            if (oem == "EXFAT   ") {
                return FsProbe(FilesystemType.EXFAT, "")
            }
            if (oem == "NTFS    ") {
                return FsProbe(FilesystemType.NTFS, "")
            }

            val hasBootSig = (head[510].toInt() and 0xFF) == 0x55 && (head[511].toInt() and 0xFF) == 0xAA
            val jumpOp = head[0].toInt() and 0xFF
            val validJump = jumpOp == 0xEB || jumpOp == 0xE9
            if (hasBootSig && validJump) {
                val fsType32 = String(head, 82, 8, Charsets.US_ASCII).trim()
                val fsType16 = String(head, 54, 8, Charsets.US_ASCII).trim()
                val bytesPerSec = head.leUInt16(11)
                val secPerClus = head[13].toInt() and 0xFF
                val fatCount = head[16].toInt() and 0xFF
                val rootEntries = head.leUInt16(17)
                if (bytesPerSec in setOf(512, 1024, 2048, 4096) && secPerClus > 0 && fatCount in 1..4) {
                    if (fsType32 == "FAT32" || (rootEntries == 0 && head.leUInt32(36) > 0)) {
                        val bpbLabel = String(head, 71, 11, Charsets.US_ASCII).trim()
                        val rootLabel = readFatVolumeLabel(source, offsetBytes, FilesystemType.FAT32)
                        val label = (rootLabel ?: bpbLabel).takeIf { it != "NO NAME" }.orEmpty()
                        return FsProbe(FilesystemType.FAT32, label)
                    }
                    if (fsType16 == "FAT12" || fsType16 == "FAT16" || rootEntries > 0) {
                        val bpbLabel = String(head, 43, 11, Charsets.US_ASCII).trim()
                        val fs = if (fsType16 == "FAT12") FilesystemType.FAT12 else FilesystemType.FAT16
                        val rootLabel = readFatVolumeLabel(source, offsetBytes, fs)
                        val label = (rootLabel ?: bpbLabel).takeIf { it != "NO NAME" }.orEmpty()
                        return FsProbe(fs, label)
                    }
                }
            }
        }

        // Check ext2 / ext3 / ext4 superblock at offset + 1024
        if (partitionSize >= 2048L && head.size >= 1200) {
            val sbOff = 1024
            val magic = head.leUInt16(sbOff + 0x38)
            if (magic == 0xEF53) {
                val featureCompat = head.leUInt32(sbOff + 0x5C)
                val featureIncompat = head.leUInt32(sbOff + 0x60)
                val featureRoCompat = head.leUInt32(sbOff + 0x64)
                val volName = String(head, sbOff + 0x78, 16, Charsets.UTF_8).trimEnd('\u0000').trim()
                val hasJournal = (featureCompat and 0x0004L) != 0L
                val isExt4 = (featureIncompat and 0x0040L) != 0L || // EXTENTS
                    (featureIncompat and 0x0080L) != 0L || // 64BIT
                    (featureRoCompat and 0x0008L) != 0L    // HUGE_FILE
                val fs = when {
                    isExt4 -> FilesystemType.EXT4
                    hasJournal -> FilesystemType.EXT3
                    else -> FilesystemType.EXT2
                }
                return FsProbe(fs, volName)
            }
        }

        return if (head.all { it == 0.toByte() }) {
            FsProbe(FilesystemType.UNFORMATTED, "")
        } else {
            FsProbe(FilesystemType.UNKNOWN, "")
        }
    }

    private fun readFatVolumeLabel(
        source: RandomAccessByteSource,
        partOffset: Long,
        fsType: FilesystemType
    ): String? {
        val boot = source.readAt(partOffset, 512)
        if (boot.size < 512) return null
        val bps = boot.leUInt16(11)
        val spc = boot[13].toInt() and 0xFF
        val reserved = boot.leUInt16(14)
        val fats = boot[16].toInt() and 0xFF
        val rootEntries = boot.leUInt16(17)
        if (bps <= 0 || spc <= 0) return null

        val fatSizeSec = if (fsType == FilesystemType.FAT32) boot.leUInt32(36) else boot.leUInt16(22).toLong()
        val dataStartSec = reserved + fats * fatSizeSec +
            if (fsType == FilesystemType.FAT32) 0L else ((rootEntries * 32L + bps - 1) / bps)

        val rootOffset = if (fsType == FilesystemType.FAT32) {
            val rootCluster = boot.leUInt32(44).coerceAtLeast(2)
            partOffset + (dataStartSec + (rootCluster - 2) * spc) * bps
        } else {
            partOffset + (reserved + fats * fatSizeSec) * bps
        }
        val rootDir = source.readAt(rootOffset, 4096)
        for (i in 0 until rootDir.size step 32) {
            if (i + 32 > rootDir.size) break
            val first = rootDir[i].toInt() and 0xFF
            if (first == 0x00) break
            if (first == 0xE5) continue
            val attr = rootDir[i + 11].toInt() and 0xFF
            if (attr != 0x0F && (attr and 0x08) != 0) {
                return String(rootDir, i, 11, Charsets.US_ASCII).trim()
            }
        }
        return null
    }

    private fun hasUefiBootBinaryInFat(
        source: RandomAccessByteSource,
        partOffset: Long,
        fsType: FilesystemType
    ): Boolean {
        val boot = source.readAt(partOffset, 512)
        if (boot.size < 512) return false
        val bps = boot.leUInt16(11)
        val spc = boot[13].toInt() and 0xFF
        val reserved = boot.leUInt16(14)
        val fats = boot[16].toInt() and 0xFF
        val rootEntries = boot.leUInt16(17)
        if (bps <= 0 || spc <= 0) return false

        val fatSizeSec = if (fsType == FilesystemType.FAT32) boot.leUInt32(36) else boot.leUInt16(22).toLong()
        val rootDirSectors = if (fsType == FilesystemType.FAT32) 0L else ((rootEntries * 32L + bps - 1) / bps)
        val dataStartSec = reserved + fats * fatSizeSec + rootDirSectors

        fun clusterOffset(cluster: Long): Long =
            partOffset + (dataStartSec + (cluster - 2L) * spc) * bps

        val rootOffset = if (fsType == FilesystemType.FAT32) {
            clusterOffset(boot.leUInt32(44).coerceAtLeast(2))
        } else {
            partOffset + (reserved + fats * fatSizeSec) * bps
        }

        val efiCluster = findSubdirCluster(source.readAt(rootOffset, 8192), "EFI") ?: return false
        val bootCluster = findSubdirCluster(source.readAt(clusterOffset(efiCluster), 8192), "BOOT") ?: return false
        val bootDir = source.readAt(clusterOffset(bootCluster), 8192)
        val names = listShortNames(bootDir)
        return names.any { it.startsWith("BOOT") && it.endsWith(".EFI") }
    }

    private fun findSubdirCluster(dirBytes: ByteArray, targetName: String): Long? {
        for (i in 0 until dirBytes.size step 32) {
            if (i + 32 > dirBytes.size) break
            val first = dirBytes[i].toInt() and 0xFF
            if (first == 0x00) break
            if (first == 0xE5) continue
            val attr = dirBytes[i + 11].toInt() and 0xFF
            if (attr == 0x0F || (attr and 0x10) == 0) continue
            val name = String(dirBytes, i, 8, Charsets.US_ASCII).trim()
            if (name.equals(targetName, ignoreCase = true)) {
                val hi = dirBytes.leUInt16(i + 20).toLong()
                val lo = dirBytes.leUInt16(i + 26).toLong()
                val clus = (hi shl 16) or lo
                if (clus >= 2) return clus
            }
        }
        return null
    }

    private fun listShortNames(dirBytes: ByteArray): List<String> {
        val out = mutableListOf<String>()
        for (i in 0 until dirBytes.size step 32) {
            if (i + 32 > dirBytes.size) break
            val first = dirBytes[i].toInt() and 0xFF
            if (first == 0x00) break
            if (first == 0xE5) continue
            val attr = dirBytes[i + 11].toInt() and 0xFF
            if (attr == 0x0F || (attr and 0x08) != 0) continue
            val base = String(dirBytes, i, 8, Charsets.US_ASCII).trim()
            val ext = String(dirBytes, i + 8, 3, Charsets.US_ASCII).trim()
            out += if (ext.isEmpty()) base else "$base.$ext"
        }
        return out
    }

    private fun extractBootCodeHints(sector0: ByteArray): List<String> {
        if (sector0.size < 446) return emptyList()
        val bootCode = sector0.copyOfRange(0, 446)
        if (bootCode.all { it == 0.toByte() }) return emptyList()
        val ascii = String(bootCode, Charsets.ISO_8859_1)
        val hints = mutableListOf<String>()
        if (ascii.contains("ISOLINUX", ignoreCase = true)) hints += "ISOLINUX MBR"
        if (ascii.contains("SYSLINUX", ignoreCase = true)) hints += "SYSLINUX MBR"
        if (ascii.contains("GRUB", ignoreCase = true)) hints += "GRUB Boot Code"
        if (ascii.contains("BOOTMGR", ignoreCase = true)) hints += "Windows BOOTMGR"
        if (ascii.contains("DriveDroid", ignoreCase = true)) hints += "DriveDroid Test Banner"
        return hints
    }

    private fun readMixedEndianGuid(buf: ByteArray, offset: Int): String {
        val bb = ByteBuffer.wrap(buf, offset, 16)
        bb.order(ByteOrder.LITTLE_ENDIAN)
        val d1 = bb.int.toLong() and 0xFFFFFFFFL
        val d2 = bb.short.toInt() and 0xFFFF
        val d3 = bb.short.toInt() and 0xFFFF
        bb.order(ByteOrder.BIG_ENDIAN)
        val d4 = bb.short.toInt() and 0xFFFF
        val tail = ByteArray(6)
        bb.get(tail)
        val tailHex = tail.joinToString("") { "%02x".format(it) }
        return "%08x-%04x-%04x-%04x-%s".format(d1, d2, d3, d4, tailHex).uppercase()
    }

    private fun crc32(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value
    }

    private fun mbrTypeLabel(type: Int): String = when (type) {
        0x01 -> "FAT12 (0x01)"
        0x04, 0x06, 0x0E -> "FAT16 (0x%02X)".format(type)
        0x05, 0x0F, 0x85 -> "Extended (0x%02X)".format(type)
        0x07 -> "NTFS / exFAT (0x07)"
        0x0B, 0x0C -> "FAT32 (0x%02X)".format(type)
        0x82 -> "Linux Swap (0x82)"
        0x83 -> "Linux Filesystem (0x83)"
        0xEF -> "EFI System (0xEF)"
        0xEE -> "GPT Protective (0xEE)"
        else -> "MBR Type 0x%02X".format(type)
    }

    private fun gptGuidLabel(guid: String): String = when (guid.uppercase()) {
        GPT_EFI_SYSTEM_GUID -> "EFI System Partition"
        GPT_BIOS_BOOT_GUID -> "BIOS Boot Partition"
        GPT_BASIC_DATA_GUID -> "Microsoft Basic Data"
        GPT_LINUX_FS_GUID -> "Linux Filesystem"
        GPT_LINUX_SWAP_GUID -> "Linux Swap"
        else -> "GPT (${guid.take(8)}…)"
    }

    companion object {
        const val GPT_EMPTY_GUID = "00000000-0000-0000-0000-000000000000"
        const val GPT_EFI_SYSTEM_GUID = "C12A7328-F81F-11D2-BA4B-00A0C93EC93B"
        const val GPT_BIOS_BOOT_GUID = "21686148-6449-6E6F-744E-656564454649"
        const val GPT_BASIC_DATA_GUID = "EBD0A0A2-B9E5-4433-87C0-68B6B72699C7"
        const val GPT_LINUX_FS_GUID = "0FC63DAF-8483-4772-8E79-3D69D8477DE4"
        const val GPT_LINUX_SWAP_GUID = "0657FD6D-A4AB-43C4-84E5-0933C84B4F4F"
    }
}
