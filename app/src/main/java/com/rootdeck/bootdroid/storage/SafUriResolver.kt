package com.rootdeck.bootdroid.storage

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class StagedImage(
    val displayName: String,
    val stagedFile: File,
    val sizeBytes: Long
)

/**
 * Resolves SAF document URIs and stages them into private app storage
 * off the main thread with restrictive 0600 owner-only permissions.
 */
class SafUriResolver(private val context: Context) {

    suspend fun resolveAndStage(uri: Uri): Result<StagedImage> = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            var rawName = "disk_image.iso"
            var reportedSize = -1L

            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) {
                            rawName = cursor.getString(nameIdx) ?: rawName
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            reportedSize = cursor.getLong(sizeIdx)
                        }
                    }
                }

            val safeName = sanitizeFilename(rawName)
            val stagingDir = File(context.filesDir, "staged_images").apply {
                if (!exists()) mkdirs()
            }

            val destName = "${System.currentTimeMillis()}_$safeName"
            val destFile = File(stagingDir, destName)

            // Path confinement check against staging directory
            val canonicalBase = stagingDir.canonicalPath
            val canonicalDest = destFile.canonicalPath
            if (!canonicalDest.startsWith(canonicalBase + File.separator)) {
                return@withContext Result.failure(SecurityException("Invalid target staging path"))
            }

            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            } ?: return@withContext Result.failure(IllegalStateException("Unable to open selected document"))

            // Apply 0600 owner-only permissions
            destFile.setReadable(false, false)
            destFile.setReadable(true, true)
            destFile.setWritable(false, false)
            destFile.setWritable(true, true)
            destFile.setExecutable(false, false)

            val actualSize = destFile.length().takeIf { it > 0 } ?: reportedSize.coerceAtLeast(0L)
            RedactedLogBuffer.i("SafResolver", "Staged image '$safeName' (${actualSize} bytes, mode 0600)")

            Result.success(
                StagedImage(
                    displayName = safeName,
                    stagedFile = destFile,
                    sizeBytes = actualSize
                )
            )
        } catch (e: Exception) {
            RedactedLogBuffer.e("SafResolver", "SAF staging failed: ${e.message ?: e.javaClass.simpleName}")
            Result.failure(e)
        }
    }

    suspend fun queryMetadata(uri: Uri): SafDocumentMetadata = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var rawName = "disk_image.img"
        var reportedSize: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) {
                        rawName = cursor.getString(nameIdx) ?: rawName
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSize = cursor.getLong(sizeIdx).takeIf { it >= 0L }
                    }
                }
            }
        SafDocumentMetadata(
            displayName = sanitizeFilename(rawName),
            sizeBytes = reportedSize
        )
    }

    suspend fun exportFileToUri(sourceFile: File, destUri: Uri): Result<Long> = withContext(Dispatchers.IO) {
        try {
            if (!sourceFile.exists() || !sourceFile.isFile) {
                return@withContext Result.failure(IllegalArgumentException("Source image file does not exist"))
            }
            var copied = 0L
            context.contentResolver.openOutputStream(destUri)?.use { output ->
                sourceFile.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                        copied += read
                    }
                    output.flush()
                }
            } ?: return@withContext Result.failure(IllegalStateException("Unable to open export destination"))

            RedactedLogBuffer.i("SafResolver", "Exported image (${copied} bytes)")
            Result.success(copied)
        } catch (e: Exception) {
            RedactedLogBuffer.e("SafResolver", "Export failed: ${e.message ?: e.javaClass.simpleName}")
            Result.failure(e)
        }
    }

    fun readBytesBlocking(uri: Uri, maxBytes: Long = MAX_POPULATE_FILE_BYTES): ByteArray {
        val resolver = context.contentResolver
        resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            var read: Int
            while (input.read(buf).also { read = it } != -1) {
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("Selected file exceeds ${maxBytes / (1024 * 1024)} MiB in-memory population cap")
                }
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        } ?: throw IllegalStateException("Unable to read selected document")
    }

    private fun sanitizeFilename(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('.')
        return cleaned.ifBlank { "disk_image.iso" }
    }

    companion object {
        const val MAX_POPULATE_FILE_BYTES = 64L * 1024L * 1024L
    }
}

data class SafDocumentMetadata(
    val displayName: String,
    val sizeBytes: Long?
)
