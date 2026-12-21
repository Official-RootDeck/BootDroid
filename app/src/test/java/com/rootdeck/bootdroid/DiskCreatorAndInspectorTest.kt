package com.rootdeck.bootdroid

import com.rootdeck.bootdroid.disk.creator.DiskImageCreator
import com.rootdeck.bootdroid.disk.creator.FilesystemBackendId
import com.rootdeck.bootdroid.disk.creator.FilesystemBackendRegistry
import com.rootdeck.bootdroid.disk.creator.ImageCreationConfig
import com.rootdeck.bootdroid.disk.creator.ImageCreationStage
import com.rootdeck.bootdroid.disk.creator.PartitionSpec
import com.rootdeck.bootdroid.disk.creator.PartitionTableScheme
import com.rootdeck.bootdroid.disk.creator.PopulateFileSpec
import com.rootdeck.bootdroid.disk.inspector.BootCompatibilityStatus
import com.rootdeck.bootdroid.disk.inspector.FilesystemType
import com.rootdeck.bootdroid.disk.inspector.ImageInspector
import com.rootdeck.bootdroid.disk.inspector.PartitionSchemeType
import com.rootdeck.bootdroid.disk.inspector.RandomAccessByteSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DiskCreatorAndInspectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val inspector = ImageInspector()

    private fun newCreator(dir: File): DiskImageCreator =
        DiskImageCreator(dir, inspector) { d -> d.usableSpace }

    @Test
    fun `creates blank raw img file with exact byte size and no partition table`() = runTest {
        val dir = tempFolder.newFolder("blank_test")
        val creator = newCreator(dir)
        val stages = mutableListOf<ImageCreationStage>()

        val result = creator.createImage(
            ImageCreationConfig(
                fileName = "raw_blank",
                totalCapacityMiB = 8L,
                scheme = PartitionTableScheme.NONE,
                sectorSize = 512,
                partitions = emptyList(),
                computeSha256 = true
            )
        ) { stages += it }

        assertTrue(result.isSuccess)
        val created = result.getOrThrow()
        assertEquals("raw_blank.img", created.fileName)
        assertEquals(8L * 1024L * 1024L, created.fileSizeBytes)
        assertNotNull(created.sha256)
        assertEquals(PartitionSchemeType.NONE, created.inspectionReport.partitionScheme)
        assertEquals(FilesystemType.UNFORMATTED, created.inspectionReport.rootFilesystem)
        assertTrue(created.inspectionReport.partitions.isEmpty())
        assertTrue(ImageCreationStage.SAVING in stages)
    }

    @Test
    fun `creates MBR FAT32 image with VFAT LFN files and verifies via inspector`() = runTest {
        val dir = tempFolder.newFolder("mbr_fat32")
        val creator = newCreator(dir)

        val popFiles = listOf(
            PopulateFileSpec("README.txt", 17L) { "Hello BootDroid!\n".toByteArray() },
            PopulateFileSpec("EFI/BOOT/my_long_document_name.txt", 12L) { "Nested LFN!\n".toByteArray() },
            PopulateFileSpec("my_long_document_other.txt", 8L) { "Second!\n".toByteArray() }
        )

        val result = creator.createImage(
            ImageCreationConfig(
                fileName = "mbr_test.img",
                totalCapacityMiB = 48L,
                scheme = PartitionTableScheme.MBR,
                sectorSize = 512,
                partitions = listOf(
                    PartitionSpec(
                        id = 1L,
                        sizeMiB = 40L,
                        filesystem = FilesystemBackendId.FAT32,
                        volumeLabel = "RESCUE",
                        bootable = true,
                        isEfiSystem = false
                    )
                ),
                populatePartitionIndex = 0,
                populateFiles = popFiles,
                computeSha256 = true
            )
        ) {}

        assertTrue("Expected creation success, got ${result.exceptionOrNull()}", result.isSuccess)
        val created = result.getOrThrow()
        val report = created.inspectionReport
        assertTrue(report.hasMbrSignature)
        assertEquals(PartitionSchemeType.MBR, report.partitionScheme)
        assertEquals(1, report.partitions.size)
        val p1 = report.partitions[0]
        assertEquals(FilesystemType.FAT32, p1.filesystem)
        assertEquals("RESCUE", p1.volumeLabel)
        assertTrue(p1.bootableFlag)
        assertEquals(2048L, p1.startSector) // 1 MiB aligned
        assertEquals(40L * 1024L * 1024L, p1.sizeBytes)
        assertTrue(report.rawUsbWriteSupported)
    }

    @Test
    fun `creates MBR image with 5 partitions using Extended EBR chain`() = runTest {
        val dir = tempFolder.newFolder("mbr_ebr")
        val creator = newCreator(dir)

        val specs = (1..5).map { idx ->
            PartitionSpec(
                id = idx.toLong(),
                sizeMiB = 8L,
                filesystem = FilesystemBackendId.FAT16,
                volumeLabel = "PART$idx"
            )
        }
        val result = creator.createImage(
            ImageCreationConfig(
                fileName = "five_parts.img",
                totalCapacityMiB = 64L,
                scheme = PartitionTableScheme.MBR,
                sectorSize = 512,
                partitions = specs,
                computeSha256 = false
            )
        ) {}

        assertTrue("Expected 5-part MBR success, got ${result.exceptionOrNull()}", result.isSuccess)
        val report = result.getOrThrow().inspectionReport
        assertEquals(5, report.partitions.size)
        assertFalse(report.partitions[0].isLogical)
        assertFalse(report.partitions[2].isLogical)
        assertTrue(report.partitions[3].isLogical)
        assertTrue(report.partitions[4].isLogical)
        assertTrue(report.partitions.all { it.filesystem == FilesystemType.FAT16 })
    }

    @Test
    fun `creates GPT image with UEFI ESP binary and validates primary and backup CRC32`() = runTest {
        val dir = tempFolder.newFolder("gpt_uefi")
        val creator = newCreator(dir)

        val result = creator.createImage(
            ImageCreationConfig(
                fileName = "gpt_uefi.img",
                totalCapacityMiB = 300L,
                scheme = PartitionTableScheme.GPT,
                sectorSize = 4096,
                partitions = listOf(
                    PartitionSpec(
                        id = 1L,
                        sizeMiB = 270L,
                        filesystem = FilesystemBackendId.FAT32,
                        volumeLabel = "EFI_SYS",
                        isEfiSystem = true
                    ),
                    PartitionSpec(
                        id = 2L,
                        sizeMiB = 20L,
                        filesystem = FilesystemBackendId.FAT16,
                        volumeLabel = "DATA"
                    )
                ),
                populatePartitionIndex = 0,
                populateFiles = listOf(
                    PopulateFileSpec("EFI/BOOT/BOOTX64.EFI", 4L) { byteArrayOf(0x4D, 0x5A, 0x00, 0x00) }
                ),
                computeSha256 = false
            )
        ) {}

        assertTrue("Expected GPT success, got ${result.exceptionOrNull()}", result.isSuccess)
        val report = result.getOrThrow().inspectionReport
        assertEquals(PartitionSchemeType.GPT, report.partitionScheme)
        assertEquals(4096, report.sectorSize)
        assertTrue(report.hasProtectiveMbr)
        assertEquals(true, report.gptHeaderValid)
        assertEquals(true, report.gptEntriesCrcValid)
        assertEquals(true, report.hasBackupGptHeader)
        assertEquals(2, report.partitions.size)
        assertTrue(report.partitions[0].isEfiSystem)
        assertTrue(report.partitions[0].hasUefiFallbackBinary)
        assertEquals(BootCompatibilityStatus.UEFI_ONLY, report.bootCompatibility)
    }

    @Test
    fun `unsupported filesystems refuse formatting without faking success`() {
        listOf(
            FilesystemBackendId.EXFAT,
            FilesystemBackendId.NTFS,
            FilesystemBackendId.EXT4
        ).forEach { id ->
            val backend = FilesystemBackendRegistry.get(id)
            assertFalse(backend.supportsFormatting)
            assertFalse(backend.supportsFilePopulation)
        }
    }

    @Test
    fun `inspector detects hybrid ISO9660 plus MBR and rejects Windows Setup ISO for raw DD`() {
        // 1. Simulate Hybrid ISO (ISO9660 PVD at LBA 16 + El Torito + MBR 0x55AA + ISOLINUX)
        val hybridBuf = ByteArray(128 * 1024)
        "ISOLINUX MBR".toByteArray().copyInto(hybridBuf, 0)
        // MBR partition 1 at 446: active=0x80, type=0x0C, startLba=10, sectors=100
        hybridBuf[446] = 0x80.toByte()
        hybridBuf[450] = 0x0C
        ByteBuffer.wrap(hybridBuf, 454, 8).order(ByteOrder.LITTLE_ENDIAN).putInt(10).putInt(100)
        hybridBuf[510] = 0x55
        hybridBuf[511] = 0xAA.toByte()
        // ISO9660 Primary Volume Descriptor at offset 32768 (16 * 2048)
        hybridBuf[32768] = 1
        "CD001".toByteArray().copyInto(hybridBuf, 32769)
        "KALI_LIVE                       ".toByteArray().copyInto(hybridBuf, 32768 + 40)
        // Boot Record (type 0) at sector 17
        val bootRecOff = 17 * 2048
        hybridBuf[bootRecOff] = 0
        "CD001".toByteArray().copyInto(hybridBuf, bootRecOff + 1)
        "EL TORITO SPECIFICATION".toByteArray().copyInto(hybridBuf, bootRecOff + 7)
        ByteBuffer.wrap(hybridBuf, bootRecOff + 71, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(18)

        val hybridReport = inspector.inspectSource(InMemoryByteSource(hybridBuf), "kali-live.iso")
        assertEquals(PartitionSchemeType.ISO_HYBRID_MBR, hybridReport.partitionScheme)
        assertTrue(hybridReport.isHybridIso)
        assertTrue(hybridReport.hasIso9660)
        assertTrue(hybridReport.hasElToritoBootRecord)
        assertEquals("KALI_LIVE", hybridReport.isoVolumeLabel)
        assertTrue(hybridReport.rawUsbWriteSupported)

        // 2. Simulate Windows Setup ISO (ISO9660 + UDF + BOOTMGR + SOURCES/INSTALL.WIM)
        val winBuf = ByteArray(128 * 1024)
        // PVD at 16 * 2048 pointing root directory to sector 20 (len 2048)
        winBuf[32768] = 1
        "CD001".toByteArray().copyInto(winBuf, 32769)
        "CCCOMA_X64FRE_EN-US_DV9         ".toByteArray().copyInto(winBuf, 32768 + 40)
        ByteBuffer.wrap(winBuf, 32768 + 158, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(20)
        ByteBuffer.wrap(winBuf, 32768 + 166, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(2048)
        // UDF BEA01 marker at sector 18
        "BEA01".toByteArray().copyInto(winBuf, 18 * 2048 + 1)

        // Root directory at sector 20 containing BOOTMGR and SOURCES (extent sector 21)
        val rootDir = buildIsoDir(
            listOf(
                Triple("BOOTMGR", 25, 1024),
                Triple("SOURCES", 21, 2048)
            )
        )
        rootDir.copyInto(winBuf, 20 * 2048)

        val sourcesDir = buildIsoDir(
            listOf(Triple("INSTALL.WIM;1", 30, 4096))
        )
        sourcesDir.copyInto(winBuf, 21 * 2048)

        val winReport = inspector.inspectSource(InMemoryByteSource(winBuf), "Win11_24H2.iso")
        assertTrue(winReport.isWindowsSetupIso)
        assertFalse(winReport.rawUsbWriteSupported)
        assertEquals(BootCompatibilityStatus.UNSUPPORTED_WINDOWS_RAW, winReport.bootCompatibility)
    }

    @Test
    fun `inspector detects plain optical ISO9660 and ext4 superblock`() {
        val isoBuf = ByteArray(40 * 1024)
        isoBuf[32768] = 1
        "CD001".toByteArray().copyInto(isoBuf, 32769)
        val isoReport = inspector.inspectSource(InMemoryByteSource(isoBuf), "plain.iso")
        assertEquals(PartitionSchemeType.ISO9660, isoReport.partitionScheme)
        assertFalse(isoReport.isHybridIso)
        assertFalse(isoReport.rawUsbWriteSupported)

        // Superfloppy ext4 at offset 0 (superblock at 1024)
        val extBuf = ByteArray(8192)
        ByteBuffer.wrap(extBuf, 1024 + 0x38, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(0xEF53.toShort())
        ByteBuffer.wrap(extBuf, 1024 + 0x60, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(0x0040) // EXTENTS
        "rootfs".toByteArray().copyInto(extBuf, 1024 + 0x78)
        val extReport = inspector.inspectSource(InMemoryByteSource(extBuf), "rootfs.ext4")
        assertEquals(FilesystemType.EXT4, extReport.rootFilesystem)
        assertEquals("rootfs", extReport.rootVolumeLabel)
    }

    private fun buildIsoDir(entries: List<Triple<String, Int, Int>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((name, lba, len) in entries) {
            val recLen = 33 + name.length + (if ((33 + name.length) % 2 == 1) 1 else 0)
            val rec = ByteArray(recLen)
            rec[0] = recLen.toByte()
            ByteBuffer.wrap(rec, 2, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(lba)
            ByteBuffer.wrap(rec, 10, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(len)
            rec[32] = name.length.toByte()
            name.toByteArray(Charsets.US_ASCII).copyInto(rec, 33)
            out.write(rec)
        }
        return out.toByteArray()
    }

    private class InMemoryByteSource(private val bytes: ByteArray) : RandomAccessByteSource {
        override val sizeBytes: Long = bytes.size.toLong()
        override fun readAt(offset: Long, length: Int): ByteArray {
            if (offset < 0 || offset >= bytes.size || length <= 0) return ByteArray(0)
            val end = minOf(bytes.size.toLong(), offset + length).toInt()
            return bytes.copyOfRange(offset.toInt(), end)
        }
        override fun close() = Unit
    }
}
