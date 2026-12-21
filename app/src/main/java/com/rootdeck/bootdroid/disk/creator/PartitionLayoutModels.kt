package com.rootdeck.bootdroid.disk.creator

import com.rootdeck.bootdroid.disk.inspector.ImageInspectionReport

enum class CapacityUnit(val label: String, val bytesMultiplier: Long) {
    MIB("MiB", 1024L * 1024L),
    GIB("GiB", 1024L * 1024L * 1024L),
    TIB("TiB", 1024L * 1024L * 1024L * 1024L)
}

enum class PartitionTableScheme(val label: String) {
    NONE("Blank Raw (No Partition Table)"),
    MBR("DOS / MBR"),
    GPT("GUID Partition Table (GPT)")
}

enum class FilesystemBackendId(
    val label: String,
    val supportsFormatting: Boolean,
    val supportsFilePopulation: Boolean,
    val minSizeBytes: Long,
    val maxSizeBytes: Long,
    val note: String
) {
    RAW(
        label = "Unformatted (Zeroed)",
        supportsFormatting = true,
        supportsFilePopulation = false,
        minSizeBytes = 1L * 1024L * 1024L,
        maxSizeBytes = Long.MAX_VALUE,
        note = "Leaves partition unformatted"
    ),
    FAT16(
        label = "FAT16",
        supportsFormatting = true,
        supportsFilePopulation = true,
        minSizeBytes = 4L * 1024L * 1024L,
        maxSizeBytes = 2L * 1024L * 1024L * 1024L,
        note = "Legacy compatibility (4 MiB – 2 GiB)"
    ),
    FAT32(
        label = "FAT32",
        supportsFormatting = true,
        supportsFilePopulation = true,
        minSizeBytes = 33L * 1024L * 1024L,
        maxSizeBytes = 2L * 1024L * 1024L * 1024L * 1024L,
        note = "Universal USB & EFI compatibility (33 MiB – 2 TiB)"
    ),
    EXFAT(
        label = "exFAT (Inspection only)",
        supportsFormatting = false,
        supportsFilePopulation = false,
        minSizeBytes = 1L * 1024L * 1024L,
        maxSizeBytes = Long.MAX_VALUE,
        note = "Formatting requires native mkfs.exfat (not bundled)"
    ),
    NTFS(
        label = "NTFS (Inspection only)",
        supportsFormatting = false,
        supportsFilePopulation = false,
        minSizeBytes = 8L * 1024L * 1024L,
        maxSizeBytes = Long.MAX_VALUE,
        note = "Formatting requires native mkntfs (not bundled)"
    ),
    EXT4(
        label = "ext4 (Inspection only)",
        supportsFormatting = false,
        supportsFilePopulation = false,
        minSizeBytes = 8L * 1024L * 1024L,
        maxSizeBytes = Long.MAX_VALUE,
        note = "Formatting requires native mke2fs (not bundled)"
    )
}

data class PartitionSpec(
    val id: Long,
    val sizeMiB: Long,
    val filesystem: FilesystemBackendId = FilesystemBackendId.FAT32,
    val volumeLabel: String = "BOOTDROID",
    val bootable: Boolean = false,
    val isEfiSystem: Boolean = false
)

data class PopulateFileSpec(
    val relativePath: String,
    val sizeBytes: Long,
    val openBytes: () -> ByteArray
)

data class ImageCreationConfig(
    val fileName: String,
    val totalCapacityMiB: Long,
    val scheme: PartitionTableScheme,
    val sectorSize: Int = 512,
    val partitions: List<PartitionSpec>,
    val populatePartitionIndex: Int = 0,
    val populateFiles: List<PopulateFileSpec> = emptyList(),
    val computeSha256: Boolean = true
)

enum class ImageCreationStage(val label: String, val progress: Float) {
    PREPARING("Preparing image", 0.15f),
    PARTITIONING("Creating partition table", 0.35f),
    FORMATTING("Formatting partitions", 0.60f),
    POPULATING("Populating files", 0.75f),
    VALIDATING("Validating image", 0.90f),
    SAVING("Saving image", 1.0f)
}

data class AllocatedPartition(
    val partitionNumber: Int,
    val spec: PartitionSpec,
    val startLba: Long,
    val sectorCount: Long,
    val isLogical: Boolean
) {
    val endLba: Long get() = startLba + sectorCount - 1L
    fun offsetBytes(sectorSize: Int): Long = startLba * sectorSize.toLong()
    fun sizeBytes(sectorSize: Int): Long = sectorCount * sectorSize.toLong()
}

data class ImageCreationResult(
    val filePath: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val sha256: String?,
    val inspectionReport: ImageInspectionReport
)
