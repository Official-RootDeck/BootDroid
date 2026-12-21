package com.rootdeck.bootdroid.usb.host

import android.content.Context
import android.net.Uri
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

enum class WriteProgressStage(val label: String) {
    DETECTING_TARGET("Detecting target"),
    VALIDATING_IMAGE("Validating image"),
    INITIALIZING_TRANSPORT("Initializing storage transport"),
    WRITING_SECTORS("Writing sectors"),
    FLUSHING_STORAGE("Flushing storage"),
    VERIFYING_DATA("Verifying written data"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled")
}

enum class VerificationStatus(val label: String) {
    VERIFIED("Verified (Readback SHA-256 matched)"),
    NOT_REQUESTED("Not requested"),
    UNAVAILABLE("Skipped (Non-reopenable source)"),
    MISMATCH("Verification mismatch"),
    READBACK_ERROR("Readback verification error")
}

data class RawWriteProgress(
    val stage: WriteProgressStage,
    val bytesWritten: Long = 0L,
    val totalBytes: Long? = null,
    val bytesPerSecond: Long = 0L,
    val verifyProgressFraction: Float? = null
) {
    val progressFraction: Float?
        get() = when {
            stage == WriteProgressStage.VERIFYING_DATA -> verifyProgressFraction
            totalBytes != null && totalBytes > 0L ->
                (bytesWritten.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> null // Indeterminate when source length is unknown
        }
}

data class RawWriteSummary(
    val success: Boolean,
    val cancelled: Boolean,
    val targetLabel: String,
    val sourceName: String,
    val bytesWritten: Long,
    val totalSourceBytes: Long?,
    val sourceSha256: String?,
    val readbackSha256: String?,
    val verificationStatus: VerificationStatus,
    val elapsedMs: Long,
    val errorMessage: String? = null
)

interface RawImageSource {
    val displayName: String
    val knownSizeBytes: Long?
    fun openInputStream(): InputStream
}

class FileRawImageSource(private val file: File) : RawImageSource {
    override val displayName: String = file.name
    override val knownSizeBytes: Long? = file.length().takeIf { it > 0L }
    override fun openInputStream(): InputStream = FileInputStream(file)
}

class SafUriRawImageSource(
    private val context: Context,
    private val uri: Uri,
    override val displayName: String,
    override val knownSizeBytes: Long?
) : RawImageSource {
    override fun openInputStream(): InputStream =
        context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open selected image stream")
}

/**
 * Streams raw disk images or hybrid ISOs sector-by-sector to a ScsiBlockDevice,
 * enforcing capacity checks, cache flushing, cancellation, and optional readback SHA-256 verification.
 */
class RawImageWriter {

    suspend fun writeImage(
        source: RawImageSource,
        device: ScsiBlockDevice,
        targetLabel: String,
        verifyReadback: Boolean,
        isCancelled: () -> Boolean,
        onProgress: (RawWriteProgress) -> Unit
    ): RawWriteSummary = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        var bytesWritten = 0L
        var sourceSha256: String? = null
        var readbackSha256: String? = null
        var verifyStatus = if (verifyReadback) VerificationStatus.UNAVAILABLE else VerificationStatus.NOT_REQUESTED

        try {
            onProgress(RawWriteProgress(WriteProgressStage.DETECTING_TARGET, 0L, source.knownSizeBytes))
            if (isCancelled()) throw CancellationException("Write cancelled before initialization")

            onProgress(RawWriteProgress(WriteProgressStage.INITIALIZING_TRANSPORT, 0L, source.knownSizeBytes))
            val devInfo = device.initialize()
            val blockSize = devInfo.blockSizeBytes.coerceAtLeast(512)
            val targetCapacity = devInfo.totalBytes

            onProgress(RawWriteProgress(WriteProgressStage.VALIDATING_IMAGE, 0L, source.knownSizeBytes))
            val knownSize = source.knownSizeBytes
            if (knownSize != null) {
                if (knownSize <= 0L) {
                    throw IllegalArgumentException("Source image is empty (0 bytes)")
                }
                if (knownSize > targetCapacity) {
                    throw IllegalArgumentException(
                        "Source image ($knownSize bytes) exceeds USB target capacity ($targetCapacity bytes)"
                    )
                }
            }

            // Align write buffer cleanly to both blockSize and device transfer limit
            val rawLimit = devInfo.maxTransferBytes.coerceAtLeast(blockSize)
            val blocksPerChunk = (rawLimit / blockSize).coerceAtLeast(1)
            val bufferSize = blocksPerChunk * blockSize
            val chunkBuf = ByteArray(bufferSize)
            val shaDigest = MessageDigest.getInstance("SHA-256")
            var currentLba = 0L

            source.openInputStream().use { input ->
                var lastReportMs = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("Write cancelled by user")

                    var filled = 0
                    while (filled < bufferSize) {
                        val read = input.read(chunkBuf, filled, bufferSize - filled)
                        if (read == -1) break
                        filled += read
                    }
                    if (filled == 0) break

                    shaDigest.update(chunkBuf, 0, filled)
                    val blocksToWrite = (filled + blockSize - 1) / blockSize
                    val paddedLen = blocksToWrite * blockSize
                    if (paddedLen > filled) {
                        chunkBuf.fill(0, filled, paddedLen)
                    }
                    if (currentLba + blocksToWrite > devInfo.totalBlocks) {
                        throw IllegalArgumentException(
                            "Image stream exceeded target USB capacity at byte ${bytesWritten + filled}"
                        )
                    }

                    device.writeBlocks(currentLba, blocksToWrite, chunkBuf, 0)
                    currentLba += blocksToWrite
                    bytesWritten += filled

                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 150L || filled < bufferSize) {
                        val elapsedSec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                        val rate = (bytesWritten / elapsedSec).toLong()
                        onProgress(
                            RawWriteProgress(
                                stage = WriteProgressStage.WRITING_SECTORS,
                                bytesWritten = bytesWritten,
                                totalBytes = knownSize,
                                bytesPerSecond = rate
                            )
                        )
                        lastReportMs = now
                    }
                }
            }

            if (bytesWritten == 0L) {
                throw IllegalStateException("No image bytes were read from source")
            }

            sourceSha256 = shaDigest.digest().joinToString("") { "%02x".format(it) }

            currentCoroutineContext().ensureActive()
            if (isCancelled()) throw CancellationException("Write cancelled before flush")

            onProgress(
                RawWriteProgress(
                    stage = WriteProgressStage.FLUSHING_STORAGE,
                    bytesWritten = bytesWritten,
                    totalBytes = bytesWritten
                )
            )
            device.synchronizeCache()

            if (verifyReadback) {
                onProgress(
                    RawWriteProgress(
                        stage = WriteProgressStage.VERIFYING_DATA,
                        bytesWritten = bytesWritten,
                        totalBytes = bytesWritten,
                        verifyProgressFraction = 0f
                    )
                )
                try {
                    val verifyDigest = MessageDigest.getInstance("SHA-256")
                    val readBuf = ByteArray(bufferSize)
                    var verifiedBytes = 0L
                    var verifyLba = 0L
                    while (verifiedBytes < bytesWritten) {
                        currentCoroutineContext().ensureActive()
                        if (isCancelled()) throw CancellationException("Verification cancelled by user")

                        val remainingBytes = bytesWritten - verifiedBytes
                        val validInChunk = minOf(remainingBytes, bufferSize.toLong()).toInt()
                        val blocksToRead = (validInChunk + blockSize - 1) / blockSize
                        device.readBlocks(verifyLba, blocksToRead, readBuf, 0)
                        verifyDigest.update(readBuf, 0, validInChunk)
                        verifyLba += blocksToRead
                        verifiedBytes += validInChunk

                        onProgress(
                            RawWriteProgress(
                                stage = WriteProgressStage.VERIFYING_DATA,
                                bytesWritten = bytesWritten,
                                totalBytes = bytesWritten,
                                verifyProgressFraction = (verifiedBytes.toFloat() / bytesWritten.toFloat()).coerceIn(0f, 1f)
                            )
                        )
                    }
                    readbackSha256 = verifyDigest.digest().joinToString("") { "%02x".format(it) }
                    verifyStatus = if (readbackSha256 == sourceSha256) {
                        VerificationStatus.VERIFIED
                    } else {
                        VerificationStatus.MISMATCH
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    RedactedLogBuffer.e("UsbWriter", "Readback verification failed: ${e.message ?: e.javaClass.simpleName}")
                    verifyStatus = VerificationStatus.READBACK_ERROR
                    return@withContext RawWriteSummary(
                        success = false,
                        cancelled = false,
                        targetLabel = targetLabel,
                        sourceName = source.displayName,
                        bytesWritten = bytesWritten,
                        totalSourceBytes = knownSize ?: bytesWritten,
                        sourceSha256 = sourceSha256,
                        readbackSha256 = readbackSha256,
                        verificationStatus = verifyStatus,
                        elapsedMs = System.currentTimeMillis() - startMs,
                        errorMessage = e.message ?: "Readback verification error"
                    )
                }
            }

            if (verifyStatus == VerificationStatus.MISMATCH) {
                return@withContext RawWriteSummary(
                    success = false,
                    cancelled = false,
                    targetLabel = targetLabel,
                    sourceName = source.displayName,
                    bytesWritten = bytesWritten,
                    totalSourceBytes = knownSize ?: bytesWritten,
                    sourceSha256 = sourceSha256,
                    readbackSha256 = readbackSha256,
                    verificationStatus = verifyStatus,
                    elapsedMs = System.currentTimeMillis() - startMs,
                    errorMessage = "Readback SHA-256 mismatch! Target data does not match source image."
                )
            }

            onProgress(
                RawWriteProgress(
                    stage = WriteProgressStage.COMPLETED,
                    bytesWritten = bytesWritten,
                    totalBytes = bytesWritten
                )
            )

            RedactedLogBuffer.i("UsbWriter", "Wrote $bytesWritten bytes successfully (verify=${verifyStatus.name})")

            RawWriteSummary(
                success = true,
                cancelled = false,
                targetLabel = targetLabel,
                sourceName = source.displayName,
                bytesWritten = bytesWritten,
                totalSourceBytes = knownSize ?: bytesWritten,
                sourceSha256 = sourceSha256,
                readbackSha256 = readbackSha256,
                verificationStatus = verifyStatus,
                elapsedMs = System.currentTimeMillis() - startMs
            )
        } catch (ce: CancellationException) {
            onProgress(
                RawWriteProgress(
                    stage = WriteProgressStage.CANCELLED,
                    bytesWritten = bytesWritten,
                    totalBytes = source.knownSizeBytes
                )
            )
            RedactedLogBuffer.w("UsbWriter", "Write cancelled after $bytesWritten bytes")
            RawWriteSummary(
                success = false,
                cancelled = true,
                targetLabel = targetLabel,
                sourceName = source.displayName,
                bytesWritten = bytesWritten,
                totalSourceBytes = source.knownSizeBytes,
                sourceSha256 = sourceSha256,
                readbackSha256 = null,
                verificationStatus = VerificationStatus.NOT_REQUESTED,
                elapsedMs = System.currentTimeMillis() - startMs,
                errorMessage = ce.message ?: "Cancelled by user"
            )
        } catch (e: Exception) {
            onProgress(
                RawWriteProgress(
                    stage = WriteProgressStage.FAILED,
                    bytesWritten = bytesWritten,
                    totalBytes = source.knownSizeBytes
                )
            )
            RedactedLogBuffer.e("UsbWriter", "USB write failed after $bytesWritten bytes: ${e.message ?: e.javaClass.simpleName}")
            RawWriteSummary(
                success = false,
                cancelled = false,
                targetLabel = targetLabel,
                sourceName = source.displayName,
                bytesWritten = bytesWritten,
                totalSourceBytes = source.knownSizeBytes,
                sourceSha256 = sourceSha256,
                readbackSha256 = null,
                verificationStatus = VerificationStatus.NOT_REQUESTED,
                elapsedMs = System.currentTimeMillis() - startMs,
                errorMessage = e.message ?: "USB write error"
            )
        }
    }
}
