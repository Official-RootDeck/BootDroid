package com.rootdeck.bootdroid.disk.creator

import java.io.RandomAccessFile

interface FilesystemBackend {
    val id: FilesystemBackendId
    val supportsFormatting: Boolean
    val supportsFilePopulation: Boolean

    fun formatPartition(
        raf: RandomAccessFile,
        offsetBytes: Long,
        sizeBytes: Long,
        sectorSize: Int,
        volumeLabel: String
    )

    fun populateFiles(
        raf: RandomAccessFile,
        offsetBytes: Long,
        sizeBytes: Long,
        files: List<PopulateFileSpec>
    )
}

object RawUnformattedBackend : FilesystemBackend {
    override val id = FilesystemBackendId.RAW
    override val supportsFormatting = true
    override val supportsFilePopulation = false

    override fun formatPartition(
        raf: RandomAccessFile,
        offsetBytes: Long,
        sizeBytes: Long,
        sectorSize: Int,
        volumeLabel: String
    ) {
        // Zero out first 64 KiB of the partition so stale filesystem headers never linger
        val wipeLen = minOf(64 * 1024L, sizeBytes).toInt()
        if (wipeLen > 0) {
            raf.seek(offsetBytes)
            raf.write(ByteArray(wipeLen))
        }
    }

    override fun populateFiles(
        raf: RandomAccessFile,
        offsetBytes: Long,
        sizeBytes: Long,
        files: List<PopulateFileSpec>
    ) {
        if (files.isNotEmpty()) {
            throw UnsupportedOperationException("Cannot populate files onto an unformatted raw partition")
        }
    }
}

class UnsupportedFilesystemBackend(override val id: FilesystemBackendId) : FilesystemBackend {
    override val supportsFormatting = false
    override val supportsFilePopulation = false

    override fun formatPartition(
        raf: RandomAccessFile,
        offsetBytes: Long,
        sizeBytes: Long,
        sectorSize: Int,
        volumeLabel: String
    ) {
        throw UnsupportedOperationException("${id.label} formatting is not supported without native mkfs binaries")
    }

    override fun populateFiles(
        raf: RandomAccessFile,
        offsetBytes: Long,
        sizeBytes: Long,
        files: List<PopulateFileSpec>
    ) {
        throw UnsupportedOperationException("${id.label} file population is not supported")
    }
}

object FilesystemBackendRegistry {
    fun get(id: FilesystemBackendId): FilesystemBackend = when (id) {
        FilesystemBackendId.RAW -> RawUnformattedBackend
        FilesystemBackendId.FAT16 -> FatFilesystemBackend(isFat32 = false)
        FilesystemBackendId.FAT32 -> FatFilesystemBackend(isFat32 = true)
        FilesystemBackendId.EXFAT,
        FilesystemBackendId.NTFS,
        FilesystemBackendId.EXT4 -> UnsupportedFilesystemBackend(id)
    }
}
