package com.rootdeck.bootdroid.disk.creator

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import kotlin.math.ceil

/**
 * Pure-Kotlin userspace FAT16 & FAT32 formatter and VFAT file/directory populator.
 * Writes compliant BPB, FSInfo (FAT32), Backup Boot Sector (FAT32), dual FAT tables,
 * root directory volume labels, subdirectories, 8.3 + VFAT LFN entries, and file data
 * directly into disk-image offsets without requiring loop-device mounts.
 */
class FatFilesystemBackend(private val isFat32: Boolean) : FilesystemBackend {

    override val id: FilesystemBackendId =
        if (isFat32) FilesystemBackendId.FAT32 else FilesystemBackendId.FAT16
    override val supportsFormatting: Boolean = true
    override val supportsFilePopulation: Boolean = true

    override fun formatPartition(
        raf: RandomAccessFile,
        offsetBytes: Long,
        sizeBytes: Long,
        sectorSize: Int,
        volumeLabel: String
    ) {
        require(sectorSize == 512 || sectorSize == 4096) { "Unsupported sector size: $sectorSize" }
        val totalSectors = sizeBytes / sectorSize.toLong()
        val label11 = sanitizeVolumeLabel(volumeLabel)
        val fatCount = 2

        val secPerCluster = chooseSectorsPerCluster(totalSectors, sectorSize, isFat32)
        val reservedSectors = if (isFat32) 32 else 4
        val rootEntryCount = if (isFat32) 0 else 512
        val rootDirSectors = if (isFat32) 0L else ((rootEntryCount * 32L + sectorSize - 1L) / sectorSize.toLong())

        val fatSizeSectors = computeFatSizeSectors(
            totalSectors = totalSectors,
            reservedSectors = reservedSectors,
            rootDirSectors = rootDirSectors,
            secPerCluster = secPerCluster,
            fatCount = fatCount,
            sectorSize = sectorSize,
            isFat32 = isFat32
        )

        val dataSectors = totalSectors - reservedSectors - (fatCount * fatSizeSectors) - rootDirSectors
        val clusterCount = dataSectors / secPerCluster
        if (isFat32) {
            require(clusterCount >= 65525L) {
                "Partition too small for FAT32 (${sizeBytes / (1024 * 1024)} MiB -> $clusterCount clusters, need >= 65525)"
            }
        } else {
            require(clusterCount in 4085L..65524L) {
                "Partition size incompatible with FAT16 ($clusterCount clusters; need 4085..65524)"
            }
        }

        // 1. Wipe metadata region (reserved + 2 FATs + root dir / initial data cluster)
        val wipeSectors = reservedSectors + fatCount * fatSizeSectors + rootDirSectors +
            if (isFat32) secPerCluster.toLong() else 0L
        zeroRegion(raf, offsetBytes, wipeSectors * sectorSize.toLong())

        // 2. Build Boot Sector (BPB)
        val boot = ByteArray(sectorSize)
        boot[0] = 0xEB.toByte()
        boot[1] = if (isFat32) 0x58 else 0x3C
        boot[2] = 0x90.toByte()
        System.arraycopy("BOOTDRID".toByteArray(Charsets.US_ASCII), 0, boot, 3, 8)

        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(11, sectorSize.toShort())
        boot[13] = secPerCluster.toByte()
        bb.putShort(14, reservedSectors.toShort())
        boot[16] = fatCount.toByte()
        bb.putShort(17, rootEntryCount.toShort())
        if (!isFat32 && totalSectors <= 0xFFFFL) {
            bb.putShort(19, totalSectors.toShort())
        } else {
            bb.putShort(19, 0)
        }
        boot[21] = 0xF8.toByte() // Fixed / removable media descriptor
        bb.putShort(22, if (isFat32) 0 else fatSizeSectors.toShort())
        bb.putShort(24, 63)  // Sectors per track
        bb.putShort(26, 255) // Heads
        bb.putInt(28, 0)     // Hidden sectors
        bb.putInt(32, if (isFat32 || totalSectors > 0xFFFFL) totalSectors.toInt() else 0)

        val volId = (System.currentTimeMillis() and 0xFFFFFFFFL).toInt()
        if (isFat32) {
            bb.putInt(36, fatSizeSectors.toInt())
            bb.putShort(40, 0) // ExtFlags
            bb.putShort(42, 0) // FSVersion 0.0
            bb.putInt(44, 2)   // RootDir cluster = 2
            bb.putShort(48, 1) // FSInfo sector = 1
            bb.putShort(50, 6) // Backup boot sector = 6
            boot[64] = 0x80.toByte()
            boot[66] = 0x29.toByte()
            bb.putInt(67, volId)
            System.arraycopy(label11.toByteArray(Charsets.US_ASCII), 0, boot, 71, 11)
            System.arraycopy("FAT32   ".toByteArray(Charsets.US_ASCII), 0, boot, 82, 8)
        } else {
            boot[36] = 0x80.toByte()
            boot[38] = 0x29.toByte()
            bb.putInt(39, volId)
            System.arraycopy(label11.toByteArray(Charsets.US_ASCII), 0, boot, 43, 11)
            System.arraycopy("FAT16   ".toByteArray(Charsets.US_ASCII), 0, boot, 54, 8)
        }
        boot[510] = 0x55
        boot[511] = 0xAA.toByte()

        raf.seek(offsetBytes)
        raf.write(boot)

        if (isFat32) {
            // Write Backup Boot Sector at sector 6
            raf.seek(offsetBytes + 6L * sectorSize.toLong())
            raf.write(boot)

            // Write FSInfo at sector 1 and backup at sector 7
            val fsInfo = buildFsInfoSector(sectorSize, (clusterCount - 1L).coerceAtLeast(0L), 3L)
            raf.seek(offsetBytes + 1L * sectorSize.toLong())
            raf.write(fsInfo)
            raf.seek(offsetBytes + 7L * sectorSize.toLong())
            raf.write(fsInfo)
        }

        // 3. Initialize FAT1 and FAT2 reserved clusters
        val fatHeader = if (isFat32) {
            ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x0FFFFFF8)
                .putInt(0x0FFFFFFF)
                .putInt(0x0FFFFFFF) // Cluster 2 = Root directory EOC
                .array()
        } else {
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(0xFFF8.toShort())
                .putShort(0xFFFF.toShort())
                .array()
        }

