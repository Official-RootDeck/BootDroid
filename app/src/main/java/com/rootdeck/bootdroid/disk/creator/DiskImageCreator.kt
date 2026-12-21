package com.rootdeck.bootdroid.disk.creator

import android.os.StatFs
import com.rootdeck.bootdroid.disk.inspector.ImageInspector
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Full 14-stage disk image creation pipeline:
 * validates inputs -> checks storage -> creates 0600 temp file -> builds MBR/GPT ->
 * formats partitions -> populates files -> re-inspects & validates -> hashes -> atomic rename.
 */
class DiskImageCreator(
    private val generatedImagesDir: File,
    private val inspector: ImageInspector = ImageInspector(),
    private val availableSpaceProvider: (File) -> Long = { dir -> StatFs(dir.absolutePath).availableBytes }
) {

    suspend fun createImage(
        config: ImageCreationConfig,
        onStage: (ImageCreationStage) -> Unit
    ): Result<ImageCreationResult> = withContext(Dispatchers.IO) {
        var tempFile: File? = null
        try {
            onStage(ImageCreationStage.PREPARING)
            val safeName = sanitizeImageFilename(config.fileName)
            val totalBytes = config.totalCapacityMiB * ONE_MIB
            require(totalBytes >= 4L * ONE_MIB) { "Minimum image capacity is 4 MiB" }
            require(totalBytes <= 4L * ONE_TIB) { "Maximum supported image capacity is 4 TiB" }

            if (!generatedImagesDir.exists()) generatedImagesDir.mkdirs()

            // Verify available app storage
            val availBytes = availableSpaceProvider(generatedImagesDir)
            // Sparse-friendly allocation check: require at least metadata + populated payloads + 4 MiB headroom
            val payloadBytes = config.populateFiles.sumOf { it.sizeBytes }
            val minNeededBytes = payloadBytes + 16L * ONE_MIB
            require(availBytes >= minNeededBytes) {
                "Insufficient device storage available (${availBytes / ONE_MIB} MiB free)"
            }

            // Validate partition scheme & filesystem backends
            val allocations = if (config.scheme == PartitionTableScheme.NONE) {
                emptyList()
            } else {
                PartitionTableWriter.computeAllocations(
                    totalBytes = totalBytes,
                    sectorSize = config.sectorSize,
                    scheme = config.scheme,
                    specs = config.partitions
                )
            }

            allocations.forEach { alloc ->
                val backend = FilesystemBackendRegistry.get(alloc.spec.filesystem)
                require(backend.supportsFormatting) {
                    "${alloc.spec.filesystem.label} formatting is not supported without native mkfs binaries"
                }
                val partSize = alloc.sizeBytes(config.sectorSize)
                require(partSize >= alloc.spec.filesystem.minSizeBytes && partSize <= alloc.spec.filesystem.maxSizeBytes) {
                    "Partition ${alloc.partitionNumber} (${partSize / ONE_MIB} MiB) is outside ${alloc.spec.filesystem.label} bounds (${alloc.spec.filesystem.note})"
                }
            }

            if (config.populateFiles.isNotEmpty()) {
                val targetAlloc = allocations.getOrNull(config.populatePartitionIndex)
                    ?: throw IllegalArgumentException("Select a FAT16/FAT32 partition to populate files")
                val backend = FilesystemBackendRegistry.get(targetAlloc.spec.filesystem)
                require(backend.supportsFilePopulation) {
                    "${targetAlloc.spec.filesystem.label} does not support direct file population"
                }
            }

            coroutineContext.ensureActive()

            val canonicalBase = generatedImagesDir.canonicalPath
            val tmp = File(generatedImagesDir, ".tmp_${UUID.randomUUID()}.img")
            require(tmp.canonicalPath.startsWith(canonicalBase + File.separator)) {
                "Invalid staging path"
            }
            tempFile = tmp

            RandomAccessFile(tmp, "rw").use { raf ->
                raf.setLength(totalBytes)
                applyOwnerOnlyPermissions(tmp)

                coroutineContext.ensureActive()
                onStage(ImageCreationStage.PARTITIONING)
                PartitionTableWriter.writePartitionTable(
                    raf = raf,
                    totalBytes = totalBytes,
                    sectorSize = config.sectorSize,
                    scheme = config.scheme,
                    allocations = allocations
                )

                coroutineContext.ensureActive()
                onStage(ImageCreationStage.FORMATTING)
                for (alloc in allocations) {
                    coroutineContext.ensureActive()
                    val backend = FilesystemBackendRegistry.get(alloc.spec.filesystem)
                    backend.formatPartition(
                        raf = raf,
                        offsetBytes = alloc.offsetBytes(config.sectorSize),
                        sizeBytes = alloc.sizeBytes(config.sectorSize),
                        sectorSize = config.sectorSize,
                        volumeLabel = alloc.spec.volumeLabel
                    )
                }

                coroutineContext.ensureActive()
                onStage(ImageCreationStage.POPULATING)
                if (config.populateFiles.isNotEmpty()) {
                    val targetAlloc = allocations[config.populatePartitionIndex]
                    val backend = FilesystemBackendRegistry.get(targetAlloc.spec.filesystem)
                    backend.populateFiles(
                        raf = raf,
                        offsetBytes = targetAlloc.offsetBytes(config.sectorSize),
                        sizeBytes = targetAlloc.sizeBytes(config.sectorSize),
                        files = config.populateFiles
                    )
                }
                raf.fd.sync()
            }

            coroutineContext.ensureActive()
            onStage(ImageCreationStage.VALIDATING)
            val report = inspector.inspectFile(tmp, computeSha256 = false).getOrThrow()
            if (config.scheme == PartitionTableScheme.MBR) {
                check(report.hasMbrSignature && report.partitions.size == allocations.size) {
                    "MBR validation failed after creation"
                }
            } else if (config.scheme == PartitionTableScheme.GPT) {
                check(report.gptHeaderValid == true && report.gptEntriesCrcValid == true &&
                    report.hasBackupGptHeader == true && report.partitions.size == allocations.size) {
                    "GPT header or CRC32 validation failed after creation"
                }
            }

            val sha256 = if (config.computeSha256 && totalBytes <= 512L * ONE_MIB) {
                inspector.computeSha256(tmp)
            } else null

            coroutineContext.ensureActive()
            onStage(ImageCreationStage.SAVING)
            val finalFile = uniqueTargetFile(generatedImagesDir, safeName)
            check(finalFile.canonicalPath.startsWith(canonicalBase + File.separator)) {
                "Invalid destination path"
            }
            if (!tmp.renameTo(finalFile)) {
                throw IllegalStateException("Failed to finalize image file atomically")
            }
            applyOwnerOnlyPermissions(finalFile)
            tempFile = null

            RedactedLogBuffer.i(
                "Creator",
                "Created ${config.scheme.name} image (${totalBytes / ONE_MIB} MiB, partitions=${allocations.size})"
            )

            Result.success(
                ImageCreationResult(
                    filePath = finalFile.absolutePath,
                    fileName = finalFile.name,
                    fileSizeBytes = finalFile.length(),
                    sha256 = sha256,
                    inspectionReport = report.copy(displayName = finalFile.name, sha256 = sha256)
                )
            )
        } catch (e: Exception) {
            tempFile?.delete()
            RedactedLogBuffer.e("Creator", "Image creation failed: ${e.message ?: e.javaClass.simpleName}")
            Result.failure(e)
        }
    }

    private fun uniqueTargetFile(dir: File, preferredName: String): File {
        var candidate = File(dir, preferredName)
        if (!candidate.exists()) return candidate
        val base = preferredName.substringBeforeLast('.')
        val ext = preferredName.substringAfterLast('.', "img")
        var idx = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$idx.$ext")
            idx++
        }
        return candidate
    }

    private fun sanitizeImageFilename(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('.')
            .ifBlank { "bootdroid_disk" }
        return if (base.endsWith(".img", ignoreCase = true)) base else "$base.img"
    }

    private fun applyOwnerOnlyPermissions(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
        file.setExecutable(false, false)
    }

    companion object {
        private const val ONE_MIB = 1024L * 1024L
        private const val ONE_TIB = 1024L * 1024L * 1024L * 1024L
    }
}