        for (fatIdx in 0 until fatCount) {
            val fatOff = offsetBytes + (reservedSectors + fatIdx * fatSizeSectors) * sectorSize.toLong()
            raf.seek(fatOff)
            raf.write(fatHeader)
        }

        // 4. Write Volume Label entry in Root Directory
        val rootDirOffset = if (isFat32) {
            val dataStartSec = reservedSectors + fatCount * fatSizeSectors
            offsetBytes + dataStartSec * sectorSize.toLong()
        } else {
            offsetBytes + (reservedSectors + fatCount * fatSizeSectors) * sectorSize.toLong()
        }
        val volEntry = ByteArray(32)
        System.arraycopy(label11.toByteArray(Charsets.US_ASCII), 0, volEntry, 0, 11)
        volEntry[11] = 0x08 // ATTR_VOLUME_ID
        val (dosTime, dosDate) = currentDosTimeDate()
        ByteBuffer.wrap(volEntry).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(22, dosTime.toShort())
            putShort(24, dosDate.toShort())
        }
        raf.seek(rootDirOffset)
        raf.write(volEntry)
    }

    override fun populateFiles(
        raf: RandomAccessFile,
        offsetBytes: Long,
        sizeBytes: Long,
        files: List<PopulateFileSpec>
    ) {
        if (files.isEmpty()) return

        val boot = ByteArray(512)
        raf.seek(offsetBytes)
        raf.readFully(boot)

        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        val sectorSize = bb.getShort(11).toInt() and 0xFFFF
        val spc = boot[13].toInt() and 0xFF
        val reserved = bb.getShort(14).toInt() and 0xFFFF
        val fats = boot[16].toInt() and 0xFF
        val rootEntries = bb.getShort(17).toInt() and 0xFFFF
        val fatSizeSec = if (isFat32) bb.getInt(36).toLong() and 0xFFFFFFFFL else (bb.getShort(22).toLong() and 0xFFFFL)
        val totalSectors = (bb.getShort(19).toLong() and 0xFFFFL).takeIf { it > 0 }
            ?: (bb.getInt(32).toLong() and 0xFFFFFFFFL)

        val rootDirSectors = if (isFat32) 0L else ((rootEntries * 32L + sectorSize - 1L) / sectorSize.toLong())
        val dataStartSec = reserved + fats * fatSizeSec + rootDirSectors
        val clusterSize = spc * sectorSize
        val totalClusters = ((totalSectors - dataStartSec) / spc).toInt()

        val fat1Offset = offsetBytes + reserved.toLong() * sectorSize.toLong()
        val fat2Offset = if (fats > 1) fat1Offset + fatSizeSec * sectorSize.toLong() else -1L
        val fixedRootOffset = offsetBytes + (reserved + fats * fatSizeSec) * sectorSize.toLong()

        val fatAllocator = FatAllocator(
            raf = raf,
            isFat32 = isFat32,
            fat1Offset = fat1Offset,
            fat2Offset = fat2Offset,
            maxCluster = totalClusters + 1
        )

        fun clusterToFileOffset(cluster: Int): Long =
            offsetBytes + (dataStartSec + (cluster - 2).toLong() * spc.toLong()) * sectorSize.toLong()

        val dirCache = mutableMapOf<String, Int>() // path -> first cluster (0 = FAT16 fixed root, 2 = FAT32 root)
        dirCache[""] = if (isFat32) 2 else 0
        val usedShortNamesByDir = mutableMapOf<Int, MutableSet<String>>()

        fun ensureDirectory(parts: List<String>): Int {
            var currentPath = ""
            var parentCluster = dirCache[""] ?: if (isFat32) 2 else 0
            for (segment in parts) {
                val cleanSeg = sanitizeSegment(segment)
                val nextPath = if (currentPath.isEmpty()) cleanSeg else "$currentPath/$cleanSeg"
                val existing = dirCache[nextPath]
                if (existing != null) {
                    parentCluster = existing
                    currentPath = nextPath
                    continue
                }

                // Allocate cluster for new subdirectory
                val newCluster = fatAllocator.allocateChain(1).first()
                val dirClusterBytes = ByteArray(clusterSize)
                // Create '.' and '..' entries
                writeShortDirEntry(
                    dest = dirClusterBytes,
                    offset = 0,
                    shortName11 = ".          ",
                    attr = 0x10,
                    firstCluster = newCluster,
                    fileSize = 0
                )
                writeShortDirEntry(
                    dest = dirClusterBytes,
                    offset = 32,
                    shortName11 = "..         ",
                    attr = 0x10,
                    firstCluster = if (parentCluster == 2 && isFat32) 0 else parentCluster,
                    fileSize = 0
                )
                raf.seek(clusterToFileOffset(newCluster))
                raf.write(dirClusterBytes)

                // Register entry inside parent directory
                insertDirectoryEntry(
                    raf = raf,
                    isFat32 = isFat32,
                    parentCluster = parentCluster,
                    fixedRootOffset = fixedRootOffset,
                    fixedRootBytes = rootEntries * 32,
                    clusterSize = clusterSize,
                    clusterToOffset = ::clusterToFileOffset,
                    fatAllocator = fatAllocator,
                    usedShortNames = usedShortNamesByDir.getOrPut(parentCluster) { mutableSetOf() },
                    longName = cleanSeg,
                    attr = 0x10,
                    firstCluster = newCluster,
                    fileSize = 0
                )

                dirCache[nextPath] = newCluster
                parentCluster = newCluster
                currentPath = nextPath
            }
            return parentCluster
        }

        for (spec in files) {
            val normalized = spec.relativePath.replace('\\', '/').trimStart('/')
            val segments = normalized.split('/').filter { it.isNotBlank() && it != "." && it != ".." }
            if (segments.isEmpty()) continue

            val fileName = sanitizeSegment(segments.last())
            val dirParts = segments.dropLast(1)
            val targetDirCluster = ensureDirectory(dirParts)

            val payload = spec.openBytes()
            val neededClusters = if (payload.isEmpty()) 0 else ceil(payload.size.toDouble() / clusterSize).toInt()
            val chain = if (neededClusters > 0) fatAllocator.allocateChain(neededClusters) else emptyList()

            // Write payload across allocated clusters
            var written = 0
            for (cluster in chain) {
                val toWrite = minOf(clusterSize, payload.size - written)
                raf.seek(clusterToFileOffset(cluster))
                raf.write(payload, written, toWrite)
                if (toWrite < clusterSize) {
                    raf.write(ByteArray(clusterSize - toWrite))
                }
                written += toWrite
            }

            insertDirectoryEntry(
                raf = raf,
                isFat32 = isFat32,
                parentCluster = targetDirCluster,
                fixedRootOffset = fixedRootOffset,
                fixedRootBytes = rootEntries * 32,
                clusterSize = clusterSize,
                clusterToOffset = ::clusterToFileOffset,
                fatAllocator = fatAllocator,
                usedShortNames = usedShortNamesByDir.getOrPut(targetDirCluster) { mutableSetOf() },
                longName = fileName,
                attr = 0x20,
                firstCluster = chain.firstOrNull() ?: 0,
                fileSize = payload.size
            )
        }

        // Update FAT32 FSInfo free cluster count
        if (isFat32) {
            val freeCount = (totalClusters - fatAllocator.usedClusters()).coerceAtLeast(0).toLong()
            val fsInfo = buildFsInfoSector(sectorSize, freeCount, fatAllocator.nextCandidate().toLong())
            raf.seek(offsetBytes + 1L * sectorSize.toLong())
            raf.write(fsInfo)
            raf.seek(offsetBytes + 7L * sectorSize.toLong())
            raf.write(fsInfo)
        }
    }

    private class FatAllocator(
        private val raf: RandomAccessFile,
        private val isFat32: Boolean,
        private val fat1Offset: Long,
        private val fat2Offset: Long,
        private val maxCluster: Int
    ) {
        private var nextFree = if (isFat32) 3 else 2
        private val eocValue = if (isFat32) 0x0FFFFFFF else 0xFFFF

        fun allocateChain(count: Int): List<Int> {
            val chain = mutableListOf<Int>()
            while (chain.size < count) {
                val candidate = findNextFree()
                    ?: throw IllegalStateException("Partition ran out of free clusters while populating files")
                chain += candidate
                nextFree = candidate + 1
            }
            for (i in chain.indices) {
                val current = chain[i]
                val next = if (i + 1 < chain.size) chain[i + 1] else eocValue
                writeFatEntry(current, next)
            }
            return chain
        }

        fun findNextFree(): Int? {
            var c = nextFree
            while (c <= maxCluster) {
                if (readFatEntry(c) == 0) return c
                c++
            }
            return null
        }

        fun usedClusters(): Int = (nextFree - 2).coerceAtLeast(0)
        fun nextCandidate(): Int = nextFree

        fun getNextCluster(cluster: Int): Int? {
            val v = readFatEntry(cluster)
            val isEoc = if (isFat32) (v and 0x0FFFFFFF) >= 0x0FFFFFF8 else v >= 0xFFF8
            return if (v == 0 || isEoc) null else v
        }

        private fun readFatEntry(cluster: Int): Int {
            val bytesPerEntry = if (isFat32) 4L else 2L
            raf.seek(fat1Offset + cluster.toLong() * bytesPerEntry)
            return if (isFat32) {
                val buf = ByteArray(4)
                raf.readFully(buf)
                ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int and 0x0FFFFFFF
            } else {
                val buf = ByteArray(2)
                raf.readFully(buf)
                ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            }
        }

        fun writeFatEntry(cluster: Int, value: Int) {
            val bytesPerEntry = if (isFat32) 4L else 2L
            val data = if (isFat32) {
                ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value and 0x0FFFFFFF).array()
            } else {
                ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((value and 0xFFFF).toShort()).array()
            }
            raf.seek(fat1Offset + cluster.toLong() * bytesPerEntry)
            raf.write(data)
            if (fat2Offset >= 0) {
                raf.seek(fat2Offset + cluster.toLong() * bytesPerEntry)
                raf.write(data)
            }
        }
    }

    private fun insertDirectoryEntry(
        raf: RandomAccessFile,
        isFat32: Boolean,
        parentCluster: Int,
        fixedRootOffset: Long,
        fixedRootBytes: Int,
        clusterSize: Int,
        clusterToOffset: (Int) -> Long,
        fatAllocator: FatAllocator,
        usedShortNames: MutableSet<String>,
        longName: String,
        attr: Int,
        firstCluster: Int,
        fileSize: Int
    ) {
        val short11 = makeUniqueShortName11(longName, usedShortNames)
        val needsLfn = longName != formatShortNameReadable(short11) || longName.any { it.isLowerCase() }
        val lfnCount = if (needsLfn) ((longName.length + 12) / 13) else 0
        val totalSlotsNeeded = lfnCount + 1

        val entries = ByteArray(totalSlotsNeeded * 32)
        if (needsLfn) {
            val chk = shortNameChecksum(short11)
            for (seq in 1..lfnCount) {
                val destIdx = (lfnCount - seq) * 32
                val isLast = seq == lfnCount
                val ord = seq or (if (isLast) 0x40 else 0)
                writeLfnEntry(entries, destIdx, ord, longName, (seq - 1) * 13, chk)
            }
        }
        writeShortDirEntry(
            dest = entries,
            offset = lfnCount * 32,
            shortName11 = short11,
            attr = attr,
            firstCluster = firstCluster,
            fileSize = fileSize
        )

        if (!isFat32 && parentCluster == 0) {
            val rootBuf = ByteArray(fixedRootBytes)
            raf.seek(fixedRootOffset)
            raf.readFully(rootBuf)
            val slot = findContiguousFreeSlots(rootBuf, totalSlotsNeeded)
                ?: throw IllegalStateException("FAT16 root directory is full")
            System.arraycopy(entries, 0, rootBuf, slot * 32, entries.size)
            raf.seek(fixedRootOffset)
            raf.write(rootBuf)
            return
        }

        val chain = mutableListOf(parentCluster)
        while (true) {
            val next = fatAllocator.getNextCluster(chain.last()) ?: break
            chain += next
        }

        // Scan existing directory chain for contiguous free slots
        val dirBuf = ByteArray(chain.size * clusterSize)
        chain.forEachIndexed { i, clus ->
            raf.seek(clusterToOffset(clus))
            raf.readFully(dirBuf, i * clusterSize, clusterSize)
        }
        var slot = findContiguousFreeSlots(dirBuf, totalSlotsNeeded)
        if (slot == null) {
            // Extend directory by 1 cluster
            val extra = fatAllocator.allocateChain(1).first()
            fatAllocator.writeFatEntry(chain.last(), extra)
            raf.seek(clusterToOffset(extra))
            raf.write(ByteArray(clusterSize))
            val extendedBuf = dirBuf + ByteArray(clusterSize)
            slot = findContiguousFreeSlots(extendedBuf, totalSlotsNeeded)
                ?: throw IllegalStateException("Extended FAT directory cluster lacked $totalSlotsNeeded contiguous slots")
            System.arraycopy(entries, 0, extendedBuf, slot * 32, entries.size)
            val fullChain = chain + extra
            fullChain.forEachIndexed { i, clus ->
                raf.seek(clusterToOffset(clus))
                raf.write(extendedBuf, i * clusterSize, clusterSize)
            }
        } else {
            System.arraycopy(entries, 0, dirBuf, slot * 32, entries.size)
            chain.forEachIndexed { i, clus ->
                raf.seek(clusterToOffset(clus))
                raf.write(dirBuf, i * clusterSize, clusterSize)
            }
        }
    }

    private fun findContiguousFreeSlots(dirBytes: ByteArray, needed: Int): Int? {
        val totalSlots = dirBytes.size / 32
        var run = 0
        for (slot in 0 until totalSlots) {
            val first = dirBytes[slot * 32].toInt() and 0xFF
            if (first == 0x00 || first == 0xE5) {
                run++
                if (run == needed) return slot - needed + 1
            } else {
                run = 0
            }
        }
        return null
    }

    private fun writeLfnEntry(
        dest: ByteArray,
        offset: Int,
        ordinal: Int,
        longName: String,
        charStart: Int,
        checksum: Int
    ) {
        dest[offset] = (ordinal and 0xFF).toByte()
        dest[offset + 11] = 0x0F
        dest[offset + 12] = 0x00
        dest[offset + 13] = (checksum and 0xFF).toByte()
        dest[offset + 26] = 0x00
        dest[offset + 27] = 0x00

        val charOffsets = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
        for (i in 0 until 13) {
            val idx = charStart + i
            val code = when {
                idx < longName.length -> longName[idx].code
                idx == longName.length -> 0x0000
                else -> 0xFFFF
            }
            dest[offset + charOffsets[i]] = (code and 0xFF).toByte()
            dest[offset + charOffsets[i] + 1] = ((code ushr 8) and 0xFF).toByte()
        }
    }

    private fun writeShortDirEntry(
        dest: ByteArray,
        offset: Int,
        shortName11: String,
        attr: Int,
        firstCluster: Int,
        fileSize: Int
    ) {
        System.arraycopy(shortName11.toByteArray(Charsets.US_ASCII), 0, dest, offset, 11)
        dest[offset + 11] = attr.toByte()
        val (dosTime, dosDate) = currentDosTimeDate()
        val bb = ByteBuffer.wrap(dest, offset, 32).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(14, dosTime.toShort())
        bb.putShort(16, dosDate.toShort())
        bb.putShort(18, dosDate.toShort())
        bb.putShort(20, ((firstCluster ushr 16) and 0xFFFF).toShort())
        bb.putShort(22, dosTime.toShort())
        bb.putShort(24, dosDate.toShort())
        bb.putShort(26, (firstCluster and 0xFFFF).toShort())
        bb.putInt(28, fileSize)
    }

    private fun makeUniqueShortName11(name: String, usedShortNames: MutableSet<String>): String {
        val clean = name.uppercase()
        val dot = clean.lastIndexOf('.')
        val cleanBase = (if (dot > 0) clean.substring(0, dot) else clean)
            .replace(Regex("[^A-Z0-9_$-]"), "")
            .ifBlank { "FILE" }
        val rawExt = (if (dot > 0) clean.substring(dot + 1) else "")
            .replace(Regex("[^A-Z0-9_$-]"), "")
            .take(3)
        val extPadded = rawExt.padEnd(3, ' ')

        val direct = cleanBase.take(8).padEnd(8, ' ') + extPadded
        if (usedShortNames.add(direct)) return direct

        for (n in 1..999) {
            val tail = "~$n"
            val basePrefix = cleanBase.take((8 - tail.length).coerceAtLeast(1))
            val candidate = (basePrefix + tail).padEnd(8, ' ') + extPadded
            if (usedShortNames.add(candidate)) return candidate
        }
        return direct
    }

    private fun formatShortNameReadable(short11: String): String {
        val base = short11.substring(0, 8).trimEnd()
        val ext = short11.substring(8, 11).trimEnd()
        return if (ext.isEmpty()) base else "$base.$ext"
    }

    private fun shortNameChecksum(short11: String): Int {
        var sum = 0
        for (i in 0 until 11) {
            sum = (((sum and 1) shl 7) + ((sum ushr 1) and 0xFF) + (short11[i].code and 0xFF)) and 0xFF
        }
        return sum
    }

    private fun buildFsInfoSector(sectorSize: Int, freeClusters: Long, nextFree: Long): ByteArray {
        val sector = ByteArray(sectorSize)
        val bb = ByteBuffer.wrap(sector).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, 0x41615252)
        bb.putInt(484, 0x61417272)
        bb.putInt(488, freeClusters.toInt())
        bb.putInt(492, nextFree.toInt())
        bb.putInt(508, 0xAA550000.toInt())
        return sector
    }

    private fun chooseSectorsPerCluster(totalSectors: Long, sectorSize: Int, isFat32: Boolean): Int {
        val candidates = intArrayOf(1, 2, 4, 8, 16, 32, 64, 128)
        return if (isFat32) {
            for (spc in candidates) {
                val estClusters = (totalSectors - 200L) / spc
                if (estClusters >= 65525L && estClusters <= 268_435_445L) {
                    // Prefer 4 KiB clusters (spc=8 on 512B) when capacity allows >= 260 MiB
                    if (totalSectors >= 532_480L && spc * sectorSize < 4096) continue
                    return spc
                }
            }
            1
        } else {
            for (spc in candidates) {
                val estClusters = (totalSectors - 100L) / spc
                if (estClusters in 4085L..65524L) return spc
            }
            64
        }
    }

    private fun computeFatSizeSectors(
        totalSectors: Long,
        reservedSectors: Int,
        rootDirSectors: Long,
        secPerCluster: Int,
        fatCount: Int,
        sectorSize: Int,
        isFat32: Boolean
    ): Long {
        val tmpVal1 = totalSectors - (reservedSectors + rootDirSectors)
        val tmpVal2 = 256L * secPerCluster + fatCount
        val adj = if (isFat32) tmpVal2 / 2L else tmpVal2
        val multiplier = if (sectorSize == 4096) (sectorSize / 512) else 1
        return ((tmpVal1 + (adj * multiplier) - 1L) / (adj * multiplier)).coerceAtLeast(1L)
    }

    private fun zeroRegion(raf: RandomAccessFile, offset: Long, byteCount: Long) {
        val chunk = ByteArray(64 * 1024)
        var remaining = byteCount
        raf.seek(offset)
        while (remaining > 0L) {
            val n = minOf(remaining, chunk.size.toLong()).toInt()
            raf.write(chunk, 0, n)
            remaining -= n
        }
    }

    private fun sanitizeVolumeLabel(raw: String): String {
        val cleaned = raw.uppercase()
            .replace(Regex("[^A-Z0-9_ -]"), "")
            .trim()
            .take(11)
        return (cleaned.ifBlank { "BOOTDROID" }).padEnd(11, ' ')
    }

    private fun sanitizeSegment(raw: String): String {
        return raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "file" }
    }

    private fun currentDosTimeDate(): Pair<Int, Int> {
        val cal = Calendar.getInstance()
        val year = (cal.get(Calendar.YEAR) - 1980).coerceIn(0, 127)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND) / 2
        val dosDate = (year shl 9) or (month shl 5) or day
        val dosTime = (hour shl 11) or (min shl 5) or sec
        return dosTime to dosDate
    }
}
